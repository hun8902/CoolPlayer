import AVFoundation
import CoreImage.CIFilterBuiltins
import CryptoKit
import LocalAuthentication
import Network
import Security
import SwiftUI
import UniformTypeIdentifiers

struct Ballot: Codable { let ballot: String, songs: [String] }
struct BallotReply: Codable { let ballot: String, id: String, votes: [Int] }
@MainActor final class VoteRoom: ObservableObject {
  @Published var link = ""
  @Published var votes: [String: Set<Int>] = [:]
  @Published var items: [Track] = []
  @Published var failure = ""
  private var server: NWListener?, key = "", expires = Date.distantPast
  private var peers: [ObjectIdentifier: NWConnection] = [:]
  var ballot = UUID().uuidString.lowercased()
  weak var store: MusicStore?
  var shareLines = false
  var counts: [Int] {
    var result = Array(repeating: 0, count: items.count)
    for set in votes.values { for i in set where items.indices.contains(i) { result[i] += 1 } }
    return result
  }
  var rank: [Track] {
    let n = counts
    return items.indices.sorted { n[$0] > n[$1] }.map { items[$0] }
  }
  var labels: [String] { items.map { $0.title + " · " + $0.subtitle } }
  func prepare(_ list: [Track]) throws {
    var seen = Set<UUID>()
    let clean = list.filter { seen.insert($0.id).inserted }
    guard (1...500).contains(clean.count) else { throw ToolFailure(message: "1~500곡 목록을 선택하세요.") }
    stop()
    items = clean
    votes = [:]
    ballot = UUID().uuidString.lowercased()
    failure = ""
  }
  func accept(_ response: BallotReply) throws {
    let v = Set(response.votes)
    guard response.ballot == ballot, let id = UUID(uuidString: response.id),
      v.count == response.votes.count, (1...5).contains(v.count),
      v.allSatisfy(items.indices.contains)
    else { throw ToolFailure(message: "현재 투표의 응답인지 확인하세요.") }
    votes[id.uuidString] = v
  }
  func choose(_ i: Int, peer: String) {
    guard items.indices.contains(i), votes[peer] != nil || votes.count < 500 else { return }
    var v = votes[peer] ?? []
    if v.contains(i) { v.remove(i) } else if v.count < 5 { v.insert(i) }
    votes[peer] = v
  }
  static func localAddress() -> String? {
    var first: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&first) == 0, let head = first else { return nil }
    defer { freeifaddrs(head) }
    for n in sequence(first: head, next: { $0.pointee.ifa_next }) {
      guard String(cString: n.pointee.ifa_name).hasPrefix("en"), let sa = n.pointee.ifa_addr,
        sa.pointee.sa_family == AF_INET
      else { continue }
      var buf = [CChar](repeating: 0, count: Int(NI_MAXHOST))
      guard
        getnameinfo(
          sa, socklen_t(sa.pointee.sa_len), &buf, socklen_t(buf.count), nil, 0, NI_NUMERICHOST) == 0
      else { continue }
      let ip = String(cString: buf)
      let a = ip.split(separator: ".").compactMap { Int($0) }
      if a.count == 4
        && (a[0] == 10 || a[0] == 192 && a[1] == 168 || a[0] == 172 && (16...31).contains(a[1]))
      {
        return ip
      }
    }
    return nil
  }
  func start(_ store: MusicStore, list: [Track], lyrics: Bool) throws {
    #if COOLPLAYER_TEST
      let local: String? = "127.0.0.1"
    #else
      let local = Self.localAddress()
    #endif
    guard !store.desk.privateMode, let ip = local else {
      throw ToolFailure(message: "비공개 청취를 끄고 사설 네트워크에 연결하세요.")
    }
    try prepare(list)
    self.store = store
    shareLines = lyrics
    let params = NWParameters.tcp
    params.requiredLocalEndpoint = .hostPort(host: NWEndpoint.Host(ip), port: .any)
    let listener = try NWListener(using: params)
    key = UUID().uuidString
    expires = Date().addingTimeInterval(3600)
    server = listener
    listener.stateUpdateHandler = { [weak self, weak listener] state in
      Task { @MainActor in
        guard let self, let listener, self.server === listener else { return }
        if case .ready = state, let port = listener.port {
          self.link = "http://\(ip):\(port.rawValue)/#\(self.key)"
        }
        if case .failed(let err) = state {
          self.failure = err.localizedDescription
          self.stop()
        }
      }
    }
    listener.newConnectionHandler = { [weak self, weak listener] c in
      Task { @MainActor in
        guard let self, let listener, self.server === listener, self.peers.count < 40 else {
          c.cancel()
          return
        }
        self.peers[ObjectIdentifier(c)] = c
        c.start(queue: .main)
        self.receive(c, Data())
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { [weak self] in self?.close(c) }
      }
    }
    listener.start(queue: .main)
    DispatchQueue.main.asyncAfter(deadline: .now() + 3600) { [weak self, weak listener] in
      if let listener, self?.server === listener { self?.stop() }
    }
  }
  func close(_ c: NWConnection) {
    c.cancel()
    peers[ObjectIdentifier(c)] = nil
  }
  func receive(_ c: NWConnection, _ prefix: Data) {
    c.receive(minimumIncompleteLength: 1, maximumLength: 8192) { [weak self] data, _, end, err in
      Task { @MainActor in
        guard let self, self.peers[ObjectIdentifier(c)] != nil, let data, err == nil,
          case .hostPort(let host, _) = c.endpoint
        else {
          c.cancel()
          return
        }
        let bytes = prefix + data
        guard bytes.count <= 8192, self.expires > Date(), self.store?.desk.privateMode == false
        else {
          self.close(c)
          return
        }
        let lines = String(decoding: bytes, as: UTF8.self).components(separatedBy: "\r\n")
        guard let cut = bytes.range(of: Data("\r\n\r\n".utf8)) else {
          if end { self.close(c) } else { self.receive(c, bytes) }
          return
        }
        guard cut.upperBound == bytes.count, let first = lines.first else {
          self.close(c)
          return
        }
        let peer = "ip:\(host)"
        var body = Data()
        var mime = "application/json"
        if first.hasPrefix("GET / HTTP/"),
          let file = Bundle.main.url(forResource: "party", withExtension: "html"),
          let html = try? Data(contentsOf: file)
        {
          body = html
          mime = "text/html"
        } else if lines.contains(where: { $0.lowercased() == "x-party: " + self.key.lowercased() })
        {
          if first.hasPrefix("POST /vote/"),
            let i = Int(first.dropFirst(11).prefix(while: { $0.isNumber }))
          {
            self.choose(i, peer: peer)
          } else if !first.hasPrefix("GET /state HTTP/") {
            self.close(c)
            return
          }
          let counts = self.counts
          let labels = self.labels
          let list: [[Any]] = self.items.indices.map {
            [labels[$0], counts[$0], self.votes[peer]?.contains($0) ?? false]
          }
          var line = ""
          var song = ""
          if let s = self.store, let id = s.currentID,
            let t = self.items.first(where: { $0.id == id })
          {
            song = t.title + " · " + t.subtitle
            if self.shareLines, let i = s.activeLine, s.lyrics.indices.contains(i) {
              line = s.lyrics[i].text
            }
          }
          body =
            (try? JSONSerialization.data(withJSONObject: ["list": list, "line": line, "song": song]))
            ?? Data()
        } else {
          self.close(c)
          return
        }
        let hdr =
          "HTTP/1.1 200 OK\r\nContent-Type: \(mime); charset=utf-8\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\nConnection: close\r\nContent-Length: \(body.count)\r\n\r\n"
        c.send(
          content: Data(hdr.utf8) + body,
          completion: .contentProcessed { [weak self] _ in Task { @MainActor in self?.close(c) } })
      }
    }
  }
  func stop() {
    server?.cancel()
    server = nil
    for c in peers.values { c.cancel() }
    peers = [:]
    link = ""
    key = ""
    expires = .distantPast
  }
  var qr: NSImage? {
    let f = CIFilter.qrCodeGenerator()
    f.message = Data(link.utf8)
    guard let image = f.outputImage?.transformed(by: CGAffineTransform(scaleX: 6, y: 6)),
      let cg = CIContext().createCGImage(image, from: image.extent)
    else { return nil }
    return NSImage(cgImage: cg, size: .zero)
  }
}

