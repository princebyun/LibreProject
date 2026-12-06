# LibreProject 진행 상태 (`PROGRESS.md`)

> 기준 설계서: [ARCHITECTURE.md](ARCHITECTURE.md)  
> 형상관리 저장소 (`origin`): https://github.com/princebyun/LibreProject.git

---

## [최근 인계 메모 (Current Handoff)]

- **현재 작업 브랜치 및 빌드 상태**
  - **브랜치**: `main`. 묶음 1~4-⑮ = `df3ca05`, 빌드 스크립트 복구·테스트 서명 = `ec06b22`, **전체 재점검 후속(링크 누락·데이터 손실 4건) = 이 메모와 같은 커밋**, 모두 `origin/main`에 푸시됨. **WIP 브랜치 없음, 미완성 코드 없음(정상 빌드 완료).**
  - **빌드/테스트 상태**: aarch64 Linux(JDK `17.0.21` / Android SDK, `/home/droid/libre-build` ext4 스테이징)에서 `verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug` 통과(**exit 0, 단위 테스트 202건 / 실패 0건**). 검증 후 Gradle 데몬 종료 확인.
  - **Release APK 재생성·서명 완료 (2026-12-06)**: 빌드 스크립트 2종(`build-android-apk.sh`·`.ps1`)에서 삭제된 `embedded_rasterizer.cpp` 컴파일 항목 제거, **누락돼 있던 `-ljnigraphics` 추가(+`-Wl,--no-undefined`로 미해결 심볼을 링크 단계에서 차단)** — 이전 스크립트 빌드본(`ec06b22` 이전 산출물 포함)은 `AndroidBitmap_*`가 미해결이라 `liblok_bridge.so` 로드 실패 위험이 있었음. 이제 `Android.mk`와 컴파일·링크 옵션 일치. 이 PC에 LibreProject 전용 **테스트 서명 키**를 새로 만들어 `/home/droid/.libre-signing/`(`libre-release.keystore` + `keystore.properties`, 저장소 밖·비추적, HopAppProject 키와 별개)에 두었고, `bash scripts/build-android-apk.sh --release`가 자동 v2 서명 → `dist-apk/LibreProject-1.0.0-android-release.apk`(5.60 MB, SHA-256 `4a26fd71…2f5966`, 인증서 `CN=LibreProject Local Test`, `.so` 8개 16KB 정렬 PASS). 다른 PC에는 이 키가 없으므로 그 PC에서 만든 APK는 미서명이거나 다른 키로 서명됨(설치 전 기존 앱 삭제 필요). 스토어 배포 시에는 별도 정식 키 사용. **주의: 이 APK(`4a26fd71…`)는 데이터 손실 4건 수정 이전 코드로 빌드됨 → 실기기 테스트 전에 재빌드.**
- **이번 세션 완료 항목 — 전체 재점검 후 데이터 손실 4건 수정 (2026-12-06, 단위 테스트 202건 통과)**
  - **충돌 비교 대상**: "변경 내용 비교"가 로컬 작업본의 복사본(충돌 사본)과 비교해 항상 차이 없음으로 보이던 문제 → 원본(외부 수정본)의 새 사본과 비교(`EditorDocumentServicesHandler.resolveConflictByCompare`). 비교한 원본 버전의 수정 시각을 새 충돌 기준으로 채택(`EditorPersistence.acceptOriginBaseline` → `WorkingCopyCoordinator.acceptOriginBaseline`)해 병합본을 저장할 수 있게 함. 충돌 사본은 그대로 보존.
  - **크래시 복구 기준 시각**: 복구 시 기준을 원본의 *현재* 시각으로 덮어써 이후 저장이 원격 변경을 덮어쓰던 문제 → 원본 쓰기 성공마다 저널 `originLastModifiedMillis` 갱신(`SessionJournalDao.updateOriginBaseline`, 스키마 변경 없음), 복구 시 저널 값을 기준으로 사용.
  - **Base SQL WHERE**: `AND`/`OR` 뒤를 통째로 리터럴로 읽어 문자열 비교로 거의 모든 행을 UPDATE/DELETE하던 문제 → 따옴표 인식 토크나이저 + 재귀 하강 파서(`AND`/`OR`/`NOT`/괄호/`NOT LIKE`, `"열"` 식별자), 해석 불가 절은 행 변경 없이 오류. `''`/`""` 이스케이프 해제, LIKE 정규식 1회 생성.
  - **원본 복원 실패 시 백업 보존**: `SafeOriginWriter`가 복원 실패에도 백업을 지우던 문제 → 백업 유지 + 경로를 담은 `OriginRestoreFailedException`(취소는 그대로 전파).
  - **빌드 스크립트 링크 누락**: `-ljnigraphics` + `-Wl,--no-undefined` 추가(아래 Release APK 항목).
  - 신규 테스트: `OdbSqlEngineTest`(6), `SafeOriginWriterTest.write_keepsTheBackupWhenRestoringTheOriginFailsToo`, `WorkingCopyCoordinatorTest` 기준 시각 2건, `EditorViewModelTest` 충돌 해결 후 비교 대상·저장 성공 검증.
- **이번 세션 완료 항목 — 빌드 스크립트 복구·테스트 서명 (2026-12-06)**
  - `scripts/build-android-apk.sh`·`scripts/build-android-apk.ps1`: ⑫에서 삭제된 `embedded_rasterizer.cpp`를 NDK `clang++` 입력에서 제거(`Android.mk`와 동일하게 `lok_bridge_jni.cpp`만). `.sh`는 실제 Release 빌드로 검증, `.ps1`은 같은 한 줄 수정(Windows 미실행).
  - 이 PC 전용 테스트 서명 키 생성(`/home/droid/.libre-signing/`, 비추적) → 스크립트 자동 v2 서명 검증 완료.
  - 이 PC의 Claude Code 전역 규칙 `~/.claude/CLAUDE.md`가 `~/.gemini/GEMINI.md`를 import하도록 설정(프로젝트 `GEMINI.md`도 따르도록 명시).
