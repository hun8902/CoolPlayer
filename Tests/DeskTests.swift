import AVFoundation
import Foundation
import SwiftUI

extension MacRegression {
  static func deskChecks(_ root: URL) async throws {
    let prefs = AppSettings(defaults: nil)
    prefs.volume = 0
    let s = MusicStore(folder: root.appendingPathComponent("desk31"))
    try await waitFor("desk ready") { s.ready }
    s.settings = prefs
    let fixture = root.appendingPathComponent("demo/Blue-Hour.flac")
    var a = Track(url: fixture, title: "좋은 날", artist: "테스트", duration: 60, lyrics: "[00:01]hello")
    a.details = SongDetails(year: "2004", tags: "#여름", alias: "Sun", stars: 4)
    a.genre = "발라드"
    let b = Track(url: fixture, title: "Second", duration: 60)
    s.tracks = [a, b]
    precondition(a.matchesText("ㅈㅇㄴ") && a.matchesText("SUN"))
    let query = SongQuery("2000년대 발라드 중 가사가 있는 곡 별점 4")
    precondition(query.results([a, b], s.listening, [:]) == [a])
    precondition(SongQuery("1분").results([a, b], s.listening, [:]) == [a])
    // One box: names, then words from the lyrics, then wishes.
    var c = b
    c.id = UUID()
    c.title = "다른 노래"
    c.artist = "김가수"
    c.album = "첫 앨범"
    c.lyrics = "[00:01.00]창가에 앉아\n[00:04.00]<00:04.10>푸른 바다를 봐"
    func found(_ text: String) -> [Track] { SongFinder.find(text, in: [a, b, c], s.listening, [:]) }
    precondition(found("  ") == [a, b, c] && found("김가수 다른") == [c] && found("첫 앨범 김가수") == [c])
    precondition(found("푸른 바다") == [c] && c.lyricLine("푸른 바다") == "푸른 바다를 봐" && c.lyricLine("없는 말") == nil)
    precondition(found("없는 말 아무거나").isEmpty)
    precondition(SongQuery("90년대 노래").year == 1990 && SongQuery("90년대 노래").decade && SongQuery("00년대").year == 2000)
    precondition(SongQuery("1990년대").year == 1990 && SongQuery("2010년").year == 2010 && !SongQuery("2010년").decade)
    precondition(found("2000년대 발라드 중 가사가 있는 곡 별점 4") == query.results([a, b, c], s.listening, [:]))
    // Every page is in exactly one group and can be found by its other names.
    let grouped = DeskPage.groups.flatMap(\.pages)
    precondition(Set(grouped) == Set(DeskPage.allCases) && grouped.count == DeskPage.allCases.count)
    precondition(DeskPage.tone.fits("이퀄라이저") && DeskPage.phone.fits("android") && !DeskPage.vault.fits("메트로놈"))
    precondition(ListeningView.span(0) == "0분" && ListeningView.span(20) == "1분 미만" && ListeningView.span(3900) == "1시간 5분")
    let lrc = TimedText.decode("1\n00:00:01,500 --> 00:00:03,000\n가사", kind: "srt")
    precondition(LyricsParser.parse(lrc).first?.time == 1.5)
    precondition(
      TimedText.decode("Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,Text", kind: "ass")
        == "[00:01.000]Text")
    let parts = try Chapters.split(
      a, TimedText.cue("TITLE \"A\"\nINDEX 01 00:00:00\nTITLE \"B\"\nINDEX 01 00:10:15"))
    precondition(parts.count == 2 && abs(parts[1].begin - 10.2) < 0.001)
    print("PASS Korean search, smart rules, duration cap, SRT, ASS and CUE")
    s.desk.privateMode = true
    s.play(a, context: [a, b, a, b])
    s.next()
    s.next()
    precondition(s.cursor == 2 && s.currentID == a.id && s.queue.count == 4)
    s.dequeue(a.id, at: 0)
    precondition(s.cursor == 1 && s.queue == [b.id, a.id, b.id])
    s.next()
    precondition(s.cursor == 2 && s.currentID == b.id)
    s.previous()
    precondition(s.cursor == 1 && s.currentID == a.id)
    s.shuffle = true
    s.play(a, context: [a, b, a, b])
    var seen = Set([s.cursor!])
    for _ in 1...3 {
      s.next()
      seen.insert(s.cursor!)
    }
    precondition(seen.count == 4 && s.listening.songs.isEmpty && s.track(a.id)?.lastPlayed == nil)
    s.togglePlayback()
    s.shuffle = false
    s.desk.privateMode = false
    print("PASS repeat occurrences, shuffle, dequeue and private history")
    let room = VoteRoom()
    try room.prepare([a, b, a])
    room.choose(1, peer: "p")
    room.choose(1, peer: "p")
    let id = UUID().uuidString
    try room.accept(BallotReply(ballot: room.ballot, id: id, votes: [0]))
    try room.accept(BallotReply(ballot: room.ballot, id: id, votes: [1]))
    precondition(room.counts == [0, 1] && room.rank[0].id == b.id)
    do {
      try room.accept(BallotReply(ballot: room.ballot, id: id, votes: [-1]))
      fatalError("Bad vote")
    } catch {}
    let u = URL(string: "https://local.test/abc.m3u")!
    precondition(
      ServerFiles.valid(u) && !ServerFiles.valid(URL(string: "https://other.test/a.mp3")!, host: u))
    precondition(!ServerFiles.valid(URL(string: "https://user:pass@local.test/u")!))
    let now = Date()
    var alarm = MusicAlarm(time: now, list: UUID())
    precondition(alarm.due(now))
    alarm.fired = now
    precondition(!alarm.due(now))
    print("PASS vote replacement, invalid vote, server restrictions and one-shot alarm")
    var tone = StudioTone()
    tone.left[5] = 4
    tone.right[10] = -2
    tone.phase = true
    tone.compression = true
    tone.rate = 1.1
    let pack = DeskBackup(
      snapshot: s.snapshot31, sound: s.options, history: s.listening, profiles: ["전체": tone],
      searches: ["여름"])
    let zip = try pack.write(root)
    let loaded = try DeskBackup.read(zip)
    precondition(loaded.snapshot.tracks == s.tracks && loaded.profiles["전체"] == tone)
    print("PASS ZIP round trip with metadata, profiles and library")
    let buf = AVAudioPCMBuffer(
      pcmFormat: AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2)!,
      frameCapacity: 2048)!
    buf.frameLength = 2048
    let data = buf.floatChannelData!
    for i in 0..<2048 {
      data[0][i] = 0.5
      data[1][i] = 0.25
    }
    StudioDSP(tone, rate: 44100).process(buf)
    precondition(data[0][100] > 0 && data[1][100] < 0 && abs(data[0][100]) < 1)
    s.desk.profiles["전체"] = tone
    s.play(a, context: [a, b])
    s.seek(3)
    try await Task.sleep(nanoseconds: 1_650_000_000)
    precondition(s.isPlaying && s.position > 4.2 && s.player?.tempo != nil)
    s.desk.crossfade = 2
    s.seek(58.5)
    try await waitFor("crossfade") { s.currentID == b.id && s.clockwork.transition != nil }
    s.togglePlayback()
    precondition(s.clockwork.outgoing == nil)
    let signal = root.appendingPathComponent("Gap.flac")
    let tool = DeskProcess()
    let dest = root.appendingPathComponent("desk.wav")
    try tool.render(["-i", signal.path, "-af", tone.filters], to: dest)
    let report = try tool.quality(Track(url: dest, title: "quality", duration: 4))
    precondition(report.contains("RMS") && report.contains("좌우 상관"))
    print("PASS channel DSP, time pitch, crossfade, WAV and quality report")
    var daily = Listening()
    daily.add(id: a.id, seconds: 120, play: true, complete: true, skip: false, car: true)
    precondition(daily.period(1).songs[a.id]?.plays == 1 && daily.period(5).songs.isEmpty)
    var rule = SavedRule()
    rule.genre = "발라드"
    rule.rating = 3
    precondition(rule.matches(a, 0, nil) && !rule.matches(b, 0, nil))
    s.desk.token = UUID().uuidString
    let command = s.shortcut("next", list: "Rock 'n' Roll")!
    precondition(command.contains("mktemp"))
    try JSONEncoder().encode(["command": "play", "token": "invalid"]).write(to: s.commandFile)
    s.processCommand()
    precondition(!s.isPlaying)
    try JSONEncoder().encode(["command": "play", "token": s.desk.token!]).write(to: s.commandFile)
    s.processCommand()
    precondition(s.isPlaying)
    s.togglePlayback()
    print("PASS smart rules, day reports, accepted and rejected automation requests")
    try room.start(s, list: [a, b], lyrics: false)
    try await waitFor("loopback party") { !room.link.isEmpty || !room.failure.isEmpty }
    guard let partyURL = URL(string: room.link), let key = partyURL.fragment else {
      throw ToolFailure(message: room.failure)
    }
    var request = URLRequest(url: URL(string: "/vote/1", relativeTo: partyURL)!)
    request.setValue(key, forHTTPHeaderField: "X-Party")
    request.httpMethod = "POST"
    let (payload, response) = try await URLSession.shared.data(for: request)
    precondition(
      (response as? HTTPURLResponse)?.statusCode == 200 && room.counts == [0, 1] && !payload.isEmpty
        && room.qr != nil)
    room.stop()
    print("PASS localhost HTTP party, QR, authorized vote and stop")
    let movie = root.appendingPathComponent("QA - Concert.mp4")
    let copy = root.appendingPathComponent("replaced.mp4")
    try tool.render(
      [
        "-i", movie.path, "-i", signal.path, "-map", "0:V:0", "-map", "1:a:0", "-c:v", "copy",
        "-af", "adelay=350:all=1,apad", "-c:a", "aac", "-shortest",
      ], to: copy)
    let out = MusicStore.inspect(copy, folder: root)
    precondition(out.video == true && out.codec == "aac" && abs(out.duration - 12) < 0.3)
    let mix = root.appendingPathComponent("mix.wav")
    try tool.render(
      [
        "-i", signal.path, "-i", signal.path, "-filter_complex",
        "[0:a:0]volume=0.6[a];[1:a:0]atrim=start=0.1,asetpts=PTS-STARTPTS,volume=1[b];[a][b]amix=inputs=2:duration=shortest:normalize=0,alimiter=limit=0.95:level=0[out]",
        "-map", "[out]", "-ar", "16000", "-ac", "1", "-c:a", "pcm_s16le",
      ], to: mix)
    let result = MusicStore.inspect(mix, folder: root)
    precondition(
      result.channels == 1 && result.sampleRate == 16000 && abs(result.duration - 4.9) < 0.1)
    print("PASS video remux with shifted AAC and practice mix timing")
    let setting = AppSettings(defaults: nil)
    for page in DeskPage.allCases {
      let view = StudioDesk(page: page).environmentObject(s).environmentObject(setting)
      let host = NSHostingView(rootView: view)
      host.frame = NSRect(x: 0, y: 0, width: 980, height: 720)
      host.layoutSubtreeIfNeeded()
      precondition(host.fittingSize.width > 0)
    }
    print("PASS layout for every Studio section")
    s.shutdownStudio()
  }
}
