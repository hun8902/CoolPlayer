import SwiftUI
import AppKit
import AVFoundation
import Combine

#if !COOLPLAYER_TEST
@main
#endif
struct CoolPlayerApp: App {
    @AppStorage("studioBlack") var black=false
    @AppStorage("studioMini") var mini = false
    @StateObject private var settings = AppSettings()
    @StateObject private var store = MusicStore()
    var body: some Scene {
        WindowGroup("Cool Player") {
            ContentView().environmentObject(store).environmentObject(settings)
                .frame(minWidth: 1000, minHeight: 680)
                .preferredColorScheme(black ? .dark:settings.appearance.scheme)
                .onAppear { store.settings = settings; store.beginDesk() }
        }
        .defaultSize(width: 1240, height: 820)
        .commands {
            CommandGroup(replacing: .newItem) { Button("음원 추가…") { store.chooseFiles() }.keyboardShortcut("o") }
            CommandMenu("휴대폰") {
                Button("휴대폰 연결…") { store.phonePanel = true }
                Divider()
                Button("재생 중인 목록을 파일로 저장…") { store.exportAndroid(false) }.disabled(store.queue.isEmpty)
                Button("지금 곡과 위치를 파일로 저장…") { store.exportAndroid(true) }.disabled(store.current == nil)
                Button("받은 파일 열기…") { store.importAndroid() }
            }
            CommandMenu("가사") {
                Button("가사 관리…") { store.lyricPanel=LyricPanelRequest() }.keyboardShortcut("l",modifiers:[.command,.shift])
                Button("현재 곡 가사 관리…") { store.lyricPanel=LyricPanelRequest(song:store.currentID) }.disabled(store.currentID == nil)
            }
            CommandMenu("재생") {
                Button(store.isPlaying ? "일시 정지" : "재생") { store.togglePlayback() }.keyboardShortcut("p")
                Button("다음 곡") { store.next() }.keyboardShortcut(.rightArrow)
                Button("이전 곡") { store.previous() }.keyboardShortcut(.leftArrow)
                Divider()
                Button("지금 재생으로 이동") { store.page = .nowPlaying }.keyboardShortcut("2")
            }
        }
        Window("Cool Player 도구 모음", id: "studio") {
            StudioDesk().environmentObject(store).environmentObject(settings)
                .preferredColorScheme(black ? .dark:settings.appearance.scheme)
        }.defaultSize(width: 1000,height: 760)
        MenuBarExtra("Cool Player", systemImage: "waveform.circle", isInserted: $mini) {
            DeskMini().environmentObject(store)
        }.menuBarExtraStyle(.window)
        Settings { PreferencesView().environmentObject(settings).environmentObject(store).frame(width: 620, height: 640).preferredColorScheme(black ? .dark:settings.appearance.scheme) }
    }
}

enum Page: String, CaseIterable {
    case library, favorites, recent, nowPlaying, convert, settings, sound, mixes, statistics
    var title: String {
        switch self {
        case .sound: return "음향 설정";
        case .mixes: return "스마트 재생목록";
        case .statistics: return "청취 통계";
        case .library: return "모든 음악";
        case .favorites: return "좋아하는 곡";
        case .recent: return "최근 재생";
        case .nowPlaying: return "지금 재생";
        case .convert: return "음원 변환";
        case .settings: return "설정"
        }
    }
    var icon: String {
        switch self {
        case .sound: return "slider.vertical.3";
        case .mixes: return "sparkles";
        case .statistics: return "chart.bar";
        case .library: return "music.note.list";
        case .favorites: return "heart";
        case .recent: return "clock";
        case .nowPlaying: return "waveform";
        case .convert: return "arrow.triangle.2.circlepath";
        case .settings: return "gearshape"
        }
    }
}
struct LyricsResult: Decodable, Identifiable {
    let id: Int; let trackName: String; let artistName: String; let albumName: String?; let duration: Double?; let syncedLyrics: String?; let plainLyrics: String?
    var instrumental: Bool? = nil
    var source: String = "LRCLIB"
    var identity: String { source + String(id) }
    var text: String { syncedLyrics?.isEmpty == false ? syncedLyrics! : plainLyrics ?? "" }
    enum CodingKeys: String, CodingKey { case id, trackName, artistName, albumName, duration, syncedLyrics, plainLyrics, instrumental }
}

@MainActor
final class PlaybackProgress: ObservableObject {
    @Published var seconds = 0.0
}

@MainActor
final class MusicStore: NSObject, ObservableObject {
    @Published var tracks: [Track] = [] {
        didSet {
            visibleCache = nil
            if !editingValues { offsets = nil }
            refreshLyrics()
        }
    }
    @Published var playlists: [Playlist] = [] { didSet { visibleCache = nil } }
    @Published var history: [Activity] = []
    enum PlayerPane { case album, lyrics, queue }
    @Published var playerPane: PlayerPane = .album
    @Published var followLyrics = true

    func showPlayerPane(_ pane: PlayerPane) {
        let collapse = page == .nowPlaying && !videoVisible && playerPane == pane
        if videoVisible { videoVisible = false }
        page = .nowPlaying
        playerPane = collapse ? .album : pane
    }

