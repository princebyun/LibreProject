# LibreProject Android Native Architecture (`ARCHITECTURE.md`)

> **문서 목적**: 오픈소스 오피스 스위트 레퍼런스인 [`LibreOffice/core`](https://github.com/LibreOffice/core)를 역공학하여, 데스크톱 수준의 **100% 기능 동등성(Feature Parity)**과 **모바일(스마트폰)·대화면(태블릿/폴더블/DeX/Chromebook) 네이티브 UX 및 생명주기 최적화**를 동시에 달성하기 위한 전체 아키텍처, 모듈 경계, 데이터 흐름 및 수직 슬라이스 구현 설계서입니다.

---

## 1. 확인 및 결정 필요 사항 (Assumptions & Open Questions)

첨부된 레퍼런스(`LibreOffice/core`)와 목표 범위만으로 확정할 수 없는 비즈니스·인프라·정책적 의사결정 항목입니다. 후속 구현이 지연되지 않도록 각 항목에 **본 설계서가 채택한 기본 권장안(Default Assumption)**을 함께 명시합니다.

| ID | 확인 필요 질문 (Open Question) | 아키텍처 영향 범위 | 본 문서의 기본 권장안 (Default Assumption) |
| :--- | :--- | :--- | :--- |
| **Q1** | **투입 개발 인원 규모 및 C++/NDK 전담 인력 유무는 어떠한가?** *(요청서 내 인원 수치 미기재)* | Gradle 멀티 모듈 세분화 수준, C++ 코어 직접 빌드 vs 프리빌트 AAR 소비 파이프라인 | **안드로이드 엔지니어 4~6명(또는 병렬 코딩 에이전트) + NDK 빌드 파이프라인 관리 1명** 규모를 기준으로 설계한다. 일상적인 Kotlin/Compose 빌드 속도를 해치지 않도록 C++ 코어는 프리빌트 네이티브 아티팩트(`liblo-native-code.so`)로 분리 캐싱하고, 전체 모듈은 실익이 입증된 **12개 모듈(+ `build-logic`)**로 제한한다. |
| **Q2** | **오픈소스 라이선스(MPL 2.0) 공개 범위 정책은 무엇인가?** | 네이티브 브릿지 모듈과 상용/독자 UI·클라우드 모듈의 물리적 분리 구조 | `LibreOffice/core`는 파일 단위 카피레프트인 **MPLv2**를 따른다. C++/JNI 연동 계층(`:core:lok-engine`)과 코어 패치 소스는 MPLv2 공개가 용이하도록 격리하고, 순수 Kotlin UI·클라우드 동기화 모듈은 독립 라이선스 유지가 가능하도록 헤더/소스 경계를 분리한다. |
| **Q3** | **Google Play 배포 시 AAB 용량 제한(기본 200MB) 및 지원 ABI 정책은?** | 번들 폰트, 다국어 리소스, Base 내장 DB 엔진의 동적 모듈 분리 여부 | **64비트 전용(`arm64-v8a` 필수, 에뮬레이터·크롬북용 `x86_64` ABI Split)**으로 빌드한다. 핵심 5대 편집기(Writer/Calc/Impress/Draw/Math)는 기본 설치에 포함하고, **Base(Firebird 엔진), 확장 호환 폰트 팩, 오프라인 도움말**은 **Play Asset Delivery(On-Demand/Install-Time)**로 분리 로드할 수 있게 에셋 경로를 추상화한다. |
| **Q4** | **LibreOffice Base(`.odb`)의 외부 DB 드라이버 및 레거시 HSQLDB 지원 정책은?** | `.odb` 테이블/쿼리 편집 및 데스크톱 호환성 범위 | 현행 `:feature:base-studio` + `:core:data`는 순수 Kotlin SQL 엔진(`OdbSqlEngine`)과 `.odb` 패키지 내 `database/tables_data.json`·`content.xml` 직접 병합 방식을 사용하며, 데스크톱 `.odb`에 포함된 Embedded Firebird/HSQLDB 엔트리는 손상시키지 않고 바이트 단위로 보존한다. |
| **Q5** | **문서 내 매크로(StarBasic, Python 등) 및 확장 기능(`.oxt`) 실행 보안 정책은?** | 샌드박스 권한 제어, 스크립트 런타임 번들링 범위 | **매크로를 실행하지 않는다.** 번들 엔진에 문서 매크로 실행에 필요한 `ScriptProtocolHandler`·`SfxMacroLoader`가 없어 실행 경로가 없고, 앱에도 매크로 화면을 두지 않는다(2026-12-22 결정, `PROGRESS.md` R10-19). 문서 안의 매크로(`Basic/`)는 지우지 않고 그대로 보존한다. |
| **Q6** | **클라우드/원격 저장소 연동 인증 및 오프라인 편집 충돌(Conflict) 해결 기준은?** | 백그라운드 동기화 큐, 토큰 갱신 및 파일 병합 UX | OS에 설치된 타 클라우드 앱(Google Drive, OneDrive, Dropbox 등)은 **Android SAF(`Storage Access Framework`)**를 1차 표준으로 위임한다. 직접 연결하는 **WebDAV / Nextcloud(OAuth2·App Password)**는 Android Keystore 암호화 저장소로 토큰을 관리하며, 오프라인 편집 후 원격 `ETag` 불일치 발생 시 **자동 덮어쓰기를 금지하고 `충돌 사본(Conflict Copy)` 별도 생성 후 `.uno:CompareDocuments`(문서 비교) 화면으로 연결**한다. |

---

## 2. 레퍼런스 핵심 분석 및 안드로이드 전환 매핑

### 2.1 `LibreOffice/core` 핵심 아키텍처 해체

`LibreOffice/core`는 약 700만 라인 이상의 C++ 코드로 구성된 통합 오피스 엔진이며, 모든 문서 유형이 공통 인프라(`UNO`, `sfx2`, `svx`, `vcl`) 위에서 동작합니다.

1. **문서 도메인 코어 (6대 애플리케이션 + 공통 드로잉/차트)**
   - **Writer (`sw`)**: `SwDoc` 및 `SwNodes` 트리 기반 복합 페이지 조판, 단락/문자/페이지 스타일, 다단 레이아웃, 표, 각주/미주, 목차/색인, 변경 내용 추적(Redline), 메일 머지.
   - **Calc (`sc`)**: `ScDocument` 및 `mdds`(`multi_type_vector`) 컬럼 메모리 블록 기반 대규모 그리드, 수식 계산기, 피벗 테이블(`ScDPObject`), 조건부 서식, 데이터 유효성 검사, 행/열 그룹화 및 시트 보호.
   - **Impress & Draw (`sd` + `slideshow`)**: 마스터 슬라이드/페이지, 레이어, 벡터 도형/베지어 곡선/커넥터, 커스텀 애니메이션, 화면 전환 효과, 발표자 콘솔.
   - **Math (`starmath`)**: StarMath 마크업 언어 및 MathML 파서, 시각적 수식 조판 및 OLE 인플레이스 객체 임베딩.
   - **Base (`dbaccess` + `connectivity`)**: `.odb` 패키지 내 테이블 스키마, SQL 쿼리 빌더, 폼(Form) 및 리포트(Report) 구동.
   - **공통 객체 엔진 (`svx`, `editeng`, `chart2`, `filter`, `oox`, `xmlsecurity`)**: 2D/3D 도형 편집, 차트 생성/편집, ODF·OOXML(`.docx`/`.xlsx`/`.pptx`)·RTF·PDF 양방향 필터, 문서 암호화 및 X.509 전자서명.
2. **헤드리스/모바일 브릿지 계층 (`LibreOfficeKit` & `vcl/jsdialog`)**
   - **`LibreOfficeKit (LOK)`**: 무거운 데스크톱 창 관리자를 우회하여 문서 로드, 타일 비트맵 렌더링(`paintPartTile`), 입력 주입(`postMouseEvent`, `postWindowExtTextInputEvent`), 명령 디스패치(`postUnoCommand`), 비동기 상태 콜백(`LOK_CALLBACK_*`)을 제공하는 C/C++ 브릿지.
   - **`vcl/jsdialog` (100% 기능 달성의 핵심 열쇠)**: LibreOffice 내부의 약 500개 이상 고급 대화상자(단락 상세 설정, 피벗 테이블 구성, 조건부 서식 규칙, 인쇄 옵션 등)와 사이드바 패널을 데스크톱 픽셀 창으로 그리는 대신 **구조화된 JSON 위젯 트리로 직렬화(`LOK_CALLBACK_JSDIALOG`)하고 액션 이벤트를 역주입(`sendDialogEvent`)하는 메커니즘**.

### 2.2 데스크톱 패턴의 안드로이드 네이티브 재해석 원칙

데스크톱 GUI(`VCL` 다중 플로팅 윈도우, 3단 메뉴바+툴바, 마우스 호버 전제 조작, 종료 시 저장 확인 블로킹 모달)를 모바일 화면에 그대로 복제하면 사용성과 안정성이 모두 무너집니다. 이를 다음과 같이 안드로이드 네이티브 패러다임으로 재설계합니다.

| `LibreOffice/core` 레퍼런스 요소 | 데스크톱 동작 특성 | 안드로이드 네이티브 대응 컴포넌트 / 패턴 | 전환 설계 근거 |
| :--- | :--- | :--- | :--- |
| **`desktop` (`soffice.bin` 단일 데몬 + 다중 창)** | 단일 프로세스가 모든 열린 문서 창과 생명주기를 독점 관리 | `MainActivity`(허브) + 멀티 태스크 지원 `DocumentActivity`(`FLAG_ACTIVITY_NEW_DOCUMENT` + `MULTIPLE_TASK`) + 프로세스 내 싱글톤 `LokEngineGateway` | 태블릿/폴더블/DeX에서 **안드로이드 순정 분할 화면(Split-Screen)으로 두 문서를 나란히 동시 편집**할 수 있으면서, 단일 프로세스 제약이 있는 `lok::Office` C++ 인스턴스를 안전하게 공유 |
| **`vcl` 오프스크린 렌더링 & 뷰포트** | OS 네이티브 창 DC에 직접 전체 화면 드로잉 | **순수 Jetpack Compose Draw-Phase `Canvas`(`Modifier.clipToBounds()`, 불변 네이티브 힙 `ARGB_8888` `256x256` 타일 `ImageBitmap` 컴포지터)** + **무드로잉(`setWillNotDraw(true)`) `LibreInputHostView`**(한글 IME·하드웨어 키·D&D·Magnifier 전담) + 상단 **Compose 투명 오버레이**(커서, 물방울 핸들, 셀 포커스, 주석 핀) | 120Hz 스크롤/핀치 줌 중 Compose Recomposition을 0회로 유지하면서 `AndroidView` 드로잉 인터롭·클리핑 누수·오버레이 1프레임 지연·OEM HWUI 검은 화면 깨짐을 원천 차단 |
| **메뉴바 + 리본(`NotebookBar`) + 우측 `Sidebar`** | 상단 고정 다단 툴바와 상시 노출 도킹 사이드바 | **`WindowSizeClass` 기반 적응형 크롬**:<br>• **Compact(폰)**: 하단 컨텍스트 바 + `ModalBottomSheet` 인스펙터 + 키보드 상단 보조 스트립<br>• **Expanded(태블릿)**: 상단 `Tabbed Compact` 바 + 우측 도킹 `SidePane` | 스마트폰 한 손 조작성 확보 및 태블릿/외장 모니터 연결 시 데스크톱급 생산성 즉시 전환 |
| **500+ 고급 VCL 대화상자 (`.ui` 파일)** | 마우스 클릭 전제의 다중 탭 모달 윈도우 | **2-Track 하이브리드 UI**:<br>1) **상위 20% 고빈도 기능**: 전용 네이티브 Compose 시트/바<br>2) **하위 80% 전문 설정**: `LOK_CALLBACK_JSDIALOG` JSON을 해석하는 **Compose 동적 `JSDialogRenderer`** | 수백 개 고급 대화상자를 수동 재구현할 때 발생하는 기능 누락을 방지하여 **100% 기능 동등성**을 달성하면서도 픽셀 스트리밍 대신 Material 3 네이티브 터치 위젯으로 렌더링 |
| **인플레이스 OLE 편집 (`sfx2` ViewShell 전환)** | Writer 문서 내 표(Calc)·수식(Math)·차트 더블클릭 시 내부 툴바 즉시 교체 | `LOK_CALLBACK_CONTEXT_CHANGED` 및 활성 컨텍스트 기반 **플러그인 툴셋 동적 스위칭 (`:feature:suite-editors`)** | 별도 액티비티 이동 없이 동일 뷰포트 안에서 Writer → Math/Chart/Calc 도구모음이 즉시 전환되어 데스크톱과 동일한 복합 문서 편집 경험 제공 |
| **키보드 입력 & 마우스 선택 (`SalFrame`)** | 물리 키코드 전달 및 1px 단위 마우스 드래그 | 커스텀 `LokInputConnection`(`BaseInputConnection`) 한글/CJK 조합 브릿지 + 터치 돋보기(Magnifier)·물방울 선택 핸들 + 스타일러스(`TOOL_TYPE_STYLUS`) 판서/호버 + 하드웨어 단축키 매핑 | 안드로이드 소프트 키보드의 **한글 자소 분리 버그 원천 차단**(`postWindowExtTextInputEvent` 활용) 및 손가락 가림 현상 해소 |
| **파일 락(`.~lock.#`) & 종료 시 저장 확인 모달** | 창 닫기 버튼 클릭 시 동기 블로킹 다이얼로그 표시 | **SAF Working-Copy 샌드박스** + 유휴 디바운스/백그라운드 전환(`onStop`) 시 **자동 체크포인트 저널링(Room)** + `WorkManager` 비동기 원본 반영 | 안드로이드 `lmkd`(메모리 부족 프로세스 강제 종료) 상황에서도 데이터 유실 0% 보장 및 `content://` 스트림 임의 탐색(Seek) 한계 극복 |
| **`Impress` 듀얼 모니터 발표자 콘솔** | OS 디스플레이 확장 API로 슬라이드쇼와 노트 분리 | Android **`DisplayManager` + `Presentation` API** (외부 HDMI/무선 미라캐스트 화면에 슬라이드쇼 출력, 기기 화면에 노트·타이머·레이저 포인터 표시) | 태블릿/스마트폰을 프로젝터에 연결했을 때 데스크톱 Impress 발표자 콘솔과 100% 동일한 발표 경험 제공 |

