# LibreProject 진행 상태 (`PROGRESS.md`)

> 기준 설계서: [ARCHITECTURE.md](file:///d:/princebyun/Android/LibreProject/ARCHITECTURE.md)  
> 형상관리 저장소 (`origin`): https://github.com/princebyun/LibreProject.git

---

## [최근 인계 메모 (Current Handoff)]

- **현재 작업 브랜치 및 빌드 상태**
  - **브랜치**: `main` (`origin` = `https://github.com/princebyun/LibreProject.git` 푸시 동기화 완료, `.gitignore` 구성 완료)
  - **빌드/테스트 상태**: **정상 빌드 및 전체 테스트 통과** (`.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:assembleDebug` → `BUILD SUCCESSFUL`, 325 tasks Green, `liblok_bridge.so` `arm64-v8a`/`x86_64` 16KB ELF 정렬 검증 완료)
- **이번 세션 완료 항목**
  - 아키텍처 설계서([ARCHITECTURE.md](file:///d:/princebyun/Android/LibreProject/ARCHITECTURE.md)) 및 프로젝트·라이선스 안내서([README.md](file:///d:/princebyun/Android/LibreProject/README.md)) 작성.
  - **Milestone 1 전체 구현 완료**: `build-logic` 6종 컨벤션 플러그인, Gradle Wrapper(`8.14.3`), 12개 모듈 스켈레톤 및 모듈 경계 검증(`verifyModuleDependencies`).
  - `:core:model`(값 객체·도메인/JSDialog 모델), `:core:common`(`TwipConverter`, Hilt 디스패처), `:core:designsystem`(M3 Adaptive 테마·컴포넌트).
  - `:core:lok-engine`: NDK C++20 `liblok_bridge.so`(`dlopen("liblo-native-code.so")` + `AHardwareBuffer_lock` 내장 타일 래스터라이저), 단일 스레드 `P0/P1/P2` 우선순위 `LokCommandDispatcher`, ODF/OOXML/CSV/PDF 파서(`EmbeddedDocumentParser`).
  - `:core:document-canvas`(`ViewportController`, `HardwareBufferTileCache`, `DocumentTiledSurface`), `:core:jsdialog-compose`(`JsDialogParser`, `JsDialogModalHost`).
  - `:core:data`(`LibreDatabase` Room 저널/최근문서, Typed DataStore, `WorkingCopyCoordinator`, `RecentDocumentsStore`, `SampleDocumentCreator`, `OdbArchiveInspector`).
  - `:feature:home`(`HomeRoute`/`HomeScreen`/`HomeViewModel`), `:feature:suite-editors`(`SuiteContextualBottomBar`), `:feature:editor-shell`(`EditorRoute`/`EditorScreen`/`EditorViewModel` + BackHandler 우선순위 체인), `:feature:base-studio`(`BaseStudioRoute`/`Screen`), `:app`(`LibreApplication`, `MainActivity`, 분할 화면 멀티태스크 `DocumentActivity`).
- **중단 지점 및 주의사항**
  - 현재 Milestone 1 완료 후 깨끗하게 마감된 상태이며, 미완성 코드나 컴파일 에러 없음.
  - **다른 PC 복귀 시 환경 주의**: `local.properties`는 `.gitignore`로 제외되어 있으므로 새 PC에서 Android SDK(`compileSdk=36`)와 **NDK `27.3.13750724`** 설치 후 Android Studio Sync 또는 `local.properties`(`sdk.dir=...`)를 생성해야 함.
  - **아직 연결하지 않은 로직 (Milestone 2 대상)**: `LibreTiledSurfaceView`의 소프트 키보드 한글 조합 `InputConnection`(`LokInputConnection`), 텍스트 커서·물방울 선택 핸들·돋보기 오버레이, `LOK_CALLBACK_INVALIDATE_VISIBLE_CURSOR`/`TEXT_SELECTION` 콜백 파싱, 15초 유휴·`onStop()` 자동 체크포인트 스케줄러, SAF 저장/내보내기 UI 액션.
  - **엣지케이스 메모**: `HardwareBufferTileCache`는 API 29+에서 `Bitmap.wrapHardwareBuffer`로 Zero-Copy 출력하며, API 26~28 실기기 테스트 시 소프트웨어 fallback 비트맵 경로 보강 필요 여부 확인 권장.
- **다음 PC 첫 작업 지시서**
  - `core/document-canvas/src/main/kotlin/com/libreproject/core/canvas/DocumentTiledSurface.kt`와 신규 `LokInputConnection.kt`를 열어 **Milestone 2**에 착수하세요: `LibreTiledSurfaceView`에 한글/CJK 조합형 `BaseInputConnection`(`setComposingText` → `LokEngineGateway.postImeExtTextInput`)과 `SelectionOverlayCanvas`(커서·선택 핸들)를 연결하고, 이어서 `core/lok-engine/.../DefaultLokEngineGateway.kt`에 커서/선택 콜백 파싱을 추가합니다.

---

## 완료된 마일스톤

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
