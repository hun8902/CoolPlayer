package com.coolplayer.remote;

import android.app.Activity;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.google.android.gms.wearable.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public final class WatchActivity extends Activity
    implements MessageClient.OnMessageReceivedListener {
  final Handler h = new Handler(Looper.getMainLooper());
  TextView title, artist, position, toggle;
  String phone;
  boolean active;
  long last;

  private static String words(Context context, String ko, String en, String ja) {
    String language = context.getResources().getConfiguration().getLocales().get(0).getLanguage();
    return language.equals("ko") ? ko : language.equals("ja") ? ja : en;
  }

  int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  TextView text(String value, int size, int color) {
    TextView v = new TextView(this);
    v.setGravity(Gravity.CENTER);
    v.setTextSize(size);
    v.setTextColor(color);
    v.setText(value);
    v.setMaxLines(2);
    v.setEllipsize(android.text.TextUtils.TruncateAt.END);
    return v;
  }

  LinearLayout line(LinearLayout box) {
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER);
    row.setPadding(0, dp(3), 0, dp(3));
    box.addView(row, new LinearLayout.LayoutParams(-1, -2));
    return row;
  }

  TextView action(LinearLayout row, String label, String key, String description) {
    boolean main = key.equals("toggle");
    TextView v = text(label, main ? 20 : 14, main ? Color.BLACK : Color.WHITE);
    v.setContentDescription(description);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(main ? 0xffacc6ff : 0xff242830);
    bg.setCornerRadius(dp(30));
    v.setBackground(bg);
    v.setOnClickListener(
        x -> {
          x.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
          send(key);
        });
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1);
    lp.setMargins(dp(2), 0, dp(2), 0);
    row.addView(v, lp);
    return v;
  }

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    ScrollView root = new ScrollView(this);
    root.setBackgroundColor(Color.BLACK);
    root.setVerticalScrollBarEnabled(false);
    root.requestFocus();
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setGravity(Gravity.CENTER);
    box.setPadding(dp(15), dp(26), dp(15), dp(36));
    box.addView(title = text("Cool Player", 16, Color.WHITE));
    title.setTypeface(Typeface.DEFAULT_BOLD);
    box.addView(artist = text(words(this, "휴대폰 연결 중", "Connecting to phone", "スマートフォンに接続中"), 12, 0xffaebbd7));
    box.addView(position = text("", 12, 0xffacc6ff));
    LinearLayout controls = line(box);
    action(controls, "◀◀", "previous", words(this, "이전 곡", "Previous song", "前の曲"));
    toggle = action(controls, "▶", "toggle", words(this, "재생 또는 일시정지", "Play or pause", "再生または一時停止"));
    action(controls, "▶▶", "next", words(this, "다음 곡", "Next song", "次の曲"));
    LinearLayout seek = line(box);
    action(seek, words(this, "−10초", "−10 s", "−10秒"), "back", words(this, "10초 뒤로", "Back 10 seconds", "10秒戻る"));
    action(seek, words(this, "+10초", "+10 s", "+10秒"), "forward", words(this, "10초 앞으로", "Forward 10 seconds", "10秒進む"));
    LinearLayout extra = line(box);
    action(extra, "★", "favorite", words(this, "즐겨찾기 변경", "Toggle favorite", "お気に入りを切り替え"));
    action(extra, words(this, "북마크", "Bookmark", "ブックマーク"), "bookmark", words(this, "북마크 저장", "Save bookmark", "ブックマークを保存"));
    root.addView(box);
    setContentView(root);
  }

  void send(String command) {
    if (!active) return;
    if (phone == null) {
      if (!"status".equals(command)) Toast.makeText(this, words(this, "휴대폰을 연결하세요", "Connect your phone", "スマートフォンを接続してください"), Toast.LENGTH_SHORT).show();
      return;
    }
    Wearable.getMessageClient(this)
        .sendMessage(phone, "/coolplayer/v1/command", command.getBytes(StandardCharsets.UTF_8))
        .addOnFailureListener(
            this,
            e -> {
              if (!active) return;
              resetControls();
              phone = null;
              artist.setText(words(WatchActivity.this, "휴대폰 연결 확인", "Check phone connection", "スマートフォンの接続を確認"));
            });
  }

  final Runnable refresh =
      new Runnable() {
        public void run() {
          if (!active) return;
          if (phone == null) {
            Wearable.getNodeClient(WatchActivity.this)
                .getConnectedNodes()
                .addOnSuccessListener(
                    WatchActivity.this,
                    nodes -> {
                      if (!active) return;
                      for (Node n : nodes)
                        if (n.isNearby()) {
                          phone = n.getId();
                          send("status");
                          return;
                        }
                      artist.setText(words(WatchActivity.this, "휴대폰을 연결하세요", "Connect your phone", "スマートフォンを接続してください"));
                    })
                .addOnFailureListener(WatchActivity.this, e -> artist.setText(words(WatchActivity.this, "연결을 확인하세요", "Check the connection", "接続を確認してください")));
          } else send("status");
          if (SystemClock.elapsedRealtime() - last > 9000) {
            resetControls();
            title.setText("Cool Player");
            artist.setText(words(WatchActivity.this, "휴대폰 앱 연결 확인", "Check the phone app", "スマートフォンのアプリを確認"));
            position.setText("");
            phone = null;
          }
          h.postDelayed(this, 3000);
        }
      };

  @Override
  protected void onStart() {
    super.onStart();
    active = true;
    last = SystemClock.elapsedRealtime();
    Wearable.getMessageClient(this).addListener(this);
    h.post(refresh);
  }

  void resetControls() {
    toggle.setText("▶");
    toggle.setContentDescription(words(this, "휴대폰 연결 필요", "Phone connection needed", "スマートフォンの接続が必要です"));
    position.setText("");
  }

  @Override
  protected void onStop() {
    active = false;
    phone = null;
    resetControls();
    h.removeCallbacks(refresh);
    Wearable.getMessageClient(this).removeListener(this);
    super.onStop();
  }

  @Override
  public void onMessageReceived(MessageEvent e) {
    if (!active
        || !"/coolplayer/v1/state".equals(e.getPath())
        || !e.getSourceNodeId().equals(phone)
        || e.getData().length > 8192) return;
    try {
      JSONObject j = new JSONObject(new String(e.getData(), StandardCharsets.UTF_8));
      last = SystemClock.elapsedRealtime();
      title.setText(j.optString("title", "Cool Player"));
      artist.setText(j.optString("status", j.optString("artist", "")));
      position.setText(j.optString("time", ""));
      toggle.setText(j.optBoolean("playing") ? "Ⅱ" : "▶");
      toggle.setContentDescription(j.optBoolean("playing") ? words(this, "일시정지", "Pause", "一時停止") : words(this, "재생", "Play", "再生"));
      if (j.has("notice")) Toast.makeText(this, j.optString("notice"), Toast.LENGTH_SHORT).show();
    } catch (Exception ignored) {
    }
  }
}
