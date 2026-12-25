import AppKit
import SwiftUI
import AVFoundation
import Foundation

@main @MainActor
struct MacRegression {
    static let fm = FileManager.default
    static func waitFor(_ label: String, _ condition: () -> Bool) async throws {
        for _ in 0..<500 {
            if condition() { return }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        throw ToolFailure(message: "Timed out waiting for \(label)")
    }

    static func save(_ disk: LibraryDisk, _ snapshot: LibrarySnapshot) async throws {
        try await withCheckedThrowingContinuation { continuation in
            disk.save(snapshot) { continuation.resume(with: $0) }
        }
    }

    static func storage(_ root: URL) async throws {
        let legacy = root.appendingPathComponent("Soriq")
        try fm.createDirectory(at: legacy, withIntermediateDirectories: true)
        let a = Track(url: root.appendingPathComponent("A.flac"), title: "A", lyrics: "가사", favorite: true)
        let b = Track(url: root.appendingPathComponent("B.flac"), title: "B")
        let list = Playlist(name: "순서", trackIDs: [b.id, a.id])
        let value = LibrarySnapshot(tracks: [a, b], playlists: [list], history: [])
        let json = try JSONEncoder().encode(value)
        try json.write(to: legacy.appendingPathComponent("library.json"))
        let folder = root.appendingPathComponent("library")
        let primary = folder.appendingPathComponent("library.json")
        let disk = LibraryDisk(folder: folder, previous: legacy)
        var loaded = try await disk.load()
        precondition(loaded.tracks == [a, b])
        disk.markPlayed(a.id, at: Date()) { result in try! result.get() }
        disk.flush()
        precondition(try! Data(contentsOf: primary) == json)
        loaded = try await disk.load()
        precondition(loaded.tracks.first?.lastPlayed != nil)
        try await save(disk, loaded)
        var newer = loaded
        newer.history.append(Activity(title: "new", detail: ""))
        try await save(disk, newer)
        let broken = Data(json.prefix(19))
        try broken.write(to: primary)
        do { _ = try await disk.load(); fatalError("Accepted truncated JSON") } catch {}
        do { try await save(disk, value); fatalError("Overwrote damaged original") } catch {}
        precondition(try! Data(contentsOf: primary) == broken)
        let restored = try await disk.load(restore: true)
        precondition(restored.tracks == loaded.tracks && restored.playlists[0].trackIDs == list.trackIDs)
        let retained = try fm.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil).first { $0.lastPathComponent.hasPrefix("library.preserved-") }
        precondition(try! Data(contentsOf: retained!) == broken)
        var duplicate = loaded
        duplicate.tracks.append(a)
        do { try await save(disk, duplicate); fatalError("Accepted duplicate ID") } catch {}
        let malformed = try JSONEncoder().encode(duplicate)
        try malformed.write(to: primary)
        do { try await save(disk, loaded); fatalError("Ignored external modification") } catch {}
        let store = MusicStore(folder: folder)
        try await waitFor("load error") { !store.loading }
        precondition(!store.ready && store.loadFailure != nil)
        store.persist()
        precondition(try! Data(contentsOf: primary) == malformed)
        store.reload(restore: true)
        try await waitFor("restore") { store.ready }
        precondition(store.tracks == loaded.tracks && store.playlists.first?.trackIDs == list.trackIDs)
        let backup = folder.appendingPathComponent("library.backup.json")
        try fm.moveItem(at: backup, to: folder.appendingPathComponent("saved.json"))
        try fm.createDirectory(at: backup, withIntermediateDirectories: false)
        let before = try Data(contentsOf: primary)
        store.toggleFavorite(a.id)
        try await waitFor("write failure") { store.saveFailure != nil }
        precondition(try! Data(contentsOf: primary) == before)
        try fm.removeItem(at: backup)
        store.persist()
        try await waitFor("write retry") { store.saveFailure == nil }
        let reopened = try await LibraryDisk(folder: folder).load()
        precondition(!reopened.tracks[0].favorite && reopened.tracks[0].lyrics == a.lyrics)
        print("PASS migration, recent plays, corruption, backup recovery, duplicate ID, external change, failed write and retry")
    }

