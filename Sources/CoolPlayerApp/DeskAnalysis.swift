import AVFoundation
import SwiftUI

@MainActor final class MicSession: NSObject, ObservableObject, AVAudioRecorderDelegate {
  @Published var recording = false
  @Published var level = 0.0
  @Published var status = ""
  private var mic: AVAudioRecorder?, timer: Timer?, generation = UUID()
  private var callback: ((URL) -> Void)?
  func begin(at folder: URL, hum: Bool, finish: @escaping (URL) -> Void) async {
    let ticket = UUID()
    generation = ticket
    guard await AVCaptureDevice.requestAccess(for: .audio) else {
      status = "시스템 설정에서 마이크 접근을 허용하세요."
      return
    }
    guard generation == ticket, NSApp.isActive else { return }
    do {
      try FileManager.default.createDirectory(
        at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
      let url = folder.appendingPathComponent(UUID().uuidString + ".m4a")
      let r = try AVAudioRecorder(
        url: url,
        settings: [
          AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44100, AVNumberOfChannelsKey: 1,
          AVEncoderBitRateKey: 128000,
        ])
      r.delegate = self
      r.isMeteringEnabled = true
      guard r.record(forDuration: hum ? 20 : 600) else {
        throw ToolFailure(message: "녹음 장치를 시작할 수 없습니다.")
      }
      mic = r
      recording = true
      callback = finish
      timer = Timer.scheduledTimer(withTimeInterval: 0.15, repeats: true) { [weak self] _ in
        Task { @MainActor in
          guard let self, let m = self.mic else { return }
          m.updateMeters()
          self.status = clockText(m.currentTime)
          self.level = min(1, max(0, Double(m.averagePower(forChannel: 0) + 60) / 60))
        }
      }
    } catch { status = error.localizedDescription }
  }
  nonisolated func audioRecorderDidFinishRecording(
    _ recorder: AVAudioRecorder, successfully flag: Bool
  ) {
    Task { @MainActor in if mic === recorder { finish(success: flag) } }
  }
  func finish(success: Bool = true) {
    generation = UUID()
    guard let r = mic else { return }
    timer?.invalidate()
    timer = nil
    mic = nil
    r.delegate = nil
    r.stop()
    recording = false
    level = 0
    let done = callback
    callback = nil
    if success {
      done?(r.url)
    } else {
      status = "녹음 실패"
      try? FileManager.default.removeItem(at: r.url)
    }
  }
}
struct RecorderPanel: View {
  @EnvironmentObject var w: DeskWork
  @EnvironmentObject var s: MusicStore
  @StateObject var mic = MicSession()
  @State var take: URL?
  @State var files = [URL]()
  @State var start = 0.0
  @State var lag = 0
  @State var backing = 0.6
  @State var vocal = 1.0
  @State var player: AVAudioPlayer?
  @State var hits = [(Track, Double)]()
  @State var monitor = false
  @State var hum = false
  @State var backingID: UUID?
  var folder: URL { s.extras.folder.appendingPathComponent("Takes") }
  var body: some View {
    RhythmPanel()
    Section("녹음 · 최대 10분") {
      Toggle("곡을 들으면서 녹음하기 · 헤드폰을 쓰세요", isOn: $monitor)
      HStack {
        if mic.recording {
          ProgressView(value: mic.level)
          Text(mic.status)
          Button("녹음 끝내기") { mic.finish() }
        } else {
          Button("녹음 시작") { record(false) }.buttonStyle(.borderedProminent)
          Button("흥얼거려서 곡 찾기 · 20초") { record(true) }
          Button("파일 열기…") { if let u = DeskFile.open() { take = u } }
          Text(mic.status)
        }
      }.disabled(w.running)
      Text("흥얼거릴 때는 5초 넘게 멜로디를 불러 주세요. 다른 앱으로 옮기면 녹음이 끝납니다.").font(.caption)
      if take != nil || !files.isEmpty { Picker("녹음한 것", selection: $take) {
        Text("고르세요").tag(nil as URL?)
        if let take, !files.contains(take) { Text(take.lastPathComponent).tag(Optional(take)) }
        ForEach(files, id: \.self) { u in
          Text(
            (try? u.resourceValues(forKeys: [.creationDateKey]).creationDate?.formatted())
              ?? u.lastPathComponent
          ).tag(Optional(u))
        }
      } }
      if let take { controls(take) }
    }.onAppear { refresh() }.onDisappear {
      mic.finish()
      player?.stop()
    }.onReceive(
      NotificationCenter.default.publisher(for: NSApplication.didResignActiveNotification)
    ) { _ in mic.finish() }
    if let t = s.targetSong, let take { mixer(t, take) }
    if !hits.isEmpty {
      Section("비슷한 곡") {
        ForEach(hits.indices, id: \.self) { i in
          Button("\(i + 1). \(hits[i].0.title) · \(hits[i].0.subtitle)") { s.play(hits[i].0) }
        }
      }
    }
  }
  func refresh() {
    let paths =
      (try? FileManager.default.contentsOfDirectory(
        at: folder, includingPropertiesForKeys: [.creationDateKey])) ?? []
    files = paths.filter { $0.pathExtension == "m4a" }.sorted { a, b in
      ((try? a.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? .distantPast)
        > ((try? b.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? .distantPast)
    }
  }
  func record(_ search: Bool) {
    guard !w.running else { return }
    player?.stop()
    hum = search
    if s.isPlaying && (search || !monitor) { s.togglePlayback() }
    Task {
      await mic.begin(at: search ? FileManager.default.temporaryDirectory : folder, hum: search) {
        url in
        if let id = backingID, s.currentID == id, s.isPlaying { s.togglePlayback() }
        backingID = nil
        if search {
          find(url, remove: true)
        } else {
          refresh()
          take = url
        }
      }
      if mic.recording, !search, monitor, let t = s.targetSong {
        start = t.id == s.currentID ? s.position : 0
        if t.id != s.currentID { s.play(t) } else if !s.isPlaying { s.togglePlayback() }
        backingID = t.id
      }
    }
  }
  func controls(_ url: URL) -> some View {
    HStack {
      Button("듣기") {
        w.attempt {
          if s.isPlaying { s.togglePlayback() }
          player = try AVAudioPlayer(contentsOf: url)
          player?.volume = Float(s.settings?.volume ?? 0.65)
          player?.play()
        }
      }
      Button("멈추기") { player?.stop() }
      Button("이 멜로디로 곡 찾기") { find(url, remove: false) }
      Button("파일로 저장…") {
        if let u = DeskFile.save("Recording." + url.pathExtension) {
          w.attempt { try FileManager.default.copyItem(at: url, to: u) }
        }
      }
      if files.contains(url) {
        Button("지우기") {
          if DeskFile.confirm("앱에 저장한 녹음을 삭제할까요?") {
            w.attempt {
              try FileManager.default.removeItem(at: url)
              take = nil
              refresh()
            }
          }
        }
      }
    }.disabled(mic.recording || w.running)
  }
  func find(_ u: URL, remove: Bool) {
    if w.running {
      if remove { try? FileManager.default.removeItem(at: u) }
      return
    }
    let tracks = s.tracks
    w.start("보관함에서 비슷한 멜로디를 찾는 중") { p -> [(Track, Double)] in
      defer { if remove { try? FileManager.default.removeItem(at: u) } }
      let list: [[Any]] = tracks.enumerated().map {
        [$0.offset, $0.element.url.path, $0.element.begin, $0.element.duration]
      }
      let data = try p.script(
        ["hum", u.path, "0", "20"], input: JSONSerialization.data(withJSONObject: list))
      let out = try JSONDecoder().decode([[Double]].self, from: data)
      return out.map { (tracks[Int($0[0])], $0[1]) }
    } done: {
      hits = $0
      w.message = $0.isEmpty ? "비슷한 곡을 찾지 못했습니다." : "비슷한 곡 \($0.count)곡을 찾았습니다."
    }
  }
  func mixer(_ t: Track, _ u: URL) -> some View {
    Section("곡과 녹음 합치기") {
      Text(t.title).bold()
      HStack {
        TimeBox(label: "곡에서 시작할 곳", value: $start, now: s.currentID == t.id ? s.position : nil)
        Stepper(
          lag == 0 ? "녹음 시간 그대로" : String(format: "녹음을 %.2f초 %@", abs(Double(lag)) / 1000, lag > 0 ? "앞으로" : "뒤로"),
          value: $lag, in: -60000...60000, step: 20)
      }
      Slider(value: $backing, in: 0...1) { Text("곡 크기") }
      Slider(value: $vocal, in: 0...1) { Text("녹음 크기") }
      HStack {
        Button("합쳐서 저장 (WAV)…") { mix(t, u) }
        Button("음정 비교 표 저장 (CSV)…") { compare(t, u) }
      }.disabled(
        start < 0 || start >= t.duration || !(-60000...60000).contains(lag) || w.running
          || mic.recording)
    }
  }
  func compare(_ t: Track, _ u: URL) {
    let args = [
      "pitch", t.url.path, String(t.begin + start), String(t.duration - start), u.path,
      String(-lag),
    ]
    w.start("음정 비교 중") { p in
      try JSONDecoder().decode(String.self, from: p.script(args))
    } done: {
      w.write($0, "Pitch.csv")
    }
  }
  func mix(_ t: Track, _ u: URL) {
    guard let url = DeskFile.save("Mix.wav") else { return }
    let shift =
      lag <= 0 ? "adelay=\(-lag):all=1" : "atrim=start=\(Double(lag)/1000),asetpts=PTS-STARTPTS"
    let filter =
      "[0:a:0]volume=\(backing)[a];[1:a:0]\(shift),volume=\(vocal)[b];[a][b]amix=inputs=2:duration=shortest:normalize=0,alimiter=limit=0.95:level=0[out]"
    let args = [
      "-ss", String(t.begin + start), "-i", t.url.path, "-i", u.path, "-filter_complex", filter,
      "-map", "[out]", "-t", String(min(t.duration - start, 600)), "-ar", "16000", "-ac", "1",
      "-c:a", "pcm_s16le",
    ]
    w.start("믹싱 중") {
      try $0.render(args, to: url)
    } done: { _ in
      NSWorkspace.shared.activateFileViewerSelecting([url])
    }
  }
}
struct StudioAnalysis: Decodable {
  struct Chord: Decodable { let ms: Int, name: String }
  struct Word: Decodable { let ms: Int, end: Int, text: String }
  let schema: String, keyCandidate: String, highlightMs: Int, startMs: Int, chords: [Chord],
    spectrum: [[Int]], spectrumStepMs: Int
  var lyrics: String?, words: [Word]?, translation: String?
  static func load(_ url: URL) throws -> Self {
    let a = try JSONDecoder().decode(Self.self, from: Data(contentsOf: url))
    guard a.schema == "coolplayer.studio.1", a.spectrumStepMs > 0,
      (0..<1_000_000_000_000).contains(a.startMs), (0...600000).contains(a.highlightMs),
      a.chords.allSatisfy({ (0...600000).contains($0.ms) })
    else { throw ToolFailure(message: "Studio.json 형식을 확인하세요.") }
    return a
  }
}
struct IntelligencePanel: View {
  let t: Track
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @State var tags = [(String, Double)]()
  @State var report: StudioAnalysis?
  @State var folder: URL?
  @State var mode = "all"
  @State var start = 0.0
  @State var english = true
  @State var runtime = DeskProcess.python
  var body: some View {
    Section("보컬 분리와 곡 분석 · 최대 10분") {
      Picker("할 일", selection: $mode) {
        Text("모두").tag("all")
        Text("보컬과 반주 나누기").tag("stems")
        Text("노래를 듣고 가사 적기").tag("lyrics")
        Text("조성과 코드, 하이라이트 찾기").tag("analysis")
      }
      TimeBox(label: "시작", value: $start, now: s.currentID == t.id ? s.position : nil)
      if mode == "all" || mode == "lyrics" { Toggle("영어 번역도 만들기", isOn: $english) }
      HStack {
        Button("저장할 폴더를 고르고 시작…") { analyze() }.buttonStyle(.borderedProminent).disabled(
          start < 0 || t.duration - start < 1 || w.running)
        Button("전에 분석한 결과 열기…") {
          if let url = DeskFile.open() {
            w.attempt {
              report = try StudioAnalysis.load(url)
              folder = url.deletingLastPathComponent()
              s.phone.analysis = try? Data(contentsOf: url)
            }
          }
        }.help("결과 폴더의 Studio.json")
      }
      Text("이 Mac 안에서 처리합니다. 몇 분 걸릴 수 있습니다.").font(.caption).foregroundStyle(.secondary)
    }
    if let a = report { results(a) }
    Section("장르와 악기 알아보기") {
      Button("처음 90초 들어 보기") { classify() }.disabled(w.running)
      ForEach(tags.indices, id: \.self) { i in
        HStack {
          let label = tags[i].0
          Text("\(label) · \(tags[i].1,specifier:"%.0f")%")
          Spacer()
          Button("장르로") { s.modify([t.id]) { $0.genre = label } }
          Button("태그로") {
            s.modify([t.id]) { v in
              var d = v.info
              d.tags += "#" + label + " "
              v.details = d
            }
          }
        }
      }
      Text("짐작한 결과입니다. 맞는 것만 골라 넣으세요.").font(.caption).foregroundStyle(.secondary)
    }
    Section {
      DisclosureGroup("분석 도구 설정") {
        Text(runtime).font(.callout.monospaced()).textSelection(.enabled)
        Button("다른 Python 고르기…") {
          if let u = DeskFile.open(), FileManager.default.isExecutableFile(atPath: u.path),
            DeskFile.confirm("내가 설치한 분석용 Python인지 확인하세요.\n\(u.path)")
          {
            UserDefaults.standard.set(u.path, forKey: "studioPython")
            runtime = u.path
          }
        }
        Text("음정·흥얼거림·소리 맞추기에는 NumPy, 장르에는 TensorFlow, 보컬 분리와 가사 적기에는 Demucs와 Whisper가 설치된 Python이 필요합니다.")
          .font(.caption).foregroundStyle(.secondary)
      }
    }
  }
  func classify() {
    w.start("장르와 악기를 알아보는 중") { p -> [(String, Double)] in
      let d = try p.script(["tags", t.url.path, String(t.begin), String(t.duration)])
      let rows = try JSONSerialization.jsonObject(with: d) as? [[Any]] ?? []
      return rows.compactMap { row in
        guard row.count == 2, let name = row[0] as? String, let score = row[1] as? Double else {
          return nil
        }
        return (name, score)
      }
    } done: {
      tags = $0
    }
  }
  func analyze() {
    guard let dest = DeskFile.open(true) else { return }
    let args =
      [
        t.url.path, "--out", dest.path, "--from-seconds", String(t.begin + start), "--length",
        String(min(600, t.duration - start)), "--mode", mode,
      ] + (english ? ["--english"] : [])
    w.start("분석하는 중 · 몇 분 걸릴 수 있습니다") { p -> (StudioAnalysis, URL) in
      let data = try p.script(args, ai: true)
      let dir = URL(
        fileURLWithPath: String(
          String(decoding: data, as: UTF8.self).split(separator: "\n").last ?? ""))
      return (try StudioAnalysis.load(dir.appendingPathComponent("Studio.json")), dir)
    } done: {
      report = $0.0
      folder = $0.1
      s.phone.analysis = try? Data(contentsOf: $0.1.appendingPathComponent("Studio.json"))
    }
  }
  func jump(_ time: Double) {
    if s.currentID != t.id { s.play(t) }
    if s.currentID == t.id { s.seek(time) }
  }
  func results(_ a: StudioAnalysis) -> some View {
    let offset = Double(a.startMs) / 1000 - t.begin
    return Section("분석 결과 · 조성 " + a.keyCandidate) {
      HStack {
        Button("하이라이트 듣기") { jump(offset + Double(a.highlightMs) / 1000) }
        Button("하이라이트로 추가") {
          let from = offset + Double(a.highlightMs) / 1000
          guard from >= 0, t.duration - from > 0.25 else {
            w.message = "이 곡에 없는 부분입니다."
            return
          }
          var v = t
          v.id = UUID()
          v.offset = t.begin + from
          v.duration = min(30, t.duration - from)
          v.album = t.title
          v.title += " · AI"
          v.lyrics = "";v.lyricInfo=nil
          v.details = nil
          s.commitChapters([v])
        }
        if let folder {
          Button("결과 폴더 열기") { NSWorkspace.shared.open(folder) }
          Button("나눈 소리를 보관함에 넣기") {
            let stems =
              (try? FileManager.default.contentsOfDirectory(
                at: folder, includingPropertiesForKeys: nil))?.filter { $0.pathExtension == "wav" }
              ?? []
            if DeskFile.confirm("결과 폴더의 WAV \(stems.count)개를 추가할까요?") { s.importURLs(stems) }
          }
        }
      }
      ScrollView(.horizontal) {
        HStack {
          ForEach(a.chords.indices, id: \.self) { i in
            let c = a.chords[i]
            Button(c.name) { jump(offset + Double(c.ms) / 1000) }
          }
        }
      }
      if let lyric = a.lyrics {
        Text(lyric).lineLimit(6).textSelection(.enabled)
        Button("이 곡의 가사와 번역으로 넣기") {
          if t.lyrics.isEmpty || DeskFile.confirm("기존 가사를 분석 결과로 바꿀까요?") {
            s.modify([t.id]) { v in
              var prior = v.info
              prior.previousLyrics = v.lyrics
              v.details = prior
              v.lyrics = TimedText.timed(LyricsParser.parse(lyric), shift: offset)
              if let tr = a.translation {
                var d = v.info
                d.translation = TimedText.timed(LyricsParser.parse(tr), shift: offset)
                v.details = d
              }
            }
          }
        }.disabled(lyric.isEmpty)
      }
      if s.currentID == t.id { SpectrumPanel(a: a, offset: offset, time: s.progress) }
    }
  }
}
struct SpectrumPanel: View {
  let a: StudioAnalysis, offset: Double
  @ObservedObject var time: PlaybackProgress
  var body: some View {
    let ms = Int((time.seconds - offset) * 1000)
    let i = ms / a.spectrumStepMs
    if ms >= 0, a.spectrum.indices.contains(i) {
      let values = a.spectrum[i]
      HStack(alignment: .bottom, spacing: 2) {
        ForEach(values.indices, id: \.self) { j in
          Rectangle().fill(Color.accentColor).frame(
            height: CGFloat(max(1, min(255, values[j]))) * 0.45)
        }
      }.frame(height: 120)
      if let word = a.words?.first(where: { $0.ms <= ms && ms < $0.end }) {
        Text(word.text).font(.title.bold())
      }
    }
  }
}

struct RhythmPanel: View {
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @State var bpm = 100
  @State var hz = 440
  @State var player: AVAudioPlayer?
  var body: some View {
    Section("메트로놈과 기준음") {
      HStack {
        Text("메트로놈 \(bpm) BPM")
        Spacer()
        Stepper("빠르기", value: $bpm, in: 30...260).labelsHidden()
        Button("메트로놈 켜기") { start(true) }
      }
      HStack {
        Picker("기준음", selection: $hz) {
          ForEach([220, 440, 880, 1000], id: \.self) { Text(verbatim: "\($0) Hz") }
        }.fixedSize()
        Spacer()
        Button("기준음 듣기") { start(false) }
      }
      if player != nil {
        Button("멈추기") {
          player?.stop()
          player = nil
        }
      }
      Button("악보 PDF 열기…") {
        if let u = DeskFile.open(), u.pathExtension.lowercased() == "pdf" {
          NSWorkspace.shared.open(u)
        }
      }
    }.onDisappear { player?.stop() }
  }
  func start(_ click: Bool) {
    player?.stop()
    let length = click ? 60.0 / Double(bpm) : 1
    let freq = click ? 1200 : hz
    let args = [
      "-v", "error", "-f", "lavfi", "-i",
      "sine=frequency=\(freq):duration=\(length):sample_rate=44100", "-af",
      click ? "afade=t=out:st=0.008:d=0.024" : "anull", "-f", "wav", "pipe:1",
    ]
    w.start("준비 중") {
      try $0.job.run(args)
    } done: { data in
      w.attempt {
        player = try AVAudioPlayer(data: data)
        player?.volume = Float(s.settings?.volume ?? 0.65)
        player?.numberOfLoops = click ? -1 : 2
        player?.play()
      }
    }
  }
}
