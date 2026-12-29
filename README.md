# LibreProject — Android Native Full-Suite Office

> **데스크톱 LibreOffice의 모든 기능을 모바일·태블릿·폴더블·DeX 환경에 최적화된 안드로이드 네이티브 아키텍처로 재설계하는 통합 오피스 프로젝트**  
> **Repository**: https://github.com/princebyun/LibreProject.git

---

## 1. 프로젝트 소개 (Overview)

**LibreProject**는 세계적인 오픈소스 오피스 스위트인 **LibreOffice**([`LibreOffice/core`](https://github.com/LibreOffice/core))를 역공학(Reverse-engineering)하여, 안드로이드 플랫폼의 생명주기·입력 방식·메모리 제약·화면 폼팩터에 완벽히 부합하는 네이티브 앱으로 구축하는 프로젝트입니다.

기존 모바일 오피스 뷰어들이 읽기 전용이나 제한적인 텍스트 편집에 머무르거나, 데스크톱 화면을 그대로 축소해 모바일에서 사용하기 어려운 한계를 극복하기 위해 **네이티브 C++20 엔진 브릿지(`LibreOfficeKit` + 불변 `ARGB_8888` `256x256` 타일 렌더링)**와 **100% Jetpack Compose Material 3 Adaptive UI + 동적 `JSDialog` 렌더러**를 결합한 하이브리드 아키텍처를 채택했습니다.

---

## 2. 우리의 목표 (Vision & Goals)

### ① 데스크톱 LibreOffice 100% 기능 동등성 (Full Suite Feature Parity)
6대 핵심 오피스 애플리케이션과 공통 문서 엔진 기능을 안드로이드에서 누락 없이 구현하는 것을 최종 목표로 합니다.

| 앱 모듈 | 구현 목표 기능 범위 |
| :--- | :--- |
| **Writer** (워드 프로세서) | ODF(`.odt`) · OOXML(`.docx`) · RTF · PDF 완벽 조판, 스타일·다단·표·목차·각주/미주, 주석(Comments), 변경 내용 추적(Track Changes / Redline), 문서 비교/병합, 메일 머지 |
| **Calc** (스프레드시트) | `.ods`/`.xlsx`/`.csv` 다중 시트, 수식 입력줄 및 함수 마법사, 셀 범위 선택·자동 채우기(AutoFill), 틀 고정, 피벗 테이블, 조건부 서식, 데이터 유효성 검사, 인플레이스 `chart2` 차트 |
| **Impress** (프레젠테이션) | `.odp`/`.pptx` 슬라이드 편집·재정렬, 마스터 슬라이드, 애니메이션 및 화면 전환, 하드웨어 가속 슬라이드쇼, 외부 디스플레이 연결 시 **듀얼 화면 발표자 콘솔(Presenter Console)** |
| **Draw** (벡터 드로잉) | `.odg`/`.pdf` 벡터 도형, 베지어 곡선, 커넥터, 다중 레이어 관리, 정밀 정렬/배분, 스타일러스 필기 |
| **Math** (수식 편집기) | `.odf`/MathML StarMath 마크업 편집기, 시각적 수식 기호 팔레트, Writer/Impress/Calc 내 **인플레이스(In-Place) OLE 수식 편집** |
| **Base** (데이터베이스) | `.odb` 테이블 그리드·CSV 입출력·순수 Kotlin SQL 쿼리 실행기(`OdbSqlEngine`)·폼·리포트 편집(데스크톱 `.odb` 내 기존 Embedded Firebird/HSQLDB 엔트리는 무손실 보존) |
| **공통 고급 기능** | 비밀번호 암호화 문서 열람/저장, X.509 전자서명(`xmlsecurity`), 시스템 인쇄(`PrintManager`), WebDAV/Nextcloud 오프라인 동기화 및 충돌 사본 비교 |

### ② 모바일과 태블릿·대화면 모두에 최적화된 네이티브 UX
- **스마트폰 (Compact)**: 한 손 조작에 맞춘 하단 컨텍스트 바, `ModalBottomSheet` 인스펙터, 소프트 키보드 상단 밀착 수식·서식 바, 터치 돋보기 루페 및 물방울 선택 핸들, **한글/CJK 조합형 IME 무결성**(`postWindowExtTextInputEvent`).
- **태블릿 · 폴더블 · DeX · 크롬북 (Medium / Expanded)**: 상단 `Tabbed Compact (NotebookBar)` 리본, 우측 상시 도킹 가능 인스펙터 사이드 패널, **안드로이드 순정 멀티윈도우 분할 화면(Split-Screen) 동시 문서 편집**, 하드웨어 키보드 전체 단축키 및 마우스 우클릭 컨텍스트 메뉴.

### ③ 안드로이드 플랫폼급 성능·안정성 표준
- **60/120fps 타일 렌더링 & OOM 방어**: C++ 코어가 `AndroidBitmap_lockPixels`로 불변 `ARGB_8888` `256x256` 타일에 직접 기록하고, 순수 Jetpack Compose Draw-Phase `Canvas`에서 스크롤·핀치 줌 중 리컴포지션 0회를 유지하며 합성.
- **무손실 생명주기 복구**: 외부 SAF(`content://`) 원본을 직접 훼손하지 않고 내부 NVMe 워킹 카피에서 작업하며, Room 세션 저널링을 통해 `lmkd`(메모리 부족 강제 종료)나 네이티브 크래시 이후에도 작업 내용을 자동 복구.
- **Android 15+ 16KB 페이지 정렬 준수**: 모든 네이티브 바이너리(`liblok_bridge.so` 등)에 `-Wl,-z,max-page-size=16384`를 적용해 최신 안드로이드 기기 및 Play Store 정책을 100% 충족.

---

## 3. 레퍼런스 앱 분석 및 출처 (Reference & Attribution)

### 공식 출처
- **레퍼런스 프로젝트**: **LibreOffice**
- **운영 주체**: **The Document Foundation (TDF)** — [https://www.libreoffice.org/](https://www.libreoffice.org/)
- **원본 소스 저장소**: [https://github.com/LibreOffice/core](https://github.com/LibreOffice/core) (공식 미러; 메인 Gerrit: [https://git.libreoffice.org/core](https://git.libreoffice.org/core))

### 레퍼런스 앱(`LibreOffice/core`)의 성격과 핵심 구조
LibreOffice는 OpenOffice.org 코드베이스에서 분기하여 The Document Foundation과 글로벌 커뮤니티가 발전시켜 온 약 700만 라인 이상 규모의 크로스 플랫폼 C++ 오피스 스위트입니다.

- **핵심 도메인 엔진**: `sw`(Writer 조판·`SwDoc`), `sc`(Calc `mdds` 컬럼 그리드·수식), `sd` + `slideshow`(Impress/Draw 벡터·발표), `starmath`(수식), `dbaccess` + `connectivity`(Base 데이터베이스), `chart2`/`svx`/`editeng`(공통 도형·차트·리치텍스트).
- **문서 포맷·보안 엔진**: `xmloff`(ODF), `oox` & `writerfilter`(OOXML `.docx`/`.xlsx`/`.pptx`), `filter`(레거시·PDF 입출력), `xmlsecurity`(암호화·전자서명).
- **모바일·헤드리스 핵심 브릿지**:
  - **`LibreOfficeKit (LOK)`**: 데스크톱 창 루프를 우회해 타일 렌더링(`paintPartTile`), 입력 주입, `.uno:*` 커맨드 디스패치, 비동기 상태 콜백(`LOK_CALLBACK_*`)을 제공하는 C/C++ API.
  - **`vcl/jsdialog`**: 데스크톱의 500개 이상 복합 대화상자(`.ui`)와 사이드바를 JSON 위젯 트리로 직렬화(`LOK_CALLBACK_JSDIALOG`)하고 이벤트를 역전송(`sendDialogEvent`)하는 메커니즘. 본 프로젝트는 이를 Material 3 Compose 위젯으로 실시간 변환함으로써 수백 개 고급 데스크톱 대화상자를 모바일 네이티브 UI로 100% 구현합니다.

> 데스크톱 패턴 → 안드로이드 네이티브 전환 매핑, 좌표계(Twips ↔ Pixel), 상태 관리 규약, 기술 난제 해결 전략의 전체 상세 내용은 **[ARCHITECTURE.md](ARCHITECTURE.md)**를 참고하세요.

---

## 4. 아키텍처 및 모듈 구조 요약

오버엔지니어링(무의미한 패스스루 `UseCase`, 불필요한 1:1 인터페이스, 과도한 마이크로 모듈화)을 배제하고, 빌드 격리와 인플레이스 OLE 복합 편집을 고려한 **12개 Gradle 모듈(+ `build-logic`)** 구조로 구성되어 있습니다.

```text
LibreProject/
├── build-logic/              # 6종 Gradle Convention Plugin (App, Library, Compose, Hilt, NDK, JVM)
├── benchmark/                # 성능 측정 전용 (배포되는 앱에 포함되지 않음)
├── app/                      # 진입점, Hilt 루트, MainActivity(허브) & 멀티윈도우 DocumentActivity
├── core/
│   ├── model/                # 순수 Kotlin JVM 도메인 모델 (Twip, DocumentSession, UnoCommand, JsDialog 등)
│   ├── common/               # Coroutine Dispatchers, Twip <-> Pixel 정밀 변환기
│   ├── designsystem/         # Material 3 Adaptive 테마, 6대 스위트 컬러/아이콘 토큰, 공통 UI 컴포넌트
│   ├── lok-engine/           # [NDK C++20] liblok_bridge.so(16KB 정렬), dlopen LOKit 로더, 우선순위 직렬 큐
│   ├── document-canvas/      # 순수 Compose Draw-Phase Canvas 타일 컴포지터, 무드로잉 LibreInputHostView, ViewportController
│   ├── jsdialog-compose/     # LOK_CALLBACK_JSDIALOG JSON 파서 및 Material 3 동적 위젯 렌더러
│   └── data/                 # Room(최근 문서·크래시 복구 저널), Typed DataStore, SAF WorkingCopy 코디네이터
└── feature/
    ├── home/                 # 문서 허브, 검색/필터, 6대 앱 새 문서 생성, SAF 파일 선택
    ├── suite-editors/        # 컨텍스트 반응형 툴셋 (Writer/Calc/Impress/Draw/Math/Chart)
    ├── editor-shell/         # 통합 문서 편집 워크스페이스, 적응형 크롬, BackHandler 우선순위 체인
    └── base-studio/          # LibreOffice Base(.odb) 전용 데이터베이스 탐색·관리 워크스페이스
```

### 네이티브 엔진 듀얼 런타임 동작 방식 (`:core:lok-engine`)
- **Full LibreOfficeKit 모드 (편집·저장 지원, LibreOffice `26.2.7.3` 고정)**: `scripts/fetch-lok-prebuilt.ps1` / `.sh`로 공식 오픈소스(MPL 2.0) LibreOffice `26.2.7.3` 16KB 정렬 바이너리(`liblo-native-code.so` + 12개 NSS `.so`)와 런타임 에셋(`program/`·`share/`·`unpack/`)을 Git 외부 캐시(`~/.libre-lok-prebuilt/26.2.7.3`)에 수집한 뒤 Release APK를 빌드하면 자동 번들링됩니다. 앱 최초 실행 시 `LokRuntimeAssetUnpacker`가 `assets/unpack/`을 내부 저장소로 전개하고 `fonts.conf` 경로·호환 폰트 별칭을 재작성하며, `NativeLokBridge` + `liblok_bridge.so`가 `libreofficekit_initialize` → `libreofficekit_hook`으로 Full LOK 런타임을 초기화합니다.
- **내장 미리보기(Embedded Preview) 모드**: `--preview-only` / `-PreviewOnly`로 빌드하거나 엔진 바이너리가 없는 개발·CI 환경에서는 문서에서 추출한 텍스트를 Android 텍스트 스택(`EmbeddedPreviewRenderer`)으로 그려 같은 `ARGB_8888` 타일 경로로 표시합니다. 한글·CJK 등 시스템 글꼴이 지원하는 모든 문자가 실제 글리프로 그려지며, 이 모드의 문서는 **읽기 전용**입니다(편집·저장은 Full LibreOfficeKit 모드에서만 가능).

---

## 5. 개발 로드맵 및 현재 진행 현황

상세 작업 이력과 다음 마일스톤 인계 메모는 **[PROGRESS.md](PROGRESS.md)**에서 관리합니다.

- [x] **Milestone 1**: 프로젝트 기반 구축, 12개 모듈 경계 검증, NDK C++20 `liblok_bridge.so`(16KB 정렬) 및 `ARGB_8888` 타일 뷰어·SAF 워킹 카피 파이프라인 완성
- [x] **Milestone 2**: 코어 인터랙티브 편집, 한글/CJK 조합 IME(`LokInputConnection`), 커서·선택 핸들·돋보기, 반응형 서식 바, 자동 저장/복구 및 SAF 원본 저장·PDF/ODF/OOXML 내보내기
- [x] **Milestone 3**: `JSDialog` 동적 Compose 엔진 완성 및 Writer 100% 고급 기능(탐색기, 찾기/바꾸기, 주석, 변경 내용 추적, 문서 비교)
- [x] **Milestone 4**: Calc 스프레드시트 전체 기능(시트 탭, 수식 입력줄, 자동 채우기, 틀 고정, 피벗 테이블, 조건부 서식, `chart2` 차트)
- [x] **Milestone 5**: Impress·Draw·Math 전체 기능(마스터 슬라이드, 애니메이션, 듀얼 화면 발표자 콘솔, 벡터 레이어, StarMath 수식, 인플레이스 OLE 편집)
- [x] **Milestone 6**: Base 스튜디오(`.odb` Kotlin SQL 엔진·원본 무손실 병합), OASIS ODF 1.2 암호화·X.509 전자서명, 시스템 인쇄 및 WebDAV/Nextcloud 충돌 병합 동기화
- [x] **Milestone 7**: 태블릿/폴더블/DeX 멀티윈도우 고도화, 1,000페이지/10만 행 스트레스 튜닝, Play Asset Delivery 패키징 및 최종 릴리즈 검증
- [x] **감사(Audit) 후속 수정**: 묶음 1~4(데이터 무결성·입력·엔진 ABI·UX·기능 연결·아키텍처 준수·대형 파일 분할) 완료 — 이후 작업과 세부 현황은 PROGRESS.md 참고

---

## 6. 빌드 및 검증 방법 (Build & Verification)

### 개발 환경 요구사항
- **JDK**: 17 이상 (`JAVA_HOME` 설정)
- **Android SDK**: `compileSdk = 36`, `minSdk = 26`, `targetSdk = 36`
- **Android NDK**: `27.3.13750724` (`ndk-build` 내장 사용, 별도 CMake 설치 불필요)
- **Gradle**: Wrapper `8.14.3` 포함 (`./gradlew` / `.\gradlew.bat`)

### 검증 및 무점유 Release APK 빌드 명령어
> **빌드 정책**: 별도 요청이 없는 한 디버그 APK(`:app:assembleDebug` / `app-debug.apk`)는 생성하지 않습니다. 아래 무점유 빌드 스크립트는 **NDK `clang++` 직접 16KB 컴파일 → Quiet Release APK 패키징 → 16KB ELF·v2 서명 검증 → `dist-apk/` 복사 → Gradle 데몬 즉시 종료(`--stop`) 및 전 모듈 `build/`·`.gradle/`·`.kotlin/` 자동 정리**까지 일괄 수행하여 Linux 서버·ARM64 터미널 디스크/RAM 점유를 최소화합니다.

**1) Windows PowerShell**
```powershell
# 아키텍처 모듈 의존성 경계 및 전체 단위 테스트
.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest

# [최초 1회] LibreOfficeKit 26.2.7.3 16KB 정렬 프리빌트 수집 (Git 외부 캐시, SHA-256·16KB 자동 검증)
powershell -ExecutionPolicy Bypass -File scripts/fetch-lok-prebuilt.ps1 -AbiList arm64-v8a

# Full-LOK 무점유 Release APK 빌드 (dist-apk/ 출력 + 완료 즉시 데몬·캐시 자동 정리, 프리빌트 원본 보존)
powershell -ExecutionPolicy Bypass -File scripts/build-android-apk.ps1 -Release -AbiList arm64-v8a

# (선택) Play Store용 듀얼 ABI Release AAB 또는 읽기 전용 미리보기 전용 APK
powershell -ExecutionPolicy Bypass -File scripts/fetch-lok-prebuilt.ps1 -AbiList arm64-v8a,x86_64
powershell -ExecutionPolicy Bypass -File scripts/build-android-apk.ps1 -Release -Aab
powershell -ExecutionPolicy Bypass -File scripts/build-android-apk.ps1 -Release -PreviewOnly
```

**2) Linux 서버 / ARM64 Linux 터미널 (Android AVF VM 포함)**
> ARM64 Linux(`aarch64`)에서는 `qemu-user-static` + `amd64` 런타임(`libc6:amd64`, `libstdc++6:amd64`, `zlib1g:amd64`, `libtinfo6:amd64`) 위에 공식 Android SDK 36·NDK `27.x`를 배치하면, `scripts/build-android-apk.sh`가 `/mnt/shared`(`virtiofs`) 감지 시 네이티브 `ext4`(`/home/droid/libre-build`)로 자동 스테이징하고 `ndk-build`의 `aarch64` 차단을 우회해 NDK `clang++`로 직접 빌드한 뒤 캐시와 데몬을 즉시 정리합니다.

```bash
# [최초 1회] LibreOfficeKit 26.2.7.3 16KB 정렬 프리빌트 수집 (Git 외부 ~/.libre-lok-prebuilt/26.2.7.3)
bash scripts/fetch-lok-prebuilt.sh --abi arm64-v8a

# Full-LOK 무점유 Release APK 빌드 (dist-apk/ 출력 + 완료 즉시 데몬·캐시 자동 정리)
bash scripts/build-android-apk.sh --release --abi arm64-v8a

# (선택) 듀얼 ABI Release AAB 또는 읽기 전용 미리보기 전용 APK
bash scripts/fetch-lok-prebuilt.sh --abi arm64-v8a,x86_64
bash scripts/build-android-apk.sh --release --aab
bash scripts/build-android-apk.sh --release --preview-only
```

**3) 선택적 Release v2 서명 설정 (Git 비추적)**
- 저장소 루트의 `keystore.properties` 또는 Linux 서버 `/home/droid/.libre-signing/keystore.properties`에 아래 형식으로 배치하면 자동으로 v2 서명 및 `apksigner.jar verify` 검증을 수행합니다(미배치 시 `*-release-unsigned.apk` 생성).
```properties
storeFile=/home/droid/.libre-signing/libre-release.keystore
storePassword=<KEYSTORE_PASSWORD>
keyAlias=<KEY_ALIAS>
keyPassword=<KEY_PASSWORD>
```

---

## 7. 라이선스, 상표권 및 오픈소스 컴플라이언스 (License & Legal Notice)

본 프로젝트는 오픈소스 오피스 스위트인 LibreOffice를 레퍼런스 및 네이티브 코어 연동 대상으로 삼고 있으므로, **소스 코드 라이선스 의무**와 **상표권 정책**을 아래와 같이 엄격히 구분하여 준수합니다.

### 7.1 레퍼런스(`LibreOffice/core`)의 라이선스 구조
- **주 라이선스 — Mozilla Public License Version 2.0 (MPL 2.0)**: `LibreOffice/core`의 대부분 코드는 **MPL 2.0** 라이선스로 배포됩니다. MPL 2.0은 **파일 단위 약한 카피레프트(File-level Copyleft)** 성격을 지니며, MPL 2.0으로 라이선스된 원본 파일을 수정하여 배포할 경우 해당 수정된 파일의 소스 코드를 동일하게 MPL 2.0으로 공개해야 합니다.
- **듀얼 라이선스 및 하위 컴포넌트**: LibreOffice의 신규 기여 코드는 주로 **MPL 2.0 / LGPLv3+ (GNU Lesser General Public License v3 or later)** 듀얼 라이선스를 따르며, 내부 서드파티 모듈에는 Apache 2.0, MIT, BSD, IPL/IDPL(Firebird) 등 다양한 오픈소스 라이선스가 혼재되어 있습니다.

### 7.2 본 프로젝트(`LibreProject`)의 모듈 경계 및 준수 원칙
MPL 2.0의 **Larger Work(결합 저작물) 조항(Section 3.3)**과 LGPLv3 동적 링크 요건을 법적으로 투명하게 충족하기 위해 모듈 경계를 물리적으로 분리했습니다.

| 영역 | 대상 모듈 / 아티팩트 | 라이선스 준수 및 공개 의무 |
| :--- | :--- | :--- |
| **코어 연동 및 파생 네이티브 계층** | `liblo-native-code.so` 및 패치된 `LibreOffice/core` 소스, `:core:lok-engine` 내 MPL 2.0 헤더/C++ 파생 코드 | **MPL 2.0 (및 해당 시 LGPLv3+) 적용.** 바이너리 배포 시 수정·컴파일에 사용된 해당 C++/JNI 소스 코드 접근 경로(예: 공개 Git 저장소 또는 소스 아카이브)와 MPL 2.0 라이선스 전문, 원저작자 고지를 반드시 제공해야 합니다. |
| **독자 작성 안드로이드 네이티브 UI·데이터 계층** | `:app`, `:core:model`, `:core:common`, `:core:designsystem`, `:core:document-canvas`, `:core:jsdialog-compose`, `:core:data`, `:feature:*` | `LibreOffice/core` 소스 코드를 직접 복사하지 않고 독자 설계·작성한 Kotlin/Compose 코드입니다. MPL 2.0 파일과 물리적으로 분리되어 있어 프로젝트 정책에 따라 독립 오픈소스(예: MPL 2.0 / Apache 2.0) 또는 별도 라이선스를 선택할 수 있습니다. *(단, LGPLv3 전용 모듈을 정적 링크하지 않고 `.so` 동적 라이브러리로 분리 유지해야 합니다.)* |
| **번들 호환 폰트 및 서드파티 라이브러리** | Liberation / Carlito / Caladea / Noto / 나눔글꼴(SIL OFL 1.1), AndroidX · Kotlin · Coroutines · Hilt · Room(Apache 2.0) | 배포 시 앱 내 **설정 → 오픈소스 라이선스 고지** 화면에 모든 포함 라이브러리와 폰트의 저작권 표시 및 라이선스 전문을 수록해야 합니다. 특히 SIL OFL 1.1 폰트는 단독 유료 판매가 금지되며 폰트 원본 파일명/Reserved Font Name 규정을 준수해야 합니다. |

### 7.3 상표권 고지 및 비공식 프로젝트 명시 (Trademark Disclaimer)
- **"LibreOffice"** 및 **"The Document Foundation"** 명칭과 관련 공식 로고·아이콘은 **The Document Foundation (TDF)**의 등록 상표이며, 소스 코드의 오픈소스 라이선스(MPL 2.0)와는 별개로 TDF 상표 정책([Trademark Policy](https://wiki.documentfoundation.org/TDF/Policies/Trademark_Policy))에 의해 보호됩니다.
- **비제휴 고지**: 본 프로젝트(`LibreProject`)는 The Document Foundation과 공식적인 제휴, 후원, 보증 또는 승인 관계가 없는 독립 개발 프로젝트입니다.
- **브랜딩 준수 사항**:
  1. 본 앱의 공식 배포명, 패키지 ID(`com.libreproject.app`), 앱 아이콘, 스토어 스크린샷 및 마케팅 자료에는 The Document Foundation의 공식 로고나 `"LibreOffice"` 공식 앱으로 오인될 수 있는 명칭을 사용하지 않습니다.
  2. 문서나 설명에서 `"LibreOffice"`를 언급할 때는 오직 호환성·레퍼런스 출처·기술적 연동 설명 목적(Nominative Fair Use)으로만 표기하며, 항상 The Document Foundation의 등록 상표임을 함께 밝힙니다.

> *면책 고지: 본 섹션은 오픈소스 엔지니어링 관점의 아키텍처 컴플라이언스 가이드이며, 실제 상용 스토어 출시 또는 기업 배포 전에는 최종 포함되는 바이너리(특히 `liblo-native-code.so` 빌드 시 활성화된 외부 라이브러리 목록과 Firebird/폰트 팩 구성)에 대해 법률 전문가의 최종 검토를 권장합니다.*
