# LibreProject 진행 상태 (`PROGRESS.md`)

> 기준 설계서: [ARCHITECTURE.md](file:///d:/princebyun/Android/LibreProject/ARCHITECTURE.md)  
> 형상관리 저장소 (`origin`): https://github.com/princebyun/LibreProject.git

---

## [최근 인계 메모 (Current Handoff)]

- **현재 작업 브랜치 및 빌드 상태**
  - **브랜치**: `main` (`origin` = `https://github.com/princebyun/LibreProject.git`, Milestone 2 + Milestone 3 전체 구현 완료 및 푸시 마감)
  - **빌드/테스트 상태**: **정상 빌드 및 전체 단위 테스트 통과** (`./gradlew verifyModuleDependencies :core:model:test testDebugUnitTest :core:common:assembleDebug :core:jsdialog-compose:assembleDebug :core:data:assembleDebug :core:document-canvas:assembleDebug :feature:suite-editors:assembleDebug :feature:editor-shell:assembleDebug` → `BUILD SUCCESSFUL`, 329 tasks, **15 test suites / 63 tests Green**, `:app:compileDebugKotlin` 포함)
  - **호스트 참고**: 이번 세션 검증 호스트는 Linux `aarch64`여서 Kotlin/Compose 컴파일·단위 테스트·AAR 조립은 모두 검증되었으나, 공식 Android NDK(`ndk-build`)가 `x86_64` 호스트만 지원하므로 `x86_64` PC 복귀 시 `./gradlew :app:assembleDebug`로 최종 APK 조립을 1회 확인 권장 (Milestone 2~3 작업에서 C++ ABI 변경 없음).
- **이번 세션 완료 항목 (Milestone 2 + Milestone 3 전체 구현 완료)**
  - **Milestone 2 (코어 인터랙티브 편집·한글 IME·자동 저장/복구)**:
    - `:core:lok-engine`: `LokSelectionCallbackParser`, `ViewSelectionStateReducer`, `DefaultLokEngineGateway` 커서/선택/핸들/셀/도형/검색 콜백 파싱 및 `SelectionChanged` 발행.
    - `:core:document-canvas`: 한글/CJK 조합형 `LokInputConnection` + FIFO `LokInputController`(받침 유실 방지·하드웨어 단축키), `ViewportController` Twip↔Screen 역변환, Draw-phase Zero-Recomposition `SelectionOverlayCanvas`(커서·물방울 핸들·`Magnifier`).
    - `:core:data` & `:feature:suite-editors` & `:feature:editor-shell`: `WorkingCopyCoordinator.saveToOrigin()` / `exportWorkingCopy()`, 반응형 `WriterFormattingBar`, `WindowSizeClass` 적응형 배치, 15초 유휴 + `ON_STOP` 자동 체크포인트, SAF 원본 저장·내보내기(`CreateTypedDocumentContract`), `BackHandler` 다단계 선택 해제 체인.
  - **Milestone 3 (`JSDialog` 동적 Compose 엔진 & Writer 100% 고급 기능)**:
    - `:core:model` & `:core:common`: 10종 `JsWidgetNode`(`ColorPicker`·`CheckStyle`·`ButtonRole`·접이식/그리드 컨테이너·다중 줄 입력·계층 `TreeRow`), Writer 고급 `UnoCommand`·`SearchBarState`·`DocumentComment`·`TrackChangesState`, 공유 `JsDialogJsonDecoder` + 불변 재귀 `JsDialogTreeMerger`(`PARTIAL_CONTROL_UPDATE` / `CLOSE`).
    - `:core:lok-engine`: `LOK_CALLBACK_JSDIALOG (50)`, `LOK_CALLBACK_COMMENT (30)`(`LokCommentCallbackParser` / `SessionCommentStore`), `LOK_CALLBACK_SEARCH_NOT_FOUND (15)` 콜백 연결.
    - `:core:jsdialog-compose`: 10종 전체 위젯 Material 3 렌더러, 적응형 `JsDialogModalHost(isCompact)`(모바일 바텀시트 / 태블릿 다이얼로그) 및 `JsDialogSidebarHost`.
    - `:core:document-canvas` & `:core:data`: Layout-phase 무리컴포지션 `CommentPinsOverlay`, `.uno:CompareDocuments`용 `WorkingCopyCoordinator.stageComparisonFile()`.
    - `:feature:suite-editors` & `:feature:editor-shell`: 정규식 지원 `WriterFindReplaceBar`, 5개 덱 멀티 인스펙터 `WriterInspectorDecks`(탐색기·속성·스타일·주석 스레드·변경 내용 추적/문서 비교 + 고급 Writer 대화상자 런처), `EditorViewModel`·`EditorScreen` 통합(태블릿 340dp 도킹 패널 / 모바일 바텀시트 + SAF 비교 파일 선택기).
  - **단위 테스트**: 총 33개 테스트 신규 추가 → 전 모듈 **15개 스위트 63개 단위 테스트 전원 통과**.
- **중단 지점 및 주의사항**
  - Milestone 2~3 범위가 미완성 코드·`TODO` 없이 완전히 마감되어 `main`에 반영됨.
  - `x86_64` PC 복귀 시 확인 사항: (1) `./gradlew :app:assembleDebug`로 APK 조립 확인, (2) 선택적 네이티브 고도화로 `lok_bridge_jni.cpp`에 `nativeSetTextSelection`(`LOK_SETTEXTSELECTION_START/END`) 추가 검토.
  - 사소한 경고 1건: `WriterInspectorDecks.kt`의 `Icons.Outlined.CompareArrows` deprecated 경고 → 추후 수정 시 `Icons.AutoMirrored.Outlined.CompareArrows`로 교체 권장.
  - **아직 연결하지 않은 로직 (Milestone 4 대상)**: Calc 스프레드시트 전용 UI(`:feature:suite-editors` 내 `calc` 패키지 — 하단 시트 탭 바, 행/열 헤더 리사이즈·틀 고정, 셀 커서·다중 범위·자동 채우기 핸들, 적응형 수식 입력줄 + 함수 마법사, 정렬/자동 필터·피벗 테이블·조건부 서식·인플레이스 차트 편집).
- **다음 PC 첫 작업 지시서**
  - **Milestone 4**(`Calc` 스프레드시트 전체 기능 슬라이스)에 착수하세요:
    1. `core/model/.../DocumentModels.kt` 및 `core/lok-engine/.../DefaultLokEngineGateway.kt`에 Calc 전용 UNO 명령(시트 추가/삭제/복제/이름변경/보호, 틀 고정, 정렬/자동 필터, 피벗 테이블, 조건부 서식, 데이터 유효성 검사, 차트 삽입)과 셀 커서/수식줄 상태 모델을 확장하세요.
    2. `core/document-canvas/`에 Calc 셀 범위·자동 채우기(AutoFill) 핸들 및 행/열 헤더 리사이즈 오버레이를 구현하고, `feature/suite-editors/src/main/kotlin/com/libreproject/feature/suite/calc/`에 시트 탭 바·적응형 수식 입력줄(`LOK_CALLBACK_CELL_FORMULA`)·함수 마법사(`fx`)를 작성해 `EditorScreen`/`EditorViewModel`과 통합하세요.

---

## 완료된 마일스톤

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
