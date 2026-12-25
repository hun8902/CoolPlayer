import SwiftUI
import AppKit
import UniformTypeIdentifiers
import ImageIO

struct ContentView: View {
    @Environment(\.openWindow) var openDesk
    @AppStorage("studioColor") private var accent = 0
    @EnvironmentObject var store: MusicStore
    @EnvironmentObject var settings: AppSettings
    @State private var playlistDialog = false
    @State private var playlistName = ""
    @State private var confirmRestore = false
    @State private var dropTarget = false
    @AppStorage("artBackdrop") private var backdrop = true
    @AppStorage("studioBlack") private var black = false
    @Environment(\.colorScheme) private var scheme
    /// The playing screen with the cover's colours behind it. They then run behind the whole window, sidebar and
    /// playback bar included, so the window is one surface instead of a dark pane inside a light frame.
    private var immersive: Bool { store.page == .nowPlaying && store.current != nil && backdrop }
    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                sidebar.frame(width: 195)
                Group {
                    switch store.page {
                    case .nowPlaying: NowPlayingView()
                    case .sound: AudioSettings()
                    case .mixes: ListeningView(stats: false)
                    case .statistics: ListeningView(stats: true)
                    case .convert: ConversionView()
                    case .settings: PreferencesView()
                    default: LibraryView()
                    }
                }.frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            Divider()
            if let failure = store.saveFailure {
                HStack {
                    Text("보관함 저장 실패 · " + failure).foregroundStyle(.red).textSelection(.enabled)
                    Spacer()
                    Button("저장 다시 시도") { store.persist() }
                }.padding(10)
            }
            if let task = store.taskName {
                HStack {
                    Text(task).lineLimit(1); Spacer(); ProgressView(value: store.taskProgress).frame(width: 200);
                    Button("취소") { store.mediaJob?.cancel() }
                }.padding(12)
            }
            LyricProgress(jobs:store.lyricJobs){store.lyricPanel=LyricPanelRequest()}
            PlaybackBar()
        }.environment(\.immersive, immersive).environment(\.colorScheme, immersive ? .dark : scheme)
        .id(accent).background {
            ZStack {
                store.page == .nowPlaying && black ? Color.black : Color.canvas
                if immersive, let track = store.current { CoverField(url: track.artwork, moving: store.isPlaying).overlay(Color.black.opacity(black ? 0.4 : 0)) }
            }.ignoresSafeArea()
        }.background(WindowChrome(immersive: immersive)).tint(Look.color(accent))
        .disabled(!store.ready)
        .overlay {
            if store.loading { ProgressView("보관함 여는 중…") }
            else if let failure = store.loadFailure {
                VStack(spacing: 14) {
                    Text("보관함을 열 수 없습니다").font(.headline)
                    Text(failure).multilineTextAlignment(.center).textSelection(.enabled)
                    Text("기존 파일을 보호하기 위해 저장을 중단했습니다.")
                    HStack {
                        Button("다시 시도") { store.reload() }
                        Button("백업에서 복원…") { confirmRestore = true }
                    }
                }.padding(32).frame(maxWidth: 520).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            }
        }
        .alert("백업에서 복원하시겠습니까?", isPresented: $confirmRestore) {
            Button("취소", role: .cancel) {}
            Button("복원") { store.reload(restore: true) }
        } message: { Text("현재 파일은 별도로 보존합니다. 백업 이후 변경 사항은 복원된 보관함에 없을 수 있습니다.") }
        .overlay { if dropTarget { RoundedRectangle(cornerRadius: 12).stroke(Color.soriq, lineWidth: 3).padding(6).allowsHitTesting(false) } }
        .onDrop(of: [.fileURL], isTargeted: $dropTarget) { providers in
            let group = DispatchGroup(); let collector = DroppedURLs()
            for provider in providers {
                group.enter()
                provider.loadDataRepresentation(forTypeIdentifier: UTType.fileURL.identifier) { data, _ in
                    defer { group.leave() }
                    if let data, let url = URL(dataRepresentation: data, relativeTo: nil) { collector.add(url) }
                }
            }
            group.notify(queue: .main) { store.importURLs(collector.urls) }; return true
        }
            .sheet(item: $store.request) { MediaSheet(request: $0).environmentObject(store) }
        .sheet(isPresented:$store.phonePanel){PhoneSheet()}
        .sheet(item:$store.lyricPanel){request in LyricCenter(store,request)}
        .sheet(item: $store.editing, onDismiss: { store.editingWords = false }) { TrackEditor(track: $0, startLyrics: store.editingWords).environmentObject(store).environmentObject(settings) }
        .alert("확인이 필요합니다", isPresented: Binding(get: { store.error != nil }, set: { if !$0 { store.error = nil } })) {
            Button("확인") { store.error = nil }
        } message: { Text(store.error ?? "") }
        .alert("새 재생목록", isPresented: $playlistDialog) {
            TextField("재생목록 이름", text: $playlistName)
            Button("취소", role: .cancel) {}
            Button("만들기") { store.makePlaylist(playlistName); playlistName = "" }
        } message: { Text("선택한 곡이 있다면 함께 담습니다.") }
    }
    private var sidebar: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 10) { BrandMark().frame(width: 31, height: 31); VStack(alignment: .leading, spacing: 1) { Text("Cool Player").font(.system(size: 17, weight: .bold)); Text("YOUR MUSIC. YOUR SPACE.").font(.system(size: 7, weight: .medium)).tracking(0.6).foregroundStyle(.secondary) } }.padding(.horizontal, 18).padding(.top, 24).padding(.bottom, 30)
            ScrollView {
                VStack(alignment: .leading, spacing: 5) {
                    sideButton(.nowPlaying)
                    Button { store.lyricPanel = LyricPanelRequest() } label: { sideLabel("가사 관리", "text.badge.checkmark") }.buttonStyle(.plain)
                    Button { store.studioID = store.selection.count == 1 ? store.selection.first : nil; openDesk(id:"studio") } label: {
                        sideLabel("도구 모음", "square.grid.2x2")
                    }.buttonStyle(.plain).keyboardShortcut("s",modifiers:[.command,.shift])
                    Text("보관함").font(.caption).foregroundStyle(.secondary).padding(.top, 23).padding(.leading, 10).padding(.bottom, 6)
                    sideButton(.library); sideButton(.favorites); sideButton(.recent); sideButton(.mixes);
                    sideButton(.statistics)
                    HStack { Text("재생목록").font(.caption).foregroundStyle(.secondary); Spacer(); Button { playlistDialog = true } label: { Image(systemName: "plus") }.buttonStyle(.plain).help("재생목록 만들기") }.padding(.horizontal, 10).padding(.top, 26).padding(.bottom, 7)
                    ForEach(store.playlists) { playlist in
                        Button { store.playlistID = playlist.id; store.page = .library; store.selection = []; store.search = "" } label: {
                            Label(playlist.name, systemImage: "music.note.list").font(.system(size: 13)).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading).padding(10).background(store.playlistID == playlist.id ? Color.soriq.opacity(0.12) : .clear, in: RoundedRectangle(cornerRadius: 7))
                        }.buttonStyle(.plain).contextMenu {
                            Button("재생목록 삭제", role: .destructive) { store.playlists.removeAll { $0.id == playlist.id }; if store.playlistID == playlist.id { store.playlistID = nil }; store.persist() }
                        }
                    }
                    if store.playlists.isEmpty { Text("좋아하는 순서로\n음악을 담아보세요.").font(.caption).foregroundStyle(.tertiary).lineSpacing(4).padding(.horizontal, 10) }
                }.padding(.horizontal, 12)
            }
            VStack(spacing: 5) {
                sideButton(.sound); sideButton(.convert); sideButton(.settings)
            }.padding(12)
            if store.importing { HStack { ProgressView().controlSize(.small); Text("음악을 추가하는 중…").font(.caption) }.padding(.horizontal, 20).padding(.bottom, 16) }
        }.background((immersive ? Color.black.opacity(0.16) : Color(nsColor: .windowBackgroundColor)).ignoresSafeArea(edges: .top))
        .overlay(alignment: .trailing) { Rectangle().fill(Color(nsColor: .separatorColor)).frame(width: 1).ignoresSafeArea(edges: .top) }
    }
    /// Opens a window or sheet, so it is never the selected page.
    private func sideLabel(_ title: String, _ icon: String) -> some View {
        HStack(spacing: 11) { Image(systemName: icon).frame(width: 18); Text(title); Spacer() }
            .font(.system(size: 13)).padding(10).contentShape(Rectangle())
    }
    private func sideButton(_ page: Page) -> some View {
        Button { store.page = page; store.playlistID = nil; store.selection = []; store.search = "" } label: {
            HStack(spacing: 11) { Image(systemName: page.icon).frame(width: 18); Text(page.title); Spacer(); if page == .convert && store.converting { ProgressView().controlSize(.mini) } }
                .font(.system(size: 13, weight: store.page == page && store.playlistID == nil ? .semibold : .regular)).padding(10)
                .foregroundStyle(store.page == page && store.playlistID == nil && !immersive ? Color.soriq : .primary)
                .background(store.page == page && store.playlistID == nil ? (immersive ? Color.primary.opacity(0.14) : Color.soriq.opacity(0.10)) : .clear, in: RoundedRectangle(cornerRadius: 7))
        }.buttonStyle(.plain)
    }
}
final class DroppedURLs: @unchecked Sendable {
    private let lock = NSLock(); private var storage: [URL] = []
    func add(_ url: URL) { lock.lock(); storage.append(url); lock.unlock() }
    var urls: [URL] { lock.lock(); defer { lock.unlock() }; return storage }
}

