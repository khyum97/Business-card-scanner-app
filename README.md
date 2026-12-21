# 명함첩 (Cardfolio)

<p align="center">
  <strong>인터넷 권한 없이 100% 기기 안에서 동작하는 한국어 안드로이드 명함 스캐너 · 관리 앱</strong>
</p>

<p align="center">
  <img alt="Version" src="https://img.shields.io/badge/version-1.2.0-006D5B" />
  <img alt="Platform" src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026--36)-3DDC84" />
  <img alt="Language" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF" />
  <img alt="Offline" src="https://img.shields.io/badge/Network-100%25%20Offline-094D43" />
  <img alt="License" src="https://img.shields.io/badge/License-AGPL--3.0-blue.svg" />
</p>

명함 촬영·불러오기부터 **네 모서리 투시 보정 → 2패스 한글 OCR → 하이브리드 항목 분류 → 숫자 대조 검증 → 연락처(휴대폰·Google·삼성 계정) 저장 → 내 명함 QR 공유 → 암호화 오프라인 백업**까지, 모든 처리를 외부 서버 없이 스마트폰 안에서 끝내는 명함첩 앱입니다.

---

## 목차

- [예시 화면](#예시-화면)
- [주요 기능](#주요-기능)
- [차별화 기능 (v1.0.8 ~ v1.2.0)](#차별화-기능-v108--v120)
- [개인정보 보호 및 권한 설계](#개인정보-보호-및-권한-설계)
- [기술 스택](#기술-스택)
- [APK 설치 안내](#apk-설치-안내)
- [빌드 방법 (Windows)](#빌드-방법-windows)
- [프로젝트 구조](#프로젝트-구조)
- [테스트](#테스트)
- [라이선스 및 서드파티 고지](#라이선스-및-서드파티-고지)

---

## 예시 화면

<sub>*아래 화면은 실제 개인 정보가 아닌 가상 데이터로 촬영한 `v1.2.0` 예시 화면입니다.*</sub>

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/01-library.png" width="180" alt="명함첩 목록" /><br /><sub><b>명함첩 목록</b><br />태그 · 로고색 점 · 원탭 전화</sub></td>
    <td align="center"><img src="docs/screenshots/04-color-filter.png" width="180" alt="로고색 필터" /><br /><sub><b>로고색 · 위치 필터</b><br />색상 계열 &amp; 영역 검색</sub></td>
    <td align="center"><img src="docs/screenshots/02-detail.png" width="180" alt="명함 상세" /><br /><sub><b>명함 상세</b><br />한/영 병기 · 태그 · 색상 배지</sub></td>
    <td align="center"><img src="docs/screenshots/03-my-card.png" width="180" alt="내 명함 QR" /><br /><sub><b>내 명함 QR</b><br />공개 범위 프리셋 (전시회용)</sub></td>
    <td align="center"><img src="docs/screenshots/05-settings.png" width="180" alt="설정" /><br /><sub><b>설정</b><br />AI 보조 · 태그 관리 · 백업</sub></td>
  </tr>
</table>

---

## 주요 기능

- **명함 스캔 및 투시 보정 (앞면 · 뒷면)**
  - 카메라 촬영 또는 사진 불러오기 후 OpenCV로 네 모서리를 자동 감지합니다.
  - 드래그 확대경으로 꼭짓점을 세밀하게 조절하고, 90° 회전·`90 × 50` 명함 비율 보정·뒷면 추가/교체/삭제를 지원합니다.
- **레이아웃 기반 2패스 온디바이스 한글 OCR**
  - Google ML Kit Korean OCR과 OpenCV 전처리(확대 · CLAHE 대비 보정 · 언샤프 · 어두운 명함 자동 반전)를 결합해 명함 인쇄 문구를 두 번 읽습니다.
  - `OcrLayout`이 노이즈 제거, 라벨 결합, 다단(컬럼) 분리를 수행해 읽는 순서를 바로잡습니다.
- **규칙 + 선택형 AI 하이브리드 항목 분류**
  - 전화번호·팩스·이메일·URL 등 정형 항목은 규칙으로 먼저 추출하고, 이름·회사·부서·직함처럼 애매한 문구만 내장 오프라인 AI(`multilingual-e5-small` INT8 ONNX)가 보조 분류합니다.
  - AI 모델이 없는 환경에서는 자동으로 규칙 기반 모드로 동작하며, 설정에서 AI 보조 분류를 끄고 켤 수 있습니다.
  - 띄어쓰기가 섞인 국내 번호·팩스(`052-00 00- 99 0` 등)도 분류 후 정규화하고, 한글/영문 이름·직함을 별도 칸으로 분리 저장합니다.
  - 각 입력 칸 오른쪽 `▼` 드롭다운으로 인식 후보를 한 번에 채우거나, 왼쪽 지우기 버튼으로 비울 수 있습니다.
- **선택형 연락처 저장 및 보호**
  - **명함첩에만 저장 / 휴대폰 연락처 / 허용된 Google 계정 / 삼성 계정 / 연락처 앱에서 선택**을 지원하며, 기본 저장 위치를 설정할 수 있습니다.
  - 앱이 만든 연락처라도 외부 앱에서 먼저 수정된 경우(`RawContacts.VERSION`) 덮어쓰지 않고 보호합니다.
- **내 명함 QR 및 `.vcf` 파일 공유**
  - UTF-8 vCard 3.0 기반 QR 코드(전체 화면 확대·PNG 공유)와 `.vcf` 파일을 내보냅니다.
  - 개인 메모·사진·만남 태그·인식 원문은 공유 데이터에 절대 포함되지 않습니다.

---

## 차별화 기능 (v1.0.8 ~ v1.2.0)

| # | 기능 | 설명 |
| --- | --- | --- |
| ① | **숫자 대조창** | 전화번호·팩스·이메일 옆 아이콘을 누르면 인쇄 원본의 해당 줄을 확대하고 두 OCR 패스가 다르게 읽은 자리만 강조해 오발신을 예방합니다. (`O`↔`0`, `I`/`l`↔`1`, `Tel`↔`TEL` 오경고 억제) |
| ② | **뒷면 · 초성 검색** | `ㄱㅁㅅ 판금`처럼 한글 초성·혼합 초성(`김ㅁㅅ`), `+82`/`0` 교차 번호, 메모·뒷면 취급 품목·태그를 한 번에 검색하고 일치 출처 배지(`[태그]`, `[뒷면]`, `[원문]`, `[메모]`)를 보여 줍니다. |
| ③ | **대표번호 동료 구분** | 같은 회사 대표번호를 쓰는 사람을 동일인으로 덮어쓰지 않고 내선·이름 기준으로 동료로 구분해 저장 시 확인창과 상세 화면 `"같은 대표번호 동료"` 목록을 제공합니다. |
| ④ | **승진 · 이직 전후 보기** | 동일인의 새 명함을 저장할 때 바뀐 항목만 체크해 반영할 수 있으며(이전 메모 합치기 명시적 선택), 기존 명함은 사진·원문을 유지한 채 이력(`prev_card_id`)으로 안전하게 보관됩니다. |
| ⑤ | **로고색으로 찾기** | 배경을 제외한 대표 로고·띠 색상(11개 계열)과 위치(`상단`/`하단`/`왼쪽`/`오른쪽`/`중앙`)를 추출해 팔레트 필터로 찾을 수 있습니다. 기존 명함도 백그라운드에서 자동 분석됩니다. |
| ⑥ | **내 명함 공개 범위 프리셋** | `전체` / `전시회용` / `거래처용` / `최소 정보` 칩으로 QR·`.vcf`·미리보기에서 내보낼 항목을 즉시 전환합니다. |
| ⑦ | **암호화 오프라인 백업 (`.cfbak`)** | `PBKDF2WithHmacSHA256`(210,000회) + **256 KiB 청크 단위 `AES-256-GCM`** 스트리밍 AEAD로 명함·사진·태그·이력·설정을 잠급니다. 인증 통과 전에는 평문을 열지 않으며, 기존 명함을 유지하는 비파괴 병합 복원을 지원합니다. |
| ⑧ | **만남 맥락 1초 태그 & 관리** | 명함당 최대 10개 태그(쉼표/`#` 다중 추가), 기본 7종 + 나만의 재사용 태그(최대 30개) 추가·삭제(`+ 태그 추가`, `설정 → 만남 태그 관리`), 목록 필터 칩과 초성 검색을 지원합니다. |

---

## 개인정보 보호 및 권한 설계

| 항목 | 동작 |
| --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | `AndroidManifest.xml`에서 `tools:node="remove"`로 **완전 제거** (외부 자동 전송 없음) |
| `android:allowBackup` | `false` 및 `data_extraction_rules.xml`로 클라우드 자동 백업·기기 전송 차단 |
| `READ_CONTACTS`, `WRITE_CONTACTS` | 연락처 계정 조회·직접 저장·수정 시에만 선택적으로 요청 |
| 카메라 · 사진 선택 | 시스템 카메라 인텐트 및 Android Photo Picker 사용 (전체 갤러리 상시 권한 불필요) |
| 암호화 백업 파일 (`.cfbak`) | 앱 자체는 오프라인이지만, 사용자가 SAF에서 클라우드 드라이브를 직접 저장 위치로 고를 경우 암호화된 `.cfbak` 파일이 해당 위치에 저장됩니다. 기기별 `ContactRef`는 백업·복원에서 항상 제외됩니다. |

---

## 기술 스택

- **UI / 아키텍처**: Kotlin, Jetpack Compose, Material 3, ViewModel, Coroutines
- **이미지 보정 · 색 분석**: OpenCV `4.14.0`, AndroidX ExifInterface, 자체 HSV 로고색 추출기(`CardAccent`)
- **OCR · 분류**: Google ML Kit Text Recognition Korean `16.0.1`, ONNX Runtime Android `1.32.0`, 자체 순수 Kotlin `SentencePieceTokenizer`
- **QR · 연락처 · 저장소**: ZXing Core `3.5.4`, Android SQLite (`DB_VERSION = 5`, v1→v5 무손실 증분 마이그레이션), ContactsContract
- **암호화 백업**: 표준 `javax.crypto` (`PBKDF2WithHmacSHA256` + 청크 스트리밍 `AES-256-GCM`) 및 자체 엄격 JSON 파서(`MiniJson`)

---

## APK 설치 안내

- **설치 안내 페이지 (QR 코드 포함)**: <https://khyum97.github.io/Business-card-scanner-app/> *(GitHub Pages 활성화 시)*
- **최신 APK 직접 다운로드 (고정 주소)**: <https://github.com/khyum97/Business-card-scanner-app/releases/latest/download/Cardfolio.apk>

1. 위 링크에서 `Cardfolio.apk`를 내려받습니다(Android 8.0 이상, `arm64-v8a` / `x86_64`, 약 191 MB).
2. 다운로드 알림 또는 **내 파일 → 다운로드**에서 `Cardfolio.apk`를 탭합니다.
3. 안내에 따라 **출처를 알 수 없는 앱 설치 허용**을 켠 뒤 설치합니다.
   - 기존에 다른 서명 키로 빌드한 앱이 설치되어 있다면 기존 앱 삭제 후 설치해야 합니다(삭제 전 필요하면 `.cfbak` 백업을 권장합니다).

---

## 빌드 방법 (Windows)

### 준비 사항

- **JDK 17** (`C:\Program Files\Eclipse Adoptium\jdk-17*` 또는 `JAVA_HOME`)
- **Android SDK** (`ANDROID_HOME` 또는 `%LOCALAPPDATA%\Android\Sdk`)
  - Platform: `android-36`
  - Build-Tools: `35.0.0` (16KB 페이지 정렬 검증 시 `36.0.0`도 사용 가능)
- *(선택)* **로컬 오프라인 AI 모델 에셋**
  - 용량 문제(100 MB 초과)로 모델 가중치는 Git 저장소에 포함되지 않습니다.
  - `%LOCALAPPDATA%\CardfolioDev\ml-assets\ml\` 경로에 `model.onnx`, `e5_unigram.bin`, `labels.json`을 두면 자동으로 APK에 포함되며, 없으면 규칙 기반 모드로 동작합니다.

### 빌드 명령

```bat
build-apk.bat --help    :: 옵션 안내
build-apk.bat --check   :: JDK, Android SDK 36, Build-Tools, Gradle 환경 확인
build-apk.bat           :: 단위 테스트 + R8 릴리스 APK 빌드·서명·16KB 정렬 검증
build-apk.bat --ci      :: 종료 전 사용자 입력 대기 없이 실행
```

- 산출물: `dist\Cardfolio.apk` 및 무결성 해시 `dist\Cardfolio.apk.sha256`
- 로컬 서명 키(`cardfolio.p12`)와 DPAPI 보호 비밀번호(`password.dpapi`)는 저장소 외부인 `%LOCALAPPDATA%\CardfolioDev\signing\`에 생성·보관됩니다.
- Gradle 프로젝트 캐시는 `%LOCALAPPDATA%\CardfolioDev\project-cache\`에 생성됩니다.

---

## 프로젝트 구조

```text
app/src/main/java/kr/co/cardfolio/
├── MainActivity.kt               # 진입점, 카메라/사진 선택/SAF 백업 파일 런처
├── CardModel.kt                  # 상태 관리, 스캔·백업·태그·이력·로고색 백필 조율
├── core/                         # 순수 Kotlin 도메인 로직 (JVM 단위 테스트 가능)
│   ├── CardFields.kt             # 명함 데이터 모델
│   ├── Entry.kt                  # 저장 엔트리 (태그, 이력 링크, 로고색 메타데이터)
│   ├── CardParser.kt             # 규칙 + 하이브리드 명함 항목 파싱
│   ├── OcrLayout.kt              # OCR 노이즈 제거 · 라벨 결합 · 다단 정렬
│   ├── FragmentClassifier.kt     # 분류기 인터페이스 및 하이브리드 병합기
│   ├── CardVerify.kt             # 숫자 대조창 토큰 정렬 · 오경고 억제
│   ├── CardHistory.kt            # 승진·이직 전후 비교 및 이력 체인 탐색
│   ├── CardColor.kt              # HSV 로고·띠 색상 및 위치 분류
│   ├── CardBackup.kt             # .cfbak 청크 스트리밍 암호화 · 복원 · MiniJson
│   ├── Library.kt                # 검색(초성/+82/뒷면/태그), 동료 판정, 공개 범위, ContextTags
│   ├── VCard.kt                  # UTF-8 vCard 3.0 인코더
│   └── QrCode.kt                 # ZXing QR 매트릭스 생성
├── ml/
│   ├── OnnxCardClassifier.kt     # 오프라인 ONNX 추론 래퍼
│   └── SentencePieceTokenizer.kt # 순수 Kotlin Unigram 토크나이저
├── scan/
│   ├── CardScanner.kt            # OpenCV 모서리 감지 · 투시 보정 · 2패스 ML Kit OCR
│   ├── CardColorExtractor.kt     # 96px 축소 썸네일 기반 로고색 추출
│   └── Quad.kt                   # 사각형 꼭짓점 기하 연산
├── data/
│   ├── CardStore.kt              # SQLite DB v5 (v1→v5 무손실 마이그레이션, 트랜잭션 복원)
│   └── ContactBook.kt            # ContactsContract 조회·저장·VERSION 충돌 보호
└── ui/
    ├── LibraryPage.kt            # 목록 · 초성/뒷면/태그/로고색 필터 · 태그 추가
    ├── CropPage.kt               # 확대경 모서리 보정 화면
    ├── EditPage.kt               # 확인·수정 · 숫자 대조창 · 승진·이직 비교창 · 태그 선택
    ├── DetailPage.kt             # 상세 · 동료 목록 · 승진·이직 이력 · 인라인 태그 편집
    ├── MinePage.kt               # 내 명함 · 공개 범위 프리셋 · QR/.vcf 공유
    ├── SettingsPage.kt           # 기본 저장 · AI 토글 · 태그 관리 · 암호화 백업/복원
    └── Design.kt                 # 공통 테마 및 컴포넌트
```

---

## 테스트

`build-apk.bat` 실행 시 아래 순수 JVM 단위 테스트(`89개`)가 함께 실행됩니다.

| 테스트 파일 | 수량 | 검증 범위 |
| --- | ---: | --- |
| `CardParserTest.kt` | 31 | 한글/영문 이름·직함·회사·주소·전화·팩스·이메일 파싱 |
| `VCardTest.kt` | 12 | vCard 3.0 규격, UTF-8 75바이트 폴딩, 메모 제외 |
| `BackupAndTagsTest.kt` | 9 | 청크 AES-GCM 왕복·변조 거부·경로 탐색 차단·동료 병합·유니코드·태그 |
| `CardVerifyAndSearchTest.kt` | 9 | 대조창 유사 문자 억제, 초성·뒷면 검색, 동료 구분, 공개 범위 |
| `OcrLayoutTest.kt` | 8 | 다단 분리, 띄어쓰기 번호·팩스 추출 |
| `LibraryTest.kt` | 6 | 중복 감지, 다이얼 정규화, 계정 기본값 |
| `HistoryColorTagsTest.kt` | 5 | 승진·이직 비교/순환 거부, HSV 색상 추출, 프리셋 관리, 백업 이력 왕복 |
| `HybridClassifierTest.kt` | 5 | 규칙+AI 병합 로직 |
| `QuadTest.kt` | 3 | 꼭짓점 순서·회전·투시 보정 |
| `QrRoundTripTest.kt` | 1 | 긴 한글 주소 포함 QR 생성·복원 왕복 |

실기기 계측 테스트(`app/src/androidTest/`): `AppFlowTest`, `ContactsTest`, `ScannerTest`, `OnnxClassifierTest`, `StoreTest` (DB v1→v5 / v3→v5 증분 마이그레이션 및 JPEG 비공유 검증).

---

## 라이선스 및 서드파티 고지

이 프로젝트의 자체 소스 코드는 **[GNU Affero General Public License v3.0 (AGPL-3.0)](LICENSE)** 와 **[Section 7 추가 예외 조항 (`LICENSE-EXCEPTION.md`)](LICENSE-EXCEPTION.md)** 으로 배포됩니다.

- `LICENSE` 원문은 수정하지 않았습니다.
- **비공개 수정 · 서비스 방지**: 본 앱의 소스코드를 수정해 배포하거나 네트워크 서비스 형태로 제공하는 경우, AGPL-3.0 조건에 따라 수정된 소스 코드를 동일한 라이선스로 공개해야 합니다.
- **Google ML Kit 결합 예외 (Section 7)**: [`LICENSE-EXCEPTION.md`](LICENSE-EXCEPTION.md)를 통해 독점 바이너리 SDK인 Google ML Kit 및 Google Play Services, Android 플랫폼 런타임과의 결합·빌드·APK/AAB 배포를 명시적으로 허용합니다.
- **외부 기여 안내**: 별도 명시가 없는 한 본 저장소에 제출된 기여(PR 등)도 `AGPL-3.0 + LICENSE-EXCEPTION.md` 조건으로 라이선스됩니다.
- 본 앱은 다음 서드파티 구성 요소를 의존성으로 사용합니다(각 구성 요소는 자체 라이선스 조건을 따릅니다):

| 구성 요소 | 라이선스 |
| --- | --- |
| AndroidX / Jetpack Compose / Material 3 | Apache License 2.0 |
| OpenCV (`org.opencv:opencv:4.14.0`) | Apache License 2.0 |
| ZXing Core (`com.google.zxing:core:3.5.4`) | Apache License 2.0 |
| ONNX Runtime Android (`1.32.0`) | MIT License |
| `multilingual-e5-small` *(선택적 로컬 에셋, 저장소 미포함)* | MIT License |
| Google ML Kit Text Recognition Korean (`16.0.1`) | Google ML Kit / Play Services 약관 *(Section 7 예외 대상)* |

> **참고**: Google ML Kit SDK(`com.google.mlkit:text-recognition-korean`)와 Google Play Services는 독점 배포 라이브러리로 AGPL-3.0 적용 대상이 아니며, 본 저장소는 [`LICENSE-EXCEPTION.md`](LICENSE-EXCEPTION.md)의 Section 7 추가 허가를 통해 결합·재배포 충돌을 해소합니다.
