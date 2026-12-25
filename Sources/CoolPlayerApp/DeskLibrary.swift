import AVFoundation
import SwiftUI

struct LibraryTools: View {
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @State var id: UUID?
  @State var name = ""
  @State var offset = 0
  func change(_ l: Playlist, _ action: (inout Playlist) -> Void) {
    guard let i = s.playlists.firstIndex(where: { $0.id == l.id }) else { return }
    s.lastSnapshot = s.snapshot31
    action(&s.playlists[i])
    s.persist()
  }
  var body: some View {
    Section("재생목록 편집") {
      Picker("고칠 재생목록", selection: $id) {
        Text(s.playlists.isEmpty ? "재생목록이 없습니다" : "고르세요").tag(nil as UUID?)
        ForEach(s.playlists) { l in Text(l.name).tag(Optional(l.id)) }
      }
      if let list = s.playlists.first(where: { $0.id == id }) {
        HStack {
          TextField("이름", text: $name, prompt: Text(list.name))
          Button("이름 바꾸기") { change(list) { $0.name = name } }.disabled(name.isEmpty)
        }
        HStack {
          Button("고른 \(s.selection.count)곡 넣기") {
            s.lastSnapshot = s.snapshot31
            s.addToPlaylist(s.selection, list.id, duplicates: true)
          }.disabled(s.selection.isEmpty)
          Menu("정리") {
          Button("가수 순으로") {
            change(list) {
              $0.trackIDs = list.trackIDs.compactMap(s.track).sorted { $0.artist < $1.artist }.map(
                \.id)
            }
          }
          Button("순서 섞기") {
            change(list) {
              $0.trackIDs = SongQuery.shuffle(list.trackIDs.compactMap(s.track)).map(\.id)
            }
          }
          Button("두 번 들어간 곡 빼기") {
            change(list) { l in
              var seen = Set<UUID>()
              l.trackIDs = l.trackIDs.filter { seen.insert($0).inserted }
            }
          }
          }.fixedSize()
          Button("복사본 만들기") { s.addList(list.name + " 복사", list.trackIDs.compactMap(s.track)) }
          Menu("다른 목록 합치기") {
            ForEach(s.playlists.filter { $0.id != id }) { other in
              Button(other.name) {
                change(list) { l in
                  var seen = Set(l.trackIDs)
                  l.trackIDs += other.trackIDs.filter { seen.insert($0).inserted }
                }
              }
            }
          }.fixedSize().disabled(s.playlists.count < 2)
          Button("파일로 저장 (M3U8)…") {
            w.write(
              "#EXTM3U\n"
                + list.trackIDs.compactMap(s.track).map { $0.url.path }.joined(separator: "\n"),
              list.name + ".m3u8")
          }
        }
        if list.trackIDs.count > 40 {
          Stepper("\(offset*40+1)–\(min(list.trackIDs.count,offset*40+40))번째 곡 / \(list.trackIDs.count)", value: $offset, in: 0...((list.trackIDs.count - 1) / 40))
        }
        ForEach(list.trackIDs.indices.dropFirst(offset * 40).prefix(40), id: \.self) { i in
          HStack {
            Text("\(i+1). " + (s.track(list.trackIDs[i])?.title ?? "누락")).lineLimit(1)
            Spacer()
            Button("위로") { change(list) { $0.trackIDs.swapAt(i, i - 1) } }.disabled(i == 0)
            Button("아래로") { change(list) { $0.trackIDs.swapAt(i, i + 1) } }.disabled(
              i + 1 >= list.trackIDs.count)
            Button("빼기") {
              change(list) { $0.trackIDs.remove(at: i) }
              offset = 0
            }
          }
        }
      }
      HStack {
        Button("지금 대기열을 재생목록으로") { s.addList("대기열", s.queue.compactMap(s.track)) }.disabled(s.queue.isEmpty)
        Button("재생목록 파일 가져오기…") { importList() }.help("CSV, PLS, XSPF, M3U")
        Button("마지막 편집 되돌리기") {
          if let a = s.lastSnapshot,
            DeskFile.confirm("도구 모음에서 마지막으로 고치기 전의 곡과 목록으로 되돌립니다. 그 뒤에 추가한 것도 보관함에서 빠집니다.")
          {
            s.tracks = a.tracks
            s.playlists = a.playlists
            s.lastSnapshot = nil
            s.persist()
          }
        }.disabled(s.lastSnapshot == nil)
      }
    }.onChange(of: id) { _, _ in offset = 0 }
    Section("음악 폴더 · 앱이 켜져 있으면 5분마다 새 곡을 추가합니다") {
      HStack {
        Button("폴더 추가…") {
          if let u = DeskFile.open(true), !s.desk.folders.contains(u) {
            s.desk.folders.append(u)
            s.clockwork.scan = .distantPast
          }
        }
        Button("뺄 폴더…") {
          if let u = DeskFile.open(true), !s.desk.exclusions.contains(u) {
            s.desk.exclusions.append(u)
          }
        }
        Button("지금 확인") {
          s.clockwork.scan = .distantPast
          s.updateClock()
        }.disabled(s.desk.folders.isEmpty)
      }
      ForEach(s.desk.folders, id: \.self) { u in
        HStack {
          Text(u.path)
          Spacer()
          Button("빼기") { s.desk.folders.removeAll { $0 == u } }
        }
      }
      ForEach(s.desk.exclusions, id: \.self) { u in
        HStack {
          Text("뺀 폴더 · " + u.path)
          Spacer()
          Button("다시 넣기") { s.desk.exclusions.removeAll { $0 == u } }
        }
      }
    }
    Section("백업 · 곡 목록과 설정만 담고 음악 파일은 담지 않습니다") {
      HStack {
        Button("지금 백업…") { if let folder = DeskFile.open(true) { s.makeBackup(folder) } }
        Button("복원…") {
          if let u = DeskFile.open() {
            w.start("검사 중") { _ in
              try DeskBackup.read(u)
            } done: { b in
              if DeskFile.confirm(
                "내가 만든 백업인지 확인하세요.\n지금의 곡과 목록·소리 설정·통계를 백업의 \(b.snapshot.tracks.count)곡과 설정으로 교체합니다."
              ) {
                s.recover(b)
              }
            }
          }
        }
        Button("날마다 백업할 폴더…") {
          if let u = DeskFile.open(true) {
            s.desk.backup = u
            s.desk.lastBackup = nil
            s.clockwork.scan = .distantPast
          }
        }
      }
      if let folder = s.desk.backup {
        HStack {
          Text(folder.path)
          Spacer()
          Button("자동 백업 중지") { s.desk.backup = nil }
        }
      }
    }
  }
  func importList() {
    guard let url = DeskFile.open() else { return }
    let tracks = s.tracks
    w.start("일치하는 곡 찾는 중") { p -> ([Track], Int) in
      let rows = try JSONDecoder().decode([[String]].self, from: p.script(["playlist", url.path]))
      let byTitle = Dictionary(grouping: tracks) { $0.title.lowercased() }
      let byFile = Dictionary(grouping: tracks) {
        $0.url.deletingPathExtension().lastPathComponent.lowercased()
      }
      var seen = Set<UUID>()
      let matches = rows.compactMap { row -> Track? in
        let k = row[0].trimmingCharacters(in: .whitespaces).lowercased()
        let candidates = (byTitle[k] ?? byFile[k] ?? []).filter {
          row[1].isEmpty || $0.artist.lowercased() == row[1].lowercased()
        }
        guard !k.isEmpty, candidates.count == 1, let t = candidates.first,
          seen.insert(t.id).inserted
        else { return nil }
        return t
      }
      return (matches, rows.count)
    } done: { pair in
      s.addList(url.deletingPathExtension().lastPathComponent, pair.0)
      w.message = "\(pair.1)개 중 \(pair.0.count)곡 연결 · 중복과 모호한 곡 제외"
    }
  }
}
struct TonePanel: View {
  let t: Track
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @State var mix = StudioTone()
  @State var channel = 0
  @State var slot = 0
  @State var from = 0
  @State var to = 24
  @State var devices = [USBOutput]()
  @State var dac: AVAudioEngine?
  @State var preview: AVAudioPlayer?
  var body: some View {
    Section("빠르기와 음정") {
      Slider(value: $mix.rate, in: 0.5...2, step: 0.05) {
        Text(String(format: "속도 %.2f×", mix.rate))
      }
      Slider(value: $mix.pitch, in: -12...12, step: 1) { Text("음정 \(Int(mix.pitch) > 0 ? "+" : "")\(Int(mix.pitch)) 반음") }
    }
    Section("왼쪽과 오른쪽") {
      Toggle("양쪽을 똑같이 (모노)", isOn: $mix.mono)
      Toggle("좌우 바꾸기", isOn: $mix.swap)
      Toggle("오른쪽 위상 뒤집기", isOn: $mix.phase)
      Picker("한쪽만 듣기", selection: $mix.solo) {
        Text("양쪽").tag(0)
        Text("왼쪽").tag(1)
        Text("오른쪽").tag(2)
      }
      Slider(value: $mix.width, in: 0...2) { Text(String(format: "좌우 넓이 %.0f%%", mix.width * 100)) }
      Slider(value: $mix.feed, in: 0...1) { Text(String(format: "헤드폰에서 좌우 섞기 %.0f%%", mix.feed * 100)) }
    }
    Section("음높이별 크기 · 31칸") {
      Toggle("작은 소리 키우기", isOn: $mix.compression)
      Toggle("소리가 찢어지지 않게 막기", isOn: $mix.protect)
      DisclosureGroup("음높이마다 조절하기") {
        HStack {
          Picker("채널", selection: $channel) {
            Text("왼쪽").tag(0)
            Text("오른쪽").tag(1)
          }.pickerStyle(.segmented).labelsHidden()
          Button("반대쪽도 똑같이") { if channel == 0 { mix.right = mix.left } else { mix.left = mix.right } }
        }
        ForEach(StudioTone.hz.indices, id: \.self) { i in
          let v = channel == 0 ? $mix.left[i] : $mix.right[i]
          Slider(value: v, in: -12...12, step: 0.5) {
            Text("\(StudioTone.hz[i]) Hz · \(v.wrappedValue,specifier:"%.1f") dB")
          }
        }
      }
    }
    Section("듣고 저장하기") {
      HStack {
        Button("30초 들어 보기") { render(true) }
        Button("멈추기") { stop() }.disabled(preview == nil)
        Button("이 소리로 파일 만들기 (WAV)…") { render(false) }
        Button("처음 상태로") { mix = StudioTone() }.disabled(mix == StudioTone())
      }
      Picker("어디에 쓸까요", selection: $slot) {
        Text("이 곡에만").tag(0)
        Text("장르 " + (t.genre ?? "미분류")).tag(1)
        Text(s.output.name.isEmpty ? "지금 쓰는 기기" : s.output.name + "로 들을 때").tag(2)
        Text("지금 시간대에").tag(3)
        Text("모든 곡").tag(4)
      }.onChange(of: slot) { _, i in if let kept = s.desk.profiles[s.toneKeys(t)[i]] { mix = kept } }
      HStack {
        Button("저장하고 이 소리로 듣기") {
          let p = t.id == s.currentID ? s.position : 0
          s.desk.profiles[s.toneKeys(t)[slot]] = mix
          s.play(t)
          if s.currentID == t.id { s.seek(p) }
        }.buttonStyle(.borderedProminent)
        if s.desk.profiles[s.toneKeys(t)[slot]] != nil {
          Button("저장한 소리 지우기") { s.desk.profiles[s.toneKeys(t)[slot]] = nil }
        }
      }
      DisclosureGroup("시간을 정해 두기 · " + (s.output.name.isEmpty ? "지금 쓰는 기기" : s.output.name)) {
        HStack {
          Text("\(from)시부터")
          Stepper("시작", value: $from, in: 0...23).labelsHidden()
          Text("\(to)시까지")
          Stepper("끝", value: $to, in: 1...24).labelsHidden()
          Spacer()
          Button("이 시간에 쓰기") {
            s.desk.timedProfiles.append(
              TimedProfile(device: s.output.id, from: from, to: to, tone: mix))
          }.disabled(from >= to)
        }
        ForEach(s.desk.timedProfiles.filter { $0.device == s.output.id }) { slot in
          HStack {
            Text("\(slot.from)시–\(slot.to)시")
            Spacer()
            Button("지우기") { s.desk.timedProfiles.removeAll { $0.id == slot.id } }
          }
        }
      }
      Toggle("저장한 소리를 잠시 쓰지 않기", isOn: $s.desk.bypass)
      Text("저장한 소리는 곡, 장르, 기기, 시간대, 모든 곡 순서로 먼저 맞는 것을 씁니다.").font(.caption).foregroundStyle(.secondary)
    }
    Section("곡과 곡 사이") {
      Slider(value: $s.desk.crossfade, in: 0...12, step: 1) {
        Text(s.desk.crossfade > 0 ? "겹쳐서 넘어가기 \(Int(s.desk.crossfade))초" : "겹치지 않고 넘어가기")
      }
    }.onAppear {
      mix = s.toneFor(t) ?? StudioTone()
      devices = USBOutput.devices()
    }
    Section("USB 오디오 장치로 한 곡 듣기") {
      Text(devices.isEmpty ? "연결된 USB 오디오 장치가 없습니다. 연결한 뒤 다시 찾으세요." : "소리가 클 수 있으니 음량을 먼저 낮추세요. 이퀄라이저 없이 재생합니다.").foregroundStyle(.secondary)
      HStack {
        Button("장치 다시 찾기") { devices = USBOutput.devices() }
        Button("멈추기") { stop() }.disabled(dac == nil)
      }
      ForEach(devices) { d in
        Button(d.name + "(으)로 듣기") {
          w.attempt {
            stop()
            if s.isPlaying { s.togglePlayback() }
            dac = try d.player(t, volume: s.settings?.volume ?? 0.65)
          }
        }
      }
    }.onDisappear { stop() }
  }
  func stop() {
    preview?.stop()
    preview = nil
    dac?.stop()
    dac = nil
  }
  func render(_ sample: Bool) {
    let dest =
      sample
      ? FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".wav")
      : DeskFile.save("Studio.wav")
    guard let dest else { return }
    let profile = mix
    let from = sample && s.currentID == t.id ? s.position : 0
    w.start("음향 적용 중") { p in
      try p.render(
        [
          "-ss", String(t.begin + from), "-i", t.url.path, "-t",
          String(sample ? min(30, t.duration - from) : t.duration), "-vn", "-af", profile.filters,
          "-c:a", "pcm_s24le",
        ], to: dest)
    } done: { _ in
      if sample {
        defer { try? FileManager.default.removeItem(at: dest) }
        w.attempt {
          stop()
          if s.isPlaying { s.togglePlayback() }
          preview = try AVAudioPlayer(data: Data(contentsOf: dest))
          preview?.volume = Float(s.settings?.volume ?? 0.65)
          preview?.play()
        }
      } else {
        NSWorkspace.shared.activateFileViewerSelecting([dest])
      }
    }
  }
}
struct AlarmPanel: View {
  @EnvironmentObject var s: MusicStore
  @State var id: UUID?
  @State var time = Date().addingTimeInterval(3600)
  @State var days = ""
  @State var fade = 20
  @State var cmd = "play"
  @State private var copied = false
  static let week = ["월", "화", "수", "목", "금", "토", "일"]
  var body: some View {
    Section("수면 타이머") {
      if let end = s.clockwork.sleep {
        HStack {
          Text(end, style: .time).bold()
          Text("에 멈춥니다")
          Spacer()
          Button("취소") {
            s.clockwork.sleep = nil
            s.player?.volume = Float(s.settings?.volume ?? 0.65)
            s.objectWillChange.send()
          }
        }
      } else {
        HStack {
          ForEach([15, 30, 45, 60, 90], id: \.self) { m in
            Button("\(m)분") {
              s.clockwork.sleep = Date().addingTimeInterval(Double(m) * 60)
              s.objectWillChange.send()
            }
          }
        }
        Text("고른 시간이 지나면 20초 동안 소리가 작아지다 멈춥니다.").font(.caption).foregroundStyle(.secondary)
      }
    }
    Section("음악 알람") {
      if s.playlists.isEmpty {
        Text("알람에 쓸 재생목록을 먼저 만드세요.").foregroundStyle(.secondary)
      } else {
        Picker("재생할 목록", selection: $id) {
          Text("고르세요").tag(nil as UUID?)
          ForEach(s.playlists) { l in Text(l.name).tag(Optional(l.id)) }
        }
        LabeledContent("반복") {
          HStack(spacing: 4) {
            ForEach(1..<8, id: \.self) { d in
              Toggle(Self.week[d - 1], isOn: Binding(
                get: { days.contains(String(d)) },
                set: { on in
                  days = (1..<8).filter { $0 == d ? on : days.contains(String($0)) }.map(String.init).joined()
                })).toggleStyle(.button)
            }
          }
        }
        DatePicker(
          days.isEmpty ? "한 번 울릴 때" : "울릴 시각", selection: $time,
          displayedComponents: days.isEmpty ? [.date, .hourAndMinute] : [.hourAndMinute])
        Stepper(fade == 0 ? "처음부터 제 음량으로" : "\(fade)초 동안 점점 크게", value: $fade, in: 0...120, step: 5)
        Button("알람 추가") {
          if let id { s.desk.alarms.append(MusicAlarm(time: time, days: days, list: id, fade: fade)) }
        }.buttonStyle(.borderedProminent).disabled(id == nil || days.isEmpty && time < Date())
        Text("Mac이 깨어 있고 이 앱이 켜져 있을 때 울립니다.").font(.caption).foregroundStyle(.secondary)
      }
      ForEach(s.desk.alarms) { a in
        HStack {
          Text(a.time, style: .time).bold()
          Text(
            a.days.isEmpty
              ? a.time.formatted(date: .abbreviated, time: .omitted)
              : a.days.compactMap { $0.wholeNumberValue }.filter { (1...7).contains($0) }.map { Self.week[$0 - 1] }.joined(separator: "·"))
          Text(s.playlists.first { $0.id == a.list }?.name ?? "지운 목록").foregroundStyle(.secondary)
          Spacer()
          Button("지우기") { s.desk.alarms.removeAll { $0.id == a.id } }
        }
      }
    }
    Section("단축어와 스크립트로 조작하기") {
      if s.desk.token != nil {
        Picker("할 일", selection: $cmd) {
          ForEach(
            [("play", "재생"), ("pause", "일시 정지"), ("toggle", "재생 / 일시 정지"), ("next", "다음 곡"), ("previous", "이전 곡"), ("playlist", "고른 재생목록 재생")],
            id: \.0
          ) { Text($0.1).tag($0.0) }
        }
        if cmd == "playlist" {
          Picker("재생목록", selection: $id) {
            Text("고르세요").tag(nil as UUID?)
            ForEach(s.playlists) { l in Text(l.name).tag(Optional(l.id)) }
          }
        }
        HStack {
          Button("명령 복사") {
            let name = s.playlists.first { $0.id == id }?.name ?? ""
            if let code = s.shortcut(cmd, list: name) {
              DeskFile.copy(code)
              copied = true
            }
          }.disabled(cmd == "playlist" && id == nil)
          if copied { Text("복사했습니다").foregroundStyle(.secondary) }
          Spacer()
          Button("끄기") { s.desk.token = nil }
        }
        Text("단축어 앱의 ‘셸 스크립트 실행’에 붙여 넣으세요. 이 명령을 아는 사람은 음악을 조작할 수 있으니 다른 사람에게 보내지 마세요.").font(.caption)
          .foregroundStyle(.secondary)
      } else {
        Button("켜기") { s.desk.token = UUID().uuidString }
        Text("켜면 단축어 앱에서 재생, 다음 곡, 재생목록 재생을 할 수 있습니다.").font(.caption).foregroundStyle(.secondary)
      }
    }
  }
}
