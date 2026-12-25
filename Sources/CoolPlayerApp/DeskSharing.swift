import AVFoundation
import SwiftUI

struct VotePanel: View {
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @ObservedObject var room: VoteRoom
  @State var id: UUID?
  @State var lyrics = false
  @State var form: Ballot?
  @State var selected = Set<Int>()
  var list: [Track] { s.playlists.first { $0.id == id }?.trackIDs.compactMap(s.track) ?? s.chosen }
  var body: some View {
    Section("친구와 다음 곡 고르기") {
      Picker("투표할 곡", selection: $id) {
        Text("보관함에서 고른 \(s.chosen.count)곡").tag(nil as UUID?)
        ForEach(s.playlists) { l in Text(l.name).tag(Optional(l.id)) }
      }
      Text(
        "친구가 QR 코드를 찍으면 듣고 싶은 곡에 투표할 수 있습니다. 집처럼 믿을 수 있는 Wi-Fi에서 쓰세요. 곡명과 가수만 보이고, 이 창을 닫거나 다른 앱으로 옮기면 끝납니다. 최대 500곡, 한 시간까지입니다."
      ).font(.caption)
      Toggle("지금 나오는 가사도 보여 주기", isOn: $lyrics).disabled(!room.link.isEmpty)
      if room.link.isEmpty {
        HStack {
          Button("QR 코드 띄우기") { w.attempt { try room.start(s, list: list, lyrics: lyrics) } }
          Button("멀리 있는 친구에게 파일로 보내기…") {
            w.attempt {
              try room.prepare(list)
              let data = try JSONEncoder().encode(Ballot(ballot: room.ballot, songs: room.labels))
              w.write(String(decoding: data, as: UTF8.self), "CoolPlayer-vote.json")
            }
          }
        }.disabled(s.desk.privateMode || list.isEmpty)
        if s.desk.privateMode { Text("‘청취 기록 남기지 않기’를 끄면 쓸 수 있습니다.").foregroundStyle(.secondary) }
      } else {
        if let qr = room.qr {
          Image(nsImage: qr).interpolation(.none).resizable().frame(width: 200, height: 200)
            .padding(14).background(.white)
        }
        Text(room.link).textSelection(.enabled)
        Button("끝내기") { room.stop() }
      }
      if !room.failure.isEmpty { Text(room.failure) }
    }.onDisappear { room.stop() }.onReceive(
      NotificationCenter.default.publisher(for: NSApplication.didResignActiveNotification)
    ) { _ in room.stop() }
    if !room.items.isEmpty {
      Section("투표 결과 · \(room.votes.count)명") {
        HStack {
          Button("받은 응답 열기…") {
            if let u = DeskFile.open() {
              w.attempt {
                try room.accept(JSONDecoder().decode(BallotReply.self, from: Data(contentsOf: u)))
              }
            }
          }
          Button("많이 고른 순서로 재생") { s.runList(room.rank.compactMap { s.track($0.id) }) }
        }
        let counts = room.counts
        ForEach(room.items.indices, id: \.self) { i in
          Text("\(counts[i])표 · " + room.items[i].title)
        }
      }
    }
    Section("받은 투표에 답하기") {
      Button("받은 투표 파일 열기…") {
        if let u = DeskFile.open() {
          w.attempt {
            let x = try JSONDecoder().decode(Ballot.self, from: Data(contentsOf: u))
            guard UUID(uuidString: x.ballot) != nil, (1...500).contains(x.songs.count) else {
              throw ToolFailure(message: "투표 용지를 확인하세요.")
            }
            form = x
            selected = []
          }
        }
      }
      if let form {
        Button("고른 \(selected.count)곡으로 답장 저장…") {
          w.attempt {
            let k = "vote." + form.ballot
            let token = UserDefaults.standard.string(forKey: k) ?? UUID().uuidString
            UserDefaults.standard.set(token, forKey: k)
            let data = try JSONEncoder().encode(
              BallotReply(ballot: form.ballot, id: token, votes: Array(selected)))
            w.write(String(decoding: data, as: UTF8.self), "CoolPlayer-response.json")
          }
        }.disabled(selected.isEmpty)
        Text("다섯 곡까지 고를 수 있습니다.").font(.caption).foregroundStyle(.secondary)
        ForEach(form.songs.indices, id: \.self) { i in
          Button {
            if selected.contains(i) {
              selected.remove(i)
            } else if selected.count < 5 {
              selected.insert(i)
            }
          } label: {
            Label(form.songs[i], systemImage: selected.contains(i) ? "checkmark.circle.fill" : "circle")
          }.buttonStyle(.plain).disabled(selected.count >= 5 && !selected.contains(i))
        }
      }
    }
  }
}