struct LibraryView: View {
    @Environment(\.openWindow) var openDesk
    @EnvironmentObject var store: MusicStore
    var title: String { store.playlists.first { $0.id == store.playlistID }?.name ?? store.page.title }
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 7) { Text(title).font(.system(size: 28, weight: .bold)); Text("\(store.visibleTracks.count)곡 · 내가 모은 음악, 나의 순서로.").font(.system(size: 13)).foregroundStyle(.secondary) }
                Spacer()
                Button(action: store.chooseFiles) { Label("음악 추가", systemImage: "plus") }.buttonStyle(.borderedProminent).disabled(store.importing)
            }.padding(28)
            HStack(spacing: 12) {
                HStack { Image(systemName: "magnifyingglass").foregroundStyle(.secondary); TextField("곡, 가수, 앨범, 가사 검색", text: $store.search).textFieldStyle(.plain); if !store.search.isEmpty { Button { store.search = "" } label: { Image(systemName: "xmark.circle.fill") }.buttonStyle(.plain).help("검색 지우기") } }.padding(9).background(Color.surface, in: RoundedRectangle(cornerRadius: 8)).frame(maxWidth: 330)
                Spacer()
                Button { if let first = store.visibleTracks.first { store.play(first, context: store.visibleTracks) } } label: { Label("모두 재생", systemImage: "play.fill") }.disabled(store.visibleTracks.isEmpty)
                Menu {
                    Button("가사 관리…"){store.lyricPanel=LyricPanelRequest(selected:true)}
                    Button("표지와 가사 찾기…") {
                        let selected = store.tracks.filter { store.selection.contains($0.id) }
                        if !selected.isEmpty { store.request = MediaRequest(kind: .match, tracks: selected) }
                    }.disabled(store.mediaJob != nil)
                    Button("ALAC으로 변환") { store.addConversion(store.tracks.filter { store.selection.contains($0.id) }) }
                    Menu("재생목록에 추가") { ForEach(store.playlists) { list in Button(list.name) { store.addToPlaylist(store.selection, list.id) } } }
                    Divider()
                    Button("보관함에서 제거", role: .destructive) { store.remove(store.selection) }
                } label: { Text(store.selection.isEmpty ? "선택한 곡" : "\(store.selection.count)곡 선택") }.disabled(store.selection.isEmpty)
            }.padding(.horizontal, 28).padding(.bottom, 20)
            if store.visibleTracks.isEmpty {
                EmptyState(icon: "music.note", title: store.tracks.isEmpty ? "첫 곡을 들려주세요." : "아직 표시할 곡이 없습니다.", detail: store.tracks.isEmpty ? "FLAC, ALAC, MP3, WAV 파일이나 폴더를 끌어오세요.\n변환하지 않아도 바로 재생할 수 있습니다." : store.search.isEmpty ? "이 목록에 음악을 추가하세요." : "검색어를 바꿔 보세요. ‘2000년대 발라드’처럼 적어도 됩니다.", button: "음악 추가", action: store.chooseFiles)
            } else {
                HStack { Text("곡 / 아티스트"); Spacer(); Text("앨범").frame(width: 125, alignment: .leading); Text("형식").frame(width: 70); Text("시간").frame(width: 45); Color.clear.frame(width: 58, height: 1) }.font(.caption).foregroundStyle(.secondary).padding(.horizontal, 39).padding(.bottom, 10)
                Divider().padding(.horizontal, 28)
                List(selection: $store.selection) {
                    ForEach(Array(store.visibleTracks.enumerated()),id:\.offset) { index,track in
                        TrackRow(track: track,row:index).tag(track.id).contextMenu {
                            TrackMenu(track: track, index: index)
                        }
                    }
                }.listStyle(.inset).padding(.horizontal, 14)
            }
            HStack { Text(store.notice ?? "원본 파일은 그대로 두고 보관함에 연결합니다.").font(.caption).foregroundStyle(.secondary).lineLimit(1); Spacer(); if store.notice != nil { Button { store.notice = nil } label: { Image(systemName: "xmark") }.buttonStyle(.plain).help("알림 닫기") } }.padding(.horizontal, 28).padding(.vertical, 13)
        }
    }
}
/// The same choices behind a right click and behind the row's button.
struct TrackMenu: View {
    @Environment(\.openWindow) var openDesk
    @EnvironmentObject var store: MusicStore
    let track: Track
    let index: Int
    var body: some View {
        Button("재생") { store.play(track, context: store.visibleTracks, at: index) }
        if track.video == true { Button("동영상으로 재생") { store.showMovie(track) } }
        Button("다음에 재생") { store.enqueueNext(track.id) }.disabled(store.currentID == track.id)
        Button(track.favorite ? "좋아하는 곡에서 빼기" : "좋아하는 곡에 넣기") { store.toggleFavorite(track.id) }
        Menu("재생목록에 넣기") { ForEach(store.playlists) { list in Button(list.name) { store.addToPlaylist([track.id], list.id) } } }
            .disabled(store.playlists.isEmpty)
        Divider()
        Button("곡 정보 편집…") { store.editing = track }
        Button("가사 찾기 · 편집…") { store.editWords(track) }
        Button("표지와 가사 찾기…") { store.request = MediaRequest(kind: .match, tracks: [track]) }.disabled(store.mediaJob != nil)
        Divider()
        Button("음원 파일로 저장…") { store.request = MediaRequest(kind: .export, tracks: [track]) }.disabled(store.mediaJob != nil)
        Button("시간표로 곡 나누기…") { store.request = MediaRequest(kind: .split, tracks: [track]) }.disabled(store.savingMetadata)
        Button("ALAC으로 변환") { store.addConversion([track]) }
        Button("도구 모음에서 열기…") { store.studioID = track.id; openDesk(id: "studio") }
        Button("Finder에서 보기") { NSWorkspace.shared.activateFileViewerSelecting([track.url]) }
        Divider()
        if let id = store.playlistID {
            Button("이 재생목록에서 빼기") {
                guard let i = store.playlists.firstIndex(where: { $0.id == id }) else { return }
                let rank = store.visibleTracks.prefix(index).filter { $0.id == track.id }.count, ids = store.playlists[i].trackIDs
                guard let j = ids.indices.filter({ ids[$0] == track.id }).dropFirst(rank).first else { return }
                store.lastSnapshot = store.snapshot31
                store.playlists[i].trackIDs.remove(at: j)
                store.persist()
            }
        }
        Button("보관함에서 제거", role: .destructive) { store.remove([track.id]) }
    }
}
struct TrackRow: View {
    @EnvironmentObject var store: MusicStore
    let track: Track
    var row:Int?=nil
    /// Why a song is listed when its names do not say so.
    private var found: String? {
        guard !store.search.isEmpty, !track.matchesText(store.search) else { return nil }
        return track.lyricLine(store.search).map { track.subtitle + " · 가사 “" + $0 + "”" }
    }
    var body: some View {
        HStack(spacing: 12) {
            Button { store.play(track, context: store.visibleTracks,at:row) } label: {
                CoverArt(url: track.artwork).frame(width: 42, height: 42).overlay { if store.currentID == track.id { Image(systemName: store.isPlaying ? "waveform" : "pause.fill").foregroundStyle(.white).padding(6).background(.black.opacity(0.55), in: Circle()) } }
            }.buttonStyle(.plain).help("\(track.title) 재생")
            VStack(alignment: .leading, spacing: 5) { Text(track.title).font(.system(size: 13, weight: .medium)).foregroundStyle(store.currentID == track.id ? Color.soriq : .primary).lineLimit(1); Text(found ?? track.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1) }.frame(maxWidth: .infinity, alignment: .leading)
            Text(track.album.isEmpty ? "—" : track.album).font(.caption).foregroundStyle(.secondary).lineLimit(1).frame(width: 125, alignment: .leading)
            Text(
                track.isClip
                    ? "구간"
                    : track.video == true
                        ? "동영상"
                        : track.codec.isEmpty ? track.url.pathExtension.uppercased() : track.codec.uppercased()
            ).font(.system(size: 10, weight: .medium, design: .monospaced)).foregroundStyle(.secondary).frame(
                width: 70)
            Text(clockText(track.duration)).font(.caption.monospacedDigit()).foregroundStyle(.secondary).frame(width: 45)
            Button { store.toggleFavorite(track.id) } label: { Image(systemName: track.favorite ? "heart.fill" : "heart").foregroundStyle(track.favorite ? Color.pink : .secondary) }.buttonStyle(.plain).help("좋아하는 곡")
            Menu { TrackMenu(track: track, index: row ?? 0) } label: { Image(systemName: "ellipsis") }.menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().help("더 보기")
        }.padding(.vertical, 7).contentShape(Rectangle()).onTapGesture(count: 2) { store.play(track, context: store.visibleTracks,at:row); store.page = .nowPlaying }
    }
}
struct CoverArt: View {
    let url: URL?
    @State private var displayed: (key: ArtworkKey, image: CGImage)?
    var body: some View {
        GeometryReader { g in
            let key = ArtworkKey(url: url, pixels: max(g.size.width, g.size.height) <= 64 ? 128 : 1024)
            Group {
                // A large cover stays until the next one is read, and then turns into it.
                if let displayed, displayed.key == key || (key.pixels > 128 && key.url != nil) { Image(decorative: displayed.image, scale: 1).resizable().scaledToFill().id(displayed.key.url).transition(.opacity) }
                else { ZStack {
                    LinearGradient(colors: [Color(red: 0.20, green: 0.34, blue: 0.59), Color(red: 0.06, green: 0.10, blue: 0.20)], startPoint: .topLeading, endPoint: .bottomTrailing)
                    Circle().stroke(.white.opacity(0.12), lineWidth: g.size.width * 0.12).padding(g.size.width * 0.16)
                    Circle().fill(.white.opacity(0.17)).frame(width: g.size.width * 0.15)
                    Image(systemName: "music.note").font(.system(size: max(14, g.size.width * 0.22), weight: .light)).foregroundStyle(.white.opacity(0.85))
                } }
            }.frame(width: g.size.width, height: g.size.height).clipped().clipShape(RoundedRectangle(cornerRadius: min(16, g.size.width * 0.09)))
            .task(id: key) {
                if key.pixels <= 128 || key.url == nil { displayed = nil }
                let image = await ArtworkCache.shared.image(key)
                if Task.isCancelled { return }
                guard let image else { displayed = nil; return }
                if key.pixels > 128 && displayed != nil { withAnimation(.easeInOut(duration: 0.38)) { displayed = (key, image) } }
                else { displayed = (key, image) }
            }
        }.accessibilityLabel("앨범 커버")
    }
}
/// The colours of a cover, spread out and softened, to stand behind the player.
enum CoverColors {
    /// A small picture to stretch over a whole window: strong colours, never bright. Without a cover, the app's own blue.
    static func field(_ cover: CGImage?) -> CGImage? {
        let n = 48
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let c = CGContext(data: nil, width: n, height: n, bitsPerComponent: 8, bytesPerRow: n * 4, space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue),
              let data = c.data else { return nil }
        if let cover {
            c.interpolationQuality = .high
            c.draw(cover, in: CGRect(x: 0, y: 0, width: n, height: n))
        } else {
            let corners: [(CGFloat, CGFloat, CGFloat)] = [(0x1c, 0x22, 0x33), (0x46, 0x57, 0x8a), (0x5e, 0x79, 0xb4), (0x2c, 0x3a, 0x5c)]
            for (i, k) in corners.enumerated() {
                c.setFillColor(red: k.0 / 255, green: k.1 / 255, blue: k.2 / 255, alpha: 1)
                c.fill(CGRect(x: i % 2 * n / 2, y: i / 2 * n / 2, width: n / 2, height: n / 2))
            }
        }
        let px = data.bindMemory(to: UInt8.self, capacity: n * n * 4)
        for i in 0..<(n * n) {
            let r = Float(px[i * 4]) / 255, g = Float(px[i * 4 + 1]) / 255, b = Float(px[i * 4 + 2]) / 255
            let top = max(r, g, b), low = min(r, g, b), d = top - low
            var h: Float = 0
            if d > 0 { h = top == r ? ((g - b) / d).truncatingRemainder(dividingBy: 6) : top == g ? (b - r) / d + 2 : (r - g) / d + 4 }
            if h < 0 { h += 6 }
            // Nearly black pixels have a hue only by accident.
            let sure = max(0, min(1, (top - 0.06) / 0.2))
            let s = min(0.86, (top == 0 ? 0 : d / top) * 1.5) * sure, v = 0.15 + 0.37 * top
            let chroma = v * s, x = chroma * (1 - abs(h.truncatingRemainder(dividingBy: 2) - 1)), m = v - chroma
            let (r1, g1, b1): (Float, Float, Float) = h < 1 ? (chroma, x, 0) : h < 2 ? (x, chroma, 0) : h < 3 ? (0, chroma, x) : h < 4 ? (0, x, chroma) : h < 5 ? (x, 0, chroma) : (chroma, 0, x)
            px[i * 4] = UInt8((r1 + m) * 255); px[i * 4 + 1] = UInt8((g1 + m) * 255); px[i * 4 + 2] = UInt8((b1 + m) * 255)
        }
        var other = [UInt8](repeating: 255, count: n * n * 4)
        func soften(_ from: UnsafePointer<UInt8>, _ to: UnsafeMutablePointer<UInt8>, _ step: Int, _ line: Int) {
            for row in 0..<n { for i in 0..<n { for ch in 0..<3 {
                var sum = 0
                for k in -3...3 { sum += Int(from[(row * line + max(0, min(n - 1, i + k)) * step) * 4 + ch]) }
                to[(row * line + i * step) * 4 + ch] = UInt8(sum / 7)
            } } }
        }
        other.withUnsafeMutableBufferPointer { o in
            guard let spare = o.baseAddress else { return }
            for _ in 0..<2 { soften(px, spare, 1, n); soften(spare, px, n, 1) }
        }
        return c.makeImage()
    }
}
/// Behind the player: the cover's colours, turning slowly while the music plays.
struct CoverField: View {
    let url: URL?
    let moving: Bool
    @State private var shown: (serial: Int, image: CGImage)?
    @State private var rested: Date?
    @State private var skipped: TimeInterval = 0
    @Environment(\.accessibilityReduceMotion) private var still
    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !moving || still)) { clock in
            // Both turns and the drift come round after six minutes, so the count can start over unseen.
            let t = ((rested ?? clock.date).timeIntervalSinceReferenceDate - skipped).truncatingRemainder(dividingBy: 360)
            GeometryReader { g in
                let reach = max(g.size.width, g.size.height), middle = CGPoint(x: g.size.width / 2, y: g.size.height / 2)
                ZStack {
                    if let shown {
                        ZStack {
                            Image(decorative: shown.image, scale: 1).resizable().interpolation(.high).frame(width: reach * 1.5, height: reach * 1.5)
                                .rotationEffect(.degrees(t * 3)).position(x: middle.x + reach * 0.05 * sin(t * .pi / 45), y: middle.y)
                            Image(decorative: shown.image, scale: 1).resizable().interpolation(.high).frame(width: reach * 2.2, height: reach * 2.2)
                                .rotationEffect(.degrees(150 - t * 2)).position(x: middle.x, y: middle.y + reach * 0.06 * cos(t * .pi / 60)).opacity(0.42)
                        }.id(shown.serial).transition(.opacity)
                    }
                    // The lower part sits a little deeper.
                    LinearGradient(colors: [.black.opacity(0.06), .black.opacity(0.32)], startPoint: .top, endPoint: .bottom)
                }.frame(width: g.size.width, height: g.size.height).clipped()
            }
        }
        .task(id: url) {
            let cover = await ArtworkCache.shared.image(ArtworkKey(url: url, pixels: 128))
            guard !Task.isCancelled, let image = CoverColors.field(cover) else { return }
            withAnimation(.easeInOut(duration: shown == nil ? 0.25 : 0.9)) { shown = ((shown?.serial ?? 0) + 1, image) }
        }
        .onAppear { if !moving { rested = Date() } }
        .onChange(of: moving) {
            if !moving { rested = Date() }
            else if let from = rested { skipped += Date().timeIntervalSince(from); rested = nil }
        }
    }
}
private struct PlaybackTimeline: View {
    @ObservedObject var progress: PlaybackProgress
    @EnvironmentObject var store: MusicStore
    var body: some View {
        HStack(spacing: 9) {
            Text(clockText(progress.seconds)).frame(minWidth: 34);
            Slider(value: Binding(get: { progress.seconds }, set: store.seek), in: 0...max(1, store.duration))
                .controlSize(.mini).disabled(store.current == nil).accessibilityLabel("재생 위치");
            Text(clockText(store.duration)).frame(minWidth: 34)
        }.font(.system(size: 10, design: .monospaced)).foregroundStyle(.secondary)
    }
}