---

## 3. 핵심 기술 스택 및 아키텍처 의사결정 (ADR 요약)

### 3.1 표준 기술 스택

| 영역 | 채택 기술 | 선정 이유 |
| :--- | :--- | :--- |
| **언어 및 빌드** | Kotlin 2.1+, C++20 (NDK r27+), AGP 8.7+, Gradle Convention Plugins | 최신 K2 컴파일러 성능 확보 및 Android 15+ **16KB 메모리 페이지 정렬(`-Wl,-z,max-page-size=16384`)** 필수 정책 대응 |
| **UI 및 적응형 레이아웃** | Jetpack Compose, Material 3 (`window-size-class`) | 스마트폰·폴더블(힌지 인식)·태블릿·크롬북 레이아웃을 단일 선언형 코드베이스로 대응 |
| **문서 렌더링 엔진** | `LibreOfficeKit` JNI + 순수 Compose Draw-Phase `Canvas` + 불변 네이티브 힙 `ARGB_8888` `ImageBitmap` 타일 | 네이티브 C++ 조판 결과를 JVM 힙 밖 네이티브 메모리에 직접 기록하고, Compose `Canvas` draw 단계에서 100% 클리핑 격리 상태로 60~120fps 무깜빡임·동일 프레임 합성 |
| **비동기 및 동시성** | Kotlin Coroutines & Flow + 단일 스레드 `LokCommandDispatcher` | LibreOffice 코어의 `SolarMutex` 스레드 안전성 보장 및 메인 스레드 ANR 원천 차단 |
| **DI (의존성 주입)** | Dagger Hilt | 컴파일 타임 그래프 검증, `ActivityRetainedComponent` 및 `WorkManager` 통합 표준화 |
| **로컬 저장소 및 백그라운드** | Room (세션 저널·최근 문서·템플릿 인덱스), Proto DataStore (앱/에디터 설정), WorkManager (원격 동기화·대용량 내보내기) | 타입 안전성 보장 및 OS 백그라운드 실행 제약 준수 |
| **시스템 통합** | SAF (`DocumentsContract`/`ContentResolver`), AndroidX `PrintHelper`/`PrintDocumentAdapter`, `DisplayManager` | 안드로이드 표준 파일 권한, 시스템 인쇄 스풀러, 외부 디스플레이 출력 완벽 호환 |

### 3.2 핵심 아키텍처 의사결정 기록 (ADR)

- **ADR-01: 순수 Kotlin 문서 엔진 재작성 기각 및 `LibreOfficeKit` 하이브리드 채택**
  - *결정*: 문서 파싱·조판·수식 계산·필터링은 C++ `LibreOffice/core`(`liblo-native-code.so`)에 100% 위임하고, 안드로이드 계층은 뷰포트 합성·입력 중계·적응형 UI·파일 생명주기 관리에 집중한다.
  - *근거*: ODF/OOXML 규격과 수십 년간 축적된 조판 예외 규칙을 Kotlin으로 재작성하면 100% 호환성 달성이 불가능하다. 반면 코어의 상태 변화를 `LOK_CALLBACK_*` 단방향 스트림으로 수신하면 엔진 정합성과 네이티브 UX를 모두 얻을 수 있다.
- **ADR-02: 고빈도 뷰포트 상태와 저빈도 UI 크롬 상태의 이원화 (Zero-Recomposition Canvas)**
  - *결정*: 줌 배율, 스크롤 오프셋, 타일 텍스처 행렬은 `RenderThread`와 공유되는 경량 `ViewportController`에서 처리하고, 툴바 토글·시트 목록·대화상자 트리만 Compose `UiState`로 발행한다.
  - *근거*: 매 프레임 변하는 스크롤 좌표를 Compose `StateFlow`에 태우면 전체 에디터 크롬이 매 프레임 리컴포지션되어 프레임 드랍과 발열이 발생한다.
- **ADR-03: 무의미한 클린 아키텍처 보일러플레이트 배제 (Pragmatic Layering)**
  - *결정*: 단순 위임만 수행하는 `UseCase` 클래스와 교체 가능성이 없는 1:1 `Repository` 인터페이스를 만들지 않는다. 인터페이스는 네이티브 JNI 경계(`LokEngineGateway`)와 외부 파일/클라우드 입출력 경계(`DocumentOriginConnector`)에만 정의하여 JVM 단위 테스트 시 Fake 주입에 활용한다.
  - *근거*: 대규모 오피스 기능 구현에서 불필요한 추상 계층은 파일 수만 3배로 늘리고 디버깅 추적성을 저해한다.
