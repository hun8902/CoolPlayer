import Foundation

struct Listening: Codable {
    struct Row: Codable {
        var seconds = 0.0
        var plays = 0, completed = 0, skips = 0, drive = 0
        var periods = Array(repeating: 0, count: 8)
        var last = Date.distantPast
        var days: [String: Int] = [:]
        var log:[String:DayEntry]?
        func recent(_ now: Date) -> Int {
            days.reduce(0) { $0 + (now.timeIntervalSince1970 - (Double($1.key) ?? 0) < 14 * 86400 ? $1.value : 0) }
        }
    }
    var songs: [UUID: Row] = [:]
    var day: Date?
    var today = 0.0
    var periods = Array(repeating: 0.0, count: 8)
    mutating func add(
        id: UUID, seconds: Double, play: Bool, complete: Bool, skip: Bool, car: Bool, now: Date = Date()
    ) {
        let calendar = Calendar.current
        let start = Calendar.current.startOfDay(for: now)
        let period = calendar.component(.hour, from: now) / 3
        if day != start {
            day = start
            today = 0
        }
        today += seconds
        periods[period] += seconds
        var row = songs[id] ?? Row()
        row.seconds += seconds
        row.last = now
        let key=String(Int(start.timeIntervalSince1970))
        if row.log==nil {row.log=[:]}
        var entry=row.log?[key] ?? DayEntry()
        entry.seconds+=seconds
        if play {entry.plays+=1}
        if car && play{entry.drive+=1}
        if complete{entry.completed+=1}
        if skip{entry.skips+=1}
        row.log?[key]=entry
        if play {
            row.plays += 1
            row.periods[period] += 1
            if car { row.drive += 1 }
            row.days = row.days.filter { now.timeIntervalSince1970 - (Double($0.key) ?? 0) < 14 * 86400 }
            row.days[String(Int(start.timeIntervalSince1970)), default: 0] += 1
        }
        if complete { row.completed += 1 }
        if skip { row.skips += 1 }
        songs[id] = row
    }
    enum Mix: String, CaseIterable, Identifiable {
        case daily = "오늘의 믹스"
        case recent = "요즘 빠진 곡"
        case forgotten = "오랜만에 듣는 곡"
        case finished = "끝까지 자주 들은 곡"
        case morning = "출근길 믹스"
        case car = "드라이브 믹스"
        case similar = "지금 곡과 비슷한 음악"
        case unheard = "아직 듣지 않은 곡"
        var id: String { rawValue }
    }
    func mix(_ kind: Mix, songs list: [Track], current: Track?, analysis: [UUID: Analysis], now: Date = Date())
        -> [Track]
    {
        let hour = Calendar.current.component(.hour, from: now) / 3
        var scored: [(Track, Double)] = []
        for t in list {
            let r = songs[t.id] ?? Row()
            if r.skips >= 3 && r.skips * 3 > r.plays * 2 { continue }
            var score = log1p(Double(r.plays)) + Double(2 * r.completed - 4 * r.skips) / Double(max(1, r.plays))
            let bpm = analysis[t.id]?.bpm ?? 0
            let random = Double.random(in: 0..<1)
            switch kind {
            case .daily: score += log1p(Double(r.periods[hour])) + (t.favorite ? 1 : 0) + 3 * random
            case .recent:
                let n = r.recent(now)
                guard n > 0 else { continue }
                score += Double(3 * n)
            case .forgotten:
                let age = now.timeIntervalSince(r.last) / 86400
                guard r.plays > 0, age >= 14 else { continue }
                score += age
            case .finished:
                guard r.completed > 0 else { continue }
                score += Double(r.completed * 3)
            case .morning:
                score += log1p(Double(r.periods[2] + r.periods[3])) * 3 + ((90...130).contains(bpm) ? 1 : 0)
            case .car: score += log1p(Double(r.drive)) * 3 + (bpm >= 105 ? 2 : 0) + (t.favorite ? 1 : 0)
            case .similar:
                guard let current, t.id != current.id else { continue }
                var sim = 0.0
                if !t.artist.isEmpty && t.artist.lowercased() == current.artist.lowercased() { sim += 6 }
                if !t.album.isEmpty && t.album == current.album { sim += 3 }
                if let genre = t.genre, !genre.isEmpty, genre == current.genre { sim += 4 }
                if let base = analysis[current.id]?.bpm, base > 0, bpm > 0 {
                    sim += max(0, 3 - Double(abs(base - bpm)) / 6)
                }
                guard sim > 0 else { continue }
                score += 4 * sim
            case .unheard: guard r.plays == 0 else { continue }
            }
            scored.append((t, score + random))
        }
        return scored.sorted { $0.1 > $1.1 }.prefix(50).map { $0.0 }
    }
}

