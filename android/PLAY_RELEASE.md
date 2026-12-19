# Google Play 제출 (3.0.0 · 휴대폰 59 · Wear OS 60)

- 프로젝트: CoolPlayer/android
- applicationId: com.coolplayer.android
- GitHub APK 자동 확인·다운로드·설치 코드와 REQUEST_INSTALL_PACKAGES 권한 제거.
- 새 런처 아이콘 적용. R8 코드 최적화/난독화 및 리소스 축소 적용.
- 홈페이지 파일 변경 없음.

## 기존 업로드 키로 서명

Android Studio → Build → Generate Signed App Bundle / APK → Android App Bundle.
이전에 Play에 올린 AAB를 만들 때 사용한 동일한 keystore와 alias를 선택하고 release로 생성합니다.
비밀번호는 Android Studio에 직접 입력합니다.

기존 배포 파일을 보관하고 생성 대상 폴더를 별도로 지정하세요.
이번 작업 중 build/outputs/bundle/release/app-release.aab는 미서명 검사 산출물입니다.
그 파일을 그대로 올리지 말고 위 메뉴로 서명된 AAB를 생성하세요.

## Play Console

내부 테스트의 편집 중인 릴리스에서 서명된 AAB를 업로드하거나 라이브러리에서 추가합니다.
휴대폰용은 app 모듈의 버전 코드 59를 확인합니다. 워치용은 wear 모듈의 버전 코드 60을 별도로 확인합니다. 두 기기에 동일한 서명 계열이 필요합니다.
배포 이력과 충돌하지 않도록 실제 사용한 코드와 대조하세요. 이 저장소에서는 Play Console 배포를 수행하지 않습니다.
첨부 오류는 릴리스에 번들이 포함되지 않았다는 의미이며, 코드 수정만으로 콘솔의 빈 릴리스가 채워지지는 않습니다.

R8 mapping은 AAB의 BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map에 포함됩니다.


## 이번 버전 확인 항목

- 마이크 권한, 사용자 선택 파일, 로컬 녹음과 내보내기, Wi-Fi 음악 재생, Mac 송수신, 워치 연동 동작에 맞춰 개인정보 안내와 스토어 설명을 검토하세요.
- 새 앱을 설치하기 전 기존 앱에서 백업을 내보내세요. 앱 데이터가 있는 기기에는 같은 키로 서명하여 업데이트하세요.
- 디버그 모의 결제는 실제 판매 기능을 포함하지 않습니다. 릴리스의 매니페스트와 DEX에서 모의 결제와 구매 권한이 제외됐는지 확인하세요.
- 실기기에서 녹음 중 화면 이탈, 알림 권한, 문서 공급자별 폴더 접근, 워치 연결 및 해제, 통화 중 오디오 포커스, 차량 모드 영상 해제와 대체 음원 동작을 점검하세요.

- 추가한 dataSync 포그라운드 서비스는 사용자가 시작하는 로컬 오디오 추출과 저장에 사용합니다. Play Console에서 해당 서비스 설명과 시연 자료를 확인하세요.
- 기존 기기의 업그레이드와 새 기기에서의 백업 복원, 문서 권한 재부여, 긴 파일 추출, 충전 조건, 차량과 유선·무선 이어폰 재연결을 확인하세요.
- 디버그 테스트 제공자와 테스트용 영상이 Release에 포함되지 않았는지 확인하세요.