- **ADR-04: 순수 Compose Draw-Phase `Canvas` 타일 컴포지터 + 무드로잉 `LibreInputHostView` + 불변 `ARGB_8888` 타일 채택 (2026-12-15 2차 개정)**
  - *결정*: 문서 타일 합성을 `AndroidView(View.onDraw)` 대신 **순수 Jetpack Compose Draw-Phase `Canvas`(`Modifier.clipToBounds()`)**로 수행한다. 캐시된 불변 네이티브 힙 `ARGB_8888` `Bitmap`을 `CachedTile` 생성 시 O(1) 무복사 `ImageBitmap`으로 래핑해 보관하고(`bitmap.recycle()` 미호출로 네이티브 페인트·HWUI RenderThread 경합 원천 차단), `viewportRevision`·`tileRevision`을 오직 `Canvas` draw 단계에서만 읽어 **ADR-02(리컴포지션 0회)**를 유지한다. `AndroidView`는 전혀 그리지 않는(`setWillNotDraw(true)`) 투명 `LibreInputHostView`로 축소해 한글 IME(`LokInputConnection`)·하드웨어 키·드래그 앤 드롭·`Magnifier`만 전담한다.
  - *근거*: `SurfaceView`는 별도 SurfaceFlinger 레이어/투명 구멍과 `BLASTBufferQueue` 불일치를 유발했고, `AndroidView(View.onDraw)` 역시 Compose `AndroidViewHolder`의 `setForceUseOldLayers(true)` + `graphicsLayer(clip = false)` 인터롭 및 `canvas.drawColor()` 무클리핑·오버레이 1프레임 지연으로 실기기 태블릿 편집 화면 깨짐과 상단 헤더 메뉴 침범을 일으켰다. 순수 Compose Draw-Phase `Canvas` 전환으로 타일·선택 영역·Calc 헤더가 단일 Compose 패스·단일 클리핑 경계(`clipToBounds()`)에서 동일 프레임에 합성되어 검은 화면과 헤더 침범이 구조적으로 불가능해진다.

### 3.3 번들 엔진 UI 리소스 제약과 UNO 대화상자 정책 (ADR-05, 2026-12-18)

- **사실**: 프리빌트 `LibreOfficeKit 26.2.7.3`(`~/.libre-lok-prebuilt/26.2.7.3/assets/share/config/soffice.cfg`)에는 `.ui` 레이아웃이 **9개뿐**이다 — `simpress/ui/{annotation,tabviewbar}.ui`, `swriter/ui/{annotation,hfmenubutton,inforeadonlydialog,pbmenubutton}.ui`, `svt/ui/{scrollbars,tabbuttons,tabbuttonsmirrored}.ui`. 따라서 VCL 대화상자(글꼴·단락·페이지·표 속성·정렬·필터·조건부 서식·유효성·차트 유형·전환·애니메이션·서명·매크로 등)와 사이드바 덱은 **어떤 경로로도 열리지 않는다**(LOK가 `.ui`를 찾지 못해 무반응 또는 JSDialog 빈 트리).
- **결정(ADR-05)**: 대화상자를 여는 UNO 명령은 앱에서 **보내지 않는다**. 단일 진실 공급원은 `:core:model`의 `UnoCommandPolicy.RULES` 표이다. 이 표는 명령마다 대화상자 여부(`dialog`)와 함께 문서에 주는 영향(`effect`), 읽기 전용 문서 허용 여부(`allowedReadOnly`)를 한 줄로 정한다. 표에 없는 명령은 "내용을 바꾸고, 대화상자를 열지 않고, 읽기 전용에서는 막는" 명령으로 본다.
  - `UnoDialogUse.ALWAYS`: 인자와 무관하게 대화상자/덱만 여는 명령(`.uno:FontDialog`, `.uno:DataSort`, `.uno:SlideChangeWindow`, `.uno:Signature` 등).
  - `UnoDialogUse.WITHOUT_ARGS`: 인자 없이 보내면 대화상자를 열지만, 인자를 채우면 직접 실행되는 명령(`.uno:InsertTable{Columns,Rows}`, `.uno:InsertSymbol{Symbols}`, `.uno:InsertBookmark{Bookmark}`, `.uno:AssignLayout{WhatLayout}`, `.uno:Protect{Protect}`, `.uno:Insert{Name,Index}` 등).
- **3중 방어**:
  1. UI(메뉴 카탈로그·인스펙터 덱·툴바 스트립)에서 해당 진입점을 제거하거나, 값을 모으는 **네이티브 Compose 대화상자**(`:feature:suite-editors` `NativeInsertDialogs.kt` — 표 삽입, 하이퍼링크(`.uno:SetHyperlink`), 특수 문자, 책갈피)와 인자 있는 명령으로 대체한다. Impress 레이아웃은 덱 대신 `WhatLayout` 칩, 슬라이드 번호는 `.uno:InsertPageField`, Calc 시트 보호는 `ToggleCalcSheetProtection` 인텐트를 쓴다.
  2. `EditorViewModel.executeUno`는 정책에 걸리는 명령을 엔진에 보내지 않고 `ShowError(editor_error_dialog_unavailable)`로 사용자에게 알린다.
  3. `DefaultLokEngineGateway.postUnoCommand`가 최종적으로 무음 차단한다(어떤 호출 경로도 엔진에 도달하지 못함).
- **회귀 방지**: `UnoCommandPolicyTest`, `UnoContractTest.everyCommandWithARuleExistsInTheEngine`(표의 오타 검사), `LibreMenuCatalogTest.noMenuItemSendsADialogTheBundledEngineCannotBuild`(전 패밀리 메뉴 검사), `NativeInsertCommandsTest.everyBuiltCommandPassesTheDialogPolicy`, `DefaultLokEngineGatewayTest`. 새 UNO 진입점을 추가할 때는 대화상자 여부와 문서 변경 여부를 확인해 `UnoCommandPolicy` 표에 반영해야 한다.
- **키와 누름 (2026-12-23)**: 엔진 안의 단축키와 셀 단추도 번들에 없는 화면을 열 수 있고, 이때 앱이 종료될 수 있다(추정). UNO 명령이 아니어서 위 표로는 막히지 않으므로 `:core:document-canvas`가 막는다. 키는 `LokKeyMapping.opensUnbundledUi`와 `LokInputController`, 셀 단추는 `CalcCellButtons`가 맡는다.
- **해제 조건**: 향후 `.ui` 전체(`soffice.cfg/*/ui`)를 포함한 엔진 빌드로 교체하면 JSDialog(`:core:jsdialog-compose`) 경로로 데스크톱 대화상자를 다시 열 수 있다. 그때 `UnoCommandPolicy` 표의 `dialog` 값을 비우고 위 진입점을 복원한다.

### 3.4 수식 문서(`.odf`)는 앱이 보관하고 엔진은 보여 주기만 한다 (ADR-06, 2026-12-22)

- **사실**: LibreOfficeKit은 독립 수식 문서를 지원하지 않는다. `getDocumentType`이 `OTHER`를 돌려주고, `doc_saveAs`는 `OTHER`를 항상 거부하며, 타일도 그리지 못한다. Writer 문서 **안에** 든 수식은 정상으로 그린다.
- **결정**: `.odf`의 내용은 `:core:lok-engine`의 `FormulaDocument`가 보관하고 직접 저장한다. 화면과 PDF에는 수식 하나를 담은 한 쪽짜리 임시 `.odt`를 만들어 엔진에 **읽기 전용**으로 연다. 임시 파일은 엔진이 연 직후 지운다.
- **규칙**: `.odf`의 수식은 `LokEngineGateway.setFormulaMarkup`으로만 바꾼다. 게이트웨이는 `.odf` 세션으로 온 터치·키·UNO 명령을 버리고, 엔진 콜백은 다시 그리기와 문서 크기만 전달한다(임시 문서의 "수정됨" 상태가 실제 문서의 상태를 덮어쓰지 않게 함). 다른 문서 안의 수식은 지금처럼 `.uno:ConfigName`으로 바꾼다.
- **열지 않는 문서**: 엔진이 `OTHER`로 분류하는 나머지 문서(다른 프로그램이 암호화한 `.odf` 등)는 빈 화면 대신 오류로 알린다.

---

## 4. Gradle 모듈 구조 및 의존성 규칙

### 4.1 모듈 디렉토리 트리

기능 응집도, C++/NDK 빌드 캐시 격리, 인플레이스 OLE 복합 편집 지원, 동적 에셋 분리 기준을 모두 만족하는 **12개 모듈(+ `build-logic`, 성능 측정 전용 `benchmark`)** 구조입니다.