struct PlaybackBar: View {
    @EnvironmentObject var store: MusicStore
    @EnvironmentObject var settings: AppSettings
    @AppStorage("studioColor") private var accent = 0
    @Environment(\.immersive) private var immersive
    var body: some View {
        HStack(spacing: 24) {
            Button { store.page = .nowPlaying; store.playlistID = nil } label: {
                HStack(spacing: 11) { CoverArt(url: store.current?.artwork).frame(width: 46, height: 46); VStack(alignment: .leading, spacing: 5) { Text(store.current?.title ?? "음악을 선택하세요").font(.system(size: 12, weight: .semibold)).lineLimit(1); Text(store.current?.subtitle ?? "원본 그대로, 바로 재생").font(.caption).foregroundStyle(.secondary).lineLimit(1) } }.frame(width: 220, alignment: .leading)
            }.buttonStyle(.plain).help("지금 재생 화면 열기")
            VStack(spacing: 5) {
                HStack(spacing: 16) {
                    ControlButton("셔플", icon: "shuffle", active: store.shuffle) { store.shuffle.toggle() }
                    ControlButton("이전 곡", icon: "backward.end.fill", action: store.previous)
                    Button(action: store.togglePlayback) { Image(systemName: store.isPlaying ? "pause.fill" : "play.fill").font(.system(size: 20, weight: .semibold)).frame(width: 30, height: 28) }.buttonStyle(.plain).disabled(store.tracks.isEmpty).help("재생 / 일시 정지 · ⌘P")
                    ControlButton("다음 곡", icon: "forward.end.fill") { store.next() }
                    ControlButton(store.repeatMode == 0 ? "반복 꺼짐" : store.repeatMode == 1 ? "전체 반복" : "한 곡 반복", icon: store.repeatMode == 2 ? "repeat.1" : "repeat", active: store.repeatMode != 0) { store.repeatMode = (store.repeatMode + 1) % 3 }
                }
                PlaybackTimeline(progress: store.progress)
            }.frame(maxWidth: .infinity)
            HStack(spacing: 9) {
                Image(systemName: settings.volume == 0 ? "speaker.slash" : "speaker.wave.2").foregroundStyle(.secondary)
                Slider(value: $settings.volume, in: 0...1).frame(width: 80).controlSize(.small).accessibilityLabel("볼륨")
                Divider().frame(height: 18)
                ControlButton("가사", icon: "text.bubble", active: store.playerPane == .lyrics) {
                    store.showPlayerPane(.lyrics)
                }
                PlayerTools()
                ControlButton("재생 대기열", icon: "list.bullet", active: store.playerPane == .queue) {
                    store.showPlayerPane(.queue)
                }
            }.frame(width: 220)

        }.padding(.horizontal, 24).padding(.vertical, 15).tint(immersive ? Color.white : Look.color(accent))
        .background(immersive ? Color.black.opacity(0.2) : Color.surface)
    }
}
private struct PlayerTools: View {
    @EnvironmentObject var store: MusicStore
    @Environment(\.immersive) private var immersive
    var body: some View {
        Menu {
            if let track = store.current {
                Button("가사 찾기 · 편집…") { store.editWords(track) }
                Button("이 곡 가사 관리…") { store.lyricPanel = LyricPanelRequest(song: track.id) }
                Button("곡 정보 편집…") { store.editing = track }
                Divider()
            }
            Button("이퀄라이저 · 음향 설정") { store.page = .sound; store.playlistID = nil }
            LoopMenu()
            if let track = store.current {
                Divider()
                Button("음원 파일로 저장…") { store.request = MediaRequest(kind: .export, tracks: [track]) }
                    .disabled(store.mediaJob != nil)
                Button("ALAC으로 변환") { store.addConversion([track]) }
            }
        } label: {
            Image(systemName: "ellipsis").foregroundStyle(store.pointA == nil ? Color.secondary : immersive ? Color.primary : Color.soriq)
                .frame(width: 22, height: 26)
        }
        .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize()
        .accessibilityLabel("재생 도구").help("재생 도구 · 가사, 음향, 구간 반복, 변환")
    }
}

