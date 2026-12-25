import CoreImage.CIFilterBuiltins
import CryptoKit
import Network
import Security
import SwiftUI

struct PhoneSession: Codable {
  var token, ip, password, print: String
  var port: UInt16
  var bundle: Data
  /// The Mac playlist the phone keeps a copy of.
  var list: UUID?
  /// The copy of the phone's playlist here, and what it held when it was last written.
  var mirror: UUID?
  var mirrored: [UUID] = []
}
struct PhoneRequest: Sendable { let method, path, range: String, body: Data }
enum PhoneReply: Sendable { case data(Int, Data), file(URL), status(Int) }

/// Answers one request on each connection. Everything travels over TLS below a long random folder.
final class PhoneServer: @unchecked Sendable {
  private let queue = DispatchQueue(label: "coolplayer.phone")
  private let listener: NWListener
  private let prefix: String
  private let answer: @Sendable (PhoneRequest) async -> PhoneReply
  private var open: [ObjectIdentifier: NWConnection] = [:]
  private static let limit = 2_000_000

  init(_ session: PhoneSession, on host: String, identity: SecIdentity, port: NWEndpoint.Port,
    state: @escaping @Sendable (NWListener.State, UInt16) -> Void,
    answer: @escaping @Sendable (PhoneRequest) async -> PhoneReply) throws {
    let tls = NWProtocolTLS.Options()
    guard let own = sec_identity_create(identity) else { throw ToolFailure(message: "연결 인증서를 열지 못했습니다.") }
    sec_protocol_options_set_local_identity(tls.securityProtocolOptions, own)
    sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv12)
    let tcp = NWProtocolTCP.Options()
    tcp.connectionTimeout = 10
    let params = NWParameters(tls: tls, tcp: tcp)
    params.allowLocalEndpointReuse = true
    params.requiredLocalEndpoint = .hostPort(host: NWEndpoint.Host(host), port: port)
    listener = try NWListener(using: params)
    prefix = "/" + session.token + "/"
    self.answer = answer
    listener.stateUpdateHandler = { [weak listener] in state($0, listener?.port?.rawValue ?? 0) }
    listener.newConnectionHandler = { [weak self] in self?.accept($0) }
  }
  func start() { listener.start(queue: queue) }
  func stop() {
    listener.cancel()
    queue.async { [self] in
      for c in open.values { c.cancel() }
      open = [:]
    }
  }
  private func accept(_ c: NWConnection) {
    guard open.count < 32 else { return c.cancel() }
    open[ObjectIdentifier(c)] = c
    c.stateUpdateHandler = { [weak self, weak c] state in
      guard let c else { return }
      switch state {
      case .failed, .cancelled: self?.open[ObjectIdentifier(c)] = nil
      default: break
      }
    }
    c.start(queue: queue)
    let late = DispatchWorkItem { [weak c] in c?.cancel() }
    queue.asyncAfter(deadline: .now() + 20, execute: late)
    read(c, Data(), late)
  }
  private func read(_ c: NWConnection, _ before: Data, _ late: DispatchWorkItem) {
    c.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, end, error in
      guard let self, let data, error == nil else { return c.cancel() }
      let bytes = before + data
      guard let cut = bytes.range(of: Data("\r\n\r\n".utf8)) else {
        if end || bytes.count > 16384 { c.cancel() } else { self.read(c, bytes, late) }
        return
      }
      let lines = String(decoding: bytes[..<cut.lowerBound], as: UTF8.self).components(separatedBy: "\r\n")
      func header(_ name: String) -> String {
        lines.dropFirst().first { $0.lowercased().hasPrefix(name + ":") }
          .map { $0.dropFirst(name.count + 1).trimmingCharacters(in: .whitespaces) } ?? ""
      }
      let length = Int(header("content-length")) ?? 0
      guard length >= 0, length <= Self.limit else { late.cancel(); return self.send(c, .status(413), "") }
      let body = bytes[cut.upperBound...]
      if body.count < length {
        if end { c.cancel() } else { self.read(c, bytes, late) }
        return
      }
      late.cancel()
      let first = lines[0].split(separator: " ")
      guard first.count == 3, first[1].hasPrefix(self.prefix) else { return self.send(c, .status(404), "") }
      let request = PhoneRequest(method: String(first[0]), path: String(first[1].dropFirst(self.prefix.count)),
        range: header("range"), body: Data(body.prefix(length)))
      Task {
        let reply = await self.answer(request)
        self.queue.async { self.send(c, reply, request.range) }
      }
    }
  }
  private func head(_ status: Int, _ size: Int, _ type: String, _ more: String = "") -> Data {
    Data(("HTTP/1.1 \(status) \(HTTPURLResponse.localizedString(forStatusCode: status))\r\nContent-Type: \(type)\r\n"
      + "Content-Length: \(size)\r\nCache-Control: no-store\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\(more)\r\n").utf8)
  }
  private func finish(_ c: NWConnection, _ data: Data) {
    c.send(content: data, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
      // The other side closes first once it has read everything.
      self.queue.asyncAfter(deadline: .now() + 3) { c.cancel() }
    })
  }
  private func send(_ c: NWConnection, _ reply: PhoneReply, _ range: String) {
    switch reply {
    case .status(let code): finish(c, head(code, 0, "text/plain"))
    case .data(let code, let body): finish(c, head(code, body.count, "application/json") + body)
    case .file(let url):
      guard let file = try? FileHandle(forReadingFrom: url), let size = try? file.seekToEnd(), size > 0 else {
        return finish(c, head(404, 0, "text/plain"))
      }
      guard let (from, to) = Self.span(range, size), (try? file.seek(toOffset: from)) != nil else {
        try? file.close()
        return finish(c, head(416, 0, "text/plain"))
      }
      let more = range.isEmpty ? "" : "Content-Range: bytes \(from)-\(to)/\(size)\r\n"
      c.send(content: head(range.isEmpty ? 200 : 206, Int(to - from + 1), "application/octet-stream", more),
        completion: .contentProcessed { error in
          if error == nil { self.pour(c, file, to - from + 1) } else { try? file.close(); c.cancel() }
        })
    }
  }
  private func pour(_ c: NWConnection, _ file: FileHandle, _ left: UInt64) {
    guard let part = try? file.read(upToCount: Int(min(left, 262_144))), !part.isEmpty else {
      try? file.close()
      return c.cancel()
    }
    if UInt64(part.count) == left {
      try? file.close()
      return finish(c, part)
    }
    c.send(content: part, completion: .contentProcessed { error in
      if error == nil { self.pour(c, file, left - UInt64(part.count)) } else { try? file.close(); c.cancel() }
    })
  }
  /// The first and last byte asked for, or nil for a range that cannot be served.
  static func span(_ header: String, _ size: UInt64) -> (UInt64, UInt64)? {
    if header.isEmpty { return (0, size - 1) }
    guard let m = header.wholeMatch(of: #/bytes=(\d{1,15})-(\d{0,15})/#), let from = UInt64(m.1) else { return nil }
    let to = min(size - 1, UInt64(m.2) ?? size - 1)
    return from <= to ? (from, to) : nil
  }
}

