import Combine
import Foundation
import UserNotifications

struct LyricProposal: Identifiable, Codable {
  var id: UUID, stamp: String, file: String, hit: LyricHit
  init(_ track: Track, _ hit: LyricHit, file: String? = nil) {
    id = track.id
    stamp = track.lyricStamp
    self.file = file ?? track.lyricFileStamp
    self.hit = hit
  }
  func matches(_ t: Track) -> Bool {
    id == t.id && stamp == t.lyricStamp && file == t.lyricFileStamp
  }
}
struct LyricPanelRequest: Identifiable {
  let id = UUID()
  var song: UUID?
  var proposal: LyricProposal?
  var selected = false
}
extension Track {
  mutating func manualLyric(_ raw: String, link: URL? = nil) {
    var d = info
    d.previousLyrics = lyrics
    details = d
    lyrics = raw
    linkInfo.manual = true
    linkInfo.source = link == nil ? "직접 편집" : "로컬 가사"
    linkInfo.batch = ""
    linkInfo.wrong = false
    linkInfo.link = link
  }
}
struct LyricSnapshot: Codable, Identifiable {
  var id = UUID(), date = Date()
  let track: UUID, url: URL, offset: Double?, text: String, previous: String, link: LyricInfo
  var after = "", batch = ""
  init(_ t: Track) {
    track = t.id
    url = t.url
    offset = t.offset
    text = t.lyrics
    previous = t.info.previousLyrics
    link = t.linkInfo
  }
  func restore(_ t: inout Track) {
    t.lyrics = text
    t.lyricInfo = link
    var details = t.info
    details.previousLyrics = previous
    t.details = details
  }
}
struct LyricAudit {
  var groups = [String: [UUID]](), notes = [UUID: String]()
  var fill = [UUID](), upgrade = [UUID](), check = [UUID](), available = [UUID]()
  mutating func warn(_ id: UUID, _ message: String) {
    if notes[id] == nil {
      check.append(id)
      notes[id] = message
    } else if notes[id]?.contains(message) != true {
      notes[id, default: ""] += " · " + message
    }
  }
  init(_ tracks: [Track]) {
    var seen = Set<UUID>()
    var bodies = [String: Track]()
    for t in tracks where seen.insert(t.id).inserted {
      if Task.isCancelled { break }
      let q = LyricQuality(t.lyrics, t.duration)
      groups[t.instrumental ? LyricKind.instrumental.rawValue : q.kind.rawValue, default: []]
        .append(t.id)
      let exists = FileManager.default.isReadableFile(atPath: t.url.path)
      if !exists { groups["음원 연결 끊김", default: []].append(t.id) }
      if t.linkInfo.locked { groups["잠금", default: []].append(t.id) }
      if let link = t.linkInfo.link {
        groups[
          FileManager.default.isReadableFile(atPath: link.path) ? "연결된 가사 파일" : "가사 파일 연결 끊김",
          default: []
        ].append(t.id)
      }
      if exists && !t.lyricProtected {
        available.append(t.id)
        if t.needsWords { fill.append(t.id) } else if q.upgrade { upgrade.append(t.id) }
      }
      if !q.reason.isEmpty { warn(t.id, q.reason) }
      if t.linkInfo.wrong { warn(t.id, "직접 신고") }
      if !t.linkInfo.title.isEmpty
        && LyricMatch.edition(t.title, t.album) != LyricMatch.edition(t.linkInfo.title)
      {
        warn(t.id, "버전 차이")
      }
      if !t.lyrics.isEmpty {
        let body = LyricMatch.key(LyricQuality.body(t.lyrics))
        if body.count < 20 { warn(t.id, "짧은 본문") }
        if body.count >= 100 {
          let key = LyricMatch.digest(Data(body.utf8))
          if let other = bodies[key], !LyricMatch.sameTitle(other.title, t.title, t.artist) {
            warn(t.id, "본문 중복")
            warn(other.id, "본문 중복")
          } else {
            bodies[key] = t
          }
        }
      }
    }
    if !check.isEmpty { groups["확인 필요"] = check }
  }
}
enum LyricOperation: String, Codable {
  case fill = "없는 가사 한 번에 채우기"
  case upgrade = "시간 가사로 개선"
  case check = "전체 다시 검색"
  case undo = "최근 일괄 변경 되돌리기"
}
struct LyricItem: Identifiable, Codable {
  enum State: String, Codable {
    case waiting = "대기"
    case review = "검토"
    case saved = "저장"
    case failed = "실패"
    case skipped = "제외"
    case cancelled = "취소"
  }
  let id: UUID, run: String, op: LyricOperation, stamp: String, file: String
  var state: State = .waiting, note = "", attempt = 0
}
struct LyricPrefs: Codable {
  var wifi = false, auto = false, showTime = false, paused = false, last = ""
  var alerts: Bool?
}
@MainActor
final class LyricJobs: ObservableObject {
  weak var store: MusicStore?
  let disk: ExtrasDisk
  var root: URL { disk.folder.appendingPathComponent("LyricHistory", isDirectory: true) }
  @Published var prefs: LyricPrefs {
    didSet { disk.write("lyricPrefs.json", prefs) { [weak self] error in self?.status = error } }
  }
  @Published private(set) var items = [UUID: LyricItem]()
  @Published var status = "준비됨"
  @Published var running = false
  @Published var revision = 0
  var worker: Task<Void, Never>?
  var pending: Int { items.values.filter { $0.state == .waiting }.count }
  var journal: URL { disk.folder.appendingPathComponent("lyricQueue.jsonl") }
  init(_ disk: ExtrasDisk) {
    self.disk = disk
    prefs = disk.read("lyricPrefs.json", LyricPrefs())
    _ = LyricNetwork.shared
    if let data = try? Data(contentsOf: journal) {
      for line in data.split(separator: 10) {
        if let record = try? JSONDecoder().decode(LyricItem.self, from: Data(line)) {
          items[record.id] = record
        }
      }
      if data.count > 2_000_000 {
        var reduced = Data()
        for item in items.values {
          if let bytes = try? JSONEncoder().encode(item) {
            reduced.append(bytes)
            reduced.append(10)
          }
        }
        try? reduced.write(to: journal, options: .atomic)
      }
    }
    if prefs.paused { status = "일시 정지" }
  }
  private func log(_ changes: [LyricItem]) {
    guard !changes.isEmpty else { return }
    for item in changes { items[item.id] = item }
    let path = journal
    disk.io.async { [weak self] in
      do {
        try FileManager.default.createDirectory(
          at: path.deletingLastPathComponent(), withIntermediateDirectories: true)
        if !FileManager.default.fileExists(atPath: path.path) {
          try Data().write(to: path, options: .atomic)
        }
        let handle = try FileHandle(forWritingTo: path)
        defer { try? handle.close() }
        try handle.seekToEnd()
        var bytes = Data([10])
        for change in changes {
          bytes.append(try JSONEncoder().encode(change))
          bytes.append(10)
        }
        try handle.write(contentsOf: bytes)
      } catch {
        Task { @MainActor in
          self?.pause()
          self?.status = "작업 기록 실패 · 저장 공간을 확인하세요"
        }
      }
    }
  }
  func folder(_ id: UUID) -> URL { root.appendingPathComponent(id.uuidString, isDirectory: true) }
  private func write<T: Encodable>(_ value: T, _ url: URL) throws {
    try FileManager.default.createDirectory(
      at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    try JSONEncoder().encode(value).write(to: url, options: .atomic)
  }
  func archive(_ t: Track, after: Track? = nil, batch: String = "") throws {
    var saved = LyricSnapshot(t)
    saved.after = after?.lyricStamp ?? ""
    saved.batch = batch
    try write(saved, folder(t.id).appendingPathComponent(saved.id.uuidString + ".previous"))
  }
  func versions(_ id: UUID) -> [LyricSnapshot] {
    let files =
      (try? FileManager.default.contentsOfDirectory(at: folder(id), includingPropertiesForKeys: nil))
      ?? []
    return files.filter { $0.pathExtension == "previous" }.compactMap {
      try? JSONDecoder().decode(LyricSnapshot.self, from: Data(contentsOf: $0))
    }.sorted { $0.date > $1.date }
  }
  func review(_ id: UUID) -> LyricProposal? {
    guard items[id]?.state == .review,
      let data = try? Data(contentsOf: folder(id).appendingPathComponent("review.json"))
    else { return nil }
    return try? JSONDecoder().decode(LyricProposal.self, from: data)
  }
  func resolve(_ id: UUID, saved: Bool) {
    if var item = items[id], item.state == .review {
      item.state = saved ? .saved : .skipped
      item.note = saved ? "직접 선택" : "후보 제외"
      log([item])
      try? FileManager.default.removeItem(at: folder(id).appendingPathComponent("review.json"))
    }
    revision += 1
  }
  func auto(_ tracks: [Track]) { if prefs.auto { enqueue(tracks, .fill, automatic: true) } }
  func enqueue(_ tracks: [Track], _ op: LyricOperation, automatic: Bool = false) {
    let last = prefs.last
    let run = op == .undo ? last : UUID().uuidString
    let candidates = tracks.filter {
      !$0.lyricProtected && (op != .fill || $0.needsWords)
        && (op != .undo || (!last.isEmpty && $0.linkInfo.batch == last))
    }
    if candidates.isEmpty {
      if !automatic { status = "대상 곡이 없습니다" }
      return
    }
    status = "대상 곡 확인 중…"
    let epoch = cancelID
    Task {
      let rows = await Task.detached(priority: .utility) {
        var seen = Set<UUID>()
        return candidates.filter { seen.insert($0.id).inserted }.map {
          LyricItem(id: $0.id, run: run, op: op, stamp: $0.lyricStamp, file: $0.lyricFileStamp)
        }
      }.value
      guard cancelID == epoch, !stopped else { return }
      let add = rows.filter { items[$0.id]?.state != .waiting }
      log(add)
      if add.isEmpty {
        status = "이미 대기 중입니다"
      } else if op != .undo && op != .check {
        prefs.last = run
      }
      if !prefs.paused { resumeIfNeeded() } else { status = "일시 정지 · 대기 \(pending)곡" }
    }
  }
  private var cancelID = UUID()
  func pause() {
    prefs.paused = true
    worker?.cancel()
    status = "일시 정지 · 완료한 곡은 유지됩니다"
  }
  func cancel() {
    cancelID = UUID()
    pause()
    log(
      items.values.filter { $0.state == .waiting }.map { item in
        var r = item
        r.state = .cancelled
        r.note = "사용자가 취소"
        return r
      })
    prefs.paused = false
    status = "남은 작업을 취소했습니다"
  }
  func retry() {
    guard items.values.contains(where: { $0.state == .failed }) else {
      status = "실패한 곡이 없습니다"
      return
    }
    log(
      items.values.filter { $0.state == .failed }.map { item in
        var r = item
        r.state = .waiting
        r.attempt = 0
        return r
      })
    resume()
  }
  func resume() {
    prefs.paused = false
    resumeIfNeeded()
  }
  private var stopped = false
  func shutdown() {
    stopped = true
    worker?.cancel()
    disk.flush()
  }
  func notifications(_ on: Bool) {
    if !on {
      prefs.alerts = false
      return
    }
    Task {
      do {
        let ok = try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert]
        )
        prefs.alerts = ok
        if !ok { status = "알림 접근을 허용하려면 시스템 설정에서 CoolPlayer 알림을 켜세요." }
      } catch { status = error.localizedDescription }
    }
  }
  private func finished() {
    guard prefs.alerts == true else { return }
    let body = UNMutableNotificationContent()
    body.title = "Cool Player · 가사 관리"
    body.body = status
    UNUserNotificationCenter.current().add(
      UNNotificationRequest(identifier: "lyric-batch", content: body, trigger: nil),
      withCompletionHandler: nil)
  }
  func resumeIfNeeded() {
    guard !stopped, worker == nil, !prefs.paused, pending > 0 else { return }
    running = true
    worker = Task {
      defer {
        worker = nil
        running = false
        if !prefs.paused && pending > 0 && store != nil { resumeIfNeeded() }
      }
      guard let store else { return }
      while store.loading && !Task.isCancelled { try? await Task.sleep(nanoseconds: 100_000_000) }
      guard store.ready else {
        prefs.paused = true
        status = "보관함을 확인하세요"
        return
      }
      let library = store.tracks
      let index = await Task.detached(priority: .utility) { LyricSearchIndex(library) }.value
      var completed = 0
      var saved = 0
      var reviewCount = 0
      var failed = 0
      while !Task.isCancelled && !prefs.paused {
        let queue = items.values.filter { $0.state == .waiting }.sorted { $0.attempt < $1.attempt }
        if queue.isEmpty { break }
        for (position, original) in queue.enumerated() {
          var item = original
          guard !Task.isCancelled, !prefs.paused else { return }
          if item.op != .undo {
            while prefs.wifi && !LyricNetwork.shared.wifi {
              status = "Wi-Fi 연결 대기 · \(pending)곡"
              do { try await Task.sleep(nanoseconds: 2_000_000_000) } catch { return }
            }
          }
          if item.attempt > 0 {
            status = "자동 재시도 대기 · \(item.attempt)/2"
            do { try await Task.sleep(nanoseconds: UInt64(item.attempt) * 15_000_000_000) } catch {
              return
            }
          }
          status =
            "처리 \(completed) · 저장 \(saved) · 검토 \(reviewCount) · 남은 곡 \(queue.count-position) · \(store.track(item.id)?.title ?? "삭제된 곡")"
          do {
            let result = try await process(item, index: index)
            item.state = result.0
            item.note = result.1
          } catch {
            guard !Task.isCancelled else { return }
            item.note = error.localizedDescription
            if prefs.wifi && !LyricNetwork.shared.wifi { continue }
            if item.attempt < 2 && (item.note.contains("서비스") || error is URLError) {
              item.attempt += 1
              log([item])
              continue
            }
            item.state = .failed
          }
          if Task.isCancelled && item.state != .saved { return }
          log([item])
          completed += 1
          if item.state == .saved { saved += 1 }
          if item.state == .review { reviewCount += 1 }
          if item.state == .failed { failed += 1 }
        }
      }
      if !Task.isCancelled {
        status =
          "완료 \(completed)곡 · 저장 \(saved) · 검토 \(reviewCount) · 실패 \(failed) · 제외 \(completed-saved-reviewCount-failed)"
        finished()
      }
    }
  }
  func changeWiFi(_ on: Bool) {
    prefs.wifi = on
    worker?.cancel()
  }
  func single(_ t: Track) async throws -> LyricProposal {
    let library = store?.tracks ?? []
    let file = t.lyricFileStamp
    let index = await Task.detached(priority: .utility) { LyricSearchIndex(library) }.value
    var hit = try await LyricLookup.resolve(t, refresh: !t.needsWords, index: index)
    if t.linkInfo.manual || [.partial, .bad].contains(LyricQuality(hit.text, t.duration).kind) {
      hit.review = true
    }
    return LyricProposal(t, hit, file: file)
  }
  func process(_ item: LyricItem, index: LyricSearchIndex) async throws -> (LyricItem.State, String)
  {
    guard let store, let t = store.track(item.id), !t.lyricProtected, item.stamp == t.lyricStamp,
      item.file == t.lyricFileStamp
    else { return (.skipped, "편집·삭제·변경 또는 보호된 곡") }
    if item.op == .undo {
      guard
        let prior = versions(t.id).first(where: {
          $0.after == item.stamp && $0.batch == item.run && t.linkInfo.batch == item.run
        })
      else { return (.skipped, "이후 수정된 곡") }
      try await restore(t, prior)
      return (.saved, "복원 완료")
    }
    guard item.file != "missing" else { return (.skipped, "음원 연결 끊김") }
    if item.op == .fill && !t.needsWords { return (.skipped, "기존 가사 유지") }
    let hit = try await LyricNetwork.$wifiOnly.withValue(prefs.wifi) {
      try await LyricLookup.resolve(t, refresh: item.op != .fill, index: index)
    }
    try Task.checkCancellation()
    let q = LyricQuality(hit.text, t.duration)
    let proposal = LyricProposal(t, hit, file: item.file)
    guard let live = store.track(t.id), proposal.matches(live) else {
      return (.skipped, "검색 중 변경된 곡")
    }
    if item.op == .upgrade && q.kind != .timed { return (.failed, "정상 시간 가사 미발견") }
    if hit.text == t.lyrics { return (.skipped, "기존 가사와 동일") }
    let upgrade =
      item.op == .upgrade && !t.linkInfo.source.isEmpty && !t.linkInfo.manual
      && t.linkInfo.link == nil && t.linkInfo.correction == 0 && t.info.phonetics.isEmpty
      && t.info.translation.isEmpty && LyricQuality.body(hit.text) == LyricQuality.body(t.lyrics)
      && q.kind == .timed
    if hit.review || t.linkInfo.wrong || t.linkInfo.manual || item.op == .check
      || (!t.needsWords && !upgrade) || [.bad, .partial].contains(q.kind)
    {
      try write(proposal, folder(t.id).appendingPathComponent("review.json"))
      return (.review, hit.reason + " · " + q.label)
    }
    try await accept(proposal, manual: false, batch: item.run)
    return (.saved, LyricOrigin.shown(hit.source) + " · " + q.label)
  }
  func accept(_ proposal: LyricProposal, manual: Bool, sidecar: Bool = false, batch: String = "")
    async throws
  {
    try Task.checkCancellation()
    guard let t = store?.track(proposal.id), proposal.matches(t), manual || !t.lyricProtected else {
      throw ToolFailure(message: "곡 정보가 변경되어 저장하지 않았습니다")
    }
    let hit = proposal.hit
    guard !LyricsService.clean(hit.text).isEmpty, hit.text.count <= 500000 else {
      throw ToolFailure(message: "가사 본문을 확인하세요")
    }
    var updated = t
    var d = t.info
    d.previousLyrics = t.lyrics
    updated.details = d
    updated.lyrics = hit.text
    updated.linkInfo.manual = manual
    updated.linkInfo.source = hit.source
    updated.linkInfo.batch = batch
    updated.linkInfo.wrong = false
    updated.linkInfo.link = hit.link
    if manual {
      updated.linkInfo.rejected.remove(hit.source)
      updated.linkInfo.rejected.remove(LyricMatch.rejectedBody(hit.text))
      if hit.providerID {
        updated.linkInfo.title = hit.title
        updated.linkInfo.artist = hit.artist
      }
    }
    var written: URL?
    if sidecar && !t.isClip && hit.link == nil && !t.lyricProtected && t.url.isFileURL
      && FileManager.default.isReadableFile(atPath: t.url.path)
    {
      let ext = LyricsParser.parse(hit.text).isEmpty ? "txt" : "lrc"
      let target = t.url.deletingPathExtension().appendingPathExtension(ext)
      if !FileManager.default.fileExists(atPath: target.path)
        && FileManager.default.isWritableFile(atPath: target.deletingLastPathComponent().path)
      {
        try Data(hit.text.utf8).write(to: target, options: .withoutOverwriting)
        updated.linkInfo.link = target
        written = target
      }
    }
    do { try await commit(t, updated, batch) } catch {
      if let written {
        throw ToolFailure(message: "가사 파일은 저장했지만 보관함 저장에 실패했습니다. " + written.lastPathComponent)
      }
      throw error
    }
    resolve(t.id, saved: true)
  }
  func restore(_ t: Track, _ prior: LyricSnapshot) async throws {
    guard t.id == prior.track, t.url == prior.url, t.offset == prior.offset else {
      throw ToolFailure(message: "이전 음원과 다릅니다")
    }
    var updated = t
    prior.restore(&updated)
    try await commit(t, updated, "")
    resolve(t.id, saved: true)
  }
  func commit(_ before: Track, _ after: Track, _ batch: String) async throws {
    guard let store, store.ready, let live = store.track(before.id),
      live.lyricStamp == before.lyricStamp
    else { throw ToolFailure(message: "곡 정보가 달라졌습니다") }
    try archive(before, after: after, batch: batch)
    func replace(_ value: Track) {
      store.edit(value.id) { t in
        t.lyrics = value.lyrics
        t.lyricInfo = value.lyricInfo
        var details = t.info
        details.previousLyrics = value.info.previousLyrics
        t.details = details
      }
    }
    replace(after)
    let success: Bool = await withCheckedContinuation { c in
      store.persist { c.resume(returning: $0) }
    }
    if !success {
      if store.track(before.id)?.lyricStamp == after.lyricStamp { replace(before) }
      throw ToolFailure(message: "가사 저장 실패 · 보관함과 디스크 공간을 확인하세요")
    }
  }
}
