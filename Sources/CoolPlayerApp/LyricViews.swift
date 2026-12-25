import SwiftUI

struct LyricCompare: View {
  @Environment(\.dismiss) private var dismiss
  @ObservedObject var s: MusicStore
  let proposal: LyricProposal
  var draft: String? = nil
  var sidecar = false
  var applyToEditor: ((LyricHit) -> Void)?
  @State private var busy = false
  @State private var error = ""
  private var hit: LyricHit { proposal.hit }
  func column(_ name: String, _ body: String, _ quality: String) -> some View {
    VStack(alignment: .leading, spacing: 8) {
      Text(name).font(.headline)
      Text(quality).font(.caption).foregroundStyle(.secondary)
      ScrollView {
        Text(body.isEmpty ? "가사 없음" : body).textSelection(.enabled).lineSpacing(5)
          .frame(maxWidth: .infinity, alignment: .leading).padding(14)
      }.background(.quaternary.opacity(0.4), in: RoundedRectangle(cornerRadius: 10))
    }.frame(maxWidth: .infinity)
  }
  var body: some View {
    VStack(alignment: .leading, spacing: 14) {
      if let t = s.track(proposal.id) {
        Text("가사 비교").font(.title2.bold())
        Text(hit.artist + "  ·  " + hit.title + "  ·  " + hit.album).font(.headline).lineLimit(2)
        Text(
          LyricOrigin.shown(hit.source)
            + (hit.duration > 0
              ? String(format: "  ·  길이 차이 %+.2f초", hit.duration - t.duration) : "  ·  길이 확인 필요")
        ).foregroundStyle(.secondary)
        if !hit.reason.isEmpty { Text(hit.reason).foregroundStyle(.secondary) }
        if t.linkInfo.locked {
          Label("잠금 상태입니다. 직접 선택하면 가사가 바뀝니다.", systemImage: "lock").foregroundStyle(.orange)
        }
        if LyricQuality.body(draft ?? t.lyrics) != LyricQuality.body(hit.text)
          && !(draft ?? t.lyrics).isEmpty
        {
          Text("본문이 다릅니다. 번역과 발음의 줄 순서도 확인하세요.").foregroundStyle(.orange)
        }
        HStack(spacing: 16) {
          column(
            "기존 가사", draft ?? t.lyrics,
            LyricOrigin.shown(t.linkInfo.source) + " · " + LyricQuality(draft ?? t.lyrics, t.duration).label)
          column("새 가사", hit.text, LyricQuality(hit.text, t.duration).label)
        }
        if !error.isEmpty { Text(error).foregroundStyle(.red) }
        HStack {
          Button("이 가사 빼기") {
            guard proposal.matches(t) else {
              error = "곡 정보가 바뀌었습니다."
              return
            }
            s.edit(t.id) { v in
              if hit.providerID { v.linkInfo.rejected.insert(hit.source) }
              v.linkInfo.rejected.insert(LyricMatch.rejectedBody(hit.text))
            }
            s.persist()
            s.lyricJobs.resolve(t.id, saved: false)
            dismiss()
          }
          Spacer()
          Button("취소") { dismiss() }.keyboardShortcut(.cancelAction)
          Button(applyToEditor == nil ? "이 가사 사용" : "편집기에 불러오기") {
            guard proposal.matches(t) else {
              error = "곡 정보가 바뀌었습니다. 다시 검색하세요."
              return
            }
            if let applyToEditor {
              applyToEditor(hit)
              dismiss()
              return
            }
            busy = true
            Task {
              defer { busy = false }
              do {
                try await s.lyricJobs.accept(proposal, manual: true, sidecar: sidecar)
                dismiss()
              } catch { self.error = error.localizedDescription }
            }
          }.buttonStyle(.borderedProminent)
        }.disabled(busy)
      } else {
        Text("곡이 보관함에서 삭제되었습니다.")
        Button("닫기") { dismiss() }
      }
    }.padding(24).frame(width: 780, height: 585)
  }
}