@MainActor final class BioShelf: ObservableObject {
  struct Envelope: Codable { let ephemeral: Data, title: Data, audio: Data }
  @Published var names: [URL: String] = [:]
  @Published var unlocked = false
  @Published var status = ""
  private var key: SecureEnclave.P256.KeyAgreement.PrivateKey?
  private var player: AVAudioPlayer?, context: LAContext?, folder: URL?
  func lock() {
    player?.stop()
    player = nil
    context?.invalidate()
    context = nil
    key = nil
    names = [:]
    unlocked = false
    status = ""
  }
  func unlock(_ root: URL) async throws {
    lock()
    let auth = LAContext()
    context = auth
    guard SecureEnclave.isAvailable,
      auth.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil),
      let access = SecAccessControlCreateWithFlags(
        nil, kSecAttrAccessibleWhenUnlockedThisDeviceOnly, [.privateKeyUsage, .biometryCurrentSet],
        nil)
    else { throw ToolFailure(message: "Touch ID를 설정한 Secure Enclave Mac이 필요합니다.") }
    guard
      try await auth.evaluatePolicy(
        .deviceOwnerAuthenticationWithBiometrics, localizedReason: "비공개 보관함 열기"), context === auth
    else { return }
    let dir = root.appendingPathComponent("PrivateAudio")
    try FileManager.default.createDirectory(
      at: dir, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
    let file = dir.appendingPathComponent("key.bin")
    if FileManager.default.fileExists(atPath: file.path) {
      key = try SecureEnclave.P256.KeyAgreement.PrivateKey(
        dataRepresentation: Data(contentsOf: file), authenticationContext: auth)
    } else {
      let k = try SecureEnclave.P256.KeyAgreement.PrivateKey(
        accessControl: access, authenticationContext: auth)
      try k.dataRepresentation.write(to: file, options: .withoutOverwriting)
      key = k
    }
    folder = dir
    for url in try FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)
    where url.pathExtension == "vault" {
      let e = try JSONDecoder().decode(
        Envelope.self, from: Data(contentsOf: url, options: .mappedIfSafe))
      names[url] = String(
        decoding: try AES.GCM.open(.init(combined: e.title), using: derive(e.ephemeral)),
        as: UTF8.self)
    }
    unlocked = true
  }
  func derive(_ data: Data) throws -> SymmetricKey {
    guard let key else { throw ToolFailure(message: "잠겨 있습니다.") }
    let peer = try P256.KeyAgreement.PublicKey(x963Representation: data)
    return try key.sharedSecretFromKeyAgreement(with: peer).hkdfDerivedSymmetricKey(
      using: SHA256.self, salt: Data("CoolPlayer.Private.1".utf8), sharedInfo: data,
      outputByteCount: 32)
  }
  func add(_ url: URL) throws {
    guard unlocked, let folder else { return }
    guard (try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? Int.max) < 150_000_000 else {
      throw ToolFailure(message: "150MB 미만 오디오 파일을 선택하세요.")
    }
    let data = try Data(contentsOf: url, options: .mappedIfSafe)
    _ = try AVAudioPlayer(data: data)
    let peer = P256.KeyAgreement.PrivateKey().publicKey.x963Representation
    let k = try derive(peer)
    let e = Envelope(
      ephemeral: peer,
      title: try AES.GCM.seal(Data(url.lastPathComponent.utf8), using: k).combined!,
      audio: try AES.GCM.seal(data, using: k).combined!)
    let dest = folder.appendingPathComponent(UUID().uuidString + ".vault")
    try JSONEncoder().encode(e).write(to: dest, options: .withoutOverwriting)
    names[dest] = url.lastPathComponent
  }
  func play(_ file: URL, volume: Double) throws {
    guard unlocked, names[file] != nil else { return }
    let e = try JSONDecoder().decode(
      Envelope.self, from: Data(contentsOf: file, options: .mappedIfSafe))
    let audio = try AES.GCM.open(.init(combined: e.audio), using: derive(e.ephemeral))
    player?.stop()
    player = try AVAudioPlayer(data: audio)
    player?.volume = Float(volume)
    player?.play()
  }
  func remove(_ file: URL) throws {
    guard unlocked, names[file] != nil else { return }
    player?.stop()
    try FileManager.default.removeItem(at: file)
    names[file] = nil
  }
}