- **직전 세션 완료 항목 — 묶음 4-⑮ 초대형 파일 단일 책임 분리 (동작 변경 없음, `df3ca05`)**
  - **`EditorViewModel` (2,431 → 355줄)**: 상태·인텐트·사이드이펙트는 `EditorContract.kt`, 인텐트는 도메인별 sealed 마커(`EditorIntent.Writer/Calc/Presentation/Canvas/DocumentServices`)로 묶어 VM의 `when`이 그룹 단위로 핸들러에 위임(양쪽 모두 exhaustive). 핸들러: `EditorWriterHandler`(검색·주석·비교), `EditorCalcHandler`, `EditorPresentationHandler`(Impress·Draw·슬라이드쇼·Math), `EditorCanvasInputHandler`(포인터 큐·롱프레스·핸들), `EditorDocumentServicesHandler`(인쇄·매크로·충돌·드롭). 저장 계열은 `EditorPersistence`(체크포인트·원본 저장·암호화·서명·내보내기·뒤로가기 저장·해제, `persistenceMutex`/`EditSequenceTracker` 소유), 열기·콜백 구독은 `EditorSessionController`, LOK 콜백→UiState는 순수 함수 `EditorLokEventReducer`. 공용 컨텍스트 `EditorHost`/`EditorDomainHandler`(`postUno`, `postUnoOnPart`, `pressEscape`).
  - **`EditorScreen` (1,535 → 248줄)**: `EditorRoute.kt`, `EditorTopBar.kt`, `EditorBottomChrome.kt`, `EditorAdaptiveWorkspace.kt`, `EditorSheetsAndDialogs.kt`(+`EditorDialogState`). 고정 패널/모달 시트에 중복되던 인스펙터 덱 호출 3종을 `EditorInspectorDeckContent` 하나로 통합.
  - **기타 11개**: `CalcToolsAndInspector` → `CalcToolbarStrip`/`CalcInspectorDecks`/`CalcDataAndStylesDecks`/`CalcReviewDecks`; `DrawShapeToolsAndInspector` → `DrawShapeToolbarStrip`/`ImpressDrawInspectorDecks`/`ImpressDrawDeckPanels`; `JsDialogRenderer` → +`JsDialogHosts`/`JsDialogCollectionWidgets`; `BaseStudioScreen` → +`BaseTablesTab`/`BaseSqlQueriesTab`/`BaseFormsAndReportsTabs`; `WriterInspectorDecks` → +`WriterReviewDecks`; `ImpressSlideshowOverlay` → +`SlideshowStage`/`ExternalSlideDisplay`; `OdbDatabaseRepository` → +`OdbSqlEngine`; `SelectionOverlayCanvas` → +`SelectionHandleGeometry`; `DocumentTiledSurface` → +`LibreTiledSurfaceView`; `DefaultLokEngineGateway`(768 → 433) → +`LokSessionRecord`/`LokNativeCallbackRouter`/`EmbeddedPartEditor`(Embedded 시트·슬라이드 목록 편집을 순수 함수로).
  - 선언 이동은 무손실 검증(원본 대비 줄 단위 비교, `private`→`internal` 승격만 차이). 신규 테스트: `EditorLokEventReducerTest`(6), `EmbeddedPartEditorTest`(7).
