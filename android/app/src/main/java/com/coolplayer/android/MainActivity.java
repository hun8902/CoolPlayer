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
  LibraryFrame frame;
  GlassTabBar tabs;
  int dockSpace;
  String headerKeys = "";
  final PlayerSheet sheet = new PlayerSheet(this);
  final UndoBar undo = new UndoBar(this);
  final BackupPanel backup = new BackupPanel(this);
  final SongBrowser browser = new SongBrowser(this);
  final LibraryFinder finder = new LibraryFinder(this);
  final SongSelection selection = new SongSelection(this);
  final LinkedHashMap<String, PlaybackException> broken = new LinkedHashMap<>();
  /** Songs found by a line of their lyrics, with that line. */
  Map<String, String> lyricHits = Collections.emptyMap();
  /** The search these hits belong to. */
  private String lyricWords = "";
  ArtworkBackdrop backdrop;
  boolean renderedNow = false, renderedLyrics = false, renderedFullLyrics = false;
  String renderedTab = "";
  boolean darkTheme;
  /** The player wears the colours of the cover, and everything on it is white. */
  boolean immersive;
  /** A surface on the player: see-through over a cover, the card colour otherwise. */
  int glass;
  static final int COVER_CORNER = 14;
  private float artScale = 1;
  private Bitmap shownCover;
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

  /**
   * A phone on its side shows two or three rows of a list. There the brand row is left out on every tab, and the
   * page's own heading carries the way back and the keys, so the list gets the height and the tabs stay in place.
   */
  boolean lowLibrary;
  LinearLayout lowBack, lowKeys;

  interface HeaderKey { TextView key(String symbol, String label, Runnable action); }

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
  String playlistQuery = "";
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
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    if (library == null) pendingFile = () -> Incoming.open(this, intent);
    else if (LibraryStore.get(this).failure == null) Incoming.open(this, intent);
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
    if (request == AutoStart.PERMISSION) AutoStart.granted(this);
    if (request == CarBluetooth.PERMISSION && carScreenAwake != null) carScreenAwake.bluetooth.permissionResult();
    if (request == 306) studio.rehearsal.permission();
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
                backup.run(false);
                startUi(b);
                TagEditor.recover(this);
                if (b == null) Incoming.open(this, getIntent());
                if (pendingFile != null) {
                  pendingFile.run();
                  pendingFile = null;
                }
              });
        });
  }

  void startUi(Bundle b) {
    StorageCare.auto(this);
    LyricJob.reconcile(this, null);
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
      browser.restore(b.getString("browser"));
      query = b.getString("trackQuery", "");
      playlistQuery = b.getString("playlistQuery", "");
      settingsQuery = b.getString("settingsQuery", "");
      pages.restore(b);
    }
    showPhoneLyrics = b != null && b.getBoolean("lyrics");
    colors();
    render();
    if (b == null && !getSharedPreferences("settings", 0).getBoolean("spotlightGuideSeen", false)) {
      getSharedPreferences("settings", 0).edit().putBoolean("spotlightGuideSeen", true).apply();
      Tour.start(this);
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
                    Player own = PlayQueue.player();
                    MediaItem there = own == null ? null : own.getCurrentMediaItem();
                    asked = item != null && there != null && !item.mediaId.equals(there.mediaId) ? item.mediaId : "";
                    if (!visibleScreen) return;
                    if (now) render();
                    else {
                      updatePlayback();
                      if (adapter != null) adapter.notifyDataSetChanged();
                    }
                  }

                  @Override
                  public void onPlayerError(PlaybackException e) {
                    if (PlaybackTools.skips(getSharedPreferences("settings", 0), e) && player.hasNextMediaItem()
                        && player.getMediaItemCount() > broken.size()) return;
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
  }

  @Override
  protected void onStart() {
    super.onStart();
    handler.removeCallbacks(studio.linkTick);
    handler.postDelayed(studio.linkTick, 1500);
    visibleScreen = true;
    studio.rehearsal.resume();
    if (Build.VERSION.SDK_INT >= 28 && studio.vault != null) studio.vault.back();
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
    if (Build.VERSION.SDK_INT >= 28 && studio.vault != null) studio.vault.leave();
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
    out.putString("browser", browser.state());
    out.putBoolean("lyrics", showPhoneLyrics);
    out.putString("trackQuery", query);
    out.putString("playlistQuery", playlistQuery);
    out.putString("settingsQuery", settingsQuery);
    pages.save(out);
  }

  @Override
  public void onConfigurationChanged(Configuration c) {
    super.onConfigurationChanged(c);
    sheet.drop();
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
    sheet.stop();
    if (backdrop != null) backdrop.stop();
    if (Build.VERSION.SDK_INT >= 28 && studio.vault != null) studio.vault.lock();
    if (Build.VERSION.SDK_INT >= 34 && studio.usb != null) studio.usb.stop.set(true);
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
    else if (selection.active) selection.end();
    else if (!query.isEmpty()) { query = ""; render(); }
    else if (tab.equals("설정") && !settingsQuery.isEmpty()) { settingsQuery = ""; render(); }
    else if (tab.equals("목록") && playlistFilter.isEmpty() && !playlistQuery.isEmpty()) { playlistQuery = ""; render(); }
    else if (finder.back()) return;
    else if (!albumFilter.isEmpty() || !playlistFilter.isEmpty()) {
      albumFilter = "";
      playlistFilter = "";
      query = "";
      render();
    } else if (browser.inside()) browser.back();
    else finish();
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
    immersive = now && !studio.on("plain");
    if (now && (fullLyrics || compactLandscapePlayer() || immersive)) dark = true;
    darkTheme = dark;
    bg = Color.parseColor(dark ? "#15181E" : "#FAFBFD");
    card = Color.parseColor(dark ? "#232831" : "#EEF2F7");
    ink = Color.parseColor(dark ? "#F2F4F8" : "#202633");
    muted = Color.parseColor(dark ? "#A3ADBD" : "#59677D");
    accent = Color.parseColor(dark ? "#BDCAE9" : "#526FA7");
    if (dark && studio.on("black")) {
      bg = Color.BLACK;
      card = Color.rgb(23, 23, 24);
    }
    String custom = studio.get("accent");
    if (custom.matches("#[A-Fa-f0-9]{6}")) accent = Color.parseColor(custom);
    glass = card;
    if (immersive) {
      ink = accent = Color.WHITE;
      muted = 0xA6FFFFFF;
      glass = 0x26FFFFFF;
    }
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
        shape(immersive ? glass : darkTheme ? 0xff303139 : 0xffedf0f5, 24), shape(Color.WHITE, 24)));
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

  /** The way back and the page's title on one line, for a short, wide screen. */
  LinearLayout lowHeading(String title) {
    LinearLayout line = row();
    line.addView(lowBack);
    TextView name = text(tr(title), 24, ink);
    name.setTypeface(null, Typeface.BOLD);
    line.addView(name);
    return line;
  }

  /** A key of the page header drawn as its icon alone, for a heading row that has to hold many. */
  TextView headerKey(String symbol, String label, Runnable action) {
    TextView key = icon(symbol, label, action);
    setIcon(key, symbol, accent, 21);
    key.setTooltipText(tr(label));
    key.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(48)));
    return key;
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
    } else space(l, 12);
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
    v.setContentDescription(tr(description));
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

  static final List<String> TABS = Arrays.asList("곡", "앨범", "즐겨찾기", "목록", "설정");

  /** The same bar moves from screen to screen, which lets the selection glide on while pages change. */
  GlassTabBar navigation(boolean rail, GlassScene scene) {
    if (tabs == null || tabs.rail != rail)
      tabs = new GlassTabBar(this, rail, TABS.toArray(new String[0]),
          new String[] {"music", "album", "heart", "playlist", "settings"}, index -> {
            settingsQuery = playlistQuery = "";
            tab = TABS.get(index);
            albumFilter = "";
            playlistFilter = "";
            query = "";
            browser.trail.clear();
            selection.active = false;
            selection.ids.clear();
            render();
          });
    else if (tabs.getParent() != null) ((ViewGroup) tabs.getParent()).removeView(tabs);
    tabs.refresh(scene, Math.max(0, TABS.indexOf(tab)));
    return tabs;
  }

  /** Between screens on the same level; PlayerSheet opens and closes the player. */
  void transitionScreen(LinearLayout previous, String wasTab, boolean wasLyrics, boolean wasFull) {
    if (previous == null) return;
    final LinearLayout incoming = root;
    boolean change = fullLyrics != wasFull || !tab.equals(wasTab) || showPhoneLyrics != wasLyrics || tab.equals("설정");
    if (!android.animation.ValueAnimator.areAnimatorsEnabled() || !change) {
      screenHost.removeView(previous);
      return;
    }
    previous.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    previous.setEnabled(false);
    // Keep the controls responsive during the transition.

    ArrayList<android.animation.Animator> animations = new ArrayList<>();
    incoming.setAlpha(0);
    String axis = fullLyrics != wasFull ? "translationY" : "translationX";
    float distance = fullLyrics != wasFull ? dp(fullLyrics ? 52 : -52) : dp(16);
    animations.add(android.animation.ObjectAnimator.ofFloat(incoming, axis, distance, 0));
    animations.add(android.animation.ObjectAnimator.ofFloat(incoming, "alpha", 0, 1));
    animations.add(android.animation.ObjectAnimator.ofFloat(previous, "alpha", 1, 0));
    android.animation.AnimatorSet animation = new android.animation.AnimatorSet();
    screenTransition = animation;
    animation.playTogether(animations);
    animation.setDuration(280);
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
      sheet.drop();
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
    if (now && !sheet.grounded()) {
      // Restored or resized with the player open: draw the library it will return to first.
      boolean restored = root == null;
      now = false;
      render();
      now = true;
      if (restored) sheet.skip();
    }
    scheduleTicker();
    // The library stays in view while the player opens, so its covers may still arrive.
    if (!now || renderedNow) covers.clearRequests();
    if (carScreenAwake != null) carScreenAwake.setLyricsVisible(now && fullLyrics);
    if (destroyed) return;
    colors();
    LinearLayout previous = root;
    LibraryFrame leaving = frame;
    frame = null;
    // Between library pages only the page itself moves; header, player and tabs hold still.
    boolean sameFrame = leaving != null && !now && !pages.active();
    ArtworkBackdrop previousBackdrop = backdrop;
    boolean wasNow = renderedNow, wasLyrics = renderedLyrics, wasFull = renderedFullLyrics;
    String wasTab = renderedTab;
    if (screenTransition != null) {
      screenTransition.cancel();
      screenTransition = null;
    }
    ImageView previousArt = nowArt;
    if (backdrop != null) {
      if (now || !wasNow) backdrop.stop();
      backdrop = null;
    }
    if (now) {
      SwipeDismissLayout playerRoot = new SwipeDismissLayout(this);
      playerRoot.setOrientation(LinearLayout.VERTICAL);
      root = playerRoot;
    } else root = column();
    if (previous != null) root.setPadding(previous.getPaddingLeft(), previous.getPaddingTop(), previous.getPaddingRight(), previous.getPaddingBottom());
    else root.setPadding(dp(20), dp(32), dp(20), dp(20));
    root.setBackgroundColor(bg);
    if (now) {
      backdrop = new ArtworkBackdrop(bg, wasNow ? previousBackdrop : null);
      backdrop.artworkEnabled = immersive;
      Bitmap thumbnail = wasNow ? null : sheet.thumbnail();
      if (thumbnail != null) backdrop.seed(thumbnail);
      root.setBackground(backdrop);
    }
    if (screenHost == null) {
      screenHost =
          new FrameLayout(this) {
            @Override
            public boolean onInterceptTouchEvent(MotionEvent event) {
              // While the player opens, the library beside it no longer answers.
              return now && sheet.moving() && event.getActionMasked() == MotionEvent.ACTION_DOWN
                  && event.getY() < root.getTranslationY();
            }
          };
      setContentView(screenHost);
    }
    // Detaching the old screen would reset its lists just as they start to move.
    for (int i = screenHost.getChildCount() - 1; i >= 0; i--)
      if (screenHost.getChildAt(i) != previous && !sheet.keeps(screenHost.getChildAt(i))) screenHost.removeViewAt(i);
    boolean closing = wasNow && !now;
    if (previous != null && !closing) {
      previous.animate().cancel();
      previous.setTranslationY(0);
      previous.setTranslationX(0);
      previous.setScaleX(1);
      previous.setScaleY(1);
      previous.setAlpha(1);
      if (previous.getParent() == null && !sameFrame)
        screenHost.addView(previous, new FrameLayout.LayoutParams(-1, -1));
    }
    if (closing && previous.getParent() == null)
      screenHost.addView(previous, new FrameLayout.LayoutParams(-1, -1));
    screenHost.addView(root, screenHost.indexOfChild(closing ? previous : sheet.landing()),
        new FrameLayout.LayoutParams(-1, -1));
    renderedNow = now;
    renderedFullLyrics = fullLyrics;
    renderedTab = tab;
    renderedLyrics = showPhoneLyrics;
    LinearLayout target = root;
    if (!sameFrame && now == wasNow) root.post(() -> {
      if (root == target && !destroyed) transitionScreen(previous, wasTab, wasLyrics, wasFull);
    });
    // One inset path for all supported versions, including landscape cutouts and IME.
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
        screenHost,
        (v, insets) -> {
          androidx.core.graphics.Insets safe = insets.getInsets(
              androidx.core.view.WindowInsetsCompat.Type.systemBars()
                  | androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                  | androidx.core.view.WindowInsetsCompat.Type.ime());
          int left = safe.left + dp(expanded() ? 24 : 16), right = safe.right + dp(expanded() ? 24 : 16),
              bottom = safe.bottom + dp(12);
          root.setPadding(left, safe.top + dp(8), right, frame == null ? bottom : 0);
          if (frame != null) frame.inset(left, right, bottom);
          return androidx.core.view.WindowInsetsCompat.CONSUMED;
        });
    androidx.core.view.ViewCompat.requestApplyInsets(screenHost);
    mini = null;
    miniArt = null;
    timeline = null;
    nowTitle = null;
    nowArt = null;
    lyricsPanel = null;
    if (now || pages.active()) {
      if (now) renderNow();
      else pages.render();
      if (root == target) sheet.arrange(previous, wasNow, previousArt, previousBackdrop);
      return;
    }
    LinearLayout header = row();
    if (!playlistFilter.isEmpty() && !library.playlists.containsKey(playlistFilter)) playlistFilter = "";
    lowLibrary = compactLandscapePlayer();
    lowBack = row();
    lowKeys = row();
    LinearLayout backs = lowLibrary ? lowBack : header;
    boolean inList = tab.equals("목록") && !playlistFilter.isEmpty();
    if (inList) backs.addView(pages.link("left", "재생목록", this::navigateBack));
    boolean inAlbum = !albumFilter.isEmpty(), inGroup = browser.inside();
    if (inAlbum) backs.addView(pages.link("left", tab.equals("앨범") ? "앨범" : "뒤로", this::navigateBack));
    if (inGroup) backs.addView(pages.link("left", browser.trail.size() > 1 ? SongBrowser.name(browser.trail.get(browser.trail.size() - 2))
        : SongBrowser.KINDS[browser.kind], this::navigateBack));
    if (!inList && !inAlbum && !inGroup) {
      ImageView brand = new ImageView(this);
      brand.setImageResource(R.drawable.brand);
      brand.setContentDescription("Cool Player");
      header.addView(brand, new LinearLayout.LayoutParams(dp(36), dp(36)));
    }
    boolean importingHere = tab.equals("곡") && !inAlbum && !inGroup || tab.equals("앨범") && albumFilter.isEmpty();
    TextView name = text(inList || inAlbum || inGroup ? "" : "Cool Player", 19, ink);
    name.setTypeface(null, Typeface.BOLD);
    name.setSingleLine();
    name.setAutoSizeTextTypeUniformWithConfiguration(12, 19, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    header.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
    LibraryActions actions = new LibraryActions(name);
    LinearLayout strip = lowLibrary ? lowKeys : actions;
    HeaderKey make = lowLibrary ? this::headerKey : pages::link;
    if (!inAlbum && !inList && !inGroup && !tab.equals("설정")) strip.addView(make.key("lyrics", "가사 관리", lyricTools::home));
    strip.addView(make.key("tools", "도구 모음", studio::home));
    if (inAlbum) strip.addView(make.key("remove", "앨범 제거", () -> cleanup.album(albumFilter)));
    if (inList) strip.addView(make.key("add", "곡 추가", this::playlistAddMenu));
    else if (importingHere) {
      TextView add = make.key("add", "가져오기", this::importMenu);
      add.setTag("guide-add");
      strip.addView(add);
    }
    header.addView(actions, new LinearLayout.LayoutParams(-2, -2));
    if (!lowLibrary) root.addView(header);
    if (!tab.equals("설정")) lyricTools.banner(root);
    space(root, lowLibrary ? 0 : 10);
    root.setClipChildren(false);
    root.setClipToPadding(false);
    body = column();
    frame = new LibraryFrame(this, body);
    root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
    if (tab.equals("설정")) renderSettings();
    else if (tab.equals("목록") && playlistFilter.isEmpty()) renderPlaylists();
    else renderLibrary();
    buildMini();
    root.removeView(mini);
    mini.setPadding(dp(12), dp(6), dp(8), dp(6));
    LiquidGlass.floating(this, mini, 32, frame.scene);
    frame.dock.addView(mini);
    frame.tabs(navigation(expanded(), frame.scene));
    if (selection.active) {
      // The actions take the place of player and tabs until the choice is made.
      mini.setVisibility(View.GONE);
      if (!tabs.rail) tabs.setVisibility(View.GONE);
      frame.dock.addView(selection.bar(), 0);
    } else tabs.setVisibility(View.VISIBLE);
    frame.reserve(dockSpace);
    frame.inset(root.getPaddingLeft(), root.getPaddingRight(), dp(12));
    String keys = tab.equals("설정") + " " + importingHere + inAlbum + inList + inGroup;
    if (sameFrame) {
      int step = Integer.signum(TABS.indexOf(tab) - TABS.indexOf(wasTab));
      if (getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) step = -step;
      if (step == 0 && tab.equals("설정")) frame.scene.dissolve(leaving.scene);
      else frame.scene.follow(leaving.scene, step, tabs.rail);
      if (previous != null) screenHost.removeView(previous);
      if (!keys.equals(headerKeys) && android.animation.ValueAnimator.areAnimatorsEnabled()) {
        actions.setAlpha(0);
        actions.animate().alpha(1).setDuration(220);
      }
    }
    headerKeys = keys;
    updatePlayback();
    sheet.arrange(previous, wasNow, previousArt, previousBackdrop);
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
    boolean home = browser.active() || tab.equals("앨범") && albumFilter.isEmpty();
    AbsListView groups = selection.active ? null
        : home && tab.equals("앨범") ? albumGrid() : browser.listing() ? browser.groupList() : null;
    int groupCount = groups == null ? 0 : groups.getAdapter().getCount();
    if (selection.active) selection.header(body);
    String name =
        !albumFilter.isEmpty()
            ? SongOrder.shown(this, albumFilter)
            : !playlistFilter.isEmpty() ? playlistFilter : browser.inside() ? browser.title() : tab.equals("곡") ? "나의 음악" : tab;
    LinearLayout headingRow = row();
    // On a short, wide screen the title and the count share a line; a long title gives way, the count does not.
    LinearLayout names = column(), titles = names;
    if (lowLibrary) {
      TableLayout table = new TableLayout(this);
      table.setColumnShrinkable(0, true);
      table.addView(titles = new TableRow(this));
      names = table;
      headingRow.addView(lowBack);
    }
    headingRow.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    if (lowLibrary) headingRow.addView(lowKeys);
    TextView pageTitle = text(tr(name), 24, ink);
    pageTitle.setTypeface(null, Typeface.BOLD);
    pageTitle.setMaxLines(1);
    pageTitle.setEllipsize(TextUtils.TruncateAt.END);
    titles.addView(pageTitle);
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
    TextView mixAll = icon("shuffle", "섞어서 재생", () -> queuePanel.shuffle(new ArrayList<>(visible)));
    setIcon(mixAll, "shuffle", accent, 21);
    if (selection.active) {
      // The heading above already says how many are chosen.
    } else if (home && !browser.inside()) {
      TextView manage = pages.link("folder", "보관함 정리", cleanup::menu);
      LinearLayout buttons = row();
      buttons.addView(manage);
      buttons.addView(new Space(this), new LinearLayout.LayoutParams(dp(6), 1));
      buttons.addView(mixAll, new LinearLayout.LayoutParams(dp(44), dp(48)));
      buttons.addView(playAll);
      // Use a second line when translated actions and the heading cannot fit side by side.
      int available = getResources().getDisplayMetrics().widthPixels - dp(expanded() ? 160 : 32);
      float required = pageTitle.getPaint().measureText(pageTitle.getText().toString())
          + manage.getPaint().measureText(manage.getText().toString())
          + playAll.getPaint().measureText(tr("검색 결과 재생")) + dp(149);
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
      headingRow.addView(mixAll, new LinearLayout.LayoutParams(dp(44), dp(48)));
      headingRow.addView(playAll);
      body.addView(headingRow);
    }
    LinearLayout line = null;
    if (browser.active() && !browser.inside() && !selection.active) {
      if (lowLibrary) {
        // The kinds and the search field share one line.
        line = row();
        browser.segments(line);
        line.getChildAt(0).setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        line.addView(new Space(this), new LinearLayout.LayoutParams(dp(10), 1));
      } else {
        space(body, 8);
        browser.segments(body);
      }
    }
    TextView count = text("", 13, muted);
    if (lowLibrary) count.setPadding(dp(10), 0, 0, 0);
    else count.setPadding(0, dp(3), 0, 0);
    titles.addView(count);
    space(body, lowLibrary ? 4 : 10);
    LinearLayout search = row();
    LinearLayout field = column();
    EditText input = pages.search(field, home && !browser.inside() ? "곡, 가수, 앨범, 가사 검색"
        : !playlistFilter.isEmpty() ? "이 재생목록에서 검색" : "이 안에서 검색",
        query, value -> query = value);
    search.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
    Space searchGap = new Space(this);
    search.addView(searchGap, new LinearLayout.LayoutParams(dp(8), 1));
    int sort = sorting();
    TextView order = pages.link(playlistFilter.isEmpty() ? "sort" : "edit",
        playlistFilter.isEmpty() ? SongOrder.NAMES[sort] : "목록 편집", () -> {
          if (!playlistFilter.isEmpty()) { studio.manage(playlistFilter); return; }
          sortMenu();
        });
    order.setMaxWidth(dp(114));
    if (playlistFilter.isEmpty()) order.setContentDescription(tr("정렬") + " · " + tr(SongOrder.NAMES[sort]));
    search.addView(order);
    if (line != null) {
      line.addView(search, new LinearLayout.LayoutParams(0, -2, 1.3f));
      body.addView(line);
    } else body.addView(search);
    space(body, lowLibrary ? 4 : 8);
    list = new ListView(this);
    list.setDivider(null);
    list.setClipToPadding(false);
    adapter = new TrackAdapter();
    View above = selection.active ? null : browser.header();
    if (above != null && groups == null) list.addHeaderView(above, null, false);
    LinearLayout places = column();
    if (home && !browser.inside() && !selection.active) list.addHeaderView(places, null, false);
    list.setAdapter(adapter);
    SongStack stack = new SongStack(this, list);
    body.addView(stack, new LinearLayout.LayoutParams(-1, 0, 1));
    SongStack shelf = groups instanceof ListView ? new SongStack(this, (ListView) groups) : null;
    View front = shelf == null ? groups : shelf;
    if (front != null) body.addView(front, new LinearLayout.LayoutParams(-1, 0, 1));
    if (shelf != null && browser.kind != SongBrowser.FOLDERS) shelf.index(() -> browser.shown);
    if (playlistFilter.isEmpty() && (sort == SongOrder.TITLE || sort == SongOrder.ARTIST || sort == SongOrder.ALBUM))
      stack.index(() -> {
        List<String> names2 = new ArrayList<>(visible.size());
        for (Library.Track t : visible) names2.add(sort == SongOrder.TITLE ? t.title : sort == SongOrder.ARTIST ? t.artist : t.albumLabel());
        return names2;
      });
    TextView empty = text("", 15, muted);
    empty.setGravity(Gravity.CENTER);
    LinearLayout noSongs = column();
    noSongs.setGravity(Gravity.CENTER);
    empty.setPadding(dp(8), dp(12), dp(8), dp(12));
    LinearLayout instead = column();
    noSongs.addView(instead, new LinearLayout.LayoutParams(-1, -2));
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
    stack.empty(noSongs);
    Runnable describe = () -> {
      String action = !query.isEmpty() ? "검색어 지우기" : !playlistFilter.isEmpty() ? "곡 추가"
          : tab.equals("즐겨찾기") ? "나의 음악" : "가져오기";
      next.setText(tr(action));
      next.setCompoundDrawablesRelativeWithIntrinsicBounds(new PlayerGlyph(!query.isEmpty() ? "close"
          : action.equals("나의 음악") ? "music" : "add", accent, dp(20)), null, null, null);
      playAll.setVisibility(visible.isEmpty() ? View.GONE : View.VISIBLE);
      mixAll.setVisibility(visible.size() < 2 ? View.GONE : View.VISIBLE);
      boolean grouped = front != null && query.isEmpty() && groupCount > 0;
      if (front != null) front.setVisibility(grouped ? View.VISIBLE : View.GONE);
      stack.setVisibility(grouped ? View.GONE : View.VISIBLE);
      order.setVisibility(grouped ? View.GONE : View.VISIBLE);
      // A list without songs is hidden together with what stands above them.
      places.removeAllViews();
      instead.removeAllViews();
      boolean other = finder.places(visible.isEmpty() ? instead : places);
      search.setVisibility(visible.isEmpty() && query.isEmpty() && playlistFilter.isEmpty() && !grouped
          ? View.GONE : View.VISIBLE);
      playAll.setText(tr(query.isEmpty() ? "전체 재생" : "검색 결과 재생"));
      count.setText((query.isEmpty() ? "" : tr("검색 결과") + " · ")
          + (grouped ? String.format(Locale.getDefault(), tr(tab.equals("앨범") ? "%d개의 앨범" : browser.kind == SongBrowser.ARTISTS ? "가수 %d명"
              : browser.kind == SongBrowser.GENRES ? "장르 %d개" : "폴더 %d개"), groupCount)
              : String.format(Locale.getDefault(), tr("%d곡"), visible.size())));
      empty.setText(tr(other && visible.isEmpty() ? "이 이름의 곡은 없습니다. 위에서 골라 보세요."
          : !query.isEmpty() ? "검색 결과가 없습니다. 다른 검색어를 입력하세요."
          : !playlistFilter.isEmpty() ? "아직 추가한 곡이 없습니다."
          : tab.equals("즐겨찾기") ? "재생 화면에서 하트를 누르면 여기에 표시됩니다."
          : tab.equals("앨범") ? "음악 폴더를 추가하면 앨범이 여기에 모입니다."
          : "아직 음악이 없습니다."));
    };
    input.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

          public void onTextChanged(CharSequence s, int st, int b, int c) {
            lyricHits = Collections.emptyMap();
            filter();
            list.setSelection(0);
            describe.run();
            searchLyricLines(describe);
          }

          public void afterTextChanged(Editable e) {}
        });
    filter();
    describe.run();
    if (selection.active) selection.refresh();
    else if (!query.isEmpty() && lyricHits.isEmpty()) searchLyricLines(describe);
    if (front != null && query.isEmpty() && groupCount > 0)
      restorePosition(groups, tab.equals("앨범") ? "albums" : "groups:" + browser.state());
    else restorePosition(list, "tracks:" + tab + ":" + albumFilter + ":" + playlistFilter + ":" + browser.state());
  }

  /** Albums keep their track order unless another order was chosen for albums. */
  private String sortKey() { return albumFilter.isEmpty() ? "sort" : "albumSort"; }

  int sorting() {
    int sort = getSharedPreferences("settings", 0).getInt(sortKey(), albumFilter.isEmpty() ? SongOrder.TITLE : SongOrder.NUMBER);
    return Math.max(0, Math.min(SongOrder.NAMES.length - 1, sort));
  }

  void sortMenu() {
    SharedPreferences prefs = getSharedPreferences("settings", 0);
    int now = sorting();
    Panel panel = new Panel(this, albumFilter.isEmpty() ? "정렬" : "앨범 안에서 정렬");
    java.util.function.IntConsumer apply = order -> {
      prefs.edit().putInt(sortKey(), order).putBoolean(sortKey() + "Down", false).apply();
      scrolling = null;
      anchors.remove(scrollKey);
      render();
    };
    panel.choice("기준", SongOrder.NAMES, now, order -> {
      panel.dismiss();
      apply.accept(order);
      sortMenu();
    });
    panel.choice("방향", SongOrder.ways(now), prefs.getBoolean(sortKey() + "Down", false) ? 1 : 0, way -> {
      prefs.edit().putBoolean(sortKey() + "Down", way == 1).apply();
      scrolling = null;
      anchors.remove(scrollKey);
      render();
    });
    panel.show();
  }

  private int lyricSearch;

  /** Typing a line of a song finds it too; that takes longer, so it follows the names. */
  private void searchLyricLines(Runnable describe) {
    int token = ++lyricSearch;
    String words = query, term = Studio.compact(words);
    if (term.length() < 2) return;
    TrackAdapter rows = adapter;
    java.util.function.Predicate<Library.Track> named = Studio.named(words);
    handler.postDelayed(() -> {
      if (token != lyricSearch || destroyed) return;
      List<Library.Track> songs = library.page(0, library.tracks.size());
      searchIo.execute(() -> {
        Map<String, String> hits = new HashMap<>();
        for (Library.Track t : songs) {
          if (token != lyricSearch) return;
          if (named.test(t)) continue;
          String found = SongFinder.line(t, term);
          if (found != null) hits.put(t.id, found);
        }
        runOnUiThread(() -> {
          if (token != lyricSearch || destroyed || adapter != rows || !words.equals(query) || hits.isEmpty()) return;
          lyricHits = hits;
          lyricWords = words;
          filter();
          describe.run();
        });
      });
    }, 260);
  }

  void skipped(String id, PlaybackException error) {
    if (destroyed || library.find(id) == null) return;
    broken.put(id, error);
    if (!visibleScreen) return;
    undo.show(broken.size() == 1 ? String.format(tr("‘%s’ 재생할 수 없어 다음 곡으로 넘어갔습니다"), library.find(id).title)
        : String.format(tr("%d곡을 재생할 수 없어 건너뛰었습니다"), broken.size()), "자세히", () -> {
          TrackDetails.skipped(this, new LinkedHashMap<>(broken));
          broken.clear();
        });
  }

  void filter() {
    visible.clear();
    if (!lyricWords.equals(query)) lyricHits = Collections.emptyMap();
    String q = Studio.compact(query);
    java.util.function.Predicate<Library.Track> named = Studio.named(query);
    boolean ordered = !playlistFilter.isEmpty();
    library.shelve();
    for (Library.Track t : ordered ? library.playlist(playlistFilter) : library.tracks) {
      if (tab.equals("즐겨찾기") && !t.favorite) continue;
      if (!albumFilter.isEmpty() && !t.albumLabel().equals(albumFilter)) continue;
      if (!browser.matches(t)) continue;
      if (!q.isEmpty() && !named.test(t) && !lyricHits.containsKey(t.id)) continue;
      visible.add(t);
    }
    if (ordered) {
      adapter.notifyDataSetChanged();
      return;
    }
    SongOrder.sort(visible, sorting(), getSharedPreferences("settings", 0).getBoolean(sortKey() + "Down", false));
    if (!q.isEmpty() && !lyricHits.isEmpty())
      visible.sort(Comparator.comparingInt(t -> named.test(t) ? 0 : 1));
    adapter.notifyDataSetChanged();
  }

  void artwork(ImageView image, Library.Track t) {
    boolean large = image == nowArt, none = t == null || t.art.isEmpty();
    // The large cover keeps the last picture until the next one is read, and then turns into it.
    Bitmap before = large && !none ? shownCover : null;
    if (before != null) image.setImageBitmap(before);
    else image.setImageResource(R.drawable.brand);
    image.setTag(t == null ? "" : t.art);
    if (large && none) shownCover = null;
    if (none) return;
    String path = t.art;
    java.lang.ref.WeakReference<ImageView> target = new java.lang.ref.WeakReference<>(image);
    covers.request(
        path,
        large ? 900 : Math.max(192, dp(96)),
        b -> {
          ImageView view = target.get();
          if (destroyed || view == null || !path.equals(view.getTag())) return;
          if (!large) {
            view.setImageBitmap(b);
            return;
          }
          shownCover = b;
          if (before == null || before == b || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
            view.setImageBitmap(b);
            return;
          }
          android.graphics.drawable.TransitionDrawable turn = new android.graphics.drawable.TransitionDrawable(
              new android.graphics.drawable.Drawable[] {
                new android.graphics.drawable.BitmapDrawable(getResources(), before),
                new android.graphics.drawable.BitmapDrawable(getResources(), b)});
          turn.setCrossFadeEnabled(true);
          view.setImageDrawable(turn);
          turn.startTransition(380);
          view.postDelayed(() -> {
            if (path.equals(view.getTag()) && view.getDrawable() == turn) view.setImageBitmap(b);
          }, 420);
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
            if (selection.active) { selection.toggle(t); return; }
            ArrayList<Library.Track> queue = new ArrayList<>(visible);
            int index = pos < queue.size() && queue.get(pos) == t ? pos : queue.indexOf(t);
            if (index >= 0) play(queue, index);
          });
      row.setOnLongClickListener(
          v -> {
            if (selection.active) selection.toggle(t);
            else selection.begin(t);
            return true;
          });
      boolean chosen = selection.active && selection.has(t);
      boolean selected = current() != null && current().id.equals(t.id);
      row.setBackground(
          new android.graphics.drawable.RippleDrawable(
              android.content.res.ColorStateList.valueOf(0x337D98C4),
              shape(chosen || selected && !selection.active ? card : Color.TRANSPARENT, 16),
              null));
      ImageView art = new ImageView(MainActivity.this);
      art.setScaleType(ImageView.ScaleType.CENTER_CROP);
      art.setBackground(shape(card, 10));
      art.setClipToOutline(true);
      artwork(art, t);
      row.addView(art, new LinearLayout.LayoutParams(dp(52), dp(52)));
      LinearLayout labels = column();
      labels.setPadding(dp(12), 0, dp(4), 0);
      TextView title = text((t.missing ? tr("[연결 끊김]") + " " : "") + t.title, 15, selected ? accent : ink);
      title.setMaxLines(1);
      title.setEllipsize(TextUtils.TruncateAt.END);
      labels.addView(title);
      String line = query.isEmpty() ? null : lyricHits.get(t.id);
      TextView detail =
          text(
              line != null && !line.isEmpty() ? tr("가사") + " · " + line : (t.clip()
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
      if (!albumFilter.isEmpty() && SongOrder.number(t) != Integer.MAX_VALUE && !selection.active) {
        TextView number = text(Integer.toString(SongOrder.number(t)), 13, muted);
        number.setGravity(Gravity.CENTER);
        row.addView(number, 0, new LinearLayout.LayoutParams(dp(28), -2));
      }
      row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
      if (selection.active) {
        TextView mark = text(chosen ? "✓" : "", 15, bg);
        mark.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable ring = shape(chosen ? accent : Color.TRANSPARENT, 13);
        ring.setStroke(dp(2), chosen ? accent : muted);
        mark.setBackground(ring);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(dp(26), dp(26));
        at.setMargins(dp(10), 0, dp(12), 0);
        row.addView(mark, at);
        row.setSelected(chosen);
        return row;
      }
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
      more.setContentDescription(t.title + " " + tr("메뉴"));
      row.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
      return new SwipeRow(MainActivity.this, row, () -> queuePanel.next(Collections.singletonList(t)),
          () -> queuePanel.append(Collections.singletonList(t)));
    }
  }

  private GridView albumGrid() {
    TreeMap<String, List<Library.Track>> albums = library.albums();
    GridView grid = new GridView(this);
    grid.setNumColumns(expanded() ? Math.max(2, Math.min(4,
        (getResources().getConfiguration().screenWidthDp - 140) / 170)) : 2);
    ArrayList<String> shown = new ArrayList<>(albums.keySet());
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
        TextView label = text(SongOrder.shown(MainActivity.this, album), 14, ink);
        label.setPadding(0, dp(10), 0, 0);
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout caption = row();
        LinearLayout titles = column();
        titles.addView(label);
        TextView subtitle = text(String.format(tr("%d곡"), albums.get(album).size()), 12, muted);
        subtitle.setPadding(0, dp(4), 0, 0);
        titles.addView(subtitle);
        caption.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        caption.addView(icon("more", SongOrder.shown(MainActivity.this, album) + " · " + tr("앨범 관리"), () ->
            new SheetDialog.Builder(MainActivity.this).setTitle(SongOrder.shown(MainActivity.this, album))
                .setItems(new String[]{"앨범 전체 재생", "앨범 섞어서 재생", "다음에 재생", "대기열에 추가", "재생목록에 추가", "보관함에서 앨범 제거"},
                    (d,w) -> {
                      List<Library.Track> songs = new ArrayList<>(albums.get(album));
                      if (w == 0) play(songs, 0);
                      else if (w == 1) queuePanel.shuffle(songs);
                      else if (w == 2) queuePanel.next(songs);
                      else if (w == 3) queuePanel.append(songs);
                      else if (w == 4) addPlaylist(songs);
                      else cleanup.album(album);
                    })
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
    return grid;
  }

  void renderPlaylists() {
    if (lowLibrary) {
      LinearLayout line = lowHeading("재생목록");
      line.addView(new Space(this), new LinearLayout.LayoutParams(0, 1, 1));
      line.addView(lowKeys);
      body.addView(line);
      space(body, 4);
    } else heading(body, "재생목록", "");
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
    pages.quick(quick, "wave", "음악 추천", () -> new Discovery(studio).show());
    pages.quick(quick, "history", "청취 통계", () -> new StatsPage(studio).show());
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
    LinearLayout smart = column();
    items.addView(smart);
    Runnable drawSmart = new Runnable() {
      public void run() {
        smart.removeAllViews();
        Discovery d = new Discovery(studio);
        List<String> names = d.names();
        if (!playlistQuery.isEmpty() || names.isEmpty()) return;
        TextView head = text("저절로 채워지는 목록", 13, muted);
        head.setPadding(dp(12), dp(4), 0, dp(4));
        smart.addView(head);
        for (String name : names)
          smart.addView(new SheetRow(MainActivity.this, "wave", name, String.format(tr("%d곡"), d.tracks(name).size()) + " · " + d.describe(name),
              () -> d.open(name)).key("edit", name + " " + tr("조건 바꾸기"), () -> d.edit(name, this))
              .key("trash", name + " " + tr("삭제"), () -> d.remove(name, null, this)).view);
        TextView own = text("내가 만든 목록", 13, muted);
        own.setPadding(dp(12), dp(18), 0, dp(4));
        smart.addView(own);
      }
    };
    drawSmart.run();
    new Discovery(studio).refresh(() -> { if (smart.isAttachedToWindow()) drawSmart.run(); });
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
      TextView count = text(String.format(tr("%d곡"), tracks.size()), 12, muted);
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
                        "재생목록 열기", "재생목록 편집", "빠진 가사 찾기", "목록 파일로 내보내기 (M3U)",
                        "곡을 파일로 변환해 저장", "재생목록만 삭제", "음악 파일도 함께 삭제"
                      },
                      (dialog, which) -> {
                        if (which == 0) {
                          playlistFilter = name;
                          query = "";
                          render();
                          return;
                        }
                        if (which == 1) { studio.manage(name); return; }
                        if (which == 4) { media.export(library.playlist(name)); return; }
                        if (which == 6) {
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
                        LibraryUndo.run(this, String.format(tr("‘%s’ 재생목록을 삭제했습니다"), name), () -> library.playlists.remove(name));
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
    // The first child holds the lists that fill themselves.
    items.getChildAt(0).setVisibility(term.isEmpty() ? View.VISIBLE : View.GONE);
    for (int i = 1; i + 1 < items.getChildCount(); i += 2) {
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
    mini.setTag("guide-mini");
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

  /** A song asked for from this screen that the service has yet to start. */
  private String asked = "";
  /** The song the open player was drawn for. */
  private String drawnId = "";

  Library.Track current() {
    // The service's own player knows of a change before the news reaches this screen;
    // a change asked for from this screen is known here first.
    Player own = PlayQueue.player();
    Player p = player == null || own == null ? player : own;
    if (p == null || p.getCurrentMediaItem() == null) return null;
    String id = p.getCurrentMediaItem().mediaId;
    if (!asked.isEmpty() && p == own) {
      MediaItem here = player.getCurrentMediaItem();
      if (asked.equals(id) || here == null || !asked.equals(here.mediaId)) asked = "";
      else id = asked;
    }
    return library.find(id);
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
      queuePanel.next(Collections.singletonList(t));
    });
    menu.add("대기열에 추가", () -> {
      queuePanel.append(Collections.singletonList(t));
    });
    if (!now) menu.add("재생목록에 추가", () -> addPlaylist(t));
    menu.section("현재 곡");
    if (PlaybackContinuity.eligible(this, t))
      menu.add("처음부터 재생", () -> {
        PlaybackContinuity.save(this, t.id, 0, true);
        studio.jump(t, 0);
      });
    if (!now) menu.add("가사 관리", () -> lyricTools.track(t));
    if (!now) menu.add("곡 정보", () -> TrackDetails.show(this, t));
    if (!now) menu.item("music", "이 가수의 곡 모두 보기", () -> browser.open(SongBrowser.ARTISTS, SongBrowser.artist(t)));
    if (!now && albumFilter.isEmpty()) menu.item("album", "앨범 열기", () -> openAlbum(t));
    if (now) menu.section("곡 편집");
    else menu.optional("곡 편집");
    menu.add("앨범아트 변경", () -> artworkMenu(t));
    menu.item("tools", "이 곡으로 할 수 있는 일", () -> SongTools.show(studio, t));
    menu.add(t.video ? "동영상 재생 및 편집" : "음원 편집",
        () -> media.menu(t));
    if (t.clip()) menu.add("구간 시작과 끝 바꾸기", () -> TrackDetails.edit(this, t));
    menu.section("곡 관리");
    if (!listName.isEmpty()) menu.add("이 재생목록에서 제거", () -> {
      List<String> ids = library.playlists.get(listName);
      if (ids == null) return;
      for (int i = 0, found = 0; i < ids.size(); i++)
        if (ids.get(i).equals(t.id) && found++ == selectedOccurrence) {
          int place = i;
          LibraryUndo.run(this, String.format(tr("‘%s’ 목록에서 뺐습니다"), t.title), () -> library.playlists.get(listName).remove(place));
          return;
        }
    });
    if (!now) menu.add("여러 곡 선택", () -> selection.begin(t));
    menu.item("export", "음악 파일 공유", () -> ShareFiles.songs(this, Collections.singletonList(t)));
    menu.add("파일 관리", () -> {
      Actions files = new Actions();
      files.add("파일 다시 연결", () -> organizer.relink(t));
      files.add("보관함에서 제거", () -> confirmRemove(t));
      if (!t.clip()) files.add("원본 파일 삭제", () -> confirmDeleteFile(t));
      files.show(t.title);
    });
    menu.grid(t.title);
  }

  void openAlbum(Library.Track t) {
    library.shelve();
    now = fullLyrics = pages.inTools = pages.inLyrics = false;
    tab = "앨범";
    query = playlistFilter = "";
    albumFilter = t.albumLabel();
    render();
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
      String[] glyphs = new String[labels.length];
      for (int i = 0; i < labels.length; i++) glyphs[i] = icons.get(labels[i]);
      studio.menu(title, labels, Arrays.asList(glyphs).contains("list") ? null : glyphs, index -> entries.get(labels[index]).run());
    }
  }

  void confirmRemove(Library.Track t) {
    LibraryUndo.remove(this, Collections.singletonList(t));
  }

  interface TextAction {
    void run(String value);
  }

  void prompt(String title, String initial, TextAction action) {
    EditText input = new EditText(this);
    input.setText(initial);
    input.setHint(title.contains("재생목록") ? tr("예: 출근길 음악") : "");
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

  void addPlaylist(Library.Track t) { addPlaylist(Collections.singletonList(t)); }

  void addPlaylist(List<Library.Track> songs) {
    ArrayList<String> names = new ArrayList<>(library.playlists.keySet());
    names.add(0, "새 재생목록");
    String[] glyphs = new String[names.size()];
    Arrays.fill(glyphs, "playlist");
    glyphs[0] = "add";
    studio.menu(tr("재생목록에 추가") + " · " + (songs.size() == 1 ? songs.get(0).title : String.format(tr("%d곡"), songs.size())), names.toArray(new String[0]), glyphs, index -> {
      if (index == 0) {
        prompt("새 재생목록 이름", "", value -> {
          String name = value.trim();
          if (name.isEmpty() || library.playlists.containsKey(name)) {
            toast(name.isEmpty() ? "이름을 입력하세요" : "같은 이름의 재생목록이 있습니다");
            return;
          }
          library.playlists.put(name, new ArrayList<>());
          appendTracks(name, songs);
        });
      } else appendTracks(names.get(index), songs);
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
    if (!now && tab.equals("목록")) { query = ""; render(); }
    int added = ids.size() - original;
    undo.show(name + " · " + String.format(tr("%d곡 추가"), added), () -> {
      ArrayList<String> list = library.playlists.get(name);
      if (list == null || list.size() < original + added) return;
      list.subList(original, original + added).clear();
      library.save();
      render();
    });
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
    menu.item("music", "파일에서 추가", () -> pickMusic(0, name));
    menu.item("folder", "폴더에서 추가", () -> pickMusic(folderKind(), name));
    menu.show(name + " · " + tr("곡 추가"));
  }

  void leavePlayerPane() {
    if (fullLyrics) fullLyrics = false;
    else if (!expanded() && showPhoneLyrics) showPhoneLyrics = false;
    else now = false;
    render();
  }

  /** Pulling the card down leaves the player altogether; back and the header go one step at a time. */
  void closePlayer() {
    fullLyrics = now = false;
    if (!expanded()) showPhoneLyrics = false;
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
    space(root, compactLandscapePlayer() ? 2 : 16);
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
    drawnId = t == null ? "" : t.id;
    if (t != null && !t.video) media.video = false;
    if (backdrop != null && backdrop.artworkEnabled) {
      ArtworkBackdrop destination = backdrop;
      if (t == null || t.art.isEmpty()) destination.album("", null);
      else {
        String art = t.art;
        covers.request(art, 128, b -> {
          if (!destroyed && destination == backdrop) destination.album(art, b);
        });
      }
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
      lit(lyricsToggle, showPhoneLyrics);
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
      menu.optional("저장과 이동");
      menu.item("bookmark", "지금 위치에 북마크", () -> studio.mark(t));
      menu.item("export", "음악 파일 공유", () -> ShareFiles.songs(this, Collections.singletonList(t)));
      menu.item("album", "앨범 열기", () -> openAlbum(t));
      menu.item("music", "이 가수의 곡 모두 보기", () -> browser.open(SongBrowser.ARTISTS, SongBrowser.artist(t)));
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

  int coverSize(int width, int height) {
    return Math.max(1, Math.min(dp(420), Math.min(width, height) - dp(24)));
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
    nowArt.setBackground(shape(card, studio.on("disc") ? 450 : COVER_CORNER));
    nowArt.setClipToOutline(true);
    nowArt.setElevation(coverLift());
    if (Build.VERSION.SDK_INT >= 28) {
      nowArt.setOutlineAmbientShadowColor(Color.BLACK);
      nowArt.setOutlineSpotShadowColor(Color.BLACK);
    }
    artScale = coverScale();
    nowArt.setScaleX(artScale);
    nowArt.setScaleY(artScale);
    FrameLayout.LayoutParams initial = new FrameLayout.LayoutParams(1, 1, Gravity.CENTER);
    frame.addView(nowArt, initial);
    ImageView art = nowArt;
    frame.addOnLayoutChangeListener(
        (v, l, top, r, b, ol, ot, or, ob) -> {
          int size = coverSize(r - l, b - top);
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

  /** The cover leans back while the music rests. */
  float coverScale() { return player != null && PlaybackCommands.playing(player) ? 1f : .86f; }

  float coverLift() { return dp(immersive ? 22 : 8); }

  /** A key gives way under the finger and springs back. */
  void springy(View key) {
    key.setOnTouchListener((v, e) -> {
      if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return false;
      int action = e.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN)
        v.animate().scaleX(.84f).scaleY(.84f).setDuration(90)
            .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
      else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
        v.animate().scaleX(1).scaleY(1).setDuration(420)
            .setInterpolator(new android.view.animation.OvershootInterpolator(2.4f)).start();
      return false;
    });
  }

  /** A soft plate behind a key that is switched on; colour alone does not tell on a cover. */
  void lit(View key, boolean on) {
    if (key.isActivated() == on && key.getTag() != null) return;
    key.setActivated(on);
    key.setTag("lit");
    android.graphics.drawable.LayerDrawable plate = new android.graphics.drawable.LayerDrawable(
        new android.graphics.drawable.Drawable[] {
          shape(!on ? Color.TRANSPARENT : immersive ? 0x30FFFFFF : accent & 0xffffff | 0x26000000, 12)});
    plate.setLayerSize(0, dp(44), dp(36));
    plate.setLayerGravity(0, Gravity.CENTER);
    key.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x227788AA), plate, shape(Color.WHITE, 24)));
  }

  private TextView skipKey(String symbol, String description, Runnable action) {
    TextView key = icon(symbol, description, action);
    setIcon(key, symbol, ink, 34);
    springy(key);
    return key;
  }

  void buildTransport(LinearLayout parent, Library.Track t) {
    // Full lyrics on a short, wide screen: the keys and the timeline share one line, so the words keep the height.
    boolean low = fullLyrics && compactLandscapePlayer();
    LinearLayout panel = column();
    panel.setPadding(dp(4), low ? 0 : dp(8), dp(4), low ? dp(2) : dp(12));
    parent.addView(panel, new LinearLayout.LayoutParams(-1, -2));
    TextView format = null;
    if (!fullLyrics) {
    LinearLayout info = row();
    LinearLayout names = column();
    nowTitle = text(t == null ? "음악을 선택하세요" : t.title, 22, ink);
    nowTitle.setTypeface(null, Typeface.BOLD);
    nowTitle.setSingleLine();
    nowTitle.setEllipsize(TextUtils.TruncateAt.END);
    names.addView(nowTitle);
    nowArtist = text(t == null ? "보관함에서 곡을 선택하세요" : t.artist, 17, muted);
    nowArtist.setSingleLine();
    nowArtist.setEllipsize(TextUtils.TruncateAt.END);
    nowArtist.setPadding(0, dp(3), 0, 0);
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
      format =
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
    format.setPadding(dp(9), dp(2), dp(9), dp(2));
    format.setBackground(shape(immersive ? 0x1FFFFFFF : card, 9));
    space(panel, 4);
    }
    timeline = new SeekBar(this);
    timeline.setMax(1000);
    timeline.setPadding(0, 0, 0, 0);
    SlimBar line = new SlimBar(dp(5), dp(11), immersive ? 0x3DFFFFFF : muted & 0xffffff | 0x38000000,
        immersive ? 0xF0FFFFFF : accent);
    timeline.setProgressDrawable(line);
    timeline.setThumb(null);
    timeline.setBackground(null);
    if (!low) panel.addView(timeline, new LinearLayout.LayoutParams(-1, dp(48)));
    timeline.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onStartTrackingTouch(SeekBar s) {
            dragging = true;
            line.press(true);
          }

          public void onStopTrackingTouch(SeekBar s) {
            if (player != null && player.getDuration() > 0)
              player.seekTo(player.getDuration() * s.getProgress() / 1000);
            dragging = false;
            line.press(false);
          }

          public void onProgressChanged(SeekBar s, int p, boolean user) {
            if (user && player != null && player.getDuration() > 0)
              elapsed.setText(Library.time(player.getDuration() * p / 1000));
          }
        });
    elapsed = text("0:00", 12, muted);
    total = text("0:00", 12, muted);
    total.setGravity(Gravity.END);
    // Digits of one width keep the times from trembling.
    elapsed.setFontFeatureSettings("tnum");
    total.setFontFeatureSettings("tnum");
    if (!low) {
      LinearLayout times = row();
      times.setGravity(Gravity.CENTER_VERTICAL);
      times.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1));
      if (format != null && format.length() > 0) times.addView(format);
      times.addView(total, new LinearLayout.LayoutParams(0, -2, 1));
      LinearLayout.LayoutParams under = new LinearLayout.LayoutParams(-1, -2);
      under.topMargin = -dp(10);
      panel.addView(times, under);
      space(panel, 8);
    }
    LinearLayout controls = row();
    controls.setGravity(low ? Gravity.CENTER_VERTICAL : Gravity.CENTER);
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
        skipKey(
            "previous",
            "이전 곡",
            () -> {
              if (player != null) player.seekToPrevious();
            }),
        low ? new LinearLayout.LayoutParams(dp(60), dp(56)) : new LinearLayout.LayoutParams(0, dp(56), 1));
    playButton = icon("play", "재생 또는 일시정지", this::toggle);
    playButton.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(immersive ? 0x30FFFFFF : 0x227788AA), null, shape(Color.WHITE, 36)));
    springy(playButton);
    FrameLayout central = new FrameLayout(this);
    central.addView(playButton, new FrameLayout.LayoutParams(dp(low ? 60 : 72), dp(low ? 60 : 72), Gravity.CENTER));
    controls.addView(central, low ? new LinearLayout.LayoutParams(dp(72), dp(60)) : new LinearLayout.LayoutParams(0, dp(72), 1));
    controls.addView(
        skipKey(
            "next",
            "다음 곡",
            () -> {
              if (player != null) player.seekToNextMediaItem();
            }),
        low ? new LinearLayout.LayoutParams(dp(60), dp(56)) : new LinearLayout.LayoutParams(0, dp(56), 1));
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
    if (low) {
      elapsed.setPadding(dp(12), 0, dp(12), 0);
      total.setPadding(dp(12), 0, dp(4), 0);
      controls.addView(elapsed);
      controls.addView(timeline, new LinearLayout.LayoutParams(0, dp(48), 1));
      controls.addView(total);
    }
    panel.addView(controls, new LinearLayout.LayoutParams(-1, dp(low ? 60 : 76)));
  }

  void buildLyricsPanel(LinearLayout pane, Library.Track t) {
    lyricsPanel = new LyricsPanel(this, pane);
    loadLyrics(t);
  }

  void showLyricTiming() { QuickSheets.lyricOffset(this); }

  void loadLyrics(Library.Track t) {
    if (lyricsPanel != null) {
      shownId = t == null ? "" : t.id;
      lyricsPanel.loadLyrics(t);
      if (player != null && t != null) lyricsPanel.highlight(t, player.getCurrentPosition());
    }
  }

  /** Brings the bar up to date; it also waits underneath the open player. */
  void updateMini(ImageView art) {
    if (player == null || art == null) return;
    Library.Track t = current();
    boolean playing = PlaybackCommands.playing(player);
    if (t == null && !"".equals(art.getTag())) artwork(art, null);
    miniTitle.setText(t == null ? tr("음악을 선택하세요") : t.title);
    miniArtist.setText(player.getPlaybackState() == Player.STATE_BUFFERING ? tr("재생 준비 중…")
        : t == null ? "Cool Player" : t.artist);
    // Underneath the forced dark lyrics screen the bar keeps its own ink.
    setIcon(miniPlay, playing ? "pause" : "play", miniTitle.getCurrentTextColor(), 26);
    miniPlay.setContentDescription(tr(playing ? "일시정지" : "재생"));
    miniPlay.setSelected(playing);
    if (t != null && !t.art.equals(art.getTag())) artwork(art, t);
  }

  void updatePlayback() {
    if (player == null) return;
    Library.Track t = current();
    if (now && fullLyrics && t != null && !t.id.equals(shownId)) { render(); return; }
    // Whichever side heard of a new song first, the open player never stays on the old one.
    if (now && renderedNow && timeline != null && !(t == null ? "" : t.id).equals(drawnId)) { render(); return; }
    boolean playing = PlaybackCommands.playing(player);
    boolean buffering = player.getPlaybackState() == Player.STATE_BUFFERING;
    if (mini != null) updateMini(miniArt);
    if (!now || timeline == null) return;
    if (backdrop != null) backdrop.play(playing);
    if (nowArt != null && artScale != coverScale()) {
      artScale = coverScale();
      boolean grow = artScale == 1;
      if (android.animation.ValueAnimator.areAnimatorsEnabled())
        nowArt.animate().scaleX(artScale).scaleY(artScale).setDuration(grow ? 560 : 380)
            .setInterpolator(grow ? new android.view.animation.OvershootInterpolator(1.5f)
                : new android.view.animation.PathInterpolator(.3f, 0, .2f, 1)).start();
      else {
        nowArt.setScaleX(artScale);
        nowArt.setScaleY(artScale);
      }
    }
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
    setIcon(playButton, playing ? "pause" : "play", ink, 46);
    playButton.setContentDescription(tr(playing ? "일시정지" : "재생"));
    playButton.setSelected(playing);
    setIcon(
        shuffleButton,
        player.getShuffleModeEnabled() ? "shuffle_on" : "shuffle",
        player.getShuffleModeEnabled() ? ink : muted,
        26);
    shuffleButton.setAlpha(1f);
    shuffleButton.setSelected(player.getShuffleModeEnabled());
    lit(shuffleButton, player.getShuffleModeEnabled());
    lit(repeatButton, player.getRepeatMode() != Player.REPEAT_MODE_OFF);
    setIcon(
        repeatButton,
        player.getRepeatMode() == Player.REPEAT_MODE_ONE
            ? "repeat_one"
            : player.getRepeatMode() == Player.REPEAT_MODE_ALL ? "repeat_all" : "repeat",
        player.getRepeatMode() == Player.REPEAT_MODE_OFF ? muted : ink,
        26);
    repeatButton.setAlpha(1f);
    shuffleButton.setContentDescription(tr(player.getShuffleModeEnabled() ? "셔플 켜짐" : "셔플 꺼짐"));
    repeatButton.setContentDescription(tr(
        player.getRepeatMode() == Player.REPEAT_MODE_ONE
            ? "한 곡 반복"
            : player.getRepeatMode() == Player.REPEAT_MODE_ALL ? "전체 반복" : "반복 꺼짐"));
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
        .setIcons("folder", "link", "music")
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
    Panel panel = new Panel(this, "음악 가져오기");
    panel.view(new SheetRow(this, "search", "기기 전체 검색", "기기에 있는 음악을 모두 찾아 줍니다", () -> {
      panel.dismiss();
      deviceMedia.choose();
    }).view);
    panel.view(new SheetRow(this, "folder", "폴더 선택", "하위 폴더까지 가져오고, 나중에 새로 생긴 곡도 찾습니다", () -> {
      panel.dismiss();
      pickMusic(folderKind(), "");
    }).view);
    panel.view(new SheetRow(this, "music", "파일 선택", "음악이나 동영상을 하나씩 고릅니다", () -> {
      panel.dismiss();
      pickMusic(0, "");
    }).view);
    panel.toggle("폴더에서 동영상도 가져오기", folderKind() == 3,
        on -> getSharedPreferences("settings", 0).edit().putBoolean("folderVideos", on).apply());
    panel.show();
  }

  /** What {@link #pickMusic} takes from a folder: music, or videos as well. */
  int folderKind() { return getSharedPreferences("settings", 0).getBoolean("folderVideos", false) ? 3 : 1; }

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
      in.setType("*/*");
      in.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"audio/*", "video/*"});
      in.addCategory(Intent.CATEGORY_OPENABLE);
      in.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
    }
    getSharedPreferences("pending_import", 0)
        .edit()
        .putString("playlist", target)
        .apply();
    startActivityForResult(in, w == 0 ? 10 : w == 3 ? 463 : 11);
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (TagEditor.result(request, result, data)) return;
    if (Build.VERSION.SDK_INT >= 28 && Vault.answered(this, request, result, data)) return;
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
    if (request == 10 || request == 11 || request == 463) {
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
      java.util.concurrent.atomic.AtomicBoolean stopped = new java.util.concurrent.atomic.AtomicBoolean();
      importStatus = new SheetDialog.Builder(this).setTitle("보관함에 추가 중").setView(box)
          .setNegativeButton("여기까지만 추가", (d, w) -> stopped.set(true)).show();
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
            imported.stopped = stopped;
            int processed = 0;
            for (Uri u : uris)
              if (!stopped.get()) try {
                if (folder) imported.importFolder(u);
                else imported.add(u);
              } catch (Exception e) {
                imported.failed(u, e);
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
                              (destination != null ? targetPlaylist + " · " + String.format(tr("%d곡 추가"), placed)
                                  : tr("보관함") + " · " + String.format(tr("%d곡 추가"), addedCount)
                                      + (targetPlaylist.isEmpty() ? "" : " · " + tr("재생목록을 찾을 수 없음")))
                                  + (destination == null && existing > 0 ? " · " + tr("이미 등록됨") + " " + existing : "")
                                  + (errors > 0 ? " · " + String.format(tr("%d개 파일을 읽지 못했습니다"), errors) : ""));
                          boolean automatic=LyricJob.prefs(this).getBoolean("auto",false);
                          if(automatic) LyricJob.auto(this,newlyAdded);
                          if (!folder && imported.failedFiles.isEmpty() && newlyAdded.stream().anyMatch(t -> t.video)) {
                            media.offer(newlyAdded, !automatic);
                            return;
                          }
                          if (!imported.failedFiles.isEmpty())
                            new SheetDialog.Builder(this)
                                .setTitle("읽지 못한 파일")
                                .setMessage(String.join("\n\n", imported.failedFiles))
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
        new SheetDialog.Builder(this).setTitle("가사 찾기").setView(status)
            .setNegativeButton("다른 말로 검색", (d, w) -> { d.cancel(); searchLyrics(t); }).create();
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
                    alternatives.add("다른 가사 찾기", () -> searchLyrics(t));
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
                      candidate.reason = limit.availableAfter(this::tr) + "\n" + candidate.reason;
                      lyricTools.compare(before, candidate, () -> {});
                    } else {
                      new SheetDialog.Builder(this).setTitle("가사를 찾지 못했습니다")
                          .setMessage(limit.availableAfter(this::tr) + "\n" + tr("다른 곳에서도 이 곡에 맞는 가사를 찾지 못했습니다."))
                          .setPositiveButton("다른 말로 검색", (d, w) -> searchLyrics(t)).show();
                    }
                    return;
                  }
                  new SheetDialog.Builder(this)
                      .setTitle("가사를 가져오지 못했습니다")
                      .setMessage(e.getMessage() == null ? "연결을 확인하고 다시 시도해 주세요."
                          : e instanceof Lyrics.HttpFailure ? ((Lyrics.HttpFailure) e).shown(this::tr)
                          : LyricResolver.shown(this::tr, e.getMessage()))
                      .setPositiveButton("다른 말로 검색", (d, w) -> searchLyrics(t))
                      .setNegativeButton("닫기", null)
                      .show();
                });
          }
        });
  }

  void addLyricShortcuts(Actions menu, Library.Track t) {
    boolean plain = !LyricData.missing(t) && !LyricData.inspect(t.lyrics, t.duration).valid();
    menu.item("search", plain ? "싱크 가사 찾기" : LyricData.missing(t) ? "가사 찾기" : "다른 가사 찾기", () -> findLyrics(t));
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
    if (exists) menu.item("language", "번역과 발음", () -> LyricTranslate.show(this, t));
    menu.item("settings", "가사 설정", lyricTools::options);
    menu.section("가사 관리");
    if (exists) menu.item("album", "가사 이미지 공유", () -> ShareCards.lyrics(this, t));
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

  /** Looks by itself while a song has no timed lyrics; after that the list shows other ones to pick. */
  void findLyrics(Library.Track t) {
    if (LyricData.missing(t) || !LyricData.inspect(t.lyrics, t.duration).valid()) autoLyrics(t);
    else searchLyrics(t);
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
        if ("tool-hits".equals(group.getTag())) continue;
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
    List<String> shown = new ArrayList<>();
    for (int i = 0; i < stack.getChildCount(); i++) {
      View v = stack.getChildAt(i);
      if ("tool-hits".equals(v.getTag())) {
        hits += toolHits((LinearLayout) v, search ? raw : "", shown);
        continue;
      }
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
        if (show) shown.add(settingName(item));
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

  /** Tools answer the settings search as well, unless a setting of that name is already listed. */
  private int toolHits(LinearLayout box, String term, List<String> shown) {
    box.removeAllViews();
    box.setVisibility(term.trim().isEmpty() ? View.GONE : View.VISIBLE);
    if (term.trim().isEmpty()) return 0;
    LinearLayout card = pages.card();
    int found = 0;
    for (ToolDirectory.Item item : new ToolDirectory(studio).items) {
      if (!item.matches(term) || shown.stream().anyMatch(name -> name.contains(item.name) || item.name.contains(name))) continue;
      pages.row(card, item.icon, item.name, item.detail, accent, item.action);
      found++;
    }
    if (found == 0) return 0;
    sectionTitle(box, "도구");
    box.addView(card);
    return found;
  }

  static String settingName(View row) {
    View name = row instanceof LinearLayout ? ((LinearLayout) row).getChildAt(1) : row;
    return name instanceof TextView ? ((TextView) name).getText().toString() : "";
  }

  /** Every row of the settings page, for the search on the tools page. */
  List<View> settingRows() {
    LinearLayout stack = column();
    fillSettings(stack);
    List<View> rows = new ArrayList<>();
    for (int i = 0; i < stack.getChildCount(); i++) {
      if (!(stack.getChildAt(i) instanceof LinearLayout) || stack.getChildAt(i).getTag() == null) continue;
      LinearLayout group = (LinearLayout) stack.getChildAt(i);
      for (int j = 0; j < group.getChildCount(); j++)
        if (group.getChildAt(j) instanceof LinearLayout && group.getChildAt(j).getTag() instanceof String) rows.add(group.getChildAt(j));
    }
    return rows;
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
        : title.equals("가사 설정") ? " 가사 검색 타이밍 싱크 다운로드 자동 검색"
        : title.equals("화면 꾸미기") ? " 화면 모드 테마 다크 라이트 배경 야간 색상 강조색 검은 원형 표지"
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

  private static String switchIcon(String title) {
    if (title.contains("비공개")) return "lock";
    if (title.contains("일시 정지")) return "pause";
    if (title.contains("재연결")) return "link";
    if (title.contains("건너뛰기")) return title.contains("무음") ? "wave" : "next";
    if (title.contains("대기열")) return "queue";
    if (title.contains("이어 듣기")) return "history";
    if (title.contains("계속 재생")) return "play";
    if (title.contains("위젯")) return "palette";
    if (title.contains("워치")) return "clock";
    return SheetDialog.menuIcon(title);
  }

  void settingSwitch(LinearLayout group, String title, boolean checked,
      java.util.function.Consumer<Boolean> changed) {
    if (group.getChildCount() > 0) {
      View divider = new View(this);
      divider.setBackgroundColor(darkTheme ? 0xff343438 : 0xffe8e8ed);
      LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, 1);
      line.setMargins(dp(group.getTag() instanceof String ? 52 : 16), 0, group.getTag() instanceof String ? 0 : dp(16), 0);
      group.addView(divider, line);
    }
    LinearLayout row = row();
    row.setTag(tr(title) + " " + title);
    TextView label = text(tr(title), 15, ink);
    if (group.getTag() instanceof String) {
      // Beside rows with a sign, so the words start at the same place.
      row.setPadding(dp(14), dp(6), dp(14), dp(6));
      row.setMinimumHeight(dp(58));
      ImageView image = new ImageView(this);
      image.setImageDrawable(new PlayerGlyph(switchIcon(title), accent, dp(22)));
      row.addView(image, new LinearLayout.LayoutParams(dp(24), dp(24)));
      label.setPadding(dp(12), 0, dp(8), 0);
    } else {
      row.setPadding(dp(16), dp(6), dp(16), dp(6));
      row.setMinimumHeight(dp(54));
    }
    row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
    Switch toggle = new Switch(this);
    toggle.setContentDescription(tr(title));
    toggle.setShowText(false);
    toggle.setChecked(checked);
    android.graphics.drawable.GradientDrawable track = shape(Color.WHITE, 15), knob = shape(Color.WHITE, 13);
    track.setSize(dp(50), dp(30));
    track.setColor(new android.content.res.ColorStateList(
        new int[][] {new int[] {android.R.attr.state_checked}, new int[] {}},
        new int[] {0xff34c759, darkTheme ? 0xff505158 : 0xffcfd3db}));
    knob.setSize(dp(26), dp(26));
    android.graphics.drawable.LayerDrawable thumb = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[] {knob});
    thumb.setLayerInset(0, dp(2), dp(2), dp(2), dp(2));
    toggle.setThumbTextPadding(0);
    toggle.setSwitchMinWidth(dp(50));
    toggle.setTrackDrawable(track);
    toggle.setThumbDrawable(thumb);
    toggle.setOnCheckedChangeListener((v, value) -> changed.accept(value));
    row.addView(toggle, new LinearLayout.LayoutParams(-2, dp(48)));
    row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    row.setOnClickListener(v -> toggle.toggle());
    group.addView(row);
  }

  int lyricFontSize() {
    return getSharedPreferences("settings", 0).getInt("lyricFontSize", 24);
  }

  void chooseLyricSize() { Appearance.lyricSize(this); }

  String tr(String source) { return AppLanguage.text(this, source); }

  void scanDuplicates() {
    files.scanDuplicates();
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
        preview.setContentDescription(String.format(tr("%s 화면 예시, 누르면 확대"), tr(title)));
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

  void showUserGuide() {
    String[] topics = {
      "음악 추가", "재생", "가사", "재생목록, 위젯", "설정", "체험곡"
    };
    new SheetDialog.Builder(this).setTitle("사용법").setNavigationItems(topics,
        (dialog, index) -> showInfoAsset(topics[index], "guide-" + index + ".txt")).show();
  }

  void sleepTimer() { QuickSheets.sleep(this); }

  void chooseSpeed() { QuickSheets.speed(this); }

  void renderSettings() {
    // On a short, wide screen the title, the search field and the keys share one line.
    LinearLayout line = lowLibrary ? lowHeading("설정") : null, field = lowLibrary ? column() : body;
    if (line == null) heading(body, "설정", "");
    ScrollView scroll = new ScrollView(this);
    LinearLayout stack = column();
    TextView empty = text(tr("일치하는 설정이 없습니다"), 15, muted);
    empty.setGravity(Gravity.CENTER);
    empty.setPadding(0, dp(24), 0, 0);
    pages.search(field, "설정과 도구 검색", settingsQuery, value -> {
      filterSettings(stack, empty, value);
      scroll.scrollTo(0, 0);
    });
    if (line != null) {
      LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(0, -2, 1);
      wide.leftMargin = dp(16);
      line.addView(field, wide);
      line.addView(lowKeys);
      body.addView(line);
    }
    space(body, line == null ? 8 : 4);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.addView(stack);
    body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    fillSettings(stack);
    LinearLayout tools = column();
    tools.setTag("tool-hits");
    stack.addView(tools);
    stack.addView(empty);
    space(stack, 24);
    filterSettings(stack, empty, settingsQuery);
    restorePosition(scroll, "settings");
  }

  private void fillSettings(LinearLayout stack) {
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
        appearance, "font", "가사 글자 크기", String.valueOf(lyricFontSize()), this::chooseLyricSize);
    settingSwitch(appearance, "가사 자동 스크롤", prefs.getBoolean("follow", true),
        value -> prefs.edit().putBoolean("follow", value).apply());
    settingRow(appearance, "settings", "가사 설정", "", lyricTools::options);
    LinearLayout display = settingsGroup(stack, "화면");
    settingRow(
        display, "language", tr("언어"), AppLanguage.displayName(this), this::chooseLanguage);
    settingRow(display, "palette", "화면 꾸미기", Appearance.mode(this), studio::appearance);
    sectionTitle(stack, "음악 재생");
    LinearLayout audio = settingsGroup(stack, "재생 옵션");
    settingRow(audio, "play", "재생 속도", player == null ? "1×" : QuickSheets.speed(player.getPlaybackParameters().speed), this::chooseSpeed);
    String timer = QuickSheets.timer(this);
    settingRow(audio, "clock", "취침 타이머", timer.isEmpty() ? "끔" : timer, this::sleepTimer);
    settingRow(audio, "bell", "음악 알람", MusicAlarm.summary(this), () -> MusicAlarm.list(studio));
    settingSwitch(audio, "오류가 난 곡 건너뛰기", !"0".equals(prefs.getString("studio.skipError", "")),
        on -> prefs.edit().putString("studio.skipError", on ? "1" : "0").apply());
    settingSwitch(audio, "비공개 청취 · 기록하지 않기", studio.on("private"), on -> studio.put("private", on ? "1" : ""));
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
        "음원 저장 작업",
        ExportService.busy
            ? "진행 중"
            : ExportService.state(this).contains("source") ? "이전 작업 보기" : "",
        media::exportStatus);
    settingRow(
        devices,
        "settings",
        "차에서 가사 화면 켜 두기",
        "블루투스 기기",
        () -> carScreenAwake.bluetooth.showPicker());
    LinearLayout libraryGroup = settingsGroup(stack, "보관함");
    settingRow(libraryGroup, "folder", "보관함 정리", "앨범 · 폴더", cleanup::menu);
    settingRow(libraryGroup, "search", "기기 전체 검색", "", deviceMedia::choose);
    settingRow(libraryGroup, "settings", "저장공간 관리", "", () -> StorageCare.show(this, false));
    organizer.settings(libraryGroup, files, records);
    settingRow(libraryGroup, "add", "음악 가져오기", "", this::importMenu);
    settingRow(libraryGroup, "sort", "중복 곡 정리", "", this::scanDuplicates);
    settingSwitch(display, "어두운 위젯", studio.on("widgetDark"), on -> {
      studio.put("widgetDark", on ? "1" : "");
      PlayerWidget.updateAll(this, player);
    });
    settingRow(
        display,
        "add",
        "홈 화면 위젯 추가",
        "",
        () -> {
          android.appwidget.AppWidgetManager widgets =
              android.appwidget.AppWidgetManager.getInstance(this);
          new SheetDialog.Builder(this)
              .setTitle("위젯 선택")
              .setIcons("play", "album", "playlist", "queue")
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
    settingRow(help, "bookmark", "사용법", "", this::showUserGuide);
    settingRow(help, "music", "체험곡 다시 넣기", "", () -> Tour.songs(this));
    settingRow(help, "info", "튜토리얼 다시 보기", "", () -> Tour.start(this));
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
        "info",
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
        "lock",
        "데이터 사용 안내",
        "",
        () ->
            new SheetDialog.Builder(this)
                .setTitle("데이터 사용 안내")
                .setMessage(
                    "기기에 저장하는 정보\n음량 분석 결과와 청취 기록은 이 기기에 저장합니다. 청취 통계에서 기록을 지울 수 있습니다.\n\n"
                        + "온라인 검색\n앨범아트나 가사를 찾을 때 필요한 곡명, 가수, 앨범명, 녹음 ID를 iTunes, LRCLIB, NetEase, 벅스, MusicBrainz에 보냅니다.\n\n"
                        + "원본 파일\n보관함에서 곡을 빼도 원본은 남습니다. 원본 파일 삭제를 확인하면 음원과 연결된 가사 파일이 함께 지워질 수 있습니다.\n\n"
                        + "앱을 삭제하기 전에\n재생목록, 설정, 앱에 저장한 가사와 앨범아트는 앱을 삭제하면 사라집니다. "
                        + "파일 관리에서 백업하거나 가사 파일 내보내기로 LRC, TXT 파일을 따로 저장하세요.")
                .setPositiveButton("확인", null)
                .show());
    settingRow(
        about,
        "link",
        "홈페이지",
        "",
        () ->
            startActivity(
                new Intent(
                    Intent.ACTION_VIEW, Uri.parse("https://hun8902.github.io/CoolPlayer/"))));
    settingRow(
        help, "wave", "음향 · 영상 사용법", "", () -> showInfoAsset("음향 · 영상 사용법", "media-guide.txt"));
    settingRow(
        legal,
        "music",
        "MP3 인코더 · Jump3r",
        "LGPL 2.1+",
        () -> showInfoAsset("Jump3r 1.0.5 · LAME / Sciss", "lgpl-2.1.txt"));
  }
}
