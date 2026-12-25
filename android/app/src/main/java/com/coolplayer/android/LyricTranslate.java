package com.coolplayer.android;

import android.content.*;
import android.os.Build;
import com.coolplayer.android.Library.Track;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.*;
import com.google.mlkit.nl.languageid.LanguageIdentification;
import com.google.mlkit.nl.languageid.LanguageIdentifier;
import com.google.mlkit.nl.translate.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Puts the meaning and the sound of foreign lyrics under each line. The words never leave the phone. */
final class LyricTranslate {
  static final String MEANING = "lyricMeaning", SOUND = "lyricSound";
  private static final ExecutorService work = Executors.newSingleThreadExecutor();
  /** Song and lyrics already being worked on, or known not to need it. */
  private static final Set<String> busy = Collections.synchronizedSet(new HashSet<>());

  static SharedPreferences prefs(Context c) { return c.getSharedPreferences("settings", 0); }

  static boolean on(Context c) { return prefs(c).getBoolean(MEANING, false) || prefs(c).getBoolean(SOUND, false); }

  static String target(Context c) {
    String lang = AppLanguage.language(c);
    return lang.startsWith("zh") ? "zh" : lang;
  }

  private static File file(Context c, String lyrics) {
    return new File(new File(c.getCacheDir(), "lyric-meaning"),
        FolderSync.signature(target(c) + "\n" + LyricData.body(lyrics)).replaceAll("[^A-Za-z0-9]", "") + ".json");
  }

  /** Lines already translated, by what they say. */
  static Map<String, String> saved(Context c, String lyrics) {
    Map<String, String> out = new HashMap<>();
    if (!prefs(c).getBoolean(MEANING, false)) return out;
    try {
      JSONObject j = new JSONObject(new String(Files.readAllBytes(file(c, lyrics).toPath()), StandardCharsets.UTF_8));
      for (Iterator<String> it = j.keys(); it.hasNext(); ) {
        String line = it.next();
        out.put(line, j.getString(line));
      }
    } catch (IOException | JSONException none) {
      // Not translated yet.
    }
    return out;
  }

  /** Whether a line is written in letters the reader already knows. */
  static boolean familiar(String line, String target) {
    boolean letters = false;
    for (int i = 0; i < line.length(); ) {
      int c = line.codePointAt(i);
      i += Character.charCount(c);
      if (!Character.isLetter(c)) continue;
      letters = true;
      Character.UnicodeScript s = Character.UnicodeScript.of(c);
      if (target.equals("ko") && s == Character.UnicodeScript.HANGUL) return true;
      if (target.equals("ja") && (s == Character.UnicodeScript.HIRAGANA || s == Character.UnicodeScript.KATAKANA)) return true;
    }
    return !letters;
  }

  static void show(MainActivity a, Track t) {
    Panel panel = new Panel(a, "번역과 발음");
    panel.toggle("번역 함께 보기", prefs(a).getBoolean(MEANING, false), on -> {
      prefs(a).edit().putBoolean(MEANING, on).apply();
      busy.clear();
      a.loadLyrics(t);
    });
    panel.note("휴대폰이 자동으로 번역하므로 어색할 수 있습니다. 처음 만나는 언어는 번역 파일을 한 번 내려받습니다(언어마다 약 30MB). 가사는 휴대폰 밖으로 보내지 않습니다.");
    if (Build.VERSION.SDK_INT >= 29) {
      panel.toggle("발음 함께 보기", prefs(a).getBoolean(SOUND, false), on -> {
        prefs(a).edit().putBoolean(SOUND, on).apply();
        a.loadLyrics(t);
      });
      panel.note("일본어 한자는 읽는 법이 여러 가지라 그대로 보여 줍니다.");
    }
    panel.action("trash", "내려받은 번역 파일 지우기", () -> clear(a));
    panel.show();
  }

  private static void clear(MainActivity a) {
    work.execute(() -> {
      int count = 0;
      try {
        RemoteModelManager models = RemoteModelManager.getInstance();
        for (TranslateRemoteModel m : Tasks.await(models.getDownloadedModels(TranslateRemoteModel.class), 20, TimeUnit.SECONDS)) {
          if (m.getLanguage().equals("en")) continue; // Built in.
          Tasks.await(models.deleteDownloadedModel(m), 20, TimeUnit.SECONDS);
          count++;
        }
      } catch (Exception e) {
        a.toast("번역 파일을 지우지 못했습니다");
        return;
      }
      a.toast(count == 0 ? "내려받은 번역 파일이 없습니다" : "번역 파일을 지웠습니다");
    });
  }