/// Lets the owner's phone on the same Wi-Fi hear this Mac's music, work its buttons and swap playlists.
@MainActor final class PhoneLink: ObservableObject {
  enum Phase: Equatable { case off, starting, on, failed(String) }
  @Published private(set) var phase = Phase.off
  @Published private(set) var seen: Date?
  @Published private(set) var session: PhoneSession?
  /// The last result of the analysis page, offered to the phone for the same song.
  var analysis: Data?
  weak var store: MusicStore?
  private var server: PhoneServer?
  private var keychain: SecKeychain?
  private var watch: NWPathMonitor?
  private var round = 0
  private let folder: URL
  private let defaults: UserDefaults?
  var address: () -> String? = { VoteRoom.localAddress() }
  /// Where to listen when that is not the address the phone uses.
  var bind: String?
  private var file: URL { folder.appendingPathComponent("PhoneLink.json") }

  init(folder: URL, defaults: UserDefaults? = .standard) {
    self.folder = folder
    self.defaults = defaults
  }
  var wanted: Bool { defaults?.bool(forKey: "phoneLink") == true }
  /// What the code on the screen says. Whoever reads it can listen, so it is shown only while the page is open.
  var code: String {
    guard phase == .on, let s = session else { return "" }
    return "coolplayer://pair?u=\(s.ip):\(s.port)/\(s.token)&f=\(s.print)&s=1&a=1"
  }

