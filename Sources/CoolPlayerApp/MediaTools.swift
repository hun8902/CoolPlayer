import Foundation
import ImageIO

extension Track {
    var begin: Double { offset ?? 0 }
    var isClip: Bool { offset != nil }
    var modification: Date? {
        try? URL(fileURLWithPath: url.path).resourceValues(forKeys: [.contentModificationDateKey])
            .contentModificationDate
    }
    var input: [String] {
        (isClip ? ["-ss", String(begin)] : []) + ["-i", url.path] + (isClip ? ["-t", String(duration)] : [])
    }
    var key: String {
        url.standardizedFileURL.path + "|\(Int64((begin*1000).rounded()))|\(Int64((duration*1000).rounded()))"
    }
    var canRewrite: Bool { !isClip && video != true }
    mutating func name(_ text: String) {
        let parts = text.components(separatedBy: " - ")
        if parts.count > 1 && !parts[0].isEmpty {
            artist = parts[0]
            title = parts.dropFirst().joined(separator: " - ")
        } else {
            title = text
        }
    }
}
enum Chapters {
    static func time(_ seconds: Double) -> String {
        let ms = Int((max(0, min(1e9, seconds)) * 1000).rounded())
        return String(format: "%02d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000)
    }
    static func seconds(_ text: String) throws -> Double {
        let raw = text.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: ",", with: ".")
        let parts = raw.components(separatedBy: ":")
        guard
            raw.range(of: #"^(?:[0-9]{1,4}:)?[0-9]{1,6}:[0-9]{2}(?:\.[0-9]{1,3})?$"#, options: .regularExpression)
                != nil,
            let s = Double(parts.last ?? ""), s < 60, let m = Double(parts[parts.count - 2]),
            parts.count == 2 || m < 60
        else { throw ToolFailure(message: "시간을 분:초 또는 시:분:초 형식으로 입력해 주세요.") }
        return (parts.count == 3 ? (Double(parts[0]) ?? 0) * 3600 : 0) + m * 60 + s
    }
    static func split(_ source: Track, _ lines: String) throws -> [Track] {
        let pattern = try NSRegularExpression(
            pattern:
                #"^\s*\[?((?:\d{1,4}:)?\d{1,6}:\d{2}(?:[.,]\d{1,3})?)\]?(?:\s+|\s*[-–—|]\s*)(?:[-–—|]\s*)?(.+?)\s*$"#)
        var parts: [Track] = []
        for (index, line) in lines.components(separatedBy: .newlines).enumerated() {
            if line.trimmingCharacters(in: .whitespaces).isEmpty { continue }
            let text = line as NSString
            guard parts.count < 500 else { throw ToolFailure(message: "한 번에 최대 500곡까지 나눌 수 있습니다.") }
            guard let match = pattern.firstMatch(in: line, range: NSRange(location: 0, length: text.length)) else {
                throw ToolFailure(message: "\(index+1)번째 줄에 시간과 곡명을 입력해 주세요.")
            }
            let time = try seconds(text.substring(with: match.range(at: 1)))
            let title = text.substring(with: match.range(at: 2)).trimmingCharacters(in: .whitespaces)
            guard !title.isEmpty, source.duration - time >= 0.24999 else {
                throw ToolFailure(message: "\(index+1)번째 줄의 제목과 시간을 확인해 주세요.")
            }
            if let last = parts.last {
                let length = source.begin + time - last.begin
                guard length >= 0.24999 else { throw ToolFailure(message: "시작 시간을 0.25초 이상 간격으로 오름차순으로 입력하세요.") }
                parts[parts.count - 1].duration = length
            }
            var part = source
            part.id = UUID()
            part.added = Date()
            part.lastPlayed = nil
            part.favorite = false
            part.offset = source.begin + time
            part.duration = source.duration - time
            part.album = source.title
            part.name(title)
            part.artwork = nil
            part.lyrics = ""; part.lyricInfo = nil
            parts.append(part)
        }
        guard !parts.isEmpty else { throw ToolFailure(message: "나눌 곡을 입력하세요.") }
        return parts
    }
}
final class MediaProcess: @unchecked Sendable {
    private let lock = NSLock()
    private var process: Process?
    private var stopped = false
    var cancelled: Bool { lock.withLock { stopped } }
    func cancel() {
        lock.withLock {
            stopped = true
            if let p = process, p.isRunning { p.terminate() }
        }
    }
    func run(_ args: [String], log: Bool = false, progress: ((Double) -> Void)? = nil) throws -> Data {
        let p = Process()
        let pipe = Pipe()
        p.executableURL = toolURL("ffmpeg")
        p.arguments = ["-nostdin", "-n"] + args
        p.standardInput = FileHandle.nullDevice
        p.standardOutput = pipe
        p.standardError = log ? pipe : FileHandle.nullDevice
        try lock.withLock {
            if stopped { throw CancellationError() }
            try p.run()
            process = p
        }
        defer { lock.withLock { process = nil } }
        var data = Data()
        while true {
            let chunk = pipe.fileHandleForReading.availableData
            if chunk.isEmpty { break }
            data.append(chunk)
            if let progress {
                while let pos = data.firstIndex(of: 10) {
                    let line = String(decoding: data[..<pos], as: UTF8.self)
                    data.removeSubrange(...pos)
                    if line.hasPrefix("out_time_us="), let n = Double(line.dropFirst(12)) { progress(n / 1e6) }
                }
            }
        }
        p.waitUntilExit()
        if cancelled { throw CancellationError() }
        guard p.terminationStatus == 0 else {
            throw ToolFailure(message: "파일 처리에 실패했습니다. 코덱, 저장 공간과 파일 접근 권한을 확인하세요.")
        }
        return data
    }
}
enum ExportMode: String, CaseIterable, Identifiable {
    case copy = "원본 오디오 복사"
    case aac = "M4A · AAC"
    case mp3 = "MP3", wav = "WAV", flac = "FLAC"
    var id: String { rawValue }
    func ext(_ track: Track) throws -> String {
        if self == .wav || self == .flac { return rawValue.lowercased() }
        if self != .copy { return self == .mp3 ? "mp3" : "m4a" }
        switch track.codec.lowercased() {
        case "aac", "alac": return "m4a"
        case "mp3", "flac": return track.codec.lowercased()
        case "opus", "vorbis": return "ogg"
        case "pcm_s16le", "pcm_s24le", "pcm_s32le", "pcm_f32le": return "wav"
        default: throw ToolFailure(message: "이 코덱은 원본 복사를 지원하지 않습니다. M4A 또는 MP3를 선택하세요.")
        }
    }
    func export(
        _ track: Track, from: Double, to: Double, destination: URL, folder: URL, job: MediaProcess,
        progress: @escaping (Double) -> Void
    ) throws -> Track {
        let suffix = try ext(track)
        guard from >= 0, to <= track.duration + 0.00051, to - from >= 0.24999 else {
            throw ToolFailure(message: "곡 안에서 0.25초 이상 선택하세요.")
        }
        guard destination.isFileURL, destination.pathExtension.lowercased() == suffix,
            !FileManager.default.fileExists(atPath: destination.path)
        else { throw ToolFailure(message: "기존 파일을 보호하기 위해 다른 이름을 선택하세요.") }
        let temp = destination.deletingLastPathComponent().appendingPathComponent(".coolplayer-\(UUID()).\(suffix)")
        defer { try? FileManager.default.removeItem(at: temp) }
        var args = ["-v", "error", "-xerror", "-nostats"]
        let start = track.begin + from
        if self != .copy { args += ["-ss", String(start)] }
        args += ["-i", track.url.path]
        if self == .copy && start > 0 { args += ["-ss", String(start)] }
        args += ["-t", String(to - from), "-map", "0:a:0", "-map_chapters", "-1", "-map_metadata", "-1", "-vn"]
        switch self {
        case .copy: args += ["-c:a", "copy"]
        case .aac: args += ["-c:a", "aac", "-b:a", "256k"]
        case .wav: args += ["-c:a","pcm_s16le"]
        case .flac: args += ["-c:a","flac","-sample_fmt","s16"]
        case .mp3:
            args += [
                "-c:a", "libmp3lame", "-b:a", "192k", "-ar", track.sampleRate == 44100 ? "44100" : "48000", "-ac",
                track.channels == 1 ? "1" : "2",
            ]
        }
        args += [
            "-metadata", "title=\(track.title)", "-metadata", "album=\(track.album)", "-metadata",
            "artist=\(track.artist)", "-progress", "pipe:1", temp.path,
        ]
        _ = try job.run(args) { progress(min(0.99, $0 / (to - from))) }
        var output = MusicStore.inspect(temp, folder: folder)
        guard !output.codec.isEmpty, output.duration > 0,
            abs(output.duration - (to - from)) < max(0.4, (to - from) * 0.015)
        else { throw ToolFailure(message: "생성한 오디오 길이를 확인할 수 없습니다. 다른 형식을 선택하세요.") }
        if job.cancelled { throw CancellationError() }
        try FileManager.default.moveItem(at: temp, to: destination)
        output.url = destination
        output.title = track.title
        output.artist = track.artist
        output.album = track.album
        output.artwork = track.artwork
        output.genre = track.genre
        if from == 0 && abs(to - track.duration) < 0.001 { output.lyrics = track.lyrics }
        return output
    }
}
enum MediaPanelKind { case split, export, match }
struct MediaRequest: Identifiable {
    let id = UUID()
    let kind: MediaPanelKind
    let tracks: [Track]
}
enum MatchMode: String, CaseIterable, Identifiable {
    case both = "표지와 가사"
    case art = "표지만"
    case lyrics = "가사만"
    case frame = "영상 장면을 표지로 · 오프라인"
    var id: String { rawValue }
}
enum MediaLookup {
    static func frame(_ t: Track, folder: URL, job: MediaProcess) throws -> URL {
        guard t.video == true else { throw ToolFailure(message: "동영상이 아닙니다.") }
        let url = folder.appendingPathComponent("\(UUID()).jpg")
        do {
            _ = try job.run([
                "-v", "error", "-ss", String(t.begin + min(t.duration / 3, 5)), "-i", t.url.path, "-map", "0:V:0",
                "-frames:v", "1", "-vf", "scale=1000:1000:force_original_aspect_ratio=decrease", url.path,
            ])
            guard FileManager.default.fileExists(atPath: url.path) else {
                throw ToolFailure(message: "영상 장면을 가져오지 못했습니다.")
            }
            return url
        } catch {
            try? FileManager.default.removeItem(at: url)
            throw error
        }
    }
    struct Song: Decodable {
        let trackName: String
        let artistName: String
        let trackTimeMillis: Double?
        let artworkUrl100: String
    }
    struct Results: Decodable { let results: [Song] }
    static func artwork(_ data: Data, for t: Track) throws -> URL? {
        let hits = try JSONDecoder().decode(Results.self, from: data)
        for song in hits.results {
            guard !t.artist.isEmpty, LyricsService.key(song.trackName) == LyricsService.key(t.title),
                !LyricsService.artistKeys(t.artist).isDisjoint(with: LyricsService.artistKeys(song.artistName))
            else { continue }
            if let ms = song.trackTimeMillis, t.duration > 0, abs(ms / 1000 - t.duration) > 12 { continue }
            if let url = URL(string: song.artworkUrl100.replacingOccurrences(of: "100x100bb", with: "600x600bb")),
                url.scheme == "https", url.host?.hasSuffix(".mzstatic.com") == true
            {
                return url
            }
        }
        return nil
    }
    static func find(_ t: Track, mode: MatchMode, folder: URL, job: MediaProcess) async -> (URL?, String) {
        var image: URL?
        var lyrics = ""
        if mode != .lyrics, t.artwork == nil {
            if mode != .frame, !t.artist.isEmpty {
                do {
                    var query = URLComponents(string: "https://itunes.apple.com/search")!
                    query.queryItems = [
                        URLQueryItem(name: "term", value: t.artist + " " + t.title),
                        URLQueryItem(name: "entity", value: "song"), URLQueryItem(name: "limit", value: "15"),
                    ]
                    let data = try await LyricsService.request(URLRequest(url: query.url!, timeoutInterval: 12))
                    if let url = try artwork(data, for: t), !job.cancelled {
                        let bytes = try await LyricsService.request(URLRequest(url: url, timeoutInterval: 12))
                        if bytes.count < 12_000_000, CGImageSourceCreateWithData(bytes as CFData, nil) != nil {
                            let file = folder.appendingPathComponent("\(UUID()).jpg")
                            try bytes.write(to: file, options: .atomic)
                            image = file
                        }
                    }
                } catch {}
            }
            if image == nil, t.video == true, !job.cancelled { image = try? frame(t, folder: folder, job: job) }
        }
        if (mode == .both || mode == .lyrics), t.needsWords, !t.lyricProtected, !job.cancelled,
            let hit = try? await LyricLookup.resolve(t, refresh:false, index:LyricSearchIndex([])),
            !hit.review, !job.cancelled {lyrics=hit.text}
        return (image, lyrics)
    }
}