```text
LibreProject/
├── build-logic/                  # Gradle Convention Plugins (Android Library, Compose, Hilt, NDK 16KB 정렬 공통화)
├── benchmark/                    # Macrobenchmark 성능 측정 (배포되는 앱에 포함되지 않음)
├── app/                          # 앱 진입점, Hilt 루트 그래프, MainActivity & DocumentActivity 호스트, 글로벌 인텐트 라우팅
├── core/
│   ├── model/                    # [Pure Kotlin] 도메인 값 객체(Twip, UnoCommand), 문서 메타데이터, 선택 영역·JSDialog 모델
│   ├── common/                   # Coroutine Dispatchers, Result 확장, 로거, 단위 변환기 (Twip <-> Px)
│   ├── lok-engine/               # [NDK/JNI 격리] liblo-native-code.so 바인딩, LokCommandDispatcher, 우선순위 작업 큐, 세션 매니저
│   ├── document-canvas/          # 순수 Compose Draw-Phase 타일 컴포지터, 불변 ARGB_8888 타일 풀, 무드로잉 LibreInputHostView(한글 IME·하드웨어 키·D&D·Magnifier), 선택/Calc 헤더 오버레이
│   ├── jsdialog-compose/         # LOK_CALLBACK_JSDIALOG JSON 파서 및 Material 3 Adaptive 동적 위젯 렌더러
│   ├── data/                     # SAF WorkingCopy 샌드박스, Room(세션 복구 저널/최근 파일/템플릿), DataStore, WebDAV 동기화, 인쇄/PDF 내보내기
│   └── designsystem/             # Material 3 Adaptive 테마, 반응형 툴바 프레임(BottomBar/NotebookBar), 도킹 패널, 컬러피커, 아이콘셋
└── feature/
    ├── home/                     # 문서 허브(최근 문서/즐겨찾기/검색), 6대 앱 템플릿 생성기, SAF·클라우드 계정 브라우저, 설정
    ├── editor-shell/             # 공통 문서 편집 워크스페이스 프레임, 탐색기(Navigator), 찾기/바꾸기, 주석·변경추적, 전자서명·암호화 시트
    ├── suite-editors/            # 컨텍스트 반응형 도메인 툴셋 (writer/, calc/, impress/, draw/, math/, chart/ 서브패키지 구성)
    └── base-studio/              # LibreOffice Base(.odb) 전용 워크스페이스 (테이블 그리드, SQL 쿼리 에디터, 폼/리포트 실행기)
```

> **왜 Writer/Calc/Impress/Draw/Math를 별도 `:feature:*` 모듈 5개로 쪼개지 않고 `:feature:suite-editors`로 통합했는가?**
> LibreOffice는 **Writer 문서 안에 삽입된 Calc 표, Chart2 차트, Math 수식을 더블클릭하면 화면 전환 없이 그 자리에서 즉시 해당 도구의 툴바·수식줄·컨텍스트 메뉴로 교체되는 인플레이스 OLE 편집**을 핵심 기능으로 제공합니다. 이를 5개 피처 모듈로 쪼개면 상호 참조나 무거운 중계 모듈이 발생하므로, `:feature:suite-editors` 내부의 명확한 도메인 패키지(`writer`, `calc`, `impress`, `draw`, `math`, `chart`)가 공통 `ContextualDeckContributor` 계약을 구현하여 `:feature:editor-shell`에 플러그인되도록 설계했습니다. 반면 워크스페이스 구조 자체가 다중 객체 트리(테이블·쿼리·폼·리포트)이고 Firebird 에셋 분리 대상인 **Base만 `:feature:base-studio`로 독립**시켰습니다.

### 4.2 모듈별 역할 및 허용 의존성 명세

| 모듈명 | 유형 | 핵심 책임 | 의존 허용 대상 모듈 |
| :--- | :--- | :--- | :--- |
| `:app` | `com.android.application` | 앱 초기화, 파일 열기(`ACTION_VIEW`) 인텐트 처리, 멀티윈도우 Activity 호스팅 | 모든 `:feature:*`, `:core:*` |
| `:core:model` | `kotlin-jvm` | Android 의존성이 전혀 없는 순수 도메인 모델 및 불변 상태 타입 | 없음 (최하위 루트) |
| `:core:common` | `com.android.library` | 코루틴 디스패처 주입 토큰, 에러 매핑, 좌표 변환 유틸리티 | `:core:model` |
| `:core:designsystem` | `com.android.library` | 적응형 레이아웃 스캐폴드, 공통 UI 컴포넌트, 아이콘/테마 | `:core:model` |
| `:core:lok-engine` | `com.android.library` (NDK) | C++ JNI 브릿지, `SolarMutex` 직렬화 디스패처, 콜백 스트림 발행, 네이티브 메모리 트림 | `:core:model`, `:core:common` |
| `:core:document-canvas` | `com.android.library` | GPU 타일 컴포지터, 터치/줌 매트릭스, 한글 조합 `InputConnection`, 커서/선택 핸들 레이어 | `:core:model`, `:core:common`, `:core:designsystem`, `:core:lok-engine` |
| `:core:jsdialog-compose` | `com.android.library` | LibreOffice `JSDialog` JSON 스키마를 네이티브 Compose 모달/사이드패널로 실시간 렌더링 | `:core:model`, `:core:common`, `:core:designsystem` |
| `:core:data` | `com.android.library` | Working Copy 입출력, Room 저널링, 자동 저장 코디네이터, WebDAV/SAF 동기화, 시스템 인쇄 | `:core:model`, `:core:common`, `:core:lok-engine` |
| `:feature:home` | `com.android.library` | 시작 허브, 최근 문서, 템플릿 갤러리, 원격 연결 관리, 환경 설정 | `:core:model`, `:core:common`, `:core:designsystem`, `:core:data` |
| `:feature:suite-editors` | `com.android.library` | Writer/Calc/Impress/Draw/Math/Chart 전용 툴바, 수식 입력줄, 시트 탭, 슬라이드쇼·발표자 콘솔 | `:core:model`, `:core:common`, `:core:designsystem`, `:core:jsdialog-compose`, `:core:document-canvas`, `:core:data` |
| `:feature:editor-shell` | `com.android.library` | 통합 문서 편집기 호스트, 상태 동기화 `EditorViewModel`, 공통 패널(주석/변경추적/탐색기), 뒤로가기 제어 | `:feature:suite-editors`, `:core:model`, `:core:common`, `:core:designsystem`, `:core:jsdialog-compose`, `:core:document-canvas`, `:core:data`, `:core:lok-engine` |
| `:feature:base-studio` | `com.android.library` *(또는 Dynamic Feature)* | `.odb` 데이터베이스 대시보드, 테이블/쿼리 디자이너, 폼/리포트 런타임 호스트 | `:feature:editor-shell`, `:core:model`, `:core:common`, `:core:designsystem`, `:core:jsdialog-compose`, `:core:data`, `:core:lok-engine` |
| `:benchmark` | `com.android.test` | 앱 시작·문서 열기·스크롤 측정. 설치된 앱을 밖에서 재며, 어떤 모듈도 이 모듈을 참조하지 않음 | `:core:common`(구간 이름만) |

### 4.3 의존성 방향 그래프 및 참조 금지 규칙

```mermaid
flowchart TD
    APP[":app"] --> HOME[":feature:home"]
    APP --> SHELL[":feature:editor-shell"]
    APP --> BASE[":feature:base-studio"]
    APP --> SUITE[":feature:suite-editors"]

    BASE --> SHELL
    BASE --> DATA[":core:data"]
    BASE --> LOK[":core:lok-engine"]
    BASE --> DS[":core:designsystem"]
    SHELL --> SUITE

    HOME --> DATA
    HOME --> DS

    SHELL --> CANVAS[":core:document-canvas"]
    SHELL --> JSD[":core:jsdialog-compose"]
    SHELL --> DATA
    SHELL --> LOK

    SUITE --> CANVAS
    SUITE --> JSD
    SUITE --> DATA
    SUITE --> DS

    CANVAS --> LOK
    CANVAS --> DS
    JSD --> DS
    DATA --> LOK

    LOK --> COMMON[":core:common"]
    COMMON --> MODEL[":core:model"]
    DS --> MODEL
    BENCH[":benchmark"] --> COMMON
```

**필수 참조 금지 규칙 (Gradle `verifyModuleDependencies` 강제 사항)**:
1. **네이티브 포인터 유출 금지**: C++ 메모리 주소(`Long` 타입 `lokDocumentPtr`, `lokViewPtr`)는 `:core:lok-engine` 패키지 내부(`internal`)로 철저히 은닉하며, 상위 모듈에는 오직 불변 식별자인 `SessionId`와 `ViewId`만 노출한다.
2. **역방향 및 순환 참조 금지**: `:core:*` 모듈은 어떤 경우에도 `:feature:*`나 `:app`을 참조할 수 없으며, `:feature:home`과 편집기 피처(`:feature:editor-shell`, `:feature:base-studio`) 간 직접 참조를 금지한다(화면 이동은 `:app`의 타입 안전 네비게이션 계약으로 연결).
3. **UI 계층의 직접 파일/네이티브 스레드 접근 금지**: `:feature:*`의 ViewModel이나 Composable에서 `ContentResolver` 스트림을 직접 열거나 JNI 함수를 직접 호출하는 것을 금지한다.

---

## 5. 핵심 도메인 모델 및 데이터 레이어 설계

### 5.1 핵심 Kotlin 도메인 모델 시그니처 (`:core:model`)

LibreOffice 코어는 문서 내부 좌표를 **Twip**($1\text{ Twip} = \frac{1}{1440}\text{ inch} = \frac{1}{20}\text{ pt}$) 단위로 다루고, 안드로이드는 화면 **Pixel / Dp** 단위로 다루므로 원시 `Int`/`Float` 혼용으로 인한 좌표 버그를 막기 위해 `@JvmInline value class`를 표준으로 사용합니다.

