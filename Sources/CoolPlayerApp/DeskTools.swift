import AVFoundation
import CoreAudio
import SwiftUI

struct StudioTone: Codable, Equatable {
  static let hz = [
    20, 25, 31, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600,
    2000, 2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500, 16000, 20000,
  ]
  var left = Array(repeating: 0.0, count: 31), right = Array(repeating: 0.0, count: 31)
  var mono = false, swap = false, phase = false, compression = false, protect = true
  var solo = 0
  var width = 1.0, feed = 0.0, rate = 1.0, pitch = 0.0
  var filters: String {
    var f = ["aformat=sample_rates=48000:channel_layouts=stereo"]
    for (ch, bands) in [("FL", left), ("FR", right)] {
      for (hz, g) in zip(Self.hz, bands) where abs(g) > 0.01 {
        f.append("equalizer=f=\(hz):width_type=q:width=4.3:g=\(g):channels=\(ch)")
      }
    }
    let w = mono ? 0 : width * (1 - feed)
    let a = (1 + w) / 2
    let b = (1 - w) / 2
    let l = swap ? 1 : 0
    let r = 1 - l
    f.append("pan=stereo|c0=\(a)*c\(l)+\(b)*c\(r)|c1=\(b)*c\(l)+\(a)*c\(r)")
    if solo > 0 {
      let c = solo - 1
      f.append("pan=stereo|c0=c\(c)|c1=c\(c)")
    }
    if phase { f.append("pan=stereo|c0=c0|c1=-1*c1") }
    if compression { f.append("acompressor=threshold=0.125:ratio=3:attack=10:release=200") }
    if pitch != 0 || rate != 1 {
      let ratio = pow(2, pitch / 12)
      f += [
        "asetrate=\(Int(48000*ratio))", "aresample=48000", "atempo=\(sqrt(rate/ratio))",
        "atempo=\(sqrt(rate/ratio))",
      ]
    }
    if protect { f.append("alimiter=limit=0.95:level=0:latency=1") }
    return f.joined(separator: ",")
  }
}
extension MusicStore {
  func toneKeys(_ t: Track) -> [String] {
    [
      "곡 · " + t.id.uuidString, "장르 · " + (t.genre ?? "미분류"), "장치 · " + output.id,
      "시간 · \(Calendar.current.component(.hour,from:Date())/3*3)시", "전체",
    ]
  }
  func toneFor(_ t: Track) -> StudioTone? {
    guard !desk.bypass else { return nil }
    let hour = Calendar.current.component(.hour, from: Date())
    let keys = toneKeys(t)
    let timed = desk.timedProfiles.last {
      $0.device == output.id && $0.from <= hour && hour < $0.to
    }
    return desk.profiles[keys[0]] ?? desk.profiles[keys[1]] ?? timed?.tone
      ?? keys.dropFirst(2).compactMap { desk.profiles[$0] }.first
  }
  func makeBackup(_ folder: URL, automatic: Bool = false) {
    let pack = DeskBackup(
      snapshot: snapshot31, sound: options, history: listening, profiles: desk.profiles,
      searches: desk.searches, rules: desk.rules, timedProfiles: desk.timedProfiles)
    Task {
      do {
        let url = try await Task.detached { try pack.write(folder) }.value
        if automatic {
          desk.lastBackup = Date()
        } else {
          NSWorkspace.shared.activateFileViewerSelecting([url])
        }
      } catch { self.error = error.localizedDescription }
    }
  }
  func recover(_ b: DeskBackup) {
    guard ready, !importing, !converting, !savingMetadata, taskName == nil else {
      error = "보관함 작업 종료 후 다시 시도하세요."
      return
    }
    if lyricJobs.pending>0 || lyricJobs.running {lyricJobs.cancel()}
    stopForRestore()
    measurements = [:]
    saveExtra("measurements.json", measurements)
    lastSnapshot = snapshot31
    tracks = b.snapshot.tracks
    playlists = b.snapshot.playlists
    history = b.snapshot.history
    options = b.sound
    listening = b.history
    saveExtra("listening.json", listening)
    desk.rules = b.rules
    desk.timedProfiles = b.timedProfiles
    desk.profiles = b.profiles
    desk.searches = b.searches
    selection = []
    playlistID = nil
    persist()
  }
}
struct DeskBackup: Codable {
  let snapshot: LibrarySnapshot, sound: SoundOptions, history: Listening,
    profiles: [String: StudioTone], searches: [String]
  var rules: [SavedRule] = [], timedProfiles: [TimedProfile] = []
  func write(_ folder: URL) throws -> URL {
    let target = unusedOutput(
      in: folder, name: "CoolPlayer-\(Int(Date().timeIntervalSince1970))", ext: "zip")
    let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(
      at: dir, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
    defer { try? FileManager.default.removeItem(at: dir) }
    let json = dir.appendingPathComponent("StudioBackup.json")
    try JSONEncoder().encode(self).write(to: json)
    let zip = dir.appendingPathComponent("backup.zip")
    _ = try DeskProcess().run("/usr/bin/zip", ["-qj", zip.path, json.path])
    try FileManager.default.copyItem(at: zip, to: target)
    return target
  }
  static func read(_ file: URL) throws -> Self {
    let data = try DeskProcess().run("/usr/bin/unzip", ["-p", file.path, "StudioBackup.json"])
    let b = try JSONDecoder().decode(Self.self, from: data)
    _ = try LibraryDisk.valid(JSONEncoder().encode(b.snapshot))
    guard b.history.periods.count == 8,
      b.history.songs.values.allSatisfy({ $0.periods.count == 8 }),
      (Array(b.profiles.values) + b.timedProfiles.map(\.tone)).allSatisfy({ tone in
        tone.left.count == 31 && tone.right.count == 31 && (0.5...2).contains(tone.rate)
          && abs(tone.pitch) <= 12 && (0...1).contains(tone.feed) && (0...2).contains(tone.width)
          && (0...2).contains(tone.solo) && (tone.left + tone.right).allSatisfy { abs($0) <= 12 }
      }),
      b.snapshot.tracks.allSatisfy({
        $0.artwork?.isFileURL != false && $0.info.loops.allSatisfy { $0.count == 2 }
      })
    else { throw ToolFailure(message: "백업 형식을 확인하세요.") }
    return b
  }
}
final class DeskProcess: @unchecked Sendable {
  let job = MediaProcess()
  private let lock = NSLock()
  private var process: Process?
  func cancel() {
    job.cancel()
    lock.withLock { if let process, process.isRunning { process.terminate() } }
  }
  func run(_ program: String, _ arguments: [String], input: Data? = nil) throws -> Data {
    let p = Process()
    let pipe = Pipe()
    p.executableURL = URL(fileURLWithPath: program)
    p.arguments = arguments
    p.standardOutput = pipe
    p.standardInput = FileHandle.nullDevice
    var env = ProcessInfo.processInfo.environment
    env["PATH"] = toolURL("ffmpeg").deletingLastPathComponent().path + ":/usr/bin:/bin"
    env["TF_CPP_MIN_LOG_LEVEL"] = "2"
    env["OPENBLAS_NUM_THREADS"] = "1"
    p.environment = env
    let temp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(
      at: temp, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
    defer { try? FileManager.default.removeItem(at: temp) }
    let log = temp.appendingPathComponent("err")
    try Data().write(to: log)
    let h = try FileHandle(forWritingTo: log)
    defer { try? h.close() }
    p.standardError = h
    if let input {
      let path = temp.appendingPathComponent("in")
      try input.write(to: path)
      p.standardInput = try FileHandle(forReadingFrom: path)
    }
    try lock.withLock {
      if job.cancelled { throw CancellationError() }
      try p.run()
      process = p
    }
    var data = Data()
    while true {
      let part = pipe.fileHandleForReading.availableData
      if part.isEmpty { break }
      if data.count + part.count > 128 * 1024 * 1024 {
        cancel()
        throw ToolFailure(message: "결과가 128MB를 초과합니다.")
      }
      data.append(part)
    }
    p.waitUntilExit()
    if job.cancelled { throw CancellationError() }
    guard p.terminationStatus == 0 else {
      throw ToolFailure(
        message: String((try? String(contentsOf: log, encoding: .utf8))?.suffix(512) ?? "실행 오류"))
    }
    return data
  }
  static var python: String {
    if let path = UserDefaults.standard.string(forKey: "studioPython") { return path }
    if let url = Bundle.main.url(forResource: "StudioPython", withExtension: "txt"),
      let path = try? String(contentsOf: url, encoding: .utf8),
      FileManager.default.isExecutableFile(atPath: path)
    {
      return path
    }
    return "/usr/bin/python3"
  }
  func script(_ args: [String], input: Data? = nil, ai: Bool = false) throws -> Data {
    guard
      let resource = Bundle.main.url(
        forResource: ai ? "coolplayer-ai" : "desk", withExtension: "py")
    else { throw ToolFailure(message: "분석 리소스가 없습니다.") }
    let python = Self.python
    let runtime = URL(fileURLWithPath: python).deletingLastPathComponent()
      .deletingLastPathComponent().appendingPathComponent("tensorflow")
    let loader =
      "import sys,runpy;tf=sys.argv.pop(1);sys.argv.pop(0);sys.path.insert(0,tf) if sys.argv[1]=='tags' else None;runpy.run_path(sys.argv[0],run_name='__main__')"
    return try run(python, ["-I", "-c", loader, runtime.path, resource.path] + args, input: input)
  }
  func render(_ args: [String], to dest: URL) throws {
    let tmp = dest.deletingLastPathComponent().appendingPathComponent(
      ".\(UUID()).\(dest.pathExtension)")
    defer { try? FileManager.default.removeItem(at: tmp) }
    _ = try job.run(["-v", "error"] + args + [tmp.path], log: true)
    try FileManager.default.moveItem(at: tmp, to: dest)
  }
  func quality(_ t: Track) throws -> String {
    let report = try Analysis.read(t, job: job)
    let args =
      t.input + [
        "-map", "0:a:0", "-vn", "-af",
        "aformat=channel_layouts=stereo,aphasemeter=video=0,ametadata=print:key=lavfi.aphasemeter.phase:file=-,astats=metadata=0:reset=0",
        "-f", "null", "-",
      ]
    let data = try job.run(["-nostats"] + args, log: true)
    var sum = 0.0
    var n = 0
    var lines = [
      "통합 음량 \(report.lufs) LUFS · true peak \(report.peak) dB", "BPM \(report.bpm)",
      "무음 "
        + report.gaps.map { "\(Chapters.time($0.start))–\(Chapters.time($0.end))" }.joined(
          separator: ", "),
    ]
    for line in String(decoding: data, as: UTF8.self).split(separator: "\n") {
      if line.hasPrefix("lavfi.aphasemeter.phase="),
        let v = Double(line.dropFirst("lavfi.aphasemeter.phase=".count)), v.isFinite
      {
        sum += v
        n += 1
      }
      if line.contains("astats")
        && ["Peak level dB", "RMS level dB", "Peak count", "Flat factor", "Channel:", "Overall"]
          .contains(where: { line.contains($0) })
      {
        lines.append(String(line.split(separator: "]").last ?? line))
      }
    }
    if n > 0 { lines.append(String(format: "좌우 상관계수 %.3f", sum / Double(n))) }
    lines.append(report.peak >= 0 ? "포화 가능성 있음" : "0 dBTP 미만")
    return lines.joined(separator: "\n")
  }
}
@MainActor final class DeskWork: ObservableObject {
  @Published var message = ""
  @Published var running = false
  private var active: DeskProcess?
  func cancel() { active?.cancel() }
  func start<T>(
    _ title: String, _ operation: @escaping (DeskProcess) throws -> T, done: @escaping (T) -> Void
  ) {
    guard !running else { return }
    message = title
    running = true
    let task = DeskProcess()
    active = task
    Task {
      defer {
        running = false
        active = nil
      }
      do {
        let result = try await Task.detached(priority: .userInitiated) { try operation(task) }.value
        if task.job.cancelled { throw CancellationError() }
        message = "완료"
        done(result)
      } catch is CancellationError { message = "중지했습니다." } catch {
        message = error.localizedDescription
      }
    }
  }
  func attempt(_ action: () throws -> Void) {
    do { try action() } catch { message = error.localizedDescription }
  }
  func write(_ text: String, _ name: String) {
    if let u = DeskFile.save(name) {
      attempt { try text.write(to: u, atomically: true, encoding: .utf8) }
    }
  }
}
struct USBOutput: Identifiable {
  let id: AudioDeviceID, name: String
  static func devices() -> [Self] {
    func key(
      _ field: AudioObjectPropertySelector,
      _ scope: AudioObjectPropertyScope = kAudioObjectPropertyScopeGlobal
    ) -> AudioObjectPropertyAddress {
      AudioObjectPropertyAddress(
        mSelector: field, mScope: scope, mElement: kAudioObjectPropertyElementMain)
    }
    var k = key(kAudioHardwarePropertyDevices)
    var size: UInt32 = 0
    guard AudioObjectGetPropertyDataSize(1, &k, 0, nil, &size) == 0, size > 0 else { return [] }
    var ids = [AudioDeviceID](repeating: 0, count: Int(size) / 4)
    guard AudioObjectGetPropertyData(1, &k, 0, nil, &size, &ids) == 0 else { return [] }
    return ids.compactMap { id in
      var type: UInt32 = 0
      var bytes: UInt32 = 4
      var field = key(kAudioDevicePropertyTransportType)
      guard AudioObjectGetPropertyData(id, &field, 0, nil, &bytes, &type) == 0,
        type == kAudioDeviceTransportTypeUSB
      else { return nil }
      field = key(kAudioDevicePropertyStreams, kAudioObjectPropertyScopeOutput)
      guard AudioObjectGetPropertyDataSize(id, &field, 0, nil, &bytes) == 0, bytes > 0 else {
        return nil
      }
      var name: Unmanaged<CFString>?
      field = key(kAudioObjectPropertyName)
      bytes = UInt32(MemoryLayout.size(ofValue: name))
      guard AudioObjectGetPropertyData(id, &field, 0, nil, &bytes, &name) == 0, let name else {
        return nil
      }
      return Self(id: id, name: name.takeRetainedValue() as String)
    }
  }
  func player(_ t: Track, volume: Double) throws -> AVAudioEngine {
    let engine = AVAudioEngine()
    let source = AVAudioPlayerNode()
    let file = try AVAudioFile(forReading: t.url)
    var device = id
    func select(_ unit: AudioUnit?) -> Bool {
      guard let unit else { return false }
      return AudioUnitSetProperty(
        unit, kAudioOutputUnitProperty_CurrentDevice, kAudioUnitScope_Global, 0, &device, 4) == 0
    }
    let selected: Bool
    #if compiler(>=6.4)
      if #available(macOS 27, *) {
        selected = engine.outputNode.withAudioUnit { select($0) }
      } else {
        selected = select(engine.outputNode.audioUnit)
      }
    #else
      selected = select(engine.outputNode.audioUnit)
    #endif
    guard selected,
      engine.outputNode.outputFormat(forBus: 0).sampleRate == file.processingFormat.sampleRate
    else { throw ToolFailure(message: "DAC를 연결하고 Audio MIDI 설정에서 곡과 같은 샘플레이트를 선택하세요.") }
    engine.attach(source)
    #if compiler(>=6.4)
      if #available(macOS 27, *) {
        try engine.connectNode(source, to: engine.mainMixerNode, format: file.processingFormat)
      } else {
        engine.connect(source, to: engine.mainMixerNode, format: file.processingFormat)
      }
    #else
      engine.connect(source, to: engine.mainMixerNode, format: file.processingFormat)
    #endif
    source.volume = Float(volume)
    let rate = file.processingFormat.sampleRate
    let start = AVAudioFramePosition(t.begin * rate)
    let count = min(file.length - start, AVAudioFramePosition(t.duration * rate))
    guard count > 0, count <= Int64(UInt32.max) else { throw ToolFailure(message: "구간 길이를 확인하세요.") }
    source.scheduleSegment(file, startingFrame: start, frameCount: UInt32(count), at: nil)
    try engine.start()
    #if compiler(>=6.4)
      if #available(macOS 27, *) { try source.playAudio() } else { source.play() }
    #else
      source.play()
    #endif
    return engine
  }
}