final class ServerFiles: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
  func urlSession(
    _ session: URLSession, task: URLSessionTask,
    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
    completionHandler: @escaping (URLRequest?) -> Void
  ) { completionHandler(nil) }
  static func valid(_ url: URL, host: URL? = nil) -> Bool {
    url.scheme == "https" && url.host != nil && url.user == nil && url.password == nil
      && url.query == nil && url.fragment == nil
      && (host == nil || host?.host == url.host && host?.port == url.port)
  }
  func fetch(_ url: URL, folder: URL?, limit: Int = 1_000_000_000) async throws -> [URL] {
    guard Self.valid(url) else { throw ToolFailure(message: "계정과 쿼리가 없는 HTTPS 주소를 사용하세요.") }
    let session = URLSession(configuration: .ephemeral, delegate: self, delegateQueue: nil)
    defer { session.invalidateAndCancel() }
    let (tmp, r) = try await session.download(from: url)
    try Task.checkCancellation()
    guard (try tmp.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? Int.max) <= limit else {
      throw ToolFailure(message: "저장 용량 제한을 초과합니다.")
    }
    guard (r as? HTTPURLResponse)?.statusCode == 200 else {
      throw ToolFailure(message: "서버 응답 오류 또는 리디렉션")
    }
    if let folder {
      let ext = url.pathExtension.lowercased()
      guard MusicStore.extensions.contains(ext) else {
        throw ToolFailure(message: "지원하는 오디오 파일을 선택하세요.")
      }
      let name = String(
        url.deletingPathExtension().lastPathComponent.replacingOccurrences(of: "/", with: "-")
          .prefix(60))
      let target = unusedOutput(
        in: folder, name: name.isEmpty || name.hasPrefix(".") ? UUID().uuidString : name, ext: ext)
      try FileManager.default.copyItem(at: tmp, to: target)
      return [target]
    }
    guard (try tmp.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? Int.max) <= 2_000_000 else {
      throw ToolFailure(message: "M3U는 최대 2MB입니다.")
    }
    let text = try String(contentsOf: tmp, encoding: .utf8)
    guard !text.contains("#EXT-X-") else { throw ToolFailure(message: "HLS는 지원하지 않습니다.") }
    return text.split(whereSeparator: \.isNewline).compactMap { line in
      guard !line.hasPrefix("#"),
        let target = URL(string: String(line), relativeTo: url)?.absoluteURL,
        Self.valid(target, host: url),
        MusicStore.extensions.contains(target.pathExtension.lowercased())
      else { return nil }
      return target
    }
  }
}

