# Project Operating Rules (GEMINI.md)

## 1. 단일 진실 공급원 (Source of Truth)
@./ARCHITECTURE.md
@./PROGRESS.md

- 모든 패키지 구조, 모듈 의존성, 도메인 모델, 상태 관리 패턴은 `ARCHITECTURE.md`를 절대 기준으로 삼는다.
- 구현 중 `ARCHITECTURE.md`의 설계로 해결할 수 없는 기술적 모순이나 병목을 발견하면, 임의로 구조를 우회하지 말고 작업을 멈춘 뒤 **[설계 변경 제안]** 형태로 원인과 대안을 먼저 보고한다.
- `gradle/libs.versions.toml`에 정의되지 않은 새로운 외부 라이브러리는 사전 승인 없이 추가하지 않는다.

## 2. 아키텍처 및 모듈 경계 규칙
- **의존성 방향 엄수**: `ARCHITECTURE.md`에 정의된 모듈 참조 방향만 허용한다. 특히 `feature` 모듈 간 직접 참조를 금지하며, 공유 모델과 유틸리티는 반드시 지정된 `core` 모듈을 거친다.
- **불필요한 보일러플레이트 금지**: 비즈니스 로직 결합이나 재사용 목적 없이 단순히 Repository 메서드만 그대로 전달(Pass-through)하는 빈 껍데기 `UseCase` 클래스와 불필요한 1:1 인터페이스를 만들지 않는다.
- **작업 범위 격리**: 요청받은 기능(Vertical Slice)과 직접 관련 없는 타 모듈·화면 코드는 리팩토링 명목으로 함께 수정하지 않는다.

## 3. Android & Jetpack Compose 코딩 표준
- **단방향 데이터 흐름 (UDF) 및 State Hoisting**:
  - 화면 진입점(`Route` Composable)에서만 `ViewModel`과 연결하고, 실제 화면을 그리는 하위 Composable은 순수 `UiState` 데이터와 이벤트 람다만 전달받는 Stateless 함수로 작성한다.
  - 각 화면의 `Compose Preview`가 `ViewModel` 없이 즉시 렌더링 가능하도록 유지한다.
- **생명주기 및 비동기 안전성**:
  - UI 레이어에서 `Flow`를 수집할 때는 반드시 `collectAsStateWithLifecycle()`을 사용한다.
  - `ViewModel`과 `Repository` 내부에 `Dispatchers.IO` 등을 직접 하드코딩하지 않고 DI(Hilt)를 통해 Dispatcher를 주입받아 단위 테스트 가능성을 보장한다.
- **리컴포지션 안정성 (Compose Stability)**:
  - `UiState` 내부 프로퍼티는 불변(`val`, 불변 컬렉션 또는 `@Immutable`/`@Stable` 모델)으로 선언한다.
- **리소스 및 디자인 시스템**:
  - 사용자에게 노출되는 문자열은 `strings.xml`로 분리하고, 색상·타이포그래피·간격은 하드코딩 대신 `MaterialTheme` 토큰을 사용한다.

## 4. 에이전트 실행 및 검증 루프 (Neon xhigh 전용)
1. **중복 탐색 최소화 및 계획 요약**: 이미 로드된 컨텍스트 문서를 반복해서 읽지 않는다. 코드 작성 전 생성·수정할 파일 경로 목록과 데이터 흐름만 5줄 이내로 요약한다.
2. **완결성 있는 코드 작성**: 핵심 비즈니스 로직이나 예외 처리 구간에 `// TODO` 주석이나 빈 스텁(Stub)을 남기지 않고 즉시 동작 가능한 코드를 작성한다.
3. **자가 빌드 및 테스트 검증**:
   - 코드 수정 후 반드시 대상 모듈 컴파일 및 단위 테스트 명령(`./gradlew testDebugUnitTest`, 필요 시 수정된 라이브러리 모듈 `compileDebugKotlin`)을 실행해 컴파일 에러와 타입 불일치를 직접 해결한 뒤 완료 보고한다.
   - **디버그 APK 빌드 생략**: 사용자의 명시적 요청이 없는 한 디버그 APK(`:app:assembleDebug` / `app-debug.apk`)는 생성하지 않는다. 최종 앱 패키징·배포 검증은 아래 5절의 무점유 Release APK 빌드 스크립트(필요 시 `--aab` 추가)를 기본으로 수행한다.
   - 새로운 `ViewModel`이나 복잡한 도메인 로직 작성 시 성공·실패·경계값에 대한 단위 테스트를 함께 작성한다.