  func resume(_ store: MusicStore) {
    self.store = store
    if wanted, phase == .off { start() }
  }
  func turn(_ on: Bool) {
    defaults?.set(on, forKey: "phoneLink")
    if on { start() } else { stop() }
  }
  func stop() {
    round += 1
    server?.stop()
    server = nil
    watch?.cancel()
    watch = nil
    if let keychain { SecKeychainDelete(keychain) }
    keychain = nil
    phase = .off
  }
  /// Phones linked before have to read the new code.
  func renew() {
    let list = session?.list
    stop()
    try? FileManager.default.removeItem(at: file)
    session = nil
    start(keeping: list)
  }
  func choose(_ list: UUID?) {
    session?.list = list
    save()
  }
  func start(keeping list: UUID? = nil) {
    guard let ip = address() else {
      phase = .failed("Wi-Fi나 유선 네트워크에 연결한 뒤 다시 켜 주세요.")
      follow()
      return
    }
    server?.stop()
    server = nil
    round += 1
    let turn = round
    phase = .starting
    var known = session ?? (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode(PhoneSession.self, from: $0) }
    // The certificate names the address, so another address needs another one.
    let choices = (known?.list ?? list, known?.mirror, known?.mirrored ?? [])
    if known?.ip != ip { known = nil }
    Task {
      do {
        var next: PhoneSession
        if let known { next = known } else { next = try await Self.make(ip) }
        guard turn == round else { return }
        (next.list, next.mirror, next.mirrored) = choices
        session = next
        save()
        try listen(next, port: NWEndpoint.Port(rawValue: next.port) ?? .any, turn)
        follow()
      } catch {
        if turn == round { phase = .failed(error.localizedDescription) }
      }
    }
  }
  private func listen(_ s: PhoneSession, port: NWEndpoint.Port, _ turn: Int) throws {
    let made = try PhoneServer(s, on: bind ?? s.ip, identity: identity(s), port: port) { [weak self] state, bound in
      Task { @MainActor in
        guard let self, turn == self.round else { return }
        switch state {
        case .ready:
          self.session?.port = bound
          self.save()
          self.phase = .on
        case .failed(let error):
          self.server?.stop()
          self.server = nil
          // Another program may have taken the port used last time.
          if port != .any, (try? self.listen(s, port: .any, turn)) != nil { return }
          self.phase = .failed(error.localizedDescription)
        default: break
        }
      }
    } answer: { [weak self] request in await self?.answer(request) ?? .status(503) }
    server = made
    made.start()
  }
  /// Starts again when the Mac gets another address.
  private func follow() {
    guard watch == nil else { return }
    let monitor = NWPathMonitor()
    monitor.pathUpdateHandler = { [weak self] _ in
      Task { @MainActor in
        guard let self, self.watch === monitor, self.phase != .starting else { return }
        let ip = self.address()
        if ip == nil ? self.phase == .on : ip != self.session?.ip || self.phase != .on { self.start() }
      }
    }
    watch = monitor
    monitor.start(queue: .main)
  }
  private func save() {
    guard let session, let data = try? JSONEncoder().encode(session) else { return }
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    // Only this account may read it: the file holds the private key.
    if !FileManager.default.fileExists(atPath: file.path) {
      FileManager.default.createFile(atPath: file.path, contents: nil, attributes: [.posixPermissions: 0o600])
    }
    try? data.write(to: file)
  }

