import AVKit
import SwiftUI

enum TimedText {
  static func timed(_ lines: [LyricLine], shift: Double = 0) -> String {
    lines.map { "[" + Chapters.time($0.time + shift) + "]" + $0.text }.joined(separator: "\n")
  }
  static func decode(_ source: String, kind: String) -> String {
    let rows = source.components(separatedBy: .newlines).map {
      $0.trimmingCharacters(in: .whitespaces)
    }.filter { !$0.isEmpty }
    var out = [String]()
    switch kind {
    case "srt", "vtt":
      for (i, row) in rows.enumerated() where row.contains("-->") {
        guard let start = row.components(separatedBy: " -->").first,
          let t = try? Chapters.seconds(start)
        else { continue }
        let text = rows.dropFirst(i + 1).prefix { !$0.contains("-->") && Int($0) == nil }.joined(
          separator: " ")
        out.append(
          "[\(Chapters.time(t))]"
            + text.replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression))
      }
    case "ass", "ssa":
      for row in rows where row.hasPrefix("Dialogue:") {
        let a = row.split(separator: ",", maxSplits: 9, omittingEmptySubsequences: false)
        guard a.count == 10, let t = try? Chapters.seconds(String(a[1])) else { continue }
        let text = String(a[9]).replacingOccurrences(
          of: #"\{[^}]*\}"#, with: "", options: .regularExpression
        ).replacingOccurrences(of: "\\N", with: " ")
        out.append("[\(Chapters.time(t))]" + text)
      }
    default: return source
    }
    return out.joined(separator: "\n")
  }
  static func cue(_ source: String) -> String {
    var title = ""
    var artist = ""
    var rows = [String]()
    for line in source.components(separatedBy: .newlines) {
      let s = line.trimmingCharacters(in: .whitespaces)
      if s.hasPrefix("TITLE ") {
        title = String(s.dropFirst(6)).trimmingCharacters(in: CharacterSet(charactersIn: "\""))
      }
      if s.hasPrefix("PERFORMER ") {
        artist = String(s.dropFirst(10)).trimmingCharacters(in: CharacterSet(charactersIn: "\""))
      }
      if s.hasPrefix("INDEX 01 ") {
        let a = s.dropFirst(9).split(separator: ":").compactMap { Double($0) }
        guard a.count == 3, a.allSatisfy({ $0.isFinite && $0 >= 0 }), a[1] < 60, a[2] < 75 else {
          continue
        }
        let label =
          (artist.isEmpty ? "" : artist + " - ") + (title.isEmpty ? "Track \(rows.count+1)" : title)
        rows.append(Chapters.time(a[0] * 60 + a[1] + a[2] / 75) + " " + label)
      }
    }
    return rows.joined(separator: "\n")
  }
}
struct PracticePanel: View {
  let t: Track
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @State var text = ""
  @State private var initialText = ""
  @State var translation = ""
  @State var phonetics = ""
  @State var range = 0
  @State var step = 0
  @State var vocabulary = ""
  @State var shift = 0
  @State var cursor = 0
  @State var count = 3
  @State var answer = ""
  @State var reveal = false
  @State var active = 0
  @State var a = 0.0
  @State var b = 10.0
  var lines: [LyricLine] { LyricsParser.parse(text) }
  /// The next line without its time, as it will be stamped.
  var upcoming: String? {
    text.components(separatedBy: "\n").dropFirst(cursor).first { !$0.isEmpty }?.replacingOccurrences(
      of: #"^(\[[\d:.]+\])+"#, with: "", options: .regularExpression)
  }
  func run(_ from: Double, _ to: Double) {
    if step > 0 && (s.currentID != t.id || s.player?.tempo == nil) { s.play(t, practice: true) }
    if s.currentID != t.id { s.play(t) }
    guard s.currentID == t.id, from >= 0, to <= s.duration + 0.01, to - from >= 0.25 else {
      w.message = "끝이 시작보다 0.25초 이상 뒤에 있어야 합니다."
      return
    }
    s.clearLoop()
    s.clockwork.loopStep = Double(step) / 100
    s.clockwork.originalRate = s.player?.tempo?.rate
    s.pointA = from
    s.pointB = to
    s.loopsLeft = count == 0 ? nil : count
    s.player?.end = to
    s.seek(from)
    if !s.isPlaying { s.togglePlayback() }
  }
  var body: some View {
    Section("가사 시간 맞추기") {
      HStack {
        Button("가사 파일 열기…") {
          if let u = DeskFile.open() {
            w.attempt {
              text = TimedText.decode(
                try String(contentsOf: u, encoding: .utf8), kind: u.pathExtension.lowercased())
              cursor = 0
            }
          }
        }.help("LRC, SRT, VTT, ASS, TXT")
        Button("파일로 저장…") { w.write(text, t.title + ".lrc") }.disabled(text.isEmpty)
        Button("복사") { DeskFile.copy(text) }.disabled(text.isEmpty)
        if !t.info.previousLyrics.isEmpty {
          Button("바로 전 가사로") {
            let old = t.info.previousLyrics
            s.modify([t.id]) { v in
              v.details?.previousLyrics = v.lyrics
              v.lyrics = old
            }
            text = old; initialText=old
          }
        }
        Spacer()
        Button("저장") {
          guard let live=s.track(t.id), live.lyrics==initialText || live.lyrics==text else {
            w.message="다른 곳에서 가사가 바뀌었습니다. 고친 가사를 복사한 뒤 다시 열어 주세요."
            return
          }
          s.modify([t.id]) { v in
            var d = v.info
            d.translation = translation
            d.phonetics = phonetics
            d.vocabulary = vocabulary
            if v.lyrics != text { d.previousLyrics = v.lyrics }
            v.details = d
            v.lyrics = text
          }
          initialText=text
          w.message = "저장했습니다."
        }.buttonStyle(.borderedProminent)
      }
      TextEditor(text: $text).frame(minHeight: 150).font(.system(.body, design: .monospaced))
        .clipShape(RoundedRectangle(cornerRadius: 6)).overlay { RoundedRectangle(cornerRadius: 6).stroke(.quaternary) }
      if s.currentID != t.id {
        HStack {
          Text("노래를 들으면서 줄마다 시간을 찍을 수 있습니다.").foregroundStyle(.secondary)
          Button("이 곡 재생") { s.play(t) }
        }
      } else {
        HStack {
          Button("이 줄이 지금 나와요") {
            var rows = text.components(separatedBy: "\n")
            while cursor < rows.count && rows[cursor].isEmpty { cursor += 1 }
            guard cursor < rows.count else { return }
            let words = rows[cursor].replacingOccurrences(
              of: #"^(\[[\d:.]+\])+"#, with: "", options: .regularExpression)
            rows[cursor] = "[\(Chapters.time(s.position))]" + words
            cursor += 1
            text = rows.joined(separator: "\n")
          }.buttonStyle(.borderedProminent).disabled(upcoming == nil)
          Text(upcoming ?? "모든 줄에 시간을 찍었습니다").lineLimit(1).foregroundStyle(.secondary)
          Spacer()
          if cursor > 0 { Button("첫 줄부터 다시") { cursor = 0 } }
        }
      }
      if !lines.isEmpty {
        Picker("시간을 옮길 줄", selection: $range) {
          Text("모든 줄").tag(0)
          Text("고른 줄만").tag(1)
          Text("고른 줄부터 끝까지").tag(2)
        }
        if range > 0 {
          Picker("고른 줄", selection: $active) {
            ForEach(lines.prefix(400)) { Text("\($0.id + 1). " + String($0.text.prefix(24))).tag($0.id) }
          }
        }
        HStack {
          Text(shift == 0 ? "시간 그대로" : String(format: "%.2f초 %@", abs(Double(shift)) / 1000, shift > 0 ? "늦게" : "빠르게"))
          Spacer()
          Stepper("옮길 시간", value: $shift, in: -60000...60000, step: 50).labelsHidden()
          Button("옮기기") {
            text = lines.map { line in
              TimedText.timed(
                [line],
                shift: range == 0 || line.id == active || range == 2 && line.id > active
                  ? Double(shift) / 1000 : 0)
            }.joined(separator: "\n")
            shift = 0
          }.disabled(shift == 0)
        }
      }
      TextField("번역", text: $translation, prompt: Text("가사와 같은 줄 순서로 적으세요"), axis: .vertical)
      TextField("발음", text: $phonetics, prompt: Text("가사와 같은 줄 순서로 적으세요"), axis: .vertical)
      TextField("단어장", text: $vocabulary, prompt: Text("외우고 싶은 말"), axis: .vertical)
    }.onAppear {
      text = t.lyrics; initialText=t.lyrics
      translation = t.info.translation
      phonetics = t.info.phonetics
      vocabulary = t.info.vocabulary
      b = min(t.duration, 10)
    }
    Section("한 부분 반복해서 듣기") {
      HStack(spacing: 18) {
        TimeBox(label: "시작", value: $a, now: s.currentID == t.id ? s.position : nil)
        TimeBox(label: "끝", value: $b, now: s.currentID == t.id ? s.position : nil)
      }
      Stepper(count == 0 ? "멈출 때까지 반복" : "\(count)번 반복", value: $count, in: 0...100)
      Stepper(step == 0 ? "같은 빠르기로" : "반복할 때마다 \(step)%씩 빠르게", value: $step, in: 0...25)
      HStack {
        Button("반복 시작") { run(a, b) }.buttonStyle(.borderedProminent)
        Button("반복 끄기") { s.clearLoop() }.disabled(s.pointA == nil)
        Button("이 부분 저장") {
          s.modify([t.id]) { v in
            var d = v.info
            d.loops.append([a, b])
            v.details = d
          }
        }
      }.disabled(a < 0 || b > t.duration + 0.001 || b - a < 0.25)
      ForEach(t.info.loops.indices, id: \.self) { i in
        let pair = t.info.loops[i]
        if pair.count == 2 {
          HStack {
            Button(Chapters.time(pair[0]) + " ~ " + Chapters.time(pair[1])) {
              a = pair[0]
              b = pair[1]
              run(a, b)
            }
            Spacer()
            Button("지우기") { s.modify([t.id]) { $0.details?.loops.remove(at: i) } }
          }
        }
      }
    }
    if !lines.isEmpty { dictation(lines) }
  }
  func dictation(_ list: [LyricLine]) -> some View {
    let i = min(active, list.count - 1)
    let item = list[i]
    let trans = translation.components(separatedBy: "\n")
    return Section("한 줄 받아쓰기") {
      HStack {
        Text("\(i+1)번째 줄 / \(list.count)")
        Stepper("줄", value: $active, in: 0...(list.count - 1)).labelsHidden()
        Spacer()
        Button("이 줄 듣기") { run(item.time, i + 1 < list.count ? list[i + 1].time : t.duration) }
        Button("지금 나오는 줄로") { active = LyricsParser.activeIndex(list, at: s.position) ?? 0 }
      }.onChange(of: active) { _, _ in
        answer = ""
        reveal = false
      }
      TextField("들은 문장을 입력하세요", text: $answer)
      Button("정답 보기") { reveal = true }.disabled(reveal)
      if reveal {
        Text((answer.lowercased() == item.text.lowercased() ? "✓ " : "") + item.text)
        if trans.indices.contains(i) { Text(trans[i]).foregroundStyle(.secondary) }
        Button("단어장에 추가") { vocabulary += "\n" + item.text }
      }
    }
  }
}

struct ConcertPanel: View {
  let t: Track
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @State var timeline = ""
  @State var type = ExportMode.aac
  @State var report = ""
  @State var begin = 0.0
  @State var end = 30.0
  @State var remaining = [Track]()
  @State var folder: URL?
  @State var threshold = 2.0
  var body: some View {
    Section("곡이 시작하는 시간과 이름") {
      Text("한 줄에 한 곡씩 ‘04:12 곡명’처럼 적습니다. 원본 파일은 그대로 두고 곡 목록만 만듭니다.").foregroundStyle(.secondary)
      HStack {
        Button("조용한 곳에서 자동으로 나누기") { gaps() }.buttonStyle(.borderedProminent)
        Text("\(threshold,specifier:"%.1f")초 넘게 조용하면")
        Stepper("조용한 시간", value: $threshold, in: 0.5...15, step: 0.5).labelsHidden()
      }
      HStack {
        Button("시간표 파일 열기…") {
          if let u = DeskFile.open() {
            w.attempt {
              let a = try String(contentsOf: u, encoding: .utf8)
              timeline = u.pathExtension.lowercased() == "cue" ? TimedText.cue(a) : a
            }
          }
        }.help("CUE 또는 텍스트 파일")
        Button("지금 위치 넣기") { timeline += "\n" + Chapters.time(s.position) + " " + t.title }
          .disabled(s.currentID != t.id)
        if !saved.isEmpty {
          Button("전에 나눈 \(saved.count)곡 불러오기") {
            timeline = saved.map { Chapters.time($0.begin - t.begin) + " " + $0.title }.joined(separator: "\n")
          }
        }
        Button("시간표 저장…") { w.write(timeline, "Chapters.txt") }
      }
      TextEditor(text: $timeline).frame(minHeight: 155).font(.system(.body, design: .monospaced))
        .clipShape(RoundedRectangle(cornerRadius: 6)).overlay { RoundedRectangle(cornerRadius: 6).stroke(.quaternary) }
      HStack {
        Button("곡으로 나누고 재생목록 만들기") {
          w.attempt {
            s.lastSnapshot = s.snapshot31
            s.commitChapters(try Chapters.split(t, timeline))
            w.message = "나눈 곡을 재생목록에 넣었습니다."
          }
        }.buttonStyle(.borderedProminent)
      }
    }.onAppear {
      timeline = "00:00 " + t.title
      end = min(30, t.duration)
    }
    Section("한 부분만 따로 두기") {
      HStack(spacing: 18) {
        TimeBox(label: "시작", value: $begin, now: s.currentID == t.id ? s.position : nil)
        TimeBox(label: "끝", value: $end, now: s.currentID == t.id ? s.position : nil)
      }
      HStack {
        Button("지금부터 30초") {
          begin = s.position
          end = min(t.duration, begin + 30)
        }.disabled(s.currentID != t.id)
        Button("하이라이트로 추가") {
          var clip = t
          clip.id = UUID()
          clip.title += " · 하이라이트"
          clip.offset = t.begin + begin
          clip.duration = end - begin
          clip.album = t.title
          clip.details = nil
          clip.lyrics = ""; clip.lyricInfo=nil
          s.commitChapters([clip])
          w.message = "보관함에 추가했습니다."
        }.disabled(begin < 0 || end > t.duration + 0.001 || end - begin < 0.25)
      }
    }
    Section("음원 파일로 저장") {
      Picker("파일 형식", selection: $type) { ForEach(ExportMode.allCases) { Text($0.rawValue).tag($0) } }
      HStack {
        Button("시간표대로 나눠 저장…") { w.attempt { start(try Chapters.split(t, timeline)) } }
        Button("고른 \(s.chosen.count)곡 저장…") { start(s.chosen) }
        if !remaining.isEmpty { Button("남은 \(remaining.count)곡 이어서") { step() } }
      }.disabled(w.running)
    }
    Section("음질 검사") {
      HStack {
        Button("검사하기") {
          w.start("음질을 검사하는 중") {
            try $0.quality(t)
          } done: {
            report = $0
          }
        }
        if !report.isEmpty { Button("결과 저장…") { w.write(report, "Quality.txt") } }
      }
      Text(report.isEmpty ? "음량, 찢어짐, 좌우 균형, 조용한 곳을 확인합니다." : report).textSelection(.enabled)
        .foregroundStyle(report.isEmpty ? .secondary : .primary)
    }
  }
  /// Parts of this recording that are in the library already.
  var saved: [Track] {
    s.tracks.filter {
      $0.url == t.url && $0.isClip && $0.id != t.id && $0.begin >= t.begin && $0.begin < t.begin + t.duration
    }.sorted { $0.begin < $1.begin }
  }
  func gaps() {
    let minGap = threshold
    w.start("조용한 곳을 찾는 중") { p in
      try Analysis.read(t, job: p.job)
    } done: { a in
      let points = a.gaps.filter {
        $0.end - $0.start >= minGap && $0.start > 1 && $0.end < t.duration - 1
      }.map { ($0.start + $0.end) / 2 }
      timeline = ([0] + points).enumerated().map {
        Chapters.time($0.element) + " \($0.offset+1)번째 곡"
      }.joined(separator: "\n")
    }
  }
  func start(_ items: [Track]) {
    if let u = DeskFile.open(true) {
      folder = u
      remaining = items
      step()
    }
  }
  func step() {
    guard let u = folder, let item = remaining.first else { return }
    let mode = type
    let cache = s.extras.folder
    w.start("저장하는 중 · \(item.title)") { p in
      let name = String(item.title.replacingOccurrences(of: "/", with: "-").prefix(64))
      let out = unusedOutput(in: u, name: name.isEmpty ? "Track" : name, ext: try mode.ext(item))
      _ = try mode.export(
        item, from: 0, to: item.duration, destination: out, folder: cache, job: p.job
      ) { _ in }
    } done: { _ in
      remaining.removeFirst()
      if !remaining.isEmpty {
        DispatchQueue.main.async { step() }
      } else {
        NSWorkspace.shared.open(u)
      }
    }
  }
}
struct FilmPanel: View {
  let t: Track
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @State var alt: Track?
  @State var lag = 0
  @State var stream = 0
  @State var rotation = 0
  @State var zoom = 1.0
  @State var player: AVPlayer?
  @State var frames = [Data]()
  @State var temp: URL?
  var source: Track { alt ?? t }
  var body: some View {
    if t.video == true {
      Section("영상 보기") {
        if let player {
          FilmSurface(player: player).frame(height: 270).scaleEffect(zoom).rotationEffect(
            .degrees(Double(rotation))
          ).clipped()
        }
        HStack {
          Button("영상 재생") { show(t.url) }.buttonStyle(.borderedProminent)
          if player != nil {
            Button("멈추기") { player?.pause() }
            Button("90° 돌리기") { rotation = (rotation + 90) % 360 }
            Slider(value: $zoom, in: 1...3) { Text("확대") }
          }
        }
        if player != nil {
          Text("돌리기와 확대는 여기서 볼 때만 적용됩니다.").font(.caption).foregroundStyle(.secondary)
        }
      }.onDisappear { cleanup() }
      Section("영상의 소리 바꾸기") {
        LabeledContent("쓸 소리") {
          HStack {
            Text(alt == nil ? "영상에 들어 있는 소리" : source.title).lineLimit(1)
            Button("다른 음원 고르기…") {
              if let u = DeskFile.open() {
                let f = s.extras.folder
                w.start("파일을 확인하는 중") { _ in
                  MusicStore.inspect(u, folder: f)
                } done: {
                  alt = $0
                  stream = 0
                }
              }
            }
            if alt != nil {
              Button("원래 소리로") {
                alt = nil
                stream = 0
              }
            }
          }
        }
        Stepper("소리가 여러 개면 \(stream+1)번째", value: $stream, in: 0...31)
        HStack {
          Text(lag == 0 ? "소리 시간 그대로" : String(format: "소리를 %.2f초 %@", abs(Double(lag)) / 1000, lag > 0 ? "늦게" : "먼저"))
          Spacer()
          Stepper("소리 시간", value: $lag, in: -600000...600000, step: 50).labelsHidden()
          Button("자동으로 맞추기") { align() }.disabled(alt == nil || stream != 0)
          if lag != 0 { Button("되돌리기") { lag = 0 } }
        }
        HStack {
          Button("30초 확인하기") { render(true) }
          Button("새 영상으로 저장…") { render(false) }.buttonStyle(.borderedProminent)
          Button("소리만 저장…") {
            if let u = DeskFile.save("Audio.m4a") {
              let args = [
                "-i", source.url.path, "-map", "0:a:\(stream)", "-vn", "-c:a", "aac", "-b:a",
                "256k",
              ]
              w.start("소리를 저장하는 중") {
                try $0.render(args, to: u)
              } done: { _ in
                NSWorkspace.shared.activateFileViewerSelecting([u])
              }
            }
          }
        }
      }
      Section("장면을 표지로 쓰기") {
        Button("장면 8개 보기") { gallery() }
        if !frames.isEmpty {
          ScrollView(.horizontal) {
            HStack {
              ForEach(frames.indices, id: \.self) { i in
                if let img = NSImage(data: frames[i]) {
                  Button {
                    cover(i)
                    w.message = "표지를 바꿨습니다."
                  } label: {
                    Image(nsImage: img).resizable().scaledToFit().frame(width: 140, height: 90)
                  }.buttonStyle(.plain).accessibilityLabel("장면 \(i + 1)을 표지로")
                }
              }
            }
          }
        }
      }
    } else {
      let videos = s.tracks.filter { $0.video == true }
      Section {
        if videos.isEmpty {
          Text("보관함에 동영상이 없습니다.").foregroundStyle(.secondary)
          Button("동영상 추가…") { s.chooseFiles() }
        } else {
          Text("작업할 동영상을 고르세요.").foregroundStyle(.secondary)
          ForEach(videos.prefix(100)) { v in
            Button(v.title + " · " + v.subtitle) { s.studioID = v.id }
          }
        }
      }
    }
  }
  func cleanup() {
    player?.pause()
    player = nil
    if let temp { try? FileManager.default.removeItem(at: temp) }
    temp = nil
  }
  func show(_ url: URL) {
    if s.isPlaying { s.togglePlayback() }
    player?.pause()
    player = AVPlayer(url: url)
    player?.volume = Float(s.settings?.volume ?? 0.65)
    player?.play()
  }
  func align() {
    let other = source
    w.start("오디오 비교 중") { p in
      try JSONDecoder().decode(
        [Double].self,
        from: p.script(["sync", t.url.path, "0", "90", other.url.path, String(other.begin)]))
    } done: { v in
      lag = Int(v[0])
      w.message = String(format: "소리를 %.2f초 옮겼습니다. 30초 확인하기로 들어 보세요.", Double(lag) / 1000)
    }
  }
  func render(_ preview: Bool) {
    let target =
      preview
      ? FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".mp4")
      : DeskFile.save("Concert.mp4")
    guard let target, (-600000...600000).contains(lag) else {
      w.message = "소리는 10분까지만 옮길 수 있습니다."
      return
    }
    let track = source
    let idx = stream
    let effect =
      lag >= 0 ? "adelay=\(lag):all=1" : "atrim=start=\(Double(-lag)/1000),asetpts=PTS-STARTPTS"
    w.start("영상 복사 · AAC 변환 중") { p in
      var args = [
        "-i", t.url.path, "-i", track.url.path, "-map", "0:V:0", "-map", "1:a:\(idx)", "-c:v",
        "copy", "-af", effect + ",apad", "-c:a", "aac", "-b:a", "256k", "-shortest", "-movflags",
        "+faststart",
      ]
      if preview { args += ["-t", "30"] }
      try p.render(args, to: target)
    } done: { _ in
      if preview {
        cleanup()
        temp = target
        show(target)
      } else {
        NSWorkspace.shared.activateFileViewerSelecting([target])
      }
    }
  }
  func gallery() {
    w.start("장면 추출 중") { p in
      try (0..<8).map { i in
        try p.job.run([
          "-v", "error", "-ss", String(t.begin + t.duration * (Double(i) + 0.5) / 8), "-i",
          t.url.path, "-frames:v", "1", "-vf", "scale=640:-1", "-f", "image2pipe", "-vcodec",
          "mjpeg", "-",
        ])
      }
    } done: {
      frames = $0
    }
  }
  func cover(_ i: Int) {
    let url = s.extras.folder.appendingPathComponent(UUID().uuidString + ".jpg")
    w.attempt {
      try frames[i].write(to: url, options: .withoutOverwriting)
      s.modify([t.id]) { $0.artwork = url }
    }
  }
}
struct FilmSurface: NSViewRepresentable {
  let player: AVPlayer
  func makeNSView(context: Context) -> AVPlayerView {
    let v = AVPlayerView()
    v.controlsStyle = .inline
    v.allowsPictureInPicturePlayback = true
    v.player = player
    return v
  }
  func updateNSView(_ v: AVPlayerView, context: Context) {
    if v.player !== player { v.player = player }
  }
}
