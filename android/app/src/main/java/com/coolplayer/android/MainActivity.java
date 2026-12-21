package com.coolplayer.android;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.session.*;
import androidx.media3.session.MediaController;
import com.google.common.util.concurrent.ListenableFuture;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
  Library library;
  final Studio studio = new Studio(this);
  final LyricTools lyricTools=new LyricTools(this);
  final LibraryPages pages = new LibraryPages(this);
  final DeviceMedia deviceMedia = new DeviceMedia(this);
  final LibraryCleanup cleanup = new LibraryCleanup(this);
  final LibraryPanel organizer = new LibraryPanel(this);
  final FileActions files = new FileActions(this);
  final QueuePanel queuePanel = new QueuePanel(this);
  final AudioPanel audioPanel = new AudioPanel(this);
  final MediaPanel media = new MediaPanel(this);
  TextView playerHeading;
  boolean vehicle;

  void vehicleChanged(boolean active) {
    vehicle = active;

    if (active && media.video) {
      media.video = false;
      media.detach();
      if (visibleScreen) handler.post(this::render);
    }
  }

  CarScreenAwake carScreenAwake;
  MediaController player;
  ListenableFuture<MediaController> connection;
  final CoverLoader covers = new CoverLoader();
  final ExecutorService searchIo = Executors.newSingleThreadExecutor();
  final ExecutorService batchIo = Executors.newSingleThreadExecutor();
  final ExecutorService io = Executors.newSingleThreadExecutor();
  final Handler handler = new Handler(Looper.getMainLooper());
  LinearLayout root, body, mini;
  LyricsPanel lyricsPanel;
  FrameLayout screenHost;
  ArtworkBackdrop backdrop;
  boolean renderedNow = false, renderedLyrics = false, renderedFullLyrics = false;
  String renderedTab = "";
  boolean darkTheme;
  android.animation.AnimatorSet screenTransition;

  TextView miniTitle,
      miniArtist,
      miniPlay,
      nowTitle,
      nowArtist,
      elapsed,
      total,
      playButton,
      shuffleButton,
      repeatButton;
  ImageView nowArt, miniArt;
  boolean showPhoneLyrics = false;
  boolean fullLyrics = false;

  androidx.window.java.layout.WindowInfoTrackerCallbackAdapter foldTracker;
  android.graphics.Rect foldBounds = new android.graphics.Rect();
  boolean horizontalFold = false;
  final androidx.core.util.Consumer<androidx.window.layout.WindowLayoutInfo> foldListener =
      info -> {
        android.graphics.Rect next = new android.graphics.Rect();
        boolean horizontal = false;
        for (androidx.window.layout.DisplayFeature f : info.getDisplayFeatures()) {
          if (f instanceof androidx.window.layout.FoldingFeature) {
            androidx.window.layout.FoldingFeature fold = (androidx.window.layout.FoldingFeature) f;
            if (fold.isSeparating()
                || fold.getOcclusionType()
                    == androidx.window.layout.FoldingFeature.OcclusionType.FULL) {
              next.set(fold.getBounds());
              horizontal =
                  fold.getOrientation()
                      == androidx.window.layout.FoldingFeature.Orientation.HORIZONTAL;
              break;
            }
          }
        }
        if (!next.equals(foldBounds) || horizontal != horizontalFold) {
          foldBounds = next;
          horizontalFold = horizontal;
          if (!this.destroyed) render();
        }
      };

  boolean compactLandscapePlayer() {
    Configuration configuration = getResources().getConfiguration();
    return configuration.screenWidthDp > configuration.screenHeightDp
        && configuration.screenHeightDp < 480;
  }

  boolean expanded() {
    return getResources().getConfiguration().screenWidthDp >= 600;
  }

  SeekBar timeline;

  ListView list;
  String albumQuery = "", playlistQuery = "";
  // Remember the top visible row separately for each tab and its detail view.
  final Map<String, int[]> anchors = new LinkedHashMap<String, int[]>(16, .75f, true) {
    protected boolean removeEldestEntry(Map.Entry<String, int[]> entry) { return size() > 32; }
  };
  View scrolling;
  String scrollKey;

  void rememberPosition() {
    if (scrolling instanceof AbsListView) {
      AbsListView rows = (AbsListView) scrolling;
      if (rows.getChildCount() == 0) anchors.remove(scrollKey);
      else anchors.put(scrollKey, new int[]{rows.getFirstVisiblePosition(), rows.getChildAt(0).getTop()});
    } else if (scrolling instanceof ScrollView) anchors.put(scrollKey, new int[]{0, scrolling.getScrollY()});
    scrolling = null;
  }

  void restorePosition(View view, String key) {
    scrolling = view;
    scrollKey = key;
    int[] saved = anchors.get(key);
    if (saved == null) return;
    if (view instanceof AbsListView) {
      AbsListView rows = (AbsListView) view;
      if (saved[0] < rows.getCount()) rows.setSelectionFromTop(saved[0], saved[1]);
    }
    else view.post(() -> { if (scrolling == view) view.scrollTo(0, saved[1]); });
  }

  TrackAdapter adapter;
  ArrayList<Library.Track> visible = new ArrayList<>();

  String artworkTrackId = "", exportTrackId = "";
  String tab = "곡",
      query = "",
      albumFilter = "",
      playlistFilter = "",
      shownId = "",

      lyricTrackId = "";
  int bg, card, ink, muted, accent;
  boolean now = false, dragging = false, importing = false;

  volatile boolean destroyed = false;
  boolean visibleScreen;
  Runnable pendingFile;
  boolean recoveryVisible;

  void showRecovery() {
    if (destroyed || recoveryVisible) return;
    recoveryVisible = true;
    SheetDialog.Builder b =
        new SheetDialog.Builder(this)
            .setTitle("보관함 복구")
            .setMessage(
                "보관함을 열거나 저장하지 못했습니다. 저장 공간을 확인한 뒤 다시 시도하세요. 백업을 복원하면 이후 변경 사항이 제외될 수 있습니다.")
            .setPositiveButton("다시 시도", (d, w) -> retryLibrary(false))
            .setNegativeButton("닫기", (d, w) -> finish());
    LibraryStore store = LibraryStore.get(this);
    if (store.backup.exists() || store.legacy.exists())
      b.setNeutralButton("백업 복원", (d, w) -> retryLibrary(true));
    SheetDialog dialog = b.create();
    dialog.setOnCancelListener(d -> finish());
    dialog.setOnDismissListener(d -> recoveryVisible = false);
    dialog.show();
  }

  void retryLibrary(boolean backup) {
    LibraryStore.writer.execute(
        () -> {
          boolean ok = LibraryStore.get(this).retry(backup);
          runOnUiThread(
              () -> {
                if (!destroyed) {
                  if (ok) {
                    PlaybackService.libraryRestored();
                    recreate();
                  } else {
                    recoveryVisible = false;
                    showRecovery();
                  }
                }
              });
        });
  }

  void scheduleTicker() {
    handler.removeCallbacks(ticker);
    if (visibleScreen && !destroyed && now && player != null && player.isPlaying())
      handler.postDelayed(ticker, 200);
  }

  final Runnable ticker =
      new Runnable() {
        public void run() {
          if (!destroyed && visibleScreen) {
            updatePlayback();
            scheduleTicker();
          }
        }
      };

  String appVersion() {
    try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
    catch (Exception e) { return "?"; }
  }

  @Override
  protected void onResume() {
    super.onResume();
    LyricJob.screen=new java.lang.ref.WeakReference<>(this);
    if(library!=null&&now&&current()!=null&&lyricsPanel!=null)loadLyrics(current());
    if (carScreenAwake != null) carScreenAwake.resume();
    if (library != null && LibraryStore.get(this).failure != null) showRecovery();
  }

  @Override protected void onPause() {
    if (carScreenAwake != null) carScreenAwake.pause();
    super.onPause();
  }
  @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(request,permissions,results);
    if (request == DeviceMedia.AUDIO || request == DeviceMedia.BOTH) deviceMedia.granted(request);
    if (request == CarBluetooth.PERMISSION && carScreenAwake != null) carScreenAwake.bluetooth.permissionResult();
  }

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    carScreenAwake = new CarScreenAwake(this);
    androidx.core.view.WindowCompat.enableEdgeToEdge(getWindow());
    setContentView(new ProgressBar(this), new ViewGroup.LayoutParams(-2, -2));
    LibraryStore.writer.execute(
        () -> {
          LibraryStore store = LibraryStore.get(this);
          Library ready = store.editing();
          runOnUiThread(
              () -> {
                if (destroyed) return;
                if (store.failure != null) {
                  colors();
                  showRecovery();
                  return;
                }
                library = ready;
                studio.autoBackup(false);
                startUi(b);
                if (pendingFile != null) {
                  pendingFile.run();
                  pendingFile = null;
                }
              });
        });
  }

  void startUi(Bundle b) {
    StorageCare.auto(this);
    LyricJob.removeOldNotification(this);
    FolderSync.schedule(this);
    organizer.sync(false);
    if (b != null) {
      media.video = b.getBoolean("video");
      artworkTrackId = b.getString("artworkTrackId", "");
      lyricTrackId = b.getString("lyricTrackId", "");
      exportTrackId = b.getString("exportTrackId", "");
      now = b.getBoolean("now");
      fullLyrics = b.getBoolean("fullLyrics");
      tab = b.getString("tab", "곡");
      playlistFilter = b.getString("playlistFilter", "");
      albumFilter = b.getString("albumFilter", "");
      query = b.getString("trackQuery", "");
      albumQuery = b.getString("albumQuery", "");
      playlistQuery = b.getString("playlistQuery", "");
      settingsQuery = b.getString("settingsQuery", "");
      pages.restore(b);
    }
    showPhoneLyrics = b != null && b.getBoolean("lyrics");
    colors();
    render();
    if (b == null && !getSharedPreferences("settings", 0).getBoolean("spotlightGuideSeen", false)) {
      getSharedPreferences("settings", 0).edit().putBoolean("spotlightGuideSeen", true).apply();
      showSpotlightTutorial();
    }
    foldTracker =
        new androidx.window.java.layout.WindowInfoTrackerCallbackAdapter(
            androidx.window.layout.WindowInfoTracker.getOrCreate(this));
    PlayerWidget.updateAll(this, null);
    PlaylistWidget.updateAll(this);
    if (visibleScreen) foldTracker.addWindowLayoutInfoListener(this, handler::post, foldListener);
    if (Build.VERSION.SDK_INT >= 33)
      getOnBackInvokedDispatcher()
          .registerOnBackInvokedCallback(
              android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::navigateBack);
    connection =
        new MediaController.Builder(
                this, new SessionToken(this, new ComponentName(this, PlaybackService.class)))
            .buildAsync();
    connection.addListener(
        () -> {
          try {
            player = connection.get();
            if (destroyed) {
              player.release();
              return;
            }
            player.addListener(
                new Player.Listener() {
                  @Override
                  public void onMediaItemTransition(MediaItem item, int reason) {
                    shownId = "";
                    if (!visibleScreen) return;
                    if (now) render();
                    else {
                      updatePlayback();
                      if (adapter != null) adapter.notifyDataSetChanged();
                    }
                  }

                  @Override
                  public void onPlayerError(PlaybackException e) {
                    TrackDetails.error(MainActivity.this, current(), e);
                  }

                  @Override
                  public void onEvents(Player source, Player.Events events) {
                    if (!visibleScreen) return;
                    updatePlayback();
                    if (adapter != null && list != null && list.isAttachedToWindow()
                        && (events.contains(Player.EVENT_IS_PLAYING_CHANGED)
                            || events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                            || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)))
                      adapter.notifyDataSetChanged();
                    scheduleTicker();
                  }

                  @Override
                  public void onPlaybackStateChanged(int state) {
                    if (visibleScreen) updatePlayback();
                  }
                });
            render();
          } catch (Exception e) {
            toast("재생 서비스에 연결하지 못했습니다");
          }
        },
        handler::post);
    scheduleTicker();
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED)
      requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 90);
  }

  @Override
  protected void onStart() {
    super.onStart();
    handler.removeCallbacks(studio.linkTick);
    handler.postDelayed(studio.linkTick, 1500);
    visibleScreen = true;
    if (library != null) {
      organizer.sync(false);
      if (now || adapter == null) render();
      else {
        adapter.notifyDataSetChanged();
        updatePlayback();
      }
      scheduleTicker();
    }
    if (carScreenAwake != null) carScreenAwake.start();
    if (foldTracker != null)
      foldTracker.addWindowLayoutInfoListener(this, handler::post, foldListener);
  }

  @Override
  protected void onStop() {
    visibleScreen = false;
    handler.removeCallbacks(studio.linkTick);
    studio.rehearsal.stop();
    if (Build.VERSION.SDK_INT >= 34 && studio.usb != null) studio.usb.stop.set(true);
    if (Build.VERSION.SDK_INT >= 28 && studio.vault != null) studio.vault.lock();
    if (studio.party != null) studio.party.close();
    media.detach();
    handler.removeCallbacks(ticker);
    if (carScreenAwake != null) carScreenAwake.stop();
    if (foldTracker != null) foldTracker.removeWindowLayoutInfoListener(foldListener);
    super.onStop();
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    out.putBoolean("video", media.video);
    out.putString("artworkTrackId", artworkTrackId);
    out.putString("lyricTrackId", lyricTrackId);
    out.putString("exportTrackId", exportTrackId);
    out.putBoolean("now", now);
    out.putBoolean("fullLyrics", fullLyrics);
    out.putString("tab", tab);
    out.putString("playlistFilter", playlistFilter);
    out.putString("albumFilter", albumFilter);
    out.putBoolean("lyrics", showPhoneLyrics);
    out.putString("trackQuery", query);
    out.putString("albumQuery", albumQuery);
    out.putString("playlistQuery", playlistQuery);
    out.putString("settingsQuery", settingsQuery);
    pages.save(out);
  }

  @Override
  public void onConfigurationChanged(Configuration c) {
    super.onConfigurationChanged(c);
    colors();
    render();
    SheetDialog.resizeOpen(this);
  }

  @Override
  protected void onDestroy() {
    if (carScreenAwake != null) carScreenAwake.stop();
    if (playbackStateToast != null) playbackStateToast.cancel();
    if (importStatus != null) importStatus.dismiss();
    if (screenTransition != null) screenTransition.cancel();
    if (backdrop != null) backdrop.stop();
    destroyed = true;
    if(LyricJob.screen.get()==this)LyricJob.screen.clear();
    media.detach();
    media.jobs.shutdownNow();

    handler.removeCallbacksAndMessages(null);
    io.shutdownNow();
    covers.stop();
    searchIo.shutdownNow();
    batchIo.shutdownNow();
    if (connection != null) MediaController.releaseFuture(connection);
    super.onDestroy();
  }

  // API 33+ uses the registered OnBackInvokedCallback; this handles older devices.
  @android.annotation.SuppressLint("GestureBackNavigation")
  @Override
  public void onBackPressed() {
    navigateBack();
  }

  @Override public boolean dispatchTouchEvent(MotionEvent event) {
    KeyboardDismiss.outside(getWindow(), event);
    return super.dispatchTouchEvent(event);
  }

  void navigateBack() {
    if (now) leavePlayerPane();
    else if (pages.active()) pages.back();
    else if (!query.isEmpty()) { query = ""; render(); }
    else if (tab.equals("설정") && !settingsQuery.isEmpty()) { settingsQuery = ""; render(); }
    else if (tab.equals("앨범") && albumFilter.isEmpty() && !albumQuery.isEmpty()) { albumQuery = ""; render(); }
    else if (tab.equals("목록") && playlistFilter.isEmpty() && !playlistQuery.isEmpty()) { playlistQuery = ""; render(); }
    else if (!albumFilter.isEmpty() || !playlistFilter.isEmpty()) {
      albumFilter = "";
      playlistFilter = "";
      query = "";
      render();
    } else finish();
  }

  int dp(float n) {
    return (int) (getResources().getDisplayMetrics().density * n + .5f);
  }

  void colors() {
    String theme = getSharedPreferences("settings", 0).getString("theme", "system");
    boolean dark =
        theme.equals("dark")
            || theme.equals("system")
                && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
    if (now && (fullLyrics || compactLandscapePlayer())) dark = true;
    if (studio.on("black")) dark = true;
    darkTheme = dark;
    bg = Color.parseColor(dark ? "#15181E" : "#FAFBFD");
    card = Color.parseColor(dark ? "#232831" : "#EEF2F7");
    ink = Color.parseColor(dark ? "#F2F4F8" : "#202633");
    muted = Color.parseColor(dark ? "#A3ADBD" : "#59677D");
    accent = Color.parseColor(dark ? "#BDCAE9" : "#526FA7");
    if (studio.on("black")) {
      bg = Color.BLACK;
      card = Color.rgb(23, 23, 24);
    }
    String custom = studio.get("accent");
    if (custom.matches("#[A-Fa-f0-9]{6}")) accent = Color.parseColor(custom);
    setTheme(dark ? R.style.DarkTheme : R.style.AppTheme);
    // The compatibility controller preserves edge-to-edge layout flags on older devices.
    View decor = getWindow().getDecorView();
    androidx.core.view.WindowInsetsControllerCompat controller =
        androidx.core.view.WindowCompat.getInsetsController(getWindow(), decor);
    controller.setAppearanceLightStatusBars(!dark);
    controller.setAppearanceLightNavigationBars(!dark);
  }

  GradientDrawable shape(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  LinearLayout column() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    return l;
  }

  LinearLayout row() {
    LinearLayout l = new LinearLayout(this);
    l.setGravity(Gravity.CENTER_VERTICAL);
    l.setBaselineAligned(false);
    return l;
  }

  TextView text(String s, int size, int color) {
    TextView v = new TextView(this);
    v.setIncludeFontPadding(false);
    v.setText(tr(s));
    v.setTextSize(size);
    v.setTextColor(color);
    v.setGravity(Gravity.CENTER_VERTICAL);
    return v;
  }

  TextView button(String s, Runnable action) {
    TextView b = text(tr(s), 14, accent);
    b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    b.setIncludeFontPadding(true);
    b.setGravity(Gravity.CENTER);
    b.setPadding(dp(20), dp(10), dp(20), dp(10));
    b.setMinHeight(dp(48));
    b.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(darkTheme ? 0x28ffffff : 0x185370a0),
        shape(darkTheme ? 0xff303139 : 0xffedf0f5, 24), shape(Color.WHITE, 24)));
    if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
      android.animation.StateListAnimator states = new android.animation.StateListAnimator();
      android.animation.AnimatorSet pressed = new android.animation.AnimatorSet();
      pressed.playTogether(android.animation.ObjectAnimator.ofFloat(b, "scaleX", .97f),
          android.animation.ObjectAnimator.ofFloat(b, "scaleY", .97f));
      pressed.setDuration(100);
      android.animation.AnimatorSet released = new android.animation.AnimatorSet();
      released.playTogether(android.animation.ObjectAnimator.ofFloat(b, "scaleX", 1f),
          android.animation.ObjectAnimator.ofFloat(b, "scaleY", 1f));
      released.setDuration(220);
      released.setInterpolator(new android.view.animation.PathInterpolator(.22f, .75f, .18f, 1));
      states.addState(new int[] {android.R.attr.state_pressed, android.R.attr.state_enabled}, pressed);
      states.addState(new int[] {}, released);
      b.setStateListAnimator(states);
    }
    b.setClickable(true);
    b.setFocusable(true);
    b.setOnClickListener(v -> action.run());
    return b;
  }

  void space(LinearLayout l, int h) {
    Space s = new Space(this);
    l.addView(s, new LinearLayout.LayoutParams(1, dp(h)));
  }

  void heading(LinearLayout l, String title, String sub) {
    TextView t = text(tr(title), 26, ink);
    t.setTypeface(null, Typeface.BOLD);
    l.addView(t);
    if (!sub.isEmpty()) {
      TextView st = text(tr(sub), 13, muted);
      st.setPadding(0, dp(5), 0, dp(12));
      l.addView(st);
    }
  }

  void toast(String s) {
    runOnUiThread(
        () -> {
          if (!destroyed) Toast.makeText(this, tr(s), Toast.LENGTH_LONG).show();
        });
  }

  Toast playbackStateToast;
  void announcePlaybackState(String message) {
    if (playbackStateToast != null) playbackStateToast.cancel();
    playbackStateToast = Toast.makeText(this, tr(message), Toast.LENGTH_SHORT);
    playbackStateToast.show();
  }

  final class IconControl extends TextView {
    String symbol = "play";
    int tint = ink, extent = 24;
    String previousSymbol;
    int previousTint, previousExtent;
    float glyphProgress = 1f;
    android.animation.ValueAnimator glyphAnimator;

    @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }

    IconControl() {
      super(MainActivity.this);
      setGravity(Gravity.CENTER);
      setClickable(true);
      setFocusable(true);
      setMinimumWidth(dp(48));
      setMinimumHeight(dp(48));
    }

    @Override
    protected void onDraw(Canvas canvas) {
      if (previousSymbol != null && glyphProgress < 1f)
        drawGlyph(canvas, previousSymbol, previousTint, previousExtent, 1f - glyphProgress, 1f - .12f * glyphProgress);
      drawGlyph(canvas, symbol, tint, extent, glyphProgress, .88f + .12f * glyphProgress);
    }

    void drawGlyph(Canvas canvas, String name, int color, int extent, float alpha, float scale) {
      int save = canvas.save();
      canvas.scale(scale, scale, getWidth() / 2f, getHeight() / 2f);
      PlayerGlyph glyph = new PlayerGlyph(name, color, dp(extent));
      int size = dp(extent), x = (getWidth() - size) / 2, y = (getHeight() - size) / 2;
      glyph.setBounds(x, y, x + size, y + size);
      glyph.setAlpha(Math.round(alpha * 255));
      glyph.draw(canvas);
      canvas.restoreToCount(save);
    }

    @Override protected void onDetachedFromWindow() {
      if (glyphAnimator != null) glyphAnimator.cancel();
      previousSymbol = null; glyphProgress = 1f;
      super.onDetachedFromWindow();
    }
  }

  void setIcon(TextView view, String name, int color, int size) {
    if (view instanceof IconControl) {
      IconControl icon = (IconControl) view;
      if (!icon.symbol.equals(name) || icon.tint != color || icon.extent != size) {
        boolean transition = !icon.symbol.equals(name) && icon.isLaidOut()
            && android.animation.ValueAnimator.areAnimatorsEnabled();
        if (transition) {
          if (icon.glyphAnimator != null) icon.glyphAnimator.cancel();
          icon.previousSymbol = icon.symbol;
          icon.previousTint = icon.tint;
          icon.previousExtent = icon.extent;
          icon.glyphProgress = 0f;
        }
        icon.symbol = name;
        icon.tint = color;
        icon.extent = size;
        if (transition) {
          icon.glyphAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f);
          icon.glyphAnimator.setDuration(180);
          icon.glyphAnimator.setInterpolator(new android.view.animation.DecelerateInterpolator());
          icon.glyphAnimator.addUpdateListener(animation -> {
            icon.glyphProgress = (float) animation.getAnimatedValue();
            if (icon.glyphProgress >= 1f) icon.previousSymbol = null;
            icon.invalidate();
          });
          icon.glyphAnimator.start();
        }
        icon.postInvalidateOnAnimation();
      }
    }
  }

  TextView icon(String name, String description, Runnable action) {
    IconControl v = new IconControl();
    v.symbol = name;
    v.setContentDescription(description);
    v.setBackground(
        new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x227788AA), null, shape(Color.WHITE, 24)));
    v.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
    v.setOnClickListener(w -> {
      w.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
      action.run();
    });
    return v;
  }

  android.graphics.drawable.GradientDrawable dockSurface(int radius) {
    // Opaque material prevents unblurred list text from showing through the controls.
    android.graphics.drawable.GradientDrawable surface =
        new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            darkTheme ? new int[] {0xff2b303a, 0xff252932}
                : new int[] {0xffffffff, 0xfff5f7fb});
    surface.setCornerRadius(dp(radius));
    surface.setStroke(dp(1), darkTheme ? 0xff3d4451 : 0xffe2e7ef);
    return surface;
  }

  LinearLayout navigation(boolean rail) {
    LinearLayout nav = rail ? column() : row();
    if (!rail) {
      nav.setPadding(dp(5), dp(4), dp(5), dp(4));
      nav.setBackground(dockSurface(30));
      nav.setElevation(0);
      nav.setClipToOutline(true);
    }
    String[] labels = {"곡", "앨범", "즐겨찾기", "목록", "설정"};
    String[] symbols = {"music", "album", "heart", "playlist", "settings"};
    for (int i = 0; i < labels.length; i++) {
      String label = labels[i];
      TextView v =
          button(
              tr(label.equals("목록") ? "재생목록" : label),
              () -> {
                settingsQuery = albumQuery = playlistQuery = "";
                tab = label;
                albumFilter = "";
                playlistFilter = "";
                query = "";
                render();
              });
      v.setTag("guide-tab-" + label);
      v.setTextSize(11);
      v.setSelected(tab.equals(label));
      v.setSingleLine();
      v.setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      v.setPadding(dp(4), dp(5), dp(4), dp(4));
      PlayerGlyph glyph = new PlayerGlyph(symbols[i], tab.equals(label) ? accent : muted, dp(22));
      v.setCompoundDrawablesWithIntrinsicBounds(null, glyph, null, null);
      v.setCompoundDrawablePadding(dp(3));
      v.setBackground(tab.equals(label)
          ? shape(darkTheme ? 0xff353d4c : 0xffeaf0f8, 24)
          : new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
      v.setTextColor(tab.equals(label) ? accent : muted);
      nav.addView(
          v,
          rail
              ? new LinearLayout.LayoutParams(-1, dp(68))
              : new LinearLayout.LayoutParams(0, dp(54), 1));
      if (rail) space(nav, 6);
    }
    return nav;
  }

  void transitionScreen(LinearLayout previous, boolean wasNow, String wasTab, boolean wasLyrics, boolean wasFull) {
    if (previous == null) return;
    final LinearLayout incoming = root;
    boolean open = now && !wasNow,
        close = !now && wasNow,
        change = fullLyrics != wasFull || !tab.equals(wasTab) || showPhoneLyrics != wasLyrics || tab.equals("설정");
    if (!android.animation.ValueAnimator.areAnimatorsEnabled() || (!open && !close && !change)) {
      screenHost.removeView(previous);
      return;
    }
    previous.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    previous.setEnabled(false);
    // Keep the controls responsive during the transition.

    ArrayList<android.animation.Animator> animations = new ArrayList<>();
    float height = Math.max(dp(400), screenHost.getHeight());
    if (open) {
      incoming.setTranslationY(height * .78f);
      incoming.setAlpha(.5f);
      animations.add(
          android.animation.ObjectAnimator.ofFloat(incoming, "translationY", height * .78f, 0));
      animations.add(android.animation.ObjectAnimator.ofFloat(incoming, "alpha", .5f, 1));
      animations.add(android.animation.ObjectAnimator.ofFloat(previous, "scaleX", 1, .96f));
      animations.add(android.animation.ObjectAnimator.ofFloat(previous, "scaleY", 1, .96f));
    } else if (close) {
      screenHost.bringChildToFront(previous);
      incoming.setScaleX(.96f);
      incoming.setScaleY(.96f);
      animations.add(android.animation.ObjectAnimator.ofFloat(incoming, "scaleX", .96f, 1));
      animations.add(android.animation.ObjectAnimator.ofFloat(incoming, "scaleY", .96f, 1));
      animations.add(android.animation.ObjectAnimator.ofFloat(previous, "translationY", 0, height));
      animations.add(android.animation.ObjectAnimator.ofFloat(previous, "alpha", 1, 0));
    } else {
      incoming.setAlpha(0);
      String axis = fullLyrics != wasFull ? "translationY" : "translationX";
      float distance = fullLyrics != wasFull ? dp(fullLyrics ? 52 : -52) : dp(16);
      animations.add(android.animation.ObjectAnimator.ofFloat(incoming, axis, distance, 0));
      animations.add(android.animation.ObjectAnimator.ofFloat(incoming, "alpha", 0, 1));
      animations.add(android.animation.ObjectAnimator.ofFloat(previous, "alpha", 1, 0));
    }
    android.animation.AnimatorSet animation = new android.animation.AnimatorSet();
    screenTransition = animation;
    animation.playTogether(animations);
    animation.setDuration(open || close ? 420 : 280);
    animation.setInterpolator(new android.view.animation.PathInterpolator(.22f, .75f, .18f, 1));
    animation.addListener(
        new android.animation.AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(android.animation.Animator a) {
            if (previous.getParent() == screenHost) screenHost.removeView(previous);
            incoming.setAlpha(1);
            incoming.setTranslationX(0);
            incoming.setTranslationY(0);
            incoming.setScaleX(1);
            incoming.setScaleY(1);

            if (screenTransition == a) screenTransition = null;
          }
        });
    animation.start();
  }

  @Override
  public void onPictureInPictureModeChanged(boolean small, Configuration cfg) {
    super.onPictureInPictureModeChanged(small, cfg);
    render();
  }

  void render() {
    if (destroyed || library == null) return;
    rememberPosition();
    media.detach();
    if (isInPictureInPictureMode()
        && media.video
        && !vehicle
        && player != null
        && current() != null
        && current().video) {
      LinearLayout pip = column();
      if (screenHost == null) {
        screenHost = new FrameLayout(this);
        setContentView(screenHost);
      }
      screenHost.removeAllViews();
      screenHost.addView(pip, new FrameLayout.LayoutParams(-1, -1));
      media.display(pip);
      return;
    }
    playerHeading = null;
    if (LibraryStore.get(this).failure != null) {
      showRecovery();
      return;
    }
    scheduleTicker();
    covers.clearRequests();
    if (carScreenAwake != null) carScreenAwake.setLyricsVisible(now && fullLyrics);
    if (destroyed) return;
    colors();
    LinearLayout previous = root;
    ArtworkBackdrop previousBackdrop = backdrop;
    boolean wasNow = renderedNow, wasLyrics = renderedLyrics, wasFull = renderedFullLyrics;
    String wasTab = renderedTab;
    if (screenTransition != null) {
      screenTransition.cancel();
      screenTransition = null;
    }
    if (backdrop != null) {
      backdrop.stop();
      backdrop = null;
    }
    if (now) {
      SwipeDismissLayout playerRoot = new SwipeDismissLayout(this);
      playerRoot.setOrientation(LinearLayout.VERTICAL);
      playerRoot.close = this::leavePlayerPane;
      root = playerRoot;
    } else root = column();
    if (previous != null) root.setPadding(previous.getPaddingLeft(), previous.getPaddingTop(), previous.getPaddingRight(), previous.getPaddingBottom());
    else root.setPadding(dp(20), dp(32), dp(20), dp(20));
    root.setBackgroundColor(bg);
    if (now) {
      backdrop = new ArtworkBackdrop(darkTheme, wasNow ? previousBackdrop : null);
      backdrop.artworkEnabled = studio.on("artback") || fullLyrics || compactLandscapePlayer();
      root.setBackground(backdrop);
    }
    if (screenHost == null) {
      screenHost =
          new FrameLayout(this) {
            @Override
            public boolean onInterceptTouchEvent(MotionEvent event) {
              return super.onInterceptTouchEvent(event);
            }
          };
      setContentView(screenHost);
    }
    screenHost.removeAllViews();
    if (previous != null) {
      previous.animate().cancel();
      previous.setTranslationY(0);
      previous.setTranslationX(0);
      previous.setScaleX(1);
      previous.setScaleY(1);
      previous.setAlpha(1);
      screenHost.addView(previous, new FrameLayout.LayoutParams(-1, -1));
    }
    screenHost.addView(root, new FrameLayout.LayoutParams(-1, -1));
    renderedNow = now;
    renderedFullLyrics = fullLyrics;
    renderedTab = tab;
    renderedLyrics = showPhoneLyrics;
    LinearLayout target = root;
    root.post(() -> {
      if (root == target && !destroyed) transitionScreen(previous, wasNow, wasTab, wasLyrics, wasFull);
    });
    // One inset path for all supported versions, including landscape cutouts and IME.
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
        screenHost,
        (v, insets) -> {
          androidx.core.graphics.Insets safe = insets.getInsets(
              androidx.core.view.WindowInsetsCompat.Type.systemBars()
                  | androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                  | androidx.core.view.WindowInsetsCompat.Type.ime());
          root.setPadding(
              safe.left + dp(expanded() ? 24 : 16),
              safe.top + dp(8),
              safe.right + dp(expanded() ? 24 : 16),
              safe.bottom + dp(12));
          return androidx.core.view.WindowInsetsCompat.CONSUMED;
        });
    androidx.core.view.ViewCompat.requestApplyInsets(screenHost);
    mini = null;
    miniArt = null;
    timeline = null;
    nowTitle = null;
    nowArt = null;
    lyricsPanel = null;
    if (now) {
      renderNow();
      return;
    }
    if (pages.active()) {
      pages.render();
      return;
    }
    LinearLayout header = row();
    if (!playlistFilter.isEmpty() && !library.playlists.containsKey(playlistFilter)) playlistFilter = "";
    boolean inList = tab.equals("목록") && !playlistFilter.isEmpty();
    if (inList) header.addView(pages.link("left", "재생목록", this::navigateBack));
    boolean inAlbum = tab.equals("앨범") && !albumFilter.isEmpty();
    if (inAlbum) header.addView(pages.link("left", "앨범", this::navigateBack));
    if (!inList && !inAlbum) {
      ImageView brand = new ImageView(this);
      brand.setImageResource(R.drawable.brand);
      brand.setContentDescription("Cool Player");
      header.addView(brand, new LinearLayout.LayoutParams(dp(36), dp(36)));
    }
    boolean importingHere = tab.equals("곡") || tab.equals("앨범") && albumFilter.isEmpty();
    TextView name = text(inList || inAlbum ? "" : "Cool Player", 19, ink);
    name.setTypeface(null, Typeface.BOLD);
    name.setSingleLine();
    name.setAutoSizeTextTypeUniformWithConfiguration(12, 19, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    header.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
    LibraryActions actions = new LibraryActions(name);
    if (!inAlbum && !inList && !tab.equals("설정")) actions.addView(pages.link("lyrics", "가사 관리", lyricTools::home));
    actions.addView(pages.link("tools", "도구 모음", studio::home));
    if (inAlbum) actions.addView(pages.link("remove", "앨범 제거", () -> cleanup.album(albumFilter)));
    if (inList) actions.addView(pages.link("add", "곡 추가", this::playlistAddMenu));
    else if (importingHere) actions.addView(pages.link("add", "가져오기", this::importMenu));
    header.addView(actions, new LinearLayout.LayoutParams(-2, -2));
    root.addView(header);
    if (!tab.equals("설정")) lyricTools.banner(root);
    space(root, 10);
    LinearLayout shell = row();
    shell.setGravity(Gravity.TOP);
    FrameLayout libraryViewport = new FrameLayout(this);
    root.addView(libraryViewport, new LinearLayout.LayoutParams(-1, 0, 1));
    libraryViewport.addView(shell, new FrameLayout.LayoutParams(-1, -1));
    if (expanded()) {
      ScrollView navigationScroll = new ScrollView(this);
      navigationScroll.setVerticalScrollBarEnabled(false);
      navigationScroll.setClipToPadding(false);
      navigationScroll.addView(navigation(true), new ScrollView.LayoutParams(-1, -2));
      shell.addView(navigationScroll, new LinearLayout.LayoutParams(dp(76), -1));
      Space gap = new Space(this);
      shell.addView(gap, new LinearLayout.LayoutParams(dp(20), 1));
    }
    body = column();
    shell.addView(body, new LinearLayout.LayoutParams(0, -1, 1));
    if (tab.equals("설정")) renderSettings();
    else if (tab.equals("앨범") && albumFilter.isEmpty()) renderAlbums();
    else if (tab.equals("목록") && playlistFilter.isEmpty()) renderPlaylists();
    else renderLibrary();
    buildMini();
    {
      root.removeView(mini);
      LinearLayout dock = column();
      dock.setPadding(0, dp(6), 0, 0);
      dock.addView(mini);
      if (!expanded()) {
        space(dock, 6);
        dock.addView(navigation(false));
      }
      libraryViewport.addView(dock, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
      // Reserve dock space for both navigation and library content, not only the song list.
      dock.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
        int bottom = b - t + dp(4);
        FrameLayout.LayoutParams shellParams = (FrameLayout.LayoutParams) shell.getLayoutParams();
        if (shellParams.bottomMargin != bottom) {
          shellParams.bottomMargin = bottom;
          shell.setLayoutParams(shellParams);
        }
      });
    }
    updatePlayback();
  }

  // Keep the wordmark intact even when the cover display, split screen or font size changes.
  final class LibraryActions extends LinearLayout {
    final TextView title;
    final android.text.TextPaint paint;
    int mode = -1;
    final ArrayList<CharSequence> labels = new ArrayList<>();
    final ArrayList<android.graphics.drawable.Drawable> icons = new ArrayList<>();

    LibraryActions(TextView title) {
      super(MainActivity.this);
      this.title = title;
      paint = new android.text.TextPaint(title.getPaint());
      setBaselineAligned(false);
      setGravity(Gravity.CENTER_VERTICAL);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
      int width = MeasureSpec.getSize(widthSpec);
      // Weighted children do not consume width during LinearLayout's first measure pass.
      LinearLayout strip = (LinearLayout) getParent();
      if (strip != null) {
        int prefix = 0;
        for (int i = 0; i < strip.getChildCount(); i++) {
          View child = strip.getChildAt(i);
          if (child != this && child != title) prefix += child.getMeasuredWidth();
        }
        width -= prefix;
      }
      if (labels.isEmpty()) {
        for (int i = 0; i < getChildCount(); i++) {
          TextView key = (TextView) getChildAt(i);
          labels.add(key.getText().toString());
          icons.add(key.getCompoundDrawablesRelative()[0]);
          key.setContentDescription(key.getText());
          key.setTooltipText(key.getText());
          key.setSingleLine();
          key.setMinWidth(dp(48));
        }
      }
      paint.setTypeface(title.getTypeface());
      paint.setTextSize(spSize(19));
      int space = width - (title.length() == 0 ? 0 :
          (int) Math.ceil(paint.measureText(title.getText().toString())) + dp(10));
      int inline = 0, stacked = 0;
      for (int i = 0; i < getChildCount(); i++) {
        TextView key = (TextView) getChildAt(i);
        paint.setTypeface(key.getTypeface());
        String label = labels.get(i).toString();
        paint.setTextSize(spSize(13));
        inline += Math.max(dp(48), (int) Math.ceil(paint.measureText(label)) + dp(39));
        paint.setTextSize(spSize(11));
        stacked += Math.max(dp(48), (int) Math.ceil(paint.measureText(label)) + dp(14));
      }
      int choice = inline <= space ? 0 : stacked <= space ? 1 : 2;
      if (choice != mode) {
        mode = choice;
        for (int i = 0; i < getChildCount(); i++) {
          TextView key = (TextView) getChildAt(i);
          key.setText(mode == 2 ? "" : labels.get(i));
          key.setTextSize(mode == 2 ? 0 : mode == 0 ? 13 : 11);
          key.setIncludeFontPadding(false);
          key.setGravity(Gravity.CENTER);
          key.setCompoundDrawablePadding(dp(mode == 2 ? 0 : mode == 0 ? 5 : 2));
          int x = dp(mode == 0 ? 6 : 5);
          key.setPadding(x, dp(3), x, dp(3));
          key.setCompoundDrawablesRelativeWithIntrinsicBounds(
              mode == 0 ? icons.get(i) : null, mode == 0 ? null : icons.get(i), null, null);
        }
      }
      super.onMeasure(widthSpec, heightSpec);
    }

    float spSize(int value) {
      return android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
          value, getResources().getDisplayMetrics());
    }
  }

  void renderLibrary() {
    String name =
        !albumFilter.isEmpty()
            ? albumFilter
            : !playlistFilter.isEmpty() ? playlistFilter : tab.equals("곡") ? "나의 음악" : tab;
    LinearLayout headingRow = row();
    LinearLayout names = column();
    headingRow.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    TextView pageTitle = text(tr(name), 24, ink);
    pageTitle.setTypeface(null, Typeface.BOLD);
    pageTitle.setMaxLines(1);
    pageTitle.setEllipsize(TextUtils.TruncateAt.END);
    names.addView(pageTitle);
    TextView playAll = button("전체 재생", () -> {
      if (!visible.isEmpty()) play(new ArrayList<>(visible), 0);
    });
    playAll.setTextSize(13);
    playAll.setIncludeFontPadding(false);
    playAll.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x22000000),
        new android.graphics.drawable.InsetDrawable(shape(accent, 19), 0, dp(5), 0, dp(5)), null));
    playAll.setPadding(dp(12), dp(4), dp(12), dp(4));
    playAll.setTextColor(bg);
    playAll.setCompoundDrawablePadding(dp(4));
    playAll.setCompoundDrawablesRelativeWithIntrinsicBounds(new PlayerGlyph("play", bg, dp(17)), null, null, null);
    if (tab.equals("곡") && albumFilter.isEmpty() && playlistFilter.isEmpty()) {
      TextView manage = pages.link("folder", "보관함 정리", cleanup::menu);
      LinearLayout buttons = row();
      buttons.addView(manage);
      buttons.addView(new Space(this), new LinearLayout.LayoutParams(dp(6), 1));
      buttons.addView(playAll);
      // Use a second line when translated actions and the heading cannot fit side by side.
      int available = getResources().getDisplayMetrics().widthPixels - dp(expanded() ? 160 : 32);
      float required = pageTitle.getPaint().measureText(pageTitle.getText().toString())
          + manage.getPaint().measureText(manage.getText().toString())
          + playAll.getPaint().measureText(tr("검색 결과 재생")) + dp(105);
      if (required > available) {
        body.addView(headingRow);
        manage.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        manage.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(buttons);
      } else {
        headingRow.addView(buttons);
        body.addView(headingRow);
      }
    } else {
      headingRow.addView(playAll);
      body.addView(headingRow);
    }
    TextView count = text("", 13, muted);
    count.setPadding(0, dp(3), 0, 0);
    names.addView(count);
    space(body, 10);
    LinearLayout search = row();
    LinearLayout field = column();
    EditText input = pages.search(field, playlistFilter.isEmpty() ? "곡, 가수, 앨범 검색" : "이 재생목록에서 검색",
        query, value -> query = value);
    search.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
    Space searchGap = new Space(this);
    search.addView(searchGap, new LinearLayout.LayoutParams(dp(8), 1));
    String[] orders = {"곡명순", "가수순", "최근 추가순", "앨범순", "길이순", "별점순", "연도순"};
    SharedPreferences prefs = getSharedPreferences("settings", 0);
    int sort = Math.max(0, Math.min(orders.length - 1, prefs.getInt("sort", 0)));
    TextView order = pages.link(playlistFilter.isEmpty() ? "sort" : "edit",
        playlistFilter.isEmpty() ? orders[sort] : "목록 편집", () -> {
          if (!playlistFilter.isEmpty()) { studio.manage(playlistFilter); return; }
          new SheetDialog.Builder(this).setTitle("정렬")
              .setSingleChoiceItems(orders, prefs.getInt("sort", 0), (d, w) -> {
                d.dismiss();
                prefs.edit().putInt("sort", w).apply();
                filter();
                scrolling = null;
                anchors.remove(scrollKey);
                render();
              }).show();
        });
    order.setMaxWidth(dp(114));
    if (playlistFilter.isEmpty()) order.setContentDescription(tr("정렬") + " · " + tr(orders[sort]));
    search.addView(order);
    body.addView(search);
    space(body, 8);
    list = new ListView(this);
    list.setDivider(null);
    list.setClipToPadding(false);
    adapter = new TrackAdapter();
    list.setAdapter(adapter);
    body.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    TextView empty = text("", 15, muted);
    empty.setGravity(Gravity.CENTER);
    LinearLayout noSongs = column();
    noSongs.setGravity(Gravity.CENTER);
    empty.setPadding(dp(8), dp(12), dp(8), dp(12));
    noSongs.addView(empty);
    TextView next = pages.link("add", "가져오기", () -> {
      if (!query.isEmpty()) input.setText("");
      else if (!playlistFilter.isEmpty()) playlistAddMenu();
      else if (tab.equals("즐겨찾기")) { tab = "곡"; render(); }
      else importMenu();
    });
    next.setTextColor(accent);
    next.setPadding(dp(16), 0, dp(16), 0);
    next.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x223278aa), shape(card, 18), null));
    noSongs.addView(next, new LinearLayout.LayoutParams(-2, -2));
    body.addView(noSongs, new LinearLayout.LayoutParams(-1, 0, 1));
    list.setEmptyView(noSongs);
    Runnable describe = () -> {
      String action = !query.isEmpty() ? "검색어 지우기" : !playlistFilter.isEmpty() ? "곡 추가"
          : tab.equals("즐겨찾기") ? "나의 음악" : "가져오기";
      next.setText(tr(action));
      next.setCompoundDrawablesRelativeWithIntrinsicBounds(new PlayerGlyph(!query.isEmpty() ? "close"
          : action.equals("나의 음악") ? "music" : "add", accent, dp(20)), null, null, null);
      playAll.setVisibility(visible.isEmpty() ? View.GONE : View.VISIBLE);
      search.setVisibility(visible.isEmpty() && query.isEmpty() && playlistFilter.isEmpty()
          ? View.GONE : View.VISIBLE);
      playAll.setText(tr(query.isEmpty() ? "전체 재생" : "검색 결과 재생"));
      count.setText(String.format(Locale.getDefault(), "%s%d%s",
          query.isEmpty() ? "" : tr("검색 결과") + " · ", visible.size(), tr("곡")));
      empty.setText(tr(!query.isEmpty() ? "검색 결과가 없습니다. 다른 검색어를 입력하세요."
          : !playlistFilter.isEmpty() ? "아직 추가한 곡이 없습니다."
          : tab.equals("즐겨찾기") ? "재생 화면에서 하트를 누르면 여기에 표시됩니다."
          : "아직 음악이 없습니다."));
    };
    list.setOnItemClickListener((p, v, pos, id) -> play(visible, pos));
    list.setOnItemLongClickListener(
        (p, v, pos, id) -> {
          trackMenu(visible.get(pos), pos);
          return true;
        });
    input.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

          public void onTextChanged(CharSequence s, int st, int b, int c) {
            filter();
            list.setSelection(0);
            describe.run();
          }

          public void afterTextChanged(Editable e) {}
        });
    filter();
    describe.run();
    restorePosition(list, "tracks:" + tab + ":" + albumFilter + ":" + playlistFilter);
  }

  void filter() {
    visible.clear();
    String q = Studio.compact(query);
    boolean ordered = !playlistFilter.isEmpty();
    for (Library.Track t : ordered ? library.playlist(playlistFilter) : library.tracks) {
      if (tab.equals("즐겨찾기") && !t.favorite) continue;
      if (!albumFilter.isEmpty() && !t.albumLabel().equals(albumFilter)) continue;

      if (!q.isEmpty() && !t.searchText().contains(q)) continue;
      visible.add(t);
    }
    if (ordered) {
      adapter.notifyDataSetChanged();
      return;
    }
    int sort = getSharedPreferences("settings", 0).getInt("sort", 0);
    if (sort == 0) visible.sort(Comparator.comparing(t -> t.title, String.CASE_INSENSITIVE_ORDER));
    else if (sort == 1)
      visible.sort(Comparator.comparing(t -> t.artist, String.CASE_INSENSITIVE_ORDER));
    else if (sort == 3) visible.sort(Comparator.comparing(Library.Track::albumLabel));
    else if (sort == 4) visible.sort(Comparator.comparingLong(t -> t.duration));
    else if (sort == 5)
      visible.sort(Comparator.comparingInt((Library.Track t) -> t.rating).reversed());
    else if (sort == 6) visible.sort(Comparator.comparing(t -> t.year));
    else Collections.reverse(visible);
    adapter.notifyDataSetChanged();
  }

  void artwork(ImageView image, Library.Track t) {
    image.setImageResource(R.drawable.brand);
    image.setTag(t == null ? "" : t.art);
    if (t == null || t.art.isEmpty()) return;
    String path = t.art;
    java.lang.ref.WeakReference<ImageView> target = new java.lang.ref.WeakReference<>(image);
    covers.request(
        path,
        image == nowArt ? 900 : Math.max(192, dp(96)),
        b -> {
          ImageView view = target.get();
          if (!destroyed && view != null && path.equals(view.getTag())) view.setImageBitmap(b);
        });
  }

  class TrackAdapter extends BaseAdapter {
    public int getCount() {
      return visible.size();
    }

    public Object getItem(int i) {
      return visible.get(i);
    }

    public long getItemId(int i) {
      return i;
    }

    public View getView(int pos, View old, android.view.ViewGroup parent) {
      Library.Track t = visible.get(pos);
      LinearLayout row = row();
      row.setPadding(dp(8), dp(8), dp(2), dp(8));
      row.setClickable(true);
      row.setOnClickListener(
          v -> {
            ArrayList<Library.Track> queue = new ArrayList<>(visible);
            int index = pos < queue.size() && queue.get(pos) == t ? pos : queue.indexOf(t);
            if (index >= 0) play(queue, index);
          });
      row.setOnLongClickListener(
          v -> {
            trackMenu(t, pos);
            return true;
          });
      boolean selected = current() != null && current().id.equals(t.id);
      row.setBackground(
          new android.graphics.drawable.RippleDrawable(
              android.content.res.ColorStateList.valueOf(0x337D98C4),
              shape(selected ? card : Color.TRANSPARENT, 16),
              null));
      ImageView art = new ImageView(MainActivity.this);
      art.setScaleType(ImageView.ScaleType.CENTER_CROP);
      art.setBackground(shape(card, 10));
      art.setClipToOutline(true);
      artwork(art, t);
      row.addView(art, new LinearLayout.LayoutParams(dp(52), dp(52)));
      LinearLayout labels = column();
      labels.setPadding(dp(12), 0, dp(4), 0);
      TextView title = text((t.missing ? "[연결 끊김] " : "") + t.title, 15, selected ? accent : ink);
      title.setMaxLines(1);
      title.setEllipsize(TextUtils.TruncateAt.END);
      labels.addView(title);
      TextView detail =
          text(
              (t.clip()
                      ? tr("구간") + " " + Library.time(t.duration) + " · "
                      : t.video ? tr("동영상") + " · " : "")
                  + t.artist
                  + " · "
                  + t.format,
              12,
              muted);
      detail.setMaxLines(1);
      detail.setEllipsize(TextUtils.TruncateAt.END);
      detail.setPadding(0, dp(5), 0, 0);
      labels.addView(detail);
      row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
      boolean active = selected && player != null && PlaybackCommands.playing(player);
      TextView start = icon(active ? "pause" : "play", t.title + " " + tr(active ? "일시정지" : "재생"), () -> {
        if (player != null && current() != null && current().id.equals(t.id)) toggle();
        else row.performClick();
      });
      start.setSelected(active);
      setIcon(start, active ? "pause" : "play", accent, 21);
      row.addView(start, new LinearLayout.LayoutParams(dp(48), dp(48)));
      TextView more = icon("more", "곡 메뉴", () -> trackMenu(t, pos));
      more.setBackgroundColor(Color.TRANSPARENT);
      more.setContentDescription(t.title + " 메뉴");
      row.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
      return row;
    }
  }

  void renderAlbums() {
    TreeMap<String, ArrayList<Library.Track>> albums = new TreeMap<>();
    for (Library.Track t : library.tracks)
      albums.computeIfAbsent(t.albumLabel(), k -> new ArrayList<>()).add(t);
    LinearLayout header = row();
    LinearLayout title = column();
    heading(title, "앨범", albums.size() + "개의 앨범");
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    header.addView(pages.link("folder", "보관함 정리", cleanup::menu));
    body.addView(header);
    GridView grid = new GridView(this);
    grid.setNumColumns(expanded() ? Math.max(2, Math.min(4,
        (getResources().getConfiguration().screenWidthDp - 140) / 170)) : 2);
    ArrayList<String> shown = new ArrayList<>();
    BaseAdapter tiles = new BaseAdapter() {
      public int getCount() { return shown.size(); }
      public String getItem(int position) { return shown.get(position); }
      public long getItemId(int position) { return position; }
      public View getView(int position, View old, ViewGroup parent) {
        String album = getItem(position);
        LinearLayout tile = column();
        tile.setPadding(dp(6), dp(8), dp(6), dp(16));
        ImageView cover = new ImageView(MainActivity.this) {
          protected void onMeasure(int width, int height) {
            int side = View.MeasureSpec.getSize(width);
            super.onMeasure(width, View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY));
          }
        };
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(shape(card, 16));
        cover.setClipToOutline(true);
        tile.addView(cover, new LinearLayout.LayoutParams(-1, -2));
        artwork(cover, albums.get(album).get(0));
        TextView label = text(album, 14, ink);
        label.setPadding(0, dp(10), 0, 0);
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout caption = row();
        LinearLayout titles = column();
        titles.addView(label);
        TextView subtitle = text(albums.get(album).size() + tr("곡"), 12, muted);
        subtitle.setPadding(0, dp(4), 0, 0);
        titles.addView(subtitle);
        caption.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        caption.addView(icon("more", album + " · 앨범 관리", () ->
            new SheetDialog.Builder(MainActivity.this).setTitle(album)
                .setItems(new String[]{"앨범 전체 재생", "보관함에서 앨범 제거"},
                    (d,w) -> { if (w == 0) play(new ArrayList<>(albums.get(album)), 0); else cleanup.album(album); })
                .show()));
        tile.addView(caption);
        tile.setOnClickListener(
            v -> {
              albumFilter = album;
              render();
            });
        return tile;
      }
    };
    grid.setAdapter(tiles);
    TextView empty = text("", 15, muted);
    empty.setGravity(Gravity.CENTER);
    Runnable refresh = () -> {
      String term = Studio.compact(albumQuery);
      shown.clear();
      for (String album : albums.keySet()) {
        if (term.isEmpty() || Studio.compact(album).contains(term)
            || albums.get(album).stream().anyMatch(t -> Studio.compact(t.artist).contains(term))) shown.add(album);
      }
      empty.setText(tr(albums.isEmpty() ? "음악 폴더를 추가하면 앨범이 여기에 모입니다." : "검색 결과 없음"));
      tiles.notifyDataSetChanged();
      grid.setSelection(0);
    };
    pages.search(body, "앨범 또는 가수 검색", albumQuery, value -> { albumQuery = value; refresh.run(); });
    body.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
    body.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
    grid.setEmptyView(empty);
    refresh.run();
    restorePosition(grid, "albums");
  }

  void renderPlaylists() {
    heading(body, "재생목록", "");
    LinearLayout quick = pages.quickRow(body);
    pages.quick(quick, "add", "새 재생목록",
            () ->
                prompt(
                    "재생목록 이름",
                    "",
                    name -> {
                      name = name.trim();
                      if (name.isEmpty() || library.playlists.containsKey(name)) {
                        toast(name.isEmpty() ? "재생목록 이름을 입력하세요" : "같은 이름의 재생목록이 있습니다");
                        return;
                      }
                      library.playlists.put(name, new ArrayList<>());
                      playlistFilter = name;
                      query = "";
                      library.save();
                      render();
                    }));
    pages.quick(quick, "playlist", "스마트 재생목록", audioPanel::mixes);
    pages.quick(quick, "history", "청취 통계", () -> audioPanel.report(8));
    space(body, 8);
    ScrollView s = new ScrollView(this);
    LinearLayout items = column();
    s.addView(items);
    if (library.playlists.size() > 5 || !playlistQuery.isEmpty()) {
      pages.search(body, "재생목록 검색", playlistQuery, value -> {
        playlistQuery = value;
        filterPlaylists(items);
        s.scrollTo(0, 0);
      });
    }
    body.addView(s, new LinearLayout.LayoutParams(-1, 0, 1));
    restorePosition(s, "playlists");
    if (library.playlists.isEmpty()) {
      TextView empty = text(tr("새 재생목록을 만들고 좋아하는 곡을 담아보세요."), 14, muted);
      empty.setPadding(dp(8), dp(24), dp(8), dp(24));
      items.addView(empty);
    }
    for (String name : library.playlists.keySet()) {
      ArrayList<String> tracks = library.playlists.get(name);
      LinearLayout entry = row();
      entry.setPadding(dp(12), dp(12), dp(4), dp(12));
      ImageView cover = new ImageView(this);
      cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
      cover.setBackground(shape(card, 12));
      cover.setClipToOutline(true);
      artwork(cover, tracks.isEmpty() ? null : library.find(tracks.get(0)));
      entry.addView(cover, new LinearLayout.LayoutParams(dp(54), dp(54)));
      LinearLayout labels = column();
      labels.setPadding(dp(14), 0, dp(8), 0);
      TextView title = text(name, 16, ink);
      title.setTypeface(null, Typeface.BOLD);
      title.setSingleLine(); title.setEllipsize(TextUtils.TruncateAt.END);
      labels.addView(title);
      TextView count = text(tracks.size() + tr("곡"), 12, muted);
      count.setPadding(0, dp(5), 0, 0);
      labels.addView(count);
      entry.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
      entry.setBackground(new android.graphics.drawable.RippleDrawable(
          android.content.res.ColorStateList.valueOf(0x227788aa), null, shape(android.graphics.Color.WHITE, 14)));
      entry.setTag("guide-playlist-" + name);
      entry.setOnClickListener(v -> { playlistFilter = name; query = ""; render(); });
      Runnable menu =
          () ->
              new SheetDialog.Builder(this)
                  .setTitle(name)
                  .setItems(
                      new String[] {
                        "재생목록 열기", "재생목록 편집", "빠진 가사 찾기", "M3U · M3U8 내보내기",
                        "재생목록만 삭제", "음악 파일도 함께 삭제"
                      },
                      (dialog, which) -> {
                        if (which == 0) {
                          playlistFilter = name;
                          query = "";
                          render();
                          return;
                        }
                        if (which == 1) { studio.manage(name); return; }
                        if (which == 5) {
                          deletePlaylistFiles(name);
                          return;
                        }
                        if (which == 3) {
                          organizer.export(name);
                          return;
                        }
                        if (which == 2) {
                          ArrayList<Library.Track> songs = new ArrayList<>();
                          for (String id :
                              library.playlists.getOrDefault(name, new ArrayList<>())) {
                            Library.Track song = library.find(id);
                            if (song != null) songs.add(song);
                          }
                          offerBatchLyrics(songs);
                          return;
                        }
                        new SheetDialog.Builder(this)
                            .setTitle(name)
                            .setMessage("이 재생목록을 삭제할까요? 음원 파일은 보존됩니다.")
                            .setPositiveButton(
                                "삭제",
                                (d, w) -> {
                                  library.playlists.remove(name);
                                  library.save();
                                  render();
                                })
                            .setNegativeButton("취소", null)
                            .show();
                      })
                  .show();
      entry.addView(icon("more", "재생목록 메뉴", menu));
      entry.setOnLongClickListener(v -> { menu.run(); return true; });
      items.addView(entry);
      View divider = new View(this);
      divider.setBackgroundColor(darkTheme ? 0xff303640 : 0xffe3e7ed);
      LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, dp(1));
      line.leftMargin = dp(80);
      items.addView(divider, line);
    }
    if (!library.playlists.isEmpty()) {
      TextView empty = text("검색 결과 없음", 15, muted);
      empty.setPadding(dp(8), dp(24), dp(8), dp(24));
      items.addView(empty);
      filterPlaylists(items);
    }
  }

  void filterPlaylists(LinearLayout items) {
    String term = Studio.compact(playlistQuery);
    int matches = 0;
    for (int i = 0; i + 1 < items.getChildCount(); i += 2) {
      String name = ((String) items.getChildAt(i).getTag()).substring("guide-playlist-".length());
      boolean hit = Studio.compact(name).contains(term);
      items.getChildAt(i).setVisibility(hit ? View.VISIBLE : View.GONE);
      items.getChildAt(i + 1).setVisibility(hit ? View.VISIBLE : View.GONE);
      if (hit) matches++;
    }
    items.getChildAt(items.getChildCount() - 1).setVisibility(matches == 0 ? View.VISIBLE : View.GONE);
  }

  void buildMini() {
    mini = row();
    mini.setPadding(dp(10), dp(6), dp(6), dp(6));
    mini.setBackground(dockSurface(26));
    mini.setElevation(0);
    miniArt = new ImageView(this);
    miniArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
    miniArt.setBackground(shape(card, 10));
    miniArt.setClipToOutline(true);
    artwork(miniArt, current());
    mini.addView(miniArt, new LinearLayout.LayoutParams(dp(44), dp(44)));
    LinearLayout labels = column();
    labels.setPadding(dp(10), 0, dp(4), 0);
    miniTitle = text(tr("음악을 선택하세요"), 14, ink);
    miniTitle.setTypeface(null, Typeface.BOLD);
    miniTitle.setSingleLine();
    miniTitle.setEllipsize(TextUtils.TruncateAt.END);
    miniArtist = text("Cool Player", 12, muted);
    miniArtist.setSingleLine();
    miniArtist.setEllipsize(TextUtils.TruncateAt.END);
    miniTitle.setIncludeFontPadding(true);
    miniArtist.setIncludeFontPadding(true);
    miniArtist.setPadding(0, dp(2), 0, 0);
    labels.addView(miniTitle);
    labels.addView(miniArtist);
    labels.setOnClickListener(
        v -> {
          now = true;
          render();
        });
    miniArt.setOnClickListener(
        v -> {
          now = true;
          render();
        });
    studio.swipe(labels);
    mini.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    mini.addView(icon("previous", "이전 곡", () -> {
      if (player != null) player.seekToPreviousMediaItem();
    }));
    miniPlay = icon("play", "재생", this::toggle);
    mini.addView(miniPlay);
    mini.addView(
        icon(
            "next",
            "다음 곡",
            () -> {
              if (player != null) player.seekToNextMediaItem();
            }));
    root.addView(mini, new LinearLayout.LayoutParams(-1, -2));
    mini.setMinimumHeight(dp(64));
  }

  Library.Track current() {
    return player == null || player.getCurrentMediaItem() == null
        ? null
        : library.find(player.getCurrentMediaItem().mediaId);
  }

  void play(java.util.List<Library.Track> tracks, int index) {
    queuePanel.play(tracks, index);
  }

  void toggle() {
    queuePanel.toggle();
  }

  void confirmDeleteFile(Library.Track t) {
    files.confirmDeleteFile(t);
  }

  void deletePlaylistFiles(String name) {
    files.deletePlaylistFiles(name);
  }

  void trackMenu(Library.Track t) {
    trackMenu(t, visible.indexOf(t));
  }

  void trackMenu(Library.Track t, int at) {
    int occurrence = 0;
    for (int i = 0; i < at && i < visible.size(); i++) if (visible.get(i) == t) occurrence++;
    int selectedOccurrence = occurrence;
    String listName = playlistFilter;
    Actions menu = new Actions();
    menu.section("재생 순서");
    if (!now) menu.add(t.favorite ? "즐겨찾기 해제" : "즐겨찾기", () -> {
      t.favorite = !t.favorite;
      library.save(t);
      toast(t.favorite ? "즐겨찾기에 추가했습니다" : "즐겨찾기에서 뺐습니다");
      render();
    });
    menu.add("다음에 재생", () -> {
      if (player == null) { toast("재생 준비 중입니다. 잠시 후 다시 눌러 주세요."); return; }
      player.addMediaItem(
            Math.min(player.getMediaItemCount(), player.getCurrentMediaItemIndex() + 1), t.media());
      toast("이 곡을 다음에 재생합니다");
    });
    menu.add("대기열에 추가", () -> {
      if (player == null) { toast("재생 준비 중입니다. 잠시 후 다시 눌러 주세요."); return; }
      player.addMediaItem(t.media());
      toast("대기열에 추가했습니다");
    });
    if (!now) menu.add("재생목록에 추가", () -> addPlaylist(t));
    menu.section("현재 곡");
    if (PlaybackContinuity.eligible(this, t))
      menu.add("처음부터 재생", () -> {
        PlaybackContinuity.save(this, t.id, 0, true);
        play(Collections.singletonList(t), 0);
      });
    if (!now) menu.add("가사 관리", () -> lyricTools.track(t));
    if (!now) menu.add("곡 정보", () -> TrackDetails.show(this, t));
    if (now) menu.section("곡 편집");
    else menu.optional("곡 편집");
    menu.add("앨범아트 변경", () -> artworkMenu(t));
    menu.add("곡별 도구", () -> studio.track(t));
    menu.add(t.video ? "동영상 재생 및 편집" : "음원 편집",
        () -> media.menu(t));
    if (t.clip()) menu.add("구간 편집", () -> TrackDetails.edit(this, t));
    menu.section("곡 관리");
    if (!listName.isEmpty()) menu.add("이 재생목록에서 제거", () -> {
      List<String> ids = library.playlists.get(listName);
      if (ids == null) return;
      for (int i = 0, found = 0; i < ids.size(); i++)
        if (ids.get(i).equals(t.id) && found++ == selectedOccurrence) {
          ids.remove(i);
          library.save();
          render();
          return;
        }
    });
    menu.add("파일 관리", () -> {
      Actions files = new Actions();
      files.add("파일 다시 연결", () -> organizer.relink(t));
      files.add("보관함에서 제거", () -> confirmRemove(t));
      if (!t.clip()) files.add("원본 파일 삭제", () -> confirmDeleteFile(t));
      files.show(t.title);
    });
    menu.grid(t.title);
  }

  // Keep optional rows bound to their own action when playlist and clip menus differ.
  final class Actions {
    final Map<String, Runnable> entries = new LinkedHashMap<>();
    final Map<String, String> icons = new HashMap<>();
    final Map<String, String> sections = new HashMap<>();
    final Set<String> collapsed = new HashSet<>();
    String section = "";
    Library.Track lyricFileTrack;

    void optional(String heading) {
      section(heading);
      collapsed.add(heading);
    }

    void section(String heading) { section = heading; }

    void item(String icon, String label, Runnable action) {
      icons.put(label, icon);
      add(label, action);
    }

    void add(String label, Runnable action) {
      sections.put(label, section);
      icons.putIfAbsent(label, SheetDialog.menuIcon(label));
      entries.put(label, action);
    }

    void grid(String title) {
      LinearLayout box = column();
      SheetDialog dialog = new SheetDialog.Builder(MainActivity.this).setTitle(title).setView(box).create();
      LinearLayout line = null, group = null;
      String last = null;
      boolean single = getResources().getConfiguration().fontScale > 1.3f
          || getResources().getConfiguration().screenWidthDp < 344;
      for (Map.Entry<String, Runnable> item : entries.entrySet()) {
        String label = item.getKey(), heading = sections.getOrDefault(label, "");
        if (title.equals("더보기") && heading.equals("재생")) {
          if (last == null) {
            group = pages.quickRow(box);
            last = heading;
          }
          pages.quick(group, icons.get(label), label, () -> { dialog.dismiss(); item.getValue().run(); });
          continue;
        }
        if (!heading.equals(last)) {
          last = heading;
          if (!heading.isEmpty() && !collapsed.contains(heading)) {
            TextView h = text(tr(heading), 13, muted);
            h.setTypeface(null, Typeface.BOLD);
            h.setPadding(dp(8), dp(10), 0, dp(6));
            if (lyricFileTrack != null && heading.equals("이 곡의 가사")) {
              LinearLayout headingRow = row();
              headingRow.addView(h, new LinearLayout.LayoutParams(0, -2, 1));
              Library.Track target = lyricFileTrack;
              boolean empty = target.lyrics.trim().isEmpty();
              TextView file = pages.link(empty ? "folder" : "export",
                  empty ? "가사 파일 불러오기" : "가사 파일 내보내기", () -> {
                    dialog.dismiss();
                    if (empty) importLyrics(target); else exportLyrics(target);
                  });
              file.setTextColor(accent);
              headingRow.addView(file);
              box.addView(headingRow);
            } else box.addView(h);
          }
          group = collapsed.contains(heading) ? fold(box, heading, false) : column();
          group.setBackground(shape(darkTheme ? 0xff2c2c2e : Color.WHITE, 16));
          if (!collapsed.contains(heading)) box.addView(group);
          line = null;
        }
        boolean wide = single || "expand".equals(icons.get(label)) || label.length() > 12;
        if (line == null || wide || line.getChildCount() == 2) {
          line = row();
          group.addView(line);
        }
        TextView key = button(label, () -> {
          dialog.dismiss();
          item.getValue().run();
        });
        key.setPadding(dp(10), dp(9), dp(4), dp(9));
        key.setTextSize(14);
        key.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        key.setTextColor(ink);
        key.setCompoundDrawablesRelativeWithIntrinsicBounds(
            new PlayerGlyph(icons.getOrDefault(label, "info"), accent, dp(20)), null, null, null);
        key.setCompoundDrawablePadding(dp(8));
        key.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x227788aa), null, shape(Color.WHITE, 12)));
        line.addView(key, new LinearLayout.LayoutParams(0, -2, 1));
        if (wide) line = null;
      }
      dialog.show();
    }

    void show(String title) {
      String[] labels = entries.keySet().toArray(new String[0]);
      studio.menu(title, labels, index -> entries.get(labels[index]).run());
    }
  }

  void confirmRemove(Library.Track t) {
    new SheetDialog.Builder(this)
        .setMessage("보관함에서 제거할까요? 원본 파일은 삭제하지 않습니다.")
        .setPositiveButton(
            "제거",
            (dd, ww) -> {
              FolderSync.exclude(this, t, true);
              library.tracks.remove(t);
              toast("제거했습니다. 설정에서 보관함 변경을 되돌릴 수 있습니다.");
              for (ArrayList<String> ids : library.playlists.values())
                ids.removeIf(t.id::equals);
              if (player != null)
                for (int i = player.getMediaItemCount() - 1; i >= 0; i--)
                  if (player.getMediaItemAt(i).mediaId.equals(t.id))
                    player.removeMediaItem(i);
              library.save();
              render();
            })
        .setNegativeButton("취소", null)
        .show();
  }

  interface TextAction {
    void run(String value);
  }

  void prompt(String title, String initial, TextAction action) {
    EditText input = new EditText(this);
    input.setText(initial);
    input.setHint(tr(title));
    input.setMinHeight(dp(52));
    input.setSingleLine();
    KeyboardDismiss.done(input);
    LinearLayout box = column();
    box.addView(input);
    TextView error = text("", 14, darkTheme ? 0xffff9089 : 0xffb62427);
    error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    error.setPadding(dp(6), dp(8), 0, 0);
    error.setVisibility(View.GONE);
    box.addView(error);
    input.addTextChangedListener(new TextWatcher() {
      public void beforeTextChanged(CharSequence t, int start, int count, int after) {}
      public void onTextChanged(CharSequence t, int start, int before, int count) { error.setVisibility(View.GONE); }
      public void afterTextChanged(Editable t) {}
    });
    new SheetDialog.Builder(this)
        .setTitle(title)
        .setView(box)
        .validate(() -> {
          if (!title.equals("재생목록 이름") && !title.equals("새 재생목록 이름")) return true;
          String name = input.getText().toString().trim();
          if (!name.isEmpty() && !library.playlists.containsKey(name)) return true;
          input.requestFocus();
          error.setText(tr(name.isEmpty() ? "재생목록 이름을 입력하세요" : "같은 이름의 재생목록이 있습니다"));
          error.setVisibility(View.VISIBLE);
          return false;
        })
        .setPositiveButton("저장", (d, w) -> action.run(input.getText().toString().trim()))
        .setNegativeButton("취소", null)
        .show();
  }

  void addPlaylist(Library.Track t) {
    ArrayList<String> names = new ArrayList<>(library.playlists.keySet());
    names.add(0, "＋ 새 재생목록");
    studio.menu("재생목록에 추가 · " + t.title, names.toArray(new String[0]), index -> {
      if (index == 0) {
        prompt("새 재생목록 이름", "", value -> {
          String name = value.trim();
          if (name.isEmpty() || library.playlists.containsKey(name)) {
            toast(name.isEmpty() ? "이름을 입력하세요" : "같은 이름의 재생목록이 있습니다");
            return;
          }
          library.playlists.put(name, new ArrayList<>());
          appendTracks(name, Collections.singletonList(t));
        });
      } else appendTracks(names.get(index), Collections.singletonList(t));
    });
  }

  void appendTracks(String name, List<Library.Track> tracks) {
    ArrayList<String> ids = library.playlists.get(name);
    if (ids == null) { toast("재생목록을 찾지 못했습니다"); return; }
    Set<String> known = new HashSet<>(ids);
    int original = ids.size();
    for (Library.Track t : tracks)
      if (library.find(t.id) != null && known.add(t.id)) ids.add(t.id);
    if (ids.size() == original) { toast("이미 추가된 곡입니다"); return; }
    library.save();
    toast(name + " · " + (ids.size() - original) + "곡 추가");
    if (!now && tab.equals("목록")) { query = ""; render(); }
  }

  void playlistAddMenu() {
    String name = playlistFilter;
    if (!library.playlists.containsKey(name)) return;
    Actions menu = new Actions();
    menu.add("보관함에서 곡 선택", () -> {
      Set<String> existing = new HashSet<>(library.playlists.getOrDefault(name, new ArrayList<>()));
      List<Library.Track> available = new ArrayList<>();
      for (Library.Track t : library.tracks) if (!existing.contains(t.id)) available.add(t);
      if (available.isEmpty()) {
        toast(library.tracks.isEmpty() ? "먼저 파일이나 폴더를 가져오세요" : "보관함의 모든 곡이 이미 담겨 있습니다");
      } else studio.selectForPlaylist(available, name);
    });
    menu.add("음원 파일에서 추가", () -> pickMusic(0, name));
    menu.add("폴더에서 추가", () -> pickMusic(1, name));
    menu.add("동영상 파일에서 추가", () -> pickMusic(2, name));
    menu.show(name + " · 곡 추가");
  }

  void leavePlayerPane() {
    if (fullLyrics) fullLyrics = false;
    else if (!expanded() && showPhoneLyrics) showPhoneLyrics = false;
    else now = false;
    render();
  }

  void openFullLyrics() {
    if (current() == null) { toast("먼저 곡을 선택하세요"); return; }
    fullLyrics = true;
    now = true;
    render();
  }

  TextView shortcut(String label, Runnable action) {
    TextView link = button(label, action);
    link.setTextSize(13);
    link.setPadding(dp(9), dp(4), dp(9), dp(4));
    link.setBackground(null);
    return link;
  }

  void renderFullLyrics(Library.Track t) {
    LinearLayout header = row();
    header.addView(pages.link("left", "닫기", this::leavePlayerPane));
    LinearLayout names = column();
    nowTitle = text(t == null ? "" : t.title, 18, ink);
    nowTitle.setTypeface(null, Typeface.BOLD); nowTitle.setGravity(Gravity.CENTER);
    nowArtist = text(t == null ? "" : t.artist, 14, muted); nowArtist.setGravity(Gravity.CENTER);
    names.addView(nowTitle); names.addView(nowArtist);
    header.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    header.addView(pages.link("tools", "가사 도구", () -> { if (current() != null) lyricsMenu(current()); }));
    root.addView(header);
    space(root, 16);
    LinearLayout lyrics = column();
    root.addView(lyrics, new LinearLayout.LayoutParams(-1, 0, 1));
    buildLyricsPanel(lyrics, t);
    LinearLayout transport = column();
    buildTransport(transport, t);
    root.addView(transport, new LinearLayout.LayoutParams(-1, -2));
    updatePlayback();
  }

  void renderNow() {
    Library.Track t = current();
    if (t != null && !t.video) media.video = false;
    if (t != null && !t.art.isEmpty() && backdrop != null) {
      ArtworkBackdrop destination = backdrop;
      covers.request(
          t.art,
          destination.artworkEnabled ? 900 : 128,
          b -> {
            if (!destroyed && destination == backdrop) destination.album(b, darkTheme);
          });
    }
    if (fullLyrics) { renderFullLyrics(t); return; }
    boolean wide = expanded();
    LinearLayout top = row();
    top.setOrientation(LinearLayout.HORIZONTAL);
    top.setGravity(Gravity.CENTER_VERTICAL);
    TextView back = icon("back", tr("보관함으로"), this::leavePlayerPane);
    TextView album = pages.link("left", "앨범아트", this::leavePlayerPane);
    album.setContentDescription(tr("앨범아트로 돌아가기"));
    top.addView(back);
    top.addView(album);
    TextView title = playerHeading = text(tr("지금 재생 중"), 13, muted);
    title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    title.setSingleLine();
    title.setEllipsize(TextUtils.TruncateAt.END);
    top.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
    if (t != null && t.video && !vehicle)
      top.addView(shortcut(media.video ? "음악" : "동영상", media::toggle));
    TextView full = pages.link("expand", "전체 가사 보기", this::openFullLyrics);
    full.setTextColor(ink);
    full.setTypeface(null, Typeface.BOLD);
    full.setCompoundDrawablesRelativeWithIntrinsicBounds(new PlayerGlyph("expand", ink, dp(21)), null, null, null);
    top.addView(full);
    root.addView(top);
    space(root, 8);
    LinearLayout stage = wide ? row() : column();
    stage.setGravity(Gravity.TOP);
    root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout left = column();
    stage.addView(
        left,
        wide ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, -1));
    TextView lyricsToggle = footerKey("lyrics", "가사", () -> {});
    final LinearLayout contentPane;
    if (wide) {
      Space gap = new Space(this);
      stage.addView(gap, new LinearLayout.LayoutParams(dp(32), 1));
      LinearLayout right = column();
      contentPane = right;
      stage.addView(right, new LinearLayout.LayoutParams(0, -1, 1));
      buildArtwork(left, t, lyricsToggle);
      buildTransport(left, t);
      if (showPhoneLyrics) buildLyricsPanel(right, t);
      else buildInlineQueue(right);
      stage.addOnLayoutChangeListener(
          (v, l, tp, r, b, ol, ot, or, ob) -> {
            if (foldBounds.width() == 0 && foldBounds.height() == 0) return;
            int[] location = new int[2];
            stage.getLocationInWindow(location);
            if (horizontalFold) {
              stage.setOrientation(LinearLayout.VERTICAL);
              int h = foldBounds.top - location[1] - dp(8);
              if (h > dp(180) && stage.getHeight() - h - foldBounds.height() > dp(160)) {
                setLayout(left, -1, h, 0);
                setLayout(gap, 1, Math.max(dp(16), foldBounds.height() + dp(16)), 0);
                setLayout(right, -1, 0, 1);
              }
            } else {
              int w = foldBounds.left - location[0] - dp(12);
              if (w > dp(180) && stage.getWidth() - w - foldBounds.width() > dp(180)) {
                setLayout(left, w, -1, 0);
                setLayout(gap, Math.max(dp(24), foldBounds.width() + dp(24)), 1, 0);
                setLayout(right, 0, -1, 1);
              }
            }
          });
    } else {
      contentPane = column();
      left.addView(contentPane, new LinearLayout.LayoutParams(-1, 0, 1));
      if (showPhoneLyrics) buildLyricsPanel(contentPane, t);
      else buildArtwork(contentPane, t, lyricsToggle);
      buildTransport(left, t);
    }
    LinearLayout tools = row();
    tools.setGravity(Gravity.CENTER);
    Runnable refreshPane = () -> {
      boolean returnToArt = !wide && showPhoneLyrics;
      album.setVisibility(returnToArt ? View.VISIBLE : View.GONE);
      back.setVisibility(returnToArt ? View.GONE : View.VISIBLE);
      setIcon(lyricsToggle, returnToArt ? "album" : wide && showPhoneLyrics ? "queue_pane" : "lyrics",
          showPhoneLyrics ? accent : ink, 25);
      lyricsToggle.setSelected(showPhoneLyrics);
      lyricsToggle.setContentDescription(tr(returnToArt ? "앨범아트로 돌아가기" :
          wide ? (showPhoneLyrics ? "옆에 대기열 표시" : "옆에 가사") : "가사로 전환"));
    };
    lyricsToggle.setOnClickListener(
        v -> {
          android.transition.TransitionManager.endTransitions(contentPane);
          if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            android.transition.TransitionSet transition = new android.transition.TransitionSet();
            transition.setOrdering(android.transition.TransitionSet.ORDERING_TOGETHER);
            transition.addTransition(new android.transition.Fade());
            transition.addTransition(new android.transition.ChangeBounds());
            transition.setDuration(360);
            transition.setInterpolator(
                new android.view.animation.PathInterpolator(.22f, .75f, .18f, 1));
            android.transition.TransitionManager.beginDelayedTransition(contentPane, transition);
          }
          if (!wide && media.screen != null) {
            media.detach();
            media.video = false;
          }
          showPhoneLyrics = !showPhoneLyrics;
          renderedLyrics = showPhoneLyrics;
          if (showPhoneLyrics && !wide) nowArt = null;
          contentPane.removeAllViews();
          lyricsPanel = null;
          if (showPhoneLyrics) buildLyricsPanel(contentPane, current());
          else if (wide) buildInlineQueue(contentPane);
          else buildArtwork(contentPane, current(), lyricsToggle);
          refreshPane.run();
          updatePlayback();
        });
    refreshPane.run();
    lyricsToggle.setOnLongClickListener(v -> {
      if (current() == null) return false;
      lyricsMenu(current());
      return true;
    });
    tools.addView(lyricsToggle, new LinearLayout.LayoutParams(0, dp(48), 1));
    tools.addView(
        footerKey("more", "더보기", () -> playerActions().grid("더보기")),
        new LinearLayout.LayoutParams(0, dp(48), 1));
    tools.addView(
        footerKey("queue", "재생 대기열", this::showQueue), new LinearLayout.LayoutParams(0, dp(48), 1));
    root.addView(tools);
    updatePlayback();
  }

  TextView footerKey(String symbol, String description, Runnable action) {
    TextView key = icon(symbol, tr(description), action);
    setIcon(key, symbol, ink, 25);
    return key;
  }

  Actions playerActions() {
    Actions menu = new Actions();
    Library.Track t = current();
    menu.section("재생");
    menu.item("eq", "이퀄라이저", audioPanel::equalizer);
    menu.item("repeat", "A–B 구간 반복", audioPanel::loop);
    menu.item("speed", "재생 속도", this::chooseSpeed);
    menu.item("clock", "취침 타이머", this::sleepTimer);
    if (t != null) {
      menu.section("현재 곡");
      menu.item("playlist", "재생목록에 추가", () -> addPlaylist(t));
      menu.item("info", "곡 정보", () -> TrackDetails.show(this, t));
      menu.lyricFileTrack = t;
      menu.section("이 곡의 가사");
      addLyricShortcuts(menu, t);
      menu.optional("기타 기능");
      menu.item("folder", "가사 옵션", () -> lyricOptions(t, true).grid("가사 옵션"));
      menu.item("music", "곡 관리", () -> trackMenu(t));
      menu.item("lyrics", "보관함 가사 관리", lyricTools::home);
      menu.item("tools", "도구 모음", studio::home);
    }
    return menu;
  }

  void setLayout(View view, int w, int h, float weight) {
    LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) view.getLayoutParams();
    if (p.width != w || p.height != h || p.weight != weight) {
      p.width = w;
      p.height = h;
      p.weight = weight;
      view.setLayoutParams(p);
    }
  }

  void buildArtwork(LinearLayout parent, Library.Track t, View lyricsToggle) {
    parent.setTag(null);
    if (media.video && t != null && t.video && !vehicle && player != null) {
      nowArt = null;
      media.display(parent);
      return;
    }
    if (compactLandscapePlayer()) {
      nowArt = null;
      parent.setGravity(Gravity.CENTER_VERTICAL);
      return;
    }
    FrameLayout frame = new FrameLayout(this);
    parent.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
    nowArt = new ImageView(this);
    nowArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
    nowArt.setBackground(shape(card, studio.on("disc") ? 450 : 22));
    nowArt.setClipToOutline(true);
    nowArt.setElevation(dp(4));
    FrameLayout.LayoutParams initial = new FrameLayout.LayoutParams(1, 1, Gravity.CENTER);
    frame.addView(nowArt, initial);
    ImageView art = nowArt;
    frame.addOnLayoutChangeListener(
        (v, l, top, r, b, ol, ot, or, ob) -> {
          int size = Math.max(1, Math.min(dp(420), Math.min(r - l - dp(24), b - top - dp(24))));
          FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) art.getLayoutParams();
          if (p.width != size) {
            p.width = size;
            p.height = size;
            art.setLayoutParams(p);
          }
        });
    art.setContentDescription(tr("앨범아트 · 좌우로 밀어 곡 변경"));
    art.setOnClickListener(v -> {
      if (!showPhoneLyrics && current() != null) lyricsToggle.performClick();
    });
    androidx.core.view.ViewCompat.replaceAccessibilityAction(
        art, androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
        tr("가사"), (v, args) -> v.performClick());
    int slop = ViewConfiguration.get(this).getScaledTouchSlop();
    art.setOnTouchListener(new View.OnTouchListener() {
      float x, y;
      boolean active, moved;

      @Override public boolean onTouch(View v, MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
          x = event.getX();
          y = event.getY();
          active = true;
          moved = false;
        } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
          active = false;
        } else if (active) {
          float dx = event.getX() - x, dy = event.getY() - y;
          moved |= dx * dx + dy * dy > slop * slop;
          if (action == MotionEvent.ACTION_UP) {
            active = false;
            if (Math.abs(dx) > dp(64) && Math.abs(dx) > Math.abs(dy) * 1.5f && player != null) {
              if (dx < 0) player.seekToNextMediaItem(); else player.seekToPreviousMediaItem();
            } else if (!moved && event.getEventTime() - event.getDownTime()
                < ViewConfiguration.getLongPressTimeout()) {
              v.performClick();
            }
          }
        }
        return true;
      }
    });
    artwork(nowArt, t);
  }

  void buildTransport(LinearLayout parent, Library.Track t) {
    LinearLayout panel = column();
    panel.setPadding(dp(4), dp(8), dp(4), dp(12));
    parent.addView(panel, new LinearLayout.LayoutParams(-1, -2));
    if (!fullLyrics) {
    LinearLayout info = row();
    LinearLayout names = column();
    nowTitle = text(t == null ? "음악을 선택하세요" : t.title, 21, ink);
    nowTitle.setTypeface(null, Typeface.BOLD);
    nowTitle.setSingleLine();
    nowTitle.setEllipsize(TextUtils.TruncateAt.END);
    names.addView(nowTitle);
    nowArtist = text(t == null ? "보관함에서 곡을 선택하세요" : t.artist, 14, muted);
    nowArtist.setSingleLine();
    nowArtist.setEllipsize(TextUtils.TruncateAt.END);
    nowArtist.setPadding(0, dp(6), 0, 0);
    names.addView(nowArtist);
    info.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
      TextView favorite =
          icon(
              "heart",
              "즐겨찾기",
              () -> {
                Library.Track track = current();
                if (track != null) {
                  track.favorite = !track.favorite;
                  library.save(track);
                  render();
                }
              });
    if (t != null && t.favorite) setIcon(favorite, "heart_filled", accent, 24);
    info.addView(favorite);
    panel.addView(info);
      TextView format =
          text(
              t == null
                  ? ""
                  : (t.clip() ? tr("구간") + " · " : "")
                      + t.format
                      + (t.sampleRate > 0
                          ? "  ·  " + String.format(Locale.ROOT, "%.1f kHz", t.sampleRate / 1000.0)
                          : "")
                      + (t.bitDepth > 0 ? "  ·  " + t.bitDepth + " bit" : ""),
              11,
              muted);
    format.setPadding(0, dp(8), 0, 0);
    panel.addView(format);
    }
    timeline = new SeekBar(this);
    timeline.setMax(1000);
    timeline.setPadding(0, 0, 0, 0);
    timeline.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
    timeline.setThumbTintList(android.content.res.ColorStateList.valueOf(accent));
    panel.addView(timeline, new LinearLayout.LayoutParams(-1, dp(36)));
    timeline.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onStartTrackingTouch(SeekBar s) {
            dragging = true;
          }

          public void onStopTrackingTouch(SeekBar s) {
            if (player != null && player.getDuration() > 0)
              player.seekTo(player.getDuration() * s.getProgress() / 1000);
            dragging = false;
          }

          public void onProgressChanged(SeekBar s, int p, boolean user) {
            if (user && player != null && player.getDuration() > 0)
              elapsed.setText(Library.time(player.getDuration() * p / 1000));
          }
        });
    LinearLayout times = row();
    elapsed = text("0:00", 11, muted);
    total = text("0:00", 11, muted);
    times.addView(elapsed, new LinearLayout.LayoutParams(0, dp(18), 1));
    times.addView(total);
    panel.addView(times);
    space(panel, 6);
    LinearLayout controls = row();
    controls.setGravity(Gravity.CENTER);
    shuffleButton =
        icon(
            "shuffle",
            "셔플",
            () -> {
              if (player != null) {
                player.setShuffleModeEnabled(!player.getShuffleModeEnabled());
                updatePlayback();
                announcePlaybackState(player.getShuffleModeEnabled() ? "셔플 켜짐" : "셔플 꺼짐");

              }
            });
    if (!fullLyrics) controls.addView(shuffleButton, new LinearLayout.LayoutParams(0, dp(56), 1));
    controls.addView(
        icon(
            "previous",
            "이전 곡",
            () -> {
              if (player != null) player.seekToPrevious();
            }),
        new LinearLayout.LayoutParams(0, dp(56), 1));
    playButton = icon("play", "재생 또는 일시정지", this::toggle);
    playButton.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x22000000), shape(accent, 27), null));
    FrameLayout central = new FrameLayout(this);
    central.addView(playButton, new FrameLayout.LayoutParams(dp(54), dp(54), Gravity.CENTER));
    controls.addView(central, new LinearLayout.LayoutParams(0, dp(56), 1));
    controls.addView(
        icon(
            "next",
            "다음 곡",
            () -> {
              if (player != null) player.seekToNextMediaItem();
            }),
        new LinearLayout.LayoutParams(0, dp(56), 1));
    repeatButton =
        icon(
            "repeat",
            "반복",
            () -> {
              if (player != null) {
                player.setRepeatMode(
                    player.getRepeatMode() == Player.REPEAT_MODE_OFF
                        ? Player.REPEAT_MODE_ALL
                        : player.getRepeatMode() == Player.REPEAT_MODE_ALL
                            ? Player.REPEAT_MODE_ONE
                            : Player.REPEAT_MODE_OFF);
                updatePlayback();
                announcePlaybackState(
                    player.getRepeatMode() == Player.REPEAT_MODE_ONE
                        ? "한 곡 반복"
                        : player.getRepeatMode() == Player.REPEAT_MODE_ALL ? "전체 반복" : "반복 꺼짐");
              }
            });
    if (!fullLyrics) controls.addView(repeatButton, new LinearLayout.LayoutParams(0, dp(56), 1));
    panel.addView(controls, new LinearLayout.LayoutParams(-1, dp(62)));
  }

  void buildLyricsPanel(LinearLayout pane, Library.Track t) {
    lyricsPanel = new LyricsPanel(this, pane);
    loadLyrics(t);
  }

  void showLyricTiming() {
              LinearLayout options = row();
              options.addView(
                  button(tr("− 0.5초"), () -> adjustOffset(-500)),
                  new LinearLayout.LayoutParams(0, dp(52), 1));
              options.addView(
                  button(tr("＋ 0.5초"), () -> adjustOffset(500)),
                  new LinearLayout.LayoutParams(0, dp(52), 1));
    new SheetDialog.Builder(this)
        .setTitle("가사 타이밍")
        .setView(options)
        .setNeutralButton(
            "초기화",
            (d, w) -> {
              Library.Track tr = current();
              if (tr != null) {
                getSharedPreferences("settings", 0).edit().remove("offset:" + tr.id).apply();
                updatePlayback();
              }
            })
        .setPositiveButton("닫기", null)
        .show();
  }

  void adjustOffset(int delta) {
    Library.Track t = current();
    if (t == null) return;
    SharedPreferences p = getSharedPreferences("settings", 0);
    long value = p.getLong("offset:" + t.id, 0) + delta;
    p.edit().putLong("offset:" + t.id, value).apply();
    updatePlayback();
    toast(String.format(Locale.ROOT, "가사 표시 지연 %+.1f초", value / 1000.0));
  }

  void loadLyrics(Library.Track t) {
    if (lyricsPanel != null) {
      shownId = t == null ? "" : t.id;
      lyricsPanel.loadLyrics(t);
      if (player != null && t != null) lyricsPanel.highlight(t, player.getCurrentPosition());
    }
  }

  void updatePlayback() {
    if (player == null) return;
    Library.Track t = current();
    if (now && fullLyrics && t != null && !t.id.equals(shownId)) { render(); return; }
    String title = t == null ? "음악을 선택하세요" : t.title, artist = t == null ? "Cool Player" : t.artist;
    boolean playing = PlaybackCommands.playing(player);
    boolean buffering = player.getPlaybackState() == Player.STATE_BUFFERING;
    if (buffering) artist = tr("재생 준비 중…");
    if (mini != null) {
      if (t == null && miniArt != null && !"".equals(miniArt.getTag())) artwork(miniArt, null);
      miniTitle.setText(title);
      miniArtist.setText(artist);
      setIcon(miniPlay, playing ? "pause" : "play", ink, 26);
      miniPlay.setContentDescription(tr(playing ? "일시정지" : "재생"));
      miniPlay.setSelected(playing);
      if (miniArt != null && t != null && !t.art.equals(miniArt.getTag())) artwork(miniArt, t);
    }
    if (!now || timeline == null) return;
    if (playerHeading != null) {
      PlaybackTools playback = audioPanel.tools();
      boolean marked = playback != null && playback.a >= 0;
      String label = tr(buffering ? "재생 준비 중…" : playing ? "지금 재생 중" : "일시 정지") + (marked ? playback.b < 0 ? "  ·  A …" : "  ·  A–B" : "");
      if (!label.contentEquals(playerHeading.getText())) {
        playerHeading.setText(label);
        playerHeading.setTextColor(marked ? accent : muted);
      }
    }
    if (lyricsPanel != null && t != null && !t.id.equals(shownId)) loadLyrics(t);
    setIcon(playButton, playing ? "pause" : "play", bg, 26);
    playButton.setContentDescription(tr(playing ? "일시정지" : "재생"));
    playButton.setSelected(playing);
    setIcon(
        shuffleButton,
        player.getShuffleModeEnabled() ? "shuffle_on" : "shuffle",
        player.getShuffleModeEnabled() ? ink : muted,
        26);
    shuffleButton.setAlpha(1f);
    shuffleButton.setSelected(player.getShuffleModeEnabled());
    setIcon(
        repeatButton,
        player.getRepeatMode() == Player.REPEAT_MODE_ONE
            ? "repeat_one"
            : player.getRepeatMode() == Player.REPEAT_MODE_ALL ? "repeat_all" : "repeat",
        player.getRepeatMode() == Player.REPEAT_MODE_OFF ? muted : ink,
        26);
    repeatButton.setAlpha(1f);
    shuffleButton.setContentDescription(player.getShuffleModeEnabled() ? "셔플 켜짐" : "셔플 꺼짐");
    repeatButton.setContentDescription(
        player.getRepeatMode() == Player.REPEAT_MODE_ONE
            ? "한 곡 반복"
            : player.getRepeatMode() == Player.REPEAT_MODE_ALL ? "전체 반복" : "반복 꺼짐");
    long pos = player.getCurrentPosition(), duration = player.getDuration();
    if (!dragging) {
      timeline.setProgress(duration > 0 ? (int) (pos * 1000 / duration) : 0);
      elapsed.setText(Library.time(pos));
    }
    total.setText(duration > 0 ? Library.time(duration) : "0:00");
    String position = tr("재생 위치") + " " + elapsed.getText() + " / " + total.getText();
    if (!position.equals(timeline.getContentDescription())) timeline.setContentDescription(position);
    if (t != null && lyricsPanel != null) lyricsPanel.highlight(t, pos);
  }

  void buildInlineQueue(LinearLayout parent) {
    queuePanel.buildInlineQueue(parent);
  }

  void showQueue() {
    queuePanel.showQueue();
  }

  void artworkMenu(Library.Track t) {
    LinearLayout preview = column();
    ImageView cover = new ImageView(this);
    cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
    artwork(cover, t);
    preview.addView(cover, new LinearLayout.LayoutParams(-1, dp(180)));
    TextView note = text(tr("보관함에 적용됩니다. 원본 음원 파일은 유지합니다."), 12, muted);
    note.setGravity(Gravity.CENTER);
    note.setPadding(0, dp(12), 0, dp(8));
    preview.addView(note);
    new SheetDialog.Builder(this)
        .setTitle("앨범아트")
        .setView(preview)
        .setItems(
            new String[] {"사진·이미지 파일에서 가져오기", "이미지 주소로 가져오기", "원본 음원의 앨범아트 다시 읽기"},
            (d, w) -> {
              if (w == 0) {
                artworkTrackId = t.id;
                startActivityForResult(
                    new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .setType("image/*")
                        .addCategory(Intent.CATEGORY_OPENABLE),
                    14);
              } else if (w == 1)
                prompt(
                    "앨범 이미지 주소 · HTTPS",
                    "",
                    url -> {
                      if (!url.startsWith("https://")) {
                        toast("HTTPS 이미지 주소를 입력하세요");
                        return;
                      }
                      fetchArtwork(t, url);
                    });
              else {
                toast("원본 앨범아트를 읽고 있습니다");
                io.execute(
                    () -> {
                      android.media.MediaMetadataRetriever reader =
                          new android.media.MediaMetadataRetriever();
                      try {
                        reader.setDataSource(this, Uri.parse(t.uri));
                        byte[] bytes = reader.getEmbeddedPicture();
                        if (bytes == null) throw new IOException("원본 음원에 앨범아트가 없습니다");
                        storeArtwork(t, bytes);
                      } catch (Exception e) {
                        toast(e.getMessage() == null ? "앨범아트를 읽지 못했습니다" : e.getMessage());
                      } finally {
                        try {
                          reader.release();
                        } catch (Exception ignored) {
                        }
                      }
                    });
              }
            })
        .show();
  }

  void fetchArtwork(Library.Track t, String address) {
    toast("앨범 이미지를 가져오고 있습니다");
    io.execute(
        () -> {
          java.net.HttpURLConnection c = null;
          try {
            c = (java.net.HttpURLConnection) new java.net.URL(address).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            if (c.getResponseCode() != 200) throw new IOException("이미지를 가져오지 못했습니다");
            try (InputStream in = c.getInputStream()) {
              storeArtwork(t, Library.readBytes(in, 12_000_000));
            }
          } catch (Exception e) {
            toast("이미지를 가져오지 못했습니다. 이미지 파일 주소를 확인하세요.");
          } finally {
            if (c != null) c.disconnect();
          }
        });
  }

  String writeArt(Library.Track t, byte[] bytes) throws Exception {
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inJustDecodeBounds = true;
    BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("지원하지 않는 이미지입니다");
    int sample = 1;
    while (Math.max(options.outWidth, options.outHeight) / sample > 1600) sample *= 2;
    options.inSampleSize = sample;
    options.inJustDecodeBounds = false;
    Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    if (bitmap == null) throw new IOException("이미지를 읽지 못했습니다");
    File target = new File(getFilesDir(), t.id + "-art-" + System.currentTimeMillis() + ".jpg");
    try (FileOutputStream out = new FileOutputStream(target)) {
      if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out))
        throw new IOException("이미지를 저장하지 못했습니다");
    } finally {
      bitmap.recycle();
    }
    return target.getAbsolutePath();
  }

  void storeArtwork(Library.Track t, byte[] bytes) throws Exception {
    File target = new File(writeArt(t, bytes));
    runOnUiThread(
        () -> {
          if (destroyed) return;
          if (library.find(t.id) != t) return;
          t.art = target.getAbsolutePath();
          library.save(
              t,
              ok -> {
                if (ok && !destroyed) {
                  PlayerWidget.updateAll(this, player);
                  toast("앨범아트를 변경했습니다");
                }
              });
          if (player != null)
            for (int i = 0; i < player.getMediaItemCount(); i++)
              if (player.getMediaItemAt(i).mediaId.equals(t.id))
                player.replaceMediaItem(i, t.media());
          render();
        });
  }

  SheetDialog importStatus;

  void importMenu() {
    if (importing) {
      if (importStatus != null && !importStatus.isShowing()) importStatus.show();
      else toast("음악을 가져오는 중입니다");
      return;
    }
    new SheetDialog.Builder(this)
        .setTitle("보관함으로 가져오기")
        .setNavigationItems(new String[] {"기기 전체 검색", "폴더 선택", "음원 파일 선택", "동영상 파일 선택"},
            (d, w) -> {
              if (w == 0) deviceMedia.choose();
              if (w == 1) new SheetDialog.Builder(this).setTitle("하위 폴더도 함께 검색합니다")
                  .setItems(new String[]{"음악만 가져오기", "음악과 동영상 가져오기"},
                      (dialog, index) -> pickMusic(index == 0 ? 1 : 3, "")).show();
              if (w == 2 || w == 3) pickMusic(w == 2 ? 0 : 2, "");
            })
        .show();
  }

  void pickMusic(int w, String target) {
    if (importing) { toast("음악을 가져오는 중입니다"); return; }
    Intent in =
        new Intent(
            w == 1 || w == 3 ? Intent.ACTION_OPEN_DOCUMENT_TREE : Intent.ACTION_OPEN_DOCUMENT);
    in.addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    if (w != 1 && w != 3) {
      in.setType(w == 2 ? "video/*" : "audio/*");
      in.addCategory(Intent.CATEGORY_OPENABLE);
      in.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
    }
    getSharedPreferences("pending_import", 0)
        .edit()
        .putString("playlist", target)
        .apply();
    startActivityForResult(in, w == 0 ? 10 : w == 2 ? 60 : w == 3 ? 463 : 11);

  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (result != RESULT_OK || data == null) {
      if (request == MediaPanel.SAVE) media.result(null);
      return;
    }
    if (library == null) {
      pendingFile = () -> handleFile(request, data);
      return;
    }
    handleFile(request, data);
  }

  void handleFile(int request, Intent data) {
    Uri uri = data.getData();
    if (studio.result(request, uri, data.getFlags())) return;
    if (organizer.result(request, uri, data.getFlags())) return;
    if (request == MediaPanel.SAVE) {
      media.result(uri);
      return;
    }
    if (request == 14 && uri != null) {
      Library.Track t = library.find(artworkTrackId);
      if (t != null)
        io.execute(
            () -> {
              try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException();
                storeArtwork(t, Library.readBytes(in, 12_000_000));
              } catch (Exception e) {
                toast("이미지를 읽지 못했습니다. 다른 이미지 파일을 선택하세요.");
              }
            });
      return;
    }
    if (request == 10 || request == 11 || request == 60 || request == 463) {
      ArrayList<Uri> uris = new ArrayList<>();
      if (data.getClipData() != null)
        for (int i = 0; i < data.getClipData().getItemCount(); i++)
          uris.add(data.getClipData().getItemAt(i).getUri());
      else if (uri != null) uris.add(uri);
      ArrayList<String> transientGrants = new ArrayList<>();
      for (Uri u : uris)
        try {
          getContentResolver()
              .takePersistableUriPermission(
                  u, (data.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0
                      ? Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                      : Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
          transientGrants.add(u.toString());
        }
      if (!transientGrants.isEmpty()) toast("일부 파일의 접근 권한을 유지하지 못했습니다. 폴더를 다시 선택해 주세요.");
      final String targetPlaylist = getSharedPreferences("pending_import", 0)
          .getString("playlist", playlistFilter);
      getSharedPreferences("pending_import", 0).edit().remove("playlist").apply();
      importing = true;
      boolean folder = request == 11 || request == 463;
      LinearLayout box = column();
      TextView detail = text("파일을 확인하고 있습니다", 15, ink);
      box.addView(detail);
      ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
      progress.setIndeterminate(folder);
      progress.setMax(uris.size());
      box.addView(progress, new LinearLayout.LayoutParams(-1, dp(24)));
      box.addView(text("창을 닫아도 계속 가져옵니다.", 13, muted));
      importStatus = new SheetDialog.Builder(this).setTitle("보관함에 추가 중").setView(box).show();
      java.util.function.IntConsumer update = n -> {
        if (n != 1 && n != uris.size() && n % 10 != 0) return;
        runOnUiThread(() -> {
          if (destroyed || importStatus == null) return;
          if (!folder) progress.setProgress(n);
          detail.setText(String.format(Locale.getDefault(),
              tr(folder ? "폴더 확인 중 · %1$d곡" : "파일 확인 중 · %1$d / %2$d"), n, uris.size()));
        });
      };
      io.execute(
          () -> {
            Library imported = Library.empty(this);
            imported.includeVideo = request == 463;
            if (folder) imported.folderProgress = update;
            int processed = 0;
            for (Uri u : uris)
              try {
                if (folder) imported.importFolder(u);
                else imported.add(u);
              } catch (Exception e) {
                imported.failedFiles.add(u.toString());
              } finally {
                if (!folder) update.accept(++processed);
              }
            int errors = imported.failedFiles.size();
            runOnUiThread(
                () -> {
                  importing = false;
                  if (importStatus != null) importStatus.dismiss();
                  importStatus = null;
                  if (!destroyed && LibraryStore.get(this).failure == null) {
                    int added = 0;
                    ArrayList<Library.Track> newlyAdded=new ArrayList<>();
                    ArrayList<Library.Track> importedSongs = new ArrayList<>();
                    ArrayList<String> destination =
                        targetPlaylist.isEmpty() ? null : library.playlists.get(targetPlaylist);
                    int listSize = destination == null ? 0 : destination.size();
                    Set<String> addedTo =
                        destination == null ? Collections.emptySet() : new HashSet<>(destination);
                    for (Library.Track incoming : imported.tracks) {
                      String importedId = incoming.id;
                      Library.Track saved = library.byDocument(incoming.uri);
                      if (saved != null) {
                        importedId = saved.id;
                        if (!LyricData.protectedSong(saved) && saved.lyrics.isEmpty() && !incoming.lyrics.isEmpty()) {
                          saved.lyrics = incoming.lyrics;
                          saved.lyricUri = incoming.lyricUri;
                        }
                        if (!incoming.art.isEmpty() && !incoming.art.equals(saved.art))
                          new File(incoming.art).delete();
                      } else {
                        library.append(incoming);
                        newlyAdded.add(incoming);
                        added++;
                      }
                      Library.Track importedSong = library.find(importedId);
                      if (importedSong != null) importedSongs.add(importedSong);
                      if (destination != null && addedTo.add(importedId))
                        destination.add(importedId);
                    }
                    final int addedCount = added;
                    final int placed = destination == null ? 0 : destination.size() - listSize;
                    library.save(
                        null,
                        ok -> {
                          if (destroyed) return;
                          if (!ok) { toast("보관함 저장 실패"); return; }
                          int existing = importedSongs.size() - addedCount;
                          toast(
                              (destination != null ? targetPlaylist + " · " + placed + "곡 추가"
                                  : "보관함 · " + addedCount + "곡 추가" + (targetPlaylist.isEmpty() ? "" : " · 재생목록을 찾을 수 없음"))
                                  + (destination == null && existing > 0 ? " · " + tr("이미 등록됨") + " " + existing : "")
                                  + (errors > 0 ? " · " + errors + "개 파일을 읽지 못했습니다" : ""));
                          boolean automatic=LyricJob.prefs(this).getBoolean("auto",false);
                          if(automatic) LyricJob.auto(this,newlyAdded);
                          if (request == 60 && imported.failedFiles.isEmpty()) {
                            media.offer(newlyAdded, !automatic);
                            return;
                          }
                          if (!imported.failedFiles.isEmpty())
                            new SheetDialog.Builder(this)
                                .setTitle("읽지 못한 파일")
                                .setMessage(String.join("\n", imported.failedFiles))
                                .setPositiveButton("확인", (d, w) -> {if(!automatic)offerNewLyrics(newlyAdded);})
                                .show();
                          else if(!automatic)offerNewLyrics(newlyAdded);
                        });
                    if (destination != null) {
                      playlistFilter = targetPlaylist;
                      albumFilter = "";
                      query = "";
                      tab = "목록";
                    }
                    render();
                  }
                });
          });
    } else if (request == 12 && uri != null) {
      Library.Track t = library.find(lyricTrackId);
      if (t != null)
        io.execute(
            () -> {
              try {
                if (!MusicFiles.lyricName(MusicFiles.name(this, uri))) throw new IOException();
                String raw = MusicFiles.validText(library.read(uri));
                runOnUiThread(
                    () -> {
                      if (destroyed || library.find(t.id) != t) return;

                      try {
                        getContentResolver()
                            .takePersistableUriPermission(
                                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                      } catch (Exception ignored) {
                      }
                      lyricTools.edit(t,raw,uri.toString());
                    });
              } catch (Exception e) {
                toast("가사 파일을 읽지 못했습니다");
              }
            });
    } else if (request == 13 && uri != null) {
      Library.Track exporting = library.find(exportTrackId);
      exportTrackId = "";
      if (exporting == null || exporting.lyrics.isEmpty()) {
        toast("저장할 가사가 없습니다");
        return;
      }
      String raw = exporting.lyrics;
      io.execute(
          () -> {
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
              if (out == null) throw new IOException();
              out.write(raw.getBytes(StandardCharsets.UTF_8));
              toast("가사 파일을 저장했습니다");
            } catch (Exception e) {
              toast("파일을 저장하지 못했습니다");
            }
          });
    }
  }

  void offerNewLyrics(List<Library.Track> songs) {
    for (Library.Track song : songs) {
      if (LyricJob.eligible(song, LyricJob.FILL)) { offerBatchLyrics(songs); return; }
    }
  }

  void offerBatchLyrics(java.util.List<Library.Track> songs) {
    lyricTools.offer(songs,LyricJob.FILL);
  }

  void applyLyrics(Library.Track t, String raw) {
    if(!destroyed)lyricTools.edit(t,raw,"");
  }

  final java.util.HashSet<String> lyricRequests = new java.util.HashSet<>();

  void autoLyrics(Library.Track t) {
    if (!lyricRequests.add(t.id)) {
      toast("가사를 이미 검색하고 있습니다");
      return;
    }
    Library.Track before=t.copy(),query=t.copy();
    boolean bundled = t.id.equals("cool-player-experience-morning-blue");
    LinearLayout status = row();
    status.setPadding(dp(4), dp(12), dp(4), dp(16));
    ProgressBar spinner = new ProgressBar(this);
    spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(accent));
    status.addView(spinner, new LinearLayout.LayoutParams(dp(24), dp(24)));
    TextView message = text(tr(bundled ? "체험곡에 제공된 가사를 불러오는 중" : "곡명과 가수로 가사를 찾는 중"), 15, muted);
    message.setPadding(dp(14), 0, 0, 0);
    status.addView(message, new LinearLayout.LayoutParams(0, -2, 1));
    SheetDialog progress =
        new SheetDialog.Builder(this).setTitle("가사 가져오기").setView(status).create();
    final boolean[] cancelled = {false};
    progress.setOnCancelListener(d -> cancelled[0] = true);
    progress.show();
    searchIo.execute(
        () -> {
          try {
            String raw =
                bundled
                    ? library.bundledLyrics("morning-blue.lrc")
                    : Lyrics.automatic(this, query, !LyricData.missing(before));
            runOnUiThread(
                () -> {
                  lyricRequests.remove(t.id);
                  if (destroyed || cancelled[0]) return;
                  if (lyricsPanel != null
                      && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    android.transition.TransitionManager.beginDelayedTransition(
                        lyricsPanel.lyricContent, new android.transition.Fade().setDuration(280));
                  }
                  progress.dismiss();
                  if(!LyricData.same(library.find(t.id),before)){toast("곡 정보가 바뀌었습니다");return;}
                  Lyrics.Result found=LyricFiles.result(query,raw);
                  if (!LyricData.missing(before)
                      && !LyricData.inspect(before.lyrics, before.duration).valid()
                      && !LyricData.inspect(found.text, before.duration).valid()) {
                    Actions alternatives = new Actions();
                    alternatives.add("다른 가사 검색", () -> searchLyrics(t));
                    alternatives.add("싱크 자동 맞춤", () -> LyricTiming.draft(this, before));
                    alternatives.add("찾은 가사 비교", () -> lyricTools.compare(before, found, () -> {}));
                    alternatives.show("싱크 가사를 찾지 못했습니다. 기존 가사는 그대로입니다.");
                    return;
                  }
                  if(!LyricData.missing(before)||LyricData.locked(before)||found.review||LyricData.flagged(before,"wrong"))
                    lyricTools.compare(before,found,()->{});
                  else lyricTools.save(before,found,false,found.id.isEmpty()?before.lyricUri:"");
                });
          } catch (Exception e) {
            runOnUiThread(
                () -> {
                  lyricRequests.remove(t.id);
                  if (destroyed || cancelled[0]) return;
                  progress.dismiss();
                  if (e instanceof Lyrics.HttpFailure && ((Lyrics.HttpFailure) e).cooling()) {
                    Lyrics.HttpFailure limit = (Lyrics.HttpFailure) e;
                    if (limit.candidate != null) {
                      Lyrics.Result candidate = limit.candidate;
                      candidate.reason = limit.availableAfter() + "\n" + candidate.reason;
                      lyricTools.compare(before, candidate, () -> {});
                    } else {
                      new SheetDialog.Builder(this).setTitle("가사 검색 결과")
                          .setMessage(limit.availableAfter() + "\n다른 곳에서도 이 곡에 맞는 가사를 찾지 못했습니다.")
                          .setPositiveButton("직접 검색", (d, w) -> searchLyrics(t)).show();
                    }
                    return;
                  }
                  new SheetDialog.Builder(this)
                      .setTitle("가사를 가져오지 못했습니다")
                      .setMessage(e.getMessage() == null ? "연결을 확인하고 다시 시도해 주세요." : e.getMessage())
                      .setPositiveButton("수동 검색", (d, w) -> searchLyrics(t))
                      .setNegativeButton("닫기", null)
                      .show();
                });
          }
        });
  }

  void addLyricShortcuts(Actions menu, Library.Track t) {
    menu.item("search", "가사 직접 검색", () -> searchLyrics(t));
    boolean plain = !LyricData.missing(t) && !LyricData.inspect(t.lyrics, t.duration).valid();
    menu.item("download", plain ? "싱크 가사 찾기" : "가사 자동 검색", () -> autoLyrics(t));
    menu.item("edit", "가사 편집", () -> editLyrics(t));
    if (t.lyrics.trim().isEmpty()) return;
    if (plain && Lyrics.parse(t.lyrics).isEmpty()) menu.item("clock", "싱크 자동 맞춤", () -> LyricTiming.draft(this, t.copy()));
    else menu.item("clock", "가사 싱크 조절", this::showLyricTiming);
  }

  Actions lyricOptions(Library.Track t, boolean fromPlayer) {
    Actions menu = new Actions();
    menu.section("가사 파일");
    boolean exists = !t.lyrics.trim().isEmpty();
    if (!fromPlayer || exists) menu.item("folder", "가사 파일 불러오기", () -> importLyrics(t));
    if (!fromPlayer && exists) menu.item("export", "가사 파일 내보내기", () -> exportLyrics(t));
    menu.section("가사 표시");
    menu.item("font", "가사 글자 크기", this::chooseLyricSize);
    menu.item("settings", "가사 설정", lyricTools::options);
    if (!LyricData.missing(t) && Lyrics.parse(t.lyrics).isEmpty()) menu.item("clock", "가사 싱크 조절", this::showLyricTiming);
    menu.section("가사 관리");
    menu.item("edit", "이 곡의 가사 설정", () -> lyricTools.trackOptions(t));
    return menu;
  }

  void lyricsMenu(Library.Track t) {
    Actions menu = new Actions();
    if (!fullLyrics) menu.item("expand", "전체 가사 보기", this::openFullLyrics);
    menu.section("이 곡의 가사");
    addLyricShortcuts(menu, t);
    Actions more = lyricOptions(t, false);
    menu.entries.putAll(more.entries);
    menu.icons.putAll(more.icons);
    menu.sections.putAll(more.sections);
    menu.section("가사 관리");
    menu.item("lyrics", "보관함 가사 관리", lyricTools::home);
    menu.grid("가사 도구");
  }

  void importLyrics(Library.Track t) {
    lyricTrackId = t.id;
    Intent in =
        new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("*/*")
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            .addCategory(Intent.CATEGORY_OPENABLE);
    startActivityForResult(in, 12);
  }

  void editLyrics(Library.Track t) {
    EditText edit = new EditText(this);
    edit.setText(t.lyrics);
    edit.setGravity(Gravity.TOP);
    edit.setMinLines(8);
    edit.setHint(tr("가사 입력"));
    new SheetDialog.Builder(this)
        .setTitle("가사 편집")
        .setView(edit)
        .validate(() -> {
          if (library.find(t.id) != t) { edit.setError(tr("곡이 변경되었습니다")); return false; }
          if (!edit.getText().toString().trim().isEmpty()) return true;
          edit.setError(tr("가사를 입력하세요"));
          return false;
        })
        .setPositiveButton("저장", (dd, ww) -> applyLyrics(t, edit.getText().toString()))
        .setNegativeButton("취소", null)
        .show();
  }

  void exportLyrics(Library.Track t) {
    if (t.lyrics.isEmpty()) {
      toast("저장할 가사가 없습니다");
      return;
    }
    exportTrackId = t.id;
    startActivityForResult(
        new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .setType("text/plain")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(
                Intent.EXTRA_TITLE,
                t.title + (Lyrics.parse(t.lyrics).isEmpty() ? ".txt" : ".lrc")),
        13);
  }

  void searchLyrics(Library.Track t) {
    new LyricsSearch(this).show(t);
  }

  // Expand in place so the surrounding menu and scroll position stay available.
  LinearLayout fold(LinearLayout parent, String title, boolean expanded) {
    return fold(parent, title, expanded, null);
  }

  LinearLayout fold(LinearLayout parent, String title, boolean expanded, Set<String> remembered) {
    TextView header = button(title, () -> {});
    header.setTextSize(15);
    header.setCompoundDrawablePadding(dp(10));
    String glyph = remembered == openSettings ? settingIcon(title) : SheetDialog.menuIcon(title);
    if (remembered == openSettings) header.setTextColor(ink);
    header.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
    header.setPadding(dp(10), dp(4), dp(10), dp(4));
    LinearLayout group = column();
    parent.addView(header, new LinearLayout.LayoutParams(-1, -2));
    parent.addView(group);
    Runnable refresh = () -> {
      boolean open = group.getVisibility() == View.VISIBLE;
      header.setCompoundDrawablesRelativeWithIntrinsicBounds(new PlayerGlyph(glyph, accent, dp(20)), null,
          new PlayerGlyph(open ? "up" : "down", accent, dp(18)), null);
      header.setContentDescription(tr(title) + " " + tr(open ? "접기" : "펼치기"));
      if (remembered == openSettings) {
        header.setSelected(open);
        header.setTextColor(open ? accent : ink);
        header.setTypeface(open ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
      }
    };
    header.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x227788aa), null, shape(Color.WHITE, 12)));
    group.setVisibility(expanded ? View.VISIBLE : View.GONE);
    refresh.run();
    header.setOnClickListener(v -> {
      group.setVisibility(group.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
      refresh.run();
      if (remembered != null) {
        if (group.getVisibility() == View.VISIBLE) remembered.add(title);
        else remembered.remove(title);
      }
      if (group.getVisibility() == View.VISIBLE) {
        group.post(() -> group.requestRectangleOnScreen(
            new Rect(0, 0, group.getWidth(), Math.min(dp(116), group.getHeight())), false));
      }
    });
    return group;
  }

  final Set<String> openSettings = new HashSet<>();
  String settingsQuery = "";

  private String settingIcon(String title) {
    if (title.startsWith("가사")) return "lyrics";
    if (title.startsWith("화면")) return "language";
    if (title.startsWith("재생목록")) return "playlist";
    if (title.equals("재생 옵션")) return "play";
    if (title.equals("음향 효과")) return "wave";
    if (title.equals("기기 연결")) return "link";
    if (title.startsWith("파일")) return "folder";
    if (title.startsWith("보관함")) return "music";
    if (title.equals("도움말")) return "bookmark";
    return "info";
  }

  // Reuse the actual controls so switches, current values and actions never diverge.
  static boolean matchesSetting(String name, String query) {
    String key = Studio.compact(name);
    for (String word : query.trim().split("\\s+")) if (!key.contains(Studio.compact(word))) return false;
    return true;
  }

  TextView sectionTitle(LinearLayout parent, String title) {
    TextView label = text(title, 14, accent);
    label.setTypeface(Typeface.DEFAULT_BOLD);
    label.setPadding(dp(6), dp(parent.getChildCount() == 0 ? 6 : 20), dp(6), dp(8));
    label.setTag("settings-section");
    if (Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
    parent.addView(label);
    return label;
  }

  private void filterSettings(LinearLayout stack, TextView empty, String raw) {
    settingsQuery = raw;
    String term = Studio.compact(raw);
    boolean search = !term.isEmpty();
    boolean exactRow = false;
    if (search) {
      for (int i = 0; i < stack.getChildCount() && !exactRow; i++) {
        if (!(stack.getChildAt(i) instanceof LinearLayout)) continue;
        LinearLayout group = (LinearLayout) stack.getChildAt(i);
        for (int j = 0; j < group.getChildCount(); j++) {
          Object label = group.getChildAt(j).getTag();
          if (label instanceof String && matchesSetting((String) label, raw)) {
            exactRow = true;
            break;
          }
        }
      }
    }
    int hits = 0;
    View section = null;
    for (int i = 0; i < stack.getChildCount(); i++) {
      View v = stack.getChildAt(i);
      if ("settings-section".equals(v.getTag())) {
        section = v;
        section.setVisibility(search ? View.GONE : View.VISIBLE);
        continue;
      }
      if (!(v instanceof LinearLayout)) continue;
      LinearLayout group = (LinearLayout) v;
      String title = (String) group.getTag();
      boolean matchSection = !exactRow && title != null && Studio.compact(tr(title)).contains(term);
      int found = 0;
      View divider = null;
      for (int n = 0; n < group.getChildCount(); n++) {
        View item = group.getChildAt(n);
        if (item.getTag() == null) {
          divider = item;
          divider.setVisibility(View.GONE);
          continue;
        }
        String name = (String) item.getTag();
        boolean show = !search || matchSection || matchesSetting(name, raw);
        item.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && found++ > 0 && divider != null) divider.setVisibility(View.VISIBLE);
        divider = null;
      }
      if (title != null) stack.getChildAt(i - 1).setVisibility(search ? View.GONE : View.VISIBLE);
      boolean visible = search ? found > 0 : title == null || openSettings.contains(title);
      group.setVisibility(visible ? View.VISIBLE : View.GONE);
      if (found > 0 && section != null) section.setVisibility(View.VISIBLE);
      hits += found;
    }
    empty.setVisibility(hits == 0 ? View.VISIBLE : View.GONE);
  }

  LinearLayout settingsGroup(LinearLayout parent, String title) {
    LinearLayout group = fold(parent, title, openSettings.contains(title), openSettings);
    group.setTag(title);
    TextView header = (TextView) parent.getChildAt(parent.getChildCount() - 2);
    header.setPadding(dp(14), dp(10), dp(14), dp(10));
    header.setMinHeight(dp(54));
    header.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x227788aa),
        shape(darkTheme ? 0xff232831 : Color.WHITE, 15), shape(Color.WHITE, 15)));
    ((LinearLayout.LayoutParams) header.getLayoutParams()).bottomMargin = dp(5);
    LinearLayout.LayoutParams inset = new LinearLayout.LayoutParams(-1, -2);
    inset.setMarginStart(dp(14));
    inset.bottomMargin = dp(8);
    group.setLayoutParams(inset);
    group.setBackground(shape(darkTheme ? 0xff1e232c : 0xffeef2f8, 16));
    group.setClipToOutline(true);
    return group;
  }

  void settingRow(LinearLayout group, String symbol, String title, String value, Runnable action) {
    if (group.getChildCount() > 0) {
      View divider = new View(this);
      divider.setBackgroundColor(darkTheme ? 0xff343944 : 0xffdfe4eb);
      LinearLayout.LayoutParams d = new LinearLayout.LayoutParams(-1, 1);
      d.leftMargin = dp(52);
      group.addView(divider, d);
    }
    LinearLayout row = row();
    row.setTag(tr(title) + " " + title + " " + tr(value) + (symbol.equals("eq") ? " EQ 이퀄라이저 저음 고음 프리셋 밴드"
        : title.contains("가사 글자") ? " 자막 폰트 크기"
        : title.contains("가사 검색") ? " 가사 검색 타이밍 싱크 다운로드 자동 검색"
        : title.contains("테마") || title.equals("화면 모드") ? " 테마 다크 라이트 배경 야간"
        : title.contains("사용법") ? " 도움말 안내"
        : title.contains("저장공간") ? " 캐시 용량 정리"
        : title.equals("보관함 정리") ? " 폴더 제거 앨범 제거 앨범 삭제"
        : title.equals("기기 전체 검색") ? " 기기 전체 스캔 음악 동영상" : ""));
    row.setPadding(dp(14), dp(8), dp(12), dp(8));
    row.setMinimumHeight(dp(58));
    ImageView image = new ImageView(this);
    image.setImageDrawable(new PlayerGlyph(symbol, accent, dp(22)));
    row.addView(image, new LinearLayout.LayoutParams(dp(24), dp(24)));
    TextView name = text(tr(title), 15, ink);
    name.setPadding(dp(12), 0, dp(8), 0);
    row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
    TextView detail = text(tr(value), 13, muted);
    detail.setMaxLines(1);
    detail.setMaxWidth(dp(128));
    detail.setEllipsize(TextUtils.TruncateAt.END);
    row.addView(detail);
    TextView chevron = text("  ›", 21, muted);
    row.addView(chevron);
    row.setBackground(
        new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x227788aa), null, shape(Color.WHITE, 16)));
    row.setClickable(true);
    row.setFocusable(true);
    row.setOnClickListener(v -> {
      if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
        row.animate().cancel();
        row.setScaleX(.985f);
        row.setScaleY(.985f);
        row.animate().scaleX(1).scaleY(1).setDuration(180)
            .setInterpolator(new android.view.animation.PathInterpolator(.22f, .75f, .18f, 1)).start();
      }
      action.run();
    });
    group.addView(row);
  }

  void settingSwitch(LinearLayout group, String title, boolean checked,
      java.util.function.Consumer<Boolean> changed) {
    if (group.getChildCount() > 0) {
      View divider = new View(this);
      divider.setBackgroundColor(darkTheme ? 0xff343438 : 0xffe8e8ed);
      LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, 1);
      line.setMargins(dp(16), 0, dp(16), 0);
      group.addView(divider, line);
    }
    LinearLayout row = row();
    row.setTag(tr(title) + " " + title);
    row.setPadding(dp(16), dp(6), dp(16), dp(6));
    row.setMinimumHeight(dp(54));
    row.addView(text(tr(title), 15, ink), new LinearLayout.LayoutParams(0, -2, 1));
    Switch toggle = new Switch(this);
    toggle.setContentDescription(tr(title));
    toggle.setShowText(false);
    toggle.setChecked(checked);
    toggle.setThumbTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
    toggle.setTrackTintList(new android.content.res.ColorStateList(
        new int[][] {new int[] {android.R.attr.state_checked}, new int[] {}},
        new int[] {0xff34c759, darkTheme ? 0xff505158 : 0xffd7d9df}));
    toggle.setOnCheckedChangeListener((v, value) -> changed.accept(value));
    row.addView(toggle, new LinearLayout.LayoutParams(-2, dp(48)));
    row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    row.getChildAt(0).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    row.setOnClickListener(v -> toggle.toggle());
    group.addView(row);
  }

  int lyricFontSize() {
    return getSharedPreferences("settings", 0).getInt("lyricFontSize", 24);
  }

  void chooseLyricSize() {
    int[] sizes = {18, 22, 24, 28, 32, 36};
    String[] labels = {"18", "22", "24", "28", "32", "36"};
    int selected = -1;
    for (int i = 0; i < sizes.length; i++) if (sizes[i] == lyricFontSize()) selected = i;
    new SheetDialog.Builder(this).setTitle("가사 글자 크기")
        .setSingleChoiceItems(labels, selected, (d, w) -> {
          getSharedPreferences("settings", 0).edit().putInt("lyricFontSize", sizes[w]).apply();
          d.dismiss(); render();
        }).show();
  }

  String tr(String source) { return AppLanguage.text(this, source); }

  void scanDuplicates() {
    files.scanDuplicates();
  }

  void showAppEqualizer() {
    int selected = getSharedPreferences("settings", 0).getInt("eqPreset", 0);
    new SheetDialog.Builder(this)
        .setTitle("기본 음색 선택")
        .setMessage("기본 음색을 선택하면 10밴드 조절은 꺼집니다. 31밴드 추가 효과는 그대로 유지됩니다.")
        .setSingleChoiceItems(
            AppEqualizer.NAMES,
            selected,
            (dialog, index) -> {
              getSharedPreferences("settings", 0)
                  .edit()
                  .putBoolean("advancedEq", false)
                  .putInt("eqPreset", index)
                  .apply();
              dialog.dismiss();
              render();
            })
        .show();
  }

  void chooseLanguage() {
    String[] codes = AppLanguage.CODES;
    int selected =
        Arrays.asList(codes)
            .indexOf(getSharedPreferences("settings", 0).getString("language", "system"));
    new SheetDialog.Builder(this).setTitle("언어")
        .setSingleChoiceItems(AppLanguage.NAMES, selected, (d, w) -> {
          getSharedPreferences("settings", 0).edit().putString("language", codes[w]).apply();
          d.dismiss(); render();
        }).show();
  }

  void showInfoAsset(String title, String asset) {
    try {
      LinearLayout sections = column();
      boolean guide = asset.startsWith("guide-");
      if (guide) {
        String imagePath = "guide/" + asset.substring(6, asset.indexOf('.')) + ".png";
        android.graphics.Bitmap screenshot;
        try (java.io.InputStream imageStream = getAssets().open(imagePath)) {
          screenshot = android.graphics.BitmapFactory.decodeStream(imageStream);
        }
        ImageView preview = new ImageView(this);
        preview.setImageBitmap(screenshot);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setContentDescription(title + " 화면 예시, 누르면 확대");
        preview.setBackground(shape(darkTheme ? 0xff2c2c2e : Color.WHITE, 18));
        preview.setPadding(dp(8), dp(8), dp(8), dp(8));
        sections.addView(preview, new LinearLayout.LayoutParams(-1, dp(260)));
        TextView hint = text("실제 앱 화면 · 누르면 크게 보기", 12, muted);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(8), 0, dp(14));
        sections.addView(hint);
        preview.setOnClickListener(v -> {
          ImageView full = new ImageView(this);
          full.setImageBitmap(screenshot);
          full.setAdjustViewBounds(true);
          full.setScaleType(ImageView.ScaleType.FIT_CENTER);
          new SheetDialog.Builder(this).setTitle(title).setView(full).show();
        });
      }
      int step = 0;
      String source = tr(library.bundledLyrics(asset));
      if (asset.equals("APACHE-2.0.txt") || asset.equals("lgpl-2.1.txt")) {
        TextView license = text(source.replaceAll("(?m)^[ \t]+", ""), 13, ink);
        license.setGravity(Gravity.START);
        license.setTextIsSelectable(true);
        license.setLineSpacing(dp(3), 1.1f);
        license.setPadding(dp(4), dp(8), dp(4), dp(8));
        new SheetDialog.Builder(this)
            .setTitle(asset.equals("lgpl-2.1.txt") ? title : "오픈소스 라이선스 · Apache 2.0")
            .setMessage(
                asset.equals("lgpl-2.1.txt")
                    ? "MP3 변환에 Jump3r 1.0.5를 사용합니다. https://git.iem.at/sciss/jump3r"
                    : "앱에 포함된 AndroidX·Media3·Guava 등 오픈소스 구성요소의 라이선스입니다. Cool Player 자체의 이용약관이"
                          + " 아닙니다.")
            .setView(license)
            .show();
        return;
      }
      boolean firstSection = true;
      for (String section : source.split("\\n\\s*\\n")) {
        LinearLayout cardView = column();
        if (guide) {
          cardView.setPadding(dp(14), dp(10), dp(14), dp(10));
          cardView.setBackground(shape(darkTheme ? 0xff2c2c2e : Color.WHITE, 18));
        } else {
          cardView.setPadding(dp(4), firstSection ? 0 : dp(16), dp(4), 0);
        }
        firstSection = false;
        int split = section.indexOf('\n');
        if (split > 0 && section.substring(0, split).length() < 45) {
          TextView heading =
              text(
                  (guide ? (++step) + "  " : "")
                      + section.substring(0, split).replaceFirst("^\\d+\\.\\s*", ""),
                  16,
                  ink);
          heading.setTypeface(null, Typeface.BOLD);
          cardView.addView(heading);
          space(cardView, guide ? 8 : 4);
          section = section.substring(split + 1);
        }
        android.text.SpannableStringBuilder body = new android.text.SpannableStringBuilder();
        for (String line : section.split("\\n")) {
          if (body.length() > 0) body.append("\n");
          String clean = line.trim();
          if (clean.startsWith("https://") || clean.startsWith("http://")) {
            String label = clean.contains("creativecommons.org") ? "라이선스 보기 ↗"
                : clean.contains("commons.wikimedia.org") ? "음원 출처 보기 ↗"
                : clean.contains("apache.org") ? "Apache 2.0 원문 ↗"
                : clean.contains("github.com/androidx/media") ? tr("Media3 프로젝트 ↗")
                : clean.contains("github.com/androidx/androidx") ? tr("AndroidX 프로젝트 ↗")
                : clean.contains("github.com/google/guava") ? tr("Guava 프로젝트 ↗")
                : clean.contains("joshwoodward.com") ? tr("Josh Woodward 공식 사이트 ↗")
                : android.net.Uri.parse(clean).getHost() + " ↗";
            int start = body.length(); body.append(tr(label));
            body.setSpan(new android.text.style.URLSpan(clean), start, body.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
          } else body.append(line);
        }
        TextView copy = text(body.toString(), 14, muted);
        copy.setText(body);
        copy.setTextIsSelectable(false);
        copy.setLinksClickable(true);
        copy.setLinkTextColor(accent);
        copy.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());

        copy.setLineSpacing(dp(3), 1.1f);
        cardView.addView(copy);
        sections.addView(cardView, new LinearLayout.LayoutParams(-1, -2));
        if (guide) space(sections, 6);
      }
      new SheetDialog.Builder(this).setTitle(title).setView(sections).show();
    } catch (java.io.IOException e) { toast("안내를 불러오지 못했습니다"); }
  }

  void showSpotlightTutorial() {
    now = false; tab = "목록"; playlistFilter = ""; albumFilter = ""; query = "";
    render();
      for (String demoName : library.playlists.keySet()) {
        if (!library.playlists.get(demoName).contains("cool-player-welcome")) continue;
        final String demo = demoName;
      root.post(
          () ->
              SpotlightGuide.show(
                  this,
                  root.findViewWithTag("guide-tab-목록"),
                  "1 / 4 · 재생목록\n목록 탭에서 체험곡을 찾아보세요.",
                  "목록으로 이동",
                  () -> {
                    tab = "목록";
                    playlistFilter = "";
                    albumFilter = "";
                    now = false;
                    render();
                    root.post(
                        () ->
                            SpotlightGuide.show(
                                this,
                                root.findViewWithTag("guide-playlist-" + demo),
                                "2 / 4 · 체험곡\n체험 재생목록을 열어보세요.",
                                "재생목록 열기",
                                () -> {
                                  playlistFilter = demo;
                                  query = "";
                                  render();
                                  list.post(
                                      () -> {
                                        Library.Track morning =
                                            library.find("cool-player-experience-morning-blue");
                                        if (morning == null) {
                                          toast("Morning Blue 체험곡을 추가해 주세요.");
                                          return;
                                        }
                                        int index = visible.indexOf(morning);
                                        if (index < 0) return;
                                        list.setSelection(index);
                                        list.post(
                                            () ->
                                                SpotlightGuide.show(
                                                    this,
                                                    list.getChildAt(
                                                        index - list.getFirstVisiblePosition()),
                                                    "3 / 4 · Morning Blue\n"
                                                        + "Morning Blue를 열고 가사 화면으로 이동하세요.",
                                                    "Morning Blue 열기",
                                                    () -> {
                                                      if (player == null) {
                                                        toast("재생 준비 후 튜토리얼을 다시 열어주세요.");
                                                        return;
                                                      }
                                                      // Tutorial selection must never inherit a
                                                      // playing queue's playWhenReady state.
                                                      player.setPlayWhenReady(false);
                                                      ArrayList<MediaItem> tutorialItems =
                                                          new ArrayList<>();
                                                      for (Library.Track item :
                                                          new ArrayList<>(visible))
                                                        tutorialItems.add(item.media());
                                                      player.setMediaItems(tutorialItems, index, 0);
                                                      player.prepare();
                                                      now = true;
                                                      fullLyrics = false;
                                                      showPhoneLyrics = true;
                                                      render();
                                                      root.post(
                                                          () -> {
                                                            View fetch =
                                                                root.findViewWithTag(
                                                                    "guide-fetch-lyrics");
                                                            if (fetch == null) {
                                                              toast("이미 가사가 저장되어 있습니다.");
                                                              return;
                                                            }
                                                            SpotlightGuide.show(
                                                                this,
                                                                fetch,
                                                                "4 / 4 · 가사 가져오기\n"
                                                                    + "강조된 ‘가사 가져오기’ 버튼을 눌러 가사를"
                                                                    + " 검색하고 저장하세요.",
                                                                "가사 가져오기",
                                                                fetch::performClick);
                                                          });
                                                    }));
                                      });
                                }));
                  }));
        return;
      }
    toast("체험 재생목록이 있어야 튜토리얼을 볼 수 있습니다. 사용법에서 체험곡을 추가해 주세요.");
  }

  void showUserGuide() {
    String[] topics = {
      "음악 추가", "재생", "가사", "재생목록, 위젯", "설정", "체험곡"
    };
    new SheetDialog.Builder(this).setTitle("사용법").setNavigationItems(topics,
        (dialog, index) -> showInfoAsset(topics[index], "guide-" + index + ".txt")).show();
  }

  void sleepTimer() {
    SharedPreferences prefs = getSharedPreferences("settings", 0);
    boolean running = prefs.getLong("sleepEnd", 0) > System.currentTimeMillis();
    new SheetDialog.Builder(this)
        .setTitle("취침 타이머")
        .setItems(
            running ? new String[] {"15분", "30분", "45분", "60분", "90분", "타이머 끄기"}
                    : new String[] {"15분", "30분", "45분", "60분", "90분"},
            (d, w) -> {
              long minutes = new long[] {15, 30, 45, 60, 90, 0}[w];
              prefs
                  .edit()
                  .putLong(
                      "sleepEnd",
                      minutes == 0 ? 0 : System.currentTimeMillis() + minutes * 60000)
                  .apply();
              startService(
                  PlaybackCommands.command(this, PlaybackService.SLEEP)
                      .putExtra("minutes", minutes));
              toast(minutes == 0 ? "취침 타이머를 껐습니다" : minutes + "분 후에 재생을 멈춥니다");
              render();
            })
        .show();
  }

  void chooseSpeed() {
    new SheetDialog.Builder(this)
        .setTitle("재생 속도")
        .setItems(
            new String[] {"0.75×", "1.0×", "1.25×", "1.5×", "2.0×"},
            (d, w) -> {
              if (player == null) { toast("재생 준비 중입니다. 잠시 후 다시 눌러 주세요."); return; }
              float speed = new float[] {.75f, 1f, 1.25f, 1.5f, 2f}[w];
              player.setPlaybackSpeed(speed);
              toast(tr("재생 속도") + " " + speed + "×");
              render();
            })
        .show();
  }

  void renderSettings() {
    heading(body, "설정", "");
    ScrollView scroll = new ScrollView(this);
    LinearLayout stack = column();
    TextView empty = text(tr("일치하는 설정이 없습니다"), 15, muted);
    empty.setGravity(Gravity.CENTER);
    empty.setPadding(0, dp(24), 0, 0);
    pages.search(body, "설정 검색", settingsQuery, value -> {
      filterSettings(stack, empty, value);
      scroll.scrollTo(0, 0);
    });
    space(body, 8);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.addView(stack);
    body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    SharedPreferences prefs = getSharedPreferences("settings", 0);
    sectionTitle(stack, "바로가기");
    LinearLayout frequent = pages.quickRow(stack);
    pages.quick(frequent, "lyrics", "가사 관리", lyricTools::home);
    frequent.getChildAt(0).setTag(tr("보관함 가사 관리") + " 가사 관리 전체 검색");
    pages.quick(frequent, "eq", "이퀄라이저", audioPanel::equalizer);
    frequent.getChildAt(1).setTag(tr("이퀄라이저") + " EQ 이퀄라이저 저음 고음 프리셋 10밴드 31밴드 기본 음색 " + audioPanel.baseName());
    frequent.getChildAt(1).setContentDescription(tr("이퀄라이저") + " · " + audioPanel.baseName());
    sectionTitle(stack, "기본 설정");
    LinearLayout appearance = settingsGroup(stack, "가사");
    settingRow(
        appearance, "lyrics", "가사 글자 크기", String.valueOf(lyricFontSize()), this::chooseLyricSize);
    settingSwitch(appearance, "가사 자동 스크롤", prefs.getBoolean("follow", true),
        value -> prefs.edit().putBoolean("follow", value).apply());
    settingRow(appearance, "settings", "가사 검색 설정", "", lyricTools::options);
    LinearLayout display = settingsGroup(stack, "화면");
    settingRow(
        display, "language", tr("언어"), AppLanguage.displayName(this), this::chooseLanguage);
    String[] modes = {"기기 설정", "라이트", "다크"};
    int selected =
        Arrays.asList("system", "light", "dark").indexOf(prefs.getString("theme", "system"));
    settingRow(
        display,
        "album",
        "화면 모드",
        modes[Math.max(0, selected)],
        () ->
            new SheetDialog.Builder(this)
                .setTitle("화면 모드")
                .setSingleChoiceItems(
                    modes,
                    selected,
                    (d, w) -> {
                      prefs
                          .edit()
                          .putString("theme", new String[] {"system", "light", "dark"}[w])
                          .apply();
                      d.dismiss();
                      colors();
                      render();
                    })
                .show());
    sectionTitle(stack, "음악 재생");
    LinearLayout audio = settingsGroup(stack, "재생 옵션");
    String speed =
        player == null
            ? "1.0×"
            : String.format(Locale.ROOT, "%.2g×", player.getPlaybackParameters().speed);
    settingRow(
        audio,
        "play",
        "재생 속도",
        speed,
        this::chooseSpeed);
    long remaining = prefs.getLong("sleepEnd", 0) - System.currentTimeMillis();
    settingRow(
        audio,
        "clock",
        "취침 타이머",
        remaining > 0 ? (remaining / 60000 + 1) + "분 남음" : "끔",
        this::sleepTimer);
    LinearLayout sound = settingsGroup(stack, "음향 효과");
    LinearLayout devices = settingsGroup(stack, "기기 연결");
    PlaybackContinuity.settings(this, devices);
    sectionTitle(stack, "내 음악");
    LinearLayout records = settingsGroup(stack, "재생목록");
    audioPanel.settings(sound, records);
    LinearLayout files = settingsGroup(stack, "파일 관리");
    settingRow(
        files,
        "export",
        "음원 추출 내역",
        ExportService.busy
            ? "진행 중"
            : ExportService.state(this).contains("source") ? "이전 작업 보기" : "",
        media::exportStatus);
    settingRow(
        devices,
        "settings",
        "차량 블루투스 기기",
        "가사 화면 유지",
        () -> carScreenAwake.bluetooth.showPicker());
    LinearLayout libraryGroup = settingsGroup(stack, "보관함");
    settingRow(libraryGroup, "folder", "보관함 정리", "앨범 · 폴더", cleanup::menu);
    settingRow(libraryGroup, "search", "기기 전체 검색", "음악 · 동영상", deviceMedia::choose);
    settingRow(libraryGroup, "settings", "저장공간 관리", "", () -> StorageCare.show(this, false));
    organizer.settings(libraryGroup, files, records);
    settingRow(libraryGroup, "add", "음악 가져오기", "", this::importMenu);
    settingRow(libraryGroup, "sort", "중복 곡 정리", "", this::scanDuplicates);
    settingRow(
        display,
        "album",
        "현재 곡 앨범아트",
        "",
        () -> {
          Library.Track t = current();
          if (t != null) artworkMenu(t);
          else toast("먼저 보관함에서 곡을 선택하세요");
        });
    settingRow(
        display,
        "queue",
        "홈 화면 위젯 추가",
        "",
        () -> {
          android.appwidget.AppWidgetManager widgets =
              android.appwidget.AppWidgetManager.getInstance(this);
          new SheetDialog.Builder(this)
              .setTitle("위젯 선택")
              .setItems(
                  new String[] {"가로형 플레이어", "앨범형 플레이어", "재생목록", "작은 재생목록"},
                  (dialog, index) -> {
                    Class<?> type =
                        index == 0
                            ? PlayerWidget.class
                            : index == 1
                                ? SquarePlayerWidget.class
                                : index == 2 ? PlaylistWidget.class : SmallPlaylistWidget.class;
                    if (widgets.isRequestPinAppWidgetSupported())
                      widgets.requestPinAppWidget(new ComponentName(this, type), null, null);
                    else toast("홈 화면을 길게 눌러 Cool Player 위젯을 선택하세요");
                  })
              .show();
        });
    sectionTitle(stack, "앱 정보");
    LinearLayout help = settingsGroup(stack, "도움말");
    settingRow(help, "lyrics", "사용법", "", this::showUserGuide);
    settingRow(help, "info", "튜토리얼 다시 보기", "", this::showSpotlightTutorial);
    LinearLayout legal = settingsGroup(stack, "저작권");
    settingRow(
        legal,
        "info",
        "Cool Player 안내 및 저작권",
        "",
        () -> showInfoAsset("Cool Player 안내 및 저작권", "COPYRIGHT.txt"));
    settingRow(legal, "music", "체험곡 출처", "", () -> showInfoAsset("체험곡 출처", "DEMO_CREDITS.txt"));
    settingRow(legal, "info", "오픈소스 고지", "", () ->
        new SheetDialog.Builder(this).setTitle("오픈소스 고지")
            .setNavigationItems(new String[]{"사용한 라이브러리", "라이선스 전문"}, (dialog, index) ->
                showInfoAsset(index == 0 ? "사용한 라이브러리" : "라이선스 전문",
                    index == 0 ? "OPEN_SOURCE.txt" : "APACHE-2.0.txt")).show());
    LinearLayout about = settingsGroup(stack, "Cool Player");
    settingRow(
        about,
        "music",
        "앱 정보",
        appVersion(),
        () ->
            new SheetDialog.Builder(this)
                .setTitle("Cool Player " + appVersion())
                .setMessage(
                    "음악 듣기\n곡을 눌러 재생하고, 화면 아래 곡 이름을 누르면 플레이어가 열립니다. "
                        + "홈 화면에 위젯을 추가하면 앱을 열지 않고도 재생할 수 있습니다.\n\n"
                        + "가사 보기\n앨범아트를 누르면 가사가 보입니다. 줄마다 시간이 있는 가사는 재생에 맞춰 움직입니다. "
                        + "가사 도구에서 직접 검색하거나 LRC, TXT 파일을 불러올 수 있습니다.\n\n"
                        + "음향 효과\n설정에서 이퀄라이저를 열어 음색을 바꿔 보세요. 기기에 따라 사용할 수 있는 효과가 다릅니다.\n\n"
                        + "파일 삭제\n보관함에서 제거해도 원본은 남습니다. 원본 파일 삭제를 확인하면 음원과 연결된 가사 파일도 지워질 수 있습니다.")
                .setPositiveButton("확인", null)
                .show());
    settingRow(
        about,
        "lyrics",
        "데이터 사용 안내",
        "",
        () ->
            new SheetDialog.Builder(this)
                .setTitle("데이터 사용 안내")
                .setMessage(
                    "기기에 저장하는 정보\n음량 분석 결과와 청취 기록은 이 기기에 저장합니다. 청취 통계에서 기록을 지울 수 있습니다.\n\n"
                        + "온라인 검색\n앨범아트나 가사를 찾을 때 필요한 곡명, 가수, 앨범명, 녹음 ID를 iTunes, LRCLIB, 벅스, MusicBrainz에 보냅니다.\n\n"
                        + "원본 파일\n보관함에서 곡을 빼도 원본은 남습니다. 원본 파일 삭제를 확인하면 음원과 연결된 가사 파일이 함께 지워질 수 있습니다.\n\n"
                        + "앱을 삭제하기 전에\n재생목록, 설정, 앱에 저장한 가사와 앨범아트는 앱을 삭제하면 사라집니다. "
                        + "파일 관리에서 백업하거나 가사 파일 내보내기로 LRC, TXT 파일을 따로 저장하세요.")
                .setPositiveButton("확인", null)
                .show());
    settingRow(
        about,
        "music",
        "홈페이지",
        "",
        () ->
            startActivity(
                new Intent(
                    Intent.ACTION_VIEW, Uri.parse("https://hun8902.github.io/CoolPlayer/"))));
    settingRow(
        help, "lyrics", "음향 · 영상 사용법", "", () -> showInfoAsset("음향 · 영상 사용법", "media-guide.txt"));
    settingRow(
        legal,
        "music",
        "MP3 인코더 · Jump3r",
        "LGPL 2.1+",
        () -> showInfoAsset("Jump3r 1.0.5 · LAME / Sciss", "lgpl-2.1.txt"));
    stack.addView(empty);
    space(stack, 24);
    filterSettings(stack, empty, settingsQuery);
    restorePosition(scroll, "settings");
  }
}
