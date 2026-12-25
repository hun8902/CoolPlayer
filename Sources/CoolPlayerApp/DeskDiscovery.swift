import SwiftUI

struct SavedRule: Codable, Identifiable {
  var id = UUID(), name = "", artist = "", album = "", genre = "", tag = ""
  var rating = 0, minBPM = 0, maxBPM = 0, duration = 0, excludeDays = 0
  func matches(_ t: Track, _ bpm: Int, _ last: Date?, now: Date = Date()) -> Bool {
    for (field, test) in [
      (t.artist, artist), (t.album, album), (t.genre ?? "", genre), (t.info.tags, tag),
    ] where !test.isEmpty && !field.localizedCaseInsensitiveContains(test) { return false }
    if rating > t.info.stars || minBPM > bpm || maxBPM > 0 && (bpm <= 0 || bpm > maxBPM)
      || duration > 0 && t.duration > Double(duration)
    {
      return false
    }
    if excludeDays > 0, let last, now.timeIntervalSince(last) < Double(excludeDays) * 86400 {
      return false
    }
    return true
  }
}
struct DayEntry: Codable {
  var plays = 0, seconds = 0.0, completed = 0, skips = 0, drive = 0
}
struct TimedProfile: Codable, Identifiable {
  var id = UUID()
  let device: String, from: Int, to: Int, tone: StudioTone
}
extension Listening {
  func period(_ code: Int, now: Date = Date()) -> Self {
    if code == 0 { return self }
    let cal = Calendar.current
    let today = cal.startOfDay(for: now)
    var start = today
    var end = cal.date(byAdding: .day, value: 1, to: today)!
    switch code {
    case 2: start = cal.date(byAdding: .day, value: -6, to: today)!
    case 3: start = cal.dateInterval(of: .month, for: today)!.start
    case 4: start = cal.dateInterval(of: .year, for: today)!.start
    case 5:
      start = cal.date(byAdding: .year, value: -1, to: today)!
      end = cal.date(byAdding: .day, value: 1, to: start)!
    default: break
    }
    var report = Self()
    for (id, row) in songs {
      var a = Row()
      var days = row.log ?? [:]
      for (key, count) in row.days where days[key] == nil { days[key] = DayEntry(plays: count) }
      for (key, entry) in days {
        let d = Date(timeIntervalSince1970: Double(key) ?? 0)
        guard start <= d, d < end else { continue }
        a.plays += entry.plays
        a.seconds += entry.seconds
        a.drive += entry.drive
        a.completed += entry.completed
        a.skips += entry.skips
        a.last = max(d, a.last)
      }
      if a.plays > 0 || a.seconds > 0 { report.songs[id] = a }
    }
    return report
  }
}
struct DiscoveryPanel: View {
  @EnvironmentObject var s: MusicStore
  @State var rule = SavedRule()
  @State var radio = 0
  @State var results: [Track]?
  var body: some View {
    Section("조건별 목록") {
      if !s.desk.rules.isEmpty {
        HStack {
          Menu("저장한 조건") {
            ForEach(s.desk.rules) { r in
              Button(r.name) {
                rule = r
                calculate()
              }
            }
          }.fixedSize()
          Button("새 조건") {
            rule = SavedRule()
            results = nil
          }
        }
      }
      TextField("가수", text: $rule.artist, prompt: Text("모든 가수"))
      TextField("앨범", text: $rule.album, prompt: Text("모든 앨범"))
      TextField("장르", text: $rule.genre, prompt: Text("모든 장르"))
      TextField("태그", text: $rule.tag, prompt: Text("모든 태그"))
      Picker("별점", selection: $rule.rating) {
        Text("상관없음").tag(0)
        ForEach(1..<6, id: \.self) { Text("★\($0) 이상").tag($0) }
      }
      Picker("빠르기", selection: tempo) {
        Text("상관없음").tag(0)
        Text("느린 곡 (90 BPM 이하)").tag(1)
        Text("보통 (90–120 BPM)").tag(2)
        Text("빠른 곡 (120 BPM 이상)").tag(3)
        if tempo.wrappedValue == 4 { Text("\(rule.minBPM)–\(rule.maxBPM) BPM").tag(4) }
      }
      Picker("곡 길이", selection: $rule.duration) {
        Text("상관없음").tag(0)
        ForEach([180, 240, 300, 600], id: \.self) { Text("\($0 / 60)분 이하").tag($0) }
        if ![0, 180, 240, 300, 600].contains(rule.duration) { Text("\(rule.duration)초 이하").tag(rule.duration) }
      }
      Picker("최근에 들은 곡", selection: $rule.excludeDays) {
        Text("포함").tag(0)
        ForEach([1, 7, 30, 90], id: \.self) { Text("\($0)일 안에 들은 곡 빼기").tag($0) }
        if ![0, 1, 7, 30, 90].contains(rule.excludeDays) { Text("\(rule.excludeDays)일 안에 들은 곡 빼기").tag(rule.excludeDays) }
      }
      Button("곡 찾기") { calculate() }.buttonStyle(.borderedProminent)
      HStack {
        TextField("조건 이름", text: $rule.name, prompt: Text("이름을 적으면 저장할 수 있습니다"))
        Button("조건 저장") {
          s.desk.rules.removeAll { $0.id == rule.id }
          s.desk.rules.append(rule)
          calculate()
        }.disabled(rule.name.isEmpty)
        if s.desk.rules.contains(where: { $0.id == rule.id }) {
          Button("저장한 조건 지우기") {
            s.desk.rules.removeAll { $0.id == rule.id }
            rule = SavedRule()
          }
        }
      }
    }
    Section("라디오 · 지금 곡에서 이어 고르기") {
      HStack {
        Picker("추천", selection: $radio) {
          ForEach(0..<6, id: \.self) { i in
            Text(
              ["비슷한 곡", "아직 안 들은 비슷한 곡", "같은 가수의 숨은 곡", "즐겨찾기의 다른 버전", "오랜만에 듣는 곡", "지금 시간대에 듣던 곡"][i]
            ).tag(i)
          }
        }
        Button("고르기") { recommend() }
      }
    }
    if let results {
      Section("\(results.count)곡") {
        if results.isEmpty {
          Text("맞는 곡이 없습니다. 조건을 줄여 보세요. 빠르기는 음향 설정에서 곡을 한 번 재야 알 수 있습니다.")
            .foregroundStyle(.secondary)
        } else {
          HStack {
            Button("모두 재생") { s.runList(results) }.buttonStyle(.borderedProminent)
            Button("섞어서 재생") { s.runList(SongQuery.shuffle(results)) }
            Button("재생목록으로 저장") { s.addList(rule.name.isEmpty ? "라디오" : rule.name, results) }
            Button("모두 선택") { s.selection = Set(results.map(\.id)) }
          }
        }
        ForEach(results.prefix(100)) { t in
          HStack {
            Text(t.title + " · " + t.subtitle).lineLimit(1)
            Spacer()
            Button("재생") { s.play(t, context: results) }
          }
        }
      }
    }
  }
  /// Slow, medium or fast; other limits saved before stay as they are.
  var tempo: Binding<Int> {
    Binding(
      get: {
        switch (rule.minBPM, rule.maxBPM) {
        case (0, 0): return 0
        case (0, 90): return 1
        case (90, 120): return 2
        case (120, 0): return 3
        default: return 4
        }
      },
      set: {
        guard $0 < 4 else { return }
        (rule.minBPM, rule.maxBPM) = [(0, 0), (0, 90), (90, 120), (120, 0)][$0]
      })
  }
  func calculate() {
    results = s.tracks.filter {
      rule.matches(
        $0, s.measurements[$0.id]?.bpm ?? 0, s.listening.songs[$0.id]?.last ?? $0.lastPlayed)
    }
  }
  func recommend() {
    let t = s.targetSong
    let h = s.listening
    switch radio {
    case 0, 1:
      let list = s.tracks.filter { radio == 0 || h.songs[$0.id]?.plays ?? 0 == 0 }
      results = h.mix(.similar, songs: list, current: t, analysis: s.measurements)
    case 2:
      results = s.tracks.filter { $0.artist == t?.artist && $0.id != t?.id }.sorted {
        (h.songs[$0.id]?.plays ?? 0) < (h.songs[$1.id]?.plays ?? 0)
      }
    case 3:
      let versions = Set(
        s.tracks.filter { $0.favorite && !$0.info.version.isEmpty }.map { $0.info.version })
      results = s.tracks.filter { !$0.favorite && versions.contains($0.info.version) }
    case 4: results = h.mix(.forgotten, songs: s.tracks, current: t, analysis: s.measurements)
    default:
      let i = Calendar.current.component(.hour, from: Date()) / 3
      results = s.tracks.filter { (h.songs[$0.id]?.periods[i] ?? 0) > 0 }.shuffled()
    }
  }
}
