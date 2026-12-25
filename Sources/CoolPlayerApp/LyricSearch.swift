import Foundation
import Network

/// The name this app gives to the services it asks, with the version it was built as.
let clientName = "CoolPlayer/\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "3")"

/// Where lyrics come from is no concern of the listener. The privacy notes name the services.
enum LyricOrigin {
  static let bugs = "벅스", failure = "가사 서비스 연결 실패"
  static func shown(_ text: String) -> String {
    text.replacingOccurrences(
      of: #"(LRCLIB|NetEase|벅스|iTunes|MusicBrainz) 연결 실패"#, with: failure, options: .regularExpression
    ).replacingOccurrences(
      of: #"(LRCLIB|NetEase|벅스)(:\d+)?"#, with: "온라인 검색", options: .regularExpression)
  }
}
actor LyricGate {
  static let shared = LyricGate()
  private var next: [String: Date] = [:], blocked: [String: Date] = [:]
  static let store = "itunes.apple.com", bugs = "music.bugs.co.kr", netease = "music.163.com"
  /// The store allows about twenty questions a minute, MusicBrainz one a second.
  static func pace(_ host: String) -> Double {
    host == store ? 3.1 : host.contains("musicbrainz") || host == bugs ? 1.1 : 0.32
  }
  func limit(_ host: String, _ delay: Double) {
    blocked[host] = Date().addingTimeInterval(min(86400, max(5, delay)))
  }
  func wait(_ host: String) async throws {
    while true {
      try Task.checkCancellation()
      if let until = blocked[host], until > Date() {
        throw ToolFailure(message: "서비스 요청 제한 · 나중에 재시도")
      }
      let delay = next[host]?.timeIntervalSinceNow ?? 0
      if delay <= 0 {
        next[host] = Date().addingTimeInterval(Self.pace(host))
        return
      }
      try await Task.sleep(nanoseconds: UInt64(min(2, delay) * 1e9))
    }
  }
}
final class LyricNetwork: @unchecked Sendable {
  static let shared = LyricNetwork()
  let monitor = NWPathMonitor()
  init() { monitor.start(queue: DispatchQueue(label: "lyrics.wifi")) }
  var wifi: Bool {
    monitor.currentPath.status == .satisfied && monitor.currentPath.usesInterfaceType(.wifi)
  }
  @TaskLocal static var wifiOnly = false
  #if COOLPLAYER_TEST
    @TaskLocal static var response: ((URLRequest) throws -> Data)?
  #endif
  static func request(_ original: URLRequest) async throws -> Data {
    try Task.checkCancellation()
    #if COOLPLAYER_TEST
      if let response { return try response(original) }
    #endif
    let host = original.url?.host ?? ""
    try await LyricGate.shared.wait(host)
    if wifiOnly && !shared.wifi { throw ToolFailure(message: "Wi-Fi 연결 대기") }
    var request = original
    if wifiOnly { request.allowsCellularAccess = false }
    request.setValue("\(clientName) (https://hun8902.github.io/CoolPlayer/)", forHTTPHeaderField: "User-Agent")
    let (data, response) = try await URLSession.shared.data(for: request)
    guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
    // The store answers "forbidden" when it is asked too often.
    if [429, 503].contains(http.statusCode) || (http.statusCode == 403 && host == LyricGate.store) {
      let value = http.value(forHTTPHeaderField: "Retry-After") ?? ""
      let format = DateFormatter()
      format.locale = Locale(identifier: "en_US_POSIX")
      format.dateFormat = "EEE',' dd MMM yyyy HH':'mm':'ss z"
      let delay = Double(value) ?? format.date(from: value)?.timeIntervalSinceNow ?? 60
      // Bugs is left alone for some hours after it turned the app away. Nothing waits for it.
      await LyricGate.shared.limit(host, host == LyricGate.bugs ? 10800 : delay)
      throw ToolFailure(message: "서비스 요청 제한")
    }
    guard (200...299).contains(http.statusCode), data.count <= 16_000_000 else {
      throw URLError(.badServerResponse)
    }
    // This one says no inside an answer that looks fine.
    if host == LyricGate.netease, data.range(of: Data(#""code":200"#.utf8)) == nil {
      await LyricGate.shared.limit(host, 60)
      throw ToolFailure(message: "서비스 요청 제한")
    }
    return data
  }
}
struct LyricHit: Identifiable, Codable {
  var id = UUID()
  var title: String, artist: String, album: String, source: String, text: String, duration: Double
  var review = false, reason = "", link: URL?
  var providerID = false
  init(_ r: LyricsResult, _ raw: String) {
    title = r.trackName
    artist = r.artistName
    album = r.albumName ?? ""
    source = r.source + ":" + String(r.id)
    duration = r.duration ?? 0
    text = raw
    providerID = true
  }
  init(_ t: Track, _ raw: String, _ from: String, link: URL? = nil) {
    title = t.title
    artist = t.artist
    album = t.album
    duration = t.duration
    text = raw
    source = from
    self.link = link
  }
  func excluded(by t: Track) -> Bool {
    t.linkInfo.rejected.contains(LyricMatch.rejectedBody(text))
      || (providerID && t.linkInfo.rejected.contains(source))
  }
}
struct LyricSearchIndex {
  var peers = [Int: [Track]]()
  init(_ tracks: [Track]) {
    for t in tracks
    where !t.isClip && t.url.pathExtension.lowercased() == "flac" && !t.needsWords
      && !t.instrumental && !t.linkInfo.wrong && t.duration.isFinite
      && (0...1e8).contains(t.duration)
    {
      peers[Int(t.duration), default: []].append(t)
    }
  }
  func duplicate(_ t: Track) throws -> LyricHit? {
    guard t.url.pathExtension.lowercased() == "flac", !t.isClip, (0...1e8).contains(t.duration)
    else { return nil }
    var hash: Data?
    for bucket in (Int(t.duration) - 1)...(Int(t.duration) + 1) {
      for other in peers[bucket] ?? []
      where other.id != t.id && abs(t.duration - other.duration) <= 0.1
        && LyricMatch.sameArtist(t.artist, other.artist)
      {
        try Task.checkCancellation()
        func fingerprint(_ u: URL) -> Data? {
          guard u.isFileURL,
            let result = try? runTool(
              "ffmpeg",
              [
                "-v", "error", "-nostdin", "-protocol_whitelist", "file,pipe", "-i", u.path, "-map",
                "0:a:0", "-c:a", "copy", "-f", "hash", "-hash", "sha256", "-",
              ]), result.count >= 64
          else { return nil }
          return result
        }
        if hash == nil { hash = fingerprint(t.url) }
        guard let hash else { return nil }
        if hash == fingerprint(other.url) {
          let hit = LyricHit(t, other.lyrics, "동일 오디오")
          if !hit.excluded(by: t) { return hit }
        }
      }
    }
    return nil
  }
}
enum LyricLookup {
  static func local(_ t: Track) -> LyricHit? {
    guard !t.isClip else { return nil }
    let files =
      [t.linkInfo.link].compactMap { $0 }
      + ["lrc", "txt", "srt", "vtt", "ass"].map {
        t.url.deletingPathExtension().appendingPathExtension($0)
      }
    for url in files where url.isFileURL {
      guard let n = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, n <= 2_000_000,
        let s = try? String(contentsOf: url, encoding: .utf8)
      else { continue }
      let raw = TimedText.decode(
        s.replacingOccurrences(of: "\u{feff}", with: ""), kind: url.pathExtension.lowercased())
      let hit = LyricHit(t, raw, "로컬 가사", link: url)
      if !LyricsService.clean(raw).isEmpty && !hit.excluded(by: t) { return hit }
    }
    return nil
  }
  static func validID(_ s: String) -> Bool {
    s.range(
      of: #"(?i)^(?:[a-z]{2}[a-z0-9]{3}\d{7}|[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12})$"#,
      options: .regularExpression) != nil
  }
  static func recording(_ tags: [String: String]) -> String {
    for name in [
      "musicbrainz_recordingid", "musicbrainz_trackid", "musicbrainz track id", "isrc", "tsrc",
    ] {
      if let value = tags[name], validID(value) { return value }
    }
    return ""
  }
  static func original(_ t: Track) async throws -> String? {
    guard t.duration > 0, t.duration < 1e8, !t.isClip, !t.artist.isEmpty else { return nil }
    var code = t.linkInfo.recording
    if code.isEmpty, t.url.isFileURL, FileManager.default.isReadableFile(atPath: t.url.path),
      let data = try? runTool(
        "ffprobe",
        [
          "-v", "error", "-protocol_whitelist", "file,pipe", "-show_entries",
          "format_tags:stream_tags", "-of", "json", t.url.path,
        ]),
      let doc = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
    {
      let sections =
        [doc["format"] as? [String: Any] ?? [:]] + (doc["streams"] as? [[String: Any]] ?? [])
      for section in sections {
        guard let tags = section["tags"] as? [String: String] else { continue }
        code = recording(
          Dictionary(tags.map { ($0.key.lowercased(), $0.value) }, uniquingKeysWith: { a, _ in a }))
        if !code.isEmpty { break }
      }
    }
    let ms = Int(t.duration * 1000)
    func quoted(_ s: String) -> String {
      String(s.prefix(250)).replacingOccurrences(
        of: #"["\\]"#, with: " ", options: .regularExpression)
    }
    let text = quoted(t.title)
    var query =
      "artist:\"\(quoted(t.artist))\" AND (recording:\"\(text)\" OR alias:\"\(text)\") AND dur:[\(max(ms-3000,0)) TO \(ms+3000)]"
    if validID(code) { query = (code.count == 12 ? "isrc:" : "rid:") + code }
    var c = URLComponents(string: "https://musicbrainz.org/ws/2/recording/")!
    c.queryItems = [
      .init(name: "fmt", value: "json"), .init(name: "limit", value: "10"),
      .init(name: "query", value: query),
    ]
    guard let url = c.url else { return nil }
    let data = try await LyricsService.request(URLRequest(url: url, timeoutInterval: 10))
    let doc = try JSONSerialization.jsonObject(with: data) as? [String: Any]
    var values = Set<String>()
    for item in doc?["recordings"] as? [[String: Any]] ?? [] {
      guard (item["score"] as? Int ?? 0) >= 95, let length = item["length"] as? Int,
        abs(Double(length) - Double(ms)) <= 3000,
        let name = item["title"] as? String, !name.isEmpty,
        let credits = item["artist-credit"] as? [[String: Any]]
      else { continue }
      if credits.contains(where: { credit in
        let person = credit["artist"] as? [String: Any]
        return [credit["name"], person?["name"]].compactMap { $0 as? String }.contains {
          LyricMatch.sameArtist($0, t.artist)
        }
      }), LyricMatch.edition(name) == LyricMatch.edition(t.title, t.album) {
        values.insert(name)
      }
    }
    return values.count == 1 ? values.first : nil
  }
  /// The title and singer a store uses abroad, or nil if that is nothing new.
  static func released(_ t: Track) async throws -> (title: String, artist: String)? {
    let singers = LyricMatch.names(t.artist)
    guard let singer = singers.first,
      (t.title + t.artist).range(of: "[가-힣ぁ-ヿ一-鿿]", options: .regularExpression) != nil
    else { return nil }
    let edition = LyricMatch.edition(t.title, t.album)
    for country in ["US", "JP"] {
      var c = URLComponents(string: "https://\(LyricGate.store)/search")!
      c.queryItems = [
        .init(name: "media", value: "music"), .init(name: "entity", value: "song"),
        .init(name: "limit", value: "5"), .init(name: "country", value: country),
        .init(name: "lang", value: "en_us"),
        .init(name: "term", value: bare(t.title) + " " + singer),
      ]
      guard let url = c.url else { return nil }
      let data = try await LyricsService.request(URLRequest(url: url, timeoutInterval: 10))
      let doc = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
      // Further down the list come other songs of the same singer.
      for song in (doc?["results"] as? [[String: Any]] ?? []).prefix(2) {
        guard let name = song["trackName"] as? String, let who = song["artistName"] as? String,
          !LyricMatch.key(name).isEmpty, !LyricMatch.key(who).isEmpty,
          LyricMatch.edition(name, song["collectionName"] as? String ?? "") == edition
        else { continue }
        if t.duration > 0 {
          guard let ms = song["trackTimeMillis"] as? Double, abs(ms / 1000 - t.duration) <= 2.5
          else { continue }
        }
        if LyricMatch.key(name) == LyricMatch.key(t.title), LyricMatch.sameArtist(who, t.artist) {
          return nil
        }
        // Some singers are spelled in kana there; the song's own spelling is the better guess.
        let kana = who.range(of: "[ぁ-ヿ]", options: .regularExpression) != nil
        return (name, kana ? singers.last! : who)
      }
    }
    return nil
  }
  static func bare(_ title: String) -> String {
    let base = LyricMatch.base(title)
    let outside = LyricsService.clean(
      base.replacingOccurrences(of: #"[(\[][^)\]]*[)\]]"#, with: "", options: .regularExpression))
    return outside.isEmpty || !LyricMatch.edition(title).isEmpty ? base : outside
  }
  /// The words themselves, or the listing, carry the title this song is tagged with.
  static func names(_ t: Track, _ r: LyricsResult, _ words: String) -> Bool {
    let title = LyricMatch.key(bare(t.title))
    let body = LyricMatch.key(words)
    let korean = "[가-힣]"
    guard title.count > 1,
      title.range(of: korean, options: .regularExpression) == nil
        || body.range(of: korean, options: .regularExpression) != nil
    else { return false }
    return [body, LyricMatch.key(r.trackName), LyricMatch.key(r.albumName ?? "")].contains {
      $0.contains(title)
    }
  }
  static func languageNeedsReview(_ words: String, _ t: Track) -> Bool {
    let edition = LyricMatch.edition(t.title, t.album)
    for (lang, pattern) in [("ja", "[ぁ-ヿ]"), ("ko", "[가-힣]"), ("en", "[A-Za-z]")]
    where edition.contains(lang) {
      return words.range(of: pattern, options: .regularExpression) == nil
    }
    return false
  }
  static func queries(_ t: Track) -> [(String, String)] {
    let artists = LyricMatch.unique(LyricMatch.names(t.artist) + LyricMatch.names(t.info.alias))
    let variants = LyricMatch.titles(t.title, t.artist) + LyricMatch.titles(t.title, t.info.alias)
    let names = LyricMatch.unique([t.title] + variants)
    var values = [(String, String)]()
    for (i, n) in names.enumerated() {
      let latin = artists.first(where: { $0.allSatisfy { $0.isASCII } })
      let primary = n.allSatisfy { $0.isASCII } ? (latin ?? artists.first) : artists.first
      values.append((n, primary ?? ""))
      if i == 0, let latin, latin != primary { values.append((n, latin)) }
    }
    for a in artists.dropFirst() { values.append((names.first ?? t.title, a)) }
    return values
  }
  static func manual(_ title: String, _ artist: String, page: Int) async -> LyricsService.Batch {
    guard !title.isEmpty || !artist.isEmpty else {
      return .init(results: [], more: false, failures: [])
    }
    var batch = await LyricsService.search(title: title, artist: artist, page: page)
    var seen = Set(batch.results.map(\.identity))
    if page == 0 {
      let aliases = LyricMatch.names(artist)
      let titles = title.isEmpty ? [""] : LyricMatch.titles(title, artist)
      var pairs = titles.map { ($0, aliases.first ?? artist) }
      if let a = aliases.first(where: { $0.allSatisfy { $0.isASCII } }) {
        pairs += titles.map { ($0, a) }
      }
      if title.isEmpty { pairs = aliases.map { ("", $0) } }
      var sent: Set<String> = [title + "\n" + artist]
      for pair in pairs.filter({ sent.insert($0.0 + "\n" + $0.1).inserted }).prefix(3) {
        if Task.isCancelled { break }
        let more = await LyricsService.search(title: pair.0, artist: pair.1, page: 0)
        batch.results += more.results.filter { seen.insert($0.identity).inserted }
      }
    }
    if page == 0, batch.results.isEmpty, !title.isEmpty, !artist.isEmpty, !Task.isCancelled,
      let name = try? await released(Track(url: URL(fileURLWithPath: "/"), title: title, artist: artist))
    {
      let more = await LyricsService.search(title: name.title, artist: name.artist, page: 0)
      batch.results += more.results.filter { seen.insert($0.identity).inserted }
    }
    if page == 0, batch.results.isEmpty, !Task.isCancelled,
      let last = try? await LyricsService.bugs(title: title, artist: artist)
    {
      batch.results = last.filter { LyricMatch.contains($0, title: title, artist: artist) }
    }
    if !batch.results.isEmpty { batch.failures = [] }
    return batch
  }
  /// What was typed, read as a title and a singer: this song's own names first, then singers known in
  /// more than one spelling. Nil when nothing tells the two apart.
  static func terms(_ typed: String, _ song: Track) -> (title: String, artist: String)? {
    let words = typed.split(whereSeparator: \.isWhitespace).map(String.init)
    let line = words.joined(separator: " "), all = LyricMatch.key(line)
    let own = LyricMatch.query(song), title = LyricMatch.key(own.title), artist = LyricMatch.key(own.artist)
    guard !all.isEmpty else { return nil }
    if !artist.isEmpty {
      if all == title + artist || all == artist + title { return (own.title, own.artist) }
      if all == artist { return ("", own.artist) }
      let low = line.lowercased(), name = own.artist.lowercased()
      if low.hasSuffix(" " + name) { return (String(line.dropLast(name.count + 1)), own.artist) }
      if low.hasPrefix(name + " ") { return (String(line.dropFirst(name.count + 1)), own.artist) }
    }
    if all == title { return (own.title, "") }
    func singer(_ part: ArraySlice<String>) -> Bool {
      let k = LyricMatch.key(part.joined(separator: " "))
      return LyricMatch.artists.contains { $0.contains { LyricMatch.key($0) == k } }
    }
    for cut in words.indices.dropFirst() {
      if singer(words[cut...]) { return (words[..<cut].joined(separator: " "), words[cut...].joined(separator: " ")) }
      if singer(words[..<cut]) { return (words[cut...].joined(separator: " "), words[..<cut].joined(separator: " ")) }
    }
    return singer(words[...]) ? ("", line) : nil
  }
  /// One box for a title, a singer or both. What fits this song best comes first.
  static func find(_ typed: String, _ song: Track, page: Int) async -> LyricsService.Batch {
    let line = LyricsService.clean(typed)
    guard !line.isEmpty else { return .init(results: [], more: false, failures: []) }
    var batch = LyricsService.Batch(results: [], more: false, failures: [])
    let known = terms(line, song)
    if let known { batch = await manual(known.title, known.artist, page: page) }
    if batch.results.isEmpty, known == nil || page == 0, !Task.isCancelled {
      let loose = await LyricsService.search(title: line, artist: "", page: page, relaxed: true)
      batch = .init(results: loose.results, more: loose.more, failures: batch.failures + loose.failures)
      if page == 0, known == nil, batch.results.isEmpty, !Task.isCancelled,
        let last = try? await LyricsService.bugs(title: line, artist: "")
      {
        batch.results = last
      }
    }
    if !batch.results.isEmpty { batch.failures = [] }
    let own = LyricMatch.query(song)
    func distance(_ r: LyricsResult) -> Int {
      (LyricMatch.sameTitle(r.trackName, own.title, own.artist) ? 0 : 4)
        + (own.artist.isEmpty || LyricMatch.sameArtist(own.artist, r.artistName) ? 0 : 2)
        + (song.duration <= 0 || (r.duration ?? 0) <= 0 || abs((r.duration ?? 0) - song.duration) <= 3 ? 0 : 1)
    }
    batch.results = batch.results.enumerated().map { (distance($0.element), $0.offset, $0.element) }
      .sorted { ($0.0, $0.1) < ($1.0, $1.1) }.map(\.2)
    return batch
  }
  static func resolve(_ input: Track, refresh: Bool, index: LyricSearchIndex) async throws
    -> LyricHit
  {
    var t = LyricMatch.query(input)
    if t.title.isEmpty {
      t.title =
        LyricMatch.query(
          Track(
            url: t.url, title: t.url.deletingPathExtension().lastPathComponent, artist: t.artist)
        ).title
    }
    guard !t.title.contains("://"), !t.title.hasPrefix("/"), !t.artist.hasPrefix("/"),
      !t.artist.contains("://")
    else { throw ToolFailure(message: "검색용 곡명과 가수를 입력하세요") }
    if !refresh {
      if let local = local(t) { return local }
      if let duplicate = try index.duplicate(t) { return duplicate }
    }
    if validID(t.linkInfo.recording), let name = try? await original(t) { t.title = name }
    guard !t.title.isEmpty else { throw ToolFailure(message: "곡명 확인 필요") }
    var plain: LyricHit?
    var review: LyricHit?
    var failures = [String]()
    var seen = Set<String>()
    var checked = 0
    var found = 0
    let edition = LyricMatch.edition(t.title, t.album)
    func evaluate(
      _ r: LyricsResult, expected: Track, ambiguous: Bool = false, foreign: Bool = false
    ) async throws
      -> LyricHit?
    {
      let id = r.source + ":" + String(r.id)
      guard !seen.contains(id), !t.linkInfo.rejected.contains(id), r.instrumental != true,
        LyricMatch.edition(r.trackName, r.albumName ?? "") == edition
      else { return nil }
      let artist =
        LyricMatch.sameArtist(expected.artist, r.artistName)
        || LyricMatch.sameArtist(t.artist, r.artistName)
        || (t.linkInfo.artist.isEmpty && LyricMatch.sameArtist(t.info.alias, r.artistName))
      let title =
        LyricMatch.sameTitle(expected.title, r.trackName, expected.artist)
        || (artist && LyricMatch.sameTitle(expected.title, r.trackName, r.artistName))
      let sameAlbum =
        !t.album.isEmpty && LyricMatch.key(t.album) == LyricMatch.key(r.albumName ?? "")
      guard
        (artist || LyricMatch.names(t.artist).isEmpty)
          && (title || LyricMatch.near(expected.title, r.trackName) || sameAlbum)
      else { return nil }
      if let duration = r.duration, duration > 0, t.duration > 0, abs(duration - t.duration) > 2.5 {
        return nil
      }
      guard checked < 10 else { return nil }
      checked += 1
      seen.insert(id)
      let seconds = r.duration ?? 0
      if seconds > 0 && t.duration > 0 && abs(seconds - t.duration) > 2.5 { return nil }
      let raw = try await LyricsService.resolve(r)
      guard !LyricsService.clean(raw).isEmpty, raw != "null", raw.count <= 500000 else {
        return nil
      }
      var candidate = LyricHit(r, raw)
      candidate.duration = seconds
      if candidate.excluded(by: t) { return nil }
      let q = LyricQuality(raw, t.duration)
      let words = LyricQuality.body(raw)
      let mismatch = languageNeedsReview(words, t)
      let unproven = foreign && !names(t, r, words)
      if !artist || !title || ambiguous || unproven || seconds <= 0 || t.duration <= 0 || mismatch
        || raw.count < 40 || LyricMatch.key(words).count < 5 || [.bad, .partial].contains(q.kind)
      {
        candidate.review = true
        candidate.reason =
          !title
          ? "제목 추정"
          : !artist
            ? "가수 확인 필요"
            : ambiguous
              ? "같은 조건의 후보가 여러 개입니다"
              : unproven ? "다른 언어 제목으로 찾음 · 가수·길이 일치" : q.reason.isEmpty ? "길이·언어·본문 확인 필요" : q.reason
        if review == nil
          || (q.kind == .timed && LyricQuality(review!.text, t.duration).kind != .timed)
        {
          review = candidate
        }
      } else if q.kind == .timed {
        candidate.reason = "곡명·가수·버전·재생 시간 일치"
        return candidate
      } else if plain == nil {
        plain = candidate
      }
      return nil
    }
    let known = t.linkInfo.source.split(separator: ":")
    var hints = [LyricsResult]()
    if known.count == 2, let id = Int(known[1]), id > 0 {
      if known[0] == "LRCLIB" {
        do {
          let data = try await LyricsService.request(
            URLRequest(url: URL(string: "https://lrclib.net/api/get/\(id)")!, timeoutInterval: 12))
          let hit = try JSONDecoder().decode(LyricsResult.self, from: data)
          if hit.id == id { hints.append(hit) }
        } catch { failures.append(LyricOrigin.failure) }
      } else if known[0] == "NetEase" {
        hints.append(
          LyricsResult(
            id: id, trackName: t.title, artistName: t.artist, albumName: t.album, duration: nil,
            syncedLyrics: nil, plainLyrics: nil, source: String(known[0])))
      }
    }
    for hit in hints {
      do { if let v = try await evaluate(hit, expected: t) { return v } } catch {
        failures.append(error.localizedDescription)
      }
    }
    var lookups = Array(queries(t).prefix(7))
    if let artist = lookups.first?.1, !artist.isEmpty {
      if LyricMatch.key(t.title) == "risout" && LyricMatch.sameArtist(artist, "米津玄師") {
        lookups.insert(("IRIS OUT", artist), at: 0)
      }
      if t.title.count >= 5 { lookups.append((String(t.title.suffix(4)), artist)) }
      if !t.album.isEmpty { lookups.append(("", artist)) }
    }
    var searched = Set<String>()
    for phase in 0...2 {
      var expected = t
      if phase == 1 {
        // A song tagged in Korean or Japanese is often listed under its international title.
        do {
          guard t.duration > 0, let name = try await released(t) else { continue }
          expected.title = name.title
          expected.artist = name.artist
          lookups = [(name.title, name.artist)]
        } catch {
          try Task.checkCancellation()
          failures.append(LyricOrigin.failure)
          continue
        }
      }
      if phase == 2 {
        if plain != nil || validID(t.linkInfo.recording) { break }
        do {
          guard let original = try await original(t) else { break }
          expected.title = original
          lookups = [(original, t.artist), (original, "")]
        } catch {
          // Only a hint. When its source is busy, the lyrics search has still been answered.
          try Task.checkCancellation()
          break
        }
      }
      for (name, artist) in lookups {
        try Task.checkCancellation()
        if checked >= 10 || !searched.insert(name + "\n" + artist).inserted { continue }
        let batch = await LyricsService.search(title: name, artist: artist, page: 0, relaxed: true)
        try Task.checkCancellation()
        failures += batch.failures
        if batch.silent >= 2 && batch.results.isEmpty { break }
        let options = batch.results.filter { !seen.contains($0.source + ":" + String($0.id)) }
        found += options.count
        func rank(_ v: LyricsResult) -> Int {
          var score = 0
          if LyricMatch.key(v.trackName) == LyricMatch.key(expected.title) { score += 8 }
          if !t.album.isEmpty && LyricMatch.key(v.albumName ?? "") == LyricMatch.key(t.album) {
            score += 4
          }
          if v.syncedLyrics?.isEmpty == false { score += 2 }
          if v.duration != nil { score += 1 }
          return score
        }
        let sorted = options.sorted { rank($0) > rank($1) }
        for r in sorted where checked < 10 {
          try Task.checkCancellation()
          let ambiguous = sorted.contains { other in
            other.identity != r.identity && other.source == r.source && rank(other) == rank(r)
              && LyricMatch.key(other.albumName ?? "") != LyricMatch.key(r.albumName ?? "")
              && LyricMatch.key(other.trackName) == LyricMatch.key(r.trackName)
              && LyricMatch.key(other.artistName) == LyricMatch.key(r.artistName)
              && abs((other.duration ?? t.duration) - t.duration) <= 2.5
          }
          do {
            if let v = try await evaluate(
              r, expected: expected, ambiguous: ambiguous, foreign: phase == 1)
            { return v }
          } catch { failures.append(error.localizedDescription) }
        }
      }
    }
    // Bugs often turns apps away, so it comes last, and its refusal says nothing about the song.
    if t.duration > 0, let singer = LyricMatch.names(t.artist).first {
      checked = min(checked, 7)
      do {
        let rows = try await LyricsService.bugs(title: bare(t.title), artist: singer)
        found += rows.count
        for r in rows.filter({
          LyricMatch.sameArtist(t.artist, $0.artistName)
            && LyricMatch.sameTitle(t.title, $0.trackName, t.artist)
        }).prefix(3) {
          if let v = try await evaluate(try await LyricsService.timed(r), expected: t) { return v }
        }
      } catch {}
    }
    try Task.checkCancellation()
    if refresh, let review, LyricQuality(review.text, t.duration).kind == .timed { return review }
    if let hit = plain ?? review { return hit }
    if !failures.isEmpty { throw ToolFailure(message: LyricOrigin.failure) }
    throw ToolFailure(message: found == 0 ? "일치 후보 없음" : "후보 \(found)개 · 곡명·가수·버전·길이 불일치 또는 본문 없음")
  }
}