- **중단 지점 및 주의사항**
  - **작업 중이던 파일 없음.** 아래는 2026-12-06 전체 재점검(모듈 6개 묶음 병렬 검토 + High 이상 직접 재확인)에서 나온 **미수정 항목**입니다. ✔=코드로 직접 재확인, ○=검토 근거 있음, △=실기기·엔진 버전 의존.
  - **[다음 착수] 캔버스 High**: ✔ Calc에서 `CalcHeadersOverlay`(전체 크기 `pointerInput`)가 `SelectionOverlayCanvas` 위에 있어 자동 채우기·범위·도형 핸들 터치가 전부 막힘(`core/document-canvas/.../DocumentTiledSurface.kt` 오버레이 Box, `CalcHeadersOverlay.kt:285`) / ✔ `ViewportController.configureDocument`가 문서 크기 변경마다 스크롤을 0으로 초기화 / ✔ 하드웨어 키보드 데드키(^ ´)에서 `Character.toChars(음수)` 크래시, AltGr 문자 입력 불가(`LokInputConnection.kt:464`) / ✔ 툴바·단축키 줌 시 `viewportRevision`만 올라가 타일은 터치 전까지 갱신 안 됨(`DocumentTiledSurface.kt:187`) / ✔ API 26~28에서 `wrapHardwareBuffer` 미지원으로 타일 미표시(minSdk 26, `HardwareBufferTileCache.kt:187`) / ○ Calc 헤더가 1행·A열을 가림(뷰포트 인셋 없음) / ○ 타일 twip 폭 반올림으로 오버레이·탭 위치가 점점 어긋남(`ViewportController.kt:242`) / ○ 타일 캐시 96칸 < QHD 그리드 → 재렌더 반복.
  - **보안 High**: ✔ 서명 신뢰를 문서 내부 `trusted="true"` 속성으로 판정(위조 가능, `DocumentSecurityInspector.kt:384`) / ✔ 암호 보호가 `content.xml`만 암호화(썸네일·이미지·styles·매크로 평문), PBKDF2 10,000회 / ✔ `allowBackup="true"`에 백업 제외 규칙 없음 + 인쇄 PDF·작업 사본·compare_cache 미삭제 → 보호 문서 평문 유출 / ✔ 외부 노출 VIEW 필터가 `file://`+BROWSABLE 허용(내부 파일 덮어쓰기 경로) / ○ 매크로 정책 TRUSTED_ONLY 미적용 / ○ 열기마다 ZIP 전체를 메모리에 3회 해제(크기 제한 없음).
  - **기타 High**: ○ 스낵바가 닫기·인쇄 이벤트를 막음(에디터 `EditorRoute`, Base, 홈 공통 — Base는 "저장 후 닫기" 뒤 ~4초 편집 유실) / ○ Base 폼 입력값이 dirty로 안 잡혀 뒤로가기 시 유실, 저장 쿼리 칩이 DML을 즉시 실행 / ○ 뒤로가기 저장 중 진행 표시·입력 차단 없음 / ✔ 외부 디스플레이 레이저·판서가 레터박스 무시(`ExternalSlideDisplay.kt:117`), ✔ 발표 중 HDMI 연결 시 다음 조작 전까지 빈 화면, ✔ 전환 시간 슬라이더가 드래그 프레임마다 UNO 전송·수정 표시 / ○ `AHardwareBuffer`를 참조 획득 없이 써서 취소 시 해제 후 쓰기 위험(`lok_bridge_jni.cpp`) / ○ Full LOK에서도 문서 구조를 Embedded 파서로 읽음.
  - **Full LOK 번들 시 즉시 문제(현재 잠재)**: ✔ `paintPartTile`에 업스트림 master의 `nMode`(4번째 인자) 없음 → 인자 밀림·힙 오버플로. 연결할 LibreOffice 버전 고정 후 맞출 것. **참고: "Office vtable에 `sendDialogEvent` 슬롯 누락" 주장은 업스트림 master 헤더 확인 결과 사실이 아님(현 배치가 맞음, (h) 판단도 유효) — 슬롯을 추가하지 말 것.**
  - **Medium 요약**: 비 ODF 문서 "암호화" 시 세션 내 모든 저장 실패, 복구본이 계속 크래시하면 원본으로 돌아갈 방법 없음, WebDAV URL 미인코딩·영구 오류 무한 재시도·Android 8~11 expedited 실패, SAF 영구 권한 미반환/폴백 없음, 한글 테이블·열 이름이 `__`로 변환, 대형 테이블 SQL 메인 스레드 실행, WebDAV 암호 Keystore 저장 실패 시 크래시, 엔진 호출 취소 미전파·이벤트 DROP_OLDEST, 함수 마법사 `=A1SUM(`, 커서 위치 미추적, Calc·Impress 주석 덱이 Writer 전용 UNO 전송(△), `.uno:MovePage`는 업스트림에 없음(△), 발표 중 화면 꺼짐·리모컨 키 미처리.
  - **리팩터링**: 인스펙터 덱(주석·변경 추적·스타일·탭 틀)이 Writer/Calc/Impress에 3중 복제(약 450~500줄 감축 가능, `feature/suite-editors` 내부 공통화). `EmbeddedPartEditor`/`applyEmbeddedPartCommand`는 Embedded 세션이 항상 읽기 전용이라 **실행되지 않는 코드**(⑮에서 분리·테스트했으나 삭제 또는 용도 재검토 필요), `JsDialogParser`·`OdbArchiveInspector`·미연결 `syncWorkingCopy` 등 죽은 코드, Room `fallbackToDestructiveMigration`(스키마 변경 시 복구 저널 소실).
  - ⑮ 관련: `ImpressSlideshowOverlay.kt`만 518줄(본체 Composable 하나가 389줄)로 목표(≤500)를 약간 초과.
  - ⑮ 범위 밖 500줄 초과 파일: `DocumentModels.kt`(714), `LokInputConnection.kt`(630), `ImpressSlideSorter.kt`(621), `CalcHeadersOverlay.kt`(610), `WorkingCopyCoordinator.kt`(532) — 필요 시 후속 분할.
  - 메뉴 열림 상태(`showExportMenu`/`showMoreMenu`)는 `EditorTopBar` 내부로 옮겨져 슬라이드쇼 종료 후 닫힌 상태로 돌아옴(그 외 다이얼로그 상태는 기존처럼 유지).
  - **⑭ 잔여 과제 유지**: WebDAV 백그라운드 업로드 ETag 미전달, `ShowError.detail` 영문 원문, 다크 모드 페이지 색, `values-en` 부재, 범위 밖 하드코딩 색·문자열.
  - **⑭ 관련 실기기 미검증**: `HiltWorkerFactory`로 `WebDavSyncWorker` 생성(on-demand WorkManager 초기화), 다크 모드에서 캔버스 데스크/플레이스홀더 색 전환.
  - **실기기 미검증 (묶음 1~3)**: Full LOK 전 경로(교정된 함수 테이블, 암호 콜백, stride/BGRA, 슬라이드쇼 `paintPartTile` 이미지, `user/fonts` 적재), 키보드 표시 시 캐럿 스크롤, 가로 폰 레이아웃, 외부 디스플레이 출력, Keystore 키 생성, SAF `ContentResolverWriteTarget`·스와이프 복구·`configChanges`·`intoExisting`, `setTextSelection`/`setGraphicSelection`·`restartInput` 후 조합.
  - **알려진 잔여 위험(후속 과제)**: (a) 뒤로가기 저장(`flushAndCloseSession`)은 충돌 검사 없이 원본을 덮어씀, (b) Drive류 프로바이더의 비동기 타임스탬프 갱신 시 허위 충돌 가능성, (c) `onCleared()` 시점 진행 중 네이티브 저장과 백그라운드 해제의 동시 실행 가능성, (d) `working_sessions/.origin_write_backups/` 잔존 정리 로직 없음, (e) 도형 핸들 드래그 중 리사이즈 미리보기 없음, (f) 조합 확정 대기 중 크롬 인텐트 최대 한 프레임 지연, (g) 미사용 `EditorIntent.SendDocumentLongPress` 호환 유지, (h) **JSDialog**: 업스트림에 `JSDIALOG` 콜백이 없고 프로젝트 상수 `50`은 업스트림 `INVALIDATE_SHEET_GEOMETRY`와 충돌, `sendDialogEvent`는 로그만 남기는 no-op, (i) 앱 자체 암호화 형식(AES-256-GCM, `content.xml.enc`)은 LibreOffice 데스크톱과 비호환 — 앱 안에서만 열림, (j) 서명은 이후 편집·재저장 시 사라짐, (k) 새로 가져온 글꼴은 앱 재실행 후 적용, (l) WebDAV 동기화는 기기 내 `file://` 문서만(SAF 미지원), Keystore 초기화 시 암호 재입력 필요, (m) Embedded 미리보기는 편집 불가(의도된 동작).
  - **로컬 빌드 기본 정책 (`GEMINI.md` 5절)**: 디버그 APK 생략, Release APK만 스크립트로 생성 후 데몬·캐시 정리.