  /** Translates what is still missing, then draws the lyrics again. */
  static void want(MainActivity a, Track t, List<String> lines) {
    if (!prefs(a).getBoolean(MEANING, false)) return;
    String target = target(a), key = t.id + "\n" + LyricData.key(t.lyrics) + target;
    LinkedHashSet<String> open = new LinkedHashSet<>();
    for (String line : lines) if (!line.trim().isEmpty() && !familiar(line, target)) open.add(line);
    open.removeAll(saved(a, t.lyrics).keySet());
    if (open.isEmpty() || TranslateLanguage.fromLanguageTag(target) == null || !busy.add(key)) return;
    Context c = a.getApplicationContext();
    File out = file(a, t.lyrics);
    work.execute(() -> {
      Map<String, String> done = saved(c, t.lyrics);
      try (LanguageIdentifier ears = LanguageIdentification.getClient()) {
        Map<String, List<String>> by = new LinkedHashMap<>();
        // One line alone is too short to tell; the lines in the same letters are heard together.
        Map<Character.UnicodeScript, List<String>> scripts = new LinkedHashMap<>();
        for (String line : open) scripts.computeIfAbsent(script(line), s -> new ArrayList<>()).add(line);
        for (List<String> same : scripts.values()) {
          String lang = Tasks.await(ears.identifyLanguage(String.join("\n", same)), 20, TimeUnit.SECONDS);
          lang = lang.startsWith("zh") ? "zh" : lang.replaceFirst("-.*", "");
          if (!lang.equals("und") && !lang.equals(target) && TranslateLanguage.fromLanguageTag(lang) != null)
            by.computeIfAbsent(lang, l -> new ArrayList<>()).addAll(same);
          else for (String line : same) done.put(line, "");
        }
        for (Map.Entry<String, List<String>> e : by.entrySet()) {
          TranslateRemoteModel model = new TranslateRemoteModel.Builder(TranslateLanguage.fromLanguageTag(e.getKey())).build();
          if (!Tasks.await(RemoteModelManager.getInstance().isModelDownloaded(model), 20, TimeUnit.SECONDS))
            a.toast("번역 파일을 내려받는 중입니다");
          try (Translator voice = Translation.getClient(new TranslatorOptions.Builder().setSourceLanguage(model.getLanguage())
              .setTargetLanguage(TranslateLanguage.fromLanguageTag(target)).build())) {
            Tasks.await(voice.downloadModelIfNeeded(new DownloadConditions.Builder().build()), 180, TimeUnit.SECONDS);
            for (String line : e.getValue()) done.put(line, Tasks.await(voice.translate(line), 20, TimeUnit.SECONDS).trim());
          }
        }
        out.getParentFile().mkdirs();
        Files.write(out.toPath(), new JSONObject(done).toString().getBytes(StandardCharsets.UTF_8));
        a.organizer.ui(() -> { if (a.current() == t) a.loadLyrics(t); });
      } catch (Exception | LinkageError e) {
        android.util.Log.w("CoolPlayer", "Lyrics not translated", e);
        a.toast("가사를 번역하지 못했습니다. 인터넷 연결을 확인하고 다시 켜 주세요.");
      }
    });
  }

  private static Character.UnicodeScript script(String line) {
    Character.UnicodeScript first = Character.UnicodeScript.COMMON;
    for (int i = 0; i < line.length(); ) {
      int c = line.codePointAt(i);
      i += Character.charCount(c);
      if (!Character.isLetter(c)) continue;
      Character.UnicodeScript s = Character.UnicodeScript.of(c);
      if (s == Character.UnicodeScript.HIRAGANA || s == Character.UnicodeScript.KATAKANA) return Character.UnicodeScript.HIRAGANA;
      if (first == Character.UnicodeScript.COMMON) first = s;
    }
    return first;
  }

  // ---- Sound ---------------------------------------------------------------------------------