  private func identity(_ s: PhoneSession) throws -> SecIdentity {
    var options: [CFString: Any] = [kSecImportExportPassphrase: s.password]
    if #available(macOS 15, *) {
      options[kSecImportToMemoryOnly] = true
    } else {
      // Older systems always import into a keychain, so it gets one of its own that is deleted again.
      if let keychain { SecKeychainDelete(keychain) }
      keychain = nil
      let place = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".keychain").path
      SecKeychainCreate(place, UInt32(s.password.utf8.count), s.password, false, nil, &keychain)
      if let keychain { options[kSecImportExportKeychain] = keychain }
    }
    var items: CFArray?
    guard SecPKCS12Import(s.bundle as CFData, options as CFDictionary, &items) == errSecSuccess,
      let first = (items as? [[CFString: Any]])?.first, let found = first[kSecImportItemIdentity]
    else { throw ToolFailure(message: "연결 인증서를 열지 못했습니다. 새 코드를 만들어 주세요.") }
    return found as! SecIdentity
  }
  /// A certificate for this address alone. The phone checks its fingerprint before it says anything.
  nonisolated static func make(_ ip: String) async throws -> PhoneSession {
    try await Task.detached {
      let fm = FileManager.default
      let dir = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
      try fm.createDirectory(at: dir, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
      defer { try? fm.removeItem(at: dir) }
      func random() -> String {
        Data(SymmetricKey(size: .bits256).withUnsafeBytes(Array.init)).urlSafe
      }
      func openssl(_ args: [String]) throws {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
        p.arguments = args
        p.currentDirectoryURL = dir
        p.standardError = FileHandle.nullDevice
        p.standardOutput = FileHandle.nullDevice
        try p.run()
        p.waitUntilExit()
        guard p.terminationStatus == 0 else { throw ToolFailure(message: "연결 인증서를 만들지 못했습니다.") }
      }
      let password = random()
      try Data(password.utf8).write(to: dir.appendingPathComponent("pass"))
      try Data("""
        [req]
        distinguished_name=dn
        x509_extensions=ext
        prompt=no
        [dn]
        CN=CoolPlayer
        [ext]
        subjectAltName=IP:\(ip)
        basicConstraints=critical,CA:FALSE
        extendedKeyUsage=serverAuth
        """.utf8).write(to: dir.appendingPathComponent("tls.cnf"))
      try openssl(["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "3650", "-config", "tls.cnf",
        "-keyout", "key.pem", "-out", "cert.pem"])
      try openssl(["x509", "-in", "cert.pem", "-outform", "DER", "-out", "cert.der"])
      try openssl(["pkcs12", "-export", "-inkey", "key.pem", "-in", "cert.pem", "-out", "all.p12", "-passout", "file:pass"])
      let der = try Data(contentsOf: dir.appendingPathComponent("cert.der"))
      return PhoneSession(token: random(), ip: ip, password: password, print: Data(SHA256.hash(data: der)).urlSafe,
        port: 0, bundle: try Data(contentsOf: dir.appendingPathComponent("all.p12")))
    }.value
  }

  func answer(_ r: PhoneRequest) -> PhoneReply {
    guard let store, store.ready else { return .status(503) }
    if seen.map({ Date().timeIntervalSince($0) > 5 }) ?? true { seen = Date() }
    let parts = r.path.split(separator: "?", maxSplits: 1).map(String.init), path = parts.first ?? ""
    switch (r.method, path) {
    case ("GET", "list.m3u"): return .data(200, Data(Self.catalog(store.tracks).utf8))
    case ("GET", "lists"): return .data(200, store.phoneLists())
    case ("GET", "exchange"):
      let id = parts.count == 2 && parts[1].hasPrefix("list=") ? String(parts[1].dropFirst(5)) : ""
      return store.phoneList(id).map { .data(200, $0) } ?? .status(404)
    case ("POST", "exchange"): return .status(store.receivePhone(r.body) ? 201 : 400)
    case ("GET", "sync"):
      // Without a list for the phone, only the phone's own is mirrored here.
      let own = session?.list.flatMap { store.phoneList($0.uuidString) }
      return .data(200, own ?? Data(#"{"schema":"coolplayer.exchange.1","name":"","items":[],"play":-1,"position":0}"#.utf8))
    case ("POST", "sync"): return mirror(r.body, store)
    case ("GET", "studio"): return analysis.map { .data(200, $0) } ?? .status(404)
    case ("POST", "remote"): return .status(store.phoneButton(String(decoding: r.body.prefix(12), as: UTF8.self)) ? 202 : 400)
    case ("GET", _):
      guard let id = UUID(uuidString: String(path.prefix(36))), let t = store.track(id), Self.shares(t),
        FileManager.default.isReadableFile(atPath: t.url.path) else { return .status(404) }
      return .file(t.url)
    default: return .status(404)
    }
  }
  private func mirror(_ raw: Data, _ store: MusicStore) -> PhoneReply {
    guard var s = session, let sent = PortableQueue.read(raw) else { return .status(400) }
    let ids = store.matches(sent).map(\.0.id)
    // Songs that are not on this Mac must not empty a list that was fine before.
    guard !ids.isEmpty || sent.items.isEmpty else { return .status(200) }
    if let i = store.playlists.firstIndex(where: { $0.id == s.mirror }), store.playlists[i].trackIDs == s.mirrored {
      guard s.mirrored != ids else { return .status(200) }
      store.playlists[i].trackIDs = ids
    } else {
      // A copy that was edited here is kept, and a new one goes on following the phone.
      let copy = Playlist(name: "휴대폰 ↔ " + String(sent.name.prefix(90)), trackIDs: ids)
      store.playlists.append(copy)
      s.mirror = copy.id
    }
    s.mirrored = ids
    session = s
    save()
    store.persist()
    return .status(200)
  }
  nonisolated static func shares(_ t: Track) -> Bool {
    ["flac", "m4a", "mp3", "wav", "aac", "ogg", "opus"].contains(t.url.pathExtension.lowercased())
  }
  nonisolated static func catalog(_ tracks: [Track]) -> String {
    var known = Set<URL>(), rows = ["#EXTM3U"]
    for t in tracks where shares(t) && known.insert(t.url).inserted {
      let name = (t.artist.isEmpty ? t.title : t.artist + " - " + t.title)
        .components(separatedBy: .newlines).joined(separator: " ")
      rows.append("#EXTINF:\(Int(min(1e6, max(0, t.duration)))),\(name)")
      rows.append(t.id.uuidString + "." + t.url.pathExtension.lowercased())
    }
    return rows.joined(separator: "\n") + "\n"
  }
  static func picture(_ text: String) -> NSImage? {
    let f = CIFilter.qrCodeGenerator()
    f.message = Data(text.utf8)
    guard !text.isEmpty, let image = f.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)),
      let cg = CIContext().createCGImage(image, from: image.extent)
    else { return nil }
    return NSImage(cgImage: cg, size: .zero)
  }
}
private extension Data {
  var urlSafe: String {
    base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
      .replacingOccurrences(of: "=", with: "")
  }
}