```kotlin
package com.libreproject.core.model

@JvmInline value class SessionId(val value: String)
@JvmInline value class ViewId(val value: Int)
@JvmInline value class DocumentUri(val raw: String)

/** LibreOffice 내부 물리 좌표 단위 (1/1440 inch) */
@JvmInline value class Twip(val value: Long)

data class TwipRect(
    val x: Twip,
    val y: Twip,
    val width: Twip,
    val height: Twip,
)

/** 6대 오피스 애플리케이션 분류 */
enum class DocumentFamily {
    WRITER, CALC, IMPRESS, DRAW, MATH, BASE
}

/** LOK_CALLBACK_CONTEXT_CHANGED 에 대응하는 현재 커서/선택 편집 문맥 */
enum class EditingContext {
    DEFAULT,
    WRITER_TEXT,
    WRITER_TABLE,
    CALC_CELL,
    CALC_PIVOT,
    SLIDE_PAGE,
    MASTER_PAGE,
    DRAW_SHAPE,
    GRAPHIC_IMAGE,
    EMBEDDED_CHART,
    EMBEDDED_MATH,
    ANNOTATION_COMMENT,
}

/** 문서 내 시트(Calc) 또는 슬라이드/페이지(Impress/Draw/Writer) 단위 정보 */
data class DocumentPart(
    val index: Int,
    val name: String,
    val hash: String,
    val isVisible: Boolean = true,
    val isProtected: Boolean = false,
)

/** 열린 문서 세션의 메타데이터 스냅샷 */
data class DocumentSession(
    val sessionId: SessionId,
    val primaryViewId: ViewId,
    val originUri: DocumentUri,
    val workingFilePath: String,
    val displayName: String,
    val mimeType: String,
    val family: DocumentFamily,
    val pageOrPartCount: Int,
    val currentPartIndex: Int,
    val parts: List<DocumentPart>,
    val documentSizeTwips: TwipRect,
    val isReadOnly: Boolean,
    val isModified: Boolean,
    val signatureState: SignatureState,
)

enum class SignatureState { NONE, VALID, INVALID, PARTIAL, UNTRUSTED_CERT }

/** GPU 타일 캐시 식별 키 (256x256 고정 픽셀 타일) */
data class TileKey(
    val viewId: ViewId,
    val partIndex: Int,
    val zoomMilli: Int,         // 1000 = 100% 배율
    val tileTwipRect: TwipRect, // 렌더링할 문서 영역 (Twips)
    val pixelSize: Int = 256,
)

/** .uno:* 커맨드 및 파라미터 규격 */
@JvmInline value class UnoCommand(val command: String) {
    companion object {
        val BOLD = UnoCommand(".uno:Bold")
        val UNDO = UnoCommand(".uno:Undo")
        val REDO = UnoCommand(".uno:Redo")
        val SAVE = UnoCommand(".uno:Save")
        val TRACK_CHANGES = UnoCommand(".uno:TrackChanges")
        val INSERT_ANNOTATION = UnoCommand(".uno:InsertAnnotation")
        val COMPARE_DOCUMENTS = UnoCommand(".uno:CompareDocuments")
    }
}

sealed interface UnoArgValue {
    data class Str(val value: String) : UnoArgValue
    data class Int32(val value: Int) : UnoArgValue
    data class Float64(val value: Double) : UnoArgValue
    data class Bool(val value: Boolean) : UnoArgValue
    data class UnsignedInt32(val value: Long) : UnoArgValue
}

/** 뷰포트 위 Compose 오버레이가 그릴 선택 영역 및 커서 상태 */
data class SelectionOverlayState(
    val caretRect: TwipRect? = null,
    val isCaretVisible: Boolean = false,
    val textSelectionRects: List<TwipRect> = emptyList(),
    val handleStart: TwipRect? = null,
    val handleEnd: TwipRect? = null,
    val cellCursor: CellCursorState? = null,
    val graphicSelection: GraphicSelectionState? = null,
    val searchHighlightRects: List<TwipRect> = emptyList(),
)

data class CellCursorState(
    val bounds: TwipRect,
    val column: Int,
    val row: Int,
    val addressLabel: String, // 예: "B14"
    val formulaText: String,  // LOK_CALLBACK_CELL_FORMULA 값
)

data class GraphicSelectionState(
    val bounds: TwipRect,
    val rotationAngleHundredths: Int = 0,
    val isChartOrOle: Boolean = false,
)

/** vcl/jsdialog JSON 페이로드가 변환된 동적 UI 트리 노드 */
data class JsDialogPayload(
    val dialogId: String,
    val kind: JsDialogKind, // MODAL_DIALOG, SIDEBAR_DECK, NOTEBOOKBAR, POPUP
    val title: String?,
    val actionType: JsDialogActionType, // FULL_UPDATE, PARTIAL_CONTROL_UPDATE, CLOSE
    val rootWidget: JsWidgetNode?,
)

enum class JsDialogKind { MODAL_DIALOG, SIDEBAR_DECK, NOTEBOOKBAR, POPUP }
enum class JsDialogActionType { FULL_UPDATE, PARTIAL_CONTROL_UPDATE, CLOSE }

sealed interface JsWidgetNode {
    val id: String
    val enabled: Boolean
    val visible: Boolean

    data class Container(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val orientation: Orientation,
        val children: List<JsWidgetNode>,
    ) : JsWidgetNode

    data class TabControl(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val selectedTabId: String,
        val tabs: List<TabPage>,
    ) : JsWidgetNode

    data class ActionButton(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val label: String,
        val unoCommand: String?,
    ) : JsWidgetNode

    data class EditInput(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val text: String,
        val placeholder: String?,
    ) : JsWidgetNode

    data class SpinField(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val value: Double,
        val min: Double,
        val max: Double,
        val step: Double,
        val unit: String?,
    ) : JsWidgetNode

    data class CheckOrSwitch(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val label: String,
        val checked: Boolean,
    ) : JsWidgetNode

    data class ComboOrList(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val entries: List<String>,
        val selectedIndex: Int,
    ) : JsWidgetNode

    data class TreeList(
        override val id: String,
        override val enabled: Boolean,
        override val visible: Boolean,
        val headers: List<String>,
        val rows: List<TreeRow>,
    ) : JsWidgetNode

    enum class Orientation { HORIZONTAL, VERTICAL, GRID }
    data class TabPage(val id: String, val title: String, val content: JsWidgetNode)
    data class TreeRow(val rowId: String, val columns: List<String>, val selected: Boolean, val children: List<TreeRow>)
}
```

### 5.2 네이티브 엔진 및 파일 세션 경계 시그니처 (`:core:lok-engine`, `:core:data`)

```kotlin
package com.libreproject.core.lok

import android.hardware.HardwareBuffer
import com.libreproject.core.model.*
import kotlinx.coroutines.flow.Flow

/** LOK_CALLBACK_* 비동기 이벤트의 타입 안전 래퍼 */
sealed interface LokCallbackEvent {
    val sessionId: SessionId
    val viewId: ViewId

    data class InvalidateTiles(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val partIndex: Int,
        val dirtyRect: TwipRect?, // null 이면 전체 뷰 무효화 ("EMPTY")
        val sequence: Long, // 엔진이 알린 순서. 이보다 먼저 그린 타일만 다시 그림
    ) : LokCallbackEvent

    data class UnoStateChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val command: UnoCommand, // UnoCommand.REPORTED_STATES에 있는 것만 전달
        val rawStateValue: String, // 예: "true", "disabled", JSON 프로퍼티
    ) : LokCallbackEvent

    data class SelectionChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val overlay: SelectionOverlayState,
    ) : LokCallbackEvent

    data class ContextChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val context: EditingContext,
    ) : LokCallbackEvent

    data class JsDialogUpdated(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val payload: JsDialogPayload,
    ) : LokCallbackEvent

    data class DocumentSizeOrPartsChanged(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val sizeTwips: TwipRect,
        val currentPart: Int,
        val parts: List<DocumentPart>,
    ) : LokCallbackEvent

    data class PasswordRequired(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val isToModify: Boolean,
    ) : LokCallbackEvent

    data class ErrorOccurred(
        override val sessionId: SessionId,
        override val viewId: ViewId,
        val code: String,
        val message: String,
    ) : LokCallbackEvent
}

/**
 * C++ LibreOfficeKit 엔진과의 유일한 통신 경계.
 * 모든 메서드는 내부적으로 단일 스레드 LokCommandDispatcher 및 우선순위 큐를 통해 직렬 실행된다.
 */
interface LokEngineGateway {
    val events: Flow<LokCallbackEvent>

    suspend fun openSession(
        sessionId: SessionId,
        workingFilePath: String,
        password: String? = null,
        readOnly: Boolean = false,
    ): Result<DocumentSession>

    suspend fun createSecondaryView(sessionId: SessionId): Result<ViewId>
    suspend fun closeView(sessionId: SessionId, viewId: ViewId)
    suspend fun closeSession(sessionId: SessionId)

    /** Zero-Copy GPU 버퍼에 256x256 타일 직접 렌더링 (Priority P0/P2) */
    suspend fun renderTileToHardwareBuffer(
        sessionId: SessionId,
        key: TileKey,
        buffer: HardwareBuffer,
        isSpeculativePrefetch: Boolean = false,
    ): Result<Unit>

    /** 진행 중인 구버전 줌/이탈 영역 타일 요청 일괄 취소 */
    fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: TwipRect)

    suspend fun postUnoCommand(
        sessionId: SessionId,
        viewId: ViewId,
        command: UnoCommand,
        args: Map<String, UnoArgValue> = emptyMap(),
        notifyWhenFinished: Boolean = false,
    )

    suspend fun postTouchEvent(
        sessionId: SessionId,
        viewId: ViewId,
        action: TouchAction, // DOWN, MOVE, UP, LONG_PRESS
        xTwip: Twip,
        yTwip: Twip,
        clickCount: Int = 1,
        modifiers: Int = 0,
    )

    /** 한글/CJK 조합형 소프트 키보드 전용 이벤트 브릿지 */
    suspend fun postImeExtTextInput(
        sessionId: SessionId,
        viewId: ViewId,
        phase: ImeCompositionPhase, // COMPOSING, COMMITTED
        text: String,
    )

    suspend fun postKeyEvent(sessionId: SessionId, viewId: ViewId, type: KeyAction, charCode: Int, keyCode: Int)

    /** JSDialog 위젯 조작 액션 역전송 */
    suspend fun sendJsDialogAction(
        sessionId: SessionId,
        viewId: ViewId,
        dialogId: String,
        widgetId: String,
        action: String,
        data: String? = null,
    )

    suspend fun saveWorkingCopy(sessionId: SessionId, exportFormatFilter: String? = null, targetPath: String? = null): Result<Unit>
    suspend fun trimNativeMemory(level: Int)

    enum class TouchAction { DOWN, MOVE, UP }
    enum class ImeCompositionPhase { COMPOSING, COMMITTED }
    enum class KeyAction { PRESS, RELEASE }
}
```

