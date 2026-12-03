# LibreProject 진행 상태 (`PROGRESS.md`)

> 기준 설계서: [ARCHITECTURE.md](file:///d:/princebyun/Android/LibreProject/ARCHITECTURE.md)  
> 형상관리 저장소 (`origin`): https://github.com/princebyun/LibreProject.git

---

## [최근 인계 메모 (Current Handoff)]

- **현재 작업 브랜치 및 빌드 상태**
  - **브랜치**: `main` (`origin` = `https://github.com/princebyun/LibreProject.git`, Milestone 4 + Milestone 5 전체 구현 완료 및 푸시 마감)
  - **빌드/테스트 상태**: **정상 빌드 및 전체 단위 테스트 통과** (`./gradlew verifyModuleDependencies :core:model:test testDebugUnitTest :core:common:assembleDebug :core:jsdialog-compose:assembleDebug :core:data:assembleDebug :core:document-canvas:assembleDebug :feature:suite-editors:assembleDebug :feature:editor-shell:assembleDebug` → `BUILD SUCCESSFUL`, 332 tasks, **18 test suites / 76 tests Green**, `:app:compileDebugKotlin` 포함)
  - **호스트 참고**: 이번 검증 호스트는 Linux `aarch64`여서 Kotlin/Compose 컴파일·단위 테스트·AAR 조립은 모두 검증되었으나, 공식 Android NDK(`ndk-build`)가 `x86_64` 호스트만 지원하므로 `x86_64` PC 복귀 시 `./gradlew :app:assembleDebug`로 최종 APK 조립을 1회 확인 권장 (Milestone 2~5 작업에서 C++ ABI 변경 없음).
- **이번 세션 완료 항목 (Milestone 4 + Milestone 5 전체 구현 완료)**
  - **Milestone 4 (Calc 스프레드시트 전체 기능 슬라이스)**:
    - `:core:model` & `:core:lok-engine`: Calc 전용 `UnoCommand` 42종, `DocumentPart.tabColorHex`, `SelectionOverlayState.cellSelectionArea`·`cellAutoFillArea`, `CalcSpreadsheetState`·`CalcHeaderEntry`·`CalcFreezeMode`·`CalcHeaderAxis`, `LOK_CALLBACK_CELL_ADDRESS (32)`·`CELL_SELECTION_AREA (39)`·`CELL_AUTO_FILL_AREA (40)`·`INVALIDATE_HEADER (31)` 파싱 및 Embedded 시트 CRUD 동기화.
    - `:core:document-canvas`: `SelectionOverlayCanvas` 다중 셀 범위·자동 채우기(AutoFill) 핸들 드래그 및 O(custom + visible) Draw-phase 무리컴포지션 `CalcHeadersOverlay`(행/열 헤더 터치 리사이즈·전체 선택·틀 고정선).
    - `:feature:suite-editors/calc` & `:feature:editor-shell`: `WindowSizeClass` 적응형 `CalcFormulaBar`(Compact IME 상단 밀착 / Medium 상단 고정 / Expanded 다중 줄 + 이름 상자 드롭다운) + `CalcFunctionWizardSheet`(26종 카탈로그 + `.uno:FunctionDialog`), `CalcSheetTabBar`(추가·이름변경·복제·이동·색상·보호·삭제), `CalcToolbarStrip`(정렬·자동필터·틀 고정·피벗·인플레이스 `chart2` 바) 및 5개 덱 `CalcInspectorDecks` 통합.
  - **Milestone 5 (Impress, Draw, Math 및 인플레이스 복합 OLE 편집 완성)**:
    - `:core:model` & `:core:lok-engine`: Impress·Draw·Math·표/OLE 전용 `UnoCommand` 45종, `ImpressDrawState`·`DrawLayer`·`SlideshowState`·`PresentationInkStroke`·`PresentationLaserPoint`·`StarMathState`, Embedded Impress/Draw 슬라이드 CRUD 동기화.
    - `:core:document-canvas`: `SelectionOverlayCanvas` 도형/OLE 8방향 리사이즈 + 상단 회전 핸들(`GRAPHIC_ROTATE`) 히트테스트·드래그, `DocumentTiledSurface` 도형/OLE 더블탭 인플레이스 진입 분기(`clickCount = 2`).
    - `:feature:suite-editors` (`impress`, `draw`, `math`, `InPlaceOleContextualBar`) & `:feature:editor-shell`: 적응형 `ImpressSlideSorter`(Compact 캐러셀 시트 / Medium 120dp 접이식 레일 / Expanded 180dp 고정 패널), `ImpressSlideshowOverlay`(`DisplayManager`/`Presentation` 외부 모니터 듀얼 화면 발표자 콘솔·레이저·4색 판서·타이머·발표자 노트), `DrawShapeToolsAndInspector`(도형/베지어/커넥터/정렬·배분/레이어/전환·애니메이션), `StarMathEditorPanel`(36종 시각 기호 팔레트 + 마크업 편집기), `InPlaceOleContextualBar`(`EMBEDDED_MATH`/`EMBEDDED_CHART`/`WRITER_TABLE` 통합 인플레이스 편집) 및 `BackHandler` 슬라이드쇼 최우선 종료 통합.
  - **단위 테스트**: Milestone 4~5에서 총 13개 테스트 신규 추가 → 전 모듈 **18개 스위트 76개 단위 테스트 전원 통과**.
- **중단 지점 및 주의사항**
  - Milestone 4 + Milestone 5 범위가 미완성 코드·`TODO` 없이 완전히 마감되어 `main`에 반영됨.
  - `x86_64` PC 복귀 시 `./gradlew :app:assembleDebug`로 최종 APK 조립 확인 권장.
  - **아직 연결하지 않은 로직 (Milestone 6 대상)**: `:feature:base-studio` 내장 Firebird/SQLite `.odb` 테이블 그리드 편집·SQL 쿼리 실행기·폼/리포트 실행, 비밀번호 암호화 저장·X.509 전자서명(`xmlsecurity`), 사용자 승인 샌드박스 StarBasic 매크로 실행기, 템플릿(`.ott`/`.ots`/`.otp`)·커스텀 폰트 보관함, Android `PrintManager` 시스템 인쇄, WebDAV/Nextcloud `WorkManager` 백그라운드 동기화 및 오프라인 충돌 사본 비교 플로우.
- **다음 PC 첫 작업 지시서**
  - **Milestone 6**(LibreOffice Base 스튜디오, 보안, 매크로 및 인쇄/클라우드 통합)에 착수하세요:
    1. `feature/base-studio/`의 `.odb` 아카이브 파서·뷰모델을 확장해 테이블 데이터 그리드 CRUD, SQL 쿼리 빌더/실행기, 폼/리포트 실행 UI를 완성하고, `:core:data`에 템플릿/커스텀 폰트 보관함·WebDAV/Nextcloud `WorkManager` 동기화 및 오프라인 충돌 사본 감지 로직을 추가하세요.
    2. `feature/editor-shell/`에 암호화 저장/X.509 전자서명 상태 배지·StarBasic 매크로 승인 샌드박스 다이얼로그·Android `PrintManager` PDF 인쇄 어댑터를 통합하세요.

---

## 완료된 마일스톤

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
