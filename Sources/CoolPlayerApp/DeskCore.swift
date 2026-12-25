import AVFoundation
import SwiftUI

struct SongDetails: Codable, Hashable {
  var year = "", tags = "", alias = "", notes = "", version = "", translation = "", vocabulary = ""
  var albumArtist = "", disc = "", number = "", composer = "", previousLyrics = "", phonetics = ""
  var stars = 0, primary = false
  var bookmarks: [Double] = []
  var loops: [[Double]] = []
}
struct MusicAlarm: Identifiable, Codable {
  var id = UUID(), time = Date(), days = ""
  var list: UUID
  var fade = 20
  var fired: Date?
  func due(_ now: Date, _ calendar: Calendar = .current) -> Bool {
    if let fired, calendar.isDate(fired, inSameDayAs: now) { return false }
    if days.isEmpty { return time <= now && now.timeIntervalSince(time) < 60 }
    let day = (calendar.component(.weekday, from: now) + 5) % 7 + 1
    return days.contains(String(day))
      && calendar.dateComponents([.hour, .minute], from: time)
        == calendar.dateComponents([.hour, .minute], from: now)
  }
}
struct DeskOptions: Codable {
  var privateMode = false, crossfade = 0.0
  var folders: [URL] = [], exclusions: [URL] = [], backup: URL?, lastBackup: Date?
  var searches: [String] = [], alarms: [MusicAlarm] = []
  var profiles: [String: StudioTone] = [:]
  var token: String?
  var stopAt = 0, skipBroken = false, bypass = false
  var rules = [SavedRule]()
  var timedProfiles = [TimedProfile]()
  var servers = [String: String]()
}
extension Track {
  var albumKey: String { album + " · " + (info.albumArtist.isEmpty ? artist : info.albumArtist) }
  func matchesText(_ term: String) -> Bool {
    let s = [
      title, artist, album, genre ?? "", info.alias, info.tags, info.year, info.albumArtist,
      info.composer, url.lastPathComponent,
    ].joined(separator: " ")
    if s.localizedCaseInsensitiveContains(term) { return true }
    let initials = Array("ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ")
    guard term.contains(where: initials.contains) else { return false }
    return String(
      s.compactMap { c -> Character? in
        if c.isWhitespace { return nil }
        let n = Int(c.unicodeScalars.first!.value) - 44032
        return (0..<11172).contains(n) ? initials[n / 588] : c
      }
    ).localizedCaseInsensitiveContains(term.replacingOccurrences(of: " ", with: ""))
  }
}
/// One box for everything: names first, then words from the lyrics, then wishes such as "2000년대 발라드".
enum SongFinder {
  static func find(_ text: String, in songs: [Track], _ history: Listening, _ meter: [UUID: Analysis])
    -> [Track]
  {
    let words = text.split(whereSeparator: \.isWhitespace).map(String.init)
    let term = words.joined(separator: " ")
    guard !term.isEmpty else { return songs }
    var hits = [Track]()
    var rest = [Track]()
    for t in songs {
      if t.matchesText(term) || words.count > 1 && words.allSatisfy(t.matchesText) {
        hits.append(t)
      } else {
        rest.append(t)
      }
    }
    if term.count > 1 { hits += rest.filter { $0.lyrics.range(of: term, options: .caseInsensitive) != nil } }
    return hits.isEmpty ? SongQuery(term).results(songs, history, meter) : hits
  }
}
extension Track {
  /// The line of the lyrics with these words, without its time.
  func lyricLine(_ term: String) -> String? {
    guard term.count > 1, let hit = lyrics.range(of: term, options: .caseInsensitive) else { return nil }
    return lyrics[lyrics.lineRange(for: hit)].replacingOccurrences(
      of: #"[\[<][\d:.]+[\]>]"#, with: "", options: .regularExpression
    ).trimmingCharacters(in: .whitespacesAndNewlines)
  }
}
struct SongQuery {
  var words: [String] = [], criteria: [String] = []
  var year: Int?, decade = false, rating = 0, bpm = 0, upper = false, seconds = 0
  var drive = false, recent = false, favorite = false, unplayed = false, frequent = false,
    lyrics: Bool?
  init(_ value: String) {
    // "90년대" and "00년대" as people say them.
    var typed = value.lowercased()
    if let r = typed.range(of: #"(?<![0-9])[0-9]0년대"#, options: .regularExpression) {
      typed.insert(contentsOf: typed[r.lowerBound] < "4" ? "20" : "19", at: r.lowerBound)
    }
    let s = typed
    func find(_ pattern: String) -> String? {
      guard let range = s.range(of: pattern, options: .regularExpression) else { return nil }
      return String(s[range])
    }
    func number(_ pattern: String) -> Int? { find(pattern).flatMap { Int($0.filter(\.isNumber)) } }
    if let y = number(#"(?:19|20)[0-9]{2}"#) {
      year = y
      decade = s.contains("년대")
      criteria.append("\(y)년" + (decade ? "대" : ""))
    }
    if let r = number(#"(?:별점\s*[0-5]|[0-5]점|★[0-5])"#) {
      rating = r
      criteria.append("★\(r)+")
    }
    if let b = number(#"(?:bpm\s*\d{2,3}|\d{2,3}\s*bpm)"#) {
      bpm = b
      upper = s.contains("이하")
    } else if s.contains("신나") || s.contains("빠른") {
      bpm = 110
    } else if s.contains("잔잔") || s.contains("느린") {
      bpm = 85
      upper = true
    }
    if bpm > 0 { criteria.append("BPM \(bpm) " + (upper ? "이하" : "이상")) }
    let hours = number(#"\d{1,3}\s*시간"#) ?? (s.contains("두 시간") ? 2 : s.contains("한 시간") ? 1 : 0)
    seconds = hours * 3600 + (number(#"\d{1,3}\s*분"#) ?? 0) * 60
    if seconds > 0 { criteria.append("\(seconds/60)분 이내") }
    drive = s.contains("운전")
    recent = s.contains("최근")
    favorite = s.contains("즐겨")
    frequent = s.contains("자주")
    unplayed = s.contains("안 들") || s.contains("미재생")
    if drive { criteria.append("운전") }
    if recent { criteria.append("14일") }
    if favorite { criteria.append("즐겨찾기") }
    if frequent { criteria.append("많이 들은 순") }
    if unplayed { criteria.append("미재생") }
    if s.contains("가사") {
      lyrics = !s.contains("없")
      criteria.append(lyrics == true ? "가사 있음" : "가사 없음")
    }
    words = s.components(separatedBy: "\"").enumerated().compactMap {
      $0.offset % 2 == 1 ? $0.element : nil
    }
    for term in ["비 오는", "눈 오는", "맑은", "흐린", "발라드", "재즈", "팝", "클래식", "힙합", "댄스", "록", "트로트"]
    where s.contains(term) { words.append(term) }
    words += s.split(separator: " ").filter { $0.hasPrefix("#") }.map { String($0.dropFirst()) }
    if words.isEmpty && criteria.isEmpty && !s.isEmpty { words = [s] }
    criteria += words
  }
  func results(_ tracks: [Track], _ history: Listening, _ meter: [UUID: Analysis]) -> [Track] {
    let date = Date()
    var items = tracks.filter { t in
      let h = history.songs[t.id] ?? Listening.Row()
      if drive && h.drive == 0 || favorite && !t.favorite || recent && h.recent(date) == 0
        || unplayed && h.plays > 0 || frequent && h.plays == 0
      {
        return false
      }
      if rating > t.info.stars || (lyrics != nil && lyrics != !t.needsWords) { return false }
      if let year {
        guard let y = Int(t.info.year), (year..<(year + (decade ? 10 : 1))).contains(y) else {
          return false
        }
      }
      if bpm > 0 {
        guard let b = meter[t.id]?.bpm, b > 0, upper ? b <= bpm : b >= bpm else { return false }
      }
      return words.allSatisfy(t.matchesText)
    }
    if frequent || drive {
      items.sort { a, b in
        let l = history.songs[a.id] ?? Listening.Row()
        let r = history.songs[b.id] ?? Listening.Row()
        return drive ? l.drive > r.drive : l.plays > r.plays
      }
    }
    if seconds > 0 {
      var left = Double(seconds)
      items = items.filter {
        guard $0.duration > 0, $0.duration <= left else { return false }
        left -= $0.duration
        return true
      }
    }
    return items
  }
  static func shuffle(_ tracks: [Track]) -> [Track] {
    var a = tracks.shuffled()
    for i in a.indices.dropFirst() where a[i - 1].artist == a[i].artist {
      let previous = a[i - 1].artist
      if let j = a[(i + 1)...].firstIndex(where: { $0.artist != previous }) { a.swapAt(i, j) }
    }
    return a
  }
}
@MainActor enum DeskFile {
  static func open(_ folder: Bool = false) -> URL? {
    let p = NSOpenPanel()
    p.canChooseDirectories = folder
    p.canChooseFiles = !folder
    return p.runModal() == .OK ? p.url : nil
  }
  static func save(_ name: String) -> URL? {
    let p = NSSavePanel()
    p.nameFieldStringValue = name.replacingOccurrences(of: "/", with: "-")
    return p.runModal() == .OK ? p.url : nil
  }
  static func confirm(_ message: String) -> Bool {
    let a = NSAlert()
    a.messageText = message
    a.addButton(withTitle: "계속")
    a.addButton(withTitle: "취소")
    return a.runModal() == .alertFirstButtonReturn
  }
  static func copy(_ string: String) {
    NSPasteboard.general.clearContents()
    NSPasteboard.general.setString(string, forType: .string)
  }
}
@MainActor final class DeskClock {
  var timer: Timer?, scan = Date.distantPast, sleep: Date?, ramp: Date?, fade = 0.0
  var outgoing: SoundEngine?, transition: Date?, overlap = 0.0, requested = false
  var observer: NSObjectProtocol?
  var loopStep = 0.0
  var originalRate: Float?
  func cancelFade() {
    outgoing?.stop()
    outgoing = nil
    transition = nil
    requested = false
  }
  func stop() {
    cancelFade()
    timer?.invalidate()
    timer = nil
    if let observer { DistributedNotificationCenter.default().removeObserver(observer) }
  }
}
extension MusicStore {
  var targetSong: Track? {
    studioID.flatMap(track) ?? current ?? selection.first.flatMap(track) ?? tracks.first
  }
  var chosen: [Track] {
    selection.isEmpty ? targetSong.map { [$0] } ?? [] : tracks.filter { selection.contains($0.id) }
  }
  var snapshot31: LibrarySnapshot {
    LibrarySnapshot(tracks: tracks, playlists: playlists, history: history)
  }
  func modify(_ ids: Set<UUID>, _ apply: (inout Track) -> Void) {
    guard ready, !ids.isEmpty else { return }
    lastSnapshot = snapshot31
    var list = tracks
    for i in list.indices where ids.contains(list[i].id) {
      let prior=list[i]
      apply(&list[i])
      if prior.lyrics != list[i].lyrics {
        do {try lyricJobs.archive(prior)} catch { notice=error.localizedDescription;return }
        let updated=list[i].lyrics
        list[i].lyrics=prior.lyrics
        list[i].manualLyric(updated)
      }
    }
    tracks = list
    persist()
  }
  func addList(_ title: String, _ items: [Track]) {
    guard !items.isEmpty else { return }
    lastSnapshot = snapshot31
    playlists.append(Playlist(name: title.isEmpty ? "새 목록" : title, trackIDs: items.map(\.id)))
    persist()
  }
  func runList(_ items: [Track]) {
    guard let first = items.first else { return }
    shuffle = false
    play(first, context: items)
  }
  func beginDesk() {
    guard clockwork.timer == nil else { return }
    #if !COOLPLAYER_TEST
      phone.resume(self)
    #endif
    clockwork.observer = DistributedNotificationCenter.default().addObserver(
      forName: .init("com.coolplayer.studio.control"), object: nil, queue: .main
    ) { [weak self] _ in
      Task { @MainActor in self?.processCommand() }
    }
    clockwork.timer = Timer.scheduledTimer(withTimeInterval: 2, repeats: true) { [weak self] _ in
      Task { @MainActor in self?.updateClock() }
    }
  }
  var commandFile: URL { extras.folder.appendingPathComponent("automation-request.json") }
  func shortcut(_ cmd: String, list: String) -> String? {
    guard let token = desk.token,
      let json = try? JSONEncoder().encode(["command": cmd, "name": list, "token": token])
    else { return nil }
    func quote(_ s: String) -> String { "'" + s.replacingOccurrences(of: "'", with: "'\\''") + "'" }
    return """
      set -eu
      umask 077
      dest=\(quote(commandFile.path))
      stage=$(/usr/bin/mktemp "$dest.XXXXXX")
      printf '%s' \(quote(String(decoding:json,as:UTF8.self))) > "$stage"
      /bin/mv -f "$stage" "$dest"
      /usr/bin/osascript -l JavaScript -e 'ObjC.import("Foundation"); $.NSDistributedNotificationCenter.defaultCenter.postNotificationNameObjectUserInfoDeliverImmediately("com.coolplayer.studio.control",null,null,true)'
      """
  }
  func processCommand() {
    guard ready, let token = desk.token,
      let meta = try? commandFile.resourceValues(forKeys: [
        .fileSizeKey, .contentModificationDateKey, .isRegularFileKey, .isSymbolicLinkKey,
      ]),
      meta.isRegularFile == true, meta.isSymbolicLink != true, (meta.fileSize ?? 65537) <= 65536,
      let data = try? Data(contentsOf: commandFile)
    else { return }
    try? FileManager.default.removeItem(at: commandFile)
    guard abs(meta.contentModificationDate?.timeIntervalSinceNow ?? -600) < 10,
      let d = try? JSONDecoder().decode([String: String].self, from: data), d["token"] == token
    else { return }
    switch d["command"] {
    case "play": if !isPlaying { togglePlayback() }
    case "pause": if isPlaying { togglePlayback() }
    case "toggle": togglePlayback()
    case "next": next()
    case "previous": previous()
    case "playlist":
      if let l = playlists.first(where: { $0.name == d["name"] }) {
        runList(l.trackIDs.compactMap(track))
      }
    default: break
    }
  }
  func updateClock() {
    guard ready else { return }
    if desk.token != nil { processCommand() }
    let now = Date()
    if let end = clockwork.sleep, now >= end {
      if isPlaying { togglePlayback() }
      clockwork.sleep = nil
      player?.volume = Float(settings?.volume ?? 0.65)
    }
    for var alarm in desk.alarms where alarm.due(now) {
      alarm.fired = now
      desk.alarms.removeAll { $0.id == alarm.id }
      if !alarm.days.isEmpty { desk.alarms.append(alarm) }
      if let list = playlists.first(where: { $0.id == alarm.list }), !list.trackIDs.isEmpty {
        clockwork.fade = Double(alarm.fade)
        clockwork.ramp = alarm.fade > 0 ? now : nil
        runList(list.trackIDs.compactMap(track))
      }
    }
    if now.timeIntervalSince(clockwork.scan) > 300 && !importing {
      clockwork.scan = now
      if !desk.folders.isEmpty { importURLs(desk.folders, automatic: true) }
      if let dest = desk.backup, now.timeIntervalSince(desk.lastBackup ?? .distantPast) >= 86400 {
        makeBackup(dest, automatic: true)
      }
    }
  }
  func transition(_ p: SoundEngine) {
    let c = clockwork
    let now = Date()
    let volume = Float(settings?.volume ?? 0.65)
    if let start = c.transition {
      let fraction = Float(min(1, now.timeIntervalSince(start) / max(0.01, c.overlap)))
      c.outgoing?.volume = volume * (1 - fraction)
      p.volume = volume * fraction
      if fraction >= 1 { c.cancelFade() }
    } else if let start = c.ramp {
      let f = min(1, now.timeIntervalSince(start) / max(0.01, c.fade))
      p.volume = volume * Float(f)
      if f >= 1 { c.ramp = nil }
    } else if let end = c.sleep, end.timeIntervalSince(now) < 20 {
      p.volume = volume * Float(max(0, end.timeIntervalSince(now) / 20))
    } else if desk.crossfade > 0, desk.stopAt == 0, !options.cars.contains(output.id),
      c.sleep == nil, !shuffle, repeatMode != 2, settings?.autoAdvance != false, pointB == nil,
      !videoVisible,
      let i = cursor, i + 1 < queue.count, duration > desk.crossfade * 2,
      duration - position <= desk.crossfade
    {
      c.requested = true
      next(automatic: true)
      c.requested = false
    }
  }
}
