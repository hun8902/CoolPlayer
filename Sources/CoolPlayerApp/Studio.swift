import AppKit
import Foundation
import UniformTypeIdentifiers

struct ListeningSession {
    var since: TimeInterval?
    var total = 0.0
    var pending = 0.0
    var counted = false
    var ended = false
    var skippedSilence = 0.0
    var car = false
}
extension MusicStore {
    func saveExtra<T: Encodable>(_ file: String, _ value: T) {
        extras.write(file, value) { [weak self] message in self?.error = "\(file) 저장 오류\n\(message)" }
    }
    func startListening() {
        listeningSession = ListeningSession(
            since: ProcessInfo.processInfo.systemUptime, car: options.cars.contains(output.id))
    }
    func resumeListening() {
        if listeningSession.ended {
            startListening()
        } else {
            listeningSession.since = ProcessInfo.processInfo.systemUptime
        }
    }
    func checkpoint(ending: Bool = false, switched: Bool = false, pausing: Bool = false) {
        guard !desk.privateMode, let id = currentID, !listeningSession.ended else { return }
        var s = listeningSession
        let now = ProcessInfo.processInfo.systemUptime
        if let since = s.since {
            let delta = max(0, now - since)
            s.pending += delta
            s.total += delta
            s.since = (ending || switched || pausing) ? nil : now
        }
        let length = max(0.1, duration - s.skippedSilence)
        let complete = ending && s.total >= length * 0.8
        let skip = switched && s.total < min(30, max(5, length / 2))
        if (s.total >= min(1, length * 0.5) || ending || switched) && s.total > 0.02
            && (s.pending > 0 || ending || switched)
        {
            listening.add(id: id, seconds: s.pending, play: !s.counted, complete: complete, skip: skip, car: s.car)
            s.counted = true
            s.pending = 0
            saveExtra("listening.json", listening)
        }
        s.ended = ending || switched
        listeningSession = s
    }
    func clearHistory() {
        listening = Listening()
        listeningSession = ListeningSession()
        if isPlaying { startListening() }
        saveExtra("listening.json", listening)
    }
    func tick(_ p: SoundEngine) {
        transition(p); guard player === p else { return }
        syncTick += 1
        if syncTick % 5 == 0 { p.syncVideo() }
        if syncTick % 100 == 0 { checkpoint() }
        if options.skip, pointB == nil, let id = currentID, let target = measurements[id]?.skipTarget(at: position),
            target < duration
        {
            listeningSession.skippedSilence += max(0, target - position)
            seek(target)
        }
    }
    func markA() {
        guard let p = player else { return }
        if pointB != nil { clearLoop() }
        pointA = p.currentTime
    }
    func markB() {
        guard let p = player, let a = pointA, p.currentTime - a >= 0.25 else {
            error = "A보다 0.25초 이상 뒤에서 B를 지정하세요."
            return
        }
        pointB = p.currentTime
        p.end = pointB
        seek(a)
    }
    func resetPracticeRate() {
        if let rate=clockwork.originalRate {player?.tempo?.rate=rate;if isPlaying{player?.movie?.rate=rate}}
        clockwork.loopStep=0;clockwork.originalRate=nil
    }
    func clearLoop() {
        resetPracticeRate()
        loopsLeft = nil
        pointA = nil
        pointB = nil
        if let p = player, p.end != nil {
            p.end = nil
            seek(p.currentTime)
        }
    }
    func detectOutput() {
        let now = OutputDevice.current
        guard now != output else { return }
        output = now
        listeningSession.car = options.cars.contains(now.id)
        if let p = player {
            applyTone()
            if isPlaying && !p.engine.isRunning { reconnect(p) }
        }
    }
    func reconnect(_ p: SoundEngine) {
        outputChange?.cancel()
        outputChange = Task { [weak self, weak p] in
            try? await Task.sleep(nanoseconds: 250_000_000)
            guard !Task.isCancelled, let self, let p, self.player === p else { return }
            self.output = .current
            self.listeningSession.car = self.options.cars.contains(self.output.id)
            self.applyTone()
            p.restartAfterRoute(at: self.position, resume: self.isPlaying)
        }
    }
    func applyTone() { player?.tune(options, device: output, correction: correction) }
    func soundChanged(_ old: SoundOptions) {
        if options.cars != old.cars { listeningSession.car = options.cars.contains(output.id) }
        saveExtra("sound.json", options)
        applyTone()
        if options.normalize != old.normalize || old.skip != options.skip { analyzeIfNeeded() }
    }
    func analyzeIfNeeded() {
        singleJob?.cancel()
        singleJob = nil
        guard options.normalize || options.skip, let t = current else { return }
        if let cached = measurements[t.id] {
            if cached.modified == t.modification { return }
            measurements.removeValue(forKey: t.id)
            applyTone()
        }
        let job = MediaProcess()
        singleJob = job
        Task {
            let result = await Task.detached(priority: .utility) { try? Analysis.read(t, job: job) }.value
            guard self.singleJob === job, !job.cancelled else { return }
            singleJob = nil
            guard let result, track(t.id) != nil else {
                notice = "현재 곡을 분석하지 못했습니다."
                return
            }
            measurements[t.id] = result
            saveExtra("measurements.json", measurements)
            applyTone()
        }
    }
    func analyzeAll() {
        guard scanJob == nil else { return }
        let job = MediaProcess()
        let items = tracks
        scanJob = job
        scanStatus = "분석 준비 중"
        Task {
            var failed = 0
            var count = 0
            for (i, t) in items.enumerated() {
                if job.cancelled { break }
                scanStatus = "\(i+1) / \(items.count)  ·  \(t.title)"
                let result = await Task.detached(priority: .utility) { try? Analysis.read(t, job: job) }.value
                if job.cancelled { break }
                guard let result, track(t.id) != nil else {
                    failed += 1
                    continue
                }
                measurements[t.id] = result
                count += 1
                if currentID == t.id { applyTone() }
                if count % 50 == 0 { saveExtra("measurements.json", measurements) }
            }
            saveExtra("measurements.json", measurements)
            applyTone()
            scanJob = nil
            scanStatus = (job.cancelled ? "중단" : "완료") + " · \(count)곡 분석, \(failed)곡 실패"
        }
    }
    func showMovie(_ t: Track) {
        if currentID != t.id { play(t, context: visibleTracks) } else if !isPlaying { togglePlayback() }
        guard currentID == t.id else { return }
        page = .nowPlaying
        videoVisible = true
    }
    func commitChapters(_ parts: [Track]) {
        guard let first = parts.first, ready, tracks.contains(where: { $0.url == first.url }), !savingMetadata else {
            return
        }
        var known = [String: Track]()
        for item in tracks where item.isClip { known[item.key] = item }
        var ids: [UUID] = []
        var new: [Track] = []
        for part in parts {
            if let item = known[part.key] {
                ids.append(item.id)
            } else {
                new.append(part)
                ids.append(part.id)
                known[part.key] = part
            }
        }
        tracks += new
        lyricJobs.auto(new)
        var name = first.album
        var n = 2
        while playlists.contains(where: { $0.name == name && $0.trackIDs != ids }) {
            name = first.album + " (\(n))"
            n += 1
        }
        let list = playlists.first { $0.name == name && $0.trackIDs == ids } ?? Playlist(name: name, trackIDs: ids)
        if !playlists.contains(where: { $0.id == list.id }) { playlists.append(list) }
        playlistID = list.id
        page = .library
        search = ""
        selection = Set(ids)
        persist()
        notice = "\(ids.count)곡을 목록에 담았습니다. ‘선택한 곡’에서 표지와 가사를 찾을 수 있습니다."
    }
    func export(_ t: Track, mode: ExportMode, from: Double, to: Double, url: URL) {
        guard mediaJob == nil, ready else { return }
        let job = MediaProcess()
        let folder = extras.folder
        mediaJob = job
        taskName = "추출 중 · " + t.title
        taskProgress = 0
        Task {
            defer {
                mediaJob = nil
                taskName = nil
            }
            do {
                let file = try await Task.detached(priority: .userInitiated) {
                    try mode.export(t, from: from, to: to, destination: url, folder: folder, job: job) { fraction in
                        Task { @MainActor in if self.mediaJob === job { self.taskProgress = fraction } }
                    }
                }.value
                if !tracks.contains(where: { $0.url.standardizedFileURL == file.url.standardizedFileURL }) {
                    tracks.append(file); lyricJobs.auto([file])
                }
                record("음원 추출", url.lastPathComponent)
                notice = "\(url.lastPathComponent) 저장 및 보관함 추가 완료"
                if request == nil && editing == nil && (file.lyrics.isEmpty || file.artwork == nil) {
                    request = MediaRequest(kind: .match, tracks: [file])
                }
            } catch { if !job.cancelled { self.error = error.localizedDescription } }
        }
    }
    /// Fills what is missing. With `scenes`, videos get a picture of their own instead of one found online.
    func match(_ items: [Track], covers wanted: Bool, words: Bool, scenes: Bool) {
        guard mediaJob == nil, ready else { return }
        let job = MediaProcess()
        let folder = extras.folder
        mediaJob = job
        taskProgress = 0
        taskName = "준비 중…"
        Task {
            var covers = 0
            for (index, t) in items.enumerated() where wanted {
                let offline = scenes && t.video == true
                if job.cancelled { break }
                taskName = "\(index+1)/\(items.count) · " + t.title
                taskProgress = Double(index) / Double(items.count)
                let (image, _) = await MediaLookup.find(t, mode: offline ? .frame : .art, folder: folder, job: job)
                var used = false
                defer { if !used, let image { try? FileManager.default.removeItem(at: image) } }
                guard !job.cancelled, var live = track(t.id), live.title == t.title, live.artist == t.artist,
                    live.url == t.url
                else { continue }
                if let image, live.artwork == nil {
                    live.artwork = image
                    covers += 1
                    used = true
                }
                if used { updateTrack(live) }
                if !offline && index + 1 < items.count { try? await Task.sleep(nanoseconds: 1_100_000_000) }
            }
            if words && !job.cancelled {lyricJobs.enqueue(items,.fill)}
            notice = [wanted ? "표지 \(covers)개 적용" : nil, words && !job.cancelled ? "가사는 가사 관리에서 찾는 중" : nil,
                job.cancelled ? "중단됨" : nil].compactMap { $0 }.joined(separator: " · ")
            taskName = nil
            mediaJob = nil
        }
    }
    func shutdownStudio() {
        clockwork.stop(); party.stop()
        phone.stop()
        checkpoint(pausing: true)
        singleJob?.cancel()
        scanJob?.cancel()
        mediaJob?.cancel()
        extras.flush()
    }
}