    static func order() {
        for count in [1, 2, 15] {
            let ids = (0..<count).map { _ in UUID() }
            for _ in 0..<100 {
                var plan = PlaybackOrder()
                var current = ids[0]
                plan.reset(queue: ids, current: current)
                var seen = Set([current])
                for _ in 1..<count {
                    let next = plan.next(queue: ids, current: current, repeatAll: false)!
                    precondition(seen.insert(next).inserted)
                    current = next
                }
                precondition(plan.next(queue: ids, current: current, repeatAll: false) == nil)
                seen.removeAll()
                for _ in 0..<count {
                    let next = plan.next(queue: ids, current: current, repeatAll: true)!
                    precondition(count == 1 || current != next)
                    precondition(seen.insert(next).inserted)
                    current = next
                }
                plan.reset(queue: ids, current: current)
                precondition(plan.previous(current: current) == nil)
            }
        }
        print("PASS 300 shuffle cycles with and without repeat")
    }

    static func playback(_ root: URL) async throws {
        let folder = root.appendingPathComponent("player")
        let store = MusicStore(folder: folder)
        try await waitFor("empty library") { store.ready }
        let preferences = AppSettings(defaults: nil)
        preferences.volume = 0
        store.settings = preferences
        let short = root.appendingPathComponent("demo/Short.flac")
        let long = root.appendingPathComponent("demo/Blue-Hour.flac")
        let items = (0..<5).map { Track(url: long, title: String($0), lyrics: "[00:01]first\n[00:04]second") }
        store.tracks = items
        store.persist()
        for shuffle in [false, true] {
            store.shuffle = shuffle
            for count in [1, 2, 5] {
                let queue = Array(items.prefix(count))
                for mode in 0...2 {
                    store.repeatMode = mode
                    store.play(items[0], context: queue)
                    precondition(store.isPlaying && store.timerRunning)
                    var seen = Set([items[0].id])
                    for _ in 1..<count {
                        store.next(automatic: true)
                        if mode == 2 { precondition(store.currentID == items[0].id) }
                        else { precondition(seen.insert(store.currentID!).inserted) }
                    }
                    store.next(automatic: true)
                    precondition(store.isPlaying == (mode != 0))
                    if mode == 0 { precondition(!store.timerRunning) }
                }
            }
        }
        print("PASS MusicStore 18 combinations of track count, shuffle and repeat")
        store.repeatMode = 0
        preferences.autoAdvance = false
        store.play(items[0], context: items)
        store.next(automatic: true)
        precondition(!store.isPlaying && store.currentID == items[0].id)
        preferences.autoAdvance = true
        store.play(items[0], context: items)
        store.enqueueNext(items[3].id)
        store.next()
        precondition(store.currentID == items[3].id)
        store.previous()
        precondition(store.currentID == items[0].id)
        store.next()
        precondition(store.currentID == items[3].id)
        store.play(items[2], context: [items[2], items[4]])
        store.previous()
        precondition(store.currentID == items[2].id)
        store.shuffle = false
        store.play(items[1], context: items)
        store.dequeue(items[1].id)
        store.next()
        precondition(store.currentID == items[2].id)
        store.togglePlayback()
        precondition(!store.timerRunning)
        store.seek(4.25)
        precondition(store.activeLine == 1)
        preferences.lyricOffset = -1
        precondition(store.activeLine == 0)
        preferences.lyricOffset = 0
        precondition(store.activeLine == 1)
        print("PASS automatic advance disabled and immediate lyric offset change")
        var edited = items[2]
        edited.lyrics = "[00:06]new"
        store.updateTrack(edited)
        precondition(store.activeLine == nil && store.lyrics.first?.text == "new")
        store.remove([edited.id])
        precondition(store.currentID == nil && store.current == nil && !store.isPlaying)
        print("PASS priority, previous, forward, queue reset, removal, idle timer, lyric edit and seek")
        let pair = ["A","B"].map { Track(url: short, title: $0) }
        store.tracks = pair
        store.persist()
        store.shuffle = true
        store.play(pair[0], context: pair)
        try await waitFor("natural end") { !store.isPlaying && store.currentID == pair[1].id }
        precondition(!store.timerRunning && store.position == store.duration)
        store.togglePlayback()
        precondition(store.isPlaying && store.position < store.duration)
        store.togglePlayback()
        print("PASS spontaneous A → B → stop and one-click replay (digital silence)")
    }