struct ControlButton: View {
    let title: String; let icon: String; var active = false; let action: () -> Void
    init(_ title: String, icon: String, active: Bool = false, action: @escaping () -> Void) { self.title = title; self.icon = icon; self.active = active; self.action = action }
    @Environment(\.immersive) private var immersive
    // Over a cover's colours the picked accent may not show, so a key that is on is white on a soft plate there.
    var body: some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 14)).foregroundStyle(active ? (immersive ? Color.primary : Color.soriq) : .secondary).frame(width: 22, height: 26)
                .background(active && immersive ? Color.primary.opacity(0.16) : .clear, in: RoundedRectangle(cornerRadius: 6).inset(by: -3))
        }.buttonStyle(.plain).help(title).accessibilityLabel(title)
    }
}
private struct ImmersiveKey: EnvironmentKey { static let defaultValue = false }
extension EnvironmentValues {
    /// The cover's colours are behind the whole window.
    var immersive: Bool { get { self[ImmersiveKey.self] } set { self[ImmersiveKey.self] = newValue } }
}
/// Lets the window's content run under its title bar, and clears the bar while the cover colours the window.
private struct WindowChrome: NSViewRepresentable {
    let immersive: Bool
    final class Probe: NSView {
        var immersive = false { didSet { apply() } }
        override func viewDidMoveToWindow() { super.viewDidMoveToWindow(); apply() }
        func apply() {
            // Only the app's own main window: it can be resized, a sheet or a picture of a view cannot.
            guard let window, window.styleMask.contains(.resizable) else { return }
            if !window.styleMask.contains(.fullSizeContentView) { window.styleMask.insert(.fullSizeContentView) }
            window.titlebarAppearsTransparent = immersive
            window.titleVisibility = immersive ? .hidden : .visible
        }
    }
    func makeNSView(context: Context) -> Probe { let probe = Probe(); probe.immersive = immersive; return probe }
    func updateNSView(_ probe: Probe, context: Context) { if probe.immersive != immersive { probe.immersive = immersive } }
}
struct NowPlayingView: View {
    @AppStorage("artBackdrop") var backdrop=true
    @AppStorage("studioRound") var disc=false
    @AppStorage("studioBlack") var black=false
    @EnvironmentObject var store: MusicStore
    @EnvironmentObject var settings: AppSettings
    @Environment(\.colorScheme) var scheme
    private var showQueue: Bool { store.playerPane == .queue }
    private var lyricFocus: Bool { store.playerPane == .lyrics }
    private var follow: Bool { store.followLyrics }
    /// The pointer is over the words: every line is there to be read.
    @State private var reading = false
    private let seat = UnitPoint(x: 0.5, y: 0.4)
    var body: some View {
        ZStack {
            // The window draws the base colour and the cover's colours, behind the sidebar and the bar as well.
            if let track = store.current {
                VStack(spacing: 0) {
                    HStack {
                        Text(showQueue ? "재생 대기열" : "지금 재생").font(.system(size: 13, weight: .medium)).foregroundStyle(.secondary); Spacer()
                        if track.video == true {
                            Button(store.videoVisible ? "음악 모드" : "동영상 보기") {
                                store.videoVisible.toggle()
                            }
                        }
                        if let a = store.pointA {
                            Text("A " + Chapters.time(a) + (store.pointB.map { " · B " + Chapters.time($0) } ?? " …"))
                                .font(.caption.monospacedDigit()).foregroundStyle(backdrop ? Color.primary : Color.soriq)
                        }
                        if !showQueue && !store.videoVisible {
                            LyricSizeButton()
                            Toggle("가사 따라가기", isOn: $store.followLyrics).toggleStyle(.switch).controlSize(.mini).font(.caption)
                        }
                        Button { NSApp.keyWindow?.toggleFullScreen(nil) } label: { Image(systemName: "arrow.up.left.and.arrow.down.right") }.buttonStyle(.plain).help("전체 화면")
                    }.padding(28)
                    if store.videoVisible, let movie = store.player?.movie {
                        MovieSurface(player: movie).frame(maxWidth: .infinity, maxHeight: .infinity).background(
                            Color.black
                        ).clipShape(RoundedRectangle(cornerRadius: 12)).padding(.horizontal, 26)
                        Text(track.title + " · " + track.subtitle).font(.headline).lineLimit(1).padding(14)
                    } else {
                    HStack(spacing: 46) {
                        if !lyricFocus {
                        VStack(alignment: .leading, spacing: 22) {
                            CoverArt(url: track.artwork).aspectRatio(1, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius:disc ? 500:0)).shadow(color: .black.opacity(backdrop ? 0.42 : 0.15), radius: backdrop ? 34 : 24, y: backdrop ? 20 : 14)
                                // The cover leans back while the music rests.
                                .scaleEffect(store.isPlaying ? 1 : 0.9).animation(.spring(response: 0.5, dampingFraction: store.isPlaying ? 0.6 : 0.9), value: store.isPlaying)
                                .contentShape(Rectangle()).onTapGesture{store.playerPane = .lyrics; store.followLyrics = true}
                                .help("가사 크게 보기").accessibilityAddTraits(.isButton).accessibilityAction{store.playerPane = .lyrics; store.followLyrics = true}
                            VStack(alignment: .leading, spacing: 9) {
                                HStack(alignment: .top) { Text(track.title).font(.system(size: 25, weight: .bold)).lineLimit(3); Spacer(); Button { store.toggleFavorite(track.id) } label: { Image(systemName: track.favorite ? "heart.fill" : "heart").foregroundStyle(track.favorite ? Color.pink : .secondary) }.buttonStyle(.plain).help("좋아하는 곡") }
                                Text(track.subtitle).font(.system(size: 17)).foregroundStyle(.secondary)
                                if !track.album.isEmpty { Text(track.album).font(.system(size: 13)).foregroundStyle(.secondary) }
                            }
                            Text(track.format).font(.system(size: 10, weight: .medium, design: .monospaced)).foregroundStyle(.secondary)
                        }.frame(minWidth: 230, idealWidth: 300, maxWidth: 330)
                        }
                        if lyricFocus {
                            VStack {
                                HStack {Button("표지 보기"){store.playerPane = .album};Spacer();Text(track.title).lineLimit(1);Spacer();Button("이 곡 가사 관리"){store.lyricPanel=LyricPanelRequest(song:track.id)}}
                                lyricsView(track).id(track.id)
                            }.frame(maxWidth:.infinity,maxHeight:.infinity)
                        } else if showQueue { queueView.frame(maxWidth: .infinity, maxHeight: .infinity) }
                        else { lyricsView(track).id(track.id).frame(maxWidth: .infinity, maxHeight: .infinity) }
                    }.padding(.horizontal, 38).padding(.top, 12).padding(.bottom, 38)
                    }
                }.environment(\.colorScheme, backdrop ? .dark : scheme)
            } else { EmptyState(icon: "headphones", title: "음악에 머무는 시간.", detail: "보관함에서 곡을 재생하세요.\n앨범 커버와 가사가 이곳에 함께 펼쳐집니다.", button: "보관함 열기") { store.page = .library } }
        }
    }
    private var queueView: some View {
        ScrollView { LazyVStack(spacing: 8) { ForEach(Array(store.queue.enumerated()), id: \.offset) { index, id in
            if let track = store.track(id) {
                HStack {
                    Text(String(format: "%02d", index + 1)).font(.caption.monospacedDigit()).foregroundStyle(.secondary).frame(width: 25)
                    Button { store.play(track,at:index) } label: { VStack(alignment: .leading, spacing: 5) { Text(track.title).lineLimit(1).fontWeight(index == store.cursor ? .semibold : .regular).foregroundStyle(index == store.cursor && !backdrop ? Color.soriq : .primary); Text(track.subtitle).font(.caption).foregroundStyle(.secondary) }.frame(maxWidth: .infinity, alignment: .leading) }.buttonStyle(.plain)
                    Button { store.dequeue(id,at:index) } label: { Image(systemName: "xmark") }.buttonStyle(.plain).help("대기열에서 제거")
                }.padding(12).background(Color.primary.opacity(backdrop ? (index == store.cursor ? 0.16 : 0.06) : 0.035), in: RoundedRectangle(cornerRadius: 8))
            }
        } } }
    }
    @ViewBuilder private func lyricsView(_ track: Track) -> some View {
        let lines = store.lyrics
        let active = store.activeLine
        let translations=track.info.translation.components(separatedBy:"\n")
        let phonetics=track.info.phonetics.components(separatedBy:"\n")
        if !lines.isEmpty {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 24) {
                        Color.clear.frame(height: 100)
                        ForEach(lines) { line in
                            // The line being sung is clear; the others step back the further away they are.
                            let away = active.map { abs(line.id - $0) } ?? 0, plain = reading || !follow || active == nil
                            Button { store.seek(line.time - settings.lyricOffset - track.linkInfo.correction) } label: {
                                VStack(alignment:.leading,spacing:4){
                                LyricClock(jobs:store.lyricJobs,time:line.time)
                                Text(line.text.isEmpty ? "♪" : line.text).font(.system(size: settings.lyricSize, weight: .bold)).lineSpacing(5).multilineTextAlignment(.leading)
                                    .foregroundStyle(active == line.id ? Color.primary : Color.primary.opacity(plain ? 0.5 : max(0.2, 0.48 - 0.07 * Double(away - 1)))).scaleEffect(active == line.id ? 1 : 0.97, anchor: .leading).frame(maxWidth: .infinity, alignment: .leading)
                                if translations.indices.contains(line.id),!translations[line.id].isEmpty{Text(translations[line.id].replacingOccurrences(of:#"^\[[^\]]+\]"#,with:"",options:.regularExpression)).foregroundStyle(.secondary)}
                                if phonetics.indices.contains(line.id),!phonetics[line.id].isEmpty{Text(phonetics[line.id]).italic().foregroundStyle(.secondary)}
                                }
                            }.buttonStyle(.plain).id(line.id).accessibilityLabel("\(clockText(line.time)), \(line.text)").padding(.vertical, 2)
                                // The lines next to this one stay sharp, for those who sing along.
                                .blur(radius: plain || away < 2 ? 0 : min(3, Double(away - 1)) * 0.8)
                                .animation(.easeOut(duration: 0.35), value: active).animation(.easeOut(duration: 0.2), value: plain)
                        }
                        Color.clear.frame(height: 160)
                    }.padding(.horizontal, 8)
                }.scrollIndicators(.hidden).onHover { reading = $0 }
                    .onChange(of: active) { if follow, let active { withAnimation(.spring(response: 0.62, dampingFraction: 0.88)) { proxy.scrollTo(active, anchor: seat) } } }
                    .onChange(of: follow) { if follow, let active { proxy.scrollTo(active, anchor: seat) } }
                    .onAppear { if let active { proxy.scrollTo(active, anchor: seat) } }
            }
        } else if !track.lyrics.isEmpty {
            ScrollView { VStack(alignment: .leading, spacing: 22) { Label("시간 정보 없는 가사", systemImage: "text.alignleft").font(.caption).foregroundStyle(.secondary); HStack{Button("시간 있는 가사 찾기"){store.automaticLyrics(track)}.disabled(store.automaticLyricsID != nil); Button("가사 관리"){store.lyricPanel=LyricPanelRequest(song:track.id)}}; Text(track.lyrics).font(.system(size: settings.lyricSize - 5, weight: .semibold)).lineSpacing(14).frame(maxWidth: .infinity, alignment: .leading) }.padding(.vertical, 60) }
        } else {
            VStack(alignment: .leading, spacing: 18) { Image(systemName: "text.quote").font(.system(size: 32)).foregroundStyle(.tertiary); Text("가사도 함께 들어요.").font(.system(size: 25, weight: .semibold)); Text("가사를 찾거나 가지고 있는 파일을 여세요.\n시간 정보가 있으면 재생에 맞춰 따라갑니다.").font(.system(size: 14)).foregroundStyle(.secondary).lineSpacing(6); Button(store.automaticLyricsID == track.id ? "가사 찾는 중…" : "가사 자동으로 찾기") { store.automaticLyrics(track) }.buttonStyle(.borderedProminent).disabled(store.automaticLyricsID != nil); Button("직접 찾기 · 파일 열기…") { store.editWords(track) }.buttonStyle(.bordered) }.frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
struct EmptyState: View {
    let icon: String; let title: String; let detail: String; let button: String; let action: () -> Void
    var body: some View { VStack(spacing: 18) { Image(systemName: icon).font(.system(size: 42, weight: .ultraLight)).foregroundStyle(.secondary); Text(title).font(.system(size: 23, weight: .semibold)); Text(detail).font(.system(size: 13)).foregroundStyle(.secondary).multilineTextAlignment(.center).lineSpacing(6); Button(button, action: action).buttonStyle(.bordered) }.frame(maxWidth: .infinity, maxHeight: .infinity).padding(30) }
}
struct ConversionView: View {
    @EnvironmentObject var store: MusicStore
    @EnvironmentObject var settings: AppSettings
    @State private var showHistory = false
    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            HStack { VStack(alignment: .leading, spacing: 7) { Text("음원 변환").font(.system(size: 28, weight: .bold)); Text("듣던 음악을 ALAC 파일로 만듭니다. 변환하는 동안에도 음악을 들을 수 있습니다.").font(.system(size: 13)).foregroundStyle(.secondary) }; Spacer(); Button { showHistory.toggle() } label: { Label(showHistory ? "대기열" : "작업 기록", systemImage: "clock.arrow.circlepath") } }
            if showHistory {
                List(store.history) { item in VStack(alignment: .leading, spacing: 6) { HStack { Text(item.title).fontWeight(.medium); Spacer(); Text(item.date, style: .date).font(.caption).foregroundStyle(.secondary) }; Text(item.detail).font(.caption).foregroundStyle(.secondary).textSelection(.enabled) }.padding(.vertical, 7) }.listStyle(.inset)
            } else {
                HStack(alignment: .top, spacing: 24) {
                    VStack(alignment: .leading, spacing: 9) { Text("음질").font(.caption).foregroundStyle(.secondary); Picker("음질", selection: $settings.preset) { ForEach(AudioPreset.allCases) { Text($0.title).tag($0) } }.labelsHidden().fixedSize(); Text("높은 수치로 바꿔도 원본 음질이 개선되지는 않습니다.").font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }.frame(width: 245, alignment: .leading)
                    VStack(alignment: .leading, spacing: 9) { Text("저장 위치").font(.caption).foregroundStyle(.secondary); Text(settings.outputFolder.isEmpty ? "원본 파일 옆" : settings.outputFolder).font(.system(size: 12)).lineLimit(2).truncationMode(.middle); HStack { Button("폴더 선택") { chooseFolder(settings) }; Button("원본 옆") { settings.outputFolder = "" } }.controlSize(.small) }
                    Spacer()
                }.padding(20).background(Color.surface, in: RoundedRectangle(cornerRadius: 10)).disabled(store.converting)
                HStack { Text("변환 대기열 · \(store.jobs.count)곡").font(.system(size: 14, weight: .semibold)); Spacer(); Button("보관함에서 선택") { store.page = .library }.disabled(store.converting); Button("목록 비우기") { store.jobs = [] }.disabled(store.converting || store.jobs.isEmpty) }
                if store.jobs.isEmpty {
                    EmptyState(icon: "arrow.triangle.2.circlepath", title: "변환할 음악을 담아주세요.", detail: "보관함에서 곡을 선택한 뒤 ‘ALAC으로 변환’을 누르세요.\n기존 결과 파일은 덮어쓰지 않습니다.", button: "보관함 열기") { store.page = .library }
                } else {
                    ScrollView { LazyVStack(spacing: 0) { ForEach(store.jobs) { job in ConversionRow(job: job); Divider() } } }
                }
                HStack { Text("원본은 보존 · 같은 이름은 번호를 붙여 저장").font(.caption).foregroundStyle(.secondary); Spacer(); if store.converting { Button("변환 취소", role: .destructive, action: store.cancelConversion) } else { Button("\(store.jobs.count)곡 변환 시작", action: store.convert).buttonStyle(.borderedProminent).disabled(store.jobs.isEmpty || store.savingMetadata) } }
            }
        }.padding(28)
    }
}
struct ConversionRow: View {
    @EnvironmentObject var store: MusicStore
    let job: ConversionJob
    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            HStack { CoverArt(url: job.track.artwork).frame(width: 36, height: 36); VStack(alignment: .leading, spacing: 4) { Text(job.track.title).font(.system(size: 13, weight: .medium)); Text(job.track.format).font(.caption).foregroundStyle(.secondary) }; Spacer(); Text(job.status).font(.caption).foregroundStyle(job.status == "실패" ? Color.red : .secondary)
                if let url = job.output {
                    Button { NSWorkspace.shared.activateFileViewerSelecting([url]) } label: { Image(systemName: "folder") }.help("결과 파일 보기")
                    Button { if let track = store.tracks.first(where: { $0.url == url }) { store.play(track) } else if let copy = job.converted { store.tracks.append(copy); store.persist(); store.play(copy) } } label: { Image(systemName: "play.fill") }.help("변환 파일 재생")
                }
            }
            if job.status == "변환 중" { ProgressView(value: job.progress) }
            if let error = job.error { Text(error).font(.caption).foregroundStyle(.red).textSelection(.enabled) }
        }.padding(.vertical, 14)
    }
}
func chooseFolder(_ settings: AppSettings) { let panel = NSOpenPanel(); panel.canChooseFiles = false; panel.canChooseDirectories = true; if panel.runModal() == .OK { settings.outputFolder = panel.url?.path ?? "" } }
struct PreferencesView: View {
    @EnvironmentObject var settings: AppSettings
    @EnvironmentObject var store: MusicStore
    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("설정").font(.system(size: 28, weight: .bold)).padding(.horizontal, 28).padding(.top, 28)
            Form {
                AppearanceSettings()
                Section("재생") {
                    Toggle("곡이 끝나면 다음 곡 재생", isOn: $settings.autoAdvance)
                    HStack { Text("볼륨"); Slider(value: $settings.volume, in: 0...1); Text("\(Int(settings.volume * 100))%").monospacedDigit().frame(width: 38) }
                    Text("소리가 나오는 기기는 Mac의 사운드 설정을 따릅니다.").font(.caption).foregroundStyle(.secondary)
                    Toggle("열 수 없는 곡은 건너뛰기", isOn: $store.desk.skipBroken)
                    Picker("저절로 멈추기", selection: $store.desk.stopAt) { Text("끄기").tag(0); Text("이 곡이 끝나면").tag(1); Text("앨범이 끝나면").tag(2) }
                }
                Section("가사") {
                    LyricSizeSettings()
                    HStack { Text("가사 시간 맞추기"); Spacer(); Stepper(value: $settings.lyricOffset, in: -10...10, step: 0.1) { Text(String(format: "%+.1f초", settings.lyricOffset)).monospacedDigit() }.frame(width: 140); Button("초기화") { settings.lyricOffset = 0 } }
                    Text("가사가 노래보다 늦게 나오면 +, 먼저 나오면 −를 누르세요. 모든 곡에 적용됩니다.").font(.caption).foregroundStyle(.secondary)
                }
                Section("변환") {
                    Picker("음질", selection: $settings.preset) { ForEach(AudioPreset.allCases) { Text($0.title).tag($0) } }
                    Toggle("변환된 파일을 보관함에 추가", isOn: $settings.importConverted)
                    HStack { Text(settings.outputFolder.isEmpty ? "저장: 원본 파일 옆" : settings.outputFolder).lineLimit(1).truncationMode(.middle); Spacer(); Button("변경") { chooseFolder(settings) } }
                }
                Section("Cool Player") {
                    Text("\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "") · 음악 감상, 실시간 가사, 음원 관리와 변환")
                    HStack { Link("홈페이지", destination: URL(string: "https://hun8902.github.io/CoolPlayer/")!); Link("소스 코드", destination: URL(string: "https://github.com/hun8902/CoolPlayer")!); Spacer(); Text("younghun kim").foregroundStyle(.secondary) }
                    HStack {
                        Link("FFmpeg", destination: URL(string: "https://ffmpeg.org/")!);
                        Link("MP3 · LAME", destination: URL(string: "https://lame.sourceforge.io/")!);
                        Text("라이선스는 앱의 Resources 폴더에 포함됩니다.").font(.caption)
                    }
                    Text("음악 재생과 변환은 이 Mac 안에서 합니다. 가사나 표지를 찾을 때만 곡명·가수·앨범을 가사와 표지를 찾는 곳(LRCLIB·NetEase·iTunes·벅스·MusicBrainz)에 보냅니다. 음원은 보내지 않습니다.").font(.caption).foregroundStyle(.secondary)
                }
            }.formStyle(.grouped)
        }
    }
}
struct TrackEditor: View {
    @EnvironmentObject var store: MusicStore
    @EnvironmentObject var settings: AppSettings
    @Environment(\.dismiss) var dismiss
    @State var track: Track
    var startLyrics=false
    @State private var candidate:LyricProposal?
    @State private var pending:LyricHit?
    @State private var initialWords=""
    @State private var tab = 0
    @State private var message = ""
    @State private var coverSearch = false
    @State private var lyricsQuery = ""
    @State private var synced = false
    @State private var lyricQuality = ""
    @State private var selectedLyricRequest = UUID()
    var body: some View {
        VStack(spacing: 0) {
            HStack { Text(track.title).font(.title3.bold()).lineLimit(1); Spacer(); Button("닫기") { dismiss() } }.padding(24)
            Picker("편집", selection: $tab) { Text("곡 정보").tag(0); Text("가사").tag(1) }.pickerStyle(.segmented).labelsHidden().padding(.horizontal, 24)
            if tab == 0 { info.padding(24) } else { lyrics.padding(24) }
            Divider()
            HStack {
                Text(message).font(.caption).foregroundStyle(.secondary).lineLimit(2); Spacer()
                Button("보관함에 저장") { guard validForSave() else{return}; prepare();store.updateTrack(track) { ok in message = ok ? "보관함에 저장했습니다. 원본 파일은 변경하지 않았습니다." : "보관함 저장 실패 · " + (store.saveFailure ?? "곡을 찾지 못했습니다.") } }
                Button(store.savingMetadata ? "저장 중…" : "원본 태그에 저장") {
                    guard validForSave() else{return};prepare();message = "태그 저장 중…"; store.saveSourceMetadata(track) { message = $0 }
                }.disabled(
                    store.savingMetadata || store.converting || !track.canRewrite
                        || store.tracks.contains(where: { $0.url == track.url && $0.isClip })
                ).help("백업을 만든 뒤 제목, 아티스트, 앨범, 커버를 원본에 기록합니다.")
            }.padding(20)
        }.frame(width: 840, height: 720)
        .onAppear {
            initialWords=track.lyrics
            let query=LyricMatch.query(track)
            lyricsQuery=[query.title,query.artist].filter{!$0.isEmpty}.joined(separator:" ")
            if startLyrics {tab=1;runLyricsSearch()}
        }
        .onChange(of: track.lyrics, initial: true) { _, value in
            synced = !LyricsParser.parse(value).isEmpty
            lyricQuality=LyricQuality(value,track.duration).label
        }
        .onChange(of: store.track(track.id)?.lyrics) { old, new in
            if let new, track.lyrics == old || track.lyrics == new { track.lyrics = new; initialWords=new
                if let current=store.track(track.id){track.lyricInfo=current.lyricInfo}
            }
        }
        .onDisappear { selectedLyricRequest = UUID() }
        .sheet(item:$candidate){proposal in
            LyricCompare(s:store,proposal:proposal,draft:track.lyrics,applyToEditor:{hit in
                track.lyrics=hit.text;pending=hit;message="편집기에 불러왔습니다. 보관함에 저장하면 적용됩니다."
            })
        }
        .sheet(isPresented: $coverSearch) { CoverSearchView(query: [track.artist, track.album.isEmpty ? track.title : track.album].joined(separator: " "), artwork: $track.artwork) }
    }
    private var info: some View {
        HStack(alignment: .top, spacing: 25) {
            VStack(spacing: 14) {
                CoverArt(url: track.artwork).frame(width: 190, height: 190);
                Button("표지 그림 고르기…", action: chooseCover); Button("앨범 표지 찾기…") { coverSearch = true };
                Text(track.canRewrite && !store.tracks.contains(where: { $0.url == track.url && $0.isClip }) ? "원본 태그에 저장하면\n백업 파일을 함께 만듭니다." : "이 파일의 태그 변경은\n보관함에만 저장됩니다.").font(
                    .caption
                ).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            VStack(alignment: .leading, spacing: 17) {
                LabeledContent("제목") { TextField("제목", text: $track.title) }
                LabeledContent("아티스트") { TextField("아티스트", text: $track.artist) }
                LabeledContent("앨범") { TextField("앨범", text: $track.album) }
                Divider()
                LabeledContent("오디오", value: track.format)
                LabeledContent("길이", value: clockText(track.duration))
                LabeledContent("채널", value: "\(track.channels)")
                Text(track.url.path).font(.caption).foregroundStyle(.secondary).textSelection(.enabled).lineLimit(3).truncationMode(.middle)
                Button("Finder에서 보기") { NSWorkspace.shared.activateFileViewerSelecting([track.url]) }
                Spacer()
            }.textFieldStyle(.roundedBorder).font(.system(size: 13))
        }
    }
    private var lyrics: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                HStack {
                    Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                    TextField("곡명, 가수 또는 둘 다", text: $lyricsQuery).textFieldStyle(.plain).onSubmit { runLyricsSearch() }
                    if !lyricsQuery.isEmpty {
                        Button { lyricsQuery = "" } label: { Image(systemName: "xmark.circle.fill") }.buttonStyle(.plain).help("지우기")
                    }
                }.padding(8).background(Color.surface, in: RoundedRectangle(cornerRadius: 8))
                Button("검색", action: runLyricsSearch).buttonStyle(.borderedProminent)
                    .disabled(store.searchingLyrics || lyricsQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button(store.automaticLyricsID == track.id ? "찾는 중…" : "자동으로 찾기") {
                    selectedLyricRequest = UUID()
                    let original = track.lyrics
                    store.automaticLyrics(track,applied:{ value in
                        if track.lyrics == original { track.lyrics = value }
                        else { message = "편집 중인 가사를 유지했습니다." }
                    },review:{p in if track.lyrics==original {candidate=p}})
                }.disabled(store.automaticLyricsID != nil || initialWords != track.lyrics)
                    .help(track.isClip ? "이 구간의 가사만 보관함에 저장합니다." : "가장 잘 맞는 가사를 골라 넣고 음원 옆에 파일로도 저장합니다. 이미 있는 가사는 그대로 둡니다.")
            }
            if let notice = store.notice { Text(notice).font(.caption).foregroundStyle(.secondary).lineLimit(2).help(notice) }
            HSplitView {
                VStack(alignment: .leading, spacing: 8) {
                    HStack { Text("검색 결과").font(.headline); if store.searchingLyrics { ProgressView().controlSize(.mini) } }
                    if store.lyricsTarget == track.id && !store.lyricResults.isEmpty {
                        ScrollView {
                            LazyVStack(spacing: 6) {
                                ForEach(store.lyricResults, id: \.identity) { result in
                                    Button {
                                        guard let live=store.track(track.id) else{return}; let request = UUID(), initialLyrics = track.lyrics; selectedLyricRequest = request
                                        message = "가사를 불러오는 중…"
                                        Task {
                                            do {
                                                let value = try await LyricsService.resolve(result)
                                                guard selectedLyricRequest == request else { return }
                                                guard initialLyrics == track.lyrics else { message = "편집 중인 가사를 유지했습니다."; return }
                                                guard !value.isEmpty else { message = "이 결과에 등록된 가사가 없습니다. 다른 결과를 선택하세요."; return }
                                                let hit=LyricHit(result,value)
                                                guard !hit.excluded(by:live) else{message="제외한 후보입니다. 가사 관리에서 초기화할 수 있습니다.";return}
                                                candidate=LyricProposal(live,hit)
                                                message=""
                                            } catch { if selectedLyricRequest == request { message = error.localizedDescription } }
                                        }
                                    } label: {
                                        VStack(alignment: .leading, spacing: 5) {
                                            Text(result.trackName).fontWeight(.medium).lineLimit(2)
                                            Text(result.artistName).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                            HStack { Text(result.albumName ?? "").lineLimit(1); Spacer(); Text(clockText(result.duration ?? 0)); Text(result.text.isEmpty ? "" : result.syncedLyrics?.isEmpty == false ? "시간 있음" : "글만") }.font(.caption2).foregroundStyle(.secondary)
                                        }.frame(maxWidth: .infinity, alignment: .leading).padding(10).background(Color.surface, in: RoundedRectangle(cornerRadius: 7))
                                    }.buttonStyle(.plain).help(result.trackName + " · " + result.artistName)
                                }
                                if store.hasMoreLyrics {
                                    Button { store.loadMoreLyrics() } label: {
                                        HStack { if store.searchingLyrics { ProgressView().controlSize(.small) }; Text(store.searchingLyrics ? "추가 결과 불러오는 중…" : "결과 더 불러오기") }.frame(maxWidth: .infinity).padding(10)
                                    }.disabled(store.searchingLyrics).onAppear { store.loadMoreLyrics() }
                                }
                            }
                        }
                    } else {
                        Text(store.searchingLyrics ? "가사를 찾고 있습니다…" : "곡명이나 가수를 적고 검색하세요.")
                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                        Spacer()
                    }
                }.frame(minWidth: 230, idealWidth: 285, maxWidth: 340).padding(.trailing, 10)
                VStack(alignment: .leading, spacing: 8) {
                    HStack { Text("가사 편집").font(.headline); Spacer(); Text(lyricQuality).font(.caption).foregroundStyle(.secondary) }
                    TextEditor(text: $track.lyrics).font(.system(size: 13)).padding(8).background(Color.surface).clipShape(RoundedRectangle(cornerRadius: 8)).overlay(RoundedRectangle(cornerRadius: 8).stroke(Color.line))
                }.frame(minWidth: 320).padding(.leading, 10)
            }.frame(maxHeight: .infinity)
            HStack {
                Button("가사 파일 열기…", action: importLyrics)
                Button("가사 파일 저장…", action: exportLyrics).disabled(track.lyrics.isEmpty)
                Spacer()
                Button("지금 재생 시각 넣기") { let value = (store.position * 100).rounded() / 100; track.lyrics += (track.lyrics.isEmpty ? "" : "\n") + String(format: "[%02d:%05.2f]", locale: Locale(identifier: "en_US_POSIX"), Int(value) / 60, value.truncatingRemainder(dividingBy: 60)) }.disabled(store.currentID != track.id)
            }
        }.frame(maxHeight: .infinity)
    }
    private func runLyricsSearch() {
        selectedLyricRequest=UUID()
        store.searchLyrics(track,lyricsQuery)
    }
    private func validForSave()->Bool{
        guard let live=store.track(track.id),live.lyrics==initialWords || live.lyrics==track.lyrics else{
            message="다른 곳에서 가사가 바뀌었습니다. 현재 편집본을 복사하고 다시 열어 주세요.";return false
        }
        return true
    }
    private func prepare(){
        if let hit=pending,track.lyrics==hit.text {
            track.linkInfo.link=nil
            track.linkInfo.title=hit.title;track.linkInfo.artist=hit.artist;track.linkInfo.source=hit.source
        }else{track.linkInfo.source="직접 편집"}
    }
    private func chooseCover() {
        let panel = NSOpenPanel(); panel.allowedContentTypes = [.image]
        if panel.runModal() == .OK, let source = panel.url {
            guard let image = NSImage(contentsOf: source), let data = image.tiffRepresentation, let bitmap = NSBitmapImageRep(data: data), let png = bitmap.representation(using: .png, properties: [:]) else { message = "지원하지 않는 이미지입니다."; return }
            let target = MusicStore.dataFolder.appendingPathComponent("\(UUID()).png")
            do { try png.write(to: target); track.artwork = target } catch { message = error.localizedDescription }
        }
    }
    private func importLyrics() {
        let panel = NSOpenPanel(); panel.allowedContentTypes = [.plainText, UTType(filenameExtension: "lrc") ?? .plainText]
        if panel.runModal() == .OK, let url = panel.url { do { track.lyrics = try String(contentsOf: url, encoding: .utf8); track.linkInfo.link=url;pending=nil; message = "보관함에 저장하면 재생 화면에 적용됩니다." } catch { message = error.localizedDescription } }
    }
    private func exportLyrics() {
        let panel = NSSavePanel()
        panel.nameFieldStringValue =
            (track.isClip
                ? track.title.replacingOccurrences(of: "/", with: "-")
                : track.url.deletingPathExtension().lastPathComponent) + (synced ? ".lrc" : ".txt")
        if panel.runModal() == .OK, let url = panel.url { guard validForSave() else{return}; prepare(); do { try track.lyrics.write(to: url, atomically: true, encoding: .utf8); store.updateTrack(track, activity: Activity(title: "가사 파일 저장", detail: url.lastPathComponent)) { ok in message = ok ? "저장 완료: \(url.lastPathComponent)" : "파일은 저장했지만 보관함 저장에 실패했습니다." } } catch { message = error.localizedDescription } }
    }
}


