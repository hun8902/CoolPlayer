import AVKit
import SwiftUI
import UniformTypeIdentifiers

struct MovieSurface: NSViewRepresentable {
    let player: AVPlayer
    func makeNSView(context: Context) -> AVPlayerView {
        let view = AVPlayerView()
        view.controlsStyle = .none
        view.videoGravity = .resizeAspect
        view.player = player
        return view
    }
    func updateNSView(_ view: AVPlayerView, context: Context) { if view.player !== player { view.player = player } }
    static func dismantleNSView(_ view: AVPlayerView, coordinator: ()) { view.player = nil }
}
struct LoopMenu: View {
    @EnvironmentObject var store: MusicStore
    var body: some View {
        Menu("A–B 구간 반복") {
            Button("현재 위치를 A로 지정") { store.markA() }
            Button("현재 위치를 B로 지정하고 반복") { store.markB() }.disabled(store.pointA == nil)
            Divider()
            if let a = store.pointA { Text("A  " + Chapters.time(a)) }
            if let b = store.pointB { Text("B  " + Chapters.time(b)) }
            Button("구간 반복 해제") { store.clearLoop() }.disabled(store.pointA == nil)
        }.disabled(store.current == nil)
    }
}
private struct BandSlider: NSViewRepresentable {
    @Binding var value: Double
    let index: Int
    class Coordinator: NSObject {
        var binding: Binding<Double>
        init(_ binding: Binding<Double>) { self.binding = binding }
        @objc func update(_ slider: NSSlider) { binding.wrappedValue = slider.doubleValue.rounded() }
    }
    func makeCoordinator() -> Coordinator { Coordinator($value) }
    func makeNSView(context: Context) -> NSSlider {
        let slider = NSSlider(
            value: value, minValue: -12, maxValue: 12, target: context.coordinator,
            action: #selector(Coordinator.update(_:)))
        slider.isVertical = true
        slider.isContinuous = true
        slider.setAccessibilityLabel("대역 \(index+1) 게인")
        return slider
    }
    func updateNSView(_ slider: NSSlider, context: Context) {
        context.coordinator.binding = $value
        if slider.doubleValue != value { slider.doubleValue = value }
    }
}
private struct BandLevels: View {
    @ObservedObject var meter: BandMeter
    let active: Bool
    var body: some View {
        HStack(alignment: .bottom, spacing: 0) {
            ForEach(0..<10, id: \.self) { i in
                Capsule().fill(Color.soriq.opacity(0.8)).frame(
                    width: 20, height: 2 + (active ? 32 * meter.levels[i] : 0)
                ).frame(maxWidth: .infinity)
            }
        }.frame(height: 34, alignment: .bottom).allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct AudioSettings: View {
    @EnvironmentObject var store: MusicStore
    @State private var band = 5
    @State private var name = ""
    var custom: Bool { store.options.devices[store.output.id] != nil }
    var profile: Binding<Equalizer> {
        Binding(
            get: { store.options.profile(store.output) },
            set: { p in
                if custom { store.options.devices[store.output.id] = p } else { store.options.shared = p }
            })
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text("음향 설정").font(.largeTitle.bold())
                Spacer()
                Label(store.output.name, systemImage: "hifispeaker").lineLimit(1).foregroundStyle(.secondary)
            }.padding(26)
            Form {
                Section("재생") {
                    Toggle("무음 구간 건너뛰기", isOn: $store.options.skip)
                    Toggle("곡마다 다른 음량 맞추기", isOn: $store.options.normalize)
                    if store.options.normalize {
                        HStack {
                            Text("맞출 크기")
                            Text("작게").foregroundStyle(.secondary)
                            Slider(value: $store.options.target, in: -23 ... -10, step: 1).accessibilityLabel("맞출 크기")
                            Text("크게").foregroundStyle(.secondary)
                            Text("\(Int(store.options.target)) LUFS").monospacedDigit()
                        }
                        Toggle("한 앨범 안에서는 원래 음량 차이 두기", isOn: $store.options.album)
                        Toggle("소리가 찢어지지 않게 여유 두기", isOn: $store.options.protect)
                    }
                    HStack {
                        if store.scanJob == nil {
                            Button("모든 곡의 음량과 빠르기 재기") { store.analyzeAll() }.disabled(store.tracks.isEmpty)
                        } else {
                            ProgressView().controlSize(.small)
                            Button("그만 재기") { store.scanJob?.cancel() }
                        }
                        if let status = store.scanStatus { Text(status).lineLimit(1).font(.caption) }
                    }
                    if let t = store.current, let a = store.measurements[t.id] {
                        Text(
                            String(format: "현재 곡   %.1f LUFS   ·   보정 %+.1f dB   ·   ", a.lufs, store.correction)
                                + (a.bpm > 0 ? "\(a.bpm) BPM" : "빠르기 모름")
                        ).font(.callout.monospacedDigit())
                    }
                    Text("음량 맞추기와 무음 건너뛰기는 곡을 한 번 재고 나서부터 적용합니다. 원본 파일은 바뀌지 않습니다.").font(.caption)
                        .foregroundStyle(.secondary)
                }
                Section("지금 쓰는 스피커 · 이어폰") {
                    Toggle("이퀄라이저", isOn: $store.options.enabled)
                    HStack {
                        Text(custom ? "이 기기에만 쓰는 소리" : "모든 기기에 쓰는 소리").foregroundStyle(.secondary)
                        Spacer()
                        Button(custom ? "모든 기기와 같게" : "이 기기에만 따로 두기") {
                            let id = store.output.id
                            if custom {
                                store.options.devices.removeValue(forKey: id)
                            } else {
                                store.options.devices[id] = store.options.shared
                            }
                        }.disabled(store.output.id.isEmpty)
                    }
                    Toggle(
                        "자동차에서 쓰는 기기 · 운전할 때 듣는 곡 추천에 씁니다",
                        isOn: Binding(
                            get: { store.options.cars.contains(store.output.id) },
                            set: { on in
                                let id = store.output.id
                                if on { store.options.cars.insert(id) } else { store.options.cars.remove(id) }
                            })
                    ).disabled(store.output.id.isEmpty)
                }
                Section("이퀄라이저") {
                    BandLevels(meter: store.meter, active: store.isPlaying)
                    presets
                    eqControls
                    sliders
                }.disabled(!store.options.enabled)
            }.formStyle(.grouped)
        }
    }
    private var eqControls: some View {
        HStack(alignment: .center, spacing: 0) {
            ForEach(0..<10, id: \.self) { i in
                VStack(spacing: 6) {
                    Text(String(format: "%+.0f", profile.wrappedValue.gain[i])).monospacedDigit()
                    BandSlider(value: profile.gain[i], index: i).frame(width: 24, height: 126)
                    Button(String(format: "%.0f", profile.wrappedValue.frequencies[i])) { band = i }.buttonStyle(
                        .plain
                    ).foregroundStyle(band == i ? Color.soriq : Color.primary)
                    Circle().fill(band == i ? Color.soriq : Color.clear).frame(width: 5, height: 5)
                }.font(.caption).frame(maxWidth: .infinity).contentShape(Rectangle()).onTapGesture { band = i }
            }
        }.padding(.vertical, 8)
    }
    private var sliders: some View {
        Group {
            DisclosureGroup("고른 대역의 위치와 폭") { HStack {
                Text("\(band+1)번째")
                Slider(value: profile.frequencies[band], in: 20...20000, step: 1)
                TextField("Hz", value: profile.frequencies[band], format: .number).frame(width: 70).onSubmit {
                    profile.frequencies[band].wrappedValue = max(
                        20, min(20000, profile.wrappedValue.frequencies[band]))
                }
                Text("Hz")
                Stepper(
                    String(format: "폭  %.1f", profile.wrappedValue.q[band]), value: profile.q[band], in: 0.3...6,
                    step: 0.1
                ).frame(width: 96)
            } }
            HStack {
                Text("전체 크기")
                Slider(value: profile.preamp, in: -15...6, step: 0.5)
                Text(String(format: "%+.1f dB", profile.wrappedValue.preamp)).monospacedDigit()
            }
            HStack {
                Text("왼쪽")
                Slider(value: profile.balance, in: -1...1, step: 0.01)
                Text("오른쪽")
                Button("중앙") { profile.balance.wrappedValue = 0 }
            }
        }
    }
    private var presets: some View {
        HStack {
            Menu("미리 만든 소리") {
                Button("평평하게") { profile.wrappedValue = Equalizer() }
                Button("저음 강조") { profile.wrappedValue = .bass }
                Button("보컬 강조") { profile.wrappedValue = .vocal }
                ForEach(store.options.presets.keys.sorted(), id: \.self) { key in
                    Menu(key) {
                        Button("적용") { if let p = store.options.presets[key], p.valid { profile.wrappedValue = p } }
                        Button("삭제", role: .destructive) { store.options.presets[key] = nil }
                    }
                }
            }.fixedSize()
            TextField("지금 소리의 이름", text: $name).textFieldStyle(.roundedBorder)
            Button("저장") {
                store.options.presets[name.trimmingCharacters(in: .whitespaces)] = profile.wrappedValue
                name = ""
            }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
        }
    }
}
struct ListeningView: View {
    @EnvironmentObject var store: MusicStore
    let stats: Bool
    @State private var kind = Listening.Mix.daily
    @State private var items: [Track] = []
    @State private var confirm = false
    @State private var saved: String?
    @State private var period = 0
    private var data: Listening { store.listening.period(period) }
    static func span(_ seconds: Double) -> String {
        let m = Int(seconds / 60)
        return m >= 60 ? "\(m / 60)시간" + (m % 60 > 0 ? " \(m % 60)분" : "") : m > 0 ? "\(m)분" : seconds > 0 ? "1분 미만" : "0분"
    }
    private func refresh() {
        if stats {
            let songs = data.songs
            items = store.tracks.filter { songs[$0.id] != nil }.sorted {
                (songs[$0.id]?.seconds ?? 0) > (songs[$1.id]?.seconds ?? 0)
            }.prefix(50).map { $0 }
        } else {
            items = store.listening.mix(
                kind, songs: store.tracks, current: store.current, analysis: store.measurements)
        }
        saved = nil
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack {
                Text(stats ? "청취 통계" : "스마트 재생목록").font(.largeTitle.bold())
                Spacer()
                if stats { Button("기록 지우기…") { confirm = true }.disabled(store.listening.songs.isEmpty) } else { Button("다시 고르기") { refresh() } }
                Button("모두 재생") { if let first = items.first { store.play(first, context: items) } }.disabled(
                    items.isEmpty)
                if !stats {
                    Button("목록 저장") {
                        let list = Playlist(name: kind.rawValue, trackIDs: items.map(\.id))
                        store.playlists.append(list)
                        store.persist()
                        saved = "목록에 추가됨"
                    }.disabled(items.isEmpty || saved != nil)
                }
            }
            if stats {
                Picker("기간", selection: $period) {
                    ForEach(Array(["전체", "오늘", "최근 7일", "이번 달", "올해"].enumerated()), id: \.offset) { Text($0.element).tag($0.offset) }
                }.pickerStyle(.segmented).labelsHidden().fixedSize()
                summary
            } else {
                Picker("추천 기준", selection: $kind) { ForEach(Listening.Mix.allCases) { Text($0.rawValue).tag($0) } }
                    .labelsHidden().fixedSize()
                Text(saved ?? "들은 기록과 곡의 빠르기로 최대 50곡을 고릅니다. 저장한 목록은 지금 순서 그대로 남습니다.").font(.callout)
                    .foregroundStyle(.secondary)
            }
            if items.isEmpty {
                ContentUnavailableView(
                    stats ? "아직 들은 기록이 없습니다" : "고를 수 있는 곡이 없습니다", systemImage: stats ? "chart.bar" : "music.note",
                    description: Text(stats ? "곡을 들으면 여기에 시간과 횟수가 쌓입니다." : "곡을 더 듣거나 다른 추천을 골라 보세요.")
                ).frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                List(items) { t in
                    HStack {
                        CoverArt(url: t.artwork).frame(width: 42, height: 42)
                        VStack(alignment: .leading) {
                            Text(t.title).lineLimit(1)
                            Text(t.subtitle).foregroundStyle(.secondary).lineLimit(1)
                        }
                        Spacer()
                        if let bpm = store.measurements[t.id]?.bpm, bpm > 0 {
                            Text("\(bpm) BPM").foregroundStyle(.secondary)
                        }
                        if let row = (stats ? data : store.listening).songs[t.id] {
                            Text("\(row.plays)회 · " + Self.span(row.seconds)).monospacedDigit()
                        }
                        Button {
                            store.play(t, context: items)
                        } label: {
                            Image(systemName: "play.fill")
                        }.buttonStyle(.plain)
                    }.padding(.vertical, 4).contentShape(Rectangle()).onTapGesture(count: 2) {
                        store.play(t, context: items)
                    }
                }.listStyle(.inset)
            }
        }.padding(28).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .onChange(of: period) { refresh() }
            .onAppear { refresh() }.onChange(of: kind) { refresh() }.onChange(of: stats) { refresh() }.onChange(
                of: store.tracks.count
            ) { refresh() }
            .onChange(of: store.currentID) { if kind == .similar && !stats { refresh() } }
            .onChange(of: store.listening.today) { if stats { refresh() } }
            .alert("이 Mac의 청취 기록을 지울까요?", isPresented: $confirm) {
                Button("취소", role: .cancel) {}
                Button("삭제", role: .destructive) {
                    store.clearHistory()
                    refresh()
                }
            } message: {
                Text("보관함, 재생목록과 원본 파일은 유지됩니다.")
            }
    }
    private var summary: some View {
        let data = data
        let rows = data.songs.values
        let high = max(1, data.periods.max() ?? 1)
        return VStack(alignment: .leading, spacing: 14) {
            HStack {
                metric("들은 시간", Self.span(rows.reduce(0) { $0 + $1.seconds }))
                metric("재생", "\(rows.reduce(0){$0+$1.plays})번")
                metric("끝까지", "\(rows.reduce(0){$0+$1.completed})번")
                metric("건너뜀", "\(rows.reduce(0){$0+$1.skips})번")
            }
            if period == 0 {
                Text("하루 중 언제").font(.headline)
                HStack(alignment: .bottom) {
                    ForEach(0..<8, id: \.self) { i in
                        VStack {
                            RoundedRectangle(cornerRadius: 4).fill(Color.soriq.opacity(0.8)).frame(
                                height: 2 + 56 * data.periods[i] / high)
                            Text("\(i*3)–\(i*3+3)시").font(.caption).foregroundStyle(.secondary)
                        }.help(Self.span(data.periods[i]))
                    }
                }
            }
            Text("가장 오래 들은 곡").font(.headline)
        }
    }
    private func metric(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(label).foregroundStyle(.secondary)
            Text(value).font(.title2.bold().monospacedDigit())
        }.frame(maxWidth: .infinity, alignment: .leading).padding(14).background(
            Color.surface, in: RoundedRectangle(cornerRadius: 12))
    }
}