  private static final String[] KANA = ("あ아 い이 う우 え에 お오 か카 き키 く쿠 け케 こ코 が가 ぎ기 ぐ구 げ게 ご고 さ사 し시 す스 せ세 そ소 ざ자 じ지 ず즈 ぜ제 ぞ조 "
      + "た타 ち치 つ츠 て테 と토 だ다 ぢ지 づ즈 で데 ど도 な나 に니 ぬ누 ね네 の노 は하 ひ히 ふ후 へ헤 ほ호 ば바 び비 ぶ부 べ베 ぼ보 ぱ파 ぴ피 ぷ푸 ぺ페 ぽ포 "
      + "ま마 み미 む무 め메 も모 や야 ゆ유 よ요 ら라 り리 る루 れ레 ろ로 わ와 を오 ゔ부 ぁ아 ぃ이 ぅ우 ぇ에 ぉ오 ゃ야 ゅ유 ょ요").split(" ");
  private static final Map<Character, Character> HANGUL = new HashMap<>();
  static {
    for (String pair : KANA) HANGUL.put(pair.charAt(0), pair.charAt(1));
  }

  /** Kana written in Hangul; everything else is left as it is. */
  static String kana(String text) {
    StringBuilder out = new StringBuilder();
    for (char raw : text.toCharArray()) {
      char c = raw >= 'ァ' && raw <= 'ヴ' ? (char) (raw - 0x60) : raw;
      int last = out.length() - 1;
      char before = last < 0 ? 0 : out.charAt(last);
      boolean open = before >= '가' && before <= '힣' && (before - '가') % 28 == 0;
      if (c == 'ん') { if (open) out.setCharAt(last, (char) (before + 4)); else out.append('응'); continue; }
      if (c == 'っ') { if (open) out.setCharAt(last, (char) (before + 19)); continue; }
      if (raw == 'ー') continue;
      Character sound = HANGUL.get(c);
      if (sound == null) { out.append(raw); continue; }
      int small = "ゃゅょぁぃぅぇぉ".indexOf(c);
      if (small >= 0 && open) {
        // きゃ is one syllable: the first letter of き with the vowel of や.
        int vowel = small < 3 ? new int[] {2, 17, 12}[small] : new int[] {0, 20, 13, 5, 8}[small - 3];
        int lead = (before - '가') / 588;
        if (small < 3 && (lead == 12 || lead == 14)) vowel = new int[] {0, 13, 8}[small];
        if (small >= 3 && before == '후') lead = 17; // ファ is fa, not ha.
        out.setCharAt(last, (char) ('가' + lead * 588 + vowel * 28));
      } else out.append(sound.charValue());
    }
    return out.toString();
  }

  /** @return the reading of a line, or nothing when the reader can already say it */
  static String sound(Context c, String line) {
    if (!prefs(c).getBoolean(SOUND, false) || Build.VERSION.SDK_INT < 29) return "";
    String target = target(c);
    boolean latinReader = !Arrays.asList("ko", "ja", "zh", "ru", "ar", "hi", "th").contains(target);
    Character.UnicodeScript s = script(line);
    if (familiar(line, target) || s == Character.UnicodeScript.LATIN || s == Character.UnicodeScript.COMMON) return "";
    if (target.equals("zh") && s == Character.UnicodeScript.HAN || target.equals("ru") && s == Character.UnicodeScript.CYRILLIC
        || target.equals("ar") && s == Character.UnicodeScript.ARABIC || target.equals("hi") && s == Character.UnicodeScript.DEVANAGARI
        || target.equals("th") && s == Character.UnicodeScript.THAI) return "";
    String out;
    if (s == Character.UnicodeScript.HIRAGANA) out = target.equals("ko") ? kana(line) : read("Hiragana-Latin; Katakana-Latin", line);
    else if (s == Character.UnicodeScript.HANGUL) out = read("Hangul-Latin", line);
    else out = read("Any-Latin", line);
    return out.equals(line) ? "" : out;
  }

  @androidx.annotation.RequiresApi(29)
  private static String read(String id, String line) {
    try {
      return android.icu.text.Transliterator.getInstance(id).transliterate(line).trim();
    } catch (RuntimeException e) {
      return line;
    }
  }
}