struct ArtworkKey: Hashable {
    let url: URL?
    let pixels: Int
}

actor ArtworkCache {
    static let shared = ArtworkCache()
    private let cache = NSCache<NSString, CGImage>()
    init() {
        cache.countLimit = 250
        cache.totalCostLimit = 48 * 1024 * 1024
    }
    func image(_ key: ArtworkKey) -> CGImage? {
        guard !Task.isCancelled, let url = key.url, url.isFileURL else { return nil }
        let name = "\(key.pixels):\(url.path)" as NSString
        if let hit = cache.object(forKey: name) { return hit }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: key.pixels
        ]
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              !Task.isCancelled, let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        cache.setObject(image, forKey: name, cost: image.bytesPerRow * image.height)
        return image
    }
}
struct AlbumResult: Decodable, Identifiable {
    let collectionName: String?; let artistName: String?; let artworkUrl100: String?
    var id: String { artworkUrl100 ?? (collectionName ?? "") }
    var imageURL: URL? { guard let artworkUrl100 else { return nil }; return URL(string: artworkUrl100.replacingOccurrences(of: "100x100bb", with: "600x600bb").replacingOccurrences(of: "http://", with: "https://")) }
}
struct AlbumResponse: Decodable { let results: [AlbumResult] }
struct CoverSearchView: View {
    let query: String
    @Binding var artwork: URL?
    @Environment(\.dismiss) var dismiss
    @State private var results: [AlbumResult] = []
    @State private var loading = true
    @State private var message = "표지를 찾고 있습니다…"
    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack { Text("앨범 표지 찾기").font(.title3.bold()); Spacer(); Button("닫기") { dismiss() } }
            Text(query).foregroundStyle(.secondary).lineLimit(2)
            if loading { ProgressView().frame(maxWidth: .infinity) }
            Text(message).font(.caption).foregroundStyle(.secondary)
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 125))], spacing: 18) {
                    ForEach(results) { album in
                        Button { select(album) } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                AsyncImage(url: album.imageURL) { image in image.resizable().scaledToFit() } placeholder: { Color.secondary.opacity(0.1) }.frame(height: 125)
                                Text(album.collectionName ?? "앨범").font(.caption).lineLimit(2)
                                Text(album.artistName ?? "").font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }.frame(maxWidth: .infinity, alignment: .leading)
                        }.buttonStyle(.plain).disabled(loading)
                    }
                }
            }
        }.padding(24).frame(width: 530, height: 500).task {
            do {
                var c = URLComponents(string: "https://itunes.apple.com/search")!
                c.queryItems = [URLQueryItem(name: "term", value: query), URLQueryItem(name: "entity", value: "album"), URLQueryItem(name: "limit", value: "12")]
                var request = URLRequest(url: c.url!); request.timeoutInterval = 20
                let (data, response) = try await URLSession.shared.data(for: request)
                guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw ToolFailure(message: "검색 서비스에 연결하지 못했습니다.") }
                results = try JSONDecoder().decode(AlbumResponse.self, from: data).results.filter { $0.imageURL != nil }
                message = results.isEmpty ? "맞는 표지가 없습니다. 곡 정보의 가수와 앨범을 확인하세요." : "마음에 드는 표지를 고르세요. 저장하기 전에는 원본 파일이 바뀌지 않습니다."
            } catch { message = error.localizedDescription }
            loading = false
        }
    }
    private func select(_ album: AlbumResult) {
        guard let url = album.imageURL else { return }; loading = true
        Task {
            defer { loading = false }
            do {
                let (data, response) = try await URLSession.shared.data(from: url)
                guard (response as? HTTPURLResponse)?.statusCode == 200, data.count < 20_000_000, let image = NSImage(data: data), let tiff = image.tiffRepresentation, let bitmap = NSBitmapImageRep(data: tiff), let png = bitmap.representation(using: .png, properties: [:]) else { throw ToolFailure(message: "이미지를 가져올 수 없습니다.") }
                let file = MusicStore.dataFolder.appendingPathComponent("\(UUID()).png"); try png.write(to: file); artwork = file; dismiss()
            } catch { message = error.localizedDescription }
        }
    }
}

