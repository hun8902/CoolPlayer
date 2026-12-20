package com.coolplayer.android;

/** Verified public release-title aliases, scoped to the artist; never matches by title alone. */
final class LyricsCatalog {
  static final String[][] TITLES = {
    {"싸이 (PSY)", "Rock will never die", "Rock will never die"},
    {"RIIZE", "Siren", "Siren"},
    {"싸이 (Psy)", "감동이야 (Feat. 성시경)", "You Move Me (감동이야) (featuring Sung Si-kyung)"},
    {"qwer", "고민중독", "고민중독"},
    {"10cm", "고장난걸까", "Tell Me It's Not a Dream"},
    {"버스커 버스커(Busker Busker)", "꽃송이가", "Bloom"},
    {"싸이 (PSY)", "나팔바지", "Napal Baji (나팔바지)"},
    {"qwer", "내 이름 맑음", "My Name is Malguem (내 이름 맑음)"},
    {"QWER", "눈물참기", "눈물참기"},
    {"BANG YE DAM", "다가가도 될까 (By Your Side)", "By Your Side"},
    {"KIM TAE RAE", "더 바랄게 없죠", "More Than Enough"},
    {"Dori", "떨림", "Heart Flutter"},
    {"헤이즈 (Heize)", "멈춰줘", "Hold Me Back"},
    {"헤이즈 (Heize)", "모든 걸 가르쳐준 사람이니까", "It was all you"},
    {"YOASOBI", "밤을 달리다", "夜に駆ける"},
    {"YOASOBI", "밤을 달리다", "Yoru ni Kakeru"},
    {"YOASOBI", "세븐틴", "セブンティーン"},
    {"YOASOBI", "세븐틴", "Seventeen"},
    {"Kenshi Yonezu", "레몬", "Lemon"},
    {"Kenshi Yonezu", "아이리스 아웃", "IRIS OUT"},
    {"싸이", "마지막 장면", "Last Scene"},
    {"YOASOBI", "모험", "アドベンチャー"},
    {"YOASOBI", "무대에 서서", "舞台に立って"},
    {"헤이즈 (Heize)", "미래일기", "Broken diary"},
    {"YOASOBI", "미스터", "ミスター"},
    {"YOASOBI", "바다의 뜻대로", "海のまにまに"},
    {"싸이 (Psy)", "밤이 깊었네 (Feat. 헤이즈)", "Sleepless (밤이 깊었네) (featuring Heize)"},
    {"YOASOBI", "비리비리", "Biri-Biri"},
    {"YOASOBI", "아이돌", "アイドル"},
    {"YOASOBI", "언데드", "UNDEAD"},
    {"버스커 버스커(Busker Busker)", "여수 밤바다", "Yeosu Night Sea"},
    {"YOASOBI", "용사", "勇者"},
    {"벤", "있을 때 잘할걸", "있을 때 잘할걸"},
    {"BSS", "자꾸만 웃게 돼", "The Reasons of My Smiles"},
    {"버스커 버스커(Busker Busker)", "정말로 사랑한다면", "If you really love me"},
    {"YOASOBI", "좋아해", "好きだ"},
    {"Kim Soo Hyun", "청혼", "Way Home"},
    {"YOASOBI", "축복", "祝福"},
    {"펀치 (Punch)", "아픈 추억은 사랑이 아니었기를", "I Hope the Painful Memories Weren′t Love"},
    {"펀치 (Punch)", "이 밤이 가면 그대 올까요", "Memory"},
  };
  // Stable public recording IDs for providers whose search endpoint can be unavailable.
  // These hints are used only when title, artist and recording duration match.
  static final String[][] BUGS = {
    {"벤", "있을 때 잘할걸", "2775600", "234"},
    {"린", "내 마음은 빛을 닮아", "6221221", "171"},
    {"Sondia", "사랑이 될까요 (Possible Love)", "33277522", "231.613"}
  };
}