struct MediaSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var store: MusicStore
    let request: MediaRequest
    var source: Track { request.tracks[0] }
    @State private var input = ""
    @State private var parts: [Track] = []
    @State private var start = "00:00.000"
    @State private var end = ""
    @State private var mode = ExportMode.copy
    @State private var covers = true
    @State private var words = true
    @State private var scenes = false
    @State private var message = ""
    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text(
                    request.kind == .split
                        ? "시간표로 곡 나누기" : request.kind == .export ? "음원 파일로 저장" : "표지와 가사 찾기"
                ).font(.title2.bold())
                Spacer()
                Button {
                    dismiss()
                } label: {
                    Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                }.buttonStyle(.plain).keyboardShortcut(.cancelAction)
            }
            Text(
                request.tracks.count == 1
                    ? source.title + "  ·  " + Chapters.time(source.duration) : "\(request.tracks.count)곡 선택"
            ).lineLimit(1).foregroundStyle(.secondary)
            switch request.kind {
            case .split: splitView
            case .export: exportView
            case .match: matchView
            }
            if !message.isEmpty { Text(message).foregroundStyle(.red).fixedSize(horizontal: false, vertical: true) }
        }.padding(26).frame(width: 570).onAppear {
            end = Chapters.time(source.duration)
            scenes = source.video == true
        }
    }
    private var splitView: some View {
        Group {
            Text("한 줄에 시작 시각과 곡명을 입력하세요. 다음 곡의 시작이 이전 곡의 끝입니다. 나눈 곡은 원본을 공유합니다.")
            if parts.isEmpty {
                Text("00:00 가수 - 첫 번째 곡\n04:12 가수 - 두 번째 곡").font(.system(.callout, design: .monospaced))
                    .foregroundStyle(.secondary)
                TextEditor(text: $input).font(.system(.body, design: .monospaced)).frame(height: 210).border(
                    Color.secondary.opacity(0.2))
                HStack {
                    Spacer()
                    Button("미리 보기") {
                        do {
                            parts = try Chapters.split(source, input)
                            message = ""
                        } catch { message = error.localizedDescription }
                    }.buttonStyle(.borderedProminent)
                }
            } else {
                List(parts) { t in
                    HStack {
                        Text(Chapters.time(t.begin - source.begin)).monospacedDigit()
                        Text(t.title)
                        Spacer()
                        Text(clockText(t.duration))
                    }
                }.frame(height: 270)
                HStack {
                    Button("수정") { parts = [] }
                    Spacer()
                    Button("\(parts.count)곡 추가 · 재생목록 만들기") {
                        store.commitChapters(parts)
                        dismiss()
                    }.buttonStyle(.borderedProminent)
                }
            }
        }
    }
    private var exportView: some View {
        Group {
            HStack {
                VStack(alignment: .leading) {
                    Text("시작")
                    TextField("분:초.밀리초", text: $start)
                    if store.currentID == source.id {
                        Button("현재 위치를 시작으로") { start = Chapters.time(store.position) }
                    }
                }
                VStack(alignment: .leading) {
                    Text("종료")
                    TextField("분:초.밀리초", text: $end)
                    if store.currentID == source.id { Button("현재 위치를 끝으로") { end = Chapters.time(store.position) } }
                }
            }
            Picker("파일 형식", selection: $mode) { ForEach(ExportMode.allCases) { Text($0.rawValue).tag($0) } }
                .pickerStyle(.segmented)
            Text(
                mode == .copy
                    ? "음질을 그대로 두고 잘라 냅니다. 자르는 위치가 조금 달라질 수 있습니다."
                    : "고른 구간을 새 파일로 만듭니다. 이퀄라이저와 음량 맞춤은 들어가지 않습니다."
            ).foregroundStyle(.secondary)
            HStack {
                Text("저장 후 자동으로 보관함에 추가합니다.").font(.callout)
                Spacer()
                Button("저장 위치 선택…", action: choose).buttonStyle(.borderedProminent).disabled(store.mediaJob != nil)
            }
        }
    }
    private func choose() {
        do {
            let ext = try mode.ext(source)
            let from = try Chapters.seconds(start)
            let to = try Chapters.seconds(end)
            guard to <= source.duration + 0.00051, to - from >= 0.24999 else {
                throw ToolFailure(message: "곡 안에서 0.25초 이상 선택하세요.")
            }
            let panel = NSSavePanel()
            panel.nameFieldStringValue = source.title.replacingOccurrences(of: "/", with: "-") + "." + ext
            if let type = UTType(filenameExtension: ext) { panel.allowedContentTypes = [type] }
            if let folder = store.settings?.outputFolder, !folder.isEmpty {
                panel.directoryURL = URL(fileURLWithPath: folder)
            }
            guard panel.runModal() == .OK, let url = panel.url else { return }
            guard !FileManager.default.fileExists(atPath: url.path) else {
                throw ToolFailure(message: "기존 파일을 보호하기 위해 새 이름을 선택하세요.")
            }
            store.export(source, mode: mode, from: from, to: to, url: url)
            dismiss()
        } catch { message = error.localizedDescription }
    }
    private var matchView: some View {
        Group {
            Toggle("앨범 표지", isOn: $covers)
            if request.tracks.contains(where: { $0.video == true }) {
                Toggle("동영상은 장면 하나를 표지로 쓰기", isOn: $scenes).disabled(!covers).padding(.leading, 20)
            }
            Toggle("가사", isOn: $words)
            Text("없는 것만 채우고, 이미 있는 표지와 가사는 그대로 둡니다. 찾을 때 곡명·가수·앨범만 보내고 음원은 보내지 않습니다.")
                .font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            HStack {
                Button("나중에") { dismiss() }
                Spacer()
                Button("찾기") {
                    store.match(request.tracks, covers: covers, words: words, scenes: scenes)
                    dismiss()
                }.buttonStyle(.borderedProminent).disabled(store.mediaJob != nil || !covers && !words)
            }
        }
    }
}
