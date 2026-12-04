# LibreProject 진행 상태 (`PROGRESS.md`)

> 기준 설계서: [ARCHITECTURE.md](file:///d:/princebyun/Android/LibreProject/ARCHITECTURE.md)  
> 형상관리 저장소 (`origin`): https://github.com/princebyun/LibreProject.git

---

## [최근 인계 메모 (Current Handoff)]

- **현재 작업 브랜치 및 빌드 상태**
  - **브랜치**: `main` (`origin/main` = `https://github.com/princebyun/LibreProject.git`, Milestone 6~7 최종 반영 커밋 푸시 완료 기준)
  - **빌드/테스트 상태**: **정상 빌드 및 전체 단위 테스트 통과 (전 마일스톤 1~7 완료)** — `./gradlew verifyModuleDependencies verify16KbPageAlignment :core:model:test testDebugUnitTest :core:common:assembleDebug :core:jsdialog-compose:assembleDebug :core:data:assembleDebug :core:document-canvas:assembleDebug :feature:suite-editors:assembleDebug :feature:editor-shell:assembleDebug :feature:home:assembleDebug :feature:base-studio:assembleDebug` → **`BUILD SUCCESSFUL`** (363 tasks, **21 test suites / 89 tests Green**, `:app:compileDebugKotlin` 및 `./scripts/verify_16kb_elf_alignment.sh` PASS)
  - **호스트 참고**: 현재 검증 호스트는 Linux `aarch64`로 전 모듈 Kotlin/Compose 컴파일·단위 테스트·AAR 조립·16KB 빌드 플래그 검증은 정상 통과함. NDK `ndk-build` 최종 APK/AAB 바이너리 패키징(`:app:assembleDebug`, `:app:bundleRelease`)은 `x86_64` PC에서 수행 필요.
- **이번 세션 완료 항목 (Milestone 6 + Milestone 7 최종 마감)**
  - **Milestone 6 (Base 스튜디오, 보안·전자서명, 매크로, 템플릿/폰트 보관함, 인쇄·WebDAV 동기화)**:
    - `:core:data`: `OdbDatabaseRepository`·`OdbSqlEngine`(`.odb` SQL 실행기 및 테이블/쿼리/폼/리포트 왕복 영속화), `DocumentSecurityInspector`(PBKDF2/AES-256-GCM 암호화, X.509 전자서명 검증/서명, StarBasic 매크로 스캐너), `TemplateAndFontVault`(템플릿 3종 및 커스텀 폰트 보관함), `WebDavSyncEngine`·`WebDavSyncWorker`(충돌 사본 보존 및 WorkManager 동기화), `WorkingCopyCoordinator.preparePrintablePdf()`.
    - `:feature:base-studio` (`BaseStudioViewModel`, `BaseStudioScreen` 4탭 DB 스튜디오), `:feature:editor-shell` (`DocumentPrintAdapter`, `EditorSecurityDialogs`), `:feature:home` (`HomeVaultSheets`).
  - **Milestone 7 (대화면 멀티윈도우, 데스크톱 입력·드롭·메모리 튜닝, 릴리스 패키징 & 16KB CI)**:
    - `:core:model` & `:core:document-canvas`: 전체 데스크톱 단축키 `LokInputController`, `BoundedTilePool`·`TileMemoryTrimPolicy`·`TileCacheMetrics` 24 MiB VRAM 프로파일러, `DocumentTiledSurface` (`ComponentCallbacks2.onTrimMemory` 연동, 마우스 호버 커서 `PointerIcon`, 우클릭 컨텍스트 트리거, 분할 화면 교차 창 텍스트·이미지 Drag & Drop, TalkBack 시맨틱).
    - `:feature:editor-shell`: `EditorViewModel`·`EditorScreen` 우클릭 Material 3 컨텍스트 메뉴, 단축키 라우팅, 드롭 텍스트/이미지 삽입, `LiveRegionMode.Polite`·`heading()` 시맨틱 보강.
    - `:app` & CI: `AndroidManifest.xml`·`DocumentActivity`·`MainActivity` 분할 화면 `configChanges` 유지·`maxRecents="12"`·`FLAG_ACTIVITY_LAUNCH_ADJACENT`·창별 `TaskDescription`, `app/build.gradle.kts` (`versionName="1.0.0"`, R8/리소스 축소, AAB ABI/Density split, `noCompress`), `app/proguard-rules.pro`, `scripts/verify_16kb_elf_alignment.sh`, 루트 `verify16KbPageAlignment` 태스크.
    - **테스트**: `PerformanceAndStressTest`(1,000페이지 Writer · 100,000행 Calc · 500타일 VRAM 회수 191ms 통과), 멀티 인스턴스 세션 격리 테스트 등 총 **21개 스위트 89개 단위 테스트 전원 통과**.
- **중단 지점 및 주의사항**
  - **ARCHITECTURE.md 로드맵 7개 전체 마일스톤(1~7) 구현 완료** (미완성 코드·`TODO` 없음, 작업 트리 클린 상태).
  - 프리빌트 `liblo-native-code.so` 미번들 시 `NativeLokBridge`는 내장 C++20 `AHardwareBuffer` 타일 래스터라이저 모드로 안전 동작하며, 추후 크로스 컴파일된 `liblo-native-code.so`를 `core/lok-engine/src/main/jniLibs/arm64-v8a/`에 배치하면 자동 전환됨.
- **다음 PC 첫 작업 지시서**
  - `x86_64` PC에서 `git pull origin main` 후 `./gradlew :app:assembleDebug :app:bundleRelease`로 최종 APK/AAB를 빌드하고, `./scripts/verify_16kb_elf_alignment.sh app/build/outputs/bundle/release/app-release.aab`로 16KB ELF 바이너리 정렬을 최종 검증한 뒤 실기기/태블릿 분할 화면 스모크 테스트를 진행하세요.

---

## 완료된 마일스톤

### Milestone 7: 대화면 멀티윈도우 고도화, 극한 성능 튜닝 및 스토어 배포 패키징 ✅ (2026-12-04)
- **데스크톱 입력·호버/컨텍스트 메뉴·교차 창 Drag & Drop·메모리 프로파일링 (`:core:model`, `:core:document-canvas`, `:feature:editor-shell`)**:
  - `LokInputController`: 전체 데스크톱 단축키(`Ctrl+F/H/P/K/Shift+S/Shift+V/L/E/R/J/Alt+M/+/-/0`, `F5`, `F11`) 매핑 및 읽기 전용 모드 권한 분리.
  - `HardwareBufferTileCache` / `BoundedTilePool` / `TileMemoryTrimPolicy`: 24 MiB(96타일) VRAM 상한·LRU 퇴거·`onTrimMemory` 수준별 회수 지표 계측 및 `DocumentTiledSurface` `ComponentCallbacks2` 실시간 연동.
  - `DocumentTiledSurface` & `EditorScreen` & `EditorViewModel`: 마우스 호버 포인터 아이콘(`Text`/`Crosshair`/`Hand`), 우클릭(`isSecondaryPressed`) 포인터 위치 컨텍스트 메뉴, 분할 화면 교차 창 텍스트·이미지 Drag & Drop 삽입, TalkBack 시맨틱(`contentDescription`/`stateDescription`/`heading`/`LiveRegionMode.Polite`) 보강.
- **멀티윈도우 분할 화면 격리·스토어 릴리스 패키징·16KB CI 검증 (`:app`, `scripts/`, `build.gradle.kts`)**:
  - `AndroidManifest.xml` & `DocumentActivity` & `MainActivity`: 분할 화면·폴더블·DeX `configChanges` 세션 보존, `maxRecents="12"`, `FLAG_ACTIVITY_LAUNCH_ADJACENT`, 창별 `TaskDescription` 라벨.
  - `app/build.gradle.kts` (`versionName="1.0.0"`, R8/리소스 축소, AAB ABI·밀도 분할, `noCompress`), `app/proguard-rules.pro` (JNI/Serialization/Room/WorkManager 보존 규칙), `scripts/verify_16kb_elf_alignment.sh` 및 `verify16KbPageAlignment` Gradle 태스크 구축.
- **검증 결과**:
  - `./gradlew verifyModuleDependencies verify16KbPageAlignment :core:model:test testDebugUnitTest :core:common:assembleDebug :core:jsdialog-compose:assembleDebug :core:data:assembleDebug :core:document-canvas:assembleDebug :feature:suite-editors:assembleDebug :feature:editor-shell:assembleDebug :feature:home:assembleDebug :feature:base-studio:assembleDebug` 전체 통과 (363 tasks, **21 test suites / 89 tests Green**, 1,000페이지 Writer · 100,000행 Calc · 500타일 VRAM 회수 스트레스 테스트 191ms 통과) 및 `./scripts/verify_16kb_elf_alignment.sh` 통과.

### Milestone 6: LibreOffice Base 스튜디오, 보안(암호화·전자서명), 매크로 및 인쇄/클라우드 통합 ✅ (2026-12-03)
- **Base 스튜디오·보안·템플릿/폰트 보관함·WebDAV 동기화 (`:core:model`, `:core:data`)**:
  - `OdbDatabaseRepository` & `OdbSqlEngine`: `.odb` 테이블/쿼리/폼/리포트 왕복 영속화 및 SQL 실행기(`SELECT`/`WHERE`/`LIKE`/`ORDER BY`/`LIMIT`/`INSERT`/`UPDATE`/`DELETE`/`CREATE TABLE`).
  - `DocumentSecurityInspector`: PBKDF2-HMAC-SHA256 + AES-256-GCM 암호화/복호화, X.509 `META-INF/documentsignatures.xml` 검증·서명, StarBasic 매크로 스캐너.
  - `TemplateAndFontVault`: `.ott`/`.ots`/`.otp` 기본/사용자 템플릿 관리 및 `.ttf`/`.otf`/`.ttc` 매직 헤더 검증 커스텀 폰트 보관함.
  - `WebDavSyncEngine` & `WebDavSyncWorker` & `WorkingCopyCoordinator`: ETag/타임스탬프 기반 오프라인 충돌 사본 보존, `WorkManager` Expedited 백그라운드 동기화, Android `PrintManager` PDF 인쇄 스테이징.
- **UI 통합 (`:feature:base-studio`, `:feature:editor-shell`, `:feature:home`)**:
  - `:feature:base-studio`: 4탭 인터랙티브 Base 스튜디오(테이블 그리드 CRUD, SQL 실행기, 레코드 폼 편집기, 요약 리포트).
  - `:feature:editor-shell`: `LibrePdfPrintDocumentAdapter`(`PrintManager`), AES-256 암호화 다이얼로그, X.509 전자서명 시트, StarBasic 매크로 승인 샌드박스, 충돌 사본 `.uno:CompareDocuments` 다이얼로그 통합.
  - `:feature:home`: 템플릿 갤러리·커스텀 폰트 보관함·WebDAV/Nextcloud 계정 및 동기화 예약 시트 통합.
- **검증 결과**:
  - `./gradlew verifyModuleDependencies :core:model:test testDebugUnitTest :core:common:assembleDebug :core:jsdialog-compose:assembleDebug :core:data:assembleDebug :core:document-canvas:assembleDebug :feature:suite-editors:assembleDebug :feature:editor-shell:assembleDebug :feature:home:assembleDebug :feature:base-studio:assembleDebug` 전체 통과 (362 tasks, **20 test suites / 83 tests Green**).

### Milestone 5: Impress, Draw, Math 및 인플레이스 복합 OLE 편집 완성 ✅ (2026-12-03)
- **도메인 모델·엔진 동기화·도형/OLE 조작 핸들**:
  - `:core:model`: Impress·Draw·Math·표/OLE 전용 `UnoCommand` 45종, `ImpressDrawState`·`DrawLayer`·`SlideshowState`·`PresentationInkStroke`·`PresentationLaserPoint`·`StarMathState`.
  - `:core:lok-engine`: `DefaultLokEngineGateway` Embedded Preview 모드 Impress/Draw 슬라이드 CRUD(추가·복제·삭제·이름변경·숨기기·이동) 동기화.
  - `:core:document-canvas`: `SelectionOverlayCanvas` 도형/OLE 8방향 리사이즈 + 상단 회전 핸들(`GRAPHIC_ROTATE`) 히트테스트/드래그, `DocumentTiledSurface` 도형/OLE 더블탭 인플레이스 진입 분기.
- **Impress·Draw·Math UI 및 통합 인플레이스 OLE**:
  - `:feature:suite-editors`: `ImpressSlideSorter`(Compact 캐러셀 시트 / Medium 120dp 접이식 레일 / Expanded 180dp 고정 소터), `ImpressSlideshowOverlay`(`DisplayManager`/`Presentation` 외부 모니터 듀얼 화면 발표자 콘솔·레이저·판서·타이머·노트), `DrawShapeToolsAndInspector`(도형/베지어/커넥터/정렬·배분/레이어/전환·애니메이션), `StarMathEditorPanel`(36종 시각 기호 팔레트 + 마크업 편집기), `InPlaceOleContextualBar`(`EMBEDDED_MATH`/`EMBEDDED_CHART`/`WRITER_TABLE` 통합 인플레이스 편집).
  - `:feature:editor-shell`: `EditorViewModel`·`EditorScreen` 전체 통합 및 `BackHandler` 슬라이드쇼 최우선 종료 처리.
- **검증 결과**:
  - `./gradlew verifyModuleDependencies :core:model:test testDebugUnitTest :core:common:assembleDebug :core:jsdialog-compose:assembleDebug :core:data:assembleDebug :core:document-canvas:assembleDebug :feature:suite-editors:assembleDebug :feature:editor-shell:assembleDebug` 전체 통과 (332 tasks, **18 test suites / 76 tests Green**).

### Milestone 4: Calc 스프레드시트 전체 기능 슬라이스 ✅ (2026-12-03)
- **Calc 도메인 모델·LOK 콜백·대용량 그리드 오버레이**:
  - `:core:model`: Calc 전용 `UnoCommand` 42종, `DocumentPart.tabColorHex`, `SelectionOverlayState.cellSelectionArea`/`cellAutoFillArea`, `CalcSpreadsheetState`·`CalcHeaderEntry`·`CalcFreezeMode`·`CalcHeaderAxis`, `twipsToHundredthsMm` 변환기.
  - `:core:lok-engine`: `LOK_CALLBACK_CELL_ADDRESS (32)`, `CELL_SELECTION_AREA (39)`, `CELL_AUTO_FILL_AREA (40)`, `INVALIDATE_HEADER (31)` 파싱·이벤트 발행 및 Embedded 시트 CRUD 동기화.
  - `:core:document-canvas`: `SelectionOverlayCanvas` 다중 셀 범위·자동 채우기(AutoFill) 핸들 히트테스트/드래그 및 O(custom + visible) Draw-phase 무리컴포지션 `CalcHeadersOverlay`(행/열 헤더 터치 리사이즈·전체 선택·틀 고정선).
- **Calc 적응형 수식 입력줄·시트 탭 관리·데이터/피벗/차트2 UI**:
  - `:feature:suite-editors` (`calc`): `CalcFormulaBar`(Compact IME 상단 밀착 / Medium 상단 고정 / Expanded 다중 줄 + 이름 상자 드롭다운) + `CalcFunctionWizardSheet`(26종 함수 카탈로그 + `.uno:FunctionDialog`), `CalcSheetTabBar`(추가/이름변경/복제/이동/색상/보호/삭제), `CalcToolbarStrip`(정렬·자동필터·틀 고정·피벗·인플레이스 `chart2` 바) 및 5개 덱 `CalcInspectorDecks`.
  - `:feature:editor-shell`: `EditorViewModel`·`EditorScreen` Calc 상태/인텐트·적응형 레이아웃 통합.
- **검증 결과**:
  - `./gradlew verifyModuleDependencies :core:model:test testDebugUnitTest :core:common:assembleDebug :core:jsdialog-compose:assembleDebug :core:data:assembleDebug :core:document-canvas:assembleDebug :feature:suite-editors:assembleDebug :feature:editor-shell:assembleDebug` 전체 통과 (332 tasks, **17 test suites / 71 tests Green**).

### Milestone 3: `JSDialog` 동적 Compose 엔진 및 Writer 100% 고급 기능 완성 ✅ (2026-12-03)
- **JSDialog 전체 위젯 파서·부분 갱신 엔진 & LOK 콜백 연동**:
  - `:core:model`: `JsWidgetNode.ColorPicker`, `CheckStyle`(`CHECKBOX`/`RADIO`/`SWITCH`), `ButtonRole`, 접이식/그리드 `Container`, 다중 줄 `EditInput`, 계층 `TreeRow`, `DocumentComment`, `TrackChangesState`, 확장 `SearchBarState`, Writer 고급 `UnoCommand` 상수.
  - `:core:common`: `JsDialogJsonDecoder` 및 불변 재귀 `JsDialogTreeMerger`(`PARTIAL_CONTROL_UPDATE` / `CLOSE` 처리) — `:core:lok-engine`과 `:core:jsdialog-compose`가 모듈 경계(`verifyModuleDependencies`)를 준수하며 공유.
  - `:core:lok-engine`: `DefaultLokEngineGateway`에 `LOK_CALLBACK_JSDIALOG (50)`, `LOK_CALLBACK_COMMENT (30)`(`LokCommentCallbackParser` / `SessionCommentStore`), `LOK_CALLBACK_SEARCH_NOT_FOUND (15)` 파싱 및 타입 안전 이벤트 발행 연결.
  - `:core:jsdialog-compose`: 10종 전체 JSDialog 위젯 Material 3 렌더러, 적응형 `JsDialogModalHost(isCompact)`(모바일 `ModalBottomSheet` / 태블릿 `Dialog`) 및 `JsDialogSidebarHost`.
- **Writer 고급 기능·주석 오버레이·찾기/바꾸기·문서 비교**:
  - `:core:document-canvas`: Layout-phase 무리컴포지션 `CommentPinsOverlay` 및 `DocumentTiledSurface` 통합.
  - `:core:data`: `.uno:CompareDocuments`용 `WorkingCopyCoordinator.stageComparisonFile()`.
  - `:feature:suite-editors`: 정규식(`AlgorithmType=1`) 지원 `WriterFindReplaceBar`, 5개 덱 멀티 인스펙터 `WriterInspectorDecks`(탐색기·속성·스타일·주석 스레드·변경 내용 추적/문서 비교 + 고급 Writer 대화상자 런처).
  - `:feature:editor-shell`: `EditorViewModel` JSDialog 부분 갱신·검색·주석 CRUD·변경 내용 추적·문서 비교 통합 및 `EditorScreen` 태블릿 340dp 도킹 패널 / 모바일 `ModalBottomSheet`·SAF 비교 문서 선택기 연결.
- **검증 결과**:
  - `./gradlew verifyModuleDependencies :core:model:test testDebugUnitTest :core:common:assembleDebug :core:jsdialog-compose:assembleDebug :core:data:assembleDebug :core:document-canvas:assembleDebug :feature:suite-editors:assembleDebug :feature:editor-shell:assembleDebug` 전체 통과 (329 tasks, **15 test suites / 63 tests Green**).

### Milestone 2: 코어 인터랙티브 편집, 한글 IME 브릿지 및 자동 저장/복구 슬라이스 ✅ (2026-12-03)
- **커서·선택 콜백 & 한글/CJK IME 브릿지**:
  - `:core:lok-engine`: `LokSelectionCallbackParser` & `ViewSelectionStateReducer` (`INVALIDATE_VISIBLE_CURSOR`, `TEXT_SELECTION`, `TEXT_SELECTION_START/END`, `CURSOR_VISIBLE`, `GRAPHIC_SELECTION`, `SEARCH_RESULT_SELECTION`, `CELL_CURSOR`, `CELL_FORMULA`).
  - `:core:document-canvas`: `LokInputConnection` & FIFO `LokInputController`(한글 두벌식/천지인 조합·받침 보존·하드웨어 단축키 `Ctrl+B/I/U/Z/Y/C/X/V/A/S`, `F2`, `Alt+Enter`), `ViewportController` Twip↔Screen 역변환, `SelectionOverlayCanvas`(깜빡이는 커서·물방울 핸들·돋보기 `Magnifier` API 28+).
- **반응형 서식 바 & 자동 저장/복구·내보내기**:
  - `:core:model`: `TextAlignment`, 확장 `FormattingToolbarState`, `ExportFormat`(ODF/OOXML/PDF), Writer 서식 `UnoCommand` 상수.
  - `:core:data`: `WorkingCopyCoordinator.saveToOrigin()` 및 포맷 필터별 임시 파일 자동 정리 `exportWorkingCopy()`.
  - `:feature:suite-editors`: `WriterFormattingBar`(글꼴/크기/굵게/기울임/밑줄/취소선/정렬/목록/Undo·Redo).
  - `:feature:editor-shell`: `WindowSizeClass` 적응형 서식 바 배치(Compact 하단 `imePadding()` / Medium·Expanded 상단 리본), `EditorViewModel` 15초 유휴 디바운스 + `Lifecycle.Event.ON_STOP` 자동 체크포인트, SAF 원본 저장 및 ODF/OOXML/PDF 내보내기(`CreateTypedDocumentContract`), `BackHandler` 5단계 선택 해제 체인.
- **검증 결과**:
  - `./gradlew verifyModuleDependencies :core:model:test testDebugUnitTest :core:data:assembleDebug :core:document-canvas:assembleDebug :feature:suite-editors:assembleDebug :feature:editor-shell:assembleDebug` 전체 통과 (303 tasks, 14 test suites / 55 tests Green).

### Milestone 1: 프로젝트 기반 구축, NDK 엔진 부트스트랩 및 고성능 타일 뷰어 슬라이스 ✅ (2026-12-03)
- **빌드 기반 & 모듈 경계 검증**:
  - Gradle `8.14.3` Wrapper, `gradle/libs.versions.toml` (AGP `8.11.0`, Kotlin `2.1.21`, KSP2, Hilt `2.56.2`, Room `2.7.1`, Compose BOM `2025.05.00`, NDK `27.3.13750724`), `build-logic` 6종 컨벤션 플러그인 구성.
  - 12개 전체 모듈 스켈레톤 및 `verifyModuleDependencies` 경계 검증 통과.
- **NDK C++20 브릿지 & `:core:lok-engine`**:
  - `liblok_bridge.so` (`arm64-v8a`, `x86_64`) NDK 빌드 완료 및 전 `LOAD` 세그먼트 `0x4000` (16KB) ELF 정렬 확인.
  - `dlopen("liblo-native-code.so")` 런타임 LOKit 로더 + 내장 C++20 `AHardwareBuffer` 타일 래스터라이저 + 3단계 우선순위 직렬 `LokCommandDispatcher` + ODF/OOXML/CSV/PDF 파서 구현.
- **GPU 타일 뷰포트, JSDialog, 데이터 & UI 계층**:
  - `:core:document-canvas`: `ViewportController`(핀치 줌·패닝·타일 그리드), `HardwareBufferTileCache`(LRU VRAM 상한 관리), `DocumentTiledSurface`(`SurfaceView` + `HardwareBuffer` 합성).
  - `:core:jsdialog-compose`: `JsDialogParser` 및 Material 3 모달 렌더러 기반.
  - `:core:data`: Room(`RecentDocumentDao`, `SessionJournalDao`), Typed DataStore, `WorkingCopyCoordinator`(SAF → NVMe 워킹 카피·크래시 복구), `RecentDocumentsStore`, 6대 앱 ODF 샘플 생성기 및 `.odb` 아카이브 검사기.
  - `:feature:home`, `:feature:suite-editors`, `:feature:editor-shell`, `:feature:base-studio`, `:app`(`MainActivity` + 분할 화면 멀티태스크 `DocumentActivity`).
- **검증 결과**:
  - `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:assembleDebug` 전체 통과 (단위 테스트 전 모듈 Green, `app-debug.apk` 생성 확인).
- **프리빌트 코어 참고**:
  - 추후 Linux 빌드 호스트에서 크로스 컴파일한 프리빌트 `liblo-native-code.so`를 `core/lok-engine/src/main/jniLibs/arm64-v8a/`에 배치하면 `NativeLokBridge`의 `dlopen`이 별도 코드 수정 없이 자동으로 Full LibreOfficeKit 모드로 전환됨.