/// Only the validated M3U item may supply bytes. The player cannot follow a server redirect.
final class PreviewStream: NSObject, AVAssetResourceLoaderDelegate {
  private let origin: URL
  private let session = URLSession(
    configuration: .ephemeral, delegate: ServerFiles(), delegateQueue: nil)
  private var jobs = [ObjectIdentifier: Task<Void, Never>]()
  private var player: AVPlayer?
  private var status: NSKeyValueObservation?
  init(_ url: URL) { origin = url }
  func play(volume: Double, error: @escaping (String) -> Void) {
    guard ServerFiles.valid(origin),
      MusicStore.extensions.contains(origin.pathExtension.lowercased()),
      let url = URL(string: "coolplayer-audio://preview/track." + origin.pathExtension)
    else { return }
    let asset = AVURLAsset(url: url)
    asset.resourceLoader.setDelegate(self, queue: .main)
    let item = AVPlayerItem(asset: asset)
    status = item.observe(\.status, options: [.new]) { item, _ in
      if item.status == .failed {
        DispatchQueue.main.async { error("스트리밍 실패 · 서버의 바이트 범위 지원을 확인하거나 임시 재생을 선택하세요.") }
      }
    }
    player = AVPlayer(playerItem: item)
    player?.volume = Float(volume)
    player?.play()
  }
  func stop() {
    status = nil
    player?.pause()
    player = nil
    for task in jobs.values { task.cancel() }
    jobs = [:]
    session.invalidateAndCancel()
  }
  func resourceLoader(
    _ loader: AVAssetResourceLoader, didCancel request: AVAssetResourceLoadingRequest
  ) {
    jobs.removeValue(forKey: ObjectIdentifier(request))?.cancel()
  }
  func resourceLoader(
    _ loader: AVAssetResourceLoader,
    shouldWaitForLoadingOfRequestedResource request: AVAssetResourceLoadingRequest
  ) -> Bool {
    let id = ObjectIdentifier(request)
    jobs[id] = Task { @MainActor [weak self, origin, session] in
      defer { self?.jobs[id] = nil }
      do {
        let data = request.dataRequest
        var pos = data?.currentOffset ?? 0
        var end = (data?.requestedOffset ?? 0) + Int64(data?.requestedLength ?? 1)
        if data?.requestsAllDataToEndOfResource == true { end = Int64.max }
        repeat {
          let high = min(end - 1, pos + 262143)
          var req = URLRequest(url: origin)
          req.setValue("bytes=\(pos)-\(high)", forHTTPHeaderField: "Range")
          req.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
          let (tmp, response) = try await session.download(for: req)
          try Task.checkCancellation()
          guard let http = response as? HTTPURLResponse, http.statusCode == 206,
            let range = http.value(forHTTPHeaderField: "Content-Range"),
            range.hasPrefix("bytes \(pos)-"),
            let raw = range.split(separator: "/").last, let total = Int64(raw), total > pos,
            (try tmp.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? Int.max) <= high - pos + 1
          else { throw URLError(.badServerResponse) }
          if let info = request.contentInformationRequest {
            info.contentLength = total
            info.contentType = UTType(filenameExtension: origin.pathExtension)?.identifier
            info.isByteRangeAccessSupported = true
          }
          let chunk = try Data(contentsOf: tmp)
          guard !chunk.isEmpty else { throw URLError(.zeroByteResource) }
          data?.respond(with: chunk)
          pos += Int64(chunk.count)
          end = min(end, total)
        } while pos < end && data != nil
        if !request.isCancelled { request.finishLoading() }
      } catch { if !request.isCancelled { request.finishLoading(with: error) } }
    }
    return true
  }
}
