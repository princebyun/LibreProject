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
   - 코드 수정 후 반드시 대상 모듈 컴파일 및 단위 테스트 명령(`./gradlew testDebugUnitTest` 및 해당 모듈 `assembleDebug`)을 실행해 컴파일 에러와 타입 불일치를 직접 해결한 뒤 완료 보고한다.
   - 새로운 `ViewModel`이나 복잡한 도메인 로직 작성 시 성공·실패·경계값에 대한 단위 테스트를 함께 작성한다.
4. **진행 상태 갱신**: 마일스톤 작업과 검증이 끝나면 `PROGRESS.md`에 완료 항목과 다음 작업 인계 메모를 짧게 업데이트한다.