- **다음 PC 첫 작업 지시서**
  - `git pull --ff-only origin main` 후 `testDebugUnitTest`로 **202건** 통과를 먼저 확인하세요.
  - **가장 먼저 캔버스 High 4건**: ① `core/document-canvas/.../DocumentTiledSurface.kt`의 오버레이 Box에서 `CalcHeadersOverlay`가 헤더 영역 밖 터치를 가로채지 않도록 포인터 영역을 헤더 띠로 한정(또는 단일 포인터 노드로 통합) ② `ViewportController.configureDocument`는 파트 변경 시에만 스크롤 초기화, 크기 변경은 현재 스크롤 유지 후 clamp ③ `LokInputConnection.kt:464` 데드키(`KeyCharacterMap.COMBINING_ACCENT`) 마스킹·`getDeadChar` 결합, AltGr 허용 ④ 뷰포트 revision 리스너에서 `surfaceView.onViewportTransformed()` 호출. 각각 단위 테스트 추가.
  - 이후 보안 High(백업 제외 규칙·`file://` 필터 제거·서명 상태 문구를 "검증 안 됨"으로·암호화 범위) → 실기기 스모크 테스트(재빌드한 서명 APK, 서명 키 준비는 아래 Release APK 항목 참고).
---

## [전체 코드 정밀 점검 및 리팩토링 인계서 (2026-12-04)]

> `D:\princebyun\Android\appProject`(`HopAppProject`)에서 해결했던 모바일·태블릿 터치/드래그, 한글 IME 조합/포커스, SAF 안전 저장, 생명주기 데이터 보호 기준을 동일하게 적용해 현재 소스를 전수 대조한 확정 이슈 목록입니다. *(이번 세션은 분석·인계 기록만 수행, 앱 소스 코드 무변경)*

### A. 데이터 무결성 · SAF 저장 · 생명주기 오류 (묶음 1 — ✅ 2026-12-04 전부 수정 완료, 상세는 최근 인계 메모 참조)

1. ✅ **[Critical] SAF(`content://`) 문서 저장 시 100% 허위 충돌 감지 및 원본 미반영**
   - **위치**: `core/data/src/main/kotlin/com/libreproject/core/data/DocumentOriginConnector.kt` (`L71-L76`), `core/data/src/main/kotlin/com/libreproject/core/data/WorkingCopyCoordinator.kt` (`L206-L225`), `feature/editor-shell/src/main/kotlin/com/libreproject/feature/editorshell/EditorViewModel.kt` (`L1457-L1490`)
   - **원인**: `AndroidDocumentOriginConnector.resolveMetadata()`가 SAF `content://` URI의 `DocumentsContract.Document.COLUMN_LAST_MODIFIED`를 읽지 않고 항상 `System.currentTimeMillis()`를 반환함. 이로 인해 저장 시 `currentMeta.lastModifiedMillis > baselineOriginModifiedMillis`가 항상 `true`가 되어 모든 SAF 저장이 `SaveOriginOutcome.ConflictPreserved`로 빠지고 실제 원본 파일에는 전혀 기록되지 않음.
   - **해결 방향**: `DocumentsContract.Document.COLUMN_LAST_MODIFIED` 실제 값 조회(미제공 프로바이더는 `0L` 반환해 타임스탬프 오탐 차단) 및 저장 성공 직후 최신 메타데이터 타임스탬프로 `originBaselineModifiedMillis` 갱신.

