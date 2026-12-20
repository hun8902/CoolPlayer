package com.coolplayer.remote;

import android.app.Activity;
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
    box.addView(artist = text("휴대폰 연결 중", 12, 0xffaebbd7));
    box.addView(position = text("", 12, 0xffacc6ff));
    LinearLayout controls = line(box);
    action(controls, "◀◀", "previous", "이전 곡");
    toggle = action(controls, "▶", "toggle", "재생 또는 일시정지");
    action(controls, "▶▶", "next", "다음 곡");
    LinearLayout seek = line(box);
    action(seek, "−10초", "back", "10초 뒤로");
    action(seek, "+10초", "forward", "10초 앞으로");
    LinearLayout extra = line(box);
    action(extra, "★", "favorite", "즐겨찾기 변경");
    action(extra, "북마크", "bookmark", "북마크 저장");
    root.addView(box);
    setContentView(root);
  }

  void send(String command) {
    if (!active) return;
    if (phone == null) {
      if (!"status".equals(command)) Toast.makeText(this, "휴대폰을 연결하세요", Toast.LENGTH_SHORT).show();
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
              artist.setText("휴대폰 연결 확인");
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
                      artist.setText("휴대폰을 연결하세요");
                    })
                .addOnFailureListener(WatchActivity.this, e -> artist.setText("연결을 확인하세요"));
          } else send("status");
          if (SystemClock.elapsedRealtime() - last > 9000) {
            resetControls();
            title.setText("Cool Player");
            artist.setText("휴대폰 앱 연결 확인");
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
    toggle.setContentDescription("휴대폰 연결 필요");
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
      toggle.setContentDescription(j.optBoolean("playing") ? "일시정지" : "재생");
      if (j.has("notice")) Toast.makeText(this, j.optString("notice"), Toast.LENGTH_SHORT).show();
    } catch (Exception ignored) {
    }
  }
}