struct VaultPanel: View {
  @EnvironmentObject var s: MusicStore
  @StateObject var shelf = BioShelf()
  var body: some View {
    Section("Touch ID로 잠그는 음악") {
      Text("파일을 암호로 잠근 복사본을 만듭니다. 원본은 그대로 남으니 숨기려면 원본을 따로 옮기세요. Touch ID를 바꾸면 복사본을 다시 열 수 없으니 원본을 꼭 보관하세요.")
        .font(.caption)
      if shelf.unlocked {
        HStack {
          Button("음악 넣기…") {
            if let u = DeskFile.open() {
              do { try shelf.add(u) } catch { shelf.status = error.localizedDescription }
            }
          }
          Button("잠금") { shelf.lock() }
        }
        ForEach(shelf.names.keys.sorted { $0.path < $1.path }, id: \.self) { url in
          HStack {
            Button(shelf.names[url] ?? "") {
              do {
                if s.isPlaying { s.togglePlayback() }
                try shelf.play(url, volume: s.settings?.volume ?? 0.65)
              } catch { shelf.status = error.localizedDescription }
            }
            Spacer()
            Button("지우기") {
              if DeskFile.confirm("비공개 복사본을 영구 삭제할까요?") {
                do { try shelf.remove(url) } catch { shelf.status = error.localizedDescription }
              }
            }
          }
        }
      } else {
        Button("Touch ID로 열기…") {
          Task {
            do { try await shelf.unlock(s.extras.folder) } catch {
              shelf.lock()
              shelf.status = error.localizedDescription
            }
          }
        }
      }
      if !shelf.status.isEmpty { Text(shelf.status) }
    }.onDisappear { shelf.lock() }.onReceive(
      NotificationCenter.default.publisher(for: NSApplication.didResignActiveNotification)
    ) { _ in shelf.lock() }
  }
}
struct NetworkPanel: View {
  @EnvironmentObject var s: MusicStore
  @EnvironmentObject var w: DeskWork
  @AppStorage("deskPlaylistURL") var address = ""
  @AppStorage("remoteQuotaGB") var limit = 5
  @State var serverName = ""
  @State var cache = [URL]()
  var cacheDir: URL { s.extras.folder.appendingPathComponent("RemoteAudio") }
  var used: Int {
    cache.reduce(0) { $0 + ((try? $1.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }
  }
  func refresh() {
    cache =
      ((try? FileManager.default.contentsOfDirectory(
        at: cacheDir, includingPropertiesForKeys: [.fileSizeKey])) ?? []).filter {
        MusicStore.extensions.contains($0.pathExtension.lowercased())
      }
  }
  @State var streaming: PreviewStream?
  @State var share = ""
  @State var songs = [URL]()
  @State var player: AVAudioPlayer?
  @State var loading: Task<Void, Never>?
  @State var temp: URL?
  @State var query = ""
  var body: some View {
    Section("인터넷 서버의 음악 목록") {
      TextField("목록 주소", text: $query, prompt: Text(verbatim: "https://서버/목록.m3u"))
      HStack {
        Button("목록 열기") { if let u = URL(string: query) { fetch(u, nil) } }.buttonStyle(.borderedProminent)
          .disabled(query.isEmpty)
        if !songs.isEmpty { Button("멈추기") { stop() } }
        if !s.desk.servers.isEmpty {
          Menu("저장한 서버") {
            ForEach(s.desk.servers.keys.sorted(), id: \.self) { name in
              Button(name) {
                serverName = name
                query = s.desk.servers[name] ?? ""
                if let u = URL(string: query) { fetch(u, nil) }
              }
            }
          }.fixedSize()
        }
        if !query.isEmpty {
          Button("주소 지우기") {
            address = ""
            query = ""
            songs = []
          }
        }
      }
      if !query.isEmpty {
        HStack {
          TextField("서버 이름", text: $serverName, prompt: Text("이름을 적으면 저장할 수 있습니다"))
          if s.desk.servers[serverName] == query {
            Button("저장한 서버에서 빼기") { s.desk.servers.removeValue(forKey: serverName) }
          } else {
            Button("서버 저장") {
              if let u = URL(string: query), ServerFiles.valid(u) {
                s.desk.servers[serverName] = query
              } else {
                w.message = "https://로 시작하는 주소를 적으세요."
              }
            }.disabled(serverName.isEmpty)
          }
        }
      }
      ForEach(songs.indices, id: \.self) { i in
        HStack {
          let u = songs[i]
          Text(u.lastPathComponent)
          Spacer()
          Button("바로 듣기") {
            stop()
            if s.isPlaying { s.togglePlayback() }
            let stream = PreviewStream(u)
            streaming = stream
            stream.play(volume: s.settings?.volume ?? 0.65) { w.message = $0 }
          }
          Button("받아서 듣기") { fetch(u, FileManager.default.temporaryDirectory) }.help("끊기지 않게 먼저 받은 뒤 재생합니다")
          Button("임시로 저장") {
            w.attempt {
              try FileManager.default.createDirectory(
                at: cacheDir, withIntermediateDirectories: true)
              fetch(u, cacheDir)
            }
          }
          Button("보관함에 저장…") { if let folder = DeskFile.open(true) { fetch(u, folder) } }
        }
      }
    }.onAppear {
      query = address
      refresh()
    }.onDisappear { stop() }
    if !cache.isEmpty { Section("임시로 저장한 음악 · \(used/1_000_000) MB") {
      Picker("최대 용량", selection: $limit) {
        ForEach([1, 5, 10, 30], id: \.self) { g in Text("\(g) GB") }
      }
      ForEach(cache, id: \.self) { file in
        HStack {
          Text(file.lastPathComponent)
          Spacer()
          Button("재생") {
            w.attempt {
              stop()
              if s.isPlaying { s.togglePlayback() }
              player = try AVAudioPlayer(contentsOf: file)
              player?.volume = Float(s.settings?.volume ?? 0.65)
              player?.play()
            }
          }
          Button("보관함에 저장…") {
            if let u = DeskFile.save(file.lastPathComponent) {
              w.attempt {
                try FileManager.default.copyItem(at: file, to: u)
                s.importURLs([u])
              }
            }
          }
          Button("삭제") {
            if DeskFile.confirm("임시로 저장한 이 음악을 지울까요?") {
              w.attempt {
                try FileManager.default.removeItem(at: file)
                refresh()
              }
            }
          }
        }
      }
    }
    }
    Section("집에 있는 NAS와 공유 폴더") {
      TextField("주소", text: $share, prompt: Text(verbatim: "smb://서버/공유 폴더"))
      Text("로그인 창은 Finder가 엽니다. 주소에 암호를 적지 마세요.").font(.caption).foregroundStyle(.secondary)
      Button("연결하고 음악 고르기…") {
        guard let u = URL(string: share), ["smb", "https"].contains(u.scheme), u.host != nil,
          u.user == nil, u.password == nil, u.query == nil, u.fragment == nil
        else {
          w.message = "smb:// 또는 https://로 시작하는 주소를 계정과 암호 없이 적으세요."
          return
        }
        w.start("Finder 연결 중") { p in
          try p.run(
            "/usr/bin/osascript",
            [
              "-e", "on run argv", "-e", "mount volume (item 1 of argv)", "-e", "end run",
              u.absoluteString,
            ])
        } done: { _ in
          s.chooseFiles()
        }
      }.buttonStyle(.borderedProminent).disabled(share.isEmpty)
      HStack {
        Button("연결된 폴더에서 추가…") { s.chooseFiles() }
        Button("Mac에 복사해서 추가…") {
          if let src = DeskFile.open(),
            MusicStore.extensions.contains(src.pathExtension.lowercased()),
            let folder = DeskFile.open(true)
          {
            let u = unusedOutput(
              in: folder, name: src.deletingPathExtension().lastPathComponent,
              ext: src.pathExtension)
            w.start("복사 중") { _ in
              try FileManager.default.copyItem(at: src, to: u)
            } done: { _ in
              s.importURLs([u])
            }
          }
        }
      }
    }
  }
  func stop() {
    streaming?.stop()
    streaming = nil
    loading?.cancel()
    player?.stop()
    player = nil
    if let temp { try? FileManager.default.removeItem(at: temp) }
    temp = nil
  }
  func fetch(_ url: URL, _ folder: URL?) {
    stop()
    w.message = "가져오는 중…"
    loading = Task {
      do {
        let results = try await ServerFiles().fetch(
          url, folder: folder,
          limit: folder == cacheDir ? max(0, limit * 1_000_000_000 - used) : limit * 1_000_000_000)
        if folder == nil {
          try Task.checkCancellation()
          songs = results
          address = url.absoluteString
        } else if let u = results.first {
          if folder == FileManager.default.temporaryDirectory {
            guard !Task.isCancelled else {
              try? FileManager.default.removeItem(at: u)
              return
            }
            temp = u
            if s.isPlaying { s.togglePlayback() }
            player = try AVAudioPlayer(contentsOf: u)
            player?.volume = Float(s.settings?.volume ?? 0.65)
            player?.play()
          } else if folder == cacheDir {
            refresh()
          } else {
            s.importURLs([u])
          }
        }
        w.message = "완료"
      } catch { if !Task.isCancelled { w.message = error.localizedDescription } }
    }
  }
}