4. **진행 상태 갱신**: 마일스톤 작업과 검증이 끝나면 `PROGRESS.md`에 완료 항목과 다음 작업 인계 메모를 짧게 업데이트한다.
5. **실기기 테스트 항목 제외**:
   - 실기기 테스트는 사용자가 직접 알아서 한다. 보고, 작업계획, 다음 작업 목록, 인수인계서 등에 실기기 테스트·확인 항목을 넣거나 권하지 않는다.
   - 코드만으로 확정하지 못한 내용은 테스트를 요청하지 말고 "추정"이라고만 적는다.

## 5. 로컬 Android APK 무점유 빌드 정책 (Windows & Linux 서버 / ARM64 터미널 공용)

사용자가 로컬 Android APK 빌드를 요청하면, 별도 지시가 없는 한 항상 아래 절차(**Debug 생략 + NDK 직결 컴파일 + 빌드 후 캐시·데몬 즉시 정리**)를 기본으로 따른다:

1. **Release APK만 빌드 (Debug 생략)**
   - 사용자가 명시적으로 Debug APK를 요청하지 않는 한 아래 Release 전용 스크립트만 실행한다(Play Store 업로드용 AAB가 필요할 때만 `--aab` / `-Aab` 옵션 추가, 단일 ARM64 기기 전용 APK가 필요하면 `--abi arm64-v8a` / `-AbiList arm64-v8a` 지정):
     - Linux / ARM64 VM / macOS / Git Bash: `bash scripts/build-android-apk.sh --release`
     - Windows PowerShell: `powershell -ExecutionPolicy Bypass -File scripts/build-android-apk.ps1 -Release`
2. **Linux 서버 / ARM64 VM 네이티브 `ext4` 경량 스테이징 & NDK `clang++` 직결 컴파일**
   - Android 공유 스토리지(`/mnt/shared/...`, `virtiofs`) 경로에서 실행하면 `scripts/build-android-apk.sh`가 자동으로 네이티브 `ext4` 경로(`/home/droid/libre-build` 또는 `$LIBRE_BUILD_DIR`)에 소스만 경량 동기화해 `Too many open files` 오류를 차단한다.
   - 공식 NDK `ndk-build`가 `aarch64` Linux에서 `Unknown host CPU architecture`로 중단되는 문제를 우회하고 중복 NDK(약 2.3 GB) 다운로드를 방지하기 위해, 스크립트가 NDK `clang++`(`-Wl,-z,max-page-size=16384`)로 `liblok_bridge.so`를 직접 컴파일·스트립하고 `-PskipExternalNativeBuild=true`로 패키징한다.
   - Release 서명 키는 `/home/droid/.libre-signing/keystore.properties`(또는 저장소 루트의 비추적 `keystore.properties`)가 있으면 자동 v2 서명을 적용한다. (키스토어·비밀번호 내용은 절대 출력하거나 Git에 커밋하지 않는다.)
3. **16KB ELF 정렬·서명 검증 및 `dist-apk/` 수집**
   - 빌드 직후 `scripts/verify_16kb_elf_alignment.sh`(Windows PowerShell은 내장 `llvm-readelf.exe` 검사)로 `PT_LOAD >= 0x4000` 및 비압축 `STORED` 패키징을 검증하고, 서명본은 `apksigner.jar verify`로 v2 서명을 확인한 뒤 최종 산출물만 저장소 루트 `dist-apk/`에 복사한다.
   - 장황한 Gradle 태스크 로그는 임시 파일로 리다이렉트해 터미널·컨텍스트 용량 점유를 최소화하며, 실패 시에만 마지막 80줄을 출력한다.
4. **빌드 완료 즉시 산출물·캐시·Gradle 데몬 정리 (디스크·RAM 점유 0화)**
   - `dist-apk/` 복사·검증이 끝나면(`--keep-cache` 미지정 시) 스크립트가 즉시 다음 정리를 수행한다:
     - `./gradlew --stop`으로 상주 Gradle·Kotlin 데몬 종료 (RAM 약 `1.5~2.5 GB` 즉시 반환)
     - 전 모듈 `build/`, `.gradle/`, `build-logic/.gradle/`, `.kotlin/`, `.cxx/`, 임시 스테이징 `core/lok-engine/src/main/jniLibs/`(`liblok_bridge.so`, `libc++_shared.so`) 및 임시 복사 `keystore.properties` 즉시 삭제 (`~/.gradle/caches/modules-2` 의존성 캐시는 유지해 재다운로드 방지)
   - 완료 보고 시 최종 APK 경로·크기·SHA-256, 확보된 디스크 용량, 워크스페이스/빌드 경로 최종 크기, 남은 디스크 용량(`df -h`)을 함께 보고한다.