/// Lines at the real size, so the number never has to be guessed.
struct LyricSizeSettings: View {
    @EnvironmentObject var store: MusicStore
    @EnvironmentObject var settings: AppSettings
    var preview = true
    private var lines: [String] {
        let own = store.lyrics.map(\.text).filter { !$0.isEmpty }
        return own.count > 2 ? Array(own.prefix(3)) : ["창을 열면 들리는 노래", "오늘도 이 길을 걸어가", "Sing it one more time"]
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if preview {
                VStack(alignment: .leading, spacing: 10) {
                    ForEach(Array(lines.enumerated()), id: \.offset) { i, line in
                        Text(line).font(.system(size: settings.lyricSize, weight: .bold)).lineLimit(1)
                            .foregroundStyle(i == 1 ? Color.primary : Color.primary.opacity(0.28))
                    }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(16)
                    .background(Color.canvas, in: RoundedRectangle(cornerRadius: 10)).accessibilityLabel("가사 글자 크기 예시")
            }
            HStack {
                Text("가사 글자 크기")
                Slider(value: $settings.lyricSize, in: AppSettings.lyricSizes, step: 1).accessibilityLabel("가사 글자 크기")
                Text("\(Int(settings.lyricSize))").monospacedDigit().frame(width: 26, alignment: .trailing)
            }
            HStack {
                ForEach([("작게", 22.0), ("보통", 29), ("크게", 36), ("아주 크게", 44)], id: \.0) { name, size in
                    Button(name) { settings.lyricSize = size }.tint(settings.lyricSize == size ? .soriq : nil)
                }
            }
        }
    }
}
/// Next to the lyrics, which change while the slider moves.
struct LyricSizeButton: View {
    @State private var open = false
    var body: some View {
        Button { open = true } label: { Image(systemName: "textformat.size") }.buttonStyle(.plain).help("가사 글자 크기")
            .popover(isPresented: $open, arrowEdge: .bottom) { LyricSizeSettings(preview: false).padding(16).frame(width: 320) }
    }
}