    static func library(_ root: URL) async throws {
        let store = MusicStore(folder: root.appendingPathComponent("large"))
        try await waitFor("empty library") { store.ready }
        for count in [1000, 5000, 10000] {
            let tracks = (0..<count).map { Track(url: root.appendingPathComponent("\($0).flac"), title: "song-\($0)") }
            let ids = tracks.reversed().map(\.id)
            let list = Playlist(name: "large", trackIDs: ids)
            store.tracks = tracks
            store.playlists = [list]
            store.playlistID = list.id
            let start = Date()
            precondition(store.visibleTracks.map(\.id) == ids)
            let ms = Int(Date().timeIntervalSince(start) * 1000)
            store.search = "song-\(count-1)"
            precondition(store.visibleTracks.map(\.id) == [ids[0]])
            store.search = ""
            print("PASS reversed playlist + search", count, "tracks, first lookup", ms, "ms")
        }
        let huge = String(repeating: "9", count: 5000)
        let lines = LyricsParser.parse("[offset:\(huge)]\n[\(huge):10]bad\n[00:01.50]a\n[00:01.50]b")
        precondition(lines.count == 2 && LyricsParser.activeIndex(lines, at: 1.5) == 1)
        precondition(clockText(.infinity) == "0:00")
        print("PASS very long timestamps and offsets, duplicate timestamps, nonfinite time")
    }

    static func files(_ root: URL) async throws {
        let store = MusicStore(folder: root.appendingPathComponent("files"))
        try await waitFor("empty library") { store.ready }
        let file = root.appendingPathComponent("demo/Short.flac")
        let link = root.appendingPathComponent("alias.flac")
        try fm.createSymbolicLink(at: link, withDestinationURL: file)
        try "plain".write(to: file.deletingPathExtension().appendingPathExtension("txt"), atomically: true, encoding: .utf8)
        let lrc = file.deletingPathExtension().appendingPathExtension("lrc")
        try "[00:00]short".write(to: lrc, atomically: true, encoding: .utf8)
        store.importURLs([file, file, file.deletingLastPathComponent()])
        try await waitFor("import") { !store.importing }
        store.importURLs([link])
        try await waitFor("alias import") { !store.importing }
        precondition(store.tracks.count == 2)
        var updated = store.tracks.first { $0.url.lastPathComponent == file.lastPathComponent }!
        precondition(updated.lyrics == "[00:00]short")
        let original = try Data(contentsOf: file)
        updated.title = "태그 저장 테스트"
        let cover = root.appendingPathComponent("cover.png")
        _ = try runTool("ffmpeg", ["-v", "error", "-f", "lavfi", "-i", "color=c=red:size=800x800", "-frames:v", "1", cover.path])
        let thumbnail = await ArtworkCache.shared.image(ArtworkKey(url: cover, pixels: 128))
        precondition(thumbnail?.width == 128 && thumbnail?.height == 128)
        updated.artwork = cover
        store.saveSourceMetadata(updated)
        try await waitFor("tag save") { !store.savingMetadata }
        precondition(store.error == nil && store.track(updated.id)?.title == updated.title)
        let backup = file.deletingLastPathComponent().appendingPathComponent("Short.flac.backup.flac")
        precondition(try! Data(contentsOf: backup) == original)
        let tagged = MusicStore.inspect(file, folder: root)
        precondition(tagged.title == updated.title && tagged.artwork != nil)
        func pcm(_ file: URL) throws -> Data {
            try runTool("ffmpeg", ["-v", "error", "-i", file.path, "-map", "0:a:0", "-c:a", "pcm_s32le", "-f", "hash", "-hash", "sha256", "-"])
        }
        precondition(try! pcm(file) == pcm(backup))
        print("PASS thumbnail dimensions, embedded artwork, original backup and audio after tagging")
        store.addConversion([updated])
        store.convert()
        try await waitFor("conversion") { !store.converting }
        precondition(store.jobs[0].status == "완료" && store.jobs[0].progress == 1)
        precondition(store.tracks.last?.codec == "alac" && store.tracks.last?.bitDepth == 24)
        let exported = MusicStore.inspect(store.jobs[0].output!, folder: root)
        precondition(exported.artwork != nil && exported.title == updated.title)
        print("PASS file/folder/symlink deduplication, sidecar priority, original tag backup, ALAC queue and auto-import")
        let worker = ConversionWorker()
        let long = Track(url: root.appendingPathComponent("demo/Blue-Hour.flac"), title: "cancel", duration: 60)
        let cancelled = await Task.detached {
            worker.convert(long, preset: .maximum, folder: root.path) { _ in worker.cancel() }
        }.value
        guard case .failure = cancelled, worker.isCancelled else { fatalError("Ignored cancellation") }
        let names = try fm.contentsOfDirectory(atPath: root.path)
        precondition(!names.contains { $0.hasPrefix(".soriq-") || $0.hasSuffix(".m4a") })
        print("PASS cancellation after receiving conversion progress and cleanup")
    }