    @Published var page: Page = .library {
        didSet {
            visibleCache = nil; if page != .nowPlaying { videoVisible = false; playerPane = .album }
            if oldValue != page { player?.meter(page == .sound ? meter : nil) };
            if page == .statistics || page == .mixes { checkpoint() }
        }
    }
    @Published var playlistID: UUID? { didSet { visibleCache = nil } }
    @Published var selection: Set<UUID> = []
    @Published var search = "" { didSet { visibleCache = nil } }
    @Published private(set) var currentID: UUID? { didSet { refreshLyrics() } }
    // A playlist can refer to one track several times. Shuffle operates on occurrences.
    @Published private(set) var queue: [UUID] = []
    private var tokens:[UUID]=[] {
        didSet { if shuffle {order.reconcile(old:oldValue,queue:tokens)} }
    }
    private(set) var cursor:Int?
    private var occurrence:UUID? { cursor.flatMap{ tokens.indices.contains($0) ? tokens[$0] : nil } }
    @Published var isPlaying = false { didSet { if !isPlaying && clockwork.transition != nil {clockwork.cancelFade();player?.volume=Float(settings?.volume ?? 0.65)}; updateTimer() } }
    let progress = PlaybackProgress()
    var position: Double {
        get { progress.seconds }
        set { progress.seconds = newValue; updateActiveLine() }
    }
    @Published private(set) var activeLine: Int?
    @Published var duration = 0.0
    @Published var shuffle = false { didSet { resetOrder() } }
    @Published var repeatMode = 0
    @Published var importing = false
    @Published var error: String?
    @Published var notice: String?
    @Published var editing: Track?
    /// The editor opens on the lyrics.
    var editingWords = false
    func editWords(_ track: Track) { editingWords = true; editing = track }
    @Published var jobs: [ConversionJob] = []
    @Published var converting = false
    @Published var savingMetadata = false
    let lyricJobs: LyricJobs
    @Published var lyricPanel: LyricPanelRequest?
    @Published var lyricResults: [LyricsResult] = []
    @Published var searchingLyrics = false
    @Published var lyricsTarget: UUID?
    @Published var hasMoreLyrics = false
    @Published var automaticLyricsID: UUID?
    private var lyricPage = 0
    private var lyricTerm = ""
    private var lyricGeneration = UUID()
    private var searchTask:Task<Void,Never>?
    var settings: AppSettings? {
        didSet {
            volumeObserver = settings?.$volume.removeDuplicates().sink { [weak self] in self?.player?.volume = Float($0) }
            offsetObserver = settings?.$lyricOffset.removeDuplicates().sink { [weak self] in self?.updateActiveLine(offset: $0) }
        }
    }
    private var offsetObserver: AnyCancellable?
    private var terminationObserver: AnyCancellable?
    private var order = PlaybackOrder()
    private var finished = false
    private var removedCurrentIndex: Int?
    private var offsets: [UUID: Int]?
    private var editingValues = false
    private var visibleCache: [Track]?
    private var lyricText = ""
    private(set) var lyrics: [LyricLine] = []
    private let disk: LibraryDisk
    @Published private(set) var loading = false
    @Published private(set) var loadFailure: String?
    @Published private(set) var saveFailure: String?
    var ready: Bool { !loading && loadFailure == nil }
    var timerRunning: Bool { timer?.isValid == true }
    var player: SoundEngine?
    let extras: ExtrasDisk
    @Published var options: SoundOptions { didSet { soundChanged(oldValue) } }
    @Published var output = OutputDevice.current
    @Published var videoVisible = false { didSet { if videoVisible { playerPane = .album }; player?.showVideo(videoVisible) } }
    @Published var pointA: Double?
    @Published var pointB: Double?
    @Published var measurements: [UUID: Analysis]
    @Published var listening: Listening
    @Published var request: MediaRequest?
    @Published var taskName: String?
    @Published var taskProgress = 0.0
    @Published var scanStatus: String?
    var mediaJob: MediaProcess?
    var scanJob: MediaProcess?
    var singleJob: MediaProcess?
    var listeningSession = ListeningSession()
    var syncTick = 0
    let meter = BandMeter()
    var routeObserver: OutputObserver?
    var outputChange: Task<Void, Never>?
    var correction: Double {
        guard let current else { return 0 }
        return Analysis.correction(current, options: options, tracks: tracks, measurements: measurements)
    }
    @Published var studioID: UUID?
    @Published var desk = DeskOptions() {
        didSet {
            saveExtra("studio31.json",desk)
            if oldValue.privateMode != desk.privateMode {
                listeningSession = ListeningSession()
                if isPlaying { startListening() }
                if desk.privateMode { party.stop() }
            }
        }
    }
    let party = VoteRoom()
    lazy var phone = PhoneLink(folder: extras.folder)
    let clockwork = DeskClock()
    var loopsLeft: Int?
    var lastSnapshot: LibrarySnapshot?
    @Published var phonePanel = false
    private var timer: Timer?
    private var volumeObserver: AnyCancellable?
    private var worker: ConversionWorker?
    nonisolated static let extensions: Set<String> = ["flac", "m4a", "mp3", "wav", "aiff", "aif", "aac", "caf"]
    nonisolated static let videos: Set<String> = ["mov", "mp4", "m4v"]
    static let dataFolder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("CoolPlayer", isDirectory: true)

    private func index(of id: UUID) -> Int? {
        if offsets == nil {
            offsets = tracks.indices.reduce(into: [:]) { $0[tracks[$1].id] = $1 }
        }
        return offsets?[id]
    }
    func edit(_ id: UUID, change: (inout Track) -> Void) {
        guard let i = index(of: id) else { return }
        editingValues = true
        defer { editingValues = false }
        change(&tracks[i])
    }
    func track(_ id: UUID) -> Track? { index(of: id).map { tracks[$0] } }
    var current: Track? { currentID.flatMap(track) }
    private func refreshLyrics() {
        let text = current?.lyrics ?? ""
        guard text != lyricText else { updateActiveLine(); return }
        lyricText = text
        lyrics = LyricQuality.display(text)
        updateActiveLine()
    }
    private func updateActiveLine(offset: Double? = nil) {
        let line = LyricsParser.activeIndex(lyrics, at: position + (offset ?? settings?.lyricOffset ?? 0) + (current?.linkInfo.correction ?? 0))
        if activeLine != line { activeLine = line }
    }
    var visibleTracks: [Track] {
        if let visibleCache { return visibleCache }
        var result = tracks
        if let id = playlistID, let playlist = playlists.first(where: { $0.id == id }) { result = playlist.trackIDs.compactMap(track) }
        else if page == .favorites { result = result.filter(\.favorite) }
        else if page == .recent { result = result.filter { $0.lastPlayed != nil }.sorted { $0.lastPlayed! > $1.lastPlayed! } }
        if !search.isEmpty { result = SongFinder.find(search, in: result, listening, measurements) }
        visibleCache = result
        return result
    }