struct Analysis: Codable {
    struct Gap: Codable {
        let start: Double
        let end: Double
    }
    let lufs: Double
    let peak: Double
    let bpm: Int
    let gaps: [Gap]
    var modified: Date?
    func skipTarget(at time: Double) -> Double? {
        var lo = 0
        var hi = gaps.count
        while lo < hi {
            let mid = (lo + hi) / 2
            if gaps[mid].end <= time { lo = mid + 1 } else { hi = mid }
        }
        guard lo < gaps.count, gaps[lo].start <= time, gaps[lo].end - time > 0.14 else { return nil }
        return gaps[lo].end - 0.055
    }
    static func correction(_ t: Track, options: SoundOptions, tracks: [Track], measurements: [UUID: Self]) -> Double {
        guard options.normalize, let value = measurements[t.id], value.lufs > -70 else { return 0 }
        var loud = value.lufs
        var peak = value.peak
        if options.album && !t.album.isEmpty {
            var energy = 0.0
            var seconds = 0.0
            for other in tracks where other.album == t.album && other.artist == t.artist {
                guard let item = measurements[other.id], item.lufs > -70 else { continue }
                let length = max(1, other.duration)
                energy += length * pow(10, item.lufs / 10)
                seconds += length
                peak = max(peak, item.peak)
            }
            if seconds > 0 { loud = 10 * log10(energy / seconds) }
        }
        return max(-30, min(12, options.target - loud, options.protect ? -1 - peak : 12))
    }
    static func tempo(_ data: Data) -> Int {
        var onset: [Double] = []
        var last = 0.0
        data.withUnsafeBytes { bytes in
            let pcm = bytes.bindMemory(to: Int16.self)
            for i in stride(from: 0, to: pcm.count - 79, by: 80) {
                var energy = 0.0
                for j in i..<(i + 80) {
                    let a = Double(pcm[j])
                    energy += a * a
                }
                let e = sqrt(energy)
                onset.append(max(0, e - last))
                last = e
            }
        }
        guard onset.count >= 500 else { return 0 }
        var best = 0.14
        var result = 0
        for lag in 30...100 {
            var aa = 0.0
            var bb = 0.0
            var ab = 0.0
            for i in lag..<onset.count {
                let a = onset[i]
                let b = onset[i - lag]
                aa += a * a
                bb += b * b
                ab += a * b
            }
            let r = ab / sqrt(aa * bb + 0.001)
            if r > best + 0.001 {
                result = Int((6000 / Double(lag)).rounded())
                best = r
            }
        }
        return result
    }
    static func read(_ t: Track, job: MediaProcess) throws -> Analysis {
        let log = try job.run(
            ["-hide_banner", "-nostats"] + t.input + [
                "-map", "0:a:0", "-af", "silencedetect=n=-50dB:d=0.55,ebur128=peak=true:framelog=verbose", "-f",
                "null", "-",
            ], log: true)
        let text = String(decoding: log, as: UTF8.self)
        func value(_ prefix: String) -> Double? {
            guard let part = text.range(of: prefix, options: .backwards) else { return nil }
            return text[part.upperBound...].split(whereSeparator: { $0.isWhitespace }).first.flatMap { Double($0) }
        }
        guard let loud = value("I:"), loud.isFinite else { throw ToolFailure(message: "음량을 분석하지 못했습니다.") }
        let peak = value("Peak:") ?? -120
        var gaps: [Gap] = []
        var start: Double?
        for line in text.split(separator: "\n")
        where line.contains("[silencedetect") || line.contains("[Parsed_silencedetect") {
            if let prefix = line.range(of: "silence_start: ") { start = Double(line[prefix.upperBound...]) }
            if let a = start, let prefix = line.range(of: "silence_end: "),
                let s = line[prefix.upperBound...].split(separator: " ").first, let b = Double(s), b > a
            {
                gaps.append(Gap(start: a, end: b))
                start = nil
            }
        }
        let pcm = try job.run([
            "-v", "error", "-ss", String(t.begin), "-i", t.url.path, "-t",
            String(min(t.duration > 0 ? t.duration : 180, 180)), "-map", "0:a:0", "-ac", "1", "-ar", "8000", "-f",
            "s16le", "pipe:1",
        ])
        return Analysis(
            lufs: loud, peak: peak.isFinite ? peak : -120, bpm: tempo(pcm), gaps: gaps, modified: t.modification)
    }
}

/// Independent of library.json. A missing cache never prevents opening a library.
final class ExtrasDisk {
    let folder: URL
    let io = DispatchQueue(label: "com.younghun.coolplayer.sound", qos: .utility)
    init(_ folder: URL) { self.folder = folder }
    func read<T: Decodable>(_ file: String, _ fallback: T) -> T {
        guard let data = try? Data(contentsOf: folder.appendingPathComponent(file)) else { return fallback }
        return (try? JSONDecoder().decode(T.self, from: data)) ?? fallback
    }
    func write<T: Encodable>(_ file: String, _ value: T, onError: @escaping (String) -> Void) {
        io.async { [folder] in
            do {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                try JSONEncoder().encode(value).write(to: folder.appendingPathComponent(file), options: .atomic)
            } catch { DispatchQueue.main.async { onError(error.localizedDescription) } }
        }
    }
    func flush() { io.sync {} }
}