    static func screens(_ root: URL) async throws {
        // Exercise the SwiftUI tree offscreen with an isolated data directory and no defaults.
        NSApplication.shared.setActivationPolicy(.prohibited)
        let store = MusicStore(folder: root.appendingPathComponent("screens"))
        let settings = AppSettings(defaults: nil)
        settings.volume = 0
        store.settings = settings
        try await waitFor("screens") { store.ready }
        let item = Track(url: root.appendingPathComponent("demo/Blue-Hour.flac"), title: "화면 확인", lyrics: "[00:00]가사")
        store.tracks = [item]
        store.persist()
        store.play(item)
        store.togglePlayback()
        store.toggleFavorite(item.id)
        store.addConversion([item])
        let queue = store.queue
        store.showPlayerPane(.lyrics)
        precondition(store.page == .nowPlaying && store.playerPane == .lyrics)
        store.showPlayerPane(.queue)
        precondition(store.playerPane == .queue && store.queue == queue)
        store.showPlayerPane(.queue)
        precondition(store.playerPane == .album && store.currentID == item.id)
        store.showPlayerPane(.lyrics)
        store.page = .library
        precondition(store.playerPane == .album && !store.isPlaying)
        print("PASS player lyrics, queue, collapse, playback preservation")
        for page in Page.allCases {
            store.page = page
            let content = ContentView().environmentObject(store).environmentObject(settings)
            let view = NSHostingView(rootView: content)
            view.frame = NSRect(x: 0, y: 0, width: 1240, height: 820)
            view.layoutSubtreeIfNeeded()
            precondition(view.fittingSize.width > 0)
        }
        let editor = NSHostingView(rootView: TrackEditor(track: item).environmentObject(store).environmentObject(settings))
        editor.layoutSubtreeIfNeeded()
        precondition(editor.fittingSize.width > 0)
        print("PASS offscreen SwiftUI layout for all nine pages and track editor")
    }

    static func main() async throws {
        setbuf(stdout, nil)
        let root = URL(fileURLWithPath: CommandLine.arguments[1])
        for name in ["ffmpeg", "ffprobe"] {
            let url = toolURL(name)
            precondition(url.path == root.appendingPathComponent(name).path)
            print("USING", url.resolvingSymlinksInPath().path)
        }
        if ProcessInfo.processInfo.environment["COOLPLAYER_STUDIO_ONLY"] == "1" {
            _ = NSApplication.shared
            NSApplication.shared.setActivationPolicy(.prohibited)
            try await studio(root)
            return
        }
        if ProcessInfo.processInfo.environment["COOLPLAYER_LYRICS_ONLY"] == "1" {
            _ = NSApplication.shared
            NSApplication.shared.setActivationPolicy(.prohibited)
            try await lyricTests(root)
            return
        }
        try runAudioSmokeTests()
        order()
        try await storage(root)
        try await library(root)
        try await files(root)
        try await playback(root)
        try await screens(root)
        try await lyricTests(root)
        try await studio(root)
        try await deskChecks(root)
        print("ALL CHECKS PASSED")
    }
}