2. ✅ **[Critical] 비동기 저장 진행 중 추가 편집 시 변경 상태 유실 (`HopAppProject` 버그 #4 동일 패턴)**
   - **위치**: `feature/editor-shell/src/main/kotlin/com/libreproject/feature/editorshell/EditorViewModel.kt` (`L1418-L1474`), `core/data/src/main/kotlin/com/libreproject/core/data/WorkingCopyCoordinator.kt` (`L184-L189`, `L227-L233`)
   - **원인**: 단조 증가 `editSequence` 없이 불리언 `hasUncheckpointedEdits` / `isModified`만 사용해, SAF/원격 쓰기 도중 사용자가 입력한 편집이 쓰기 완료 시점에 `isModified = false`·`hasUncheckpointedEdits = false`·`unflushed = false`·`SyncBadgeState.SAVED`로 덮어써져 종료 시 유실됨.
   - **해결 방향**: 단조 증가 `editSequence: AtomicLong`을 도입해 `saveWorkingCopy` 스냅샷 시점 시퀀스와 완료 시점 시퀀스가 다르면 `isModified = true`·`MODIFIED_LOCAL`·`unflushed = true`를 유지하고 재체크포인트 예약.

3. ✅ **[Critical] SAF `"wt"` 선절단 쓰기로 인한 원본 파손 위험 및 읽기 전용 URI 미감지 (`HopAppProject` 버그 #7 동일 패턴)**
   - **위치**: `core/data/src/main/kotlin/com/libreproject/core/data/DocumentOriginConnector.kt` (`L56-L76`, `L101-L121`)
   - **원인**: (a) `openOutputStream(parsed, "wt")`가 쓰기 전에 원본을 `0 byte`로 절단하므로 I/O 오류·용량 부족·프로바이더 `"wt"` 미지원 예외 시 사용자 원본이 손상됨(로컬 `file://` 역시 임시 파일 원자적 교체 없이 직접 덮어씀). (b) `DocumentsContract.Document.COLUMN_FLAGS`(`FLAG_SUPPORTS_WRITE`) 미확인으로 읽기 전용 URI가 편집 가능 상태로 열려 작업 후 저장 시점에 실패함.
   - **해결 방향**: 소스 파일 유효성 검증 → 기존 대상 임시 백업 → `"rw"` `ParcelFileDescriptor`/`FileChannel` 덮어쓰기 + `truncate` + `force(true)` 우선 적용(미지원 프로바이더 폴백) + 실패 시 백업 자동 복원, 로컬 파일 `.tmp` 원자적 교체, `isWritable` 메타데이터 판별 반영.

4. ✅ **[Critical] 최근 앱 스와이프 종료 시 미저장 복구 저널 소멸, 뒤로가기 저장 실패 무시 및 `onCleared()` ANR 위험**
   - **위치**: `feature/editor-shell/src/main/kotlin/com/libreproject/feature/editorshell/EditorViewModel.kt` (`L1679-L1691`, `L2190-L2201`), `core/data/src/main/kotlin/com/libreproject/core/data/WorkingCopyCoordinator.kt` (`L297-L312`)
   - **원인**: (a) `onCleared()`에서 메인 스레드 `runBlocking`으로 네이티브/Room I/O를 동기 호출해 ANR 유발 가능. (b) `flushAndCloseSession(flushToOrigin = false)`가 원본 미반영 상태에서도 저널을 `STATE_CLOSED_CLEAN`(`unflushed = false`)으로 덮어써 크래시/재실행 복구 데이터를 지움. (c) 뒤로가기 종료(`handleBackPriorityChain`) 시 `flushAndCloseSession` 실패(`Result.failure`)를 확인하지 않고 즉시 `FinishDocumentActivity`를 발행함.
   - **해결 방향**: 앱 스코프 비블로킹 정리 디스패치로 전환하고, 미반영 변경(`isModified` 또는 기존 `hasUnflushedChanges`)이 남아 있을 때 `flushToOrigin = false`이면 저널의 `hasUnflushedChanges = true`를 보존; 뒤로가기 저장 실패 시 종료 중단 및 오류 안내 표시.

5. ✅ **[Critical] 실제 `.odb` 파일 저장 시 원본 DB 파괴 및 Base 스튜디오 뒤로가기 미저장 유실**
   - **위치**: `core/data/src/main/kotlin/com/libreproject/core/data/OdbDatabaseRepository.kt` (`L438-L450`, `L568-L602`), `feature/base-studio/src/main/kotlin/com/libreproject/feature/basestudio/BaseStudioScreen.kt` (`L85-L119`, `L138`)
   - **원인**: (a) `database/tables_data.json`이 없는 실제 데스크톱 `.odb` 열람 시 샘플 테이블로 대체하고, 저장 시 원본 ZIP 엔트리(`META-INF/manifest.xml`, 실제 폼/리포트 XML)를 버린 채 `database/firebird.fdb`를 23바이트 문자열 `"FIREBIRD_EMBEDDED_STORE"`로 덮어써 원본 DB를 손상시킴. (b) `BaseStudioRoute`에 `BackHandler` 및 `isDirty` 저장 보호가 없어 뒤로가기 시 수정 사항이 즉시 유실됨.
   - **해결 방향**: 기존 `.odb` 아카이브의 모든 미수정 ZIP 엔트리와 바이너리 `firebird.fdb` 보존 + ODF `mimetype` 무압축(`STORED`) 첫 엔트리 규격 준수, `BaseStudioRoute` 미저장 뒤로가기 확인/저장 플로우 추가.

6. ✅ **[High] `AndroidManifest.xml` `INTERNET` 권한·`configChanges` 누락 및 동일 문서 중복 창 충돌 (`HopAppProject` 버그 #5 대응)**
   - **위치**: `app/src/main/AndroidManifest.xml` (`L4-L38`), `app/src/main/kotlin/com/libreproject/app/DocumentActivity.kt` (`L26-L64`, `L90-L98`)
   - **원인**: (a) `<uses-permission android:name="android.permission.INTERNET" />` 미선언으로 WebDAV 동기화 시 `SecurityException` 발생. (b) `configChanges`에 `uiMode|density|fontScale|fontWeightAdjustment|layoutDirection|colorMode|touchscreen|mcc|mnc`가 빠져 다크모드·시스템 글꼴 크기·DeX 전환 시 Activity가 재생성되며 `ViewportController` 줌/스크롤 및 시트 상태가 초기화됨. (c) `FLAG_ACTIVITY_NEW_DOCUMENT or FLAG_ACTIVITY_MULTIPLE_TASK`로 동일 URI가 두 창에서 중복 마운트될 수 있고 `onNewIntent`도 미처리됨.
   - **해결 방향**: `INTERNET`/`ACCESS_NETWORK_STATE` 권한 선언, `configChanges` 보강 + 뷰포트 상태 보존, 활성 URI 세션 레지스트리로 동일 URI 기존 창 포커스 또는 보조 `ViewId` 연결 및 `onNewIntent` 구현.

### B. 터치 · 드래그 · 한글 IME · 포커스 기본 동작 오류 (묶음 2 — ✅ 2026-12-04 전부 수정 완료, 상세는 최근 인계 메모 참조)

7. ✅ **[Critical] 길게 누르기 연속 드래그 선택 부재, `START` 물방울 핸들·도형 핸들 오동작 및 제스처 취소 시 UI 고착**
   - **위치**: `core/document-canvas/src/main/kotlin/com/libreproject/core/canvas/DocumentTiledSurface.kt` (`L264-L308`), `core/document-canvas/src/main/kotlin/com/libreproject/core/canvas/SelectionOverlayCanvas.kt` (`L325-L384`), `feature/editor-shell/src/main/kotlin/com/libreproject/feature/editorshell/EditorViewModel.kt` (`L345-L368`)
   - **원인**: (a) `onLongPress` 이후 연속 드래그 선택 상태 기계가 없어 길게 누른 채 이동하면 선택 확장 대신 `detectTransformGestures`가 화면을 패닝함. (b) `START`·`END` 물방울 핸들 모두 `MOD_SHIFT` 마우스 이벤트만 전송해 앞쪽(`START`) 핸들 드래그 시 끝점 앵커가 깨지며 도형 리사이즈/회전 전용 LOK 선택 API도 미연결됨. (c) `SelectionOverlayCanvas`·`CalcHeadersOverlay`·`ImpressSlideshowOverlay`의 `drag(down.id)`에 `try/finally`가 없어 `CancellationException`/`ACTION_CANCEL` 발생 시 돋보기(`Magnifier`), 포커스 링, 리사이즈 가이드선, 엔진 마우스 DOWN 상태가 고착됨.
   - **해결 방향**: 1손가락 패닝 vs 롱프레스 연속 선택 드래그 상태 기계 분리, `setTextSelection(START/END)`·`setGraphicSelection(START/END)` 브릿지 연결, 모든 `drag` 루프 `try/finally` 정리 보장.

8. ✅ **[Critical] Calc 행 헤더 탭 선택 불능 — 리사이즈 경계 판정 반경 과다 (`HopAppProject` 버그 #9 동일 패턴)**
   - **위치**: `core/document-canvas/src/main/kotlin/com/libreproject/core/canvas/CalcHeadersOverlay.kt` (`L244`, `L288-L329`)
   - **원인**: 기본 행 높이(`256 twips` ≈ 약 `17dp`, 축소 시 더 작음) 대비 `dividerHitSlopPx = 12.dp`(상하 합산 `24dp`)가 행 전체를 덮어 행 번호 중앙을 탭해도 항상 리사이즈 분기로 진입하며, 이동량 `0px` 탭에서도 `latestOnResize`가 호출되어 행 선택(`latestOnHeaderTap`)이 불가능함.
   - **해결 방향**: 셀 화면 크기에 비례한 동적 경계 허용치 클램핑(`min(dividerSlop, floor(cellPx * 0.25f))`) 적용 및 실제 드래그 슬롭 초과 시에만 리사이즈 수행(미초과 탭은 `latestOnHeaderTap` 호출).

9. ✅ **[High] 한글 IME 조합 중 탭/툴바 조작 시 조합 유실·오입력 및 비편집 크롬 클릭 후 포커스 유실 (`HopAppProject` 버그 #1·#2·#3 동일 패턴)**
   - **위치**: `core/document-canvas/src/main/kotlin/com/libreproject/core/canvas/DocumentTiledSurface.kt` (`L300-L306`, `L489-L503`), `core/document-canvas/src/main/kotlin/com/libreproject/core/canvas/LokInputConnection.kt` (`L159-L228`), `core/jsdialog-compose/src/main/kotlin/com/libreproject/core/jsdialog/JsDialogRenderer.kt` (`L418-L437`)
   - **원인**: (a) 한글 조합 중(`isComposing = true`) 다른 위치 탭·드래그 또는 서식/저장 버튼 클릭 시 기존 위치에서 `onFinishComposingText()` + `InputMethodManager.restartInput()`을 먼저 수행하지 않아 조합 중이던 글자가 새 커서 위치에 끼어들거나 누락됨. (b) 서식바 드롭다운·수식줄·우클릭 메뉴·시트 닫기 후 `LibreTiledSurfaceView`로 포커스가 복원되지 않아 하드웨어 키보드 입력과 `Ctrl+Z` 단축키가 무반응이 됨. (c) `JsDialogRenderer`의 `RenderEditInput`이 `remember(node.id, node.text)`로 `String`을 초기화해 부분 갱신 수신 시 한글 조합 상태가 깨짐.
   - **해결 방향**: 캔버스 터치/UNO 명령 전 조합 선확정(`flushImeComposition`) 및 `IMM.restartInput` 동기화, 툴바/메뉴/시트 닫힘 시 `requestCanvasFocusRestore()` 연결, `RenderEditInput` 포커스 중 로컬 `TextFieldValue` 조합 보존.

10. ✅ **[High] 분할 화면 교차 창 이미지 Drag & Drop 권한 조기 해제 (`SecurityException`)**
    - **위치**: `core/document-canvas/src/main/kotlin/com/libreproject/core/canvas/DocumentTiledSurface.kt` (`L405-L425`), `feature/editor-shell/src/main/kotlin/com/libreproject/feature/editorshell/EditorViewModel.kt` (`L2119-L2154`)
    - **원인**: `onDrag(ACTION_DROP)`의 `finally` 블록이 비동기 파일 복사 코루틴 시작 전에 `dragPermissions?.release()`를 즉시 호출해 타 앱 `content://` 이미지 스트림 열기 시 `SecurityException`이 발생함.
    - **해결 방향**: `DragAndDropPermissions` 해제를 스테이징 복사 완료 시점(코루틴 `finally`)까지 지연하거나 드롭 직후 동기 스테이징/완료 콜백 후 해제.

### C. 모바일 · 태블릿 반응형 최적화 및 엔진/기능 보완 (묶음 3 — ✅ 2026-12-04 전부 수정 완료, 상세는 최근 인계 메모 참조)

11. ✅ **[High] Edge-to-Edge 시스템 바 겹침, IME 열림 시 커서 자동 스크롤 누락(`HopAppProject` 버그 #10), 스마트폰 가로모드 레이아웃 잠식 및 터치 타겟 미달**
    - **위치**: `feature/editor-shell/src/main/kotlin/com/libreproject/feature/editorshell/EditorScreen.kt` (`L479-L480`, `L752-L863`, `L891-L937`), `app/src/main/kotlin/com/libreproject/app/DocumentActivity.kt` (`L28`, `L58`), `feature/suite-editors/src/main/kotlin/com/libreproject/feature/suite/impress/ImpressSlideshowOverlay.kt` (`L226-L239`, `L372-L442`), `feature/suite-editors/src/main/kotlin/com/libreproject/feature/suite/impress/ImpressSlideSorter.kt` (`L406-L485`), `feature/suite-editors/src/main/kotlin/com/libreproject/feature/suite/calc/CalcSheetTabBar.kt` (`L179`)
    - **원인**: (a) `EditorScreen` 하단 바에 `navigationBarsPadding()`이 빠져 키보드 닫힘 시 시트 탭/슬라이드 바가 시스템 내비게이션 바와 겹치며 `ImpressSlideshowOverlay`도 시스템 바 인셋이 없음. (b) IME 오픈으로 뷰포트 높이가 줄어들 때 활성 커서/셀(`caretRect` / `cellCursor`)이 키보드 위로 오도록 `ViewportController` 자동 스크롤이 동작하지 않음. (c) `WindowHeightSizeClass` 미반영으로 스마트폰 가로모드(폭 `Medium`/`Expanded` + 높이 `Compact`)에서 상·하단 크롬과 키보드가 캔버스 높이를 `0dp`로 압박함. (d) 우클릭 메뉴 화면 가장자리 클램핑 미적용 및 일부 아이콘 버튼(`20~28dp`) M3 최소 터치 영역(`48dp`) 미달.

12. ✅ **[Critical] C++/JNI 브릿지 및 듀얼 엔진(Full LOK / Embedded) 렌더링·입력·직렬화 결함**
    - **위치**: `core/lok-engine/src/main/cpp/lok_bridge_jni.cpp` (`L54-L88`, `L178-L192`, `L268-L306`, `L350-L447`), `core/lok-engine/src/main/cpp/embedded_rasterizer.cpp` (`L208-L217`, `L255-L315`), `core/lok-engine/src/main/kotlin/com/libreproject/core/lok/DefaultLokEngineGateway.kt` (`L40`, `L72-L95`, `L306-L320`, `L697-L709`), `core/document-canvas/src/main/kotlin/com/libreproject/core/canvas/DocumentTiledSurface.kt` (`L559-L632`)
    - **원인**:
      - **Full LOK 경로**: `paintPartTile`이 `AHardwareBuffer_Desc.stride` 픽셀 피치와 BGRA↔RGBA 타일 모드를 처리하지 않아 GPU 패딩 기기에서 타일 왜곡/색상 반전 발생; `NewStringUTF`에 4바이트 UTF-8(이모지 등) 입력 시 JNI `SIGABRT` 크래시 위험; `openSession`의 `password` 인자 미전달.
      - **Embedded 엔진 경로(현재 기본 런타임)**: 마우스/키/한글 IME/저장이 C++에서 No-op이라 실제 인터랙티브 편집·저장이 반영되지 않으며, 한글/CJK가 해시 점박이 블록으로 그려지고, Calc 내부 타일 헤더(`1680x380 twips`)와 Compose `CalcHeadersOverlay`(`1280x256 twips`)가 이중으로 어긋나 겹침.
      - **타일 루프 & JSON 직렬화**: 120Hz 프레임 병합(`Choreographer`/`withFrameNanos`) 부재로 팬/줌 중 과다 코루틴 생성 및 `HardwareBuffer` 퇴거 경합 위험; `serializeUnoArgs`·`sendJsDialogAction` 수동 문자열 결합 시 `\`, `\n` 미이스케이프로 정규식 검색(`\d+` 등) JSON 파손(`JsonObject` 직렬화로 교체 필요); `record.sizeTwips` 불변으로 문서 크기 변경 후 구 크기 역전송.

13. ✅ **[High] 개별 도메인 기능 연결 미완성 지점**
    - **위치**: `feature/editor-shell/src/main/kotlin/com/libreproject/feature/editorshell/EditorViewModel.kt` (`L1529-L1543`), `core/data/src/main/kotlin/com/libreproject/core/data/DocumentSecurityInspector.kt` (`L225-L238`, `L336-L341`), `feature/suite-editors/src/main/kotlin/com/libreproject/feature/suite/impress/ImpressSlideSorter.kt` (`L179-L205`), `feature/suite-editors/src/main/kotlin/com/libreproject/feature/suite/impress/ImpressSlideshowOverlay.kt` (`L475-L494`), `feature/home/src/main/kotlin/com/libreproject/feature/home/HomeScreen.kt` (`L122-L145`), `feature/home/src/main/kotlin/com/libreproject/feature/home/HomeViewModel.kt` (`L61-L66`), `feature/suite-editors/src/main/kotlin/com/libreproject/feature/suite/WriterFormattingBar.kt` (`L316-L324`)
    - **원인**: (a) 암호화 저장 직후 `workingCopyCoordinator.saveToOrigin()`이 `saveWorkingCopy()`를 재호출해 평문으로 다시 덮어쓰는 순서 버그 및 `DocumentSecurityInspector`의 ODF `mimetype` 무압축 첫 엔트리 미준수. (b) `ImpressSlideSorter` 드래그 재정렬 미구현, `ImpressSlideshowOverlay` 실제 슬라이드 타일 미렌더링 및 일반 모드 좌우 스와이프/탭 전환 부재. (c) WebDAV 비밀번호/토큰(Keystore) 입력·보관 누락 및 SAF 문서 미동기화 시에도 예약 완료 스낵바 오표시. (d) `TemplateAndFontVault` 커스텀 폰트가 엔진 및 서식바 글꼴 드롭다운에 미연동.

### D. 아키텍처(`GEMINI.md` / `ARCHITECTURE.md`) 준수 및 대형 파일 리팩토링 대상 (묶음 4 — ⑭ ✅ 2026-12-04, ⑮ ✅ 2026-12-06 완료)

14. ✅ **코딩 표준 및 아키텍처 경계 정비**
    - **모듈 경계·Dispatcher 주입**: `HomeScreen.kt`(`L61-L62`, `L131`)의 `WebDavSyncWorker`/`File` 직접 호출을 `HomeViewModel`/`core:data`로 이동; `LibreApplication.kt`(`L18`) 및 `WebDavSyncWorker.kt`(`L291` — `@HiltWorker` 전환)의 하드코딩 `Dispatchers` 제거.
    - **리소스·테마 토큰 분리**: `CalcFormulaBar.kt`(`L78-L104`, 함수 설명 26건), `EditorViewModel.kt`(하드코딩 영문 에러 문자열), `BaseStudioScreen.kt`(`L152`, `L386-L391`)를 `strings.xml`로 이전; `ImpressSlideshowOverlay.kt`·`DocumentTiledSurface.kt`의 하드코딩 RGB/hex 색상을 다크모드 대응 테마 토큰으로 교체.
    - **문서 정합성**: `README.md`(`L96-L101`)의 Milestone 2~7 체크박스 미체크 상태를 완료 현황과 동기화.

15. ✅ **초대형 파일(God-File) 단일 책임 분리 리팩토링 대상** (상세는 최근 인계 메모 참조)
    - `EditorViewModel.kt` (`2,207 LOC`) → 세션/영속성 코디네이터, Writer/주석/검색, Calc 상태/핸들러, Impress/Draw/슬라이드쇼/Math, 보안/인쇄/드롭 처리기로 분리.
    - `EditorScreen.kt` (`1,434 LOC`) → `EditorRoute`, `EditorTopBar`, `EditorBottomChrome`, `EditorAdaptiveWorkspace`, `EditorSheetsAndDialogs`로 분리.
    - `CalcToolsAndInspector.kt` (`1,037 LOC`), `JsDialogRenderer.kt` (`964 LOC`), `DrawShapeToolsAndInspector.kt` (`925 LOC`), `BaseStudioScreen.kt` (`888 LOC`), `ImpressSlideshowOverlay.kt` (`777 LOC`), `WriterInspectorDecks.kt` (`727 LOC`), `DefaultLokEngineGateway.kt` (`722 LOC`), `OdbDatabaseRepository.kt` (`666 LOC`), `SelectionOverlayCanvas.kt` (`653 LOC`), `DocumentTiledSurface.kt` (`640 LOC`) → 도메인/위젯/탭 단위 파일(`300~500 LOC` 이내)로 단계적 분할.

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
  - **Windows `x86_64` 최종 NDK APK/AAB & 16KB 바이너리 검증 완료**: `.\gradlew.bat :app:clean` 후 `verifyModuleDependencies :core:model:test testDebugUnitTest :app:assembleDebug :app:bundleRelease` + `verify16KbPageAlignment` + Git Bash `scripts/verify_16kb_elf_alignment.sh app-debug.apk app-release.aab` 전원 통과(`app-release.aab` 6.16 MiB, `arm64-v8a`·`x86_64` 전용 패키징 `.so` 전원 `PT_LOAD >= 0x4000` 및 APK `STORED` 비압축 확인).
  - **무점유 크로스 플랫폼 Release APK 빌드 검증 완료**: `scripts/build-android-apk.ps1 -Release` 및 `bash scripts/build-android-apk.sh --release` 양쪽 모두 바이트 일치 `dist-apk/LibreProject-1.0.0-android-release-unsigned.apk`(`5.52 MB`, SHA-256 `9c6522ad...`, 8개 `.so` 16KB/STORED 통과) 생성 후 데몬 종료 및 빌드 캐시 전량 삭제(`LeftoverBuildDirs=0`, 워크스페이스 `7.5~8.2 MB`) 확인.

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