struct PortableQueue: Codable {
    struct Entry: Codable {
        let title, artist: String
        let ms: Int
        let lyrics: String?
        let favorite: Bool?
    }
    let schema, name: String
    let items: [Entry]
    let play, position: Int

    static func key(_ title: String, _ artist: String) -> String {
        [title, artist].map { $0.lowercased().filter { !$0.isWhitespace } }.joined(separator: "\n")
    }
    static func read(_ raw: Data) -> PortableQueue? {
        guard raw.count <= 2_000_000, let data = try? JSONDecoder().decode(PortableQueue.self, from: raw),
              data.schema == "coolplayer.exchange.1", data.items.count <= 5000 else { return nil }
        return data
    }
}

extension MusicStore {
    func exportAndroid(_ single: Bool) {
        guard ready else { return }
        let songs = single ? current.map { [$0] } ?? [] : queue.compactMap { track($0) }
        guard (1...5000).contains(songs.count) else {
            error = "먼저 1~5,000곡의 재생 대기열을 준비하세요."
            return
        }
        let panel = NSSavePanel()
        panel.allowedContentTypes = [.json]
        panel.nameFieldStringValue = "CoolPlayer.json"
        let extra = NSButton(checkboxWithTitle: "가사와 즐겨찾기도 포함", target: nil, action: nil)
        extra.sizeToFit()
        panel.accessoryView = extra
        guard panel.runModal() == .OK, let url = panel.url else { return }
        guard let data = portable("Mac", songs, words: extra.state == .on) else { error = "교환 파일은 최대 2 MB입니다."; return }
        do { try data.write(to: url, options: .atomic) } catch { self.error = error.localizedDescription }
    }