### 5.3 단일 진실 공급원(SSOT) 및 오프라인·복구 데이터 흐름

본 아키텍처는 **편집 런타임 SSOT**와 **파일 영속성 SSOT**를 명확히 분리합니다.

1. **편집 중 인메모리 SSOT = `lok::Document` (C++ 코어)**
   - Kotlin UI는 볼드 적용 시 줄바꿈이 어떻게 바뀌는지, `=VLOOKUP(...)` 결과가 무엇인지 임의로 추측(Optimistic UI Mutation)하지 않습니다.
   - 항상 `사용자 입력 -> LokEngineGateway 명령 전달 -> C++ 모델 갱신 -> LOK_CALLBACK_* 수신 -> Kotlin StateFlow 및 GPU 타일 갱신`의 엄격한 단방향 루프를 따릅니다.
2. **파일 영속성 SSOT = 앱 내부 NVMe `WorkingCopy` 샌드박스 + Room `SessionJournalEntity`**
   - 외부 SAF `content://` URI나 WebDAV 원격 파일은 임의 파일 포인터 탐색(`fseek`)이 불가능하거나 느리며 네트워크 단절 시 손상 위험이 있습니다.
   - 따라서 문서를 열 때 앱 전용 저장소(`/files/working_sessions/<sessionId>/document.<ext>`)로 스트림 복사한 뒤 엔진을 마운트합니다.

```mermaid
sequenceDiagram
    actor User as "사용자"
    participant UI as "EditorShell (Compose Canvas + InputHostView)"
    participant Coord as "DocumentSessionCoordinator (:core:data)"
    participant Room as "Room SessionJournal"
    participant LOK as "LokEngineGateway (C++ Thread)"
    participant Origin as "SAF / WebDAV 원본 저장소"

    User->>UI: 문서 파일 선택 (content:// 또는 WebDAV)
    UI->>Coord: acquireSession(originUri)
    Coord->>Room: 비정상 종료 미복구 세션 존재 여부 조회
    alt 미복구 WorkingCopy 존재 (이전 프로세스 강제 종료)
        Coord-->>UI: 자동 복구 세션 즉시 마운트 및 안내 배너 표시
    else 정상 열람
        Coord->>Origin: 스트림 읽기 및 ETag/LastModified 스냅샷 기록
        Coord->>Coord: 내부 NVMe WorkingCopy 생성
    end
    Coord->>LOK: openSession(workingFilePath)
    LOK-->>UI: 초기 DocumentSession + 가시 영역 256x256 타일 렌더링

    loop 실시간 편집 및 자동 보호
        User->>UI: 텍스트/수식 입력 또는 서식 변경
        UI->>LOK: postImeExtTextInput / postUnoCommand
        LOK-->>UI: LOK_CALLBACK_STATE_CHANGED + INVALIDATE_TILES
        Note over Coord,LOK: 마지막 수정 후 유휴(기본 15초) 또는 Activity onStop() 진입 시
        Coord->>LOK: saveWorkingCopy()
        Coord->>Room: 체크포인트 시각 및 dirtySync=true 기록
    end

    User->>UI: 저장 또는 문서 닫기
    Coord->>LOK: saveWorkingCopy()
    Coord->>Origin: 원본 ETag/Timestamp 비교 검증
    alt 원본 변경 없음
        Coord->>Origin: 원자적 스트림 쓰기 (뒤로 가기로 닫을 때 쓰기 권한이 계속 유지되는 원본이면 OriginWriteWorker가 이어서 씀)
        Coord->>Room: 세션 정리 및 최근 문서 목록 갱신
    else 오프라인 편집 중 외부에서 원본 변경됨 (충돌 감지)
        Coord->>Origin: 충돌 사본(Conflict Copy) 별도 파일로 안전 저장
        Coord-->>UI: 충돌 알림 및 .uno:CompareDocuments 병합 뷰 제안
    end
```

---

## 6. UI 아키텍처, 상태 관리 및 네비게이션 규약

### 6.1 UDF(단방향 데이터 흐름) 표준 규약

모든 피처 화면은 **`UiState`(불변 데이터 클래스) + `UiIntent`(사용자 액션) + `SideEffect`(일회성 이벤트)** 3요소 계약을 준수합니다. 단, 60/120fps 제스처 프레임마다 변하는 뷰포트 변환 행렬(`Zoom/Pan Matrix`)은 Compose 리컴포지션 방지를 위해 `ViewportController`가 들고 있고, `Canvas`의 draw 단계에서만 읽습니다.

```kotlin
package com.libreproject.feature.editorshell

import androidx.compose.runtime.Immutable
import com.libreproject.core.model.*

@Immutable
data class EditorUiState(
    val loadingPhase: LoadingPhase = LoadingPhase.Initializing,
    val session: DocumentSession? = null,
    val activeContext: EditingContext = EditingContext.DEFAULT,
    val formattingState: FormattingToolbarState = FormattingToolbarState(),
    val activeInspectorSheet: InspectorDeckType? = null,
    val activeModalJsDialog: JsDialogPayload? = null,
    val activeSidebarJsDialog: JsDialogPayload? = null,
    val isInPlaceOleActive: Boolean = false,
    val syncStatus: SyncBadgeState = SyncBadgeState.Saved,
    val searchBarState: SearchBarState? = null,
) {
    sealed interface LoadingPhase {
        data object Initializing : LoadingPhase
        data class CopyingFromOrigin(val progressPercent: Int?) : LoadingPhase
        data class PasswordPrompt(val isToModify: Boolean, val errorMessage: String? = null) : LoadingPhase
        data object Ready : LoadingPhase
        data class FatalError(val reason: String) : LoadingPhase
    }
}

sealed interface EditorIntent {
    data class SubmitPassword(val password: String) : EditorIntent
    data class ExecuteUno(val command: UnoCommand, val args: Map<String, UnoArgValue> = emptyMap()) : EditorIntent
    data class SelectPart(val partIndex: Int) : EditorIntent
    data class ToggleInspectorDeck(val deck: InspectorDeckType?) : EditorIntent
    data class DispatchJsDialogEvent(val dialogId: String, val widgetId: String, val action: String, val data: String? = null) : EditorIntent
    data class CommitFormulaBarText(val formula: String) : EditorIntent
    data class ExportDocument(val targetUri: DocumentUri, val filterName: String) : EditorIntent
    data object StartSlideshow : EditorIntent
    data object PrintDocument : EditorIntent
    data object RequestNavigateBack : EditorIntent
}

sealed interface EditorSideEffect {
    data class ShowSnackbar(val message: String, val actionLabel: String? = null) : EditorSideEffect
    data class LaunchSystemExportPicker(val suggestedName: String, val mimeType: String) : EditorSideEffect
    data class LaunchSystemPrintJob(val jobName: String, val pdfTempPath: String) : EditorSideEffect
    data class OpenConflictComparison(val originalUri: DocumentUri, val conflictCopyUri: DocumentUri) : EditorSideEffect
    data object FinishDocumentActivity : EditorSideEffect
}
```

**ViewModel 표준 작성 규칙**:
- 상태 노출은 반드시 `StateFlow<UiState>`를 사용하며, 업스트림 콜백 결합 시 `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initialState)`를 적용해 백그라운드 리소스 낭비를 막는다.
- 일회성 이벤트는 `Channel<SideEffect>(Channel.BUFFERED)`로 생성 후 `receiveAsFlow()`로 노출하여 구성 변경(화면 회전/폴딩) 시 이벤트 유실 및 중복 실행을 모두 방지한다.

### 6.2 `WindowSizeClass` 기반 모바일·태블릿 적응형 레이아웃 규약

기기의 물리적 창 크기(`WindowWidthSizeClass`, `WindowHeightSizeClass`) 및 폴더블 힌지 상태(`FoldingFeature`)에 따라 데스크톱 LibreOffice의 모든 도구가 손실 없이 재배치됩니다.