    override convenience init() {
        let folder = Self.dataFolder
        self.init(folder: folder, previous: folder.deletingLastPathComponent().appendingPathComponent("Soriq"))
    }
    init(folder: URL, previous: URL? = nil) {
        disk = LibraryDisk(folder: folder, previous: previous)
        let data = ExtrasDisk(folder)
        extras = data
        lyricJobs = LyricJobs(data)
        desk = data.read("studio31.json",DeskOptions())
        options = data.read("sound.json", SoundOptions())
        listening = data.read("listening.json", Listening())
        measurements = data.read("measurements.json", [:])
        super.init()
        lyricJobs.store = self
        routeObserver = OutputObserver { [weak self] in self?.detectOutput() }
        terminationObserver = NotificationCenter.default.publisher(for: NSApplication.willTerminateNotification)
            .sink { [weak self, disk] _ in
                self?.lyricJobs.shutdown(); self?.shutdownStudio(); disk.flush()
            }
        reload()
    }
    func reload(restore: Bool = false) {
        guard !loading, loadFailure != nil || (tracks.isEmpty && history.isEmpty && playlists.isEmpty) else { return }
        loading = true
        Task {
            defer { loading = false }
            do {
                let snapshot = try await disk.load(restore: restore)
                tracks = snapshot.tracks
                playlists = snapshot.playlists
                history = Array(snapshot.history.prefix(200))
                loadFailure = nil
                lyricJobs.resumeIfNeeded()
            } catch { loadFailure = error.localizedDescription }
        }
    }
    func persist(completion: ((Bool) -> Void)? = nil) {
        guard ready else { completion?(false); return }
        disk.save(LibrarySnapshot(tracks: tracks, playlists: playlists, history: history)) { [weak self] result in
            switch result {
            case .success: self?.saveFailure = nil; completion?(true)
            case .failure(let error): self?.saveFailure = error.localizedDescription; completion?(false)
            }
        }
    }
    func record(_ title: String, _ detail: String) {
        addActivity(Activity(title: title, detail: detail))
        persist()
    }
    private func addActivity(_ activity: Activity) {
        history.insert(activity, at: 0)
        if history.count > 200 { history.removeLast(history.count - 200) }
    }
    private func updateTimer() {
        guard isPlaying else { timer?.invalidate(); timer = nil; return }
        guard timer == nil else { return }
        timer = Timer.scheduledTimer(withTimeInterval: 0.1, repeats: true) { [weak self] timer in
            guard let self else { timer.invalidate(); return }
            Task { @MainActor in
                if self.isPlaying, let player = self.player { self.position = player.currentTime; self.tick(player) }
            }
        }
        timer?.tolerance = 0.015
    }
    func chooseFiles() {
        guard ready else { return }
        let panel = NSOpenPanel(); panel.canChooseDirectories = true; panel.canChooseFiles = true; panel.allowsMultipleSelection = true
        panel.message = "음원·동영상 파일이나 음악 폴더를 추가하세요. 원본 파일은 이동하지 않습니다."
        if panel.runModal() == .OK { importURLs(panel.urls) }
    }
    func importURLs(_ urls: [URL], automatic:Bool=false) {
        let excluded = automatic ? desk.exclusions.map{$0.standardizedFileURL.path+"/"} : []
        guard ready else { return }
        guard !importing else { notice = "현재 파일을 추가하는 중입니다. 완료 후 다시 추가하세요."; return }
        importing = true
        let existing = tracks.filter { !$0.isClip }.map(\.url), folder = disk.folder
        Task {
            let added = await Task.detached(priority: .userInitiated) { () -> [Track] in
                var candidates: [URL] = []
                for url in urls {
                    var directory: ObjCBool = false
                    if FileManager.default.fileExists(atPath: url.path, isDirectory: &directory), directory.boolValue {
                        let items = FileManager.default.enumerator(at: url, includingPropertiesForKeys: [.isRegularFileKey], options: [.skipsHiddenFiles, .skipsPackageDescendants])
                        while let file = items?.nextObject() as? URL { if Self.extensions.contains(file.pathExtension.lowercased()), !excluded.contains(where:{file.standardizedFileURL.path.hasPrefix($0)}) { candidates.append(file) } }
                    } else if Self.extensions.union(Self.videos).contains(url.pathExtension.lowercased()) {
                        candidates.append(url)
                    }
                }
                var seen = Set(existing.map { $0.standardizedFileURL.resolvingSymlinksInPath().path })
                return candidates.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }.compactMap { url in
                    guard url.isFileURL, (try? url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true,
                          seen.insert(url.standardizedFileURL.resolvingSymlinksInPath().path).inserted else { return nil }
                    let result = Self.inspect(
                        (try? url.resourceValues(forKeys: [.isSymbolicLinkKey]).isSymbolicLink) == true
                            ? url.resolvingSymlinksInPath() : url, folder: folder)
                    return Self.videos.contains(url.pathExtension.lowercased())
                        && (result.codec.isEmpty || result.duration <= 0) ? nil : result
                }
            }.value
            importing = false
            if !added.isEmpty {
                tracks.append(contentsOf: added); persist(); lyricJobs.auto(added)
                let videoItems = added.filter { $0.video == true }
                if !videoItems.isEmpty && request == nil && editing == nil {
                    request = MediaRequest(kind: .match, tracks: videoItems)
                }
            }
            if automatic && added.isEmpty { return }
            notice = added.isEmpty ? "새로 추가할 음원이 없습니다. 지원 형식과 중복 여부를 확인하세요." : "\(added.count)곡을 라이브러리에 추가했습니다."
        }
    }
    nonisolated static func inspect(_ url: URL, folder: URL) -> Track {
        var track = Track(url: url, title: url.deletingPathExtension().lastPathComponent)
        if let data = try? runTool("ffprobe", ["-v", "error", "-show_format", "-show_streams", "-of", "json", url.path]), let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            let format = json["format"] as? [String: Any] ?? [:]
            let streams = json["streams"] as? [[String: Any]] ?? []
            let audio = streams.first { $0["codec_type"] as? String == "audio" } ?? [:]
            let tags = ((format["tags"] as? [String: String] ?? [:]).merging(audio["tags"] as? [String: String] ?? [:]) { first, _ in first }).reduce(into: [String: String]()) { $0[$1.key.lowercased()] = $1.value }
            track.title = tags["title"] ?? track.title; track.artist = tags["artist"] ?? ""; track.album = tags["album"] ?? ""
            if let value = Double(format["duration"] as? String ?? ""), value.isFinite, value >= 0 { track.duration = value }
            track.sampleRate = Int(audio["sample_rate"] as? String ?? "0") ?? 0
            track.bitDepth = Int(audio["bits_per_raw_sample"] as? String ?? "0") ?? (audio["bits_per_sample"] as? Int ?? 0)
            track.channels = audio["channels"] as? Int ?? 0; track.codec = audio["codec_name"] as? String ?? ""
            let recording = LyricLookup.recording(tags)
            if !recording.isEmpty { track.linkInfo.recording = recording }
            track.genre = tags["genre"]
            var meta=SongDetails()
            meta.year=String((tags["date"] ?? tags["year"] ?? "").prefix(4))
            meta.albumArtist=tags["album_artist"] ?? tags["albumartist"] ?? ""
            meta.disc=tags["disc"] ?? "";meta.number=tags["track"] ?? "";meta.composer=tags["composer"] ?? ""
            if meta != SongDetails(){track.details=meta}
            let pictures = streams.filter { $0["codec_type"] as? String == "video" }
            let real = pictures.contains { ($0["disposition"] as? [String: Any])?["attached_pic"] as? Int != 1 }
            if real {
                track.video = true
                if track.artist.isEmpty { track.name(track.title) }
            }
            if let picture = pictures.first(where: {
                ($0["disposition"] as? [String: Any])?["attached_pic"] as? Int == 1
            }), let stream = picture["index"] as? Int {

                let cover = folder.appendingPathComponent("\(track.id).jpg")
                if (try? runTool(
                    "ffmpeg",
                    [
                        "-v", "error", "-y", "-i", url.path, "-map", "0:\(stream)", "-an", "-frames:v", "1", "-vf",
                        "scale=800:800:force_original_aspect_ratio=decrease", cover.path,
                    ])) != nil
                {
                    track.artwork = cover
                }
            }
        }
        if track.artwork == nil {
            let base=url.deletingPathExtension()
            let covers=[base.appendingPathExtension("jpg"),base.appendingPathExtension("png")]+(track.video==true ? []:["cover.jpg","folder.jpg","cover.png","folder.png"]).map{url.deletingLastPathComponent().appendingPathComponent($0)}
            track.artwork=covers.first{FileManager.default.isReadableFile(atPath:$0.path)}
        }
        for ext in ["lrc", "txt","srt","vtt","ass"] {
            if let text = try? String(contentsOf: url.deletingPathExtension().appendingPathExtension(ext), encoding: .utf8), !text.isEmpty {
                track.lyrics = TimedText.decode(text,kind:ext)
                if !track.lyrics.isEmpty {track.linkInfo.link=url.deletingPathExtension().appendingPathExtension(ext);track.linkInfo.source="로컬 가사";break}
            }
        }
        return track
    }
    private func resetOrder() {
        order.reset(queue: shuffle ? tokens : [], current: occurrence)
    }
    func play(_ track: Track, context: [Track]? = nil, at indexInList:Int?=nil,practice:Bool=false) {
        guard start(track,practice:practice) else { return }
        if let context {
            queue = context.map(\.id).filter {index(of:$0) != nil}
            var seen=Set<UUID>()
            tokens=queue.map{seen.insert($0).inserted ? $0:UUID()}
        }
        if !queue.contains(track.id) { queue = [track.id];tokens=queue }
        if let i=indexInList,queue.indices.contains(i),queue[i]==track.id {cursor=i}
        else {cursor=queue.firstIndex(of:track.id)}
        resetOrder()
    }
    @discardableResult private func start(_ track: Track,practice:Bool=false) -> Bool {
        guard ready, index(of: track.id) != nil else { return false }
        do {
            let faded = clockwork.requested || clockwork.ramp != nil
            let next = try SoundEngine(track, volume: faded ? 0 : (settings?.volume ?? 0.65), tone: toneFor(track),practice:practice)
            next.tune(
                options, device: output,
                correction: Analysis.correction(track, options: options, tracks: tracks, measurements: measurements))
            next.onFinish = { [weak self, weak next] in
                guard let self, let next, self.player === next, self.isPlaying else { return }
                if let a = self.pointA, self.pointB != nil {
                    if let n = self.loopsLeft {
                        if n <= 1 {
                            let b = self.pointB ?? self.duration
                            self.clearLoop()
                            if b < self.duration - 0.01 { self.seek(b); _ = next.play() }
                            else { self.checkpoint(ending:true); self.isPlaying = false; self.next(automatic:true) }
                            return
                        }
                        self.loopsLeft = n - 1
                    }
                    if self.clockwork.loopStep>0,let unit=next.tempo {unit.rate=min(2,unit.rate+Float(self.clockwork.loopStep));next.movie?.rate=unit.rate}
                    self.seek(a)
                    if !next.play() { self.isPlaying = false }
                    return
                }
                self.checkpoint(ending: true)
                self.isPlaying = false; self.finished = true; self.position = self.duration
                self.next(automatic: true)
            }
            next.onRoute = { [weak self, weak next] in
                guard let self, let next, self.player === next else { return }
                self.reconnect(next)
            }
            next.onError = { [weak self, weak next] message in
                guard let self, self.player === next else { return }
                if self.videoVisible { self.videoVisible = false }
                if next?.engine.isRunning != true { self.isPlaying = false }
                self.error = message
            }
            guard next.play() else { throw ToolFailure(message: "오디오 장치를 시작하지 못했습니다.") }
            checkpoint(switched: true)
            if clockwork.requested {
                clockwork.outgoing = player; clockwork.transition = Date()
                clockwork.overlap = max(0.05,duration-position)
            } else { clockwork.cancelFade(); player?.stop() }
            player = next
            if page == .sound { next.meter(meter) }
            finished = false; removedCurrentIndex = nil
            pointA = nil; pointB = nil; loopsLeft = nil;clockwork.loopStep=0;clockwork.originalRate=nil
            currentID = track.id
            duration = next.duration; position = 0
            videoVisible = videoVisible && track.video == true
            isPlaying = true; startListening()
            analyzeIfNeeded()
            if desk.privateMode { return true }
            let date = Date()
            edit(track.id) { $0.lastPlayed = date }
            disk.markPlayed(track.id, at: date) { [weak self] result in
                if case .failure(let error) = result { self?.saveFailure = error.localizedDescription }
            }
            return true
        } catch {
            self.error = "\(track.title)\n\(error.localizedDescription)\n파일이 이동되었거나 지원되지 않는 형식인지 확인하세요."
            return false
        }
    }
    func enqueueNext(_ id: UUID) {
        guard id != currentID, track(id) != nil else { return }
        var newQueue=queue,newTokens=tokens
        let token:UUID
        if let i=queue.firstIndex(of:id) {
            token=newTokens.remove(at:i);newQueue.remove(at:i)
            if let c=cursor,i<c {cursor=c-1}
            if let c=removedCurrentIndex,i<c {removedCurrentIndex=c-1}
        } else {token=id}
        let i=min(cursor.map{$0+1} ?? removedCurrentIndex ?? 0,newQueue.count)
        newQueue.insert(id,at:i);newTokens.insert(token,at:i)
        queue=newQueue;tokens=newTokens
        if shuffle {order.playNext(token)}
    }
    func dequeue(_ id: UUID,at position:Int?=nil) {
        guard let i=position ?? queue.firstIndex(of:id),queue.indices.contains(i),queue[i]==id else{return}
        if i==cursor {removedCurrentIndex=i;cursor=nil}
        else if let c=cursor,i<c {cursor=c-1}
        else if let c=removedCurrentIndex,i<c {removedCurrentIndex=c-1}
        queue.remove(at:i);tokens.remove(at:i)
    }
    func togglePlayback() {
        guard ready else { return }
        guard let player else {
            if let id = queue.first, let first = track(id) { play(first) }
            else if let first = visibleTracks.first { play(first, context: visibleTracks) }
            return
        }
        if isPlaying { checkpoint(pausing: true); player.pause(); isPlaying = false; return }
        if finished || position >= duration { seek(0); resetOrder() }
        isPlaying = player.play()
        if isPlaying { resumeListening() }
        if !isPlaying { error = "재생을 다시 시작하지 못했습니다." }
    }
    func seek(_ time: Double) {
        guard time.isFinite else { return }
        let value = max(0, min(time, duration))
        finished = false
        if let a = pointA, let b = pointB, value < a || value >= b { pointA = nil; pointB = nil; player?.end = nil;loopsLeft=nil;resetPracticeRate() }
        player?.seek(value)
        position = value
    }
    func next(automatic: Bool = false) {
        guard !queue.isEmpty else { checkpoint(pausing: true); player?.pause(); isPlaying = false; return }
        if automatic && desk.stopAt==1 {desk.stopAt=0;checkpoint(pausing:true);player?.pause();isPlaying=false;return}
        if automatic && repeatMode == 2 && removedCurrentIndex == nil {
            seek(0)
            isPlaying = player?.play() ?? false
            if isPlaying { startListening() }
            return
        }
        if automatic && settings?.autoAdvance == false {
            checkpoint(pausing: true); player?.pause(); isPlaying = false; return
        }
        let i=cursor.map{$0+1} ?? removedCurrentIndex ?? 0
        var plan=order
        let position:Int? = shuffle ? plan.next(queue:tokens,current:occurrence,repeatAll:repeatMode==1).flatMap{tokens.firstIndex(of:$0)} : (i<queue.count ? i : (repeatMode==1 ? 0:nil))
        guard let position,let item=track(queue[position]) else{
            checkpoint(pausing:true);player?.pause();isPlaying=false;return
        }
        if automatic && desk.stopAt==2 && (current?.album.isEmpty != false || item.albumKey != current?.albumKey || position==0) {
            desk.stopAt=0;checkpoint(pausing:true);player?.pause();isPlaying=false;return
        }
        if start(item){cursor=position;order=plan}
        else if automatic && desk.skipBroken {
            var candidate=position
            for _ in 1..<queue.count {
                if shuffle {
                    guard let token=plan.next(queue:tokens,current:tokens[candidate],repeatAll:repeatMode==1),let i=tokens.firstIndex(of:token) else{break}
                    candidate=i
                }else{
                    candidate+=1
                    if candidate==queue.count && repeatMode==1 {candidate=0}
                    guard candidate<queue.count else{break}
                }
                if let next=track(queue[candidate]),start(next){error=nil;cursor=candidate;order=plan;return}
            }
        }
    }
    func previous() {
        if position>3 {seek(0);return}
        guard !queue.isEmpty else{return}
        var plan=order
        let i=cursor ?? removedCurrentIndex ?? 0
        let position:Int? = shuffle ? plan.previous(current:occurrence).flatMap{tokens.firstIndex(of:$0)} : min(queue.count-1,max(0,i-1))
        if let position,let item=track(queue[position]),start(item){cursor=position;order=plan}
    }
    func stopForRestore(){
        checkpoint(pausing:true);clockwork.cancelFade();player?.stop();player=nil;isPlaying=false
        currentID=nil;queue=[];tokens=[];cursor=nil;removedCurrentIndex=nil;duration=0;position=0
        pointA=nil;pointB=nil;loopsLeft=nil;videoVisible=false;studioID=nil
        singleJob?.cancel();scanJob?.cancel();phone.stop();party.stop()
    }
    func toggleFavorite(_ id: UUID) { edit(id) { $0.favorite.toggle() }; persist() }
    func remove(_ ids: Set<UUID>) {
        if let currentID, ids.contains(currentID) {
            checkpoint(switched: true); singleJob?.cancel(); videoVisible = false; pointA = nil; pointB = nil;
            player?.stop(); player = nil; removedCurrentIndex = nil; self.currentID = nil; isPlaying = false;
            position = 0; duration = 0
        }
        if let i = removedCurrentIndex { removedCurrentIndex = queue.prefix(i).filter { !ids.contains($0) }.count }
        for id in ids { measurements[id] = nil }
        saveExtra("measurements.json", measurements)
        tracks.removeAll { ids.contains($0.id) }
        if let c=cursor {cursor=queue.indices.contains(c) && !ids.contains(queue[c]) ? queue.prefix(c).filter{!ids.contains($0)}.count:nil}
        tokens=queue.indices.filter{!ids.contains(queue[$0])}.map{tokens[$0]}
        queue.removeAll { ids.contains($0) }
        for i in playlists.indices { playlists[i].trackIDs.removeAll { ids.contains($0) } }; selection.subtract(ids); persist()
    }
    func makePlaylist(_ name: String) { let clean = name.trimmingCharacters(in: .whitespacesAndNewlines); guard !clean.isEmpty else { return }; let list = Playlist(name: clean, trackIDs: tracks.filter { selection.contains($0.id) }.map(\.id)); playlists.append(list); persist() }
    func addToPlaylist(_ ids: Set<UUID>, _ playlist: UUID, duplicates:Bool=false) {
        guard let i = playlists.firstIndex(where: { $0.id == playlist }) else { return }
        let existing = Set(playlists[i].trackIDs)
        playlists[i].trackIDs += tracks.filter { ids.contains($0.id) && (duplicates || !existing.contains($0.id)) }.map(\.id)
        persist()
    }
    func updateTrack(_ value: Track, activity: Activity? = nil, completion: ((Bool) -> Void)? = nil) {
        guard index(of: value.id) != nil else { completion?(false); return }
        if let previous = track(value.id), previous.lyrics != value.lyrics {
            do { try lyricJobs.archive(previous) } catch { notice=error.localizedDescription;completion?(false);return }
        }
        let changedLyrics = track(value.id)?.lyrics != value.lyrics
        applyMetadata(value)
        if let activity { addActivity(activity) }
        persist { ok in
            if ok && changedLyrics {self.lyricJobs.resolve(value.id,saved:true)}
            completion?(ok)
        }
    }
    private func applyMetadata(_ value: Track) {
        edit(value.id) {
            $0.title = value.title; $0.artist = value.artist; $0.album = value.album
            $0.artwork = value.artwork
            if $0.lyrics != value.lyrics {
                $0.manualLyric(value.lyrics, link:value.linkInfo.link != $0.linkInfo.link ? value.linkInfo.link : nil)
                if value.linkInfo.source.contains(":") {
                    $0.linkInfo.artist=value.linkInfo.artist;$0.linkInfo.title=value.linkInfo.title;$0.linkInfo.source=value.linkInfo.source
                }
            }
        }
    }
    func saveSourceMetadata(_ track: Track, completion: ((String) -> Void)? = nil) {
        guard !savingMetadata, !converting, let before = self.track(track.id) else { return }
        guard
            before.canRewrite && track.canRewrite && before.url == track.url
                && !tracks.contains(where: { $0.isClip && $0.url == track.url })
        else { completion?("영상 또는 구간이 연결된 파일은 보관함에만 저장하세요."); return }
        savingMetadata = true
        notice = nil
        Task {
            let result = await Task.detached { () -> Result<Void, Error> in
                let temporary = track.url.deletingLastPathComponent().appendingPathComponent(".soriq-\(UUID()).\(track.url.pathExtension)")
                defer { try? FileManager.default.removeItem(at: temporary) }
                do {
                    let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey, .isSymbolicLinkKey]
                    var sourceURL = track.url
                    sourceURL.removeAllCachedResourceValues()
                    let original = try sourceURL.resourceValues(forKeys: keys)
                    guard original.isSymbolicLink != true else { throw ToolFailure(message: "바로가기 대신 원본 파일에서 태그를 저장해 주세요.") }
                    var args = ["-v", "error", "-xerror", "-i", track.url.path]
                    if let artwork = track.artwork { args += ["-i", artwork.path, "-map", "0:a", "-map", "1:v:0", "-c:a", "copy", "-c:v", "mjpeg", "-disposition:v", "attached_pic"] }
                    else { args += ["-map", "0", "-c", "copy"] }
                    args += ["-metadata", "title=\(track.title)", "-metadata", "artist=\(track.artist)", "-metadata", "album=\(track.album)", temporary.path]
                    _ = try runTool("ffmpeg", args)
                    let backup = unusedOutput(in: track.url.deletingLastPathComponent(), name: track.url.lastPathComponent + ".backup", ext: track.url.pathExtension)
                    try FileManager.default.copyItem(at: track.url, to: backup)
                    var refreshed = track.url
                    refreshed.removeAllCachedResourceValues()
                    let latest = try refreshed.resourceValues(forKeys: keys)
                    guard latest.contentModificationDate == original.contentModificationDate,
                          latest.fileSize == original.fileSize, latest.isSymbolicLink != true else {
                        throw ToolFailure(message: "저장 중 원본 파일이 변경되어 교체를 중단했습니다.")
                    }
                    _ = try FileManager.default.replaceItemAt(track.url, withItemAt: temporary)
                    return .success(())
                } catch { return .failure(error) }
            }.value
            savingMetadata = false
            switch result {
            case .success:
                guard let now = self.track(track.id) else { notice = "원본 태그와 백업을 저장했습니다."; return }
                var merged = track
                if now.lyrics != before.lyrics { merged.lyrics = now.lyrics }
                if now.title != before.title { merged.title = now.title }
                if now.artist != before.artist { merged.artist = now.artist }
                if now.album != before.album { merged.album = now.album }
                if now.artwork != before.artwork { merged.artwork = now.artwork }
                updateTrack(merged, activity: Activity(title: "음원 정보 저장", detail: "\(track.title) · 원본 백업 생성")) { ok in
                    let message = ok ? "음원 정보를 저장했습니다. 원본 폴더에 백업을 남겼습니다." : "원본과 백업을 저장했지만 보관함 저장에 실패했습니다."
                    self.notice = message
                    completion?(message)
                }
            case .failure(let error):
                if let completion { completion(error.localizedDescription) }
                else { self.error = error.localizedDescription }
            }
        }
    }
    func searchLyrics(_ track: Track, _ typed: String) {
        guard automaticLyricsID == nil else { return }
        searchTask?.cancel()
        lyricTerm = LyricsService.clean(typed)
        lyricGeneration = UUID(); lyricsTarget = track.id; lyricResults = []; lyricPage = 0
        searchingLyrics = false; hasMoreLyrics = !lyricTerm.isEmpty; notice = nil
        loadMoreLyrics()
    }
    func loadMoreLyrics() {
        guard !searchingLyrics, hasMoreLyrics else { return }
        searchingLyrics = true
        let generation = lyricGeneration, term = lyricTerm, page = lyricPage
        guard let song = lyricsTarget.flatMap(track) else { searchingLyrics = false; hasMoreLyrics = false; return }
        searchTask=Task {
            let batch = await LyricLookup.find(term, song, page: page)
            guard generation == lyricGeneration else { return }
            let known = Set(lyricResults.map(\.identity))
            let added = batch.results.filter { !known.contains($0.identity) }
            lyricResults.append(contentsOf: added)
            lyricPage += 1; searchingLyrics = false
            hasMoreLyrics = batch.more && page < 100
            notice = !lyricResults.isEmpty ? nil : batch.failures.isEmpty
                ? "맞는 가사가 없습니다. 곡명만 넣거나 철자를 바꿔 보세요." : "가사를 찾는 곳에 연결하지 못했습니다. 잠시 뒤 다시 검색하세요."
        }
    }
    func automaticLyrics(_ track: Track, applied: ((String) -> Void)? = nil, review: ((LyricProposal) -> Void)? = nil) {
        guard automaticLyricsID == nil, let initial = self.track(track.id) else { return }
        searchTask?.cancel()
        automaticLyricsID = track.id; lyricGeneration = UUID(); searchingLyrics = false
        lyricResults = []; hasMoreLyrics = false
        lyricsTarget = track.id; notice = "곡 정보로 가사를 찾고 있습니다…"
        Task {
            defer { automaticLyricsID = nil }
            do {
                let proposal = try await lyricJobs.single(initial)
                guard let current=self.track(track.id), proposal.matches(current) else {notice="곡 정보가 바뀌어 기존 가사를 유지했습니다.";return}
                if !initial.needsWords || initial.lyricProtected || initial.linkInfo.wrong || proposal.hit.review || track.lyrics != initial.lyrics {
                    notice="가사를 비교한 후 선택하세요."
                    if let review {review(proposal)}
                    else {lyricPanel=LyricPanelRequest(song:initial.id,proposal:proposal)}
                } else {
                    try await lyricJobs.accept(proposal,manual:false,sidecar:true)
                    applied?(proposal.hit.text)
                    notice="가사를 적용했습니다."
                }
            } catch {notice=error.localizedDescription}
        }
    }
    func addConversion(_ items: [Track]) {
        guard !converting else { notice = "변환 완료 후 대기열을 변경할 수 있습니다."; return }
        var known = Set(jobs.map { $0.track.id })
        jobs += items.filter { known.insert($0.id).inserted }.map { ConversionJob(track: $0) }
        page = .convert
        playlistID = nil
    }
    func convert() {
        guard !converting, !savingMetadata, !jobs.isEmpty else { return }
        let preset = settings?.preset ?? .original; let folder = settings?.outputFolder ?? ""; let autoImport = settings?.importConverted ?? true
        for i in jobs.indices {
            if let latest = track(jobs[i].track.id) { jobs[i].track = latest }
        }
        let targets = jobs; let runner = ConversionWorker(); worker = runner; converting = true
        for i in jobs.indices { jobs[i].progress = 0; jobs[i].status = "대기"; jobs[i].error = nil; jobs[i].output = nil; jobs[i].converted = nil }
        Task {
            for job in targets {
                if runner.isCancelled { break }
                if let i = jobs.firstIndex(where: { $0.id == job.id }) { jobs[i].status = "변환 중" }
                let result = await Task.detached(priority: .userInitiated) {
                    runner.convert(job.track, preset: preset, folder: folder) { progress in
                        Task { @MainActor in
                            if self.worker === runner, let i = self.jobs.firstIndex(where: { $0.id == job.id }), self.jobs[i].status == "변환 중" {
                                self.jobs[i].progress = max(progress, self.jobs[i].progress)
                            }
                        }
                    }
                }.value
                guard let i = jobs.firstIndex(where: { $0.id == job.id }) else { continue }
                switch result {
                case .success(let output):
                    let converted = await Task.detached { Self.convertedTrack(job.track, output: output, preset: preset) }.value
                    jobs[i].converted = converted
                    jobs[i].status = "완료"; jobs[i].progress = 1; jobs[i].output = output
                    if autoImport && !tracks.contains(where: { $0.url.standardizedFileURL == output.standardizedFileURL }) {
                        tracks.append(converted); lyricJobs.auto([converted])
                    }
                    record("ALAC 변환 완료", output.lastPathComponent)
                case .failure(let error): jobs[i].status = runner.isCancelled ? "취소됨" : "실패"; jobs[i].error = error.localizedDescription; record(jobs[i].status, "\(job.track.title) · \(error.localizedDescription)")
                }
            }
            for i in jobs.indices where jobs[i].status == "대기" { jobs[i].status = "취소됨" }
            converting = false; worker = nil
        }
    }
    nonisolated static func convertedTrack(_ source: Track, output: URL, preset: AudioPreset) -> Track {
        var result = source
        result.id = UUID()
        if result.lyricInfo != nil { result.linkInfo.batch = ""; result.linkInfo.link = nil }
        result.offset = nil; result.video = nil
        result.url = output
        result.codec = "alac"
        result.added = Date()
        result.lastPlayed = nil
        if preset != .original {
            result.bitDepth = preset == .cd ? 16 : 24
            result.sampleRate = Int(preset.arguments.last ?? "") ?? source.sampleRate
        }
        let args = ["-v", "error", "-select_streams", "a:0", "-show_streams", "-of", "json", output.path]
        if let data = try? runTool("ffprobe", args),
           let info = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let audio = (info["streams"] as? [[String: Any]])?.first {
            result.bitDepth = Int(audio["bits_per_raw_sample"] as? String ?? "") ?? result.bitDepth
            result.sampleRate = Int(audio["sample_rate"] as? String ?? "") ?? result.sampleRate
            result.channels = audio["channels"] as? Int ?? result.channels
            if let duration = Double(audio["duration"] as? String ?? ""), duration.isFinite, duration > 0 { result.duration = duration }
        }
        return result
    }
    func cancelConversion() { worker?.cancel() }
}