extension MusicStore {
  /// The playlists the phone may ask for.
  func phoneLists() -> Data {
    var rows: [[String: Any]] = []
    if !queue.isEmpty { rows.append(["id": "queue", "name": "지금 재생 중인 목록", "count": queue.count]) }
    let loved = tracks.filter(\.favorite).count
    if loved > 0 { rows.append(["id": "favorites", "name": "좋아하는 곡", "count": loved]) }
    for p in playlists where !p.trackIDs.isEmpty {
      rows.append(["id": p.id.uuidString, "name": p.name, "count": p.trackIDs.count])
    }
    return (try? JSONSerialization.data(withJSONObject: ["schema": "coolplayer.lists.1", "lists": rows])) ?? Data()
  }
  func phoneList(_ id: String) -> Data? {
    if id == "queue" || id.isEmpty { return portable("Mac", queue.compactMap { track($0) }, words: false) }
    if id == "favorites" { return portable("좋아하는 곡", tracks.filter(\.favorite), words: false) }
    guard let p = playlists.first(where: { $0.id.uuidString == id }) else { return nil }
    return portable(p.name, p.trackIDs.compactMap { track($0) }, words: false)
  }
  func receivePhone(_ raw: Data) -> Bool {
    guard let sent = PortableQueue.read(raw) else { return false }
    // The phone gets its answer first; the question here may wait.
    DispatchQueue.main.async { [weak self] in self?.offer(sent) }
    return true
  }
  func phoneButton(_ action: String) -> Bool {
    switch action {
    case "next": next()
    case "previous": previous()
    case "toggle": togglePlayback()
    case "forward": seek(min(duration, position + 10))
    case "back": seek(max(0, position - 10))
    default: return false
    }
    return true
  }
}

