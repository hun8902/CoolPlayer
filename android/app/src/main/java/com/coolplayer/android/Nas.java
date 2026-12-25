package com.coolplayer.android;

import android.text.InputType;
import android.view.*;
import android.widget.*;
import com.coolplayer.android.RemoteFiles.*;
import com.coolplayer.android.RemoteLogins.Login;
import java.io.*;
import java.net.URI;
import java.util.*;

/** Connection details of a music server, and what is being saved from it. */
final class Nas {
  private static final String[] KINDS = {"NAS 공유 폴더 (SMB)", "WebDAV", "음악 목록 (M3U)"};
  final Studio s;
  final MainActivity a;
  final RemoteMusic remote;

  Nas(RemoteMusic r) {
    remote = r;
    s = r.s;
    a = s.a;
  }

  static URI address(String raw) throws Exception {
    URI u = RemoteFiles.address(raw);
    if (u.getScheme().equals("smb") && u.getPath().length() < 3) throw new Failure(Problem.SHARE);
    return u;
  }

  static URI child(URI root, String href, boolean folder) {
    URI u = RemoteFiles.child(root, href, folder);
    return u == null || folder || RemoteFiles.song(u.getPath()) ? u : null;
  }

  static List<URI> parse(URI base, InputStream in) throws Exception {
    List<URI> out = new ArrayList<>();
    for (Entry e : RemoteWeb.parse(base, in)) if (e.folder || RemoteFiles.song(e.name)) out.add(e.uri);
    return out;
  }

  void login() { edit(null, null, null); }

  /** Adds what is usually left out, so that "192.168.0.2/music" is enough. */
  static String complete(String typed, int kind) {
    String raw = typed.trim();
    if (raw.contains("://") || raw.startsWith("\\\\")) return raw;
    return (kind == 0 ? "smb://" : "https://") + raw.replace('\\', '/');
  }

  /** The address as someone would type it. */
  static String readable(String address) {
    String plain = android.net.Uri.decode(address);
    return (plain.contains("%") ? address : plain).replaceFirst("^smb://", "").replaceFirst("(?<=.)/$", "");
  }

  /** @return what is wrong with an address for this kind of server, or null. */
  static String problem(String typed, int kind) {
    if (typed.isEmpty()) return "서버 주소를 입력해 주세요";
    try {
      URI u = RemoteFiles.address(complete(typed, kind));
      boolean smb = u.getScheme().equals("smb");
      if (smb != (kind == 0)) return "주소와 연결 방식이 맞지 않습니다";
      if (smb && u.getPath().length() < 3) return "공유 폴더 이름까지 입력해 주세요. 예: 192.168.0.2/music";
      if (kind == 2 && !RemoteWeb.playlist(u)) return ".m3u 또는 .m3u8로 끝나는 주소를 입력해 주세요";
      if (kind == 1 && RemoteWeb.playlist(u)) return "주소와 연결 방식이 맞지 않습니다";
      if (kind == 2 && u.getScheme().equals("http")) return "음악 목록은 https 주소만 사용할 수 있습니다";
      String host = RemoteFiles.host(u);
      if (u.getScheme().equals("http") && host.matches("[0-9.]+|.*:.*")
          && !RemoteFiles.home(java.net.InetAddress.getByName(host))) return Problem.PLAIN.words;
      return null;
    } catch (IOException e) {
      return kind == 0 ? "서버 주소를 확인해 주세요. 예: 192.168.0.2/music" : "서버 주소를 확인해 주세요. 예: https://nas.example.com/music";
    }
  }

  /** @param draft values to start from after a warning was declined, or null. */
  void edit(Login before, Login draft, String typed) {
    Login from = draft != null ? draft : before;
    int[] kind = {from == null || from.smb() ? 0 : from.list() ? 2 : 1};
    boolean[] ask = {from != null && from.ask};
    Panel p = new Panel(a, before == null ? "서버 추가" : "연결 정보");
    p.choice("연결 방식", KINDS, kind[0], i -> kind[0] = i);
    Panel.Field address = p.text("서버 주소", from == null ? "" : readable(from.address)).hint("192.168.0.2/music").rule(v -> problem(v, kind[0]));
    address.input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    Panel.Field user = p.text("사용자 이름", from == null ? "" : from.user)
        .rule(v -> kind[0] == 0 && v.isEmpty() ? "NAS의 사용자 이름을 입력해 주세요" : null);
    user.input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
    boolean kept = before != null && !RemoteLogins.needsPassword(before) && !before.user.isEmpty();
    Panel.Field password = p.text("암호", typed == null ? "" : typed);
    if (kept) password.hint("바꾸지 않으려면 비워 두세요");
    secret(password.input);
    Panel.Field name = p.text("표시할 이름 (선택)", from == null ? "" : from.name);
    p.toggle("연결할 때마다 암호 묻기", ask[0], on -> ask[0] = on);
    p.note("암호는 이 기기에서만 풀 수 있게 암호화해 저장하며, 백업에 포함하지 않습니다.");
    password.rule(v -> v.isEmpty() && !kept && !user.text().isEmpty() ? "암호를 입력해 주세요" : null);
    SheetDialog d = p.show("연결", () -> {
      Login next = new Login(before == null ? "draft000" : before.id);
      try {
        URI u = RemoteFiles.address(complete(address.text(), kind[0]));
        next.address = u.toString();
        next.user = user.text();
        next.name = name.text().isEmpty() ? RemoteFiles.host(u) : name.text();
        next.ask = ask[0];
        // Not trimmed: a password may begin or end with a space.
        String secret = password.input.getText().toString();
        boolean sameServer = before != null && RemoteFiles.sameServer(before.root(), u) && before.user.equals(next.user);
        if (kept && secret.isEmpty() && !sameServer && !next.user.isEmpty())
          return "서버나 사용자 이름을 바꾸면 암호도 다시 입력해야 합니다";
        next.plain = u.getScheme().equals("http") && before != null && before.plain && sameServer;
        password.input.setText("");
        String pass = secret.isEmpty() && kept ? null : secret;
        if (u.getScheme().equals("http") && !next.plain) warn(before, next, pass);
        else connect(before, next, pass);
        return null;
      } catch (Failure e) {
        return e.problem.words;
      }
    });
    protect(d);
  }