| UI 영역 | Compact (스마트폰 세로) | Medium (폴더블 펼침 / 소형 태블릿) | Expanded (태블릿 가로 / DeX / 크롬북) |
| :--- | :--- | :--- | :--- |
| **상단 바 (Top Bar)** | 문서 제목 + 실행취소/다시실행 + 저장 상태 + 더보기 메뉴 | 문서 제목 + 핵심 빠른 실행 아이콘 + 모드 전환 탭 | **풀 `Tabbed Compact (NotebookBar)`** (파일·홈·삽입·레이아웃·데이터/슬라이드·검토·보기 탭) |
| **서식/도구 패널 (`Sidebar` / `JSDialog`)** | 하단 컨텍스트 바 탭 시 올라오는 반투명/드래그 가능 `ModalBottomSheet` | 우측 접이식 오버레이 드로어 (`320.dp`) | 우측 상시 도킹 가능 **Persistent Inspector SidePane (`340.dp`)** (스타일·탐색기·속성·애니메이션) |
| **Calc 수식 입력줄** | 셀 편집 시 소프트 키보드 바로 위에 밀착되는 **IME Sticky Formula Strip** | 상단 고정 수식 입력줄 + 함수 마법사(`fx`) 버튼 | 상단 고정 확장 수식 입력줄(다중 줄 리사이즈 지원) + 이름 상자(`A1`) 드롭다운 |
| **Impress/Draw 페이지 목록** | 하단 슬라이드 번호 알약(Pill) 클릭 시 가로 캐러셀 시트 노출 | 좌측 접이식 슬라이드 썸네일 레일 (`120.dp`) | 좌측 고정 슬라이드/마스터 소터 패널 (`180.dp`, 드래그 재정렬·다중 선택 지원) |
| **입력 보조** | 터치 물방울 핸들 + 확대 돋보기 루페 | 터치 + 스타일러스 필기/도형 보정 | 하드웨어 키보드 단축키 전체 활성화 + 마우스 커서 모양 변경 + 우클릭 컨텍스트 메뉴 |

### 6.3 네비게이션 및 시스템 백스택(Predictive Back) 규약

1. **2-Activity 멀티윈도우 아키텍처**
   - `MainActivity`: 홈 허브(`HomeRoute`)를 호스팅하고, 템플릿 갤러리·커스텀 폰트·WebDAV 계정·보관된 사본·전역 설정은 홈 내부 바텀시트(`HomeVaultSheet`)로 제공한다.
   - `DocumentActivity`: 개별 문서를 호스팅하는 전용 워크스페이스(`EditorRoute` 또는 `.odb`일 경우 `BaseStudioRoute`). `Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK`로 실행되어 태블릿 최근 앱 목록에서 문서별 카드로 분리되고, **화면 분할(Split-Screen)로 Writer와 Calc를 동시에 띄워 텍스트/표를 복사·붙여넣기**할 수 있습니다.
2. **편집기 내부 다단계 뒤로가기(`BackHandler`) 우선순위 체인**
   안드로이드 제스처 네비게이션(좌우 스와이프 뒤로가기) 시 실수로 문서가 닫히지 않도록 아래 순서로 인터셉트합니다.
   1. 열려 있는 팝업/컨텍스트 메뉴/컬러피커 닫기 (슬라이드쇼 중에는 슬라이드 고르기 화면을 먼저 닫고, 그다음 슬라이드쇼 종료)
   2. 열려 있는 모달 `JSDialog` 또는 모바일 `ModalBottomSheet` 인스펙터 닫기 (`sendJsDialogAction(..., "close")`)
   3. 활성 검색 바(`Find & Replace`) 닫기
   4. 인플레이스 OLE 객체 편집(예: 문서 내 차트/수식 편집 중) 상태라면 상위 문서 편집 컨텍스트로 복귀
   5. 활성 텍스트/도형 선택 영역이 있다면 선택 해제
   6. 위 항목이 모두 없을 때 워킹 카피 즉시 저장 및 원본 동기화 예약 후 `DocumentActivity` 종료 (Predictive Back 프리뷰 지원)

---

## 7. 핵심 기술 리스크 및 성능·안정성 대응 전략

### 7.1 C++ `SolarMutex` 단일 스레드 경합 및 ANR 방지
- **병목 원인**: LibreOffice 코어는 내부적으로 전역 뮤텍스(`SolarMutex`)를 사용하므로 여러 스레드가 동시에 LOK API를 호출하면 데드락이나 크래시가 발생하며, 500페이지 문서 재조판 중 메인 스레드가 대기하면 즉시 ANR이 발생합니다.
- **해결 아키텍처**:
  - 모든 JNI 호출을 전담 네이티브 스레드 1개에 고정된 `LokCommandDispatcher`로 직렬화하되, 앞단에 **3단계 우선순위 코루틴 큐(Priority Command Queue)**를 배치합니다.
    - **P0 (Realtime Input & Visible Tiles)**: 터치/키 입력, 현재 화면에 보이는 영역의 타일 렌더링.
    - **P1 (UI Commands)**: `.uno:*` 서식 변경, `JSDialog` 조작.
    - **P2 (Background/Speculative)**: 화면 바깥 프리페치 타일, 슬라이드 썸네일 생성, 유휴 자동 저장.
  - **타일 요청 병합 및 즉시 폐기(Cancellation)**: 사용자가 빠르게 핀치 줌이나 플링 스크롤을 수행하면, 이전 줌 배율이나 화면 밖으로 벗어난 대기 중 `P0/P2` 타일 요청을 큐에서 즉시 제거(`cancelPendingTiles`)하여 최신 프레임 응답 지연을 16ms 이내로 유지합니다.

### 7.2 대용량 문서 렌더링 시 OOM(메모리 초과) 및 GC 스터터링 방어
- **병목 원인**: 고해상도 태블릿에서 거대 문서를 매 프레임 재생성하거나 Compose 리컴포지션과 결합하면 메모리 압박과 프레임 드랍이 발생합니다.
- **해결 아키텍처**:
  - **Compose Draw-Phase `Canvas` + 불변 `ARGB_8888` `256x256` 타일 캐시 (ADR-04)**:
    - 문서를 `256x256 px` 타일 단위로 분할하고, 용량 상한이 있는 LRU 타일 캐시(`TileCache`)에서 불변 네이티브 힙 `ARGB_8888` `Bitmap`을 O(1) 무복사 `ImageBitmap`으로 래핑해 재사용합니다.
    - C++ `paintPartTile`이 `AndroidBitmap_lockPixels`로 네이티브 픽셀 버퍼에 직접 기록하고, Compose `Canvas`의 draw 단계에서만 `viewportRevision`·`tileRevision`을 읽어 리컴포지션 0회로 합성합니다.
    - 고속 스크롤/줌 중 아직 새 배율 타일이 도착하지 않은 구역은 이전 배율의 캐시 타일을 폴백으로 먼저 그려 백색 깜빡임(White Flash)을 줄입니다.
  - **시스템 메모리 압박 연동**: `ComponentCallbacks2.onTrimMemory()` 수신 시 비가시 프리페치 타일 풀을 즉시 비우고 `lok::Office::trimMemory()`를 호출해 C++ 내부 캐시를 반환합니다.

### 7.3 한글(Hangul)·CJK 조합형 키보드 입력 무결성 확보
- **병목 원인**: 데스크톱 키코드 기반 `postKeyEvent`만 연결하면 안드로이드 한글 키보드(두벌식, 천지인, 삼성/Gboard)에서 조합 중인 글자가 깨지거나(`ㅎㅏㄴ`) 스페이스바/엔터 입력 시 마지막 받침이 유실됩니다.
- **해결 아키텍처**:
  - 문서 캔버스 뷰에 전용 `LokInputConnection`(`BaseInputConnection` 상속)을 구현합니다.
  - IME의 `setComposingText(text, ...)` 호출 시 `lok::Document::postWindowExtTextInputEvent(0, LOK_EXT_TEXTINPUT, text)`를 전송하여 LibreOffice 코어(`sw`/`sc`/`editeng`)의 조합 밑줄 상태를 직접 구동하고, `commitText` 및 `finishComposingText` 시 `LOK_EXT_TEXTINPUT_END`로 확정합니다.
  - 물리 키보드 연결 시에는 `KeyEvent` 단축키 인터셉터가 우선 동작하여 `Ctrl+C/V/Z`, `F2`(셀 편집), `Ctrl+Enter`(셀 내 줄바꿈)를 네이티브로 처리합니다.

### 7.4 데스크톱 문서 폰트 부재로 인한 레이아웃 깨짐 방지
- **병목 원인**: Windows/macOS에서 작성된 문서의 기본 폰트(맑은 고딕, 함초롬바탕, Calibri, Cambria, Arial, Times New Roman)가 안드로이드에 없으면 대체 폰트 자간 차이로 표가 넘치거나 페이지 수가 달라집니다.
- **해결 아키텍처**:
  - 네이티브 `fontconfig` 설정에 메트릭 호환 오픈소스 글꼴(**Carlito**↔Calibri, **Caladea**↔Cambria, **Liberation Sans/Serif**↔Arial/Times, **본고딕/본명조 및 나눔 계열**↔맑은 고딕/바탕 매핑 규칙)을 기본 탑재합니다.
  - 설정 화면에 **사용자 폰트 보관함(Custom Font Vault)**을 두어 사용자가 보유한 `.ttf`/`.otf`/`.ttc` 파일을 등록하면 즉시 엔진 폰트 경로에 동적 마운트합니다.