    /// Titles, singers and lengths of the songs, never the music itself.
    func portable(_ name: String, _ songs: [Track], words: Bool) -> Data? {
        guard (1...5000).contains(songs.count) else { return nil }
        let items = songs.map { song in
            PortableQueue.Entry(title: song.title, artist: song.artist, ms: Int((max(0, min(1e9, song.duration)) * 1000).rounded()),
                                lyrics: words ? song.lyrics : nil, favorite: words ? song.favorite : nil)
        }
        let at = songs.firstIndex { $0.id == currentID } ?? -1
        let value = PortableQueue(schema: "coolplayer.exchange.1", name: name, items: items, play: at,
                                  position: at < 0 ? 0 : Int(max(0, min(1e9, position)) * 1000))
        guard let data = try? JSONEncoder().encode(value), data.count <= 2_000_000 else { return nil }
        return data
    }

    /// The songs here that a list from the phone means: same title and singer, length within two seconds.
    func matches(_ data: PortableQueue) -> [(Track, PortableQueue.Entry, Int)] {
        let byName = Dictionary(grouping: tracks) { PortableQueue.key($0.title, $0.artist) }
        return data.items.enumerated().compactMap { i, entry in
            let near = (byName[PortableQueue.key(entry.title, entry.artist)] ?? []).filter {
                entry.ms > 0 && $0.duration > 0 && abs($0.duration * 1000 - Double(entry.ms)) <= 2000
            }
            return near.count == 1 ? (near[0], entry, i) : nil
        }
    }

