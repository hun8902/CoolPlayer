import Foundation

/// A single serial queue owns disk state. View models pass value snapshots across the boundary.
final class LibraryDisk: @unchecked Sendable {
    let folder: URL
    private let previous: URL?
    private let io = DispatchQueue(label: "com.younghun.coolplayer.library", qos: .utility)
    private let fm = FileManager.default
    private var primary: URL { folder.appendingPathComponent("library.json") }
    private var backup: URL { folder.appendingPathComponent("library.backup.json") }
    private var recent: URL { folder.appendingPathComponent("recent-plays.json") }
    private var original: Data?
    private var recentDates: [String: Date] = [:]
    private var writable = false

    init(folder: URL, previous: URL? = nil) {
        self.folder = folder
        self.previous = previous
    }

    static func valid(_ data: Data) throws -> LibrarySnapshot {
        let value = try JSONDecoder().decode(LibrarySnapshot.self, from: data)
        guard Set(value.tracks.map(\.id)).count == value.tracks.count,
              Set(value.playlists.map(\.id)).count == value.playlists.count,
            value.tracks.allSatisfy({
                $0.url.isFileURL && $0.duration.isFinite && $0.duration >= 0 && $0.duration < 1e9 && $0.begin >= 0
                    && $0.begin < 1e9 && (!$0.isClip || $0.duration > 0)
            })
        else {
            throw ToolFailure(message: "보관함의 곡 또는 재생목록 정보가 올바르지 않습니다.")
        }
        return value
    }

    private func readIfPresent(_ url: URL) throws -> Data? {
        do { return try Data(contentsOf: url) }
        catch let error as CocoaError where error.code == .fileReadNoSuchFile { return nil }
    }

    private func prepare() throws {
        if !fm.fileExists(atPath: folder.path), let previous, fm.fileExists(atPath: previous.path) {
            let staged = folder.deletingLastPathComponent().appendingPathComponent(".CoolPlayer-\(UUID())")
            defer { try? fm.removeItem(at: staged) }
            try fm.copyItem(at: previous, to: staged)
            try fm.moveItem(at: staged, to: folder)
        }
        try fm.createDirectory(at: folder, withIntermediateDirectories: true)
    }

    func load(restore: Bool = false) async throws -> LibrarySnapshot {
        try await withCheckedThrowingContinuation { continuation in
            io.async {
                continuation.resume(with: Result { try self.read(restore: restore) })
            }
        }
    }

    private func read(restore: Bool) throws -> LibrarySnapshot {
        writable = false
        try prepare()
        let bytes = try readIfPresent(primary)
        let saved = try readIfPresent(backup)
        var value: LibrarySnapshot
        if restore {
            guard let saved else { throw ToolFailure(message: "복원할 보관함 백업이 없습니다.") }
            value = try Self.valid(saved)
            if let bytes, (try? Self.valid(bytes)) != nil {
                throw ToolFailure(message: "정상 보관함 파일을 찾았습니다. 다시 시도를 눌러 열어 주세요.")
            }
            if let bytes {
                let retained = folder.appendingPathComponent("library.preserved-\(UUID()).json")
                try bytes.write(to: retained, options: .withoutOverwriting)
            }
            guard try readIfPresent(primary) == bytes else {
                throw ToolFailure(message: "복원 중 보관함이 바뀌었습니다. 다시 시도해 주세요.")
            }
            try saved.write(to: primary, options: .atomic)
            original = saved
        } else if let bytes {
            value = try Self.valid(bytes)
            original = bytes
            if saved.flatMap({ try? Self.valid($0) }) == nil {
                try bytes.write(to: backup, options: .atomic)
            }
        } else {
            guard saved == nil && !fm.fileExists(atPath: recent.path) else {
                throw ToolFailure(message: "기존 보관함을 찾지 못했습니다. 백업을 확인해 주세요.")
            }
            value = LibrarySnapshot(tracks: [], playlists: [], history: [])
            original = nil
        }
        recentDates = [:]
        if let dates = try readIfPresent(recent) {
            do { recentDates = try JSONDecoder().decode([String: Date].self, from: dates) }
            catch {
                // Preserve a malformed auxiliary file without blocking access to the main library.
                try dates.write(to: folder.appendingPathComponent("recent-plays.preserved-\(UUID()).json"), options: .withoutOverwriting)
                try Data("{}".utf8).write(to: recent, options: .atomic)
            }
        }
        for i in value.tracks.indices {
            if let date = recentDates[value.tracks[i].id.uuidString], date > (value.tracks[i].lastPlayed ?? .distantPast) {
                value.tracks[i].lastPlayed = date
            }
        }
        writable = true
        return value
    }

    typealias Completion = @MainActor (Result<Void, Error>) -> Void
    private func submit(_ body: @escaping () throws -> Void, completion: @escaping Completion) {
        io.async {
            let result = Result<Void, Error> {
                guard self.writable else { throw ToolFailure(message: "보관함을 먼저 복구해 주세요.") }
                try body()
            }
            DispatchQueue.main.async { completion(result) }
        }
    }

    /// Playback writes a small date index. The next full save folds it into the compatible JSON.
    func markPlayed(_ id: UUID, at date: Date, completion: @escaping Completion) {
        submit({
            self.recentDates[id.uuidString] = date
            try JSONEncoder().encode(self.recentDates).write(to: self.recent, options: .atomic)
        }, completion: completion)
    }

    func save(_ snapshot: LibrarySnapshot, completion: @escaping Completion) {
        submit({
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys]
            let encoded = try encoder.encode(snapshot)
            _ = try Self.valid(encoded)
            guard try self.readIfPresent(self.primary) == self.original else {
                self.writable = false
                throw ToolFailure(message: "보관함 파일이 다른 곳에서 바뀌었습니다. 다시 열어 주세요.")
            }
            if self.original != encoded {
                if let prior = self.original { try prior.write(to: self.backup, options: .atomic) }
                try encoded.write(to: self.primary, options: .atomic)
                self.original = encoded
            }
            if !self.fm.fileExists(atPath: self.backup.path) {
                try encoded.write(to: self.backup, options: .atomic)
            }
            if !self.recentDates.isEmpty {
                try Data("{}".utf8).write(to: self.recent, options: .atomic)
                self.recentDates.removeAll()
            }
        }, completion: completion)
    }

    func flush() { io.sync {} }
}
