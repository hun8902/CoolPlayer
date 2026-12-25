import Foundation

/// The server is asked the way the phone does it: over TLS, with only its own certificate trusted.
private struct Phone {
    let base: String, folder: URL
    func ask(_ path: String, body: Data? = nil, range: String? = nil, token: String? = nil) throws -> (Int, Data) {
        let out = folder.appendingPathComponent(UUID().uuidString), p = Process(), pipe = Pipe()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/curl")
        var args = ["-s", "-m", "10", "-k", "-o", out.path, "-w", "%{http_code}"]
        if let range { args += ["-H", "Range: bytes=" + range] }
        if let body {
            let file = folder.appendingPathComponent(UUID().uuidString)
            try body.write(to: file)
            args += ["--data-binary", "@" + file.path]
        }
        p.arguments = args + [(token.map { base.components(separatedBy: "/").dropLast(2).joined(separator: "/") + "/" + $0 + "/" } ?? base) + path]
        p.standardOutput = pipe
        try p.run()
        let code = String(decoding: pipe.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
        p.waitUntilExit()
        return (Int(code) ?? 0, (try? Data(contentsOf: out)) ?? Data())
    }
}

/// Not an autoclosure, so that what is checked may wait for the network.
private func expect(_ ok: Bool, _ line: Int = #line) { precondition(ok, "phone check on line \(line)") }

extension MacRegression {
static func phoneChecks(_ store: MusicStore, root: URL, parts: [Track]) async throws {
    let folder = root.appendingPathComponent("phone")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    let link = PhoneLink(folder: folder, defaults: nil)
    link.address = { "127.0.0.1" }
    link.store = store
    link.start()
    try await waitFor("phone link") { link.phase == .on }
    guard let session = link.session else { preconditionFailure("no session") }
    let code = link.code
    expect(code.hasPrefix("coolplayer://pair?u=127.0.0.1:") && code.contains("&f=\(session.print)&") && session.token.count == 43
        && session.print.count == 43)
    let secret = try FileManager.default.attributesOfItem(atPath: folder.appendingPathComponent("PhoneLink.json").path)
    expect(secret[.posixPermissions] as? Int == 0o600)
    let phone = Phone(base: "https://127.0.0.1:\(session.port)/\(session.token)/", folder: folder)
    func ask(_ path: String, body: Data? = nil, range: String? = nil, token: String? = nil) async throws -> (Int, Data) {
        try await Task.detached { try phone.ask(path, body: body, range: range, token: token) }.value
    }
    expect(try await ask("list.m3u", token: String(repeating: "A", count: 43)).0 == 404)
    expect(try await ask("nothing").0 == 404)

    // A sound file is served whole and in pieces, and only while the library holds it.
    let sound = root.appendingPathComponent("phone-song.wav")
    let bytes = Data((0..<700_000).map { UInt8(truncatingIfNeeded: $0 &* 31 &+ $0 >> 8) })
    try bytes.write(to: sound)
    var song = parts[0]
    song.id = UUID(); song.url = sound; song.title = "Phone"; song.artist = "QA"; song.duration = 7
    store.tracks.append(song)
    let list = try await ask("list.m3u")
    let name = song.id.uuidString + ".wav"
    expect(list.0 == 200 && String(decoding: list.1, as: UTF8.self).contains("#EXTINF:7,QA - Phone\n" + name))
    let whole = try await ask(name), piece = try await ask(name, range: "300000-300099"), tail = try await ask(name, range: "699990-")
    expect(whole.0 == 200 && whole.1 == bytes)
    expect(piece.0 == 206 && piece.1 == bytes[300_000..<300_100] && tail.0 == 206 && tail.1 == bytes[699_990...])
    expect(try await ask(name, range: "700000-").0 == 416)
    store.tracks.removeLast()
    expect(try await ask(name).0 == 404)

    // Lists to choose from, and one of them.
    let lists = try JSONSerialization.jsonObject(with: await ask("lists").1) as? [String: Any]
    expect((lists?["lists"] as? [[String: Any]])?.contains { $0["id"] as? String == store.playlists[0].id.uuidString } == true)
    let one = try JSONSerialization.jsonObject(with: await ask("exchange?list=" + store.playlists[0].id.uuidString).1) as? [String: Any]
    expect((one?["items"] as? [Any])?.count == 3 && one?["name"] as? String == store.playlists[0].name)
    expect(try await ask("remote", body: Data("erase".utf8)).0 == 400)

    // The phone's list is copied here; a copy that was edited stays as it is.
    let second = parts[1]
    let sent = try JSONSerialization.data(withJSONObject: ["schema": "coolplayer.exchange.1", "name": "test", "play": -1, "position": 0,
        "items": [["title": second.title, "artist": second.artist, "ms": 4000]]] as [String: Any])
    expect(try await ask("sync", body: sent).0 == 200 && store.playlists.count == 2 && store.playlists[1].trackIDs == [second.id])
    expect(try await ask("sync", body: sent).0 == 200 && store.playlists.count == 2)
    store.playlists[1].trackIDs.append(parts[0].id)
    expect(try await ask("sync", body: sent).0 == 200 && store.playlists.count == 3)
    expect(store.playlists[1].trackIDs.count == 2 && store.playlists[2].trackIDs == [second.id])
    expect(try await ask("sync", body: Data("{}".utf8)).0 == 400)
    let none = try JSONSerialization.jsonObject(with: await ask("sync").1) as? [String: Any]
    expect(none?["name"] as? String == "" && (none?["items"] as? [Any])?.isEmpty == true)
    link.choose(store.playlists[0].id)
    let kept = try JSONSerialization.jsonObject(with: await ask("sync").1) as? [String: Any]
    expect((kept?["items"] as? [Any])?.count == 3)

    // Turned off nothing answers; turned on again the same phone still fits. A new code locks it out.
    link.stop()
    expect(try await ask("list.m3u").0 == 0)
    let again = PhoneLink(folder: folder, defaults: nil)
    again.address = { "127.0.0.1" }
    again.store = store
    again.start()
    try await waitFor("phone link again") { again.phase == .on }
    expect(again.code == code && again.session?.list == store.playlists[0].id)
    expect(try await ask("list.m3u").0 == 200)
    again.renew()
    try await waitFor("new code") { again.phase == .on }
    expect(again.code != code)
    expect(try await ask("list.m3u").0 != 200)
    again.stop()
    store.playlists.removeLast(2)
    store.persist()
    print("PASS phone link: certificate, ranges, lists, playlist copies, reconnection and a new code")
}
}