final class ConversionWorker: @unchecked Sendable {
    private let lock = NSLock(); private var cancelled = false; private var process: Process?
    var isCancelled: Bool { lock.lock(); defer { lock.unlock() }; return cancelled }
    func cancel() { lock.lock(); cancelled = true; let active = process; lock.unlock(); if active?.isRunning == true { active?.terminate() } }
    func convert(_ track: Track, preset: AudioPreset, folder: String, progress: @escaping (Double) -> Void) -> Result<URL, Error> {
        let directory = folder.isEmpty ? track.url.deletingLastPathComponent() : URL(fileURLWithPath: folder)
        let destination = unusedOutput(in: directory, name: track.url.deletingPathExtension().lastPathComponent + "_ALAC", ext: "m4a")
        let temporary = directory.appendingPathComponent(".soriq-\(UUID()).m4a")
        let log = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID()).log")
        defer { try? FileManager.default.removeItem(at: temporary); try? FileManager.default.removeItem(at: log); lock.lock(); process = nil; lock.unlock() }
        do {
            guard preset != .original || track.bitDepth <= 24 else { throw ToolFailure(message: "ALAC은 최대 24-bit를 지원합니다. 24-bit 출력 규격을 선택해주세요.") }
            let task = Process(); task.executableURL = toolURL("ffmpeg")
            var args = ["-v", "error", "-xerror", "-nostdin", "-nostats"]
            if track.isClip { args += ["-ss", String(track.begin), "-t", String(track.duration)] }
            args += ["-i", track.url.path]
            if let cover = track.artwork { args += ["-i", cover.path, "-map", "0:a:0", "-map", "1:v:0"] }
            else if track.video == true || track.isClip {
                args += ["-map", "0:a:0"]
            }
            else { args += ["-map", "0:a:0", "-map", "0:v?"] }
            if track.video == true || track.isClip { args += ["-map_chapters", "-1"] }
            args += ["-c:a", "alac", "-c:v", "mjpeg", "-disposition:v", "attached_pic"] + preset.arguments
            args += ["-metadata", "title=\(track.title)", "-metadata", "artist=\(track.artist)", "-metadata", "album=\(track.album)", "-progress", "pipe:1", temporary.path]
            task.arguments = args; let pipe = Pipe(); task.standardOutput = pipe
            FileManager.default.createFile(atPath: log.path, contents: nil); let errors = try FileHandle(forWritingTo: log); task.standardError = errors; defer { try? errors.close() }
            lock.lock()
            if cancelled { lock.unlock(); throw ToolFailure(message: "사용자가 변환을 취소했습니다.") }
            process = task
            do { try task.run(); lock.unlock() } catch { lock.unlock(); throw error }
            var buffer = ""
            while true {
                let data = pipe.fileHandleForReading.availableData; if data.isEmpty { break }
                buffer += String(decoding: data, as: UTF8.self)
                while let newline = buffer.firstIndex(of: "\n") {
                    let line = String(buffer[..<newline]); buffer.removeSubrange(...newline)
                    if line.hasPrefix("out_time_us="), let value = Double(line.dropFirst(12)), track.duration > 0 { progress(max(0, min(0.99, value / 1_000_000 / track.duration))) }
                }
            }
            task.waitUntilExit()
            if isCancelled { throw ToolFailure(message: "사용자가 변환을 취소했습니다.") }
            guard task.terminationStatus == 0 else { throw ToolFailure(message: String((try? String(contentsOf: log, encoding: .utf8))?.suffix(1800) ?? "변환 실패")) }
            try FileManager.default.moveItem(at: temporary, to: destination)
            return .success(destination)
        } catch { return .failure(error) }
    }
}

