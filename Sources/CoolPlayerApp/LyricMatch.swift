import CryptoKit
import Foundation

struct LyricInfo: Codable, Hashable {
  var title = "", artist = "", recording = "", source = "", batch = ""
  var link: URL?
  var manual = false, locked = false, wrong = false
  var instrumental: Bool?
  var rejected = Set<String>()
  var correction = 0.0
}
extension Track {
  var linkInfo: LyricInfo {
    get { lyricInfo ?? LyricInfo() }
    set { lyricInfo = newValue }
  }
  var instrumental: Bool {
    linkInfo.instrumental ?? LyricMatch.edition(title, album).contains("inst")
  }
  var needsWords: Bool {
    !instrumental && lyrics.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
  }
  var lyricProtected: Bool { instrumental || linkInfo.locked }
  var lyricStamp: String {
    let values = [
      id.uuidString, url.absoluteString, title, artist, album, info.alias, info.albumArtist,
      String(duration), String(offset ?? -1), lyrics, info.translation, info.phonetics,
      info.previousLyrics,
    ]
    let encoder = JSONEncoder()
    encoder.outputFormatting = .sortedKeys
    var data = (try? encoder.encode(values)) ?? Data()
    var stable = linkInfo
    stable.rejected = []
    data.append((try? encoder.encode(stable)) ?? Data())
    data.append((try? encoder.encode(linkInfo.rejected.sorted())) ?? Data())
    return LyricMatch.digest(data)
  }
  var lyricFileStamp: String {
    guard url.isFileURL else { return "" }
    let attrs = try? FileManager.default.attributesOfItem(atPath: url.path)
    guard let a = attrs else { return "missing" }
    return [
      String(describing: a[.systemFileNumber] ?? ""), String(describing: a[.size] ?? ""),
      String((a[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0),
    ].joined(separator: "-")
  }
}
enum LyricKind: String, CaseIterable {
  case none = "가사 없음"
  case plain = "일반 가사"
  case partial = "일부 시간 가사"
  case bad = "시간 오류"
  case timed = "시간 가사"
  case instrumental = "연주곡"
}
struct LyricQuality {
  static let stamp = try! NSRegularExpression(
    pattern: #"\[(\d{1,7}):([0-5]?\d)(?:[.:](\d{1,3}))?\]"#)
  static let header = try! NSRegularExpression(
    pattern: #"(?i)^\[(?:ar|al|ti|au|length|by|re|ve|offset|id|tool|lang):[^\]]*\]$"#)
  var kind: LyricKind = .none
  var reason = "", timed = 0, plain = 0
  var upgrade: Bool { [.plain, .partial, .bad].contains(kind) }
  var label: String { kind.rawValue + (reason.isEmpty ? "" : " · " + reason) }
  static func stripped(_ line: String) -> String {
    let range = NSRange(line.startIndex..., in: line)
    if header.firstMatch(in: line, range: range) != nil { return "" }
    return stamp.stringByReplacingMatches(in: line, range: range, withTemplate: "")
      .trimmingCharacters(in: .whitespaces)
  }
  static func body(_ raw: String) -> String {
    raw.components(separatedBy: .newlines).map { stripped(LyricsService.clean($0)) }.filter {
      !$0.isEmpty
    }.joined(separator: "\n").precomposedStringWithCanonicalMapping
  }
  init(_ raw: String, _ duration: Double) {
    if LyricsService.clean(raw).isEmpty { return }
    var previous = -1.0
    var marks = Set<Int64>()
    for s in raw.components(separatedBy: .newlines).map(LyricsService.clean) where !s.isEmpty {
      let range = NSRange(s.startIndex..., in: s)
      if Self.header.firstMatch(in: s, range: range) != nil { continue }
      let matches = Self.stamp.matches(in: s, range: range)
      if matches.isEmpty {
        plain += 1
        if s.range(of: #"^\[\d+:"#, options: .regularExpression) != nil { reason = "시간 형식 오류" }
        continue
      }
      let lines = LyricsParser.parse(s)
      if let m = matches.first {
        let first =
          LyricsParser.parse((s as NSString).substring(with: m.range) + "a").first?.time ?? 0
        if first < previous { reason = "시각 역순" }
        previous = first
      }
      if Self.stripped(s).isEmpty { continue }
      for line in lines {
        if !marks.insert(Int64((line.time * 1000).rounded())).inserted { reason = "중복 시각" }
        timed += 1
      }
    }
    if duration > 0, let last = LyricsParser.parse(raw).last, last.time > duration + 1.2 {
      reason = "재생 길이 초과"
    }
    if timed + plain == 0 { reason = "본문 없음" }
    if timed == 1 && duration > 30 && plain == 0 { reason = "시각 1개" }
    kind = !reason.isEmpty ? .bad : timed == 0 ? .plain : plain > 0 ? .partial : .timed
  }
  static func display(_ raw: String) -> [LyricLine] {
    // Keep metadata separate so that untimed text remains visible below the related line.
    guard raw.contains("[") else { return [] }
    var result = [String]()
    var leading = [String]()
    var last: Int?
    let spacer = "\u{E000}"
    for line in raw.components(separatedBy: .newlines) {
      let s = LyricsService.clean(line)
      if s.isEmpty { continue }
      let range = NSRange(s.startIndex..., in: s)
      if header.firstMatch(in: s, range: range) != nil {
        result.append(s)
        continue
      }
      if stamp.firstMatch(in: s, range: range) != nil {
        last = result.count
        result.append(s + (leading.isEmpty ? "" : spacer + leading.joined(separator: spacer)))
        leading.removeAll()
      } else if let last {
        result[last] += spacer + s
      } else {
        leading.append(s)
      }
    }
    return LyricsParser.parse(result.joined(separator: "\n")).map {
      LyricLine(
        id: $0.id, time: $0.time, text: $0.text.replacingOccurrences(of: spacer, with: "\n"))
    }
  }
}

enum LyricMatch {
  static func digest(_ data: Data) -> String { Data(SHA256.hash(data: data)).base64EncodedString() }
  static func rejectedBody(_ raw: String) -> String {
    digest(Data(key(LyricQuality.body(raw)).utf8))
  }
  static func key(_ s: String) -> String {
    LyricsService.key(s.precomposedStringWithCompatibilityMapping)
  }
  static func unique(_ values: [String]) -> [String] {
    var seen = Set<String>()
    return values.map(LyricsService.clean).filter {
      !key($0).isEmpty && seen.insert(key($0)).inserted
    }
  }
  static func names(_ original: String) -> [String] {
    let name = original.precomposedStringWithCompatibilityMapping
    let inside = LyricsService.captures(#"\(([^)]+)\)"#, in: name).map { $0[1] }.filter {
      !key($0).hasPrefix("feat")
    }
    let base = name.replacingOccurrences(of: #"\([^)]*\)"#, with: " ", options: .regularExpression)
    var result = unique([base] + (key(base) == "bss" ? [] : inside) + [name])
    result.removeAll {
      ["알수없는아티스트", "unknownartist", "unknown", "variousartists", "미상"].contains(key($0))
    }
    let keys = Set(result.map(key))
    for group in artists where group.contains(where: { keys.contains(key($0)) }) { result += group }
    return unique(result)
  }
  static func sameArtist(_ a: String, _ b: String) -> Bool {
    !Set(names(a).map(key)).isDisjoint(with: names(b).map(key))
  }
  static func edition(_ title: String, _ album: String = "") -> Set<String> {
    let s = title.lowercased().precomposedStringWithCompatibilityMapping
    var versions = Set<String>()
    for (tag, pattern) in [
      ("inst", #"\b(inst(rumental)?|karaoke|mr|off vocal)\b|반주|연주곡"#),
      ("live", #"\blive\b|라이브"#), ("cover", #"\bcover\b|커버"#),
      ("acoustic", #"\b(acoustic|unplugged)\b"#),
      ("remix", #"\b(remix|mix)\b|리믹스"#), ("demo", #"\bdemo\b"#), ("fast", #"\bsped up\b"#),
      ("slow", #"\bslowed\b"#),
      ("ja", #"\b(jp|jpn|japanese)\s*ver|일본어\s*버전|日本語版"#),
      ("en", #"\b(eng|english)\s*ver|영어\s*버전|英語版"#),
      ("ko", #"\b(kr|kor|korean)\s*ver|한국어\s*버전|韓国語版"#),
    ] where s.range(of: pattern, options: .regularExpression) != nil { versions.insert(tag) }
    if key(title + " " + album).contains("thefirsttake") { versions.insert("firsttake") }
    return versions
  }
  static func base(_ t: String) -> String {
    var s = t.precomposedStringWithCompatibilityMapping
    for pattern in [
      #"^\s*\d{1,3}(?:[.)_-]\s+|\s+-\s+)"#,
      #"(?i)\s*\[(?:official (?:music )?(?:video|audio)|mv|lyrics?|가사|\d{3,4}p)\]\s*$"#,
      #"(?i)\s*(?:[(\[]?\s*(?:feat(?:uring)?\.?|ft\.)\s+.*)$"#,
      #"(?i)\s*[-(]?\s*from the first take\)?$"#,
    ] {
      s = s.replacingOccurrences(of: pattern, with: "", options: .regularExpression)
    }
    return LyricsService.clean(s)
  }
  private static let titlesByKey: [String: [[String]]] = {
    var index = [String: [[String]]]()
    for group in catalog {
      for k in Set(group.dropFirst().map({ key(base($0)) })) { index[k, default: []].append(group) }
    }
    return index
  }()
  static func titles(_ title: String, _ artist: String) -> [String] {
    let s = base(title)
    var result = [s, title]
    let outside = LyricsService.clean(
      s.replacingOccurrences(of: #"\([^)]*\)"#, with: "", options: .regularExpression))
    let inner = LyricsService.captures(#"\(([^)]+)\)"#, in: s).map { $0[1] }
    if !outside.isEmpty && !inner.isEmpty {
      result.append(outside)
      for n in inner
      where key(n).count >= 3
        && n.range(
          of: #"(?i)ost|part\s*\d|ver\.?|remix|live|feat|original|soundtrack"#,
          options: .regularExpression) == nil
        && edition(n).isEmpty
      {
        if n.contains(where: { $0.isASCII && $0.isLetter })
          != outside.contains(where: { $0.isASCII && $0.isLetter }) || key(n) == key(outside)
        {
          result.append(n)
        }
      }
    }
    let artistKeys = Set(names(artist).map(key))
    for group in result.flatMap({ titlesByKey[key($0)] ?? [] }) {
      if !artistKeys.isDisjoint(with: names(group[0]).map(key)) {
        result += Array(group.dropFirst())
      }
    }
    return unique(result)
  }
  static func sameTitle(_ a: String, _ b: String, _ artist: String) -> Bool {
    !Set(titles(a, artist).map(key)).isDisjoint(with: titles(b, artist).map(key))
  }
  static func query(_ source: Track) -> Track {
    var t = source
    let stripped = t.title.replacingOccurrences(
      of: #"^\s*\d{1,3}(?:[.)_-]\s+|\s+-\s+)"#, with: "", options: .regularExpression)
    t.title = LyricsService.clean(stripped)
    if let parts = LyricsService.captures(#"^(.+?)\s+[-–—]\s+(.+)$"#, in: t.title).first,
      names(t.artist).isEmpty || sameArtist(parts[1], t.artist)
    {
      t.artist = parts[1]
      t.title = parts[2]
    }
    if names(t.artist).isEmpty {
      t.artist = names(t.info.albumArtist).isEmpty ? t.info.alias : t.info.albumArtist
    }
    if !t.linkInfo.artist.isEmpty { t.artist = t.linkInfo.artist }
    if !t.linkInfo.title.isEmpty { t.title = t.linkInfo.title }
    if edition(t.album).contains("firsttake"), sameTitle(t.album, t.title, t.artist) {
      t.title = t.album
    }
    return t
  }
  static func near(_ x: String, _ y: String) -> Bool {
    let a = Array(key(x))
    let b = Array(key(y))
    guard min(a.count, b.count) >= 5, max(a.count, b.count) <= 120, abs(a.count - b.count) <= 2
    else { return false }
    var row = Array(0...b.count)
    for i in a.indices {
      var next = [i + 1]
      for j in b.indices {
        next.append(min(next[j] + 1, row[j + 1] + 1, row[j] + (a[i] == b[j] ? 0 : 1)))
      }
      row = next
    }
    return row.last! <= (max(a.count, b.count) >= 10 ? 2 : 1)
  }
  static func contains(_ result: LyricsResult, title: String, artist: String) -> Bool {
    let a = key(artist)
    let t = key(title)
    if (!artist.isEmpty && a.isEmpty) || (!title.isEmpty && t.isEmpty) { return false }
    return
      (t.isEmpty || key(result.trackName).contains(t) || sameTitle(title, result.trackName, artist))
      && (a.isEmpty || key(result.artistName).contains(a) || sameArtist(artist, result.artistName))
  }
  static let artists: [[String]] = [
    ["아이유", "IU"],
    ["TWICE", "트와이스"],
    ["WOODZ", "우즈"],
    ["Kenshi Yonezu", "米津玄師", "요네즈 켄시"],
    ["YOASOBI", "요아소비", "ヨアソビ"],
    ["싸이", "PSY"],
    ["버스커 버스커", "Busker Busker"],
    ["헤이즈", "Heize"],
    ["펀치", "Punch"],
    ["린", "LYn"],
    ["방예담", "BANG YEDAM", "BANG YE DAM"],
    ["김태래", "KIM TAE RAE"],
    ["손디아", "Sondia"],
    ["부석순", "BSS", "BSS (SEVENTEEN)"],
    ["김수현", "Kim Soo Hyun"],
    ["벤", "BEN"],
    ["도리", "dori"],
    ["아이유", "IU"],
    ["10cm", "십센치"],
    ["방탄소년단", "BTS"],
  ]
  static let catalog: [[String]] = [
    ["싸이 (PSY)", "Rock will never die", "Rock will never die"],
    ["RIIZE", "Siren", "Siren"],
    ["싸이 (Psy)", "감동이야 (Feat. 성시경)", "You Move Me (감동이야) (featuring Sung Si-kyung)"],
    ["qwer", "고민중독", "고민중독"],
    ["10cm", "고장난걸까", "Tell Me It's Not a Dream"],
    ["버스커 버스커(Busker Busker)", "꽃송이가", "Bloom"],
    ["싸이 (PSY)", "나팔바지", "Napal Baji (나팔바지)"],
    ["qwer", "내 이름 맑음", "My Name is Malguem (내 이름 맑음)"],
    ["QWER", "눈물참기", "눈물참기"],
    ["BANG YE DAM", "다가가도 될까 (By Your Side)", "By Your Side"],
    ["KIM TAE RAE", "더 바랄게 없죠", "More Than Enough"],
    ["Dori", "떨림", "Heart Flutter"],
    ["헤이즈 (Heize)", "멈춰줘", "Hold Me Back"],
    ["헤이즈 (Heize)", "모든 걸 가르쳐준 사람이니까", "It was all you"],
    ["YOASOBI", "밤을 달리다", "夜に駆ける"],
    ["YOASOBI", "밤을 달리다", "Yoru ni Kakeru"],
    ["YOASOBI", "세븐틴", "セブンティーン"],
    ["YOASOBI", "세븐틴", "Seventeen"],
    ["Kenshi Yonezu", "레몬", "Lemon"],
    ["Kenshi Yonezu", "아이리스 아웃", "IRIS OUT"],
    ["싸이", "마지막 장면", "Last Scene"],
    ["YOASOBI", "모험", "アドベンチャー"],
    ["YOASOBI", "무대에 서서", "舞台に立って"],
    ["헤이즈 (Heize)", "미래일기", "Broken diary"],
    ["YOASOBI", "미스터", "ミスター"],
    ["YOASOBI", "바다의 뜻대로", "海のまにまに"],
    ["싸이 (Psy)", "밤이 깊었네 (Feat. 헤이즈)", "Sleepless (밤이 깊었네) (featuring Heize)"],
    ["YOASOBI", "비리비리", "Biri-Biri"],
    ["YOASOBI", "아이돌", "アイドル"],
    ["YOASOBI", "언데드", "UNDEAD"],
    ["버스커 버스커(Busker Busker)", "여수 밤바다", "Yeosu Night Sea"],
    ["YOASOBI", "용사", "勇者"],
    ["벤", "있을 때 잘할걸", "있을 때 잘할걸"],
    ["BSS", "자꾸만 웃게 돼", "The Reasons of My Smiles"],
    ["버스커 버스커(Busker Busker)", "정말로 사랑한다면", "If you really love me"],
    ["YOASOBI", "좋아해", "好きだ"],
    ["Kim Soo Hyun", "청혼", "Way Home"],
    ["YOASOBI", "축복", "祝福"],
    ["펀치 (Punch)", "아픈 추억은 사랑이 아니었기를", "I Hope the Painful Memories Weren′t Love"],
    ["펀치 (Punch)", "이 밤이 가면 그대 올까요", "Memory"],
  ]
}

enum LyricDraft {
  static func estimate(_ t: Track) throws -> LyricHit {
    guard t.duration > 0 && t.duration <= 3600 && t.url.isFileURL else {
      throw ToolFailure(message: "1시간 이하 음원에서 사용할 수 있습니다")
    }
    let rows = LyricQuality.body(t.lyrics).components(separatedBy: "\n").filter { !$0.isEmpty }
    guard rows.count > 1, rows.count <= 4000 else {
      throw ToolFailure(message: "두 줄 이상의 가사가 필요합니다")
    }
    let bytes = try runTool(
      "ffmpeg",
      [
        "-v", "error", "-nostdin", "-protocol_whitelist", "file,pipe", "-ss", String(t.begin), "-i",
        t.url.path, "-t", String(t.duration), "-map", "0:a:0", "-ac", "1", "-ar", "8000", "-f",
        "s16le", "pipe:1",
      ])
    let energy: [Double] = bytes.withUnsafeBytes { data in
      let samples = data.bindMemory(to: Int16.self)
      var result = [Double]()
      for start in stride(from: 0, to: samples.count, by: 400) {
        var sum = 0.0
        for i in start..<min(start + 400, samples.count) {
          let x = Double(samples[i])
          sum += x * x
        }
        result.append(sqrt(sum / 400))
      }
      return result
    }
    guard let peak = energy.max(), peak > 0, energy.count >= rows.count * 2 else {
      throw ToolFailure(message: "분석할 수 있는 소리를 찾지 못했습니다")
    }
    let weights = rows.map { Double(max(3, min(90, LyricMatch.key($0).count))) }
    let total = weights.reduce(0, +)
    var accumulated = 0.0
    var starts = [String]()
    var cursor = 0
    var progress = 0.0
    let activity = energy.map { $0 < peak * 0.04 ? 0.0 : min(1, sqrt($0 / peak)) }
    let integral = activity.reduce(0, +)
    for i in rows.indices {
      while cursor < energy.count - 1
        && (activity[cursor] == 0 || progress < integral * accumulated / total)
      {
        progress += activity[cursor]
        cursor += 1
      }
      guard cursor < energy.count else { throw ToolFailure(message: "구간이 너무 짧습니다") }
      starts.append("[" + Chapters.time(Double(cursor) * 0.05) + "]" + rows[i])
      accumulated += weights[i]
      progress += activity[cursor]
      cursor += 1
    }
    var hit = LyricHit(t, starts.joined(separator: "\n"), "기기 내 시간 추정")
    hit.review = true
    hit.reason = "음량과 줄 길이를 이용한 초안입니다. 실제 노래에 맞춰 조정하세요."
    return hit
  }
}