struct PhonePanel: View {
  @EnvironmentObject var s: MusicStore
  @ObservedObject var link: PhoneLink
  @State private var asking = false
  var body: some View {
    Section {
      Toggle("휴대폰에서 이 Mac에 연결", isOn: Binding(
        get: { link.phase != .off }, set: { link.store = s; link.turn($0) }))
      switch link.phase {
      case .off:
        Text("켜면 같은 Wi-Fi에 있는 내 휴대폰에서 이 Mac의 음악을 듣고, 재생을 조작하고, 재생목록을 주고받을 수 있습니다.")
          .foregroundStyle(.secondary)
      case .starting: HStack { ProgressView().controlSize(.small); Text("연결을 준비하는 중") }
      case .failed(let why):
        Label(why, systemImage: "exclamationmark.triangle").foregroundStyle(.secondary)
        Button("다시 시도") { link.start() }
      case .on:
        HStack(alignment: .top, spacing: 20) {
          if let image = PhoneLink.picture(link.code) {
            Image(nsImage: image).interpolation(.none).resizable().frame(width: 180, height: 180)
              .padding(8).background(.white, in: RoundedRectangle(cornerRadius: 12))
              .accessibilityLabel("휴대폰 연결 QR 코드")
          }
          VStack(alignment: .leading, spacing: 8) {
            Text("1. 휴대폰을 이 Mac과 같은 Wi-Fi에 연결하세요.")
            Text("2. 휴대폰 카메라로 이 코드를 찍고 Cool Player를 여세요.")
            Text("한 번 연결하면 다음부터는 이 Mac이 켜져 있을 때 저절로 이어집니다.").foregroundStyle(.secondary)
            Text(link.seen.map { "마지막 연결 " + $0.formatted(date: .omitted, time: .shortened) } ?? "아직 연결한 휴대폰이 없습니다.")
              .foregroundStyle(.secondary)
            Text("코드를 찍은 사람은 이 Mac의 음악을 들을 수 있으니 다른 사람에게 보여 주지 마세요.")
              .font(.caption).foregroundStyle(.secondary)
            Button("새 코드 만들기…") { asking = true }
              .confirmationDialog("새 코드를 만들까요?", isPresented: $asking) {
                Button("새 코드 만들기", role: .destructive) { link.renew() }
              } message: { Text("전에 연결한 휴대폰은 새 코드를 찍어야 다시 연결됩니다.") }
          }
        }
        Picker("휴대폰에 자동으로 맞출 재생목록", selection: Binding(
          get: { link.session?.list }, set: { link.choose($0) })) {
            Text("없음").tag(UUID?.none)
            ForEach(s.playlists) { Text($0.name).tag(UUID?.some($0.id)) }
          }
      }
    } header: { Text("휴대폰 연결") }
    Section {
      HStack {
        Button("재생 중인 목록 저장…") { s.exportAndroid(false) }.disabled(s.queue.isEmpty)
        Button("지금 곡과 위치 저장…") { s.exportAndroid(true) }.disabled(s.current == nil)
        Button("받은 파일 열기…") { s.importAndroid() }
      }
      Text("Wi-Fi로 연결하기 어려울 때 재생목록과 곡 정보를 파일로 옮깁니다. 음악 파일은 옮기지 않습니다.")
        .font(.caption).foregroundStyle(.secondary)
    } header: { Text("파일로 주고받기") }
  }
}
struct PhoneSheet: View {
  @EnvironmentObject var s: MusicStore
  @Environment(\.dismiss) var dismiss
  var body: some View {
    VStack(spacing: 0) {
      HStack {
        Text("휴대폰 연결").font(.title2.bold())
        Spacer()
        Button("닫기") { dismiss() }.keyboardShortcut(.cancelAction)
      }.padding()
      Divider()
      Form { PhonePanel(link: s.phone) }.formStyle(.grouped)
    }.frame(width: 620, height: 520)
  }
}
