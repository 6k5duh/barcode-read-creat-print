# 코드포켓 · 개발 인수인계

코드포켓은 광고 없이 기기 안에서 바코드를 읽고 만들며, Brother PT-D600(USB OTG)과 Zebra ZT411(USB OTG · 블루투스 SPP)에 라벨을 출력하는 Android 앱이다. 이 문서는 `main`의 **1.22**를 기준으로 한다. 이후 작업을 시작할 때는 현재 버전과 최근 커밋을 먼저 확인한다. [최신 자동 서명 릴리스 APK](https://github.com/6k5duh/barcode-read-creat-print/releases/latest) · [1.22 APK](apk/CodePocket-1.22.apk) · [버전별 APK](apk/) · [앱 버전 및 빌드 설정](app/build.gradle)

코드 읽기·코드 만들기 화면 하단에는 선택한 프린터(PT-D600 / ZT411 USB / ZT411 BT)의 연결 상태와 갱신 버튼이 고정되어 있다. 케이블을 연결·분리하거나 블루투스 기기를 변경한 뒤 **갱신**을 누르면 현재 상태를 다시 읽는다. 프린터 선택, ZT411 블루투스 기기 선택, ZT411 라벨 크기는 우측 상단 톱니바퀴의 **설정**에서 변경한다. 권한, 테이프/용지 상태와 프린터 응답은 출력 시 확인한다.

## 개발 환경과 첫 빌드

- 앱 ID는 `kr.codepocket.app`, 1.22의 `versionCode`는 `23`다. Android 8.0(API 26)부터 실행되며 compile SDK는 35, target SDK는 34다.
- 네이티브 Android Activity와 Java를 사용한다. Android Gradle Plugin 8.7.3, Java 소스 호환성 8, ZXing Core 3.5.3을 사용한다.
- Android Studio에서는 저장소 루트의 `settings.gradle`이 있는 폴더를 연다. Android SDK Platform 35를 설치하고 Gradle JDK를 지정한다.

```sh
git clone https://github.com/6k5duh/barcode-read-creat-print.git
cd barcode-read-creat-print
git log -1 --oneline
./gradlew :app:assembleRelease
```

R8 최적화가 적용된 APK 경로는 `app/build/outputs/apk/release/app-release.apk`이며, `exportApk` 태스크가 `apk/CodePocket-1.22.apk`로 복사한다. `main`에 푸시하면 [GitHub Actions 워크플로우](.github/workflows/release-apk.yml)가 GitHub Secrets의 고정 릴리스 키스토어로 서명해 [GitHub Releases](https://github.com/6k5duh/barcode-read-creat-print/releases/latest)에 APK를 자동 배포하므로, 릴리스 APK를 최초 1회 설치한 이후에는 앱 삭제 없이 덮어쓰기 업데이트할 수 있다. (로컬에서 서명 키 없이 빌드하면 기본 `debug` 키로 폴백된다.)

## 변경할 기능에서 소스 찾기

| 작업 | 시작할 파일과 동작 |
| --- | --- |
| 화면, 설정, 저장 | [MainActivity](app/src/main/java/kr/codepocket/app/MainActivity.java)에서 읽기·만들기 탭, PNG/JPG 저장, 전면 라벨 PDF 저장, USB/블루투스 출력 버튼, 뒤로가기 1초 내 2회 종료 안내를 연결한다. 톱니바퀴의 **설정**에서 [ThemedActivity](app/src/main/java/kr/codepocket/app/ThemedActivity.java)의 화면 모드(시스템·일반·다크), 프린터 선택(PT-D600 / ZT411 USB / ZT411 블루투스), ZT411 블루투스 기기, ZT411 라벨 크기를 관리한다. |
| 판독과 기록 | [ScanActivity](app/src/main/java/kr/codepocket/app/ScanActivity.java)가 카메라 프레임을 전달한다. [ScanDecoder](app/src/main/java/kr/codepocket/app/ScanDecoder.java)는 Data Matrix를 먼저 찾고, 기본 모드에서 다른 형식은 세 프레임 연속으로 값과 종류가 일치할 때 채택한다. 전용 모드는 Data Matrix만 읽는다. |
| 기록 삭제, 출력 및 링크 | [ScanHistory](app/src/main/java/kr/codepocket/app/ScanHistory.java)는 SQLite에 이미지·종류·원문·시각을 저장한다. [HistoryActivity](app/src/main/java/kr/codepocket/app/HistoryActivity.java)는 행 ID로 선택 삭제 및 체크박스 선택 출력·상세 화면 바로 출력(전면 라벨/바코드)을 지원한다. [QrLink](app/src/main/java/kr/codepocket/app/QrLink.java)는 결과와 기록 상세에서 QR 링크를 외부 앱에 전달한다. |
| 코드 생성 | [Symbol](app/src/main/java/kr/codepocket/app/Symbol.java)이 QR, Data Matrix, Code 128, EAN-13, Code 39를 생성한다. 앱의 CODE39FIVE 메뉴는 [Full ASCII Code 39](app/src/main/java/kr/codepocket/app/Extended39.java)로 구현했다. 별표·소문자가 든 값을 다시 읽으려면 Full ASCII 해석을 켠다. 하단 텍스트는 변환 전 입력값이다. |
| 부품 전면 라벨 | [FrontLabel](app/src/main/java/kr/codepocket/app/FrontLabel.java)이 형식 06 원문을 파싱하고 PT-D600용 41 × 24 mm PDF를 만든다. ZT411 선택 시 [PrintJobs](app/src/main/java/kr/codepocket/app/PrintJobs.java)의 전용 41 × 34 mm 레이아웃(상단 Data Matrix + 고딕 굵은 세부 정보 3줄, 하단 전체 폭 큰 S값)으로 미리보기·저장·출력한다. |
| PT-D600 / ZT411 출력 | [D600Raster](app/src/main/java/kr/codepocket/app/D600Raster.java)가 PT-D600용 180 dpi·128도트 래스터를 만들고, [ZebraZpl](app/src/main/java/kr/codepocket/app/ZebraZpl.java)이 Zebra ZT411용 ZPL II(`^GFA`), 90° 회전, `~HI`(DPI 자동 감지)/`~HS` 상태 파싱을 담당한다. [PrintJobs](app/src/main/java/kr/codepocket/app/PrintJobs.java)가 PT-D600(41×24 mm)과 ZT411(41×34 mm) 라벨·바코드 렌더링을 프린터별로 처리하고, [UsbPrintJob](app/src/main/java/kr/codepocket/app/UsbPrintJob.java)이 USB OTG 권한과 블루투스 SPP(RFCOMM) 연결, 프린터 선택/라벨 크기 저장, 단건·일괄 전송 및 완료 응답을 처리한다. ZT411 기본 라벨 크기는 용지 55×41 mm 중 가로 21~55 mm(폭 34 mm, 세로 41 mm, 90° 시계방향 회전)이며 설정에서 수정할 수 있다. |

## 전면 라벨에서 지켜야 할 규칙

자리 번호는 필드 식별자인 `P`, `T` 등을 제외하고 1부터 센다.

| 필드 | 라벨 표시 및 검사 |
| --- | --- |
| P | 2번째 자리 `2/3`은 앞/뒤, 5번째 자리 `1/3`은 좌(LH), `2/4`는 우(RH)다. 마지막 두 글자를 색상 표기로 사용한다. 실제 색상명은 별도로 매핑하지 않는다. |
| T | 앞 6자리 `YYMMDD`에 `20`을 붙여 날짜를 표시하고, 끝 9자리는 제품 식별값으로 그대로 표시한다. |
| S | 정보 문구와 시작선을 맞춰 크게 표시하는 메인 코드다. |
| C | 값이 있으면 방향 접두부 `FL/FR/RL/RR`와 P값 전체를 이어 붙인 결과와 일치해야 한다. |

**LH는 Data Matrix가 오른쪽, RH는 왼쪽**이다. 첫 날짜 줄의 윗선을 Data Matrix에 맞춘다. 스캔 결과 화면의 `␝`, `␞`, `␄`는 제어문자를 보여주기 위한 기호다. 재생성에는 실제 GS(0x1D), RS(0x1E), EOT(0x04)가 들어 있는 원문을 사용한다.

**화면 테마는 저장 및 인쇄 데이터에 영향을 주면 안 된다.** UI의 배경색과 글자색은 테마를 따르지만 코드 이미지와 인쇄용 바탕은 흰색, 인쇄 내용은 검은색이다. 일반 생성 코드의 PT-D600 출력 길이는 30~999 mm 범위에서 코드별 최소 길이를 적용한다. 1차원 코드는 길이에 맞춰 가로로 조정하고, QR과 Data Matrix는 정사각형 셀과 여백을 보존한다.

## 변경 후 확인할 예시

1. 같은 값을 두 번 스캔하고 기록 한 건만 선택 삭제한다. 재실행 후 나머지 한 건의 원문·이미지·종류가 남는지 확인한다.
2. CODE39FIVE에서 `*AbC*`를 만들고 하단 텍스트 표시를 켠다. 미리보기·저장 이미지·출력에서 별표가 보이고, Full ASCII 옵션으로 다시 읽으면 원문이 복원되는지 확인한다.
3. 아래 가상 부품 샘플로 전면 라벨의 PDF와 출력 데이터를 비교한다. Java 문자열에서 역슬래시로 쓴 8진수 이스케이프는 실행 시 실제 제어문자가 된다.

   ```java
   String raw = "[)>\03606\035P83302TEST01ID\035SND10\035T261124TESTANOBR0138\035CRR83302TEST01ID\035\036\004";
   ```

   예상 표기는 `20261124`, `ANOBR0138`, `R/RH`, `ID`, `ND10`이다. Data Matrix는 왼쪽에 있어야 하며, 재판독한 값은 제어문자까지 `raw`와 같아야 한다.
4. 같은 입력으로 테마만 바꿔 저장·출력을 비교한다. PT-D600에서는 USB 권한, 24 mm 테이프 감지, 좌우 배치, 실제 절단 길이와 인쇄 후 재판독까지 확인한다.

1.13까지의 개발 과정에서는 샘플의 PDF 및 USB 전송 데이터 재판독, 테마 선택 로직, APK 서명을 검사했다. 저장소에는 이때 사용한 테스트 하네스가 포함돼 있지 않다. 실물 PT-D600의 출력·절단과 실제 휴대폰에서의 설정 메뉴·외부 앱 전환은 기기 검증이 남아 있다.

## 새 APK 배포

1. 코드 수정이나 기능 추가 후 `app/build.gradle`에서 `versionCode`를 올리고 `versionName`을 정한다. 1.20 다음 업데이트의 버전 코드는 21보다 커야 한다.
2. `:app:assembleRelease`를 빌드하면 R8 최적화가 적용된 APK를 생성하고 `exportApk` 태스크가 자동으로 실행되어 `apk/CodePocket-<versionName>.apk` 파일이 함께 생성·갱신된다. 기존 사용자에게 덮어쓰기 업데이트를 제공하려면 같은 앱 ID와 기존 서명 키로 APK를 빌드한다. 저장소 체크아웃에는 배포용 키나 서명 설정이 포함돼 있지 않으므로 기존 키를 가진 환경에서 서명한다.
3. Android SDK Build Tools의 `apksigner`로 새 APK의 서명과 인증서 지문을 확인한다. 1.13 기준 인증서 SHA-256은 `ff17857a03e8b502ae6f620e92e014443e5e141ff00507a8ecafa1a99f04d4fe`다.

   ```sh
   apksigner verify --verbose --print-certs apk/CodePocket-1.13.apk
   ```

4. 검증한 APK를 기존 파일들과 같은 `apk/CodePocket-<버전>.apk` 경로에 추가하고 대응하는 소스 변경과 함께 GitHub에 커밋·업로드한다. 업로드한 APK를 내려받아 로컬 배포 파일과 바이트가 같은지 확인한다.