struct LyricCenter: View {
  @ObservedObject var s: MusicStore
  @ObservedObject var jobs: LyricJobs
  @Environment(\.dismiss) private var dismiss
  @State private var scope = "all"
  @State private var group = "전체"
  @State private var filter = ""
  @State private var audit = LyricAudit([])
  @State private var rows = [UUID]()
  @State private var selected: UUID?
  @State private var proposal: LyricProposal?
  @State private var editor: Track?
  @State private var action: LyricOperation?
  @State private var targets = [Track]()
  @State private var cancel = false
  @State private var scanning = false
  @State private var identity = UUID()
  @State private var confirm = false
  @State private var scopes = [String: String]()
  @State private var panel = 0
  init(_ store: MusicStore, _ request: LyricPanelRequest) {
    self.s = store
    self.jobs = store.lyricJobs
    _selected = State(initialValue: request.song)
    _proposal = State(initialValue: request.proposal)
    _scope = State(initialValue: request.selected ? "selection" : "all")
  }
  func scoped() -> [Track] {
    if scope == "selection" { return s.tracks.filter { s.selection.contains($0.id) } }
    if let list = s.playlists.first(where: { $0.id.uuidString == scope }) {
      return list.trackIDs.compactMap(s.track)
    }
    if scope.hasPrefix("folder:") {
      return s.tracks.filter { "folder:" + $0.url.deletingLastPathComponent().path == scope }
    }
    if scope.hasPrefix("album:") { return s.tracks.filter { "album:" + $0.album == scope } }
    return scope == "all" ? s.tracks : []
  }
  func scan() {
    guard s.ready else { return }
    scanning = true
    let run = UUID()
    identity = run
    let songs = scoped()
    let all = s.tracks
    Task {
      let (report, scopeOptions) = await Task.detached(priority: .utility) {
        var options = [String: String]()
        for t in all {
          let path = t.url.deletingLastPathComponent().path
          options["folder:" + path] = path
          if !t.album.isEmpty { options["album:" + t.album] = t.album }
        }
        return (LyricAudit(songs), options)
      }.value
      guard identity == run else { return }
      scopes = scopeOptions
      audit = report
      var seen = Set<UUID>()
      rows = songs.map(\.id).filter { seen.insert($0).inserted }
      if group != "전체" && audit.groups[group] == nil { group = "전체" }
      if let selected, !rows.contains(selected) { self.selected = nil }
      scanning = false
    }
  }
  func offer(_ op: LyricOperation) {
    let ids: [UUID]
    switch op {
    case .fill: ids = audit.fill
    case .upgrade: ids = audit.upgrade
    case .check: ids = audit.available
    case .undo:
      ids = s.tracks.filter {
        !jobs.prefs.last.isEmpty && $0.linkInfo.batch == jobs.prefs.last && !$0.lyricProtected
      }.map(\.id)
    }
    targets = ids.compactMap(s.track)
    action = op
    confirm = true
  }
  var shown: [UUID] {
    let ids: [UUID]
    if panel == 0 {
      ids = group == "전체" ? rows : audit.groups[group] ?? []
    } else {
      ids = rows.filter { id in
        guard let item = jobs.items[id] else { return false }
        return panel == 1 || (panel == 2 && item.state == .review)
          || (panel == 3 && item.state == .failed)
      }
    }
    if filter.isEmpty { return ids }
    return ids.filter { id in
      guard let t = s.track(id) else { return false }
      return (t.artist + " " + t.title).localizedCaseInsensitiveContains(filter)
    }
  }
  @ViewBuilder var scopeMenu: some View {
    Picker("범위", selection: $scope) {
      Text("보관함 전체").tag("all")
      Text("선택한 곡 · \(s.selection.count)").tag("selection")
      Section("재생목록") { ForEach(s.playlists) { list in Text(list.name).tag(list.id.uuidString) } }
      ForEach(["folder:", "album:"], id: \.self) { prefix in
        Section(prefix == "folder:" ? "폴더" : "앨범") {
          ForEach(scopes.keys.filter { $0.hasPrefix(prefix) }.sorted(), id: \.self) { k in
            Text(scopes[k] ?? "").tag(k)
          }
        }
      }
    }.frame(maxWidth: 320).onChange(of: scope) { _, _ in
      group = "전체"
      panel = 0
      selected = nil
      scan()
    }
  }
  var header: some View {
    VStack(alignment: .leading, spacing: 12) {
      HStack {
        Text("가사 관리").font(.title2.bold())
        scopeMenu
        Text("\(rows.count)곡").foregroundStyle(.secondary)
        Spacer()
        if scanning { ProgressView().controlSize(.small) }
        Button("다시 검사", action: scan).disabled(scanning)
        Button("닫기") { dismiss() }.keyboardShortcut(.cancelAction)
      }
      HStack {
        if !audit.fill.isEmpty {
          Button("빠진 가사 찾기 · \(audit.fill.count)곡") { offer(.fill) }.buttonStyle(.borderedProminent)
        }
        if !audit.upgrade.isEmpty {
          Button("시간 있는 가사로 바꾸기 · \(audit.upgrade.count)곡") { offer(.upgrade) }
        }
        if !audit.check.isEmpty {
          Button("확인할 가사 · \(audit.check.count)곡") {
            panel = 0
            group = "확인 필요"
            selected = audit.check.first
          }
        }
        if !scanning, !rows.isEmpty, audit.fill.isEmpty, audit.upgrade.isEmpty, audit.check.isEmpty {
          Label("모든 곡에 시간 있는 가사가 들어 있습니다", systemImage: "checkmark.circle").foregroundStyle(.secondary)
        }
        Spacer()
        Menu("더 보기") {
          Button("이미 있는 가사도 다시 찾아 비교하기…") { offer(.check) }.disabled(audit.available.isEmpty)
          Button("최근에 한꺼번에 바꾼 가사 되돌리기…") { offer(.undo) }.disabled(jobs.prefs.last.isEmpty)
        }.fixedSize()
      }.disabled(scanning)
      if jobs.running || jobs.pending > 0 || !jobs.items.isEmpty {
        HStack {
          if jobs.running { ProgressView().controlSize(.small) }
          Text(jobs.status).font(.callout).lineLimit(1).help(jobs.status)
          Spacer()
          if jobs.pending > 0 {
            Button(jobs.prefs.paused ? "이어서 찾기" : "잠시 멈추기") {
              if jobs.prefs.paused { jobs.resume() } else { jobs.pause() }
            }
            Button("그만 찾기") { cancel = true }
          } else if jobs.items.values.contains(where: { $0.state == .failed }) {
            Button("못 찾은 곡 다시 찾기") {
              jobs.retry()
              panel = 1
            }
          }
        }
      }
    }
  }
  var listing: some View {
    VStack(spacing: 8) {
      if !jobs.items.isEmpty {
        Picker("", selection: $panel) {
          Text("모든 곡").tag(0)
          Text("찾은 결과").tag(1)
          Text("비교할 가사").tag(2)
          Text("못 찾음").tag(3)
        }.pickerStyle(.segmented).labelsHidden()
      }
      if panel == 0 {
        Picker("보기", selection: $group) {
          Text("전체").tag("전체")
          ForEach(audit.groups.keys.sorted(), id: \.self) { key in
            Text(key + " · " + String(audit.groups[key]?.count ?? 0)).tag(key)
          }
        }
      }
      TextField("곡명 또는 가수 검색", text: $filter).textFieldStyle(.roundedBorder)
      List(shown, id: \.self, selection: $selected) { id in
        if let t = s.track(id) {
          VStack(alignment: .leading, spacing: 3) {
            Text(t.title).fontWeight(.medium).lineLimit(1)
            Text(t.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            if panel != 0, let row = jobs.items[id] {
              Text(row.state.rawValue + " · " + LyricOrigin.shown(row.note)).font(.caption).lineLimit(2)
            } else if let note = audit.notes[id] {
              Text(note).font(.caption).foregroundStyle(.orange)
            }
          }.padding(.vertical, 3).tag(id)
        }
      }.listStyle(.inset).overlay {
        if shown.isEmpty && !scanning { Text("해당하는 곡이 없습니다").foregroundStyle(.secondary) }
      }
    }.frame(width: 305)
  }
  var body: some View {
    VStack(alignment: .leading, spacing: 14) {
      header
      Divider()
      HStack(alignment: .top, spacing: 18) {
        listing
        Divider()
        if let selected, let t = s.track(selected) {
          LyricDetail(s: s, jobs: jobs, t: t, proposal: $proposal, editor: $editor).id(t.id)
        } else {
          VStack(alignment: .leading, spacing: 18) {
            Label("내 음악의 가사", systemImage: "text.badge.checkmark").font(.headline)
            LazyVGrid(
              columns: [GridItem(.flexible()), GridItem(.flexible())], alignment: .leading,
              spacing: 10
            ) {
              ForEach(audit.groups.keys.sorted(), id: \.self) { key in
                Button {
                  panel = 0
                  group = key
                  filter = ""
                } label: {
                  HStack {
                    Text(key)
                    Spacer()
                    Text("\(audit.groups[key]?.count ?? 0)").monospacedDigit()
                  }.padding(6)
                }
              }
            }
            Text("왼쪽에서 곡을 고르면 가사를 보고, 다시 찾고, 시간을 맞출 수 있습니다.").foregroundStyle(
              .secondary)
          }.frame(maxWidth: .infinity, alignment: .leading)
        }
      }
      Divider()
      HStack {
        Toggle("새 곡의 가사 저절로 찾기", isOn: $jobs.prefs.auto)
        Toggle("Wi-Fi에서만 여러 곡 찾기", isOn: Binding(get: { jobs.prefs.wifi }, set: jobs.changeWiFi))
        Toggle("가사 앞에 시간 표시", isOn: $jobs.prefs.showTime)
        Toggle("다 찾으면 알리기", isOn: Binding(get: { jobs.prefs.alerts == true }, set: jobs.notifications))
      }
      Text(
        "가사를 찾을 때 곡명·가수·앨범만 보내고 음원은 보내지 않습니다."
      ).font(.caption).foregroundStyle(.secondary)
    }.padding(22).frame(width: 910, height: 644)
      .onAppear { scan() }
      .onChange(of: panel) { _, _ in
        if let selected, !shown.contains(selected) { self.selected = nil }
      }
      .onChange(of: group) { _, _ in
        if let selected, !shown.contains(selected) { self.selected = nil }
      }
      .onChange(of: s.ready) { _, ready in if ready { scan() } }
      .onChange(of: jobs.running) { _, active in if !active { scan() } }
      .onChange(of: jobs.revision) { _, _ in if !jobs.running { scan() } }
      .alert(action?.rawValue ?? "가사 관리", isPresented: $confirm) {
        Button("취소", role: .cancel) {}
        if let action, !targets.isEmpty {
          Button(action == .undo ? "되돌리기" : "시작") {
            jobs.enqueue(targets, action)
            panel = 1
            filter = ""
          }
        }
      } message: {
        Text(
          "\(targets.count)곡 · "
            + (action == .undo
              ? "마지막으로 한꺼번에 바꾼 곡 가운데 그 뒤에 고치지 않은 곡만 되돌립니다."
              : action == .check
                ? "찾은 가사는 저장하지 않고 ‘비교할 가사’에 모읍니다."
                : "확실히 맞는 가사만 저장합니다. 직접 넣거나 고친 가사는 바꾸지 않고, 헷갈리는 가사는 ‘비교할 가사’에 모읍니다."))
      }
      .alert("가사를 그만 찾을까요?", isPresented: $cancel) {
        Button("계속 찾기", role: .cancel) {}
        Button("그만 찾기", role: .destructive) { jobs.cancel() }
      } message: {
        Text("이미 저장한 가사와 비교할 가사는 그대로 있습니다.")
      }
      .sheet(item: $proposal) { p in LyricCompare(s: s, proposal: p) }
      .sheet(item: $editor, onDismiss: scan) { t in
        TrackEditor(track: t, startLyrics: true).environmentObject(s).environmentObject(
          s.settings ?? AppSettings())
      }
  }
}
struct LyricDetail: View {
  @ObservedObject var s: MusicStore
  @ObservedObject var jobs: LyricJobs
  let t: Track
  @Binding var proposal: LyricProposal?
  @Binding var editor: Track?
  @State private var original = ""
  @State private var artist = ""
  @State private var code = ""
  @State private var message = ""
  @State private var busy = false
  @State private var version: LyricSnapshot?
  @State private var history = [LyricSnapshot]()
  @State private var named = false
  func change(_ apply: (inout LyricInfo) -> Void) {
    guard s.track(t.id)?.lyricStamp == t.lyricStamp else {
      message = "곡 정보가 변경되었습니다."
      return
    }
    s.edit(t.id) { apply(&$0.linkInfo) }
    s.persist { ok in message = ok ? "저장했습니다." : "보관함 저장 실패" }
    jobs.revision += 1
  }
  func find(_ estimate: Bool = false, _ song: Track? = nil) {
    let before = song ?? t
    busy = true
    message = estimate ? "노래를 듣고 시간을 맞추는 중…" : "가사를 찾는 중…"
    Task {
      defer { busy = false }
      do {
        let candidate: LyricProposal
        if estimate {
          let file = before.lyricFileStamp
          let hit = try await Task.detached(priority: .utility) { try LyricDraft.estimate(before) }
            .value
          candidate = LyricProposal(before, hit, file: file)
        } else {
          candidate = try await jobs.single(before)
        }
        guard let current = s.track(before.id), candidate.matches(current) else {
          message = "곡이 변경되었습니다."
          return
        }
        proposal = candidate
        message = ""
      } catch { message = error.localizedDescription }
    }
  }
  var links: some View {
    VStack(alignment: .leading, spacing: 8) {
      HStack {
        TextField("찾을 때 쓸 곡명", text: $original)
        TextField("찾을 때 쓸 가수", text: $artist)
      }
      TextField("녹음 번호 (ISRC 등, 알 때만)", text: $code)
      HStack {
        Button("이 이름으로 찾기") {
          let id = LyricsService.clean(code)
          guard id.isEmpty || LyricLookup.validID(id) else {
            message = "녹음 번호를 확인하세요."
            return
          }
          change {
            $0.title = LyricsService.clean(original)
            $0.artist = LyricsService.clean(artist)
            $0.recording = id
            $0.source = ""
          }
          if let live = s.track(t.id) { find(false, live) }
        }.disabled(busy)
        if !(original + artist + code).isEmpty {
          Button("적은 이름 지우기") {
            original = ""
            artist = ""
            code = ""
            change {
              $0.title = ""
              $0.artist = ""
              $0.recording = ""
              $0.source = ""
            }
          }
        }
        if !t.linkInfo.rejected.isEmpty {
          Button("제외한 가사 다시 보기") { change { $0.rejected = [] } }
        }
      }
      Text("여기 적은 이름은 가사를 찾을 때만 씁니다. 보관함의 이름은 바뀌지 않습니다.").font(.caption).foregroundStyle(.secondary)
    }.textFieldStyle(.roundedBorder)
  }
  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 12) {
        Text(t.title).font(.title3.bold()).textSelection(.enabled)
        Text(t.subtitle + " · " + t.album + " · " + clockText(t.duration)).foregroundStyle(
          .secondary)
        Text(
          (t.instrumental ? "연주곡" : LyricQuality(t.lyrics, t.duration).label) + "  "
            + LyricOrigin.shown(t.linkInfo.source)
        ).font(.callout)
        if let row = jobs.items[t.id] {
          Text(row.state.rawValue + " · " + LyricOrigin.shown(row.note)).font(.caption)
          if row.state == .review {
            Button("찾은 가사와 비교…") {
              if let p = jobs.review(t.id), p.matches(t) {
                proposal = p
              } else {
                message = "곡 정보가 바뀌었습니다. 다시 검색하세요."
              }
            }.buttonStyle(.borderedProminent)
          }
        }
        if !message.isEmpty { Text(message).foregroundStyle(.secondary).textSelection(.enabled) }
        HStack {
          Button("자동으로 찾기") { find() }.buttonStyle(.borderedProminent).disabled(busy)
          Button("직접 찾기 · 편집…") { editor = t }
          if !t.needsWords { Button("시간 자동으로 맞추기") { find(true) }.disabled(busy) }
        }
        HStack {
          Button(t.linkInfo.locked ? "바뀌지 않게 잠근 것 풀기" : "바뀌지 않게 잠그기") { change { $0.locked.toggle() } }
          Button(t.instrumental ? "가사 있는 곡으로" : "가사 없는 연주곡으로") {
            let b = !t.instrumental
            change { $0.instrumental = b }
          }
          Button("틀린 가사예요 · 다시 찾기…") {
            let info = t.linkInfo
            change {
              $0.wrong = true
              if info.source.contains(":") { $0.rejected.insert(info.source) }
              if !t.needsWords { $0.rejected.insert(LyricMatch.rejectedBody(t.lyrics)) }
              $0.title = ""
              $0.artist = ""
              $0.source = ""
              $0.recording = ""
            }
            original = ""
            artist = ""
            code = ""
            if let live = s.track(t.id) { editor = live }
          }
        }
        HStack {
          Stepper(
            value: Binding(
              get: { t.linkInfo.correction }, set: { value in change { $0.correction = value } }),
            in: -60...60, step: 0.1
          ) {
            Text(String(format: "이 곡 가사 시간 %+.1f초", t.linkInfo.correction))
          }
          Button("되돌리기") { change { $0.correction = 0 } }.disabled(t.linkInfo.correction == 0)
          Spacer()
          Menu("이전 가사 복원") {
            ForEach(history) { v in
              Button(v.date.formatted() + " · " + (v.text.isEmpty ? "가사 없음" : LyricOrigin.shown(v.link.source))) {
                version = v
              }
            }
          }.disabled(history.isEmpty).fixedSize()
        }
        Divider()
        DisclosureGroup("잘 안 찾아질 때 · 다른 이름으로 찾기", isExpanded: $named) { links.padding(.top, 8) }
        Divider()
        Text(t.lyrics.isEmpty ? "저장된 가사가 없습니다." : t.lyrics).textSelection(.enabled).lineSpacing(4)
          .frame(maxWidth: .infinity, alignment: .leading)
      }.padding(.trailing, 12).padding(.bottom, 10)
    }.frame(maxWidth: .infinity)
      .onAppear {
        original = t.linkInfo.title
        artist = t.linkInfo.artist
        code = t.linkInfo.recording
        history = jobs.versions(t.id)
        named = !(original + artist + code).isEmpty
      }
      .onChange(of: t.linkInfo) { _, v in
        original = v.title
        artist = v.artist
        code = v.recording
        history = jobs.versions(t.id)
      }
      .onChange(of: t.lyrics) { _, _ in history = jobs.versions(t.id) }
      .alert(
        "가사와 곡별 보정값을 복원할까요?",
        isPresented: Binding(get: { version != nil }, set: { if !$0 { version = nil } }),
        presenting: version
      ) { v in
        Button("취소", role: .cancel) {}
        Button("복원") {
          Task {
            do {
              try await jobs.restore(t, v)
              message = "복원했습니다."
            } catch { message = error.localizedDescription }
          }
        }
      } message: { v in
        Text(v.text.isEmpty ? "가사가 없던 상태로 돌아갑니다." : String(v.text.prefix(240)))
      }
  }
}
struct LyricClock: View {
  @ObservedObject var jobs: LyricJobs
  let time: Double
  var body: some View {
    if jobs.prefs.showTime {
      Text(Chapters.time(time)).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
    }
  }
}

struct LyricProgress: View {
  @ObservedObject var jobs: LyricJobs
  var open: () -> Void
  var body: some View {
    if jobs.running || (jobs.prefs.paused && jobs.pending > 0) {
      HStack {
        if jobs.running { ProgressView().controlSize(.small) }
        Text(jobs.status).lineLimit(1).font(.callout)
        Spacer()
        Button(jobs.prefs.paused ? "이어서 찾기" : "잠시 멈추기") {
          if jobs.prefs.paused { jobs.resume() } else { jobs.pause() }
        }
        Button("가사 관리", action: open)
      }.padding(10)
    }
  }
}