### 7.5 손상 문서로 인한 네이티브 크래시(`SIGSEGV`) 격리 및 Android 15+ 16KB 페이지 호환
- **해결 아키텍처**:
  - **네이티브 크래시 보호**: 문서 열람 시작 전 Room 저널에 `OPENING_IN_PROGRESS` 플래그를 기록합니다. 악성/손상된 파일 파싱 중 C++ `SIGSEGV`/`SIGABRT`가 발생하더라도 재실행 시 홈 화면은 정상 구동되며, 문제 문서를 감지해 안전 복구 모드로 전환합니다.
  - **16KB ELF 페이지 정렬**: Android 15 이상 최신 플래그십 기기 및 Google Play 필수 정책을 통과하도록 `liblo-native-code.so` 및 모든 종속 C++ 공유 라이브러리(Firebird, NSS, Cairo 등) 크로스 컴파일 시 `-Wl,-z,max-page-size=16384` 플래그를 CI에서 자동 검증(`llvm-readelf -l`)합니다.

---

## 8. 단계별 구현 마일스톤 (구현 순서 및 완료 조건)

후속 코딩 에이전트가 매 단계 독립적으로 빌드·실행·검증하며 기능을 수직 확장할 수 있도록 설계한 **7단계 수직 슬라이스(Vertical Slice) 로드맵**입니다.

### Milestone 1: 프로젝트 기반 구축, NDK 엔진 부트스트랩 및 고성능 타일 뷰어 슬라이스
- **구현 범위**:
  - `build-logic` Convention Plugins 및 12개 Gradle 모듈 스켈레톤 구성 (의존성 규칙 검증 포함).
  - `:core:lok-engine` JNI 브릿지, 16KB 정렬 네이티브 로더, `LokCommandDispatcher` 우선순위 큐 구축.
  - `:core:data` SAF 파일 열기 → 내부 `WorkingCopy` 복사 파이프라인 및 `:feature:home` 기본 파일 열기 허브.
  - `:core:document-canvas` 순수 Compose Draw-Phase `Canvas` + 불변 `ARGB_8888` `256x256` 타일 컴포지터, 60fps 핀치 줌/패닝, 페이지/시트/슬라이드 전환 구현.
- **완료 조건 (DoD)**:
  - 스마트폰 및 태블릿 에뮬레이터에서 실제 `.odt`, `.docx`, `.xlsx`, `.pptx`, `.pdf` 대용량 문서를 열어 깨짐 없이 열람하고, 줌/스크롤 시 ANR 및 메모리 누수 없이 60fps 이상 유지됨을 확인.

### Milestone 2: 코어 인터랙티브 편집, 한글 IME 브릿지 및 자동 저장/복구 슬라이스 (Writer 기준)
- **구현 범위**:
  - 화면 Pixel ↔ 문서 Twip 정밀 역변환, 깜빡이는 텍스트 커서, 물방울 선택 핸들, 돋보기 루페 Compose 오버레이 구현.
  - `LokInputConnection` 한글/다국어 조합 입력 및 하드웨어 키보드 기본 단축키 연동.
  - `LOK_CALLBACK_STATE_CHANGED` 기반 반응형 서식 바(글꼴, 크기, 굵게/기울임, 정렬, 목록, 실행취소/다시실행) 및 `WindowSizeClass` 적응형 스캐폴드(`:feature:editor-shell`).
  - Room `SessionJournal` 기반 유휴(기본 15초, 설정에서 5~60초; 연속 입력 시에도 최대 대기 상한 도달 시 저장)/백그라운드 자동 저장, 프로세스 강제 종료 복구, SAF 원본 저장 및 다른 형식(ODF/OOXML/PDF) 내보내기.
- **완료 조건 (DoD)**:
  - 안드로이드 한글 키보드로 자소 분리 없이 문서를 작성·서식 편집 후 앱 프로세스를 강제 종료(`adb shell am kill`)해도 재실행 시 마지막 글자까지 완벽 복구되며, 수정본이 원본 SAF 파일 및 PDF로 정상 저장됨을 검증.

### Milestone 3: `JSDialog` 동적 Compose 엔진 및 Writer 100% 고급 기능 완성
- **구현 범위**:
  - `:core:jsdialog-compose` 모듈 완성: `LOK_CALLBACK_JSDIALOG` JSON 스키마 전체 위젯(탭, 트리, 스핀필드, 콤보박스, 컬러피커 등) 렌더링 및 양방향 이벤트 연동.
  - 이를 통해 단락/페이지/표 상세 속성, 스타일 관리자, 목차/색인, 각주/미주, 단어 수 통계, 메일 머지 등 고급 대화상자 일괄 활성화.
  - 문서 탐색기(Navigator), 정규식 지원 찾기/바꾸기, 주석(Comments) 스레드 오버레이, 변경 내용 추적(Track Changes 기록·수락·거절) 및 문서 비교(`.uno:CompareDocuments`) UI 완성.
- **완료 조건 (DoD)**:
  - 데스크톱 Writer의 스타일 편집·표 분할/병합·변경 내용 추적·고급 단락 조판 대화상자가 모바일 바텀시트와 태블릿 도킹 패널에서 네이티브 Compose 위젯으로 100% 동작함을 검증.

### Milestone 4: Calc 스프레드시트 전체 기능 슬라이스
- **구현 범위**:
  - `:feature:suite-editors` 내 `calc` 패키지 구현: 하단 시트 탭 바(추가/삭제/복제/이동/색상/보호), 행·열 헤더 터치 리사이즈 및 틀 고정(Freeze Panes).
  - 셀 포커스 커서(`LOK_CALLBACK_CELL_CURSOR`), 다중 셀 드래그 범위 핸들, 자동 채우기(AutoFill) 핸들 구현.
  - 키보드 상단/상단 고정 수식 입력줄(`LOK_CALLBACK_CELL_FORMULA`) + 함수 마법사, 정렬/자동 필터 팝업, 피벗 테이블 생성·편집(`JSDialog` 연동), 조건부 서식, 데이터 유효성 검사, 인플레이스 `chart2` 차트 삽입 및 편집 완성.
- **완료 조건 (DoD)**:
  - 수만 행 규모의 `.xlsx`/`.ods` 파일에서 수식 입력, 자동 채우기, 피벗 테이블 재구성, 차트 데이터 범위 수정이 데스크톱 Calc와 동일한 계산 결과를 산출함을 검증.

### Milestone 5: Impress, Draw, Math 및 인플레이스 복합 OLE 편집 완성
- **구현 범위**:
  - `:feature:suite-editors` 내 `impress`, `draw`, `math` 패키지 구현: 슬라이드/페이지 썸네일 소터, 마스터 슬라이드/레이어 편집 모드, 도형·베지어 곡선·커넥터·정렬/배분 조작 핸들(`GraphicSelectionState`).
  - 커스텀 애니메이션 및 슬라이드 전환 패널 연동, 풀스크린 슬라이드쇼 엔진 및 `DisplayManager`/`Presentation` API 기반 **외부 모니터 듀얼 화면 발표자 콘솔**(발표자 노트, 타이머, 레이저 포인터, 스타일러스 실시간 판서).
  - `starmath` 수식 마크업 편집기 + 시각 기호 팔레트 구축 및 Writer/Impress/Calc 내부에서 수식·차트·표 더블클릭 시 즉시 툴셋이 전환되는 인플레이스 OLE 편집 통합.
- **완료 조건 (DoD)**:
  - 프레젠테이션 생성·애니메이션 설정·외부 디스플레이 발표자 콘솔 출력이 정상 동작하며, Writer 문서 내 Math 수식과 Chart 객체를 화면 이탈 없이 인플레이스로 편집 가능함을 검증.

### Milestone 6: LibreOffice Base 스튜디오, 보안(암호화·전자서명) 및 인쇄/클라우드 통합
- **구현 범위**:
  - `:feature:base-studio`와 Kotlin SQL 엔진(`OdbSqlEngine`): `.odb` 파일 열기/생성, 테이블 데이터 그리드 편집, SQL 쿼리 빌더/실행기, 내장 폼(Form) 및 리포트(Report) 문서 구동.
  - 비밀번호 암호화 문서 열람/저장(`PasswordRequired` 플로우) 및 X.509 인증서 기반 전자서명 검증·서명(`xmlsecurity`).
  - 템플릿(`.ott`/`.ots`/`.otp`)·커스텀 폰트 보관함 관리.
  - Android `PrintManager` 시스템 인쇄 연동 및 WebDAV/Nextcloud 백그라운드 동기화(`WorkManager`) + 오프라인 충돌 사본 비교 플로우 완성.
- **완료 조건 (DoD)**:
  - `.odb` 데이터베이스 테이블 조회·쿼리·폼 실행, 암호화 문서 저장, 시스템 프린터 스풀링, 오프라인 편집 후 원격 충돌 감지 및 사본 보존 시나리오가 모두 통과됨을 검증.

### Milestone 7: 대화면 멀티윈도우 고도화, 극한 성능 튜닝 및 스토어 배포 패키징
- **구현 범위**:
  - 태블릿/폴더블/DeX 멀티 인스턴스 `DocumentActivity` 분할 화면 동시 실행 및 창 간 텍스트/이미지 드래그 앤 드롭 검증.
  - 마우스 호버/우클릭 컨텍스트 메뉴 및 데스크톱 전체 단축키 매핑 마감, TalkBack 접근성 시맨틱 보강.
  - 1,000페이지 Writer / 10만 행 Calc 스트레스 테스트, `onTrimMemory` 메모리 회수 프로파일링, Play Asset Delivery 분리 패키징 및 16KB 페이지 정렬 최종 CI 검증.
- **완료 조건 (DoD)**:
  - 태블릿 분할 화면에서 두 문서를 동시에 열고 편집해도 상태 간섭이나 크래시가 발생하지 않으며, 릴리즈 AAB 빌드 용량·메모리·프레임 레이트·16KB 정렬 검사를 100% 통과.
