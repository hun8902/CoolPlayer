package com.coolplayer.android;

import android.app.Instrumentation;
import android.os.Bundle;
import android.net.Uri;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

public final class LyricsRegression extends Instrumentation {
  static final String TEXT = "[00:01.00]가사 검증용 문장입니다 테스트 데이터입니다\n[00:02.00]これは検証用の文章です テストデータ\n";
  int passed;
  boolean live;
  @Override public void onCreate(Bundle args) { live = args != null && "true".equals(args.getString("live")); super.onCreate(args); start(); }
  void check(boolean value, String name) { if (!value) throw new AssertionError(name); passed++; }
  static String norm(String x) { return x.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", ""); }
  Library.Track track(JSONObject local) throws Exception {
    JSONObject j = new JSONObject(local.toString()); j.put("id", "test");j.put("uri", "");j.put("lyrics", "");j.put("format", "FLAC");
    return Library.Track.from(j);
  }
  /** The one search box of the lyric page. */
  private void typed() throws Exception {
    Library.Track song=track(new JSONObject().put("title","Demo").put("artist","Singer").put("duration",60000));
    List<String> asked=Collections.synchronizedList(new ArrayList<>());
    LyricsAuto.Fetcher shelf=url->{
      asked.add(url);
      if(!url.contains("lrclib.net"))return "{}";
      JSONArray rows=new JSONArray();
      String[][] all={{"1","다른 곡","다른 가수","90"},{"2","Demo","다른 가수","60"},{"3","Demo","Singer","60"}};
      for(String[] r:all)rows.put(new JSONObject().put("id",Integer.parseInt(r[0])).put("trackName",r[1]).put("artistName",r[2]).put("duration",Integer.parseInt(r[3])).put("plainLyrics","가사 "+r[0]));
      return rows.toString();
    };
    Lyrics.Page loose=Lyrics.find("아무 말이나 적기",song,0,shelf);
    check(loose.results.size()==3&&loose.results.get(0).title.equals("Demo")&&loose.results.get(0).artist.equals("Singer"),"best fit first");
    check(asked.stream().noneMatch(u->u.contains(Lyrics.BUGS)),"the last service is not asked when others answer");
    for(String words:new String[]{"Demo Singer","singer  demo","Demo","Singer"}){
      Lyrics.Page page=Lyrics.find(words,song,0,shelf);
      check(!page.results.isEmpty()&&page.results.get(0).title.equals("Demo")&&page.results.get(0).artist.equals("Singer"),"typed: "+words);
    }
    asked.clear();
    check(Lyrics.find("   ",song,0,shelf).results.isEmpty()&&asked.isEmpty(),"nothing typed asks nobody");
    asked.clear();
    Lyrics.Page none=Lyrics.find("zzz",song,0,url->{asked.add(url);return url.contains("lrclib.net")?"[]":"{}";});
    int last=-1,bugs=-1;
    for(int i=0;i<asked.size();i++)if(asked.get(i).contains(Lyrics.BUGS))bugs=bugs<0?i:bugs;else last=i;
    check(none.results.isEmpty()&&bugs>last,"every service in turn, the last one last");
  }
  @Override public void onStart() {
    Bundle report = new Bundle();
    try {
      JSONArray cases;
      try (InputStream in = getContext().getAssets().open("lyrics-cases.json")) {
        cases = new JSONArray(new String(Library.readBytes(in, 1_000_000), StandardCharsets.UTF_8));
      }
      for (int n=0;n<cases.length();n++) {
        JSONObject entry=cases.getJSONObject(n);Library.Track local=track(entry.getJSONObject("local"));
        JSONObject record=entry.getJSONObject("record");
        int[] calls={0};
        String found=LyricsAuto.remote(local,url->{
          calls[0]++;
          if(url.contains("itunes"))return "{}";
          if(url.contains("/api/v2/search?")){
            Uri uri=Uri.parse(url);String title=uri.getQueryParameter("track_name"),artist=uri.getQueryParameter("artist_name");
            if(!norm(record.getString("trackName")).contains(norm(title)) || !norm(record.getString("artistName")).equals(norm(artist)))return "[]";
            JSONObject wrongDuration=new JSONObject(record.toString()).put("id",-1).put("duration",record.getDouble("duration")+40);
            JSONObject wrongArtist=new JSONObject(record.toString()).put("id",-2).put("artistName","Unrelated cover artist");
            return new JSONArray().put(wrongDuration).put(wrongArtist).put(record).toString();
          }
          if(url.endsWith("/api/get/"+record.getLong("id")))return new JSONObject(record.toString()).put("syncedLyrics",TEXT).toString();
          throw new IOException("Unexpected request: "+url);
        });
        check(TEXT.equals(found),"recording match: "+local.title);
        check(calls[0]<=14,"bounded requests: "+local.title);
      }
      check(LyricsAuto.sameArtist("싸이 (PSY)","PSY"),"bilingual artist");
      check(LyricsAuto.sameArtist("버스커 버스커(Busker Busker)","Busker Busker"),"spaced alias");
      check(!LyricsAuto.sameArtist("BSS","SEVENTEEN"),"subgroup is not parent group");
      check(!LyricsAuto.sameArtist("BSS (SEVENTEEN)","SEVENTEEN"),"qualified subgroup is not parent group");
      check(LyricsAuto.sameTitle("Example (Feat. Guest)","Example","Artist"),"featured performer suffix");
      check(!LyricsAuto.sameTitle("Example","Example (Live)","Artist"),"reject live");
      check(!LyricsAuto.sameTitle("Example","Example (Inst.)","Artist"),"reject instrumental");
      check(!LyricsAuto.sameTitle("Example","Example (Eng ver.)","Artist"),"reject alternate language");
      Library.Track t=track(new JSONObject().put("title","일이 너무 잘 돼").put("artist","HEIZE").put("album","/// (You, Clouds, Rain)").put("duration",189410));
      JSONObject wrong=new JSONObject().put("title","").put("trackName","Things are going well").put("artistName","HEIZE").put("duration",201.0);
      check(!LyricsAuto.matches(wrong,t),"reject mislabeled file despite matching artist/title");
      JSONObject candidate=new JSONObject().put("trackName","Siren").put("artistName","RIIZE").put("duration",148).put("id",123).put("instrumental",false);
      t=track(new JSONObject().put("title","Siren").put("artist","RIIZE").put("album","RIIZING").put("duration",148000));
      final JSONObject fixedCandidate=candidate;
      final Library.Track fixedTrack=t;
      String plain="검증용 일반 가사입니다. 시간 정보가 없어도 정확한 노래의 가사는 저장되어야 합니다.\n검증을 위한 문장입니다.\n끝입니다.";
      String result=LyricsAuto.remote(fixedTrack,url->{
        if(url.contains("/api/v2/search?"))return new JSONArray().put(fixedCandidate).toString();
        if(url.endsWith("/api/get/123"))return new JSONObject(fixedCandidate.toString()).put("plainLyrics",plain).put("syncedLyrics",JSONObject.NULL).toString();
        return "";
      });
      check(plain.equals(result),"plain lyrics fallback");
      check(!LyricsAuto.usable("This is a romanized translation without original Korean characters whatsoever",track(new JSONObject().put("title","고민중독").put("artist","QWER"))),"reject transliteration");
      check(LyricsAuto.usable("[00:01.00]これは日本語の歌詞を検証するための文章です。原文の日本語だけで取得できることを確認します。",track(new JSONObject().put("title","모험").put("artist","YOASOBI"))),"Japanese original accepted for Korean display title");
      typed();
      byte[] flac=new byte[42];flac[0]='f';flac[1]='L';flac[2]='a';flac[3]='C';flac[7]=34;Arrays.fill(flac,26,42,(byte)7);
      check(Arrays.equals(Arrays.copyOfRange(flac,26,42),LyricsAuto.flacMd5(new ByteArrayInputStream(flac))),"FLAC audio MD5");
      Arrays.fill(flac,26,42,(byte)0);check(LyricsAuto.flacMd5(new ByteArrayInputStream(flac))==null,"unset MD5 cannot match");
      File sidecar=new File(getTargetContext().getFilesDir(),"lyrics-regression.lrc");
      try(FileOutputStream out=new FileOutputStream(sidecar)){out.write(TEXT.getBytes(StandardCharsets.UTF_8));}
      t=track(new JSONObject().put("title","가사 확인").put("artist","가수").put("uri","").put("duration",10000));t.lyricUri=Uri.fromFile(sidecar).toString();
      check(TEXT.equals(LyricsAuto.readSidecar(getTargetContext(),t)),"existing linked LRC before network");
      t.lyrics="기존 사용자가 저장한 가사";check(t.lyrics.equals(LyricsAuto.automatic(getTargetContext(),t)),"preserve saved lyrics");
      final JSONObject refreshRecord = new JSONObject().put("id",777).put("trackName",t.title).put("artistName",t.artist).put("duration",10).put("syncedLyrics",TEXT);
      check(TEXT.equals(LyricsAuto.automatic(getTargetContext(),t,true,url -> url.contains("/api/v2/search?") ? new JSONArray().put(refreshRecord).toString() : refreshRecord.toString())),"explicit single-song refresh bypasses saved lyrics and sidecar");
      sidecar.delete();
      // Same-audio recovery uses a real resolver stream and isolated library, not title guesses.

      File one=new File(getTargetContext().getFilesDir(),"hash-one.flac"),two=new File(getTargetContext().getFilesDir(),"hash-two.flac");
      Arrays.fill(flac,26,42,(byte)8);
      try {
        try(FileOutputStream out=new FileOutputStream(one)){out.write(flac);}try(FileOutputStream out=new FileOutputStream(two)){out.write(flac);}
        Library.Track peer=track(new JSONObject().put("title","실제 제목").put("artist","HEIZE").put("duration",189410));peer.id="peer";peer.uri=Uri.fromFile(one).toString();peer.lyrics=TEXT;
        Library.Track mislabeled=track(new JSONObject().put("title","틀린 제목").put("artist","HEIZE").put("duration",189410));mislabeled.id="mislabeled";mislabeled.uri=Uri.fromFile(two).toString();
        Library temp=Library.empty(getTargetContext());temp.append(peer);temp.append(mislabeled);
        check(TEXT.equals(LyricsAuto.automatic(getTargetContext(),mislabeled,false,url->{throw new AssertionError("Unexpected network");},temp)),"same-audio renamed duplicate");
      } finally {one.delete();two.delete();}
      if (live) {
        int online = 0;
        java.util.ArrayList<String> failures = new java.util.ArrayList<>();
        for (int i=0;i<cases.length();i++) {
          Library.Track item=track(cases.getJSONObject(i).getJSONObject("local"));
          try {
            String actual=LyricsAuto.remote(item,url->{if(url.contains(Lyrics.BUGS))throw new Lyrics.HttpFailure(429,Lyrics.BUGS,0);return Lyrics.request(url);});
            if (!LyricsAuto.usable(actual,item)) throw new IOException("Invalid lyrics");
            online++;
            Bundle status=new Bundle();status.putString("stream","LIVE PASS "+(i+1)+"/"+cases.length()+" "+item.title+" "+(Lyrics.parse(actual).isEmpty()?"plain":"synced")+"\n");sendStatus(1,status);
          } catch (Exception e) {
            failures.add(item.title+": "+e.getMessage());
            Bundle status=new Bundle();status.putString("stream","LIVE FAIL "+item.title+": "+e.getMessage()+"\n");sendStatus(1,status);
          }
        }
        report.putString("stream","LIVE "+online+"/"+cases.length()+"; "+passed+" offline assertions; failures="+failures+"\n");
        finish(failures.isEmpty()?-1:0,report);return;
      }
      report.putString("stream","PASS "+passed+" assertions; "+cases.length()+" verified recording fixtures; aliases, duration/version/artist guards, plain lyrics, local LRC, preservation, identical audio recovery. No live network requests.\n");finish(-1,report);
    } catch(Throwable e){report.putString("stream","FAIL after "+passed+": "+android.util.Log.getStackTraceString(e));finish(0,report);}
  }
}