// NetEase has pages. LRCLIB is requested only for the first batch, Bugs only when both know nothing.
enum LyricsService {
    struct Batch { var results: [LyricsResult]; var more: Bool; var failures: [String]; var silent = 0 }
    static func clean(_ value: String) -> String { value.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCanonicalMapping }
    static func key(_ value: String) -> String { clean(value).lowercased().filter { $0.isLetter || $0.isNumber } }
    static func artistKeys(_ value:String) -> Set<String> { Set(LyricMatch.names(value).map(key)) }
    static func matches(_ result: LyricsResult, track: Track) -> Bool {
        let t=LyricMatch.query(track)
        guard let duration=result.duration,duration>0,t.duration>0 else{return false}
        return result.instrumental != true && abs(duration-t.duration)<=2.5 &&
            LyricMatch.sameTitle(result.trackName,t.title,t.artist) &&
            LyricMatch.edition(t.title,t.album)==LyricMatch.edition(result.trackName,result.albumName ?? "") &&
            (LyricMatch.sameArtist(result.artistName,t.artist) || LyricMatch.sameArtist(result.artistName,t.info.alias))
    }
    static func search(title: String, artist: String, page: Int, relaxed:Bool=false) async -> Batch {
        async let international = lrclib(title: clean(title), artist: clean(artist), enabled: page == 0)
        async let catalogue = netease(title: clean(title), artist: clean(artist), page: page)
        let b = await international, c = await catalogue
        var seen = Set<String>()
        let results = (b.results + c.results).filter { (!$0.text.isEmpty || $0.source == "NetEase") && (relaxed || LyricMatch.contains($0,title:title,artist:artist)) && seen.insert($0.identity).inserted }
        return Batch(results: results, more: c.more, failures: Array(Set(b.failures + c.failures)), silent: b.failures.count + c.failures.count)
    }
    static func request(_ request: URLRequest) async throws -> Data {
        try await LyricNetwork.request(request)
    }
    static func lrclib(title: String, artist: String, enabled: Bool) async -> Batch {
        guard enabled else { return Batch(results: [], more: false, failures: []) }
        var queries: [[URLQueryItem]] = []
        if !title.isEmpty && !artist.isEmpty { queries.append([.init(name: "track_name", value: title), .init(name: "artist_name", value: artist)]) }
        queries.append([.init(name: "q", value: title.isEmpty ? artist : title)])
        var results: [LyricsResult] = []; var succeeded = false
        for query in queries {
            do {
                var url = URLComponents(string: "https://lrclib.net/api/search")!; url.queryItems = query
                var req = URLRequest(url: url.url!); req.timeoutInterval = 15
                req.setValue("CoolPlayer/3.2.0", forHTTPHeaderField: "User-Agent")
                let data = try await request(req)
                results += try JSONDecoder().decode([LyricsResult].self, from: data); succeeded = true
            } catch { }
        }
        return Batch(results: results, more: false, failures: succeeded ? [] : [LyricOrigin.failure])
    }
    static func netease(title: String, artist: String, page: Int) async -> Batch {
        do {
            let limit = 20
            var url = URLComponents(string: "https://music.163.com/api/cloudsearch/pc")!
            url.queryItems = [.init(name: "s", value: [title, artist].filter { !$0.isEmpty }.joined(separator: " ")), .init(name: "type", value: "1"), .init(name: "limit", value: String(limit)), .init(name: "offset", value: String(page * limit))]
            var req = URLRequest(url: url.url!); req.timeoutInterval = 12
            req.setValue("https://music.163.com/", forHTTPHeaderField: "Referer")
            let data = try await request(req)
            guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any], (json["code"] as? Int) == 200 else { throw ToolFailure(message: "검색 서비스 응답 오류") }
            let body = json["result"] as? [String: Any] ?? [:]
            let songs = body["songs"] as? [[String: Any]] ?? []
            let items: [LyricsResult] = songs.compactMap { song in
                guard let id = song["id"] as? Int, let name = song["name"] as? String else { return nil }
                let artists = (song["ar"] ?? song["artists"]) as? [[String: Any]] ?? []
                let album = (song["al"] ?? song["album"]) as? [String: Any]
                let duration = (song["dt"] ?? song["duration"]) as? Double
                return LyricsResult(id: id, trackName: name, artistName: artists.compactMap { $0["name"] as? String }.joined(separator: ", "), albumName: album?["name"] as? String, duration: duration.map { $0 / 1000 }, syncedLyrics: nil, plainLyrics: nil, source: "NetEase")
            }
            return Batch(results: items, more: !songs.isEmpty && (page + 1) * limit < (body["songCount"] as? Int ?? 0), failures: [])
        } catch { return Batch(results: [], more: false, failures: [LyricOrigin.failure]) }
    }
    static func resolve(_ result: LyricsResult) async throws -> String {
        if result.source == LyricOrigin.bugs { return try await bugsLyrics(id: result.id) }
        if result.source != "NetEase" { return result.text }
        var url = URLComponents(string: "https://music.163.com/api/song/lyric")!
        url.queryItems = [.init(name: "id", value: String(result.id)), .init(name: "lv", value: "-1"), .init(name: "kv", value: "-1"), .init(name: "tv", value: "-1")]
        var req = URLRequest(url: url.url!); req.timeoutInterval = 12
        let data = try await request(req)
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any], (json["code"] as? Int) == 200 else { throw ToolFailure(message: "가사를 불러오지 못했습니다.") }
        return (json["lrc"] as? [String: Any])?["lyric"] as? String ?? ""
    }
    static func htmlText(_ text: String) -> String {
        var result = text.replacingOccurrences(of: "<br\\s*/?>", with: "\n", options: .regularExpression)
            .replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
        for entity in captures("&#(x[0-9a-f]+|[0-9]+);", in: result) {
            let hex = entity[1].lowercased().hasPrefix("x")
            if let number = UInt32(hex ? String(entity[1].dropFirst()) : entity[1], radix: hex ? 16 : 10), let scalar = UnicodeScalar(number) {
                result = result.replacingOccurrences(of: entity[0], with: String(scalar))
            }
        }
        for (encoded, decoded) in [("&quot;", "\""), ("&#39;", "'"), ("&apos;", "'"), ("&nbsp;", " "), ("&lt;", "<"), ("&gt;", ">"), ("&amp;", "&")] { result = result.replacingOccurrences(of: encoded, with: decoded) }
        return clean(result)
    }
    /// It often turns apps away. The caller goes on without it then.
    static func bugs(title: String, artist: String) async throws -> [LyricsResult] {
        var url = URLComponents(string: "https://\(LyricGate.bugs)/search/track")!
        url.queryItems = [.init(name: "q", value: [title, artist].filter { !$0.isEmpty }.joined(separator: " ")), .init(name: "target", value: "ARTIST_TRACK_ALBUM"), .init(name: "page", value: "1")]
        let page = String(decoding: try await request(URLRequest(url: url.url!, timeoutInterval: 12)), as: UTF8.self)
        return captures(#"<tr\b[^>]*trackId="([0-9]+)"[^>]*>(.*?)</tr>"#, in: page).compactMap { row in
            guard let id = Int(row[1]), let name = captures(#"track_title="([^"]*)""#, in: row[2]).first?[1], let artist = captures(#"artist_disp_nm="([^"]*)""#, in: row[2]).first?[1] else { return nil }
            let album = captures(#"class="album"[^>]*title="([^"]*)""#, in: row[2]).first?[1]
            return LyricsResult(id: id, trackName: htmlText(name), artistName: htmlText(artist), albumName: album.map(htmlText), duration: nil, syncedLyrics: nil, plainLyrics: nil, source: LyricOrigin.bugs)
        }
    }
    /// The search page has no lengths, the page of the song does.
    static func timed(_ r: LyricsResult) async throws -> LyricsResult {
        let page = String(decoding: try await request(URLRequest(url: URL(string: "https://\(LyricGate.bugs)/track/\(r.id)")!, timeoutInterval: 10)), as: UTF8.self)
        guard let found = captures(#"재생 시간</th>\s*<td[^>]*>\s*(\d+):(\d+)"#, in: page).first, let m = Double(found[1]), let s = Double(found[2]) else { return r }
        return LyricsResult(id: r.id, trackName: r.trackName, artistName: r.artistName, albumName: r.albumName, duration: m * 60 + s, syncedLyrics: nil, plainLyrics: nil, source: r.source)
    }
    static func bugsLyrics(id: Int) async throws -> String {
        var lastError: Error?
        for kind in ["T", "N"] {
            do {
                var req = URLRequest(url: URL(string: "https://music.bugs.co.kr/player/lyrics/\(kind)/\(id)")!); req.timeoutInterval = 12
                let data = try await request(req)
                let json = try JSONSerialization.jsonObject(with: data) as? [String: Any]
                guard let raw = json?["lyrics"] as? String, !clean(raw).isEmpty else { continue }
                if kind == "N" { return htmlText(raw.replacingOccurrences(of: "＃", with: "\n")) }
                let rows = raw.replacingOccurrences(of: "＃", with: "\n").replacingOccurrences(of: #"#(?=\s*[0-9]+(?:\.[0-9]+)?\|)"#, with:"\n", options:.regularExpression).components(separatedBy:.newlines)
                let timed: [String] = rows.compactMap { row in
                    let pair = row.split(separator: "|", maxSplits: 1, omittingEmptySubsequences: false)
                    guard pair.count == 2, let seconds = Double(pair[0].trimmingCharacters(in:.whitespaces)), seconds.isFinite, seconds >= 0, seconds < 86400 else { return nil }
                    return "["+Chapters.time(seconds)+"]" + htmlText(String(pair[1]))
                }
                if !timed.isEmpty { return timed.joined(separator: "\n") }
                if !LyricsParser.parse(raw).isEmpty {return raw}
            } catch { lastError = error }
        }
        if let lastError { throw lastError }
        return ""
    }
    static func captures(_ pattern: String, in text: String) -> [[String]] {
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive, .dotMatchesLineSeparators]) else { return [] }
        return regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).map { match in
            (0..<match.numberOfRanges).map { index in Range(match.range(at: index), in: text).map { String(text[$0]) } ?? "" }
        }
    }
}