  private void warn(Login before, Login next, String password) {
    boolean[] accepted = {false};
    SheetDialog d = new SheetDialog.Builder(a)
        .setTitle("암호화되지 않은 연결")
        .setMessage("http 주소는 암호와 음악이 암호화되지 않은 채 전송됩니다. 같은 네트워크에 있는 다른 사람이 볼 수 있습니다.\n\n"
            + "집 안의 서버일 때만 사용하고, 공용 Wi-Fi에서는 연결하지 마세요. 가능하면 https나 SMB를 사용하세요.")
        .setPositiveButton("위험을 이해하고 연결", (x, w) -> {
          accepted[0] = true;
          next.plain = true;
          connect(before, next, password);
        })
        .setNegativeButton("주소 바꾸기", null)
        .show();
    d.setOnDismissListener(x -> {
      if (!accepted[0] && !a.destroyed) edit(before, next, password);
    });
  }

  private void connect(Login before, Login draft, String password) {
    Login next = draft;
    if (before == null) {
      next = new Login(RemoteLogins.identity(a, draft));
      next.name = draft.name;
      next.address = draft.address;
      next.user = draft.user;
      next.ask = draft.ask;
      next.plain = draft.plain;
    }
    if (!RemoteLogins.save(a, next, password))
      a.toast("연결 정보를 저장하지 못했습니다. 이번에만 연결합니다");
    new RemoteBrowser(this, next).show();
  }

  static void secret(EditText field) {
    field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        | android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
  }

  static void protect(SheetDialog d) {
    if (d.getWindow() != null) d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
  }

  /** Asks for a password that is missing or no longer right. */
  void password(Login l, Runnable then) {
    Panel p = new Panel(a, "암호 입력");
    p.note(l.name + (l.user.isEmpty() ? "" : " · " + l.user));
    Panel.Field field = p.text("암호", "").rule(v -> v.isEmpty() ? "암호를 입력해 주세요" : null);
    secret(field.input);
    protect(p.show("연결", () -> {
      String typed = field.input.getText().toString();
      field.input.setText("");
      if (l.ask) RemoteLogins.enter(l, typed);
      else if (!RemoteLogins.save(a, l, typed)) a.toast("암호를 저장하지 못했습니다. 이번에만 연결합니다");
      then.run();
      return null;
    }));
  }

  /** What is being saved now. The work goes on when this is closed. */
  static void saving(MainActivity a) {
    RemoteSaver.Progress p = RemoteSaver.progress;
    if (p == null) return;
    LinearLayout box = a.column();
    TextView name = a.text("", 15, a.ink), count = a.text("", 13, a.muted);
    name.setMaxLines(2);
    ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    bar.setProgressTintList(android.content.res.ColorStateList.valueOf(a.accent));
    box.addView(name);
    box.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(28)));
    box.addView(count);
    a.space(box, 10);
    box.addView(a.text("화면을 닫아도 저장은 계속됩니다.", 13, a.muted));
    SheetDialog[] d = new SheetDialog[1];
    d[0] = new SheetDialog.Builder(a).setTitle("기기에 저장").setView(box)
        .setNegativeButton("저장 취소", (x, w) -> {
          RemoteSaver.cancel();
          a.toast("저장을 멈췄습니다. 음악 서버에서 이어받을 수 있습니다");
        })
        .show();
    Runnable draw = new Runnable() {
      @Override public void run() {
        if (a.destroyed || !d[0].isShowing()) return;
        if (!p.running) {
          d[0].dismiss();
          result(a, p);
          return;
        }
        name.setText(p.name.isEmpty() ? a.tr("서버에 연결하는 중") : p.name);
        bar.setProgress(p.percent());
        String size = android.text.format.Formatter.formatShortFileSize(a, p.read + p.current);
        if (p.bytes > 0) size += " / " + android.text.format.Formatter.formatShortFileSize(a, p.bytes);
        count.setText((p.done + p.failed) + " / " + p.total + " · " + size);
        a.handler.postDelayed(this, 400);
      }
    };
    draw.run();
  }

  private static void result(MainActivity a, RemoteSaver.Progress p) {
    if (!a.visibleScreen) return;
    if (p.stopped.isEmpty() && p.failed == 0) {
      if (p.done > 0) a.toast("기기에 저장하고 보관함에 추가했습니다");
      return;
    }
    String words = (p.done > 0 ? String.format(a.tr("%d곡을 저장했습니다."), p.done) + "\n" : "")
        + (p.failed > 0 ? String.format(a.tr("%d곡은 서버에 없거나 권한이 없어 저장하지 못했습니다."), p.failed) + "\n" : "")
        + a.tr(p.stopped);
    SheetDialog.Builder b = new SheetDialog.Builder(a).setTitle("저장을 끝내지 못했습니다")
        .setMessage(words.trim()).setNegativeButton("닫기", null);
    if (!RemoteSaver.unfinished(a).isEmpty())
      b.setPositiveButton("이어받기", (d, w) -> RemoteSaver.begin(a, RemoteSaver.unfinished(a)));
    b.show();
  }
}