    func importAndroid() {
        guard ready else { return }
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.json]
        guard panel.runModal() == .OK, let url = panel.url else { return }
        do {
            let file = try FileHandle(forReadingFrom: url)
            defer { try? file.close() }
            guard let data = PortableQueue.read(try file.read(upToCount: 2_000_001) ?? Data()) else {
                self.error = "교환 파일 형식을 확인하세요."
                return
            }
            offer(data)
        } catch { self.error = error.localizedDescription }
    }

    /// Asks what to do with a list from the phone. Nothing changes before that.
    func offer(_ data: PortableQueue) {
        let found = matches(data)
        guard !found.isEmpty else { error = "휴대폰이 보낸 곡 중 이 Mac에 있는 곡이 없습니다."; return }
        let songs = found.map(\.0), resume = found.first { $0.2 == data.play }?.0
        let extras = data.items.contains { $0.favorite != nil || $0.lyrics != nil }
        let prompt = NSAlert()
        prompt.messageText = "휴대폰에서 ‘\(data.name.prefix(60))’을(를) 받았습니다"
        prompt.informativeText = "\(found.count)곡이 이 Mac에 있습니다." + (found.count == data.items.count ? "" : " \(data.items.count - found.count)곡은 찾지 못해 뺍니다.")
        if extras {
            prompt.showsSuppressionButton = true
            prompt.suppressionButton?.title = "즐겨찾기와 빠진 가사도 받기"
            prompt.suppressionButton?.state = .on
        }
        if let resume, data.items.count == 1 {
            prompt.messageText = "휴대폰에서 듣던 곡을 이어서 들을까요?"
            prompt.informativeText = resume.title + " · " + clockText(Double(data.position) / 1000)
        }
        let single = resume != nil && data.items.count == 1
        prompt.addButton(withTitle: single ? "이어서 재생" : "재생목록으로 저장")
        prompt.addButton(withTitle: "취소")
        if resume != nil && !single { prompt.addButton(withTitle: "듣던 곳부터 재생") }
        let response = prompt.runModal()
        guard response != .alertSecondButtonReturn else { return }
        if extras, prompt.suppressionButton?.state == .on { adopt(found.map { ($0.0, $0.1) }) }
        if let resume, single || response == .alertThirdButtonReturn {
            play(resume, context: songs)
            if currentID == resume.id { seek(min(duration, max(0, Double(data.position) / 1000))) }
            return
        }
        playlists.append(Playlist(name: "휴대폰 · " + String(data.name.prefix(100)), trackIDs: songs.map(\.id)))
        persist()
    }

    /// Adds hearts and fills empty lyrics; nothing that is here already is replaced.
    func adopt(_ found: [(Track, PortableQueue.Entry)]) {
        let sent = Dictionary(found.map { ($0.0.id, $0.1) }, uniquingKeysWith: { a, _ in a })
        var edited = tracks
        for i in edited.indices {
            guard let item = sent[edited[i].id] else { continue }
            if item.favorite == true { edited[i].favorite = true }
            if edited[i].needsWords, !edited[i].lyricProtected, let text = item.lyrics, !text.isEmpty, text.utf8.count <= 250_000 {
                edited[i].manualLyric(text)
            }
        }
        tracks = edited
        persist()
    }
}
