#if COOLPLAYER_TEST
  import SwiftUI
  import Foundation

  extension MacRegression {
    static func lyricTests(_ root: URL) async throws {
      var checks = 0
      func check(_ value: Bool, _ label: String) throws {
        guard value else { throw ToolFailure(message: "가사 검사 실패 · " + label) }
        checks += 1
      }
      let fixture = root.appendingPathComponent("demo/Blue-Hour.flac")
      let raw = "[00:01.10]테스트 첫째 줄입니다.\n[00:05.55]테스트 둘째 줄입니다."
      var t = Track(url: fixture, title: "Sample", artist: "Singer", album: "Album", duration: 60)
      let plain = LyricQuality.body(raw)
      try check(LyricQuality("", 60).kind == .none, "empty")
      try check(LyricQuality("   \n", 60).kind == .none, "whitespace")
      try check(LyricQuality(plain, 60).kind == .plain, "plain")
      try check(LyricQuality(raw, 60).kind == .timed, "timed")
      try check(LyricQuality(raw + "\ntranslation", 60).kind == .partial, "mixed time")
      try check(
        LyricQuality.display(raw + "\ntranslation").last?.text.hasSuffix("\ntranslation") == true,
        "preserve translation")
      for bad in [
        "[00:90]bad", "[00:04]a\n[00:01]b", "[00:01]a\n[00:01]b", "[99:00]a\n[99:04]b", "[ar:name]",
        "[00:01]",
      ] {
        try check(LyricQuality(bad, 60).kind == .bad, "invalid timing " + bad)
      }
      for pair in [
        ("싸이 (PSY)", "PSY"), ("TWICE (트와이스)", "트와이스"), ("YOASOBI", "요아소비"), ("요네즈 켄시", "米津玄師"),
        ("우즈", "WOODZ"), ("10cm", "십센치"),
      ] {
        try check(LyricMatch.sameArtist(pair.0, pair.1), pair.0)
      }
      for pair in [
        ("마지막 장면 (feat. 이성경)", "LAST SCENE", "싸이 (PSY)"), ("세븐틴", "セブンティーン", "요아소비"),
        ("밤을 달리다", "夜に駆ける", "YOASOBI"), ("Drowning (Drowning)", "Drowning", "WOODZ"),
      ] {
        try check(LyricMatch.sameTitle(pair.0, pair.1, pair.2), pair.0)
      }
      try check(!LyricMatch.sameTitle("First (OST)", "Second (OST)", "Singer"), "OST")
      try check(LyricMatch.near("RIS OUT", "IRIS OUT") && !LyricMatch.near("밤", "봄"), "typo")
      var alias = t
      alias.artist = "요아소비"
      alias.title = "밤을 달리다"
      alias.album = "夜に駆ける - From THE FIRST TAKE"
      try check(LyricMatch.query(alias).title == alias.album, "first take")
      alias.title = "01. Singer - Blue-Green"
      alias.artist = ""
      alias.album = ""
      try check(
        LyricMatch.query(alias).title == "Blue-Green" && LyricMatch.query(alias).artist == "Singer",
        "filename")
      let result = LyricsResult(
        id: 1, trackName: "Sample", artistName: "Singer", albumName: "Album", duration: 60,
        syncedLyrics: raw, plainLyrics: nil)
      try check(LyricMatch.contains(result, title: "Sample", artist: ""), "title only")
      try check(!LyricMatch.contains(result, title: "Singer", artist: ""), "no artist leak")
      try check(!LyricMatch.contains(result, title: "Album", artist: ""), "no album leak")
      try check(LyricMatch.contains(result, title: "", artist: "Singer"), "artist only")
      try check(LyricsService.matches(result, track: t), "exact")
      for variant in [
        "Live", "Cover", "Karaoke", "English Version", "Japanese Ver.", "Remix", "Inst.",
        "Acoustic", "From THE FIRST TAKE",
      ] {
        var changed = t
        changed.title += " (" + variant + ")"
        try check(!LyricsService.matches(result, track: changed), variant)
      }
      var changed = t
      changed.duration += 3
      try check(!LyricsService.matches(result, track: changed), "duration")
      try check(
        LyricLookup.validID("KRABC0123456") && !LyricLookup.validID("/private/track.mp3"), "ISRC")
      try check(
        LyricLookup.recording(["musicbrainz_trackid": "12345678-aaaa-bbbb-cccc-000000000000"])
          != "", "MBID")
      let audioOnly = LyricSearchIndex([])
      let mock: (URLRequest) throws -> Data = { request in
        let url = request.url!
        precondition(
          !url.absoluteString.contains("Blue-Hour") && !url.absoluteString.contains("/private/"))
        if url.host == "lrclib.net" {
          return try JSONSerialization.data(withJSONObject: [
            [
              "id": 1, "trackName": "Sample", "artistName": "Singer", "duration": 60,
              "plainLyrics":
                "Sample text for testing a first provider with no synchronized time metadata.",
            ]
          ])
        }
        if url.host == LyricGate.bugs { throw ToolFailure(message: "서비스 요청 제한") }
        if url.path == "/api/cloudsearch/pc" {
          return Data(
            #"{"code":200,"result":{"songCount":1,"songs":[{"id":55,"name":"Sample","ar":[{"name":"Singer"}],"dt":60000}]}}"#
              .utf8)
        }
        if url.path == "/api/song/lyric" {
          return try JSONSerialization.data(withJSONObject: ["code": 200, "lrc": ["lyric": raw]])
        }
        return Data("{}".utf8)
      }
      try await LyricNetwork.$response.withValue(mock) {
        let hit = try await LyricLookup.resolve(t, refresh: true, index: audioOnly)
        try check(hit.source == "NetEase:55" && !hit.review, "timed before plain")
        var rejected = t
        rejected.linkInfo.rejected.insert(hit.source)
        let alternative = try await LyricLookup.resolve(rejected, refresh: true, index: audioOnly)
        try check(alternative.source == "LRCLIB:1", "rejected source")
        let only = await LyricLookup.manual("Sample", "", page: 0)
        try check(only.results.count == 2, "two providers")
      }
      // One box reads a title, a singer or both, in either order.
      var typed = Track(url: root, title: "좋은 날", artist: "아이유", duration: 200)
      func read(_ text: String) -> String {
        LyricLookup.terms(text, typed).map { $0.title + "|" + $0.artist } ?? "-"
      }
      try check(read("좋은 날 아이유") == "좋은 날|아이유" && read("아이유  좋은날") == "좋은 날|아이유", "both")
      try check(read("아이유") == "|아이유" && read("좋은날") == "좋은 날|", "one of them")
      try check(read("Good Day 아이유") == "Good Day|아이유" && read("아이유 Good Day") == "Good Day|아이유", "own singer")
      try check(read("밤편지 IU") == "밤편지|IU" && read("PSY 연예인") == "연예인|PSY" && read("YOASOBI") == "|YOASOBI", "known singers")
      try check(read("모르는 가수 노래") == "-", "nothing to go by")
      typed.artist = ""
      try check(read("좋은 날") == "좋은 날|", "no singer")
      let shelf: @Sendable (URLRequest) throws -> Data = { request in
        guard request.url?.host == "lrclib.net" else { return Data("{}".utf8) }
        let rows: [[String: Any]] = [
          ["id": 1, "trackName": "다른 곡", "artistName": "다른 가수", "duration": 90, "plainLyrics": "가"],
          ["id": 2, "trackName": "Demo", "artistName": "다른 가수", "duration": 60, "plainLyrics": "나"],
          ["id": 3, "trackName": "Demo", "artistName": "Singer", "duration": 60, "plainLyrics": "다"],
        ]
        return try JSONSerialization.data(withJSONObject: rows)
      }
      try await LyricNetwork.$response.withValue(shelf) {
        let song = Track(url: root, title: "Demo", artist: "Singer", duration: 60)
        let loose = await LyricLookup.find("아무 말이나 적기", song, page: 0)
        try check(loose.results.map(\.id) == [3, 2, 1] && loose.failures.isEmpty, "best fit first")
        let named = await LyricLookup.find("singer demo", song, page: 0)
        try check(named.results.map(\.id) == [3], "title and singer")
        let empty = await LyricLookup.find("   ", song, page: 0)
        try check(empty.results.isEmpty && !empty.more, "empty box")
      }
      let silent: @Sendable (URLRequest) throws -> Data = { _ in throw URLError(.timedOut) }
      try await LyricNetwork.$response.withValue(silent) {
        let song = Track(url: root, title: "Demo", artist: "Singer", duration: 60)
        let batch = await LyricLookup.find("Demo", song, page: 0)
        try check(batch.results.isEmpty && !batch.failures.isEmpty, "no connection")
      }
      let other = Track(
        url: root.appendingPathComponent("Gap.flac"), title: "Demo", duration: 5, lyrics: "하나\n둘\n셋"
      )
      let draft = try LyricDraft.estimate(other)
      try check(
        draft.review && LyricsParser.parse(draft.text).count == 3
          && LyricQuality(draft.text, 5).kind == .timed, "draft")
      let folder = root.appendingPathComponent("lyric-db")
      let store = MusicStore(folder: folder)
      let settings = AppSettings(defaults: nil)
      settings.volume = 0
      store.settings = settings
      try await waitFor("lyric library ready") { store.ready }
      let jobs = store.lyricJobs
      let sidecar = root.appendingPathComponent("lyric-test.lrc")
      try raw.write(to: sidecar, atomically: true, encoding: .utf8)
      t.linkInfo.link = sidecar
      var lock = other
      lock.linkInfo.locked = true
      var original = Track(url: fixture, title: "Text track", duration: 60, lyrics: plain)
      original.details = SongDetails(translation: "translation", phonetics: "phonetics")
      store.tracks = [t, lock, original]
      store.playlists = [Playlist(name: "Pilot", trackIDs: [t.id])]
      let ok: Bool = await withCheckedContinuation { c in store.persist { c.resume(returning: $0) }
      }
      try check(ok, "initial save")
      let report = LyricAudit([t, t, lock, original])
      try check(
        report.fill == [t.id] && report.upgrade == [original.id]
          && report.groups["잠금"] == [lock.id], "audit")
      let old = LyricProposal(t, LyricHit(result, raw))
      jobs.pause()
      jobs.enqueue([t, t, lock, original], .fill)
      try await waitFor("persisted paused queue") { jobs.pending == 1 }
      store.extras.flush()
      let loaded = LyricJobs(ExtrasDisk(folder))
      try check(loaded.pending == 1 && loaded.prefs.paused, "paused queue reload")
      jobs.resume()
      try await waitFor("batch save") { !jobs.running && jobs.pending == 0 }
      try check(
        store.track(t.id)?.lyrics == raw && jobs.items[t.id]?.state == .saved, "batch sidecar")
      try check(store.track(lock.id) == lock && store.track(original.id) == original, "guard")
      try check(!old.matches(store.track(t.id)!), "stale")
      do {
        try await jobs.accept(old, manual: true)
        throw ToolFailure(message: "stale overwrote edit")
      } catch { try check(store.track(t.id)?.linkInfo.manual == false, "blocked stale") }
      jobs.enqueue([store.track(t.id)!], .undo)
      try await waitFor("undo") { !jobs.running && store.track(t.id)?.lyrics == "" }
      try check(store.track(t.id)?.linkInfo.link == sidecar, "link restore")
      let manual = LyricProposal(original, LyricHit(result, raw))
      try await jobs.accept(manual, manual: true)
      let saved = store.track(original.id)!
      try check(
        saved.linkInfo.manual && saved.linkInfo.title == "Sample" && saved.title == "Text track",
        "manual link")
      try check(
        saved.info.translation == "translation" && saved.info.phonetics == "phonetics",
        "translation/phonetics")
      try check(jobs.versions(original.id).count == 1, "journal")
      try await jobs.restore(saved, jobs.versions(original.id)[0])
      try check(store.track(original.id)?.lyrics == plain, "restore")
      let reopened = MusicStore(folder: folder)
      try await waitFor("reopen") { reopened.ready }
      try check(
        reopened.playlists.first?.trackIDs == [t.id]
          && reopened.track(original.id)?.lyrics == plain, "reopen")
      try check(try String(contentsOf: sidecar, encoding: .utf8) == raw, "sidecar unchanged")
      let item = LyricItem(
        id: original.id, run: "test-upgrade", op: .upgrade, stamp: original.lyricStamp,
        file: original.lyricFileStamp)
      var reference = original
      reference.linkInfo.title = "Sample"
      reference.linkInfo.artist = "Singer"
      store.tracks.append(
        Track(url: fixture, title: "Other", artist: "Singer", duration: 60, lyrics: plain))
      store.edit(original.id) { $0.linkInfo = reference.linkInfo }
      let target = LyricItem(
        id: original.id, run: item.run, op: item.op, stamp: reference.lyricStamp,
        file: reference.lyricFileStamp)
      try await LyricNetwork.$response.withValue(mock) {
        let state = try await jobs.process(target, index: audioOnly)
        try check(
          state.0 == .review && store.track(original.id)?.lyrics == plain,
          "review existing unknown source")
        let stale = try await jobs.process(item, index: audioOnly)
        try check(stale.0 == .skipped, "stale queued item")
        var auto = t
        auto.id = UUID()
        auto.lyrics = plain
        auto.linkInfo.link = nil
        auto.linkInfo.source = "LRCLIB:1"
        store.tracks.append(auto)
        let ready = LyricItem(
          id: auto.id, run: "auto", op: .upgrade, stamp: auto.lyricStamp, file: auto.lyricFileStamp)
        let upgraded = try await jobs.process(ready, index: audioOnly)
        try check(
          upgraded.0 == .saved && store.track(auto.id)?.linkInfo.batch == "auto", "verified upgrade"
        )
        let txt = store.track(auto.id)?.lyrics ?? ""
        try check(
          LyricQuality.body(txt) == plain && LyricQuality(txt, 60).kind == .timed,
          "same body retained")
      }
      let typo = Track(url: fixture, title: "RIS OUT", artist: "米津玄師", duration: 60)
      try await LyricNetwork.$response.withValue({ request in
        if request.url!.host == "lrclib.net" {
          return try JSONSerialization.data(withJSONObject: [
            [
              "id": 123, "artistName": "米津玄師", "trackName": "IRIS OUT", "duration": 60,
              "syncedLyrics": raw,
            ]
          ])
        }
        return Data("{}".utf8)
      }) {
        let hit = try await LyricLookup.resolve(typo, refresh: true, index: audioOnly)
        try check(hit.review && hit.title == "IRIS OUT", "typo review")
      }
      // Listed abroad under another title: the store names it, the words or a person confirm it.
      let asked = AskedHosts()  // several services are asked at the same moment
      func abroad(_ words: String, store: Bool = true) -> (URLRequest) throws -> Data {
        { request in
          let url = request.url!
          asked.add(url.host!)
          if url.host == "itunes.apple.com" {
            precondition(!url.absoluteString.contains("60"), "only words are sent")
            if !store { throw ToolFailure(message: "서비스 요청 제한") }
            return Data(
              #"{"results":[{"trackName":"Paper Lantern (Instrumental)","artistName":"Hana Kim","trackTimeMillis":60000},{"trackName":"Paper Lantern","artistName":"Hana Kim","trackTimeMillis":60400}]}"#
                .utf8)
          }
          if url.host == "music.163.com" { return Data(#"{"code":200,"result":{"songs":[]}}"#.utf8) }
          if [LyricGate.bugs, "musicbrainz.org"].contains(url.host!) { throw ToolFailure(message: "서비스 요청 제한") }
          guard url.absoluteString.contains("Paper") else { return Data("[]".utf8) }
          return try JSONSerialization.data(withJSONObject: [
            [
              "id": 900, "artistName": "Hana Kim", "trackName": "Paper Lantern", "duration": 60.4,
              "syncedLyrics": words,
            ]
          ])
        }
      }
      let lantern = Track(url: fixture, title: "종이 등불", artist: "김하나", duration: 60)
      let naming = "[00:01.10]작은 종이 등불 하나를 켜 두고 기다립니다.\n[00:05.55]시험을 위해 지은 둘째 줄입니다."
      try await LyricNetwork.$response.withValue(abroad(naming)) {
        let hit = try await LyricLookup.resolve(lantern, refresh: true, index: audioOnly)
        try check(hit.source == "LRCLIB:900" && !hit.review, "international title")
        let manual = await LyricLookup.manual("종이 등불", "김하나", page: 0)
        try check(manual.results.map(\.id) == [900] && manual.failures.isEmpty, "manual international title")
        var latin = lantern
        latin.title = "Quiet Harbor"
        latin.artist = "Singer"
        asked.clear()
        let nothing = try await LyricLookup.released(latin)
        try check(nothing == nil && asked.hosts.isEmpty, "no question for international tags")
        var longer = lantern
        longer.duration = 90
        do {
          _ = try await LyricLookup.resolve(longer, refresh: true, index: audioOnly)
          throw ToolFailure(message: "가사 검사 실패 · another length is another song")
        } catch {
          // MusicBrainz is busy here as well. That is no reason to try the song again and again.
          try check(error.localizedDescription == "일치 후보 없음", "a miss is final: \(error.localizedDescription)")
        }
      }
      try await LyricNetwork.$response.withValue(abroad(raw)) {
        let hit = try await LyricLookup.resolve(lantern, refresh: true, index: audioOnly)
        try check(hit.review && hit.reason.hasPrefix("다른 언어 제목"), "without proof a person decides")
      }
      try await LyricNetwork.$response.withValue(abroad(raw, store: false)) {
        do {
          _ = try await LyricLookup.resolve(lantern, refresh: true, index: audioOnly)
          throw ToolFailure(message: "가사 검사 실패 · store pause")
        } catch { try check(error.localizedDescription.contains("서비스 연결 실패"), "a busy store is asked again") }
      }
      // One service after the other, whatever happens to the ones before.
      var open = true
      func order(_ request: URLRequest) throws -> Data {
        let url = request.url!
        asked.add(url.host!)
        if url.host == "lrclib.net" { return Data("[]".utf8) }
        if url.host == LyricGate.netease { return Data(#"{"code":200,"result":{"songs":[]}}"#.utf8) }
        guard url.host == LyricGate.bugs else { return Data("{}".utf8) }
        if !open { throw ToolFailure(message: "서비스 요청 제한") }
        if url.path.hasPrefix("/track/") { return Data("<th>재생 시간</th><td>1:00</td>".utf8) }
        if url.path.hasPrefix("/player/lyrics/T/") {
          return try JSONSerialization.data(withJSONObject: [
            "lyrics": "1.1|작은 종이 등불 하나를 켜 두고 기다립니다.＃5.5|시험을 위해 지은 둘째 줄입니다."
          ])
        }
        return Data(#"<tr trackId="77"><a track_title="종이 등불" artist_disp_nm="김하나"></a></tr>"#.utf8)
      }
      try await LyricNetwork.$response.withValue(order) {
        asked.clear()
        let hit = try await LyricLookup.resolve(lantern, refresh: true, index: audioOnly)
        try check(
          hit.source == "벅스:77" && !hit.review && LyricsParser.parse(hit.text).count == 2
            && asked.hosts.firstIndex(of: LyricGate.bugs)! > asked.hosts.lastIndex(of: LyricGate.netease)!,
          "the last service fills in")
        let manual = await LyricLookup.manual("종이 등불", "김하나", page: 0)
        try check(manual.results.map(\.id) == [77] && manual.failures.isEmpty, "by hand as well")
        open = false
        do {
          _ = try await LyricLookup.resolve(lantern, refresh: true, index: audioOnly)
          throw ToolFailure(message: "가사 검사 실패 · nothing to find")
        } catch {
          try check(error.localizedDescription == "일치 후보 없음", "its refusal is not the song's fault")
        }
      }
      try check(
        LyricOrigin.shown("NetEase:55 · 동기화") == "온라인 검색 · 동기화"
          && LyricOrigin.shown("서비스 연결 실패 · LRCLIB 연결 실패") == "서비스 연결 실패 · 가사 서비스 연결 실패"
          && LyricOrigin.shown("직접 편집") == "직접 편집", "no service names on screen")
      try check(LyricGate.pace(LyricGate.store) >= 3 && LyricGate.pace("lrclib.net") < 1, "pace")
      var named = t
      named.linkInfo.recording = "KRABC0123456"
      try await LyricNetwork.$response.withValue({ request in
        guard request.url?.host == "musicbrainz.org" else {
          throw ToolFailure(message: "wrong service")
        }
        return Data(
          #"{"recordings":[{"score":100,"title":"Verified","length":60000,"artist-credit":[{"name":"Singer"}]}]}"#
            .utf8)
      }) {
        let title = try await LyricLookup.original(named)
        try check(title == "Verified", "recording identifier lookup")
      }
      jobs.pause()
      jobs.enqueue([t], .check)
      try await waitFor("cancel pending") { jobs.pending == 1 }
      jobs.cancel()
      try check(jobs.pending == 0 && jobs.items[t.id]?.state == .cancelled, "cancel")
      let center = NSHostingView(rootView: LyricCenter(store, LyricPanelRequest(song: t.id)))
      center.layoutSubtreeIfNeeded()
      try check(center.fittingSize.width == 910, "center layout")
      let compare = NSHostingView(rootView: LyricCompare(s: store, proposal: manual))
      compare.layoutSubtreeIfNeeded()
      try check(compare.fittingSize.width == 780, "compare layout")
      print("PASS Mac lyric management \(checks) checks. Local files and stub services only.")
    }
  }
#endif

final class AskedHosts: @unchecked Sendable {
  private let lock = NSLock()
  private var list = [String]()
  var hosts: [String] { lock.withLock { list } }
  func add(_ host: String) { lock.withLock { list.append(host) } }
  func clear() { lock.withLock { list = [] } }
}
