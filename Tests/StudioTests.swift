import AVFoundation
import SwiftUI

extension MacRegression {
    static func renderTest(_ track: Track, profile: Equalizer, gain: Double) throws -> Double {
        // Offline manual rendering never opens the system audio device.
        let p = try SoundEngine(track, volume: 1)
        let format = p.file.processingFormat
        try p.engine.enableManualRenderingMode(.offline, format: format, maximumFrameCount: 4096)
        defer {
            p.stop()
            p.engine.disableManualRenderingMode()
        }
        var settings = SoundOptions()
        settings.enabled = true
        settings.shared = profile
        p.tune(settings, device: OutputDevice(id: "test", name: "QA"), correction: gain)
        precondition(p.play())
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 4096)!
        var total = 0.0
        for _ in 0..<8 {
            let status = try p.engine.renderOffline(4096, to: buffer)
            precondition(status == .success)
            let data = buffer.floatChannelData![0]
            for i in 0..<Int(buffer.frameLength) { total += Double(data[i] * data[i]) }
        }
        return total
    }

    static func studio(_ root: URL) async throws {
        let folder = root.appendingPathComponent("studio")
        let store = MusicStore(folder: folder)
        let prefs = AppSettings(defaults: nil)
        prefs.volume = 0
        store.settings = prefs
        try await waitFor("studio library") { store.ready }
        let movie = root.appendingPathComponent("QA - Concert.mp4")
        let before = try Data(contentsOf: movie)
        store.importURLs([movie, movie])
        try await waitFor("video import") { !store.importing }
        precondition(store.tracks.count == 1)
        let video = store.tracks[0]
        precondition(video.video == true && video.artwork == nil && video.title == "Concert" && video.artist == "QA")
        store.request = nil
        let text = "00:00 QA - One\n[00:04.000] QA - Two\n0:00:08 QA - Three"
        let parts = try Chapters.split(video, text)
        let second = parts[1]
        precondition(parts.count == 3 && second.begin == 4 && second.duration == 4 && second.title == "Two")
        for wrong in ["00:02 a\n00:01 b", "1:60 x", "00:11.999 foo", "00:01 a\n00:01.02 b", "no time"] {
            precondition((try? Chapters.split(video, wrong)) == nil)
        }
        let nested = try Chapters.split(second, "00:01 Subclip")[0]
        precondition(nested.begin == 5 && nested.duration == 3)
        store.commitChapters(parts)
        store.commitChapters(try Chapters.split(video, text))
        precondition(
            store.playlists.count == 1 && store.tracks.count == 4 && store.playlists[0].trackIDs == parts.map(\.id))
        try await phoneChecks(store, root: root, parts: parts)
        var denied = false
        store.saveSourceMetadata(second) { _ in denied = true }
        precondition(denied && !store.savingMetadata)
        print("PASS movie import, timestamp validation, nested chapters, deduplication and shared-source protection")
        let signal = MusicStore.inspect(root.appendingPathComponent("Signal.mp4"), folder: folder)
        let piece = try Chapters.split(signal, text)[1]
        let report = try Analysis.read(piece, job: MediaProcess())
        let gap = try Analysis.read(
            MusicStore.inspect(root.appendingPathComponent("Gap.flac"), folder: folder), job: MediaProcess())
        print("METRICS", report.lufs, report.peak, gap.gaps)
        precondition(abs(report.lufs + 21.1) < 1 && report.peak < 0 && (gap.skipTarget(at: 1.5) ?? 0) > 2.8)
        var options = SoundOptions()
        options.normalize = true
        options.target = -18
        let db = Analysis.correction(piece, options: options, tracks: [piece], measurements: [piece.id: report])
        precondition(db > 2.5 && db < 4.0)
        let tone = MusicStore.inspect(root.appendingPathComponent("Gap.flac"), folder: folder)
        let flat = try renderTest(tone, profile: Equalizer(), gain: 0)
        let leveled = try renderTest(tone, profile: Equalizer(), gain: db)
        var tuned = Equalizer()
        tuned.gain[5] = 6
        tuned.frequencies[5] = 660
        let focused = try renderTest(tone, profile: tuned, gain: 0)
        print("PCM", 10 * log10(leveled / flat), 10 * log10(focused / flat))
        precondition(flat > 0 && abs(10 * log10(leveled / flat) - db) < 0.1 && 10 * log10(focused / flat) > 5.5)
        print("PASS offline PCM gain and 660 Hz EQ boost")
        options.album = true
        let hot = Analysis(lufs: -14, peak: -0.5, bpm: 100, gaps: [])
        let different = Analysis.correction(
            piece, options: options, tracks: [piece, second], measurements: [piece.id: report, second.id: hot])
        precondition(abs(different - db) < 0.01)
        var mate = second
        mate.album = piece.album
        let limited = Analysis.correction(
            piece, options: options, tracks: [piece, mate], measurements: [piece.id: report, second.id: hot])
        precondition(limited <= -0.5)
        var beat = Data()
        for i in 0..<800 {
            var value = Int16(i % 50 == 0 ? 18000 : 0)
            for _ in 0..<80 { withUnsafeBytes(of: &value) { beat.append(contentsOf: $0) } }
        }
        precondition(Analysis.tempo(beat) == 120)
        print("PASS measured LUFS, true peak, per-track and album gain, silence detection, 120 BPM")
        for format in ExportMode.allCases {
            let url = root.appendingPathComponent("cut-\(format.id)").appendingPathExtension(try format.ext(piece))
            let t = try format.export(piece, from: 0, to: 4, destination: url, folder: folder, job: MediaProcess()) {
                _ in
            }
            let decoded = try Analysis.read(t, job: MediaProcess())
            print("EXPORTED", t.codec, t.duration, decoded.lufs)
            precondition(
                abs(t.duration - 4) < 0.15 && !t.isClip && t.video != true && abs(decoded.lufs - report.lufs) < 1)
            if format == .copy {
                let args = ["-map", "0:a:0", "-c:a", "copy", "-f", "hash", "-hash", "sha256", "-"]
                let a = try runTool("ffmpeg", ["-v", "error", "-i", signal.url.path, "-ss", "4", "-t", "4"] + args)
                let b = try runTool("ffmpeg", ["-v", "error", "-i", url.path] + args)
                precondition(a == b)
            }
            let exists = try? format.export(
                piece, from: 0, to: 4, destination: url, folder: folder, job: MediaProcess()
            ) { _ in }
            precondition(exists == nil)
        }
        let failed = MediaProcess()
        failed.cancel()
        let absent = root.appendingPathComponent("cancelled.mp3")
        precondition(
            (try? ExportMode.mp3.export(piece, from: 0, to: 4, destination: absent, folder: folder, job: failed) {
                _ in
            }) == nil && !fm.fileExists(atPath: absent.path))
        let converted = try ConversionWorker().convert(piece, preset: .original, folder: folder.path) { _ in }.get()
        let alac = MusicStore.inspect(converted, folder: folder)
        precondition(abs(alac.duration - 4) < 0.1 && alac.video != true && alac.codec == "alac")
        print("PASS bitstream hash, M4A and MP3 re-decode, cancellation, existing output protection, chapter ALAC")
        let result = Data(
            #"{"results":[{"trackName":"Two","artistName":"Wrong","artworkUrl100":"https://is1-ssl.mzstatic.com/0"},{"trackName":"Two","artistName":"QA","artworkUrl100":"https://is1-ssl.mzstatic.com/100x100bb.jpg","trackTimeMillis":4000}]}"#
                .utf8)
        let url = try MediaLookup.artwork(result, for: second)
        precondition(url?.lastPathComponent == "600x600bb.jpg")
        store.match(parts, covers: true, words: false, scenes: true)
        try await waitFor("offline covers") { store.mediaJob == nil }
        let images = parts.compactMap { store.track($0.id)?.artwork }
        precondition(Set(images).count == 3 && images.allSatisfy { NSImage(contentsOf: $0) != nil })
        store.match(parts, covers: true, words: false, scenes: true)
        try await waitFor("protect covers") { store.mediaJob == nil }
        precondition(images == parts.compactMap { store.track($0.id)?.artwork })
        print("PASS artwork candidate guard and independent offline thumbnails preserved")
        store.options.enabled = true
        store.options.shared = .vocal
        store.options.devices[store.output.id] = .bass
        store.options.presets["QA"] = .vocal
        store.options.cars.insert(store.output.id)
        store.play(second, context: parts)
        guard let p = store.player else { throw ToolFailure(message: store.error ?? "no player") }
        precondition(store.isPlaying && p.volume == 0 && p.eq.bands[0].gain == 5 && !p.eq.bypass)
        precondition(store.options.profile(OutputDevice(id: "other", name: "other")) == .vocal)
        store.page = .sound
        try await Task.sleep(nanoseconds: 240_000_000)
        precondition(store.player === p)
        store.showMovie(second)
        try await waitFor("movie ready") { p.movie?.status == .readyToPlay && store.position > 0.25 }
        precondition(p.movie?.isMuted == true && store.player === p)
        let frames = AVPlayerItemVideoOutput(pixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA
        ])
        p.movie?.currentItem?.add(frames)
        store.togglePlayback()
        store.seek(1.2)
        try await waitFor("video sync") { abs((p.movie?.currentTime().seconds ?? 0) - 5.2) < 0.15 }
        try await waitFor("decoded video frame") {
            guard let time = p.movie?.currentTime(),
                let pixel = frames.copyPixelBuffer(forItemTime: time, itemTimeForDisplay: nil)
            else { return false }
            return CVPixelBufferGetWidth(pixel) == 240 && CVPixelBufferGetHeight(pixel) == 136
        }
        p.movie?.currentItem?.remove(frames)
        print("PASS decoded 240 × 136 video frame at 5.2 s")
        let view = NSHostingView(rootView: NowPlayingView().environmentObject(store).environmentObject(prefs))
        view.frame = NSRect(x: 0, y: 0, width: 840, height: 640)
        view.layoutSubtreeIfNeeded()
        store.page = .library
        precondition(p.movie == nil && store.position == 1.2)
        store.seek(0.3)
        store.markA()
        store.seek(1.1)
        store.markB()
        store.togglePlayback()
        try await Task.sleep(nanoseconds: 1_960_000_000)
        print("LOOP", store.position)
        precondition(
            store.isPlaying && store.currentID == second.id && store.position >= 0.28 && store.position < 1.2)
        store.clearLoop()
        store.measurements[second.id] = gap
        store.options.skip = true
        store.measurements[second.id] = gap
        store.singleJob?.cancel()
        store.seek(1.2)
        try await Task.sleep(nanoseconds: 280_000_000)
        precondition(store.position > 2.8)
        store.options.skip = false
        store.seek(3.7)
        try await waitFor("next chapter") { store.currentID == parts[2].id }
        store.togglePlayback()
        let history = store.listening.songs[second.id]
        precondition(history?.plays == 1 && history?.drive == 1 && (history?.seconds ?? 0) < 4)
        print(
            "PASS player EQ and per-output fallback, video sync/teardown, A-B repeat, silence jump, next chapter and listening time"
        )
        var stats = Listening()
        stats.add(id: second.id, seconds: 4, play: true, complete: true, skip: false, car: true)
        stats.add(
            id: parts[0].id, seconds: 4, play: true, complete: true, skip: false, car: false,
            now: Date().addingTimeInterval(-20 * 86400))
        for kind in Listening.Mix.allCases {
            precondition(!stats.mix(kind, songs: parts, current: second, analysis: [:]).isEmpty, kind.rawValue)
        }
        let destination = root.appendingPathComponent("saved.mp3")
        store.export(second, mode: .mp3, from: 1, to: 3, url: destination)
        try await waitFor("auto import") { store.mediaJob == nil }
        guard let saved = store.tracks.first(where: { $0.url == destination }) else {
            throw ToolFailure(message: store.error ?? "auto import")
        }
        precondition(abs(saved.duration - 2) < 0.12)
        store.request = nil
        store.analyzeAll()
        try await waitFor("scan") { store.scanJob == nil }
        precondition(store.measurements.count == 5, store.scanStatus ?? "bad scan")
        for kind in [MediaPanelKind.split, .export, .match] {
            let sheet = MediaSheet(request: MediaRequest(kind: kind, tracks: [second])).environmentObject(store)
            let host = NSHostingView(rootView: sheet)
            host.layoutSubtreeIfNeeded()
            precondition(host.fittingSize.width > 0)
        }
        for page in [Page.sound, .mixes, .statistics] {
            store.page = page
            let content = ContentView().environmentObject(store).environmentObject(prefs)
            let view = NSHostingView(rootView: content)
            view.frame = NSRect(x: 0, y: 0, width: 1000, height: 680)
            view.layoutSubtreeIfNeeded()
            print("LAYOUT", page, view.fittingSize)
            if let path = ProcessInfo.processInfo.environment["COOLPLAYER_TEST_UI"],
                let rep = view.bitmapImageRepForCachingDisplay(in: view.bounds)
            {
                view.cacheDisplay(in: view.bounds, to: rep)
                try rep.representation(using: .png, properties: [:])?.write(
                    to: URL(fileURLWithPath: path).appendingPathComponent(page.rawValue + ".png"))
            }
        }
        var persisted = false
        store.persist { persisted = $0 }
        try await waitFor("studio save") { persisted }
        store.shutdownStudio()
        let reopened = MusicStore(folder: folder)
        try await waitFor("studio reopen") { reopened.ready }
        precondition(reopened.track(second.id)?.begin == 4 && reopened.track(saved.id)?.codec == "mp3")
        precondition(
            reopened.options.presets["QA"] == .vocal && reopened.listening.songs[second.id]?.plays == 1
                && reopened.measurements.count == 5)
        precondition((try? Data(contentsOf: movie)) == before)
        reopened.clearHistory()
        reopened.shutdownStudio()
        precondition(reopened.listening.songs.isEmpty && reopened.tracks.count == 5)
        print(
            "PASS eight mixes, file registration, analysis cache, three panels, EQ and clip persistence, history reset, source bytes unchanged"
        )
    }
}
