import AVFoundation
import AVKit
import SwiftUI

enum DeskPage: String, CaseIterable {
  case discovery = "조건별 목록과 라디오"
  case library = "곡 모아 보기"
  case edit = "곡 정보와 북마크"
  case lists = "재생목록 · 폴더 · 백업"
  case tone = "소리 조절"
  case practice = "가사 맞추기와 연습"
  case concert = "긴 음원 나누기"
  case movie = "동영상"
  case record = "녹음과 허밍 검색"
  case ai = "보컬 분리와 곡 분석"
  case network = "서버와 NAS"
  case party = "함께 듣기"
  case vault = "비공개 보관함"
  case alarm = "알람과 수면 타이머"
  case phone = "휴대폰 연결"
  static let groups: [(name: String, pages: [DeskPage])] = [
    ("음악 고르기", [.library, .discovery, .lists]),
    ("듣기", [.tone, .alarm]),
    ("가사와 연습", [.practice, .record]),
    ("곡 다듬기", [.edit, .concert, .movie, .ai]),
    ("연결", [.phone, .network, .party]),
    ("보호", [.vault]),
  ]
  var symbol: String {
    switch self {
    case .discovery: return "radio"
    case .library: return "music.note.list"
    case .edit: return "tag"
    case .lists: return "folder"
    case .tone: return "slider.vertical.3"
    case .practice: return "text.quote"
    case .concert: return "scissors"
    case .movie: return "film"
    case .record: return "mic"
    case .ai: return "waveform"
    case .network: return "network"
    case .party: return "qrcode"
    case .vault: return "lock"
    case .alarm: return "alarm"
    case .phone: return "iphone"
    }
  }
  /// Other words people look for.
  var words: String {
    switch self {
    case .discovery: return "스마트 목록 규칙 추천 비슷한 곡 라디오 BPM 별점"
    case .library: return "탐색 검색 분류 장르 연도 폴더 중복 누락 리포트 CSV 셔플"
    case .edit: return "태그 장르 연도 별점 메모 버전 북마크 파일 다시 연결"
    case .lists: return "플레이리스트 M3U CSV 가져오기 내보내기 백업 복원 자동 추가"
    case .tone: return "EQ 이퀄라이저 31밴드 속도 키 음정 좌우 모노 크로스페이드 USB DAC"
    case .practice: return "싱크 LRC SRT 번역 발음 단어장 받아쓰기 구간 반복 A-B 쉐도잉"
    case .concert: return "공연 콘서트 CUE 시간표 하이라이트 추출 음질 검사 무음"
    case .movie: return "영상 화면 회전 소리 교체 싱크 장면 표지 MP4"
    case .record: return "마이크 메트로놈 기준음 악보 믹스 흥얼 콧노래"
    case .ai: return "AI 반주 MR 가사 초안 코드 조성 장르 악기 파이썬"
    case .network: return "HTTPS SMB WebDAV 스트리밍 공유 폴더 임시 저장"
    case .party: return "투표 QR 파티 TV 친구"
    case .vault: return "Touch ID 암호 숨기기 잠금"
    case .alarm: return "예약 요일 잠자기 자동 정지 단축어 셸 스크립트"
    case .phone: return "안드로이드 Android QR 갤럭시 원격 재생목록 보내기 받기"
    }
  }
  func fits(_ term: String) -> Bool {
    term.split(separator: " ").allSatisfy { (rawValue + " " + words).localizedCaseInsensitiveContains($0) }
  }
  /// These work on one song.
  var needsSong: Bool { [.edit, .tone, .practice, .concert, .movie, .record, .ai].contains(self) }
}
struct StudioDesk: View {
  @EnvironmentObject var s: MusicStore
  @StateObject var work = DeskWork()
  @State var page: DeskPage? = .library
  @State private var term = ""
  @AppStorage("studioColor") var color = 0
  @AppStorage("studioBlack") var black = false
  var body: some View {
    NavigationSplitView {
      VStack(spacing: 0) {
        TextField("도구 검색", text: $term).textFieldStyle(.roundedBorder).padding(.horizontal, 10).padding(.top, 8)
        List(selection: $page) {
          ForEach(DeskPage.groups, id: \.name) { group in
            let pages = group.pages.filter { $0.fits(term) }
            if !pages.isEmpty {
              Section(group.name) {
                ForEach(pages, id: \.self) { item in
                  Label(item.rawValue, systemImage: item.symbol).tag(item)
                }
              }
            }
          }
        }
      }.navigationSplitViewColumnWidth(min: 200, ideal: 215, max: 260)
    } detail: {
      VStack(spacing: 0) {
        HStack {
          Text(page?.rawValue ?? "도구 모음").font(.title2.bold())
          Spacer()
          if page?.needsSong == true {
            SongPicker(videos: page == .movie)
            if let t = s.targetSong, page != .movie || t.video == true {
              Button {
                if t.id == s.currentID { s.togglePlayback() } else { s.play(t) }
              } label: {
                Image(systemName: s.currentID == t.id && s.isPlaying ? "pause.fill" : "play.fill")
              }.help("재생 / 일시 정지")
            }
          }
        }.padding()
        Divider()
        Form { content }.formStyle(.grouped).textFieldStyle(.roundedBorder).environmentObject(work)
          .disabled(!s.ready)
        Divider()
        HStack {
          if work.running {
            ProgressView().controlSize(.small)
            Button("중지") { work.cancel() }
          }
          Text(work.message).lineLimit(3).textSelection(.enabled)
          Spacer()
          Toggle("청취 기록 남기지 않기", isOn: $s.desk.privateMode).toggleStyle(.switch)
        }.padding(12)
      }.background(black ? Color.black : Color.clear)
    }.frame(minWidth: 870, minHeight: 610).tint(Look.color(color)).id(color)
    .preferredColorScheme(black ? .dark : nil)
    .onDisappear { s.party.stop() }
  }
  @ViewBuilder var content: some View {
    switch page ?? .library {
    case .discovery: DiscoveryPanel()
    case .library: Explorer()
    case .lists: LibraryTools()
    case .network: NetworkPanel()
    case .party: VotePanel(room: s.party)
    case .vault: VaultPanel()
    case .alarm: AlarmPanel()
    case .phone: PhonePanel(link: s.phone)
    case .record: RecorderPanel()
    default:
      if let t = s.targetSong {
        Group {
          switch page {
          case .edit: TagPanel(t: t)
          case .tone: TonePanel(t: t)
          case .practice: PracticePanel(t: t)
          case .concert: ConcertPanel(t: t)
          case .movie: FilmPanel(t: t)
          case .ai: IntelligencePanel(t: t)
          default: EmptyView()
          }
        }.id(t.id)
      } else {
        Text("먼저 보관함에 음악을 추가하세요.")
      }
    }
  }
}
/// Which song the page works on. It follows the player until one is picked.
struct SongPicker: View {
  @EnvironmentObject var s: MusicStore
  var videos = false
  @State private var open = false
  @State private var term = ""
  private var found: [Track] {
    let all = videos ? s.tracks.filter { $0.video == true } : s.tracks
    return Array(SongFinder.find(term, in: all, s.listening, s.measurements).prefix(80))
  }
  private var shown: Track? { s.targetSong.flatMap { !videos || $0.video == true ? $0 : nil } }
  private func pick(_ id: UUID?) {
    s.studioID = id
    open = false
  }
  var body: some View {
    Button {
      open = true
    } label: {
      Label(
        shown.map { $0.title + " · " + $0.subtitle } ?? (videos ? "동영상 고르기" : "곡 고르기"), systemImage: videos ? "film" : "music.note"
      ).lineLimit(1).frame(maxWidth: 300)
    }.help("작업할 곡 바꾸기").popover(isPresented: $open, arrowEdge: .bottom) {
      VStack(alignment: .leading, spacing: 10) {
        TextField(videos ? "동영상 검색" : "곡, 가수, 앨범 검색", text: $term).textFieldStyle(.roundedBorder)
        if s.studioID != nil, let now = s.current, !videos || now.video == true {
          Button("지금 듣는 곡으로 · " + now.title) { pick(nil) }.lineLimit(1)
        }
        if found.isEmpty {
          Text(videos ? "보관함에 동영상이 없습니다." : "맞는 곡이 없습니다.").foregroundStyle(.secondary)
          if videos { Button("동영상 추가…") { s.chooseFiles() } }
          Spacer()
        } else {
          List(found) { t in
            Button {
              pick(t.id)
            } label: {
              VStack(alignment: .leading) {
                Text(t.title).lineLimit(1)
                Text(t.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
              }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
            }.buttonStyle(.plain)
          }
        }
      }.padding(14).frame(width: 340, height: 380)
    }
  }
}
/// A place in a song: typed as minutes and seconds, or taken from what is playing.
struct TimeBox: View {
  let label: String
  @Binding var value: Double
  var now: Double?
  @State private var text = ""
  var body: some View {
    HStack(spacing: 6) {
      Text(label)
      TextField(label, text: $text, prompt: Text(verbatim: "00:00.000")).labelsHidden().monospacedDigit()
        .frame(width: 92)
      if let now { Button("지금 위치") { value = now }.help("지금 듣는 곳을 " + label + "으로") }
    }.fixedSize()
      .onChange(of: text) { _, raw in
        if let v = try? Chapters.seconds(raw), abs(v - value) > 0.0005 { value = v }
      }
      .onChange(of: value, initial: true) { _, v in
        if let shown = try? Chapters.seconds(text), abs(shown - v) <= 0.0005 { return }
        text = Chapters.time(v)
      }
  }
}
struct DeskMini: View {
  @EnvironmentObject var s: MusicStore
  @Environment(\.openWindow) var open
  @AppStorage("studioRound") var round = false
  var body: some View {
    VStack(spacing: 12) {
      if let t = s.current {
        if let art = t.artwork, let img = NSImage(contentsOf: art) {
          Image(nsImage: img).resizable().scaledToFill().frame(width: 140, height: 140).clipShape(
            RoundedRectangle(cornerRadius: round ? 70 : 10))
        }
        Text(t.title).bold()
        Text(t.subtitle).foregroundStyle(.secondary)
        if let i = s.activeLine, s.lyrics.indices.contains(i) {
          Text(s.lyrics[i].text).lineLimit(2)
        }
      }
      HStack(spacing: 20) {
        Button {
          s.previous()
        } label: {
          Image(systemName: "backward.fill")
        }
        Button {
          s.togglePlayback()
        } label: {
          Image(systemName: s.isPlaying ? "pause.fill" : "play.fill")
        }
        Button {
          s.next()
        } label: {
          Image(systemName: "forward.fill")
        }
        Button {
          if let id = s.currentID { s.toggleFavorite(id) }
        } label: {
          Image(systemName: s.current?.favorite == true ? "heart.fill" : "heart")
        }
      }.buttonStyle(.plain).font(.title2)
      Button("도구 모음 열기") {
        NSApp.activate(ignoringOtherApps: true)
        open(id: "studio")
      }
    }.padding().frame(width: 280)
  }
}
/// How every window looks, with a sample that changes at once.
struct AppearanceSettings: View {
  enum Mode: String, CaseIterable { case system = "Mac 설정", light = "라이트", dark = "다크", black = "블랙" }
  @AppStorage("studioMini") var mini = false
  @AppStorage("artBackdrop") var backdrop = true
  @AppStorage("studioBlack") var black = false
  @AppStorage("studioColor") var color = 0
  @AppStorage("studioRound") var round = false
  @Environment(\.colorScheme) var scheme
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var settings: AppSettings
  var mode: Binding<Mode> {
    Binding(
      get: {
        black ? .black : settings.appearance == .dark ? .dark : settings.appearance == .light ? .light : .system
      },
      set: { m in
        black = m == .black
        if m != .black { settings.appearance = m == .dark ? .dark : m == .light ? .light : .system }
      })
  }
  var sample: some View {
    HStack(spacing: 16) {
      CoverArt(url: s.current?.artwork).frame(width: 72, height: 72)
        .clipShape(RoundedRectangle(cornerRadius: round ? 36 : 6))
      VStack(alignment: .leading, spacing: 6) {
        Text(s.current?.title ?? "좋아하는 노래").font(.headline).lineLimit(1)
        Text(s.current?.subtitle ?? "가수 이름").foregroundStyle(.secondary).lineLimit(1)
        Capsule().fill(.quaternary).frame(height: 4).overlay(alignment: .leading) {
          Capsule().fill(Look.color(color)).frame(width: 130)
        }
      }
      Image(systemName: "play.fill").foregroundStyle(.white).frame(width: 40, height: 40)
        .background(Look.color(color), in: Circle())
    }.padding(16).background {
      ZStack {
        black ? Color.black : Color.canvas
        if backdrop { CoverField(url: s.current?.artwork, moving: false).overlay(Color.black.opacity(black ? 0.4 : 0)) }
      }.clipShape(RoundedRectangle(cornerRadius: 12))
    }.environment(\.colorScheme, backdrop ? .dark : scheme)   // as on the playing screen: light words over a cover
    .accessibilityElement(children: .ignore).accessibilityLabel("화면 예시")
  }
  var body: some View {
    Section("화면") {
      sample
      Picker("화면 모드", selection: mode) {
        ForEach(Mode.allCases, id: \.self) { Text($0.rawValue).tag($0) }
      }.pickerStyle(.segmented)
      LabeledContent("강조색") {
        HStack(spacing: 10) {
          ForEach(Look.colors.indices, id: \.self) { i in
            Button {
              color = i
            } label: {
              Circle().fill(Look.color(i)).frame(width: 22, height: 22).padding(4)
                .overlay { if color == i { Circle().stroke(Look.color(i), lineWidth: 2) } }
            }.buttonStyle(.plain).help(Look.colors[i].name).accessibilityLabel(Look.colors[i].name)
              .accessibilityAddTraits(color == i ? .isSelected : [])
          }
        }
      }
      Toggle("재생 화면을 표지 색으로 꾸미기", isOn: $backdrop)
      Toggle("둥근 표지", isOn: $round)
      Toggle("메뉴 막대에 작은 플레이어 두기", isOn: $mini)
    }
  }
}
struct Explorer: View {
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @State var query = ""
  @State var by = "전체"
  @State var value = ""
  @State var name = ""
  @State var limit = 100
  @State var period = 0
  static let splits = ["아티스트", "앨범", "장르", "연도", "폴더", "태그", "별점", "앨범 아티스트", "작곡가", "파일 형식"]
  static let gathered = [
    "최근 추가", "최근 재생", "즐겨찾기", "북마크", "대표 버전", "등록한 폴더", "가사 없음", "표지 없음", "중복 후보", "누락 파일",
  ]
  func group(_ t: Track) -> String {
    switch by {
    case "아티스트": return t.artist
    case "앨범": return t.albumKey
    case "앨범 아티스트": return t.info.albumArtist
    case "작곡가": return t.info.composer
    case "파일 형식": return t.url.pathExtension.uppercased()
    case "장르": return t.genre ?? ""
    case "연도": return t.info.year
    case "폴더": return t.url.deletingLastPathComponent().path
    case "태그": return t.info.tags
    case "별점": return "\(t.info.stars)"
    default: return ""
    }
  }
  var filtered: [Track] {
    var a = SongFinder.find(query, in: s.tracks, s.listening, s.measurements)
    if period != 0 {
      let data = s.listening.period(period)
      a.removeAll { data.songs[$0.id] == nil }
    }
    if by == "최근 추가" {
      a.sort { $0.added > $1.added }
    } else if by == "최근 재생" {
      a.removeAll { $0.lastPlayed == nil }
      a.sort { ($0.lastPlayed ?? .distantPast) > ($1.lastPlayed ?? .distantPast) }
    } else if by == "즐겨찾기" {
      a.removeAll { !$0.favorite }
    } else if by == "가사 없음" {
      a.removeAll { !$0.needsWords }
    } else if by == "표지 없음" {
      a.removeAll { $0.artwork != nil }
    } else if by == "북마크" {
      a.removeAll { $0.info.bookmarks.isEmpty }
    } else if by == "등록한 폴더" {
      a.removeAll { t in !s.desk.folders.contains { t.url.path.hasPrefix($0.path + "/") } }
    } else if by == "중복 후보" {
      let d = Dictionary(grouping: a) { ($0.title + "|" + $0.artist).lowercased() }
      a = d.values.filter { $0.count > 1 }.flatMap { $0 }.sorted { $0.title < $1.title }
    } else if by == "누락 파일" {
      a.removeAll { FileManager.default.fileExists(atPath: $0.url.path) }
    } else if by == "대표 버전" {
      a.removeAll { !$0.info.primary }
    } else if !value.isEmpty {
      a.removeAll { group($0) != value }
    }
    return a
  }
  var body: some View {
    let items = filtered
    let stats = s.listening.period(period)
    let saved = s.desk.searches.contains(query)
    Section {
      TextField("찾기", text: $query, prompt: Text("제목, 가수, 가사 한 줄, 듣고 싶은 음악"))
      Text("‘2000년대 발라드’, ‘별점 4 이상 가사 있는 곡’, ‘운전할 때 자주 들은 신나는 노래 두 시간’처럼 적어도 됩니다.")
        .font(.caption).foregroundStyle(.secondary)
      HStack {
        Picker("모아 보기", selection: $by) {
          Text("모든 곡").tag("전체")
          Section("나누어 보기") { ForEach(Self.splits, id: \.self) { Text($0) } }
          Section("골라 보기") { ForEach(Self.gathered, id: \.self) { Text($0) } }
        }.onChange(of: by) { _, _ in value = "" }
        if Self.splits.contains(by) {
          Picker("", selection: $value) {
            Text("모두").tag("")
            ForEach(Set(s.tracks.map(group)).subtracting([""]).sorted(), id: \.self) { Text($0) }
          }.labelsHidden()
        }
      }
      Picker("들은 때", selection: $period) {
        ForEach(0..<6, id: \.self) { i in
          Text(["언제든", "오늘", "최근 7일", "이번 달", "올해", "작년 오늘"][i]).tag(i)
        }
      }
      if !query.isEmpty || !s.desk.searches.isEmpty {
        HStack {
          if !query.isEmpty {
            Button(saved ? "저장한 검색에서 빼기" : "이 검색 저장") {
              if saved { s.desk.searches.removeAll { $0 == query } } else { s.desk.searches.append(query) }
            }
          }
          if !s.desk.searches.isEmpty {
            Menu("저장한 검색") { ForEach(s.desk.searches, id: \.self) { q in Button(q) { query = q } } }.fixedSize()
          }
        }
      }
    }
    Section("\(items.count)곡 · \(ListeningView.span(items.reduce(0){$0+$1.duration}))") {
      HStack {
        Button("모두 재생") { s.runList(items) }.buttonStyle(.borderedProminent)
        Button("섞어서 재생") { s.runList(SongQuery.shuffle(items)) }.help("같은 가수가 이어지지 않게 섞습니다")
        Button("모두 선택") { s.selection = Set(items.map(\.id)) }
        Button("표로 저장 (CSV)…") { w.write(report(items), "Listening.csv") }
      }.disabled(items.isEmpty)
      HStack {
        TextField("재생목록 이름", text: $name, prompt: Text(query.isEmpty ? "새 목록" : query))
        Button("재생목록으로 저장") {
          s.addList(name.isEmpty ? query : name, items)
          w.message = "재생목록을 만들었습니다."
          name = ""
        }.disabled(items.isEmpty)
      }
      ForEach(items.prefix(limit)) { t in
        HStack {
          Button {
            if s.selection.contains(t.id) {
              s.selection.remove(t.id)
            } else {
              s.selection.insert(t.id)
            }
          } label: {
            Image(systemName: s.selection.contains(t.id) ? "checkmark.circle.fill" : "circle")
          }.buttonStyle(.plain)
          Text(t.title + " · " + t.subtitle).lineLimit(1)
          Spacer()
          Text((t.info.stars > 0 ? "★\(t.info.stars) · " : "") + "\(stats.songs[t.id]?.plays ?? 0)번").foregroundStyle(.secondary)
          Button("재생") { s.play(t, context: items) }
        }
      }
      if items.count > limit { Button("100곡 더 보기") { limit += 100 } }
    }
  }
  func report(_ list: [Track]) -> String {
    func cell(_ v: String) -> String {
      let prefix = v.first.map { "=+-@\t\r".contains($0) } == true ? "'" : ""
      return "\"" + prefix + v.replacingOccurrences(of: "\"", with: "\"\"") + "\""
    }
    let stats = s.listening.period(period)
    var out = ["title,artist,album,genre,year,stars,plays,seconds,completed,skips,drive,bpm"]
    for t in list {
      let h = stats.songs[t.id] ?? Listening.Row()
      let columns = [
        t.title, t.artist, t.album, t.genre ?? "", t.info.year, String(t.info.stars),
        String(h.plays), String(h.seconds), String(h.completed), String(h.skips), String(h.drive),
        String(s.measurements[t.id]?.bpm ?? 0),
      ]
      out.append(columns.map(cell).joined(separator: ","))
    }
    return out.joined(separator: "\r\n")
  }
}
struct TagPanel: View {
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  let t: Track
  @State var info = SongDetails()
  @State var genre = ""
  @State var artist = ""
  @State var album = ""
  @State var title = ""
  var body: some View {
    Section("곡 정보 · 원본 파일은 바뀌지 않습니다") {
      TextField("곡명", text: $title)
      TextField("아티스트", text: $artist)
      TextField("앨범", text: $album)
      HStack {
        TextField("앨범 아티스트", text: $info.albumArtist)
        TextField("작곡가", text: $info.composer)
      }
      HStack {
        TextField("디스크", text: $info.disc)
        TextField("트랙 번호", text: $info.number)
      }
      Button("같은 앨범에 표지 적용") {
        let ids = Set(s.tracks.filter { $0.albumKey == t.albumKey }.map(\.id))
        if DeskFile.confirm("같은 앨범의 \(ids.count)곡에 이 표지를 연결할까요?") {
          s.modify(ids) { $0.artwork = t.artwork }
        }
      }.disabled(t.album.isEmpty || t.artwork == nil)
      TextField("장르", text: $genre)
      TextField("연도", text: $info.year)
      TextField("다른 가수 이름", text: $info.alias, prompt: Text("영문 이름 등. 검색과 가사 찾기에 씁니다"))
      TextField("태그", text: $info.tags, prompt: Text("#비오는날 #운동"))
      TextField("메모", text: $info.notes, axis: .vertical)
      LabeledContent("별점") {
        HStack(spacing: 4) {
          ForEach(1...5, id: \.self) { n in
            Button {
              info.stars = info.stars == n ? 0 : n
            } label: {
              Image(systemName: n <= info.stars ? "star.fill" : "star")
            }.buttonStyle(.plain).foregroundStyle(n <= info.stars ? Color.yellow : .secondary)
              .accessibilityLabel("별점 \(n)")
          }
        }
      }
      TextField("같은 노래 묶음", text: $info.version, prompt: Text("라이브·리믹스에 같은 이름을 적으면 묶입니다"))
      if !info.version.isEmpty { Toggle("이 묶음의 대표 곡", isOn: $info.primary) }
      HStack {
        Button("저장") {
          let ids = Set(
            s.tracks.filter {
              $0.id == t.id
                || info.primary && !info.version.isEmpty && $0.info.version == info.version
            }.map(\.id))
          s.modify(ids) { v in
            if v.id == t.id {
              v.details = info
              v.genre = genre
              v.artist = artist
              v.album = album
              v.title = title
            } else {
              v.details?.primary = false
            }
          }
          w.message = "저장했습니다."
        }.disabled(title.isEmpty)
        Button("고른 \(s.selection.count)곡에도 장르·연도·태그·별점 넣기") {
          if DeskFile.confirm("선택한 곡의 네 항목을 현재 값으로 바꿀까요?") {
            s.modify(s.selection) { v in
              var a = v.info
              a.year = info.year
              a.tags = info.tags
              a.stars = info.stars
              v.details = a
              v.genre = genre
            }
          }
        }.disabled(s.selection.isEmpty)
      }
      Text(t.url.path).font(.caption).textSelection(.enabled)
      if !FileManager.default.fileExists(atPath: t.url.path) {
        Button("이동한 원본 다시 연결…") {
          if let u = DeskFile.open() {
            let folder = s.extras.folder
            w.start("미디어 확인 중") { _ in
              MusicStore.inspect(u, folder: folder)
            } done: { new in
              guard new.duration >= t.begin + t.duration - 1, new.duration > 0, !new.codec.isEmpty
              else {
                w.message = "길이나 형식이 맞지 않습니다."
                return
              }
              s.modify(Set(s.tracks.filter { $0.url == t.url }.map(\.id))) { $0.url = u }
            }
          }
        }
      }
    }.onAppear {
      info = t.info
      genre = t.genre ?? ""
      artist = t.artist
      album = t.album
      title = t.title
    }
    let versions = s.tracks.filter { !t.info.version.isEmpty && $0.info.version == t.info.version }
    if versions.count > 1 { Section("같은 노래의 다른 버전") {
      ForEach(versions) {
        v in
        Button((v.info.primary ? "★ " : "") + v.title) {
          let p = s.position
          s.studioID = v.id
          s.play(v)
          if s.currentID == v.id { s.seek(p) }
        }
      }
    } }
    Section("북마크") {
      Button("지금 듣는 곳에 북마크") {
        info.bookmarks.append(s.position)
        s.modify([t.id]) { $0.details = info }
      }.disabled(t.id != s.currentID)
      ForEach(info.bookmarks.indices, id: \.self) { i in
        HStack {
          Button(Chapters.time(info.bookmarks[i])) {
            if s.currentID != t.id { s.play(t) }
            if s.currentID == t.id { s.seek(info.bookmarks[i]) }
          }
          Spacer()
          Button("삭제") {
            info.bookmarks.remove(at: i)
            s.modify([t.id]) { $0.details = info }
          }
        }
      }
    }
  }
}
