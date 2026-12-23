# LibreProject 진행 상태 (`PROGRESS.md`)

> 기준 설계서: [ARCHITECTURE.md](ARCHITECTURE.md)  
> 형상관리 저장소 (`origin`): https://github.com/princebyun/LibreProject.git

---

## [최근 인계 메모 (Current Handoff)]

- **★ [현재 상태] 2026-12-23 — 고도화 E 항목 전체 완료, Writer 길게 누르기 앱 종료 결함 수정 (Windows PC)**
  - **길게 누르기 앱 종료 결함 수정**: Writer에서 필드(페이지 번호·날짜)나 각주를 누른 뒤 본문을 길게 누르면 엔진이 번들에 없는 대화상자를 열려다 앱이 종료될 수 있었음(원본 코드로 확인, 실행은 안 함). 이제 길게 누르면 커서만 옮긴 뒤(`setTextSelection`의 RESET) `.uno:SelectWord`로 단어를 고름.
    - **길게 누르기를 한 번 클릭으로 바꾸지 말 것.** 클릭은 문서 안 링크로 이동하거나 양식의 체크박스를 바꿈. 누른 곳에 단어가 없을 때(그림, 빈 줄)만 탭으로 처리함.
    - 그림이 선택돼 있거나 도형 글자를 편집 중이면 먼저 클릭해 빠져나온 뒤 단어를 고름. 선택된 그림·도형 위와 Impress·Draw는 전처럼 두 번 클릭을 보냄.
  - **마우스 선택 (E12)**: 마우스나 트랙패드의 왼쪽 단추로 끌면 화면이 밀리지 않고 글자·셀·도형이 선택됨. Shift는 선택을 늘리고 Ctrl은 추가함. 끌면서 화면 끝으로 가면 그쪽으로 스크롤됨. 손가락, 펜, 휠, 오른쪽 단추, 가운데 단추 동작은 그대로임.
    - 두 번 클릭은 Writer에서 단어 선택(전에는 화면 확대), Calc에서 셀 편집. Writer에서 세 번은 문장, 네 번은 문단.
    - 미리보기 엔진, 수식 문서, 읽기 전용 Impress·Draw에서는 전처럼 화면을 밂.
    - **Writer 본문에 두 번 클릭(횟수 2)을 엔진으로 보내지 말 것(마우스와 길게 누르기 모두).** 페이지 번호·날짜 필드나 각주 위에서 번들에 없는 대화상자를 열려다 앱이 종료될 수 있음(원본 코드로 확인, 실행은 안 함). 대신 `.uno:SelectWord`를 보냄. 빈 줄에서는 이 명령이 앞 문단의 단어를 고르므로, 누른 곳과 다른 단어면 다시 한 번 클릭해 풂.
    - 마우스를 누르는 동안에는 문서 위의 도구 막대(그림, 표, 양식)를 바꾸지 않음(`EditorUiState.isMousePressed`). 막대가 나타나면 화면이 밀려 마우스가 움직인 것으로 처리됨.
    - **기존 선택 안에서 끌기를 시작하면 먼저 한 번 클릭해 선택을 풀어야 함**(`MouseSelection.startsInsideSelection`). 그러지 않으면 엔진이 새로 선택하지 않음.
    - 마우스 끌기에 `setTextSelection`을 섞지 말 것. 취소될 때도 뗌(UP)은 반드시 보내야 함.
    - Calc 채우기 손잡이는 마우스일 때 보이는 크기만큼만 잡히고, 끌기 판정 거리(3dp)는 `MouseSelection.DRAG_SLOP_DP`를 함께 씀. 둘이 다르면 한 번 끌 때 두 동작이 겹침.
  - **단축키 도움말 (E12)**: 보기 메뉴 끝의 "키보드 단축키"나 Ctrl+/로 열림. 열린 문서 종류와 읽기 전용 여부에 맞춰 실제로 동작하는 키만 표시함. 단축키를 바꾸면 `CanvasShortcut`도 고쳐야 하며, 어긋나면 테스트가 실패함.
    - 함께 고친 결함: Ctrl+S가 앱의 저장과 별도로 엔진에도 저장을 시키던 문제, Ctrl+Alt+M이 빈 주석을 넣던 문제, 읽기 전용에서 Ctrl+Shift+S가 안 되던 문제.
  - **작은 정리 (E13)**: 화면 밖의 검색·선택 강조를 그리지 않음. 앱이 읽지 않는 엔진 상태 알림은 도착하자마자 버림. Base의 `ORDER BY`는 값마다 숫자 변환을 한 번만 함(정렬 결과는 같음). 홈의 파일 크기를 알맞은 단위로 표시하고, 크기를 모르면 숨김.
    - **새로운 `.uno:` 상태를 읽으려면 `UnoCommand.REPORTED_STATES`에 추가할 것.** 빠지면 값이 도착하지 않음. `EditorLokEventReducerTest`가 양쪽이 같은지 확인함.
  - **검증**: 전체 명령(네이티브 빌드, 측정 모듈 컴파일 포함) 성공, **88개 스위트 · 691건 / 실패 0**. 화면 모양, 마우스 조작감, 속도 개선은 추정.
  - **남은 작업**: 고도화 E 항목과 N3~N18은 모두 끝남. 발표 중 외부 화면 유지와 Calc 키보드는 사용자 결정 대기.
  - **발견했지만 고치지 않은 기존 결함(추정)**: Calc에서 셀을 선택한 채 Backspace를 누르면 번들에 없는 대화상자를 열려고 함.

- **[E11 완료] 2026-12-23 — 엔진 실패 원인 표시 (Windows PC)**
  - **엔진 실패 안내 (E11)**: 편집 엔진이 들어 있는데 시작하지 못하면 문서 위 안내에 그 사실과 앱을 다시 열어 보라는 말이 나옴. "이유 보기"를 누르면 실제 오류가 펼쳐지고, 길게 눌러 복사할 수 있음. 전에는 이 경우에도 "엔진이 포함되어 있지 않음"으로 잘못 나왔음.
    - 엔진이 없는 미리보기 빌드는 기존 문구 그대로이며 이유를 표시하지 않음. 엔진이 들어 있는지는 `assets/unpack`이 있는지로 판단함(`LokRuntimeAssetUnpacker.isEngineBundled`).
    - 오류 문구는 엔진이 준 영어 원문이며 번역하지 않음. 엔진 파일을 풀지 못한 경우도 이유에 포함됨.
    - 엔진은 앱을 켠 뒤 한 번만 시작하므로, 실패하면 앱을 다시 시작해야 다시 시도함.
  - **검증**: 전체 명령(네이티브 빌드, 측정 모듈 컴파일 포함) 성공, **86개 스위트 · 659건 / 실패 0**(+2건). 화면 모양은 추정.

- **[E10 완료] 2026-12-23 — 가려진 문서 창의 타일 회수 (Windows PC)**
  - **가려진 창의 타일 비우기 (E10)**: 문서 창이 보이지 않게 되면(다른 앱, 홈 화면, 화면 꺼짐) 타일 요청을 바로 멈추고, 1분 동안 계속 가려져 있으면 그 창의 타일(24~64MiB)을 모두 비움. 1분 안에 돌아오면 그대로 씀.
    - 창이 다시 보이면 비웠거나 그동안 바뀐 타일만 다시 그림. 비운 뒤에 돌아오면 그려질 때까지 빈 타일이 잠깐 보일 수 있음(추정).
    - 화면 분할처럼 창이 일부라도 보이면 가려진 것으로 보지 않음. 시간은 `TileRenderScheduler.DEFAULT_HIDDEN_RELEASE_DELAY_MS`에서 바꿈.
    - `DocumentTilesCanvas`가 마지막에 그린 타일 목록은 그린 뒤 바로 비움. **타일을 다른 곳에 보관하지 말 것.** 캐시를 비워도 메모리가 풀리지 않음.
  - **검증**: 전체 명령(네이티브 빌드, 측정 모듈 컴파일 포함) 성공, **86개 스위트 · 657건 / 실패 0**(+2건). 요청을 멈추고, 비우고, 다시 그리는 순서는 테스트로 확인했으며, 실제로 줄어드는 메모리 양은 추정(측정값 없음).

- **[E7 완료] 2026-12-23 — 최신 타일을 다시 그리는 낭비 제거 (Windows PC)**
  - **타일 무효화 순서 (E7)**: 문서가 바뀐 뒤에 그린 타일은 이미 최신이므로 버리지 않음. 전에는 요청한 뒤에 바뀌기만 하면 다시 그렸고, 변경 알림이 화면에 늦게 도착하면 최신 타일도 낡은 것으로 표시했음.
    - 엔진이 변경을 알리는 순간 번호를 매김(`InvalidateTiles.sequence`). `renderTileToBitmap`은 그리기 직전의 번호를 돌려주고, 그보다 큰 번호의 변경만 그 타일을 낡게 만듦.
    - **번호를 이벤트를 받는 쪽(화면)에서 매기거나, 타일을 그린 뒤에 읽지 말 것.** 앞의 것은 낭비가 되살아나고, 뒤의 것은 바뀌기 전 내용이 화면에 남을 수 있음.
    - 번호는 열린 문서가 모두 함께 쓰므로 한 문서에서는 건너뛰어 보임. `TileRenderScheduler`는 최근 64건만 기억하고, 그보다 오래된 변경은 위치를 알 수 없어 다시 그림.
    - 엔진이 내용을 먼저 바꾸고 나중에 알린다는 전제로 동작함(추정). 바뀐 뒤 알리기 전에 그린 타일은 최신이어도 한 번 더 그림.
  - **검증**: 전체 명령(네이티브 빌드, 측정 모듈 컴파일 포함) 성공, **86개 스위트 · 655건 / 실패 0**(+4건). 다시 그리는 횟수가 줄어드는 것은 테스트로 확인했으며, 체감 속도 개선은 추정(측정값 없음).

- **[E6 완료] 2026-12-23 — 보이게 된 타일 먼저 그리기 (Windows PC)**
  - **타일 승격 (E6)**: 미리 요청해 둔 타일이 화면에 들어오면 대기 순서를 보이는 타일과 같은 등급(P1)으로 올림. 입력·저장 같은 명령(P0)보다 앞서지는 않음. 이미 그리는 중인 타일은 그대로 둠.
    - `TileRenderScheduler`가 요청한 타일마다 "미리 요청" 상태인지 기억하고(`inFlightTiles`), 화면에 들어온 타일을 한 번만 `LokCommandDispatcher.promoteTile`로 올림.
    - **대기열에 든 작업의 `priority`를 직접 바꾸지 말 것.** 대기열은 넣을 때만 정렬하므로, 꺼낸 뒤 바꾸고 다시 넣어야 함.
    - 승격된 타일의 대기 시간은 처음 요청한 이름인 `LibreTileWaitPrefetch`로 계속 기록됨.
  - **검증**: 전체 명령(네이티브 빌드, 측정 모듈 컴파일 포함) 성공, **86개 스위트 · 651건 / 실패 0**(+2건). 승격 순서와 중복 요청이 없는 것은 테스트로 확인했으며, 체감 속도 개선은 추정(측정값 없음).

- **[E5 완료] 2026-12-23 — 구간 추적과 성능 측정 모듈 추가 (Windows PC)**
  - **구간 추적 (E5)**: 엔진 준비·초기화, 문서 열기·읽기·저장, 타일 그리기와 대기 시간이 Perfetto 기록에 `Libre…` 이름으로 남음. 이름은 `LibreTrace`(`core:common`)에만 둘 것.
    - 타일 대기는 요청부터 다 그릴 때까지이며, 보이는 타일(`LibreTileWaitVisible`)과 미리 그리는 타일(`LibreTileWaitPrefetch`)을 구분함. Android 10 이상에서만 기록됨. 미리 요청한 뒤 화면에 들어온 타일은 `Prefetch`로 남음.
    - 중간에 멈출 수 있는(suspend) 작업에는 `asyncSection`을 쓸 것. `section`은 시작한 스레드에서 끝나야 함.
  - **측정 모듈 (E5)**: `:benchmark`가 앱 시작, 문서 열기, 스크롤을 각각 5번 잼(`LibreBenchmark`). 문서는 모듈이 직접 만들어 항상 같음.
    - 앱의 `benchmark` 빌드 유형을 잼. 릴리스와 같은 설정이고 앱 ID가 `com.libreproject.app.benchmark`라서 설치된 앱과 문서를 건드리지 않음. 릴리스 빌드 설정은 바꾸지 않음.
    - 엔진은 `~/.libre-lok-prebuilt/26.2.7.3`(또는 `LIBRE_LOK_PREBUILT_DIR`)에서 바로 가져옴. **이 폴더가 없으면 미리보기 엔진으로 만들어지므로 측정값에 의미가 없음.** 엔진 버전을 바꾸면 `app/build.gradle.kts`의 경로도 바꿀 것.
    - 측정 명령: `./gradlew :benchmark:connectedBenchmarkAndroidTest`
  - **Baseline Profile (E5)**: 만드는 코드(`BaselineProfileGenerator`)만 있고 **프로필 파일은 아직 없음.** `-PbaselineProfile=true`로 만든 결과를 `app/src/main/baseline-prof.txt`에 넣으면 릴리스에 적용됨.
  - **CI**: 측정 모듈이 컴파일되는지도 확인함(`:benchmark:compileBenchmarkKotlin`).
  - **검증**: 전체 명령(네이티브 빌드, 측정 모듈 컴파일 포함) 성공, **86개 스위트 · 649건 / 실패 0**. 엔진이 든 측정용 앱까지 만들어지는 것을 확인함. 측정은 실행하지 않았으므로 성능 수치는 없으며, 측정 코드의 동작은 추정.

- **[E1 완료] 2026-12-23 — CI 자동 검증 추가 (Windows PC)**
  - **자동 검증 (E1)**: main에 푸시하면 GitHub Actions가 기준 검증 명령(모듈 경계, 단위 테스트, Hilt, 네이티브 빌드)을 실행함. 설정은 `.github/workflows/verify.yml` 하나임. GitHub의 Actions 화면에서 직접 실행할 수도 있음.
    - `.md` 파일만 바뀐 푸시는 검증하지 않음. 검증 중에 새로 푸시하면 앞의 실행은 멈추고 최신 커밋만 검증함.
    - 실패하면 실행 화면 아래의 `test-reports`에서 테스트 보고서를 7일 동안 받을 수 있음.
    - **엔진 바이너리, 키스토어, APK 빌드는 CI에 넣지 않음.** 기준 검증 명령을 바꾸면 이 파일도 함께 바꿀 것.
    - Ubuntu 24.04를 씀. NDK 버전(`libs.versions.toml`)을 바꾸면 그 버전이 실행 환경에 들어 있는지 확인할 것.
    - `gradlew`에 실행 권한을 추가함. 없으면 Linux에서 실행되지 않음.
  - **검증**: 새로 복제한 폴더에서 CI와 비슷한 조건(LF 줄바꿈, UTC, 영어, 빌드 캐시 없음)으로 같은 명령을 실행해 성공, **86개 스위트 · 649건 / 실패 0**. GitHub(Linux)에서의 첫 실행도 성공함(`2fdb32a`, 약 6분).

- **[N18 완료] 2026-12-23 — DOCX 콘텐츠 컨트롤 입력, N1~N18 모두 끝남 (Windows PC)**
  - **양식 입력란 채우기 (N18, Writer)**: 커서가 드롭다운·콤보 상자·날짜 입력란(DOCX 콘텐츠 컨트롤)에 들어가면 문서 위에 막대가 나오고, 항목이나 날짜를 골라 넣음. 막대에는 입력란 이름이 표시됨. 읽기 전용 문서에서는 나오지 않음.
    - 엔진 콜백 55를 `LokNativeCallbackRouter`가 `ContentControl`로 바꿈. 커서가 움직일 때마다 같은 알림이 다시 오므로 내용이 바뀔 때만 화면에 알림.
    - **값을 넣을 때는 `LokEngineGateway.fillContentControl`로만 할 것.** 엔진은 항상 커서가 있는 입력란에 넣고, 없는 항목 번호를 받으면 앱이 강제 종료될 수 있음. 그래서 보내기 직전에 같은 입력란인지와 항목 번호를 확인함.
    - 표 안의 입력란에서는 표 편집 막대 대신 입력란 막대만 보임. 커서를 입력란 밖으로 옮기면 표 막대가 돌아옴.
    - 체크박스는 누르면 엔진이 직접 바꾸므로 앱에 따로 만든 것이 없음(추정).
  - **한계**
    - 엔진이 현재 고른 항목과 날짜를 알려 주지 않음. 항목 목록에 현재 값이 표시되지 않고, 날짜는 오늘부터 시작함.
    - 그림 입력란은 지원하지 않음.
    - 편집이 잠긴 입력란인지도 알려 주지 않아 막대가 그대로 나옴.
    - 예전 방식의 Word 양식 필드(콘텐츠 컨트롤이 아닌 것)는 다른 엔진 기능이라 포함하지 않음.
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **86개 스위트 · 649건 / 실패 0**(+4건). 엔진 동작은 26.2.7.3 원본 코드로 확인했으며 화면 결과는 추정.

- **[N17 완료] 2026-12-23 — WebDAV 폴더 열기와 양방향 동기화 (Windows PC)**
  - **WebDAV 폴더 열기 (N17)**: 계정 카드의 "폴더 열기"로 서버 폴더를 보고, 파일을 누르면 앱 문서 폴더로 받아 엶. 같은 파일을 다시 열면 같은 문서가 열리고, 서버에 새 내용이 있으면 먼저 받음.
    - 폴더 목록 요청(`PROPFIND`)은 `WebDavPropfind`가 소켓으로 직접 보냄. Android의 `HttpURLConnection`이 이 메서드를 거부하기 때문임. 인증서와 호스트 이름은 확인하지만 **네트워크에 설정된 프록시는 쓰지 않음.**
    - 항목 주소는 서버가 준 주소를 쓰지 않고 요청한 폴더 주소와 이름으로만 만듦. 암호가 다른 서버로 가지 않게 하기 위함이므로 바꾸지 말 것.
  - **양방향 동기화 (N17)**: `WebDavDocuments.sync` 한 곳에서만 처리함. 기기만 바뀌면 올리고, 서버만 바뀌면 받음(직전 내용은 버전 기록에 남음).
    - **둘 다 바뀌면 덮어쓰지 않고 충돌 사본으로 올림.** 그 문서는 이후 사본과 동기화되므로 저장할 때마다 사본이 늘지 않음. 서버 원본은 폴더에서 다시 열면 됨.
    - 열려 있거나 저장하지 않은 편집이 있는 문서는 서버 내용으로 바꾸지 않음. 서버에서 지워진 파일 때문에 기기 문서를 지우지 않으며, 앱에서 문서를 지워도 서버 파일은 남음.
    - 저장하면 업로드가 자동으로 예약됨. 홈 화면이 살아 있을 때만 동작하고, 없으면 다음에 홈을 열 때 예약됨. **서버에서 바뀐 내용은 자동으로 받지 않음**(파일을 열거나 "지금 동기화"를 누를 때 받음).
    - "지금 동기화"는 그 계정과 연결된 문서 전부와, 마지막에 연 앱 내부 문서를 처리함.
  - **연결 기록**: 문서와 서버 파일의 짝, ETag, 내용 해시는 `WebDavLinkFiles`(`working_sessions/webdav_links`)에 있음. 기존 `WebDavEtagStore`는 없앰. 업데이트 뒤 첫 동기화에서는 내용이 같으면 그대로 연결하고, 다르면 충돌 사본을 한 번 만듦.
  - **한계**: 시스템 파일 선택기로 연 문서는 여전히 동기화 대상이 아님. 서버에 폴더 만들기, 이름 바꾸기, 삭제는 없음.
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **85개 스위트 · 645건 / 실패 0**(+17건). 폴더 목록과 전송은 로컬 테스트 서버로 확인했으며, Android에서의 WorkManager·소켓 동작과 화면 결과는 추정.

- **[N16 완료] 2026-12-23 — 찾기 결함 수정, 템플릿으로 저장, Markdown 내보내기 (Windows PC)**
  - **찾기 결함 수정**: 결과 위치로 화면이 이동하고, 커서가 2쪽 이후에 있어도 결과가 강조됨. 결과가 이미 보이면 화면은 움직이지 않음.
    - 찾기·바꾸기는 `EditorWriterHandler.search`로만 보낼 것. 명령이 끝났다는 알림(`UnoCommandResult`)을 받아 `onSearchFinished`에서 화면을 옮김.
    - **Android용 엔진은 Writer에서 "찾을 수 없음"을 알리지 않음**(원본 코드의 `HAVE_FEATURE_DESKTOP` 조건). Writer는 완료 알림의 `success`로 판단함. Calc·Impress는 반대로 `success`가 항상 거짓이므로 먼저 오는 `SearchNotFound`로 판단함.
    - 엔진은 지난 강조를 커서가 움직일 때마다 다시 보냄. 같은 강조가 다시 와도 "찾을 수 없음" 표시를 지우지 않음.
  - **템플릿으로 저장 (N16, Writer·Calc·Impress)**: 파일 메뉴에서 이름을 정하면 홈의 템플릿 목록에 추가됨. 읽기 전용 문서에서도 됨.
    - 보관함에는 `TemplateStore.addTemplate`으로만 넣을 것. 같은 이름이 있으면 덮어쓰지 않고 번호를 붙임.
    - **비밀번호가 걸린 문서는 거부함.** 템플릿과 그것으로 만든 문서에 내용이 비밀번호 없이 남기 때문임.
    - Draw와 Math는 엔진에 템플릿 형식이 없어 메뉴에 나오지 않음.
  - **Markdown 내보내기 (N16, Writer)**: "다른 이름으로 저장 · 내보내기" 목록에 있음. 문서에 넣은 그림은 엔진이 파일 안에 글자(base64)로 넣으므로 파일이 커지고, 이를 지원하지 않는 뷰어에서는 그림이 보이지 않음.
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **83개 스위트 · 628건 / 실패 0**(+9건). 엔진 동작은 26.2.7.3 원본 코드로, Markdown 필터가 들어 있는지는 배포 APK로 확인했으며 화면 결과는 추정.
  - Windows에서 `classes.jar`를 다른 프로세스가 쓰고 있다며 빌드가 실패하면, 이 프로젝트의 Gradle 데몬이 파일을 잡고 있는 것일 수 있음. 그 데몬을 끝내고 다시 실행하면 됨.

- **[N15 완료] 2026-12-23 — Writer 제목 개요 이동 (Windows PC)**
  - **제목 개요 (N15, Writer)**: 탐색기 패널에 문서의 제목 목록이 나오고, 누르면 그 제목으로 이동함. 읽기 전용 문서에서도 동작함.
    - 목록은 임시 ODT(`.outline_*.odt`)를 만들어 읽고 바로 지움(`WorkingCopyCoordinator.readHeadings`, `OdtOutlineParser`). 문서 전체를 저장하는 작업이라 입력할 때마다 읽지 않고, 패널을 열 때와 새로 고침을 누를 때만 읽음.
    - 이동 명령은 `EngineCommands.goToHeading`으로만 만들 것. 엔진은 제목 글자로 찾으므로 같은 제목이 여러 개면 첫 번째로 가고, "1. 개요"처럼 숫자와 점으로 시작하면 장 번호로 먼저 찾아 다른 제목으로 갈 수 있음. 이런 제목은 문서 처음부터 같은 문단을 검색해 찾아감.
    - **`.uno:NavElement`는 보내지 말 것.** 엔진이 인수를 버린 뒤 빈 값을 참조해 앱이 강제 종료될 수 있음(이전 인계 메모의 방법은 틀렸음).
  - **커서 위치로 화면 이동**: 캔버스는 커서를 따라 스크롤하지 않음. 커서를 먼 곳으로 옮기는 명령 뒤에는 `EditorHost.revealCaret()`을 부를 것(`CaretRevealer`). 제목 이동, Writer 쪽 선택, 변경 위치로 이동(N9)에 적용함.
  - **함께 고친 결함 (Writer 여러 쪽 문서)**: 전체 엔진에서 Writer는 문서 전체가 한 화면이고 갱신 알림이 항상 파트 0으로 옴. 앱이 커서가 있는 쪽을 파트로 써서, 쪽이 바뀌면 화면이 맨 위로 돌아가고 2쪽부터는 갱신 알림이 맞지 않았음. 캔버스에 파트를 넘길 때는 `canvasPartIndex`를 거칠 것. 미리보기 엔진은 쪽을 따로 그리므로 제외함.
  - **한계**
    - 글상자 안의 제목은 같은 제목이 다른 글상자에 있거나 숫자와 점으로 시작하면 목록에서 뺌. 숨긴 구역의 제목도 뺌.
    - 필드·각주·글자처럼 넣은 그림·줄바꿈이 든 제목은 검색으로 찾을 수 없음. 이런 제목이 겹치거나 숫자와 점으로 시작하면 다른 제목으로 갈 수 있음.
    - 목록을 읽은 뒤 제목을 고치면 새로 고침을 눌러야 반영됨.
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **82개 스위트 · 619건 / 실패 0**(+23건). 엔진 동작은 26.2.7.3 원본 코드로 확인했으며 화면 결과는 추정.

- **[N3~N14 완료] 2026-12-23 — 기능 N3~N14 완료 (Windows PC)**
  - **보관본·버전 기록 (N3)**: 충돌·복구 사본을 홈에서 열고, 기기에 저장하고, 지울 수 있음. 저장할 때마다 직전 내용을 문서당 5개까지 보관함(파일당 50MB, 전체 300MB까지).
    - **편집 중인 문서의 원본은 `WorkingCopyOriginSync.writeOrigin`으로만 덮어쓸 것(Base는 `OdbDatabaseRepository.saveDatabase`).** 다른 경로로 쓰면 버전 기록이 남지 않음. 사본 이름은 `KeptCopyFiles`로만 만들 것(이름에서 원래 문서와 이유를 읽음).
    - 문서에 비밀번호를 걸면 읽을 수 있는 이전 버전이 남지 않도록 기록을 지움.
  - **PDF 옵션·공유 (N4)**: 쪽 범위, 그림 화질, PDF/A, 암호를 고를 수 있고 원본이나 PDF를 다른 앱으로 보냄.
    - 옵션은 `LokJson.pdfExportOptions`로만 만들 것(엔진이 쉼표에서 자르므로 문자를 이스케이프함). **암호 PDF는 만든 뒤 암호가 걸렸는지 확인하는 단계를 빼지 말 것.** 엔진은 암호를 빠뜨려도 실패로 알리지 않음.
    - 다른 앱에 주는 파일은 `ShareOutbox`에만 둘 것. 하루 뒤 앱을 시작할 때 지움.
  - **클립보드 (N5)**: 다른 앱과 글자·서식(HTML)·그림을 주고받음. 앱 안에서 복사한 것은 엔진의 원래 복사본을 붙임. Calc에 여러 줄을 붙일 때는 HTML 표로 바꿔 넘김(글자로 넘기면 엔진이 번들에 없는 대화상자를 엶).
  - **설정 화면 (N6)**: 작성자 이름, 테마, 자동 저장 간격(5·15·30·60초), 문서를 열 때 배율. 작성자 이름은 다음에 여는 문서부터 적용됨.
  - **Calc 정렬 (N7)**: 기준을 여러 개 지정함(`CalcSortDialog`). 엔진에는 선택 범위의 순번이 아니라 시트 전체의 열 번호를 보냄.
  - **Writer 페이지 설정 (N8)**: 용지 방향·크기·여백. 방향 → 크기 → 여백 순서로 보내며, 같은 쪽 스타일을 쓰는 쪽 전체에 적용됨을 화면에 알림.
  - **변경 내용 목록 (N9, Writer)**: 변경을 하나씩 수락·거부하거나 그 위치로 이동함. **한 건 처리는 `settleTrackedChange`로만 할 것.** 이미 없는 번호를 보내면 엔진이 커서 위치의 다른 변경을 처리함.
  - **스타일·주소·함수 (N10·N11)**: 스타일 패널에서 문서의 모든 스타일을 검색해 적용함. 폰에서도 셀 주소를 입력해 이동하고, 수식을 입력하면 함수를 추천함.
  - **발표 (N12)**: 발표 중 슬라이드를 골라 이동하고 화면을 가림(`B`, `.` 키). 뒤로 가기와 Esc는 고르기 화면을 먼저 닫음. 다른 슬라이드로 이동하면 가림이 풀림.
  - **숨긴 행·열 (N13)**: 머리글에 두 줄 표시가 나오고, 누르면 다시 보임. 필터로 가려진 행은 `CalcSizeSpan.isFiltered`로 구분하며 숨긴 행으로 표시하지 않음.
  - **Base (N14)**: 실행 취소·다시 실행 50단계(Ctrl+Z, Ctrl+Y). CSV를 새 테이블로 만들거나 기존 테이블에 추가하고, 테이블을 CSV로 내보냄.
    - 문서 내용은 `BaseStudioViewModel.updateLoaded`를 거쳐서만 바꿀 것. 여기서 실행 취소 단계를 기록함.
    - 내보낼 때 수식으로 실행될 수 있는 값 앞에 작은따옴표를 붙이고, 가져올 때 그 하나를 다시 뗌(`OdbCsv`). 음수 같은 일반 숫자에는 붙이지 않음.
    - 테이블 데이터가 64MB를 넘으면 저장을 거부함. 저장되더라도 다시 열 수 없기 때문임.
  - **한계**
    - 큰 내용은 Android 클립보드에 넣을 수 없어 같은 문서 안에서만 붙여넣을 수 있음.
    - 엔진이 현재 여백을 알려 주지 않아 페이지 설정에 현재 값이 표시되지 않음.
    - 변경 내용의 한 건 처리는 Writer만 가능함(Calc는 엔진 명령이 없음).
    - CSV는 16MB, 값 100만 개까지 가져옴. 가져온 열은 모두 `TEXT` 형식임. SQL 결과는 내보낼 수 없음.
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **80개 스위트 · 596건 / 실패 0**(+45건). 엔진 동작은 26.2.7.3 원본 코드로 확인했으며 화면 결과와 다른 앱과의 연동은 추정.

- **[R13 완료] 2026-12-22 — 묶음 R13 전체와 F9·D8·D9·D10·E8 완료 (Windows PC)**
  - **슬라이드쇼**: 외부 화면은 그 화면의 폭으로 따로 그리고, 새 그림이 준비될 때까지 이전 그림을 유지함(`SlideImages`). 외부 창이 실제로 떠 있을 때만 "출력 중"으로 표시함(`ExternalSlideOutput`).
    - 판서와 노트는 슬라이드 번호가 아니라 `part.hash`에 묶임. 순서를 바꿔도 따라감. **번호를 키로 되돌리지 말 것.**
    - 폰에서는 발표자 화면을 위아래로 나누고 조작부를 스크롤할 수 있게 함. 리모컨 키를 누르고 있어도 한 장만 넘어감.
    - 슬라이드 그림을 실제 비율로 그림(E8, `PartImageRenderer`). 정사각형으로 그린 뒤 메인 스레드에서 자르던 과정이 없어짐.
  - **슬라이드 목록**: 폰 체크박스와 일괄 작업이 동작함. 삭제 안내의 개수가 실제와 같음. 끌어서 옮길 때 가장자리에서 자동으로 스크롤됨(`SlideReorderList`).
  - **대화상자 (D10)**: 입력 칸이 있는 대화상자는 `LibreFormDialog`(`core:designsystem`)를 쓸 것. 본문이 세로로 스크롤되므로 그 안에 `LazyColumn`을 넣지 말 것. WebDAV 계정 시트는 입력란과 계정 목록을 한 목록으로 합침.
  - **링크 삽입**: 선택한 글자가 URL로 바뀌지 않음. Writer는 텍스트를 비우면 빈 값을 보내고, 엔진이 선택한 글자에 링크를 검(`SwEditShell::InsertURL`로 확인). 다른 앱은 선택한 글자를 링크로 바꾸므로 텍스트를 입력해야 함.
  - **Base**: 표·SQL 결과·보고서가 `OdbGrid`를 함께 쓰고 보이는 행만 그림. 행 삭제와 `WHERE` 없는 `UPDATE`·`DELETE`는 먼저 확인함. SQL 템플릿은 선택한 표의 실제 열 이름을 씀.
  - **에디터**
    - 시트·슬라이드 전환은 `EditorHost.selectPart`로만 할 것. 전환 중인 파트를 기억해 연속으로 눌러도 명령이 다른 시트에 적용되지 않음.
    - 읽기 전용 사유에 "문서 자체가 편집을 막음"을 추가함. 저장할 수 없는 위치인지는 `AcquiredDocumentSession.isOriginWritable`로 구분함.
    - 검색창을 열면 바로 입력할 수 있음. Impress·Draw의 빈 "스타일" 탭과 메뉴를 뺌(`DocumentFamily.hasStylesPanel`).
    - 함수 마법사는 커서 위치에 함수를 넣음. 이름 상자 목록에는 직접 입력한 주소만 쌓임. 새 시트 이름이 겹치지 않고, 쓸 수 없는 이름은 입력할 때 알려 줌(`SheetNames.kt`).
    - 같은 이름의 레이어를 추가하거나 읽기 전용 문서를 비교하면 이유를 알려 줌.
  - **문구·접근성**: 홈 오류를 "문서 생성 실패"와 일반 오류로 나눔. 삭제 아이콘, 숫자 서식 기호, 슬라이드 체크박스에 설명을 붙이고 코드에 있던 문구를 `strings.xml`로 옮김.
  - **구조 정리**: F9(슬라이드쇼·슬라이드 목록 파일 분리), D8(`ToolbarParts.kt`, `SuiteToolbarSlots.kt`), D9(`InspectorCommon.kt`). 폰과 태블릿은 도구막대를 보여 주는 조건이 일부러 다르므로 조건은 각 화면(`EditorBottomChrome`, `EditorAdaptiveWorkspace`)에 남김. D12 중 `onUpdateLaser`·`laserPoint` 연쇄는 지우고, 폰 슬라이드 막대의 콜백 4개는 연결함.
  - **한계**
    - 발표 중 홈으로 나가면 외부 화면은 지금처럼 켜진 채로 남음. 따로 결정된 내용이 없어 기존 동작을 유지함.
    - 함수 마법사는 여는 괄호까지만 넣고, 뒤에 있던 수식은 그대로 둠.
    - Impress·Draw·Calc에서는 선택한 글자의 서식을 유지한 채 링크를 걸 수 없음(엔진이 링크 필드로 바꿈).
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **72개 스위트 · 551건 / 실패 0**(+16건). 화면 배치와 외부 화면 출력 결과는 추정.

- **[R12 완료] 2026-12-22 — 묶음 R12 전체와 F1·F8·D5·D6·D7·E9·A4·A5 완료 (Windows PC)**
  - **서명 검증 (R12-1·2·3·17, E9)**: 데스크톱 LibreOffice로 서명한 문서를 "변조됨"으로 잘못 표시하던 문제를 고침. LibreOffice 저장소의 서명 파일 4개를 테스트에 넣어 확인함(`core/data/src/test/resources/signed/`, 출처는 그 폴더의 `README.md`).
    - 파일을 통째로 메모리에 올리지 않고 읽으면서 검사함(`XmlDsigCanonicalizer`). 서명마다 따로 판정함.
    - **"확인할 수 없음"(`SignatureState.UNVERIFIABLE`) 상태를 새로 둠.** 지원하지 않는 방식(GPG 등)이거나 너무 큰 경우이며, 변조로 표시하지 말 것.
    - 작업 중 찾아 함께 고친 결함: rsa-sha1 서명 미지원(이제 검사는 하지만 신뢰하지는 않음), GPG 서명을 변조로 표시, ECDSA 서명값 형식 오류, `&#13;` 정규화 오류.
  - **최근 문서 (R12-4·13, A5)**: 고정한 문서를 다시 열어도 고정이 유지됨. 정상으로 닫은 문서의 저널은 바로 지우고, 편집 없이 강제 종료된 저널은 다시 열 때나 앱을 시작할 때 정리함. **`recentDocumentDao`에 직접 쓰지 말고 `RecentDocumentsStore.recordOpened`를 쓸 것**(직접 쓰면 고정이 풀림).
  - **WebDAV (R12-5~9)**: 여러 문서를 이어서 올려도 앞의 업로드가 취소되지 않음. 고정한 문서가 아니라 마지막에 연 문서를 올리고 이름을 알려 줌. 계정 목록에 대기 중, 실패 이유, 마지막 동기화 시각이 나옴.
    - 서버에서 파일이 지워졌으면 새로 올리고, 올리는 사이 서버 파일이 바뀌었으면 충돌 사본으로 올림.
    - `https://`와 호스트가 있는 주소만 추가할 수 있음. 리다이렉트는 따라가지 않고 실패로 알림. 전에 추가한 `http://` 계정은 남아 있지만 올릴 때 실패 이유가 표시됨.
  - **실패 처리 (R12-10, A4·D7)**: 저장소 오류로 앱이 종료될 수 있던 `launch`를 `CoroutineScope.launchReporting`(`core:common`)으로 바꿈. **DB·파일·엔진을 쓰는 작업을 화면 쪽에서 시작할 때는 `launch` 대신 이것을 쓸 것.** 내보내기·인쇄·닫기가 실패해도 화면이 잠긴 채 남지 않음. 템플릿을 연속으로 눌러도 문서가 하나만 만들어짐.
  - **Base (R12-11·15·16, D6·F8)**: 여러 줄 SQL과 큰따옴표 이름을 모든 문장에서 쓸 수 있음(`OdbSqlTokenizer`). 폴더가 다른 같은 이름의 쿼리를 따로 보여 주고 따로 저장함. 폼 초안은 입력한 표에만 저장됨. 적용되지 않은 SQL을 성공으로 표시하지 않고, 실패한 자동 저장은 다시 시도함.
  - **템플릿·글꼴 (R12-12·14)**: 다른 프로그램이 만든 템플릿도 문서 형식이 올바르게 바뀜. 글꼴은 이름 부분만 읽고, TTC에 든 글꼴을 모두 목록에 보여 줌.
  - **코드 이동·중복 제거**: F1(`DocumentSecurityInspector` 1,256 → 275줄, `OdfArchiveSealer`·`OdfSignatureVerifier` 분리), D5(`OdfPackage.writeOdf`, `BoundedZipReader.listEntries`), D6(`OdbSerialization`, `OdbContentXml`). 계획에 있던 `StarBasicMacroScanner`는 R10-19에서 매크로 기능을 없애 만들지 않음.
  - **한계**
    - 시스템 파일 선택기로 연 문서는 여전히 WebDAV로 올릴 수 없음(앱 안에 저장된 문서만 가능).
    - GPG 서명은 내용을 확인하지 못하고 "확인할 수 없음"으로만 표시함.
    - 한 `INSERT`에 값 묶음을 여러 개 쓰는 문장은 지원하지 않고 오류로 알림.
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **71개 스위트 · 535건 / 실패 0**(+30건). WebDAV 전송은 로컬 테스트 서버로 확인했으며, WorkManager 동작과 화면 결과는 추정.

- **[R11 완료] 2026-12-22 — 묶음 R11 전체와 F2·F6·F7·D4·A3 완료 (Windows PC)**
  - **원칙 (A3)**: 엔진의 상태(시트 보호, 숨김, 보기 모드, 틀 고정, 열 너비·행 높이)는 엔진이 알려 준 값만 화면에 씀. 명령을 보낸 직후 앱이 결과를 미리 추측해 상태를 바꾸지 말 것.
  - **R11-1 숨김·보호 표시**: `getPartInfo`를 연결해 숨긴 슬라이드와 보호된 시트를 실제대로 보여 줌. 숨긴 슬라이드는 다시 표시할 수 있고 슬라이드쇼에서 빠짐.
    - **시트 보호는 "해제"만 됨.** 설정은 엔진이 번들에 없는 암호 대화상자를 항상 열어서 명령 표에서 막고(`UnoDialogUse.UNLESS_OFF`) 메뉴에서 뺌.
    - 암호가 걸린 시트도 해제할 수 없음. 해제 전에 작업 파일에서 암호 여부를 확인하고(`SheetPasswordReader`), 확인할 수 없으면(`.xls`, 비밀번호로 보호한 문서 등) 안내만 함.
    - 엔진이 시트 탭 색은 알려 주지 않아 파일에 있던 탭 색은 여전히 표시되지 않음.
  - **R11-2·3 댓글**: Writer 댓글 본문(HTML)을 글자로 바꿔 보여 줌. Calc는 셀 옆, Impress·Draw는 해당 슬라이드에만 핀을 표시함.
  - **R11-4 머리글 위치**: 실제 열 너비·행 높이를 구간 목록(`CalcSheetGeometry`)으로 받아 씀. 엔진이 열·행마다 픽셀 아래를 버리고 더하므로 앱도 같은 식으로 계산함(`CalcAxisLayoutIndex`). **twip을 그대로 더하는 방식으로 되돌리지 말 것.** 숨긴 열·행의 머리글은 건너뜀.
  - **R11-5 틀 고정**: 고정한 행·열이 실제로 제자리에 남음. 화면을 최대 4구획으로 나누고 화면↔문서 좌표 변환을 모두 `ViewportPanes.kt`에서 함. **캔버스에서 `scrollXPx`·`scrollYPx`로 좌표를 직접 계산하지 말고 `ViewportController`의 변환 함수를 쓸 것.**
  - **R11-6·7 입력**: Calc 셀을 두 번 누르면 확대 대신 셀 편집이 시작됨(읽기 전용 문서는 계속 확대). 영문 단어마다 대문자가 되던 원인으로 보이는 키보드 설정을 뺌.
  - **R11-8 보기 모드**: 메뉴에 "기본 보기"를 추가함. 마스터·노트 보기에서 슬라이드쇼를 시작하면 기본 보기로 돌아온 뒤 시작함. 이 두 보기에서는 슬라이드 추가·복제·삭제·이동·숨기기를 막고 안내함.
    - 타일을 항상 기본 보기로 그려 마스터·노트 보기가 화면에 나오지 않던 문제도 고침. 노트 보기는 명령(`.uno:NotesMode`)이 바로 적용되지 않아 `setPartMode`로 바꿈.
  - **코드 이동·중복 제거**: F2(캔버스 화면 962 → 450줄, 포인터 처리·타일 그리기·탭 기록 분리), F6(슬라이드쇼·수식 핸들러 분리), F7(`LokEventStream`, `loadDocument` 분리), D4(`readDocumentSize`, `sizeOrPartsEvent`).
  - **한계**
    - 고정한 영역이 화면의 70%를 넘으면(폰에서 넓은 열을 여러 개 고정한 경우) 스크롤할 자리가 없어 그 방향은 고정하지 않음.
    - 저장되지 않은 상태에서 이름을 바꾸거나 복제한 시트는 문서에 암호 걸린 시트가 하나라도 있으면 보호를 해제할 수 없음.
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **69개 스위트 · 505건 / 실패 0**(+23건). 엔진 동작은 26.2.7.3 원본 코드로 확인했으며 화면 결과는 추정.

- **[4번 완료] 2026-12-22 — 권장 작업 순서 4번(N1, N2, E2, E3, E4) 완료 (Windows PC)**
  - **N1 색·줄 간격**: 도구막대에 버튼을 추가함. 색 견본은 시트 탭 색 대화상자와 함께 씀(`FormattingColorControls.kt`의 `ColorPalettes`, `ColorSwatchGrid`).
    - Writer: 글자색, 형광펜, 줄 간격(1·1.5·2줄). Calc: 글자색, 셀 배경색. Impress·Draw: 글자색, 형광펜, 줄 간격.
    - **형광펜 버튼은 Writer에서 글자를 선택했을 때만 켜짐. 이 조건을 빼지 말 것.** 선택 없이 보내면 엔진이 칠하기 모드로 들어가 다음에 선택한 글자까지 칠함(`textsh1.cxx`).
    - **Impress·Draw 버튼은 도형이나 도형 안 글자가 선택됐을 때만 켜짐**(`SelectionOverlayState.hasTextFormatTarget`). 선택 없이 보내면 문서 기본값이 바뀜.
    - 색이 없음(자동)은 엔진 값 `-1`이고 앱에서는 `null`임. 검정은 0이므로 구분할 것.
  - **N2 단어 수·선택 합계**: Writer는 쪽 번호 옆에 단어·글자 수(선택하면 선택한 부분), Calc는 시트 탭 오른쪽에 선택한 셀의 합계와 평균을 보여 줌. 엔진 문장에서 숫자와 순서만 읽으므로 엔진 언어와 무관함(`EngineStatusText`).
  - **E2 엔진 메모리 회수**: Android 레벨을 엔진 기준값으로 바꿈(`LokMemoryTrim`). 사용 중 메모리 부족과 화면 숨김은 캐시 비우기(1000), 백그라운드는 유휴 스레드 정리까지(3000). 그 뒤 `mallopt(M_PURGE)`로 시스템에 돌려줌(Android 9 이상).
    - 엔진은 앱에 하나뿐이라 `LibreApplication`에서 한 번만 호출함. 문서 창마다 부르던 호출은 뺌. 엔진을 아직 쓰지 않았으면 라이브러리를 새로 불러오지 않음.
  - **E3 마우스 휠**: 휠로 스크롤, Shift+휠로 가로 스크롤, Ctrl+휠로 포인터 위치 기준 확대·축소. 휠이 0.25초 멈추면 선명한 타일을 요청함(`WheelInput`).
  - **E4 화면 재실행**: 커서를 움직일 때 태블릿의 메뉴 막대와 슬라이드 목록이 다시 실행되던 원인 2곳을 고침. 줄어든 정도는 측정하지 않음.
  - **한계**
    - 이미 칠한 색과 같은 형광펜 색을 다시 고르면 형광펜이 지워짐(엔진 동작).
    - 선택한 글자의 색이 섞여 있으면 한 가지 색이나 "없음"으로 보일 수 있음(추정).
    - 도형의 채우기·선 색, Writer 표 셀 배경, 견본에 없는 색 직접 입력은 넣지 않음.
  - **빌드 참고**: `classes.jar`를 다른 프로세스가 사용 중이라는 오류가 나면 앞선 빌드의 Gradle 데몬이 잡고 있는 것임. 자신이 띄운 데몬만 종료하고 다시 실행할 것.
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **66개 스위트 · 482건 / 실패 0**(+11건). 엔진 동작은 26.2.7.3 원본 코드로 확인했으며 실행 결과는 추정.

- **[R10-10~13 완료] 2026-12-22 — R10-10~13 완료, 묶음 R10 전체 완료 (Windows PC)**
  - **R10-10 앱에서 만든 문서**: "바로 만들기"와 템플릿으로 만든 문서는 앱 안(`local_documents/`)에만 있음. 목록에서 제거하면 "기기에 저장하고 제거 / 완전히 삭제 / 취소"를 물음.
    - 앱을 시작할 때 이 폴더의 파일 중 최근 목록에 없는 것을 다시 넣음. 전에 제거해 찾을 수 없던 문서도 다시 보임.
    - 문서가 열려 있거나 저장되지 않은 편집이 남아 있으면 옮기거나 지우지 않고 안내함. 옮길 때는 기기에 쓰기가 끝난 뒤에만 앱 안의 파일을 지움.
    - 이 폴더의 문서에 `RecentDocumentsStore.remove`를 쓰지 말 것(목록에서만 빠지고 다음 실행 때 다시 나타남). 폴더 경로는 `appDocumentsDir()` 한 곳에 있음.
  - **R10-11 창이 반복 호출되던 문제**: 시스템은 창을 처음 연 파일로 기억함. A를 B로 다른 이름 저장한 창이 있을 때 A를 열면 같은 창으로 되돌아오므로 `FLAG_ACTIVITY_MULTIPLE_TASK`로 새 창을 엶. A가 이미 다른 창에 있으면 그 창을 앞으로 가져옴. **이 플래그를 빼지 말 것.**
  - **R10-12 다른 창에서 열린 파일에 저장**: 다른 이름으로 저장, 내보내기, 편집용 사본, 홈의 "기기 폴더에 저장"에서 대상이 다른 창에 열려 있으면 쓰지 않고 안내함.
  - **R10-13 파일 선택 중 앱이 종료된 경우**: 파일 선택기 결과(`EditorIntent.PickerResult`)는 문서가 다시 열릴 때까지 기다렸다가 실행함. 비밀번호 입력도 기다림. 선택기를 새로 추가하면 결과 인텐트에 `PickerResult`를 붙일 것.
  - **코드 이동 (F5 일부)**: `EditorRoute`의 파일 선택기를 `EditorDocumentPickers.kt`로 분리함. `EditorCanvasHost` 분리는 남음.
  - **한계**
    - 앱이 종료됐다가 다시 열린 뒤 넣는 그림은 원래 커서 위치가 아닌 문서 처음에 들어갈 수 있음(추정).
    - 같은 파일이라도 저장소 앱이 다른 주소로 알려 주면 "다른 창에 열려 있음"을 알아채지 못함. 이때는 기존 저장 충돌 검사가 막음(수정 시각을 알려 주는 저장소에서만).
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **62개 스위트 · 471건 / 실패 0**(+9건). 창 전환과 프로세스 종료 후 복원은 Android 동작이라 실행 결과는 추정.

- **[R10-20 완료] 2026-12-22 — R10-20(`.odf` 표시·저장) 완료 (Windows PC)**
  - **원인**: 엔진(LOK)이 독립 수식 문서를 지원하지 않아 화면을 그리지 못하고 저장을 항상 거부함.
  - **방법 (`ARCHITECTURE.md` 3.4절, ADR-06)**: 수식 내용은 앱(`FormulaDocument`)이 보관하고 `.odf`도 앱이 직접 저장함. 화면·PDF·인쇄에는 수식을 담은 임시 `.odt`를 엔진에 읽기 전용으로 엶.
    - **입력 중인 글자도 저장됨**: "수식 적용"을 누르지 않아도 저장·자동 저장·닫기 확인에 포함됨. "수식 적용"은 화면을 다시 그림. PDF로 내보낼 때는 마지막에 입력한 내용으로 먼저 다시 그림.
    - 수식을 바꾸지 않으면 파일 내용을 그대로 보존함. 바꾸면 옛 미리보기 그림과 디지털 서명은 뺌.
    - 비밀번호로 보호한 `.odf`도 수식 글자가 입력창에 나옴(전에는 암호화된 파일을 읽어 빈 칸이었음).
    - 수식 문서에서 동작하지 않는 편집 메뉴와 검색 버튼은 뺌. 편집은 수식 입력창에서 함.
  - **하지 말 것**: `.odf`를 엔진에 직접 열지 말 것. 임시 `.odt`의 프레임에 크기나 미리보기 그림을 넣지 말 것(없어야 엔진이 수식의 실제 크기를 잼). 프레임을 "글자처럼" 고정하지 말 것(쪽보다 큰 수식이 줄어들지 않음).
  - **한계**
    - 바꾼 수식의 MathML에는 StarMath 글자만 들어감. LibreOffice 계열은 정상으로 열지만, MathML만 읽는 프로그램에는 글자로 보임.
    - StarMath 글자 없이 MathML만 든 `.odf`는 화면에는 나오지만 입력창은 빈 칸으로 시작함.
    - 다른 프로그램이 비밀번호를 건 `.odf`와 `.mml`은 열 수 없고 오류로 알림.
  - **코드 이동**: `OdfPackage`를 `core:data`에서 `core:common`으로 옮김(엔진 모듈도 사용). `OdfFormulaParser`는 `FormulaDocument`에 합침.
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **61개 스위트 · 462건 / 실패 0**(+9건). 엔진 동작은 26.2.7.3 원본 코드로 확인했으며 실행 결과는 추정.

- **[A2 완료] 2026-12-22 — A2(엔진 명령 인자·분류 정리) 완료 (Windows PC)**
  - **동작 변경 없음**: 코드 위치만 정리함.
  - **인자 빌더 `EngineCommands`**(`feature:editor-shell`): 앱이 가진 값과 엔진에 보내는 값이 다른 명령만 모음. 시트 추가·이름 변경·이동·복제·삭제·탭 색, 열 너비·행 높이, 틀 고정, 레이어 추가·수정, 그림 삽입·문서 비교의 파일 URL.
    - 함수에 넣는 번호는 모두 0부터 셈. 1부터 세는 엔진 번호로 바꾸는 일은 빌더 안에서만 함.
    - 값을 그대로 넘기는 명령(`GoToCell`, `EnterString`, 댓글 등)은 옮기지 말 것(ADR-03).
    - 표 삽입·링크·기호·책갈피는 문자열 리소스를 쓰므로 `NativeInsertCommands`(`feature:suite-editors`)에 그대로 둠.
  - **명령 분류 표 `UnoCommandPolicy.RULES`**(`core:model`, 이전 이름 `UnoDialogPolicy`): 3개 파일에 있던 집합 6개를 명령당 한 줄로 합침. `effect`(변경 없음·내용 변경·시트/슬라이드 변경·실행 취소), `dialog`, `allowedReadOnly`를 정함.
    - **새 명령을 추가할 때**: 표에 없으면 "내용을 바꾸는 명령"으로 처리됨. 보기·이동만 하는 명령이면 표에 넣어야 읽기 전용 문서에서 실행되고, 문서가 "수정됨"으로 바뀌지 않음.
    - `LokKeyMapping`의 단축키 규칙은 합치지 않음. `Ctrl+F`처럼 앱 화면을 여는 키를 다루므로 뜻이 다름.
    - `.uno:DataSort`는 계속 차단함. 풀려면 N7에서 `ARCHITECTURE.md` 3.3절과 함께 바꿀 것.
  - **검증**: 이전 집합 6개와 새 표의 판정을 명령 190개로 비교해 모두 같음을 확인함(비교용 임시 테스트는 지움). 전체 명령(네이티브 빌드 포함) 성공, **61개 스위트 · 453건 / 실패 0**(+10건).

- **[R10-22 완료] 2026-12-22 — R10-22(새로 입력한 전화번호의 앞자리 0) 완료 (Windows PC)**
  - **방법**: 숫자로 바뀌면 글자가 사라지는 입력이면 셀을 먼저 "문자" 서식(`.uno:NumberFormatValue`=100)으로 바꿈. 규칙은 `CellTextEntry` 한 곳에 있음.
    - **수식 입력줄**: 확정할 때 전체 글자를 보고 판단함(`09` 같은 두 자리도 유지).
    - **셀에 직접 입력**: 엔진이 알려 주는 편집 중 글자를 `CellTypingTracker`가 따라가다가 `010`처럼 0으로 시작하는 숫자가 3자리가 되면 바꿈. 두 자리에서 바꾸면 `09:30`·`01/02` 입력이 망가지므로 **2자리로 줄이지 말 것.**
    - 16자리 이상 정수와 `+`가 붙은 8자리 이상 정수도 같음. 여러 셀을 선택한 상태에서는 선택 전체에 서식이 적용되므로 보내지 않음.
  - **다른 방법을 쓰지 않은 이유**: `'`를 붙이면 이미 문자 서식인 셀에는 `'`까지 저장됨. 다른 서식 명령(`NumberFormatType` 등)은 편집을 끝내지만 `NumberFormatValue`는 끝내지 않음(엔진 `formatsh.cxx` `ExecuteNumFormat`).
  - **한계**: 직접 입력한 두 자리 값(`01`)은 여전히 숫자가 됨. 실행 취소가 두 단계(값, 서식)로 나뉨. 바코드 스캐너처럼 아주 빠르게 입력하고 바로 Enter를 보내면 판단이 늦어 다음 셀의 서식이 바뀔 수 있음(추정).
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **60개 스위트 · 443건 / 실패 0**(+4건). 엔진에서의 실행 결과는 추정.

- **[R10-21 완료] 2026-12-22 — R10-21(CSV 앞자리 0) 완료 (Windows PC)**
  - **작업 기준 (2026-12-22 사용자 지시)**: 모든 작업은 **안드로이드 앱에서 잘 동작하는 것**이 기준임(예: 갤럭시 S25 울트라, 갤럭시 탭 S11). 데스크톱 LibreOffice와 같은 동작이라는 이유로 끝내지 말 것. PC JVM과 안드로이드의 차이, 메모리, 스레드, 폰·태블릿 화면 폭을 함께 확인할 것.
  - **R10-21**: CSV를 열 때 숫자로 바뀌면 글자가 사라지는 열만 "문자" 형식으로 지정함(`NumberLikeTextColumns` → `DelimitedTextFormat.textColumns`).
    - 대상: 앞자리 0(`010…`, 우편번호, `0,123`), 16자리 이상 정수, `+`가 붙은 8자리 이상 정수(국제 전화번호). 이런 값이 하나라도 있으면 열 전체가 문자가 됨.
    - 금액·소수·`+5` 같은 일반 숫자 열은 숫자로 남아 계산할 수 있음. 문자 열은 `SUM` 등에서 빠짐.
    - 파일 전체를 검사하지만 값마다 객체를 만들지 않음. 판별은 엔진 스레드 밖에서 함(엔진 스레드에서 하면 다른 문서의 화면 그리기까지 멈춤). **다시 `dispatcher.execute` 안으로 옮기지 말 것.**
    - CP949는 안드로이드 ICU의 `windows-949`로 처리됨(AOSP `convrtrs.txt`로 확인).
  - **새로 찾은 결함(고치지 않음)**: R10-22(새로 입력한 전화번호의 앞자리 0).
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **59개 스위트 · 439건 / 실패 0**(+4건).

- **[R10-4·17·19 완료] 2026-12-22 — R10-19(매크로 화면 제거), R10-4(수식 적용), R10-17(CSV 열기·저장) 완료 (Windows PC)**
  - **R10-19**: 매크로 메뉴·화면·인텐트·상태·검사 코드·설정·문자열을 제거함. 도구 메뉴는 Calc의 시트 보호에만 남음. 문서 안의 `Basic/`은 읽거나 지우지 않고 보존함. `.uno:RunMacro` 차단(`UnoDialogPolicy`)은 유지함.
  - **R10-4 수식 적용**: `SelectAll`+IME 대신 `.uno:ConfigName`(`UnoCommand.MATH_SET_FORMULA`) 하나로 수식 전체를 바꿈(실행 결과는 추정).
    - 다른 수식으로 들어가면 이전 수식의 내용이 남지 않음.
    - `.odf`를 열면 파일에서 수식을 읽어 채움(`OdfFormulaParser`). 열 때 한 번만 읽음.
    - **한계**: 문서 안에 있는 기존 수식을 읽는 LOK API가 없음. 빈 칸으로 시작하고, "수식 적용"을 누르면 전체가 바뀐다고 화면에 안내함.
  - **R10-17 CSV/TSV**: `DelimitedTextFormat`이 인코딩(BOM → UTF-8 → CP949 → Windows-1252)과 구분자(`,` `;` 탭 `|`)를 판별해 `documentLoadWithOptions`로 엶.
    - 저장할 때는 엔진이 UTF-8·쉼표로 쓴 파일을 원래 구분자·인코딩·BOM·줄바꿈으로 다시 씀. 원래 인코딩에 담을 수 없는 글자가 있으면 UTF-8(BOM)로 저장함.
    - TSV는 엔진이 확장자를 몰라 저장이 실패하던 경로였음. 형식을 `csv`로 지정해 해결함.
    - **저장 옵션을 엔진에 넘기지 말 것**: `doc_saveAs`가 옵션을 `", "`로 다시 이어 붙여 인코딩 값을 인식하지 못함.
    - **`Batch=true`를 빼지 말 것**: 없으면 번들에 없는 옵션 대화상자를 열려다 열기가 취소됨. **부작용**: CSV/TSV를 한 번 열면 앱 프로세스가 끝날 때까지 엔진의 안내창·확인창이 자동으로 취소됨. 끄는 방법은 프리빌트에 없음. 다른 형식에는 보내지 말 것.
  - **새로 찾은 결함(고치지 않음)**: R10-20(`.odf` 표시·저장), R10-21(CSV 앞자리 0).
  - **검증**: 전체 명령(네이티브 빌드 포함) 성공, **59개 스위트 · 435건 / 실패 0**(매크로 전용 테스트 2건 제거, 13건 추가).

- **[3번 앞부분 완료] 2026-12-22 — 권장 작업 순서 3번 앞부분(A1, R10-1·2·5·6·14·15·16, 새 결함 R10-18) 완료 (Windows PC)**
  - **A1 UNO 계약 테스트**: LibreOffice 26.2.7.3 원본 `.sdi`에서 뽑은 명령 1,956건의 표와 앱이 보내는 명령을 대조함. 수정 전 코드에서 R10-1·2·5·6·15·16·18을 모두 잡는 것을 확인함.
    - 표: `core/model/src/testFixtures/resources/uno-contract.tsv`. 직접 고치지 말고 `python scripts/generate-uno-contract.py <LibreOffice 원본 폴더>`로 다시 만들 것(엔진 버전을 바꿀 때).
    - 검사 도우미: `UnoContract.violation(앱, 명령, 인자)`. 다른 모듈은 `testImplementation(testFixtures(projects.core.model))`를 추가하면 쓸 수 있음.
    - 자동 대조 범위: 모든 `UnoCommand` 상수, 앱별 메뉴, `NativeInsertCommands`·찾기 인자, `LokJson` 타입, `EditorViewModelTest`에서 엔진으로 보낸 모든 명령.
    - **막지 못하는 것**: 툴바·인스펙터가 직접 보내는 명령은 "어느 앱에도 없는 명령"만 잡힘(앱이 틀린 경우는 못 잡음. 이번에는 화면별로 한 번 대조해 이상 없음을 확인). 값이 틀린 경우(R10-3)와 실행 결과(R10-4)도 잡지 못함.
  - **R10-1**: `Float64`는 `"float"`, `UnsignedInt32`는 `"uint32"`로 보냄. 엔진이 모르는 타입이라 값이 버려지던 글꼴 크기·행 높이·Draw 레이어 전환이 대상임.
  - **R10-2**: 열 너비 인자 이름을 `ColumnWidth`로 바꿈.
  - **R10-5 틀 고정**: 토글 명령 대신 `FreezePanesColumn`·`FreezePanesRow`에 개수를 넣어 항상 둘 다 보냄. 엔진이 알려 주는 고정 개수로 화면 상태를 맞춤. A1에서는 고정할 것이 없어 아무것도 하지 않음.
  - **R10-6 매크로**: **번들 엔진으로는 문서 매크로를 실행할 수 없음을 확인함.** 스크립트 URL 실행에 필요한 `ScriptProtocolHandler`와 `SfxMacroLoader`가 프리빌트에 없음. 명령을 보내지 않고 "지원하지 않음"으로 안내하며, 거짓 "실행했습니다" 안내는 삭제함.
  - **R10-14·15**: Writer 비교는 `NoAcceptDialog=true`로 대화상자를 막음. Calc에서는 변경 추적과 문서 비교를 모두 숨김(메뉴·인스펙터 탭·충돌 대화상자). 기준은 `DocumentFamily.supportsTrackedChanges` 한 곳임.
  - **R10-16**: Impress/Draw는 `InsertMath`·`SetDefault`를 씀. Math에서는 "서식 없이 붙여넣기"와 "모두 선택"을 메뉴와 오른쪽 클릭 메뉴에서 숨김.
  - **R10-18 (새 결함)**: Draw/Impress "균등 배분"이 보내던 `DistributeSelection`은 원본에서 메뉴 이름일 뿐이라 동작하지 않았음. "가로 간격 균등"·"세로 간격 균등" 두 항목으로 바꿈.
  - **검증**: 전체 명령 성공, **57개 스위트 · 424건 / 실패 0**(+8건).

- **[2번 완료] 2026-12-22 — 권장 작업 순서 2번(데이터 손실 R10-3·7·8·9) 완료, D2·F4 포함 (Windows PC)**
  - **R10-3 시트 이동·복제**: `.uno:Move`에 `UseCurrentDocument=true`를 보내고 오른쪽 이동 위치를 바로잡음(`EditorCalcHandler.placeSheetBeforeArgs`).
    - **추가로 찾은 원인**: 엔진은 "현재 문서"를 제목(확장자를 뺀 파일 이름)으로 찾는데(`tabvwshf.cxx` `ExecuteMoveTable`, `objmisc.cxx` `GetTitle`), 작업 파일이 모두 `document.<확장자>`였음. 스프레드시트를 두 개 열면 시트가 다른 문서로 옮겨질 수 있어 작업 파일 이름을 `document-<세션 ID 앞 8자>.<확장자>`로 바꿈. **이름을 다시 고정하지 말 것.**
    - 이전 버전이 남긴 복구본은 옛 이름 그대로 열림. 그런 복구본 두 개를 동시에 열었을 때만 같은 위험이 남음.
  - **R10-7 다른 이름으로 저장**: 내보내는 동안 입력을 막고(`isClosing`), 그 사이 편집이 감지되면 한 번 더 내보낸 뒤 전환함. 내보내기가 실패하면 문서를 열어 둔 채 자동 저장을 다시 예약함. 이전 세션 닫기가 실패하면 백그라운드에서 다시 정리함.
  - **R10-8 Base 폼 입력**: 레코드·폼·탭·표 이동, 표 변경, SQL 실행 전에 입력 중인 값을 해당 레코드에 반영함(`editLoaded`). SQL 실행 중에 데이터가 바뀌면 결과를 적용하지 않고 안내함(이전에는 알림 없이 버려짐).
  - **R10-9 Base 외부 변경**: 저장 직전에 원본 수정 시각을 비교해, 바뀌었으면 쓰지 않고 "덮어쓰기 / 원본 다시 불러오기 / 취소"를 물음. 복구한 편집을 저장할 때도 같음. 기준 시각은 내용을 읽기 전에 확인한 값을 씀(`OdbDatabaseDocument.originModifiedMillis`). 수정 시각을 알려 주지 않는 저장소에서는 에디터와 같이 검사하지 않음.
  - **D2**: 저장 완료 처리 4곳을 `acknowledgeOriginSave`로, 다른 이름 저장 2종을 `exportThenSwitch`로 통합.
  - **F4**: `BaseStudioViewModel.kt`에서 `BaseStudioContract.kt`, `BaseStudioEdits.kt`, `BaseDraftCheckpointer.kt`를 분리.
  - **검증**: 전체 명령 성공, **56개 스위트 · 416건 / 실패 0**(+9건). 수정 전 코드로 되돌리면 새 테스트 9건과 보강한 기존 테스트 1건이 모두 실패하는 것도 확인함.
  - **빌드 참고**: `classes.jar`가 사용 중이라는 오류가 반복되면 Gradle 데몬이 파일을 잡고 있는 것임. 자신이 띄운 데몬인지 확인하고 그 PID만 종료할 것.

- **[1번 완료] 2026-12-22 — 권장 작업 순서 1번(준비) 완료: F3·D1. 앱 동작 변경 없음 (Windows PC)**
  - **F3 `DocumentModels.kt` 분리**: `UnoCommand`·`UnoArgValue`를 `UnoCommand.kt`로, `DocumentFormatPreference`·`ExportFormat`을 `ExportFormat.kt`로 옮김. 패키지와 코드 내용은 그대로임(892줄 → 554줄). Calc·발표·Base·보안 모델은 아직 옮기지 않음.
  - **D1 테스트 공용화**: `core/data/src/testFixtures/`에 공용 부품 5개 파일을 만들고 `core:data`, `feature:home`, `feature:base-studio`, `feature:editor-shell` 테스트를 전환함. 테스트 코드는 공용 부품을 포함해 약 330줄 줄어듦.
    - `FileOriginConnector`: 실제 파일로 동작하는 원본 연결. `fixedSource`를 주면 모든 URI가 그 파일을 가리킴. 해제한 권한은 `releasedUris`에 남음
    - `InMemoryRecentDocumentDao`, `InMemorySessionJournalDao`(값 넣기는 `upsert`, 확인은 `entries`), `InMemoryDataStore`, `TestCertificates`, `MainDispatcherRule`
    - `EditorViewModelTest`: 준비 코드를 `newEditor(파일, lok)`·`viewModel.open(파일)`로 줄임
    - 다른 모듈에서 쓰려면 `testImplementation(testFixtures(projects.core.data))`를 추가함
    - 빌드 설정: `gradle.properties`에 `android.experimental.enableTestFixturesKotlinSupport=true` 추가(AGP 실험 옵션). 새 외부 라이브러리는 없음
    - 일부러 남긴 fake: 시각을 조작하는 `ClockedOriginConnector`, 고의로 실패하는 DataStore·DAO, 호출을 기록하는 `EditorViewModelTest`의 connector·DAO, 읽기를 거부하는 홈 connector, 엔진 게이트웨이 fake
  - **검증**: `verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug :core:lok-engine:externalNativeBuildDebug` 성공. **56개 스위트 · 407건 / 실패 0**이고 테스트 이름 목록도 작업 전과 같음.
  - **줄 번호**: 리포트의 `DocumentModels.kt`와 위 테스트 파일들의 줄 번호는 더 이상 맞지 않음. 이름으로 찾을 것.

- **[전체 분석 완료] 2026-12-22 — 프로젝트 전체 분석 완료(제미나이 시작 → 클로드 완료 및 재분석). 코드 수정은 아직 없음 (Windows PC)**
  - **한눈에 보기**
    - 코드는 `51a8fe9` 그대로임(56개 스위트 · 407건). 이후 커밋은 `PROGRESS.md`·`GEMINI.md`만 바꿨고 빌드·테스트는 실행하지 않음.
    - 분석 결과는 아래 **[전체 분석 통합 리포트 (2026-12-22)]** 한 곳에 있음. D1·D2·F3·F4·A1과 R10-1·2·3·5·6·7·8·9·14·15·16·18 완료, 나머지는 미수정 상태.
    - 다음에 할 일은 리포트의 **[권장 작업 순서]** 1번부터임.
  - **경위**: 제미나이가 08:19에 전체 분석(중복·추상화, 오류·취약점, 리팩토링·고도화, 기능 아이디어)을 시작했으나 08:29~08:33에 개인 사용량 한도 소진(`RESOURCE_EXHAUSTED 429`)으로 중단됨. 같은 날 클로드(Claude Code)가 이어받아 끝냄.

    | 영역 | 제미나이 | 클로드 |
    |---|---|---|
    | `core/data` | 보고서 제출 | 실제 코드와 대조해 정정 |
    | `core/lok-engine`·`document-canvas`·`jsdialog-compose` | 보고서 제출 | 코드 및 LibreOffice 26.2.7.3 원본과 대조해 정정 |
    | `feature/*` 4개 모듈, `app` | 보고서 없이 중단 | 새로 분석해 완료 |
    | 추상화·중복·리팩토링·고도화·기능 아이디어 | 일부 제안만 있음 | 1차 정리가 부실해 전 모듈을 다시 분석하고 교차 검증 |
    | 통합 리포트 | 작성 못 함 | 완료 |

  - **커밋 흐름**
    - `cb50f4a`: 1차 통합 리포트(R10~R14), 제미나이 보고서 정정표, 실기기 테스트 항목 제외 규칙
    - 이번 커밋: 추상화·중복·리팩토링·고도화·기능 아이디어 재분석 반영
  - **이번 재분석에서 바뀐 점**
    - **R14 재작성**: 추상화 5건(A), 중복 12건(D), 파일 분리 10건(F)과 그대로 둘 파일 목록
    - **고도화(E) 신설**: 13건. 근거가 없던 제미나이 성능 제안 3건도 판정함
    - **기능 아이디어(N) 재평가**: 18건과 보류 1건. 엔진 지원 여부·난이도·선행 작업을 적고, 현재 구조로 어려운 기능을 따로 정리
    - **새 결함 5건 추가**: R10-14~17, R12-17
    - **1차 리포트의 오류 정정**: UNO 계약 테스트는 R10-3을 막지 못함, 미사용 문자열 38개 → 80개, ODF ZIP 쓰기 중복 2곳 → 5곳, 저장 완료 처리 3곳 → 4곳
    - **작업 순서 변경**: R14는 맨 뒤가 아니라 관련 결함을 고치기 직전에 진행
  - **다음 작업자가 지킬 것 (제미나이·클로드 공통)**
    - 전체 분석을 다시 돌리지 말 것. 제미나이의 멈춘 서브에이전트 3개(Data and Security / Engine and Canvas / Feature and UI Auditor)와 이전 대화의 감사 보고서 2개도 쓰지 말 것(틀린 항목과 어긋난 줄 번호가 있음).
    - 리포트의 "제미나이 보고서 정정", "그대로 둘 파일", "보류 또는 하지 않음" 항목은 고치지 말 것.
    - 줄 번호는 `51a8fe9` 기준임. 코드를 고친 뒤에는 함수 이름으로 위치를 다시 찾을 것.
    - 코드 이동, 중복 제거, 동작이 바뀌는 수정은 커밋을 나눌 것. 묶음을 고치면 리포트 제목에 ✅와 커밋을 적을 것.
    - 실기기 테스트는 사용자가 직접 진행함(`GEMINI.md` 4절 5항). 보고·계획·인수인계서에 넣지 말고, 아래 과거 기록에 남은 실기기 확인 항목도 옮기지 말 것.
  - **다음 작업 (사용자 요청 시)**
    1. ~~준비: D1(테스트 공용화), F3(`UnoCommand` 분리)~~ ✅ 완료
    2. ~~데이터 손실 수정: R10-3·7·8·9~~ ✅ 완료
    3. 엔진 명령 정리: ~~A1(계약 테스트), A2(인자 빌더·분류 표), R10-1·2·4·5·6·10~22~~ ✅ 완료
    4. 이후는 [권장 작업 순서] 5번부터. 사용자가 정할 내용은 리포트의 [사용자 결정이 필요한 항목] 참조.

- **[R8·R9 완료 기준선] 2026-12-22 — R8 + R9 완료 및 `origin/main` 푸시 완료, Release APK 빌드 대기 (Windows PC)**
  - **기준 코드 커밋**: `51a8fe9` (베이스 `be2ce7f` + R8/R9 39개 파일 반영, 미완성 코드 없음, 워킹 트리 클린).
  - **검증 기준**: 아래 명령이 **56개 스위트 · 407건 / 실패 0**이면 정상 (`be2ce7f` 393건 대비 +14건: R8 +7, R9 +7).
    - 명령: `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug :core:lok-engine:externalNativeBuildDebug --no-daemon`
    - NDK 빌드(`arm64-v8a`·`x86_64`): 성공 (`lok_abi.h` `selectPart`/`moveSelectedParts`/`setViewReadOnly` `static_assert` 통과).
  - **커밋 흐름 (R8 → R9)**:
    - `51a8fe9`: R8(엔진 보류 4건: `setViewReadOnly`, `setClientZoom`/`setClientVisibleArea`+Calc 확장, `movePart`+Draw 레이어, LOK 26.2 도형 JSON 파서+앵커 드래그) & R9(네이티브 `.uno:ToggleObjectRotateMode`+`Ref1`/제한 회전, Base Studio 경량 작업 사본 `OdbWorkingCopyStore` 크래시 복구).
  - **다음 작업 (사용자 요청 시)**:
    1. 최신 `arm64-v8a` Release APK 빌드 (`powershell -ExecutionPolicy Bypass -File scripts/build-android-apk.ps1 -Release -AbiList arm64-v8a`, 16KB ELF 정렬·v2 서명 검증 및 캐시·데몬 정리).

- **[R9 완료] 2026-12-22 `GRAPHIC_ROTATE` 네이티브 회전 모드 전환 & Base Studio 프로세스 종료 대비 작업 사본 구현 (Windows PC)**
  - **1) `GRAPHIC_ROTATE` 가상 상단 스템 제거 → 네이티브 `.uno:ToggleObjectRotateMode` + 정확 핸들/`Ref1` 피벗 전환**:
    - 원인: LibreOffice 26.2.7.3(`svx/source/svdraw/svdmrkv.cxx`) 기본 드래그 모드(`SdrDragMode::Move`)는 8개 리사이즈 핸들만 생성하며 도형 위 상단 스템 핸들이 없어 기존 `SelectionHandleKind.GRAPHIC_ROTATE` 드래그 시 빈 공간을 클릭해 도형 선택이 해제됨. 반면 `.uno:ToggleObjectRotateMode`(`SID_OBJECT_ROTATE`)는 Writer(도형 `drawsh.cxx` · 이미지 `grfsh.cxx`), Calc(`drawsh5.cxx`), Impress/Draw(`drviewse.cxx`) 4개 앱 모두 지원하며, 회전 모드에서 모서리 핸들 드래그로 코어 네이티브 회전을 수행함.
    - 수정:
      - `core:model` (`DocumentModels.kt`): `UnoCommand.TOGGLE_OBJECT_ROTATE_MODE` 추가, `GraphicSelectionState`에 `rotationPivot: TwipPoint?`·`isRotateMode: Boolean` 추가.
      - `core:lok-engine` (`LokSelectionCallbackParser.kt`): `handles.kinds.others["12"]`(`SdrHdlKind::Ref1`, 거울 모드 `Ref2="13"` 제외) 파싱 및 Writer 이미지 제한 회전(`bLimitedRotation=true` 시 모서리 4핸들 `1,3,6,8` 단독 방출) 감지.
      - `core:document-canvas` (`SelectionHandleGeometry.kt`, `SelectionOverlayCanvas.kt`): 가상 상단 스템 `GRAPHIC_ROTATE` 제거, 엔진 JSON 핸들이 존재하면 실제 핸들 집합만 투영(Writer 이미지 회전 시 유령 변 핸들 제거), 회전 모드 시 모서리 강조 링 + `Ref1`/중심 피벗 크로스헤어 렌더링, 읽기 전용 모드에서는 도형 핸들 히트 생략.
      - `feature:suite-editors` & `feature:editor-shell` (`DrawShapeToolbarStrip.kt`, `GraphicSelectionContextualBar.kt`, `LibreMenuCatalog.kt`, `EditorContract.kt`, `EditorLokEventReducer.kt`, `EditorViewModel.kt`, `EditorAdaptiveWorkspace.kt`, `EditorBottomChrome.kt`, `EditorScreen.kt`): Impress/Draw 툴바·Draw 도형 메뉴 + Writer/Calc 도형 선택 컨텍스트 바에 회전 모드 토글 연결, `.uno:ToggleObjectRotateMode`를 비변경 명령(`NON_MUTATING_UNO_COMMANDS`)으로 등록하고 `LOK_CALLBACK_STATE_CHANGED`/`GRAPHIC_SELECTION`/`Back` 선택 해제와 양방향 동기화.
  - **2) Base Studio 프로세스 종료 대비 경량 작업 사본(`base_draft.json`) 및 Room 저널 통합**:
    - 원인: 기존 `BaseStudioViewModel`은 Activity 재생성만 메모리로 유지했고, Android 백그라운드 프로세스 종료(`lmkd`) 시 미저장 테이블·쿼리·폼 입력 초안이 유실되며 `.odb` 세션이 최근 문서/복구 저널과 연동되지 않았음.
    - 수정:
      - `core:data` (`OdbWorkingCopyStore.kt`, `WorkingSandboxCleaner.kt`): 80+ MiB 내장 Firebird DB를 복사하지 않고 스튜디오 편집 델타(`tables`, `savedQueries`, `selectedTableName`, `sqlDraft`, `selectedFormId`, `activeFormRecordIndex`, `formFieldDraft`, `selectedReportId`)만 `working_sessions/<sessionId>/base_draft.json`에 `AtomicFiles.writeAtomically`로 원자 체크포인트. 기존 Room `SessionJournalDao`(스키마 v1 유지)·`RecentDocumentDao`(`DocumentFamily.BASE`, `isPinned` 보존)와 연동해 `WorkingSandboxCleaner` 복구본 보존, `RecentDocumentsStore.remove()` URI 권한 보호, 홈 `hasPendingRecovery` 배지 표시가 자동 연동됨. 손상/초과 크기 초안은 `conflicts/corrupt_base_*.json`으로 격리 후 원본으로 안전 복구. `WorkingSandboxCleaner`에 60초 경과 미삭제 `odb_(open|base|save)_*.odb` 임시 파일 정리 추가.
      - `feature:base-studio` (`BaseStudioViewModel.kt`, `BaseStudioScreen.kt`, `strings.xml`): 편집 후 5초 유휴 자동 체크포인트, `LifecycleEventEffect(Lifecycle.Event.ON_STOP)` 즉시 백그라운드 체크포인트, `onCleared()` 프로세스 스코프 비차단 정리(`STATE_CLOSED_UNFLUSHED` / `STATE_CLOSED_CLEAN`), 저장/폐기 시 초안·저널 정리 및 복구·손상 격리 스낵바 안내 추가.
  - **검증**: `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug :core:lok-engine:externalNativeBuildDebug --no-daemon` — **56개 스위트 · 407건 / 실패 0 / 오류 0 / 스킵 0** (+1 스위트 · +7건: `OdbWorkingCopyStoreTest` +3, `BaseStudioViewModelTest` +2, `LokSelectionCallbackParserTest` +1, `EditorViewModelTest` +1; `SelectionOverlayHitTestTest` 갱신).

- **[R8 완료] 2026-12-21 엔진 보류 항목 4건(`libreoffice-26.2.7.3` 업스트림 대조 분석 · 수정) (Windows PC)**
  - **근거**: `LibreOffice/core` 태그 `libreoffice-26.2.7.3` 원본(`desktop/source/lib/init.cxx`, `include/LibreOfficeKit/LibreOfficeKit.h`, `sc/source/ui/unoobj/docuno.cxx`, `sc/source/ui/view/tabview.cxx`, `sd/sdi/sdraw.sdi`, `sd/source/ui/view/drviews2.cxx`/`drviews3.cxx`/`drviews4.cxx`, `sd/source/ui/unoidl/unomodel.cxx`, `svx/source/svdraw/svdmrkv.cxx`)과 로컬 코드를 대조해 결함을 확정.
  - **1) `ReadOnly=true` 로드 옵션 (`lok_abi.h`, `lok_bridge_jni.cpp`)**:
    - 원인: `lo_documentLoadWithOptions`는 `ReadOnly` 키를 소비하지 않고 잔여 문자열을 `FilterOptions`로 그대로 전달해 CSV/TXT 읽기 전용 열기를 오염시킴.
    - 수정: `documentLoadWithOptions("ReadOnly=true")` 호출 제거(항상 `documentLoad` 사용). `_LibreOfficeKitDocumentClass`에 slot 73 `setViewReadOnly`(`static_assert` 검증) 추가 후, 읽기 전용 또는 수정 암호 거절 시 `initializeForRendering` 직후 `setViewReadOnly(doc, lokViewId, true)` 호출.
  - **2) `setClientZoom` / `setClientVisibleArea` (`lok_bridge_jni.cpp`, `NativeLokBridge`, `DefaultLokEngineGateway`, `ViewportController`, `TileRenderScheduler`, `DocumentTiledSurface`)**:
    - 원인: `ScGridWindow::PaintTile`은 타일 렌더 후 `origZoomX/Y`를 복원하므로 `setClientZoom` 미호출 시 비 100% 배율에서 Calc 셀 커서·마우스 히트가 타일과 어긋남. `setClientVisibleArea` 및 `.uno:ViewRowColumnHeaders` 미호출로 빈 Calc 시트가 약 20열×50행에서 스크롤 확장되지 않음.
    - 수정: `setClientZoom`·`setClientVisibleArea` JNI/게이트웨이 연결. `TileRenderScheduler`가 초기 구성·핀치 확정 시 `setClientZoom`을 1회 동기화(Calc는 크기·`.uno:CellCursor` 재조회로 커서 재정렬), 팬/플링 시 100ms 디바운스로 `setClientVisibleArea` 동기화(Calc 우측/하단 경계 근접 시 `.uno:ViewRowColumnHeaders?x=...&y=...&width=...&height=...`로 `lcl_ExtendTiledDimension` 트리거해 시트 자동 확장).
  - **3) Impress 슬라이드 이동 & Draw 레이어 (`lok_abi.h`, `lok_bridge_jni.cpp`, `DefaultLokEngineGateway`, `DocumentModels`, `UnoDialogPolicy`, `EditorPresentationHandler`, `ImpressDrawInspectorDecks`)**:
    - 원인: `.uno:MovePage`는 LibreOffice `sdraw.sdi`에 존재하지 않음. `.uno:InsertLayer`·`.uno:ModifyLayer`는 4인자(`LayerName`, `IsVisible`, `IsLocked`, `IsPrintable`)가 아니면 `rReq.Ignore()`로 전량 무시됨. `.uno:ModifyLayer`는 `LayerTabBar::GetCurPageId()`를 수정/개명하고 `.uno:SwitchLayer`는 `CurPageId`를 옮기지 않음. `.uno:DeleteLayer`는 미번들 `messagedialog.ui` 확인 대화상자를 열고 표준 레이어에서 `assert(false)`.
    - 수정: LOK `selectPart`(slot 50)·`moveSelectedParts`(slot 51)로 `LokEngineGateway.movePart` 구현(`nPosition = if (to < from) to - 1 else to` — `MovePages` "after" 의미 일치), `.uno:DeletePage` 미사용 `Index` 인자 제거, 죽은 `UnoCommand.IMPRESS_MOVE_SLIDE` 제거. `.uno:InsertLayer`·`.uno:ModifyLayer` 4인자 완비, `SelectDrawLayer`에 `.uno:SwitchLayer(WhatLayer=tabId)` 연결, `ImpressDrawState.engineActiveTabLayerIndex`로 엔진 현재 탭 일치 시에만 `ModifyLayer` 허용(타 레이어 오수정·개명 방지), `.uno:DeleteLayer`를 `UnoDialogPolicy.ALWAYS_DIALOG`에 추가하고 UI 삭제 버튼 제거.
  - **4) 도형 선택 파서 & 도형/텍스트 핸들 드래그 좌표 (`DocumentModels`, `LokSelectionCallbackParser`, `SelectionHandleGeometry`, `SelectionOverlayCanvas`)**:
    - 원인: LOK 26.2 `LOK_CALLBACK_GRAPHIC_SELECTION`은 5번째 쉼표 뒤에 `{"id":...,"handles":{"kinds":{"rectangle":...}}}` JSON을 붙이는데 기존 `parseLongs()`가 이를 통째로 `Ignored`로 버렸음. 또한 도형·텍스트 핸들 드래그가 손가락 터치 위치(`down.position`, 최대 28dp 오차)를 그대로 전송해 `SdrView::PickHandle` 빗나감 및 워터드롭 초기 점프 발생.
    - 수정: `parseGraphicSelection`이 `{` 앞 숫자 접두어와 후행 JSON(`isMathObject`·`SdrHdlKind` 1..8 정확 트윕 좌표)을 함께 파싱하고 `resolveGraphicHandles`가 엔진 핸들 좌표를 우선 투영. 도형 핸들(`GraphicHandleHit.knobCenter`)과 텍스트 워터드롭(`WaterdropHandleHit.anchorPoint` = 캐럿 중심)을 Calc과 동일한 `computeAnchoredHandleDragPoint`(앵커 기준 1:1 델타)로 통일.
  - **검증**: `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug :core:lok-engine:externalNativeBuildDebug --no-daemon` — **55개 스위트 · 400건 / 실패 0 / 오류 0 / 스킵 0** (+7건: `LokSelectionCallbackParserTest` +1, `DefaultLokEngineGatewayTest` +3, `TileRenderSchedulerTest` +1, `SelectionOverlayHitTestTest` +2; `UnoDialogPolicyTest`·`EditorViewModelTest` 보강).

- **[R5~R7 완료 기준선] 2026-12-21 — R5~R7 점검·수정 완료 (`be2ce7f`, 55개 스위트 · 393건)**
  - **커밋 흐름 (R5 → R7)**:

    | 커밋 | 단계 | 내용 |
    |---|---|---|
    | `39d710c` | R5 | 엔진 재분석 |
    | `4e23faf` | R6-1 | 데이터 안전 |
    | `0e06db4` | R6-2 | 에디터 세션 |
    | `2ae434b` | R6-3 | 캔버스 입력 |
    | `3837583` | R6 | 인수인계 |
    | `dd6e7c8` | R7 | ①~⑨ |
    | `a95e815` | R7 | 컴파일 오류 수정 |
    | `be2ce7f` | R7 | R5~R7 인수인계 |

  - **R5~R7에서 고친 범위**:
    - **엔진**
      - 다중 문서 뷰 전환
      - 파트 목록 동기화
      - 기존 댓글 표시
      - 이벤트 버퍼 유실 시 전체 재렌더
    - **캔버스**
      - 타일 깜빡임
      - 우클릭
      - 메모리 트림
      - 문서 전환 시 IME 조합
      - 느린 핀치
      - 재시도 한도
      - HardwareBuffer 데드 코드
    - **에디터**
      - Save As 후 재생성
      - 세션 누수와 상태 초기화
      - 패밀리별 댓글 명령
      - 슬라이드 선택 ID
      - 수식 대상 셀
      - 썸네일 갱신
      - 인쇄 백그라운드 복사
      - Back 충돌 검사
    - **데이터·보안**
      - WebDAV ETag
      - 시작 크래시
      - DOCTYPE 거부
      - 보관함 원자 가져오기
      - 서명 래핑과 경로 이탈 차단
      - 봉인 저장 평문 차단
      - 복구본 보존
      - URI 권한 유지
      - PBKDF2 총량 제한
    - **Base**
      - 재생성 시 편집 유지
      - ODB 스트리밍
      - SQL 리터럴 키워드 처리
  - **사고 기록 (`a95e815`)**:
    - 무슨 일: 전체 검증 이후 `app/.../DocumentWindowRegistry.kt` 끝에 `-` 한 줄이 들어갔고, 이 줄이 R7 커밋에 함께 포함됨. 그 결과 컴파일 오류.
    - 조치: 즉시 원복해 푸시함.
    - 교훈: 커밋 직전에 `git status`로 의도하지 않은 파일이 없는지 확인할 것.

- **[R7 완료] 2026-12-18 R6 남은 항목 ①~⑨ — 인쇄·이벤트 유실·봉인·복구·URI 권한·Base Studio·ODB·PBKDF2·SQL (Windows PC)**
  - **커밋**: `dd6e7c8`(R7 전체) · `a95e815`(검증 이후 섞여 들어간 `DocumentWindowRegistry.kt` 한 줄 원복). 모두 `origin/main` 푸시 완료.
  - **방식**: R6과 같음. 각 항목을 코드에서 먼저 확인하고, 고친 뒤 회귀 테스트를 붙임.
  - **R7-1 엔진·인쇄**:
    - ① 인쇄 (`DocumentPrintAdapter`)
      - `onWrite`의 PDF 복사를 전용 데몬 스레드(`LibrePrintSpool`)에서 실행하고, 콜백도 그 스레드에서 호출.
      - `onFinish`의 PDF 삭제도 같은 실행기에 넣은 뒤 종료.
      - 복사 본체는 `copyForPrint`(64KB 버퍼, 취소 확인).
    - ② 이벤트 유실 (`DefaultLokEngineGateway`)
      - 내부 버퍼(512, `DROP_OLDEST`)의 이벤트에 일련번호를 붙임.
      - 구독자가 번호가 빠진 것을 보면, 열린 세션마다 `DocumentSizeOrPartsChanged`와 `InvalidateTiles(ALL_PARTS)`(새 상수 `-1`)를 먼저 받음.
      - 결과: 무효화가 버려져도 오래된 타일이 남지 않고 전체를 다시 그림.
      - 타일 풀과 스케줄러는 음수 파트를 "모든 파트"로 처리.
  - **R7-2 데이터 안전**:
    - ③ 봉인 저장 (`SessionSealingStore.saveEngineCopyAndSeal`)
      - 암호가 걸린 세션은 엔진이 작업 파일 대신 같은 폴더의 `.seal_staging_*` 파일에 평문으로 저장함.
      - 그 파일을 봉인해 작업 파일로 바꾸고, 스테이징 파일은 `finally`에서 삭제.
      - 결과: 작업 파일은 한 번도 평문이 되지 않음.
      - 시작 정리(`WorkingSandboxCleaner`)는 복구 대상 폴더에 남은 스테이징 파일도 지움.
    - ④ 크래시 루프 격리 (`quarantineBrokenRecovery`)
      - 복구본이 열기 중 크래시(`STATE_OPENING`)하거나 열기에 실패한 경우가 대상.
      - 미저장 편집이 있으면 삭제하지 않고 `conflicts/`에 충돌 사본 이름으로 복사한 뒤 원본에서 새로 엶.
      - `AcquiredDocumentSession.quarantinedRecoveryCopy`에 위치를 담고, 에디터가 스낵바로 알림(`editor_recovery_quarantined_notice`).
    - ⑥ URI 권한
      - 홈의 최근 항목 삭제(`RecentDocumentsStore.remove`)는 그 원본에 닫히지 않은 저널(열린 세션·복구본)이 있으면 권한을 해제하지 않음.
      - 세션이 깨끗이 닫힐 때(`flushAndCloseSession`) 최근 목록에 없고 복구본도 없으면 그때 해제.
      - 호출처가 없던 `WorkingCopyCoordinator.removeRecent`는 삭제.
  - **R7-3 Base·ODB·보안**:
    - ⑤ Base Studio
      - 원인: 재생성 후 화면의 `LaunchedEffect`가 같은 URI로 `Load`를 다시 보내 편집 중인 상태를 원본으로 덮었음.
      - 수정: 같은 URI면 무시함. 실패 상태일 때만 다시 읽음.
    - ⑦ ODB 메모리 (`OdbDatabaseRepository`)
      - 열기: 이름 목록과 필요한 항목(`content.xml`·표 JSON·폼/보고서 `content.xml`)만 읽음.
      - 저장: 원본 `ZipFile`에서 쓰는 항목만 메모리에 읽음. 나머지(내장 DB 포함)는 스트림으로 복사(STORED는 크기와 CRC 유지, 전체 상한 2 GiB).
      - 결과: 64 MiB가 넘는 내장 DB도 열고 저장할 수 있음.
    - ⑧ PBKDF2
      - 항목당 반복 상한(2,000,000)은 이미 있었음. 하지만 항목마다 다른 솔트를 주면 비용이 항목 수만큼 곱해졌음.
      - 이제 아카이브 하나의 키 유도 반복 합계를 `MAX_TOTAL_PBKDF2_ITERATIONS`(2,000,000)로 제한(`ZipLimitExceededException`).
      - 이 앱이 만드는 아카이브는 키가 하나라 영향 없음.
    - ⑨ ODB SQL
      - SELECT·INSERT·UPDATE·DELETE 정규식을 문자열 리터럴 안쪽을 가린 사본(`maskQuotedText`, `''` 이스케이프 처리)에 맞춤.
      - 각 그룹은 원문에서 범위로 꺼냄.
      - 결과: `'... WHERE ...'`, `'... ORDER BY ...'`, `'a) VALUES (b'`가 절을 나누지 않음.
  - **테스트 추가·보강**:
    - 새 스위트 `PrintSpoolCopyTest`.
    - `DefaultLokEngineGatewayTest`: 뒤처진 수집기가 전체 무효화를 받는지.
    - `WorkingCopyCoordinatorTest`
      - 봉인 저장이 작업 파일에 평문을 쓰지 않음.
      - 정리가 스테이징 파일을 지움.
      - 격리 시 충돌 사본을 보존함.
      - 열린 문서는 최근에서 삭제해도 권한이 남고, 닫으면 해제되며, 최근에 남은 문서는 해제되지 않음.
    - `DocumentSecurityHardeningTest`: 항목별 솔트 증폭 거부.
    - `OdbSqlEngineTest`: 리터럴 속 절 키워드.
    - `OdbDatabaseRepositoryTest`: 80 MiB 내장 DB 열기·저장 후 크기, CRC, STORED 유지.
    - `BaseStudioViewModelTest`: 재생성 후 `Load`가 편집을 유지.
    - 테스트 가짜 게이트웨이 수정: 내보내기 필터 없이 `targetPath`로 저장하면 문서 본문을 그 경로에 씀(core/data `onSaveWorkingCopy`, 에디터 테스트는 작업 파일 복사).
  - **검증**
    - 명령: `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon`
    - 결과: **55개 스위트 · 393건 / 실패 0 / 오류 0 / 스킵 0** (R6 대비 +1 스위트 / +8건).
    - 네이티브(JNI) 변경 없음.
  - **API 변경**
    - `LokCallbackEvent.InvalidateTiles.ALL_PARTS`(-1): 이벤트를 받는 쪽은 음수 파트를 전체로 처리해야 함.
    - `AcquiredDocumentSession.quarantinedRecoveryCopy`, `EditorSideEffect.ShowRecoveryQuarantined`, `WorkingCopyCoordinator.SEAL_STAGING_PREFIX` 신규.
    - `WorkingCopyCoordinator.removeRecent` 삭제(최근 항목 삭제는 `RecentDocumentsStore.remove`).
  - **실기기 확인 필요**
    - 큰 문서 인쇄 시 ANR 없음.
    - 대량 편집(붙여넣기 등) 직후 화면 잔상 없음.
    - 암호 문서 저장 직후 앱 강제 종료 후 재실행 시 복구본이 암호를 요구하는지.
    - 복구본이 열리지 않는 경우 스낵바와 `conflicts/` 사본 생성.
    - 열린 문서를 홈 최근 목록에서 지운 뒤 저장 성공.
    - Base Studio 회전 후 편집 유지.
    - 큰 데스크톱 `.odb` 열기·저장.
  - **남은 항목**
    - 실기기 로그 먼저: R6에서 넘어온 엔진 항목(`ReadOnly=true` 로드 옵션, `setClientVisibleArea`/`setClientZoom`, Impress `.uno:MovePage`·레이어 인자, 도형/텍스트 핸들 드래그 좌표).
    - 이번 범위 밖: Base Studio는 프로세스 종료 시 미저장 편집을 보존하지 않음(문서 전체를 저장 상태에 넣기엔 큼; 필요하면 작업 사본 방식 검토).

- **[R6 완료] 2026-12-18 R5 미처리 점검 결과 정리 — 데이터 안전·에디터 세션·캔버스 입력 (Windows PC)**
  - **커밋**: R6-1 `4e23faf` · R6-2 `0e06db4` · R6-3 `2ae434b` (모두 `origin/main` 푸시 완료, 브랜치 없음). 각 묶음은 지적 사항을 코드에서 먼저 재현·확인한 뒤 수정하고 회귀 테스트를 붙임.
  - **R6-1 데이터 안전 — ✅ 완료 (2026-12-18, 전체 검증 50 스위트·375 테스트·실패 0)**:
    - WebDAV: 새 `WebDavEtagStore`(SharedPreferences `webdav_etags`, 키 `계정ID\u0001원격URL`)가 업로드 성공 시 ETag를 기억 → `WebDavSyncEngine.syncWithStoredBaseline`이 그 값을 `If-Match` 기준으로 사용. 기준이 없는데 원격 파일이 이미 있으면 덮어쓰지 않고 충돌 사본으로 올림. 워커는 `KEY_EXPECTED_ETAG` 입력 대신 저장소 사용.
    - 시작 크래시 방지: DataStore `ReplaceFileCorruptionHandler { UserPreferences() }` + `UserPreferencesStore.preferences`가 `IOException` 시 기본값 방출. `HomeViewModel`의 템플릿·글꼴 목록(init)·삭제·WebDAV 동기화 요청을 `launchReportingFailure`로 감싸 `ShowErrorMessage`로 전환.
    - `XmlText.parseDocument`: DOCTYPE 선언(UTF-16 BOM 포함)을 파서 이전에 거부 — Android 파서는 기능 스위치를 무시하고 내부 엔티티를 확장함.
    - `TemplateAndFontVault`: 가져오기를 숨김 임시 파일(`.import-*.tmp`)로 복사·검증 후 원자 이동 → 손상 파일이 같은 이름의 기존 파일을 지우거나 덮지 않음. `builtin_` 접두사는 `imported_`로 바꿔 내장 템플릿 위장·삭제 불가 문제 차단. 글꼴 가져오기도 `suspendRunCatching`.
    - 테스트 +5: Milestone6(ETag 기준 동기화·설정 읽기 실패 기본값·보관함 원자 가져오기), CommonUtilitiesR4(DOCTYPE), HomeViewModelTest(시작 시 보관함 실패).
  - **R6-2 에디터 세션 — ✅ 완료 (2026-12-18, 전체 검증 51 스위트·382 테스트·실패 0)**:
    - Save As/사본 편집 후 재생성: `DocumentActivity`가 지금 편집 중인 URI(`claimedUri`)를 `onSaveInstanceState`에 저장하고 재생성 시 그 URI를 엽니다(설정 변경·프로세스 종료 후에도 원본으로 되돌아가지 않음). `EditorSessionController.open`은 다른 문서를 열기 전에 아직 열린 세션을 `releaseSessionOnTeardown`으로 닫아 엔진 세션 누수를 막습니다.
    - 세션 교체 시 `stateForOpening`: 이전 문서의 세션·댓글·시트/슬라이드 상태·선택·검색·열린 시트/대화상자·충돌이 넘어가지 않음(글꼴 목록·매크로 정책·줌만 유지). 로딩 중에는 `session = null`이라 이전 세션으로 저장 등이 실행되지 않음.
    - 댓글: 새 `CommentCommandSet.forFamily` — Writer `ReplyComment/ResolveComment/DeleteComment`, Calc `DeleteNote`(답글·해결 없음), Impress/Draw `ReplyToAnnotation/DeleteAnnotation`(해결 없음). `SharedCommentsDeck`은 지원하지 않는 버튼을 숨기고 이미 해결된 댓글엔 해결 버튼을 숨김.
    - 슬라이드 다중 선택: `ImpressDrawState.selectedSlideHashes`(엔진 페이지 ID) + `selectedSlideIndices(parts)` — 실행 취소·이동·삭제 후에도 다른 슬라이드에 일괄 작업이 적용되지 않음.
    - 수식줄: 첫 입력 시 `FormulaEditTarget(시트, 주소)` 고정 → 커서가 다른 셀로 옮겨진 뒤 Enter 시 `selectPart`/`.uno:GoToCell`로 돌아가 `.uno:EnterString`.
    - 썸네일: `InvalidateTiles` 파트를 모아 800ms 후 `thumbnailRevisions[hash]`를 올림(Impress/Draw만) → 슬라이드 정렬기 카드가 이전 이미지를 유지한 채 다시 렌더.
    - 테스트 +7: EditorSessionModelR6Test 2개, EditorViewModelTest 5개(수식 대상 셀·패밀리별 댓글 명령·썸네일 갱신·세션 교체 초기화·이전 세션 해제 — 마지막은 수정 제거 시 실패 확인).
    - 실기기 확인 필요: Calc `.uno:DeleteNote`·Impress `.uno:ReplyToAnnotation`/`.uno:DeleteAnnotation` 실제 동작, 썸네일 갱신 시 깜빡임 여부.
  - **R6-3 캔버스 입력 — ✅ 완료 (2026-12-18, 전체 검증 54 스위트·385 테스트·실패 0, NDK 빌드 성공) → R6 전체 완료**:
    - 우클릭: Compose Main 패스는 안쪽 감지기가 먼저 받아 우클릭 핸들러의 소비보다 앞섬 → 탭·롱프레스·팬 감지기가 `currentEvent.buttons.isSecondaryPressed`면 건너뜀(컨텍스트 메뉴가 탭에 바로 닫히던 문제).
    - 메모리 트림: `TileMemoryTrimPolicy.shouldRefillAfterTrim` — 창이 보이고 앱이 실행 중(`< TRIM_MEMORY_UI_HIDDEN`)일 때만 즉시 재렌더. 숨은 창·백그라운드는 `onWindowVisible`에서 복구.
    - IME: 새 `SessionInputTarget`이 입력 컨트롤러를 생성 시점 세션에 고정 → 문서 전환 후 이전 뷰에서 끝난 조합 글자가 새 문서에 들어가거나 새 문서를 수정됨으로 표시하지 않음.
    - 핀치: 새 `PinchZoomAccumulator`가 정수 `zoomMilli`에 반영되지 못한 배율을 다음 프레임으로 넘김(느린 핀치가 확대되지 않던 문제), 최소·최대 배율에서는 누적하지 않음.
    - 타일 재시도: `applyViewportTransform`이 팬 프레임마다 `failedAttempts`를 지우던 것 제거(계속 실패하는 타일을 매 프레임 재요청).
    - 데드 코드: HardwareBuffer 타일 경로 전부(게이트웨이 `renderTileToHardwareBuffer`, 런타임 전략·브리지 `paintTileToHardwareBuffer`, JNI `nativePaintTileToHardwareBuffer`/`nativeBlitBitmapToHardwareBuffer`/`ScopedHardwareBuffer`, 캐시 `put(HardwareBuffer)`·버퍼 할당, `TileRenderingStrategy`), `LibreInputHostView.startCrossWindowTextDrag`+드래그 그림자, `TileRenderScheduler.updateSession`. 타일은 Bitmap 경로 하나(`HardwareBufferTileCache`는 이름만 유지).
    - 테스트: +4(SessionInputTarget, PinchZoomAccumulator 2, 트림 재렌더 판정), TileRenderScheduler 재시도 테스트에 팬 프레임 단계 추가, `TileRenderingStrategy` 테스트 1건 삭제.
    - 미착수(실기기 확인 필요): 도형/텍스트 핸들 드래그 좌표 보정(Calc만 앵커 보정), 아래 기기 우선 항목.
  - **검증(최종)**: `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **54개 스위트 · 385건 / 실패 0 / 오류 0 / 스킵 0** (`39d710c` 대비 +4 스위트 / +15건). `:core:lok-engine:externalNativeBuildDebug`(arm64-v8a·x86_64) 성공(HardwareBuffer JNI 제거 후). **`main`은 미완성 코드 없음.**
  - **API·구조 변경 요약(다음 작업자가 알아야 할 것)**:
    - `LokEngineGateway.renderTileToHardwareBuffer`, `NativeLokBackend.paintTileToHardwareBuffer`, `LokRuntimeStrategy.paintTileToHardwareBuffer`, JNI `nativePaintTileToHardwareBuffer`/`nativeBlitBitmapToHardwareBuffer` **삭제** — 새 게이트웨이 가짜 객체는 이 메서드를 구현하지 않음. 타일은 `renderTileToBitmap`만.
    - `ImpressDrawState.selectedSlideIndices` 필드 → `selectedSlideHashes` + `selectedSlideIndices(parts)` 함수. `ImpressDrawState.thumbnailRevisions`, `CalcSpreadsheetState.formulaEditTarget`, `CommentCommandSet`, `FormulaEditTarget` 신규(core:model).
    - `SharedCommentsDeck(commands = CommentCommandSet.forFamily(...))` 필수 인자, `ImpressSlideSorterPanel`/캐러셀에 `thumbnailRevisions` 선택 인자.
    - WebDAV 동기화 워커 입력 `KEY_EXPECTED_ETAG` 삭제 — ETag 기준은 `WebDavEtagStore`(Hilt 바인딩)가 보관. 업데이트 직후 첫 동기화는 기준이 없어 원격에 같은 파일이 있으면 **충돌 사본**으로 올라감(의도된 동작).
    - `EditorSessionController.stateForOpening`이 문서를 열 때마다 UI 상태를 초기화 — 새 문서 범위 상태를 `EditorUiState`에 추가할 때 앱/창 범위면 여기서 유지 목록에 넣을 것.
  - **실기기 확인 필요(JVM 테스트로 확인 불가)**:
    - 데이터: 다른 기기에서 원격 파일을 바꾼 뒤 이 기기 동기화 시 충돌 사본 생성, 설정 파일 손상 시 기본값으로 시작.
    - 에디터: Save As 후 화면 회전·언어 변경·다크 모드 전환(재생성) 시 저장한 파일 유지, Calc 메모 삭제(`.uno:DeleteNote`)·Impress 주석 답글/삭제(`.uno:ReplyToAnnotation`/`.uno:DeleteAnnotation`) 동작, 수식 입력 중 다른 셀 탭 후 Enter, 슬라이드 편집 후 정렬기 썸네일 갱신·깜빡임.
    - 캔버스: 마우스 우클릭 메뉴 유지, 느린 핀치 확대, 한글 조합 중 다른 이름으로 저장 후 새 문서에 글자 미입력, 홈으로 나갔다 돌아왔을 때 타일 복구.
  - **남은 항목(우선순위순, R5 점검 결과 중 R6에서 처리하지 않은 것)**:
    - 코드로 확정 가능: ① 인쇄 PDF 복사가 메인 스레드 ② 이벤트 버퍼 `DROP_OLDEST`(512) 오버플로 시 무효화 유실 → 전체 무효화 승격 ③ 암호 봉인 세션의 평문 저장~재봉인 사이 종료 시 보호 소실 ④ 크래시 루프 격리가 1회 만에 복구본 삭제 ⑤ Base Studio 재생성 시 미저장 편집 유실 ⑥ 최근 항목 삭제 시 열린 문서 URI 권한 해제 ⑦ ODB 전체 아카이브 힙 적재 ⑧ PBKDF2 반복 횟수 상한 없음(DoS) ⑨ ODB SQL 문자열 안의 `WHERE` 분리 오류.
    - 실기기 로그 먼저: 엔진 `ReadOnly=true` 로드 옵션(CSV 필터 옵션 오용 가능성)·`setClientVisibleArea`/`setClientZoom` 미호출(Calc 스크롤 한계·비 100% 배율 커서 어긋남), Impress `.uno:MovePage`·레이어 명령 인자, 도형/텍스트 핸들 드래그 좌표(Calc만 앵커 보정).
  - **다음 작업 제안 — R7**: 위 "코드로 확정 가능" ①~⑨를 R6와 같은 방식(지적 재확인 → 수정 → 회귀 테스트 → 묶음 커밋)으로 처리하고, 실기기 확인 결과가 오면 엔진 항목에 착수.

- **[R5 완료] 2026-12-18 엔진 정밀 재분석 · 전체 오류 점검 — 다중 문서 뷰 전환·파트 목록 동기화·기존 댓글·타일 깜빡임·보안/충돌 수정 (Windows PC)**
  - **엔진(LOK) 수정**:
    1. **다중 문서 뷰 전환** (`lok_bridge_jni.cpp`, `lok_abi.h`): LOK의 "현재 뷰"는 프로세스 전역이라 키/마우스 입력, UNO 디스패치(데스크톱 활성 프레임), Calc 페인트, 대부분의 `getCommandValues`가 호출한 문서가 아니라 **마지막으로 활성화된 뷰**에 적용됨. `documentLaunchMode="intoExisting"`으로 문서마다 별도 작업(분할 화면 동시 표시 가능)이므로, 문서 B를 연 뒤 문서 A로 돌아가면 A의 입력·명령이 B에 들어가거나(같은 Calc끼리) 무시되던 결함. 로드 직후 문서 자신의 뷰 id(`getViewIds` 우선, 없으면 `getView`)를 기록하고, 모든 문서 호출(`withDoc`/`withDocVoid`·타일 페인트·JSDialog 이벤트) 직전에 `activateView`로 `setView`(이미 현재 뷰면 생략). `getViewIds` 슬롯 타입 지정(오프셋 불변, static_assert 유지).
    2. **타일 버퍼 형식 검사**: `AHardwareBuffer` 형식이 `R8G8B8A8`/`R8G8B8X8`가 아니면 거부(4바이트/픽셀 가정 버퍼 오버런 방지).
    3. **파트 목록 동기화** (`DefaultLokEngineGateway.kt`, `LokCommandDispatcher.submit`, `LokSessionRecord.partsRefreshQueued`): 기존에는 명시적 시트/슬라이드 명령 9종만 파트 목록을 재조회 → **실행 취소/다시 실행**(Writer 제외)과 엔진 자체 변경(슬라이드 붙여넣기·정렬기 드래그·시트 복사·Writer 페이지 증감)이 반영되지 않아 목록이 어긋남(없는 슬라이드 선택 등). Undo/Redo 후 재조회 + `DOCUMENT_SIZE_CHANGED` 콜백 시 엔진 스레드에 파트 수 점검을 비동기 예약(콜백 스레드는 엔진 스레드를 기다리면 안 됨, 연속 콜백은 1회로 병합, 수가 같으면 이름 조회 생략).
    4. **문서의 기존 댓글 표시**: `LOK_FEATURE_NO_TILED_ANNOTATIONS`에서는 이후 변경만 콜백으로 오므로, 열 때 `.uno:ViewAnnotations`로 기존 댓글을 1회 조회해 `CommentsUpdated` 방출(이전에는 댓글 패널이 비어 있었음). 댓글 부모 키 `parentId`(현행)·`parent`(구형) 모두 인식.
  - **캔버스**: **타이핑 시 줄 깜빡임 제거** (`HardwareBufferTileCache.BoundedTilePool`): 무효화가 캐시 타일을 즉시 삭제해 다시 렌더될 2~3프레임 동안 해당 줄이 자리표시자로 깜빡였음(Calc 전체 무효화 시 화면 전체). 삭제 대신 **stale 표시** — 새 타일이 올 때까지 기존 타일을 계속 그리고, `isFresh`가 아니면 스케줄러가 재요청.
  - **데이터/에디터 수정**:
    1. **서명 래핑 우회 차단** (`DocumentSecurityInspector`): `CanonicalizationMethod`가 없으면 원문에서 정규식으로 찾은 아무 `SignedInfo`(예: 주석 속 원본)로 서명을 검증하던 폴백 제거 — 다이제스트를 검사한 바로 그 DOM 요소의 정규화 바이트만 검증. 테스트 픽스처를 표준(정규화 서명)으로 바꾸고 래핑 공격 회귀 테스트 추가.
    2. **외부 표시 이름 경로 이탈 차단** (`OfficeFormats.safeLeafName`, `DocumentOriginConnector`, `WebDavSyncEngine.buildConflictCopyName`): 다른 앱 provider의 `DISPLAY_NAME`(`../../files/custom_fonts/x.ttf` 등)이 충돌 사본 경로로 그대로 쓰여 앱 샌드박스 내 임의 위치에 쓸 수 있던 문제 — 마지막 경로 조각만, 제어 문자·`.`/`..` 제거.
    3. **Back 종료 시 충돌 검사** (`WorkingCopyCoordinator.flushAndCloseSession(baselineOriginModifiedMillis)`, `OriginChangedExternallyException`, `EditorPersistence.closeDocumentFromBack`): 저장 버튼과 달리 Back 종료의 원본 쓰기는 외부 변경 확인 없이 덮어썼음 → 이제 같은 검사. 외부 변경 시 원본 보존·로컬 편집은 충돌 사본·세션 유지·충돌 비교 화면, 두 번째 Back은 원본을 쓰지 않고 복구 가능 상태로 종료.
  - **검증**: `DefaultLokEngineGatewayTest` +2(Undo·크기 변경 파트 재조회/중복 억제, 기존 댓글 방출), `PerformanceAndStressTest` +1(stale 유지·교체·파트 한정), `CommonUtilitiesR4Test` +1(`safeLeafName`), `WorkingCopyCoordinatorTest` +1(Back 충돌 시 원본 보존·세션 유지 / 무변경 시 쓰기·종료), `DocumentSecurityHardeningTest` 래핑 공격 검증 추가. `:core:lok-engine:externalNativeBuildDebug`(arm64-v8a·x86_64) 성공. `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **50개 스위트 · 370건 / 실패 0 / 오류 0 / 스킵 0** (`36f1ff4` 대비 +5건). **`main`은 미완성 코드 없음.**
  - **실기기 확인 필요**: 두 문서를 각각 열고 오가며(분할 화면 포함) 입력·서식·Calc 셀 이동이 각자 문서에만 적용되는지, 슬라이드 삽입 후 실행 취소 시 슬라이드 목록 갱신, 슬라이드 붙여넣기 후 목록, 댓글 있는 문서의 댓글 패널, Writer 타이핑 시 깜빡임 소멸.
  - **미처리 점검 결과(우선순위순, 근거 확인 후 착수)**:
    - 엔진: ① 읽기 전용 열기의 `documentLoadWithOptions("ReadOnly=true")` — 26.2.7.3이 이 옵션을 소비하지 않으면 CSV/TXT 가져오기 필터 옵션으로 넘어갈 수 있음(실기기 CSV 읽기 전용 열기로 확인). ② `setClientVisibleArea`/`setClientZoom` 미호출 — Calc 빈 시트의 스크롤 한계(사용 영역+약 50행/20열)와 비 100% 배율 셀 커서 어긋남 여부 실기기 확인. ③ 이벤트 버퍼 `DROP_OLDEST`(512)에서 무효화 유실 시 오래된 타일 잔존 — 오버플로 시 전체 무효화 승격 검토.
    - 에디터: Save As/사본 편집 후 Activity 재생성 시 원본 재오픈·새 세션 누수(`EditorRoute` `LaunchedEffect(documentUri)`), 세션 교체 중 닫힌 세션이 `uiState.session`에 남음, Calc/Impress 댓글 답글·해결·삭제가 Writer 전용 UNO로 전송, 슬라이드 다중 선택이 인덱스 기반(구조 변경 시 다른 슬라이드 삭제 위험), 수식줄 커밋 대상 셀 미고정, 썸네일이 내용 편집 후 갱신 안 됨(`getPartHash`는 페이지 id), `.uno:MovePage`·레이어 명령 인자 형상 의심(실기기 확인), 인쇄 PDF 복사가 메인 스레드.
    - 캔버스: 마우스 우클릭이 탭으로도 처리돼 컨텍스트 메뉴가 바로 닫힘, 메모리 트림 직후 백그라운드에서 타일 재렌더, 도형/텍스트 핸들 드래그가 손가락 위치를 그대로 전송(Calc만 앵커 보정), 세션 전환 시 조합 중 한글이 새 세션으로 커밋, 느린 핀치 배율 반올림 손실, 팬/플링 중 재시도 한도 매 프레임 초기화, 데드 코드(HardwareBuffer 경로·`startCrossWindowTextDrag`·`updateSession`).
    - 데이터: WebDAV `KEY_EXPECTED_ETAG` 미전달로 충돌 검사 무력(원격 덮어씀), 암호 봉인 세션의 평문 저장~재봉인 사이 종료 시 보호 소실, 크래시 루프 격리가 1회 만에 복구본 삭제, Base Studio 재생성 시 미저장 편집 유실, ODB 전체 아카이브 힙 적재, 템플릿·글꼴 가져오기 비원자적 덮어쓰기, Home 초기화 예외로 시작 크래시 가능(DataStore 손상 핸들러 없음), 최근 항목 삭제 시 열린 문서 URI 권한 해제, Android `XmlText` XXE 기능 설정 무시(DTD 거부 필요), PBKDF2 반복 증폭 DoS, ODB SQL 문자열 내 `WHERE` 분리.
  - **다음 작업 — R6**: 위 **R6 완료** 항목에서 처리(R6-1 데이터 안전·R6-2 에디터 세션·R6-3 캔버스 입력). 아래 미처리 목록 중 R6에서 고친 것은 R6 섹션의 "남은 항목"에서 제외됨.

- **[T4 완료 · T1~T4 전체 완료] 2026-12-18 성능 최적화 — 팬 관성 플링·핀치 줌 타일 요청 보류·에셋 사전 전개·파트 이미지 우선순위 (Windows PC)**
  - **T4 완료 항목**:
    1. **팬 관성 플링** (`core/document-canvas/ViewportFling.kt` 신규, `DocumentTiledSurface.kt`): 한 손가락 팬을 움직이며 떼면 `VelocityTracker`로 속도를 구해 플랫폼 스플라인 감속(`splineBasedDecay` + `AnimationState.animateDecay`)으로 계속 미끄러짐. 최소 50dp/s, 최대 `viewConfiguration.maximumFlingVelocity`(방향 유지 감속 상한), 두 손가락·줌 제스처·롱프레스 드래그는 플링 없음, 양축 모두 문서 끝에 닿으면 즉시 정지. 최외곽 `PointerEventPass.Initial` 감지기가 새 터치 시 플링을 멈추고, **플링을 멈춘 터치는 탭(커서 이동)으로 처리하지 않음**(`ViewportFlingState`).
    2. **핀치 줌 타일 요청 보류** (`TileRenderScheduler.beginZoomGesture`/`endZoomGesture`): 핀치 중에는 매 프레임 바뀌는 줌마다 정확 배율 타일을 요청·취소하던 엔진 낭비를 없애고, 캔버스는 기존 캐시 타일을 확대·축소해 표시(3패스 합성의 2패스 폴백). 손가락을 **150ms 멈추면**(`DEFAULT_ZOOM_SETTLE_DELAY_MS`) 또는 **떼면** 최종 배율로 취소·요청 1회만 실행. 제스처가 중간에 취소돼도 `finally`에서 보류 해제.
    3. **엔진 에셋 사전 전개** (`LokRuntimeAssetUnpacker.kt`, `LokRuntimeWarmup.kt` 신규, `LibreApplication.kt`): 앱 시작 시 IO 스레드에서 `assets/unpack`(UNO `.rdb`·글꼴·`fonts.conf`) 전개 → 첫 문서 열기 지연 감소. `synchronized` 단일 비행 락 + 프로세스 내 완료 기록으로 `ACTION_VIEW`·`NativeLokBridge.initialize`와 동시 진입해도 1회만 전개, 모든 파일을 임시 파일에 쓰고 `fsync` 후 rename하는 원자 교체(`writeAtomically`), 재전개 시작 전 스탬프 삭제(중간 종료 시 다음 실행에서 재전개).
    4. **파트 이미지 렌더 우선순위** (`PartImageRenderer.kt`, `LokCommandDispatcher.kt`, `TileKey.WHOLE_PART_ZOOM_MILLI`): 슬라이드쇼·썸네일용 전체 파트 이미지(`zoomMilli = 0`)는 캔버스 뷰포트 취소(다른 배율·화면 밖) 대상에서 면제 — 스크롤 중 썸네일·슬라이드쇼 이미지가 취소돼 빈 칸으로 남던 문제 해소. 슬라이드쇼 무대는 `P1_UI_COMMAND`, 썸네일(슬라이드 정렬기·탐색)은 `P2_BACKGROUND`로 분리(`EditorScreen.renderSlideImage` 신설).
    5. **검증**: `ViewportFlingTest`(+1 스위트, 2건 — 속도 판정·상한, 플링 정지 터치의 탭 제외), `TileRenderSchedulerTest` +1건(핀치 중 요청·취소 0회 → 정지 시 1회 → 해제 시 즉시 1회), `LokRuntimeAssetUnpackerTest` +2건(6스레드 동시 호출 시 1회 전개·임시 파일 잔존 없음, 쓰기 실패 시 기존 파일 보존), `LokCommandDispatcherTest` 전체 파트 이미지 취소 면제 검증 추가. `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **50개 스위트 · 365건 / 실패 0 / 오류 0 / 스킵 0** (`24e9939` 대비 +1 스위트 / +5건). **`main`은 미완성 코드 없음.**
    6. **실기기 확인 필요(터치·애니메이션·엔진 타이밍이라 JVM 테스트 불가)**: 플링 감속감·끝 정지, 플링 중 터치 시 커서가 움직이지 않는지, 핀치 중 확대 화질(캐시 타일 확대)과 멈춤/떼기 후 선명한 타일 갱신 속도, 앱 첫 실행 직후 문서 열기 시간 단축, 슬라이드 정렬기 스크롤 중 썸네일 표시·슬라이드쇼 전환 지연.
  - **다음 작업**: T1~T4 계획 전체 완료. 실기기 검증 결과에 따른 후속 수정(사용자 요청 시).

- **[T3 완료] 2026-12-18 미번들 `.ui` 대화상자 명령 전량 제거·네이티브 대화상자·OOXML·SAF 상태 보존 — 묶음 T3 완료 (Windows PC)**
  - **원인 확정**: 프리빌트 캐시 `~/.libre-lok-prebuilt/26.2.7.3/assets/share/config/soffice.cfg`의 `.ui`는 9개뿐(`simpress` 2, `swriter` 4, `svt` 3). 글꼴·단락·페이지·표 속성·정렬·필터·조건부 서식·유효성·차트·전환·애니메이션·서명·매크로 등 데스크톱 대화상자와 사이드바 덱은 어떤 경로로도 열리지 않음 → 메뉴/덱 버튼이 무반응이던 원인.
  - **T3 완료 항목**:
    1. **정책 단일화 (`ARCHITECTURE.md` §3.3 ADR-05 신설, `core/model/UnoDialogPolicy.kt` 신규)**: `ALWAYS_DIALOG`(인자 무관 대화상자 42종) / `DIALOG_WITHOUT_ARGS`(인자 없을 때만 대화상자 — `InsertTable`·`InsertSymbol`·`InsertBookmark`·`Insert`·`Name`·`Protect`·`AssignLayout` 등 18종). 3중 방어 — ① UI 진입점 제거/대체 ② `EditorViewModel.executeUno`가 엔진에 보내지 않고 `ShowError(editor_error_dialog_unavailable)` 안내 ③ `DefaultLokEngineGateway.postUnoCommand` 최종 무음 차단.
    2. **네이티브 Compose 대화상자 (`feature/suite-editors/NativeInsertDialogs.kt` 신규)**: 표 삽입(`.uno:InsertTable{Columns≤63,Rows≤500}`), 하이퍼링크(`.uno:SetHyperlink{Hyperlink.Text,Hyperlink.URL}` — `javascript:`/`vbscript:`/`data:` 차단, `https://`·`mailto:` 자동 보정), 특수 문자(7개 그룹, 서로게이트 쌍 안전 분리, `.uno:InsertSymbol{Symbols}`), 책갈피(`.uno:InsertBookmark{Bookmark}`, 금지 문자 검사). `EditorSheetsAndDialogs`에서 호스팅, 읽기 전용이면 미표시.
    3. **진입점 정리**: `LibreMenuCatalog`(대화상자 항목 제거, 빈 섹션 자동 제외 — Math는 서식 메뉴 없음, 하이퍼링크·특수 문자·책갈피·표 삽입 → 네이티브 대화상자, Impress 슬라이드 번호 → `.uno:InsertPageField`, 레이아웃 6종 → `AssignLayout{WhatLayout}`, Calc 시트 보호 → `ToggleCalcSheetProtection` 인텐트), `WriterInspectorDecks`(목차·단어 수·편지 병합·단락/페이지/표 속성·셀 분할 제거, 표 삽입은 네이티브), `InPlaceOleContextualBar`(차트 유형/범위/영역·표 분할/속성 제거), `CalcDataAndStylesDecks`·`CalcToolbarStrip`(사용자 정렬·표준 필터·피벗·조건부/유효성·차트 대화상자 제거), `ImpressDrawDeckPanels`(변형·전환·애니메이션 제거, 레이아웃 칩 추가), `StarMathEditorPanel`(글꼴/크기/간격/정렬 대화상자 제거), `SharedInspectorDecks`(스타일 관리자 제거), `CalcFunctionWizardSheet`(엔진 함수 마법사 버튼 제거), `DigitalSignatureSheet`(엔진 서명 대화상자 제거, ODF가 아니면 '다른 이름으로 저장' 안내). `DrawShapeToolbarStrip`은 대화상자 명령 없음 확인. Ctrl+K·컨텍스트 메뉴 하이퍼링크 → 네이티브 대화상자(`LokKeyMapping.isShellOrchestratedOnly`에 `HYPERLINK_DIALOG` 추가). `READ_ONLY_ALLOWED`/`NON_MUTATING` 집합에서 대화상자 항목 제거(인자 있는 `InsertSymbol` 등이 수정으로 집계되도록).
    4. **`OoxmlPackageBuilder.kt` ECMA-376 보완**: PPTX 테마 `fillStyleLst`·`lnStyleLst`·`effectStyleLst`·`bgFillStyleLst` 각 3개, 슬라이드 마스터 `<p:txStyles>`(제목/본문 3수준/기타, 스키마 순서 준수), XLSX `<cellStyles>`(Normal) + `<dxfs>`·`<tableStyles>`.
    5. **SAF 대기 상태 보존**: `HomeScreen.pendingSafCreate`(요청 클래스 `Serializable`) 및 `EditorRoute.pendingExportFormat`/`pendingSaveAsFormat`/`pendingEditableCopyFormat` → `rememberSaveable`(SAF 피커 중 Activity 재생성 시 결과 유실 방지).
    6. **검증**: 신규 `UnoDialogPolicyTest`(3), `NativeInsertCommandsTest`(6), `OoxmlPackageBuilderTest`(3 — 전 엔트리 XML 정형성·스타일 목록 개수·요소 순서), `LibreMenuCatalogTest.noMenuItemSendsADialogTheBundledEngineCannotBuild`(전 패밀리 메뉴 정책 검사), `DefaultLokEngineGatewayTest` 차단 테스트, `EditorViewModelTest`(대화상자 → ShowError·미전송, 인자 있는 `InsertSymbol`/`AssignLayout` 전송) 갱신. `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **49개 스위트 · 360건 / 실패 0 / 오류 0 / 스킵 0** (`bf752af` 대비 +3 스위트 / +14건). **`main`은 미완성 코드 없음.**
    7. **실기기 확인 필요(LOK 런타임 동작이라 JVM 테스트 불가)**: `.uno:SetHyperlink` 인자명(`Hyperlink.Text`/`Hyperlink.URL`) 적용 여부, `.uno:InsertBookmark{Bookmark}` 직접 삽입, Impress `AssignLayout` id(0/1/3/19/32/20) 매핑, Impress `.uno:InsertPageField` 슬라이드 번호, `.uno:InsertObjectChart`(유지)가 차트 마법사 없이 삽입되는지, 정책 차단 시 스낵바 안내 표시. 실패 항목이 있으면 `NativeInsertCommands` 인자만 조정하면 됨.
    8. *(정리 여지)* 진입점 제거로 쓰이지 않게 된 문자열 리소스 일부가 남아 있음(빌드·동작 무관, 필요 시 lint `UnusedResources`로 일괄 정리).
  - **다음 작업**: T3 완료(위 항목) → T4 완료.

- **[T2 완료] 2026-12-18 태블릿 헤더·메뉴·크롬 UX 재정비 — 묶음 T2 완료 (Windows PC)**
  - **T2 완료 항목**:
    1. **`LibreMenuBar` → `Scaffold.topBar` 승격 + 슬림화** (`EditorScreen.kt`, `LibreMenuChrome.kt`, `EditorAdaptiveWorkspace.kt`): 메뉴바를 본문 `Column`에서 빼서 `EditorTopBar` 바로 아래(`topBar` 슬롯 `Column`)로 옮겨 캔버스와 물리적으로 분리. 높이 `38dp`(`LibreMenuBarHeight`) 고정, 메뉴 제목은 `TextButton`(최소 40/48dp) 대신 30dp 알약형 `clickable`(`Role.Button`, 열린 메뉴 강조)로 교체, 오른쪽 끝에 **도구 모음 접기/펼치기** 토글 추가. `EditorAdaptiveWorkspace`의 `onMenuAction` 파라미터 제거.
    2. **키보드·단신 창 적응형 축소** (`EditorLayout.kt`, `EditorScreen.kt`, `EditorBottomChrome.kt`, `EditorTopBar.kt`): `BoxWithConstraints`로 창 높이에서 시스템 바·IME를 뺀 가용 높이가 `560dp`(`CONDENSED_CHROME_MAX_HEIGHT`) 미만이면 condensed — 상단바 `64dp → 48dp`(`TopAppBar(expandedHeight)`), 태블릿 리본(Calc 툴바·Writer 서식 바·Draw 도형 줄) 자동 숨김(수식줄은 유지, 차트 편집 바는 항상 표시), 폰 Calc는 키보드 위 `CalcToolbarStrip` 숨김(수식줄 유지). 리본 표시 규칙은 순수 함수 `EditorLayout.isRibbonVisible`(평상시 사용자 토글, condensed 중에는 일시 펼침 — condensed 상태가 바뀌면 초기화, `rememberSaveable`).
    3. **Calc 수식줄 밀도 개선** (`CalcFormulaBar.kt`): 수식·이름 상자 `OutlinedTextField`(56dp)를 `BasicTextField` + `OutlinedTextFieldDefaults.DecorationBox`/`Container` 기반 40dp 필드(`DenseOutlinedDecoration`)로 교체, 태블릿(`!isCompact`)에서만 `LocalMinimumInteractiveComponentSize = 40dp`(폰은 48dp 유지). 태블릿 Calc 4단 합계 약 `64+48+56+64 = 232dp → 64+38+56+48 = 206dp`(condensed 시 `48+38+48 = 134dp`).
    4. **`EditorTopBar` 액션 균형** (`EditorTopBar.kt`, `EditorLayout.topBarActions`): Compact = 메뉴 시트·**찾기(복구)**·저장(읽기 전용이면 다른 이름으로 저장)·인스펙터 4개, Medium = 찾기·저장·인스펙터·더보기 4개(다른 이름으로 저장·확대/축소는 메뉴바/더보기로), Expanded = 기존 전체. 제목/더보기 메뉴를 `EditorTopBarTitle`·`EditorOverflowMenu`로 분리.
    5. **홈 화면** (`HomeScreen.kt`): `LargeTopAppBar` 제목을 한 줄(`maxLines = 1`)로 바꾸고 부제목은 그리드 첫 줄로 이동(2줄 잘림 해소), `exitUntilCollapsedScrollBehavior` + `nestedScroll` 스크롤 연동, `LazyVerticalGrid` 하단 FAB 여백 `88dp`, 태블릿 최대 콘텐츠 폭 `1200dp` 중앙 정렬(좌우 패딩 방식이라 전체 폭 스크롤 유지).
    6. **검증**: `EditorLayoutTest` +4건(폰 4아이콘·찾기 포함/읽기 전용 대체, Medium/Expanded 액션 구성, condensed 경계, 리본 표시 규칙). `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **46개 스위트 · 346건 / 실패 0 / 오류 0 / 스킵 0** (`a7ab3be` 대비 +4건). **`main`은 미완성 코드 없음.**
    7. **실기기 확인 필요(Compose 레이아웃이라 JVM 테스트 불가)**: 태블릿에서 메뉴바가 상단바 바로 아래 고정 표시되는지, 메뉴 드롭다운 위치, 키보드 개폐 시 리본 접힘/펼침·상단바 높이 전환이 자연스러운지, 40dp 수식줄 입력·커서 표시, 홈 큰 제목 접힘 동작.
  - **다음 작업**: T3 완료(위 항목) → T4.

- **[T1 완료] 2026-12-15 문서 편집 화면 깨짐·헤더 메뉴 실종 근본 수정 — 묶음 T1 완료 (Windows PC)**
  - **원인 재검증 확정**: 사용자 실기기 확인(홈 화면 정상, 문서 편집 화면에서 화면 깨짐·상단 헤더 메뉴 `LibreMenuBar` 실종)과 `ui-android-1.8.1` 바이트코드 대조 결과, `EditorTopBar`는 `Scaffold.topBar`에 있어 캔버스 이후 그려져 유지된 반면 본문 `Column` 상단의 `LibreMenuBar`·서식 바·수식줄은 캔버스보다 먼저 그려졌고, `AndroidViewHolder`(`setForceUseOldLayers(true)` + `graphicsLayer(clip = false)`)와 `AndroidViewsHandler`(`setClipChildren(false)`) 위에서 `LibreTiledSurfaceView.onDraw`가 무제한 `canvas.drawColor(...)`를 실행하며 모든 오버레이(`DocumentTiledSurface`·`SelectionOverlayCanvas`·`CalcHeadersOverlay`·`CommentPinsOverlay`·`EditorAdaptiveWorkspace`)에 `Modifier.clipToBounds()`가 누락돼 캔버스가 상단 크롬을 덮어쓰던 구조 결함을 확정.
  - **T1 완료 항목**:
    1. **`ARCHITECTURE.md` ADR-04 2차 개정 (안 A 확정)**: 2.2·3.1·3.2·4.1·5.3절을 순수 Jetpack Compose Draw-Phase `Canvas`(`Modifier.clipToBounds()`, 60/120fps 팬·줌 리컴포지션 0회) 타일 컴포지터 + 무드로잉(`setWillNotDraw(true)`) `LibreInputHostView` 구조로 개정.
    2. **순수 Compose Draw-Phase 타일 컴포지터 & 무드로잉 입력 호스트 (`core/document-canvas`)**:
       - `HardwareBufferTileCache.kt`: `CachedTile`에 O(1) 무복사 `ImageBitmap` (`bitmap?.asImageBitmap()`) 캐싱, 코루틴 취소 시 C++ `AndroidBitmap_lockPixels` Use-After-Recycle 경합을 유발하던 수동 `bitmap.recycle()` 제거(ART `NativeAllocationRegistry` 결정적 회수).
       - `TileRenderScheduler.kt` (신규): `isDocumentConfigured` 게이팅(초기 `A4_PAGE` 이중 타일 파동 차단), vsync 병합(`ChoreographerFrameScheduler`), 일시 실패 유한 백오프 재시도(`DEFAULT_MAX_TILE_RETRIES = 2`), 무효화 stale 판정, `onWindowVisible()`/`onCacheTrimmed()` 자동 복구.
       - `LibreInputHostView.kt` (신규): `setWillNotDraw(true)` 투명 Android `View`로 축소해 한글 IME(`LokInputConnection` + `CursorAnchorInfo`)·하드웨어 키·드래그 앤 드롭(`TextPillDragShadowBuilder`)·`Magnifier`·창 가시성 복귀만 전담. 기존 `LibreTiledSurfaceView.kt` 삭제.
       - `DocumentTiledSurface.kt`: 순수 Compose `DocumentTilesCanvas`(`Modifier.clipToBounds()`, 경계 내 `drawRect` 배경, 3패스 타일 합성 시 `scratchExactPlacements`/`scratchExactTiles` 재사용으로 프레임당 임시 컬렉션 할당 0, `viewportRevision`·`tileRevision`을 draw 단계에서만 구독) 및 `Modifier.onSizeChanged` 기반 뷰포트 크기 보고로 전환.
    3. **전 레이어 클리핑 격리 & 네이티브 `Bitmap` 경합 제거**:
       - `SelectionOverlayCanvas.kt`, `CalcHeadersOverlay.kt`, `CommentPinsOverlay.kt`, `EditorAdaptiveWorkspace.kt`, `EditorScreen.kt`에 `Modifier.clipToBounds()` 적용.
       - `PartImageRenderer.kt`: 수동 `software.recycle()` 제거.
    4. **DayNight 테마 · 동적 `SystemBarStyle` · `MainActivity` 설정 변경 동기화 (`app`)**:
       - `res/values/{colors,themes}.xml`·`res/values-night/{colors,themes}.xml` DayNight 창 배경/테마 분리.
       - `SystemBarThemeSync.kt` (신규) + `MainActivity.kt`·`DocumentActivity.kt`: `LibreTheme` 다크/라이트 상태와 `enableEdgeToEdge` 시스템 바 스타일 동적 동기화.
       - `AndroidManifest.xml`: `@style/Theme.LibreProject` 적용 및 `MainActivity` `configChanges`에 `uiMode|density|fontScale|fontWeightAdjustment|layoutDirection` 추가.
    5. **회귀 테스트 및 검증 결과**:
       - `TileRenderSchedulerTest.kt` (+1 스위트, +5건): 초기 `A4_PAGE` 이중 파동 차단, 일시 실패 유한 백오프 재시도 및 창 복귀 시 예산 초기화, 재시도 복구 리드로우, 렌더 중 무효화 stale 재요청, 프리페치 타일 화면 진입 시 즉시 리드로우.
       - `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **46개 스위트 · 342건 / 실패 0 / 오류 0 / 스킵 0** (`117954f` 대비 +1 스위트 / +5건). **`main`은 미완성 코드 없음.**
  - **다음 작업 인계 (T2 → T3 → T4, 단계별 사용자 확인 후 순차 진행)**:
    - ~~**T2 (태블릿 헤더·메뉴·크롬 UX 재정비)**~~ **✅ 2026-12-18 완료(위 T2 항목 참조)**:
      - `LibreMenuBar`를 `Scaffold.topBar`(`EditorTopBar` 직하단)으로 승격해 본문 캔버스와 물리적 격리 + 슬림화(`~38dp`).
      - 태블릿 Calc 4단 과밀(`TopAppBar`+`LibreMenuBar`+`CalcToolbarStrip`+`CalcFormulaBar`) 해소 및 키보드/단신 창 적응형 축소.
      - `EditorTopBar` Medium/Compact 액션 균형(`Compact` `Search` 복구, `Medium` 액션 8개 과밀 완화).
      - `HomeScreen` `LargeTopAppBar` 2줄 잘림 해소·스크롤 연동·`LazyVerticalGrid` 하단 FAB 여백(`88dp`) 및 태블릿 최대 폭 적용.
    - ~~**T3 (미번들 `.ui` 명령 전량 제거 & 파일 호환·SAF 안정화)**~~ **✅ 2026-12-18 완료(위 T3 항목 참조)**:
      - `ARCHITECTURE.md`에 프리빌트 `26.2.7.3` 9개 `.ui` 파일 제약 정책 명시.
      - `LibreMenuCatalog.kt`·`CalcFunctionWizardSheet`·`DigitalSignatureSheet` 및 추가 감사 7개 파일(`EditorRoute.kt`, `WriterInspectorDecks.kt`, `InPlaceOleContextualBar.kt`, `CalcToolbarStrip.kt`, `CalcDataAndStylesDecks.kt`, `ImpressDrawDeckPanels.kt`, `DrawShapeToolbarStrip.kt`, `StarMathEditorPanel.kt`, `SharedInspectorDecks.kt`)의 미번들 `.ui` 대화상자 UNO 명령 전량 제거 후 실동작 파라미터 UNO + 네이티브 Compose 다이얼로그(표 크기 지정 삽입·하이퍼링크·특수문자·책갈피 등)로 대체.
      - `OoxmlPackageBuilder.kt` ECMA-376 누락 보완(`PPTX_THEME_XML` 스타일 각 3개 이상, `PPTX_SLIDE_MASTER_XML` `<p:txStyles>`, `XLSX_STYLES_XML` `<cellStyles>`).
      - `HomeScreen.kt`(`pendingSafCreate`)·`EditorRoute.kt`(`pendingExportFormat`/`pendingSaveAsFormat`/`pendingEditableCopyFormat`) `rememberSaveable` 전환.
    - ~~**T4 (성능 최적화 & 최종 검증)**~~ **✅ 2026-12-18 완료(위 T4 항목 참조)**:
      - 팬 관성 플링(`VelocityTracker` + `DecayAnimation`) 및 핀치 줌 120fps 폴백 렌더(핀치 정지 시 단일 타일 갱신).
      - `LibreApplication` 백그라운드 에셋 사전 전개 — `LokRuntimeAssetUnpacker.ensureUnpacked()`에 `synchronized` 단일 비행 락 + 임시 파일 원자 교체 필수 동반(`ACTION_VIEW`·`NativeLokBridge.initialize` 동시 진입 손상 방지).
      - `PartImageRenderer.kt` `zoomMilli = 0` 취소 면제 및 썸네일(`P2`)·슬라이드쇼(`P1`) 우선순위 분리.
    - *(※ 사용자 선호: 요청 전 Release APK 빌드 선제안 금지.)*

- **직전 진단 기록 (2026-12-15, `117954f`, T1 완료 / T2~T4 대기)**:
  - **사용자 실기기(태블릿) 제보 증상**: `LibreProject-1.0.0-android-release-20261215-043144-6868455.apk` 실행 시 문서 편집 화면에서 화면 깨짐·상단 헤더 메뉴 실종(홈 화면 정상), 오류 악화, 태블릿 최적화 부족. 위 T1~T4 묶음으로 순차 해결 중.

- **현재 작업 브랜치 및 빌드 상태**
  - **브랜치**: `main`. 묶음 1~4-⑮ = `df3ca05`, 빌드 스크립트 복구·테스트 서명 = `ec06b22`, 전체 재점검 후속 = `82cf044`, 캔버스 High ②③④ = `12652ec`, Calc 패치 보관 = `cd4aa4e`, Full LOK 계획·README 정정 = `e2391db`·`5e34a41`, **2026-12-14 Full LOK 26.2.7.3 통합(1~4단계) + 전체 High/Medium 수정 + 인스펙터 덱 공통화 + 미사용 코드 정리 = `45388e9`**, **2026-12-14 전체 재점검(약 120건) 인계서 작성 + 묶음 R1 수정 = `1883446`**, **2026-12-14 R1 회귀 테스트(+16건) + 묶음 R2(+8건) + 묶음 R3(+15건, +1 스위트) + 묶음 R4(+19건, +4 스위트) 전체 완료 및 `origin/main` 반영**. **main은 미완성 코드 없음(전체 44개 스위트 · 313건 단위 테스트 + `verifyModuleDependencies` + `:app:hiltJavaCompileDebug` + NDK 27 C++20 JNI 양 ABI 교차 컴파일 통과).**
  - **2026-12-14 (밤) Full LOK 5단계 스모크 테스트(에뮬레이터) + 발견 결함 6건 수정 = `0dec891`(`origin/main` 반영 완료)**: 아래 [이번 세션 완료 항목 — Full LOK 5단계 에뮬레이터 스모크 테스트] 참조. **44개 스위트 · 316건 단위 테스트 통과**, 서명 Full-LOK Release APK(arm64-v8a·x86_64) 재빌드 완료. **main은 미완성 코드 없음.** (USB 실기기 환경 부재로 실기기 스모크 테스트 항목은 제외하고 5단계 종료)
  - **2026-12-15 인수인계서 정리 및 AVF(ARM64 Linux 터미널) 빌드 스크립트 보완·문법 수정**:
    - USB 실기기 스모크 테스트 대기 항목을 인수인계서에서 제거하고 에뮬레이터 검증 기준으로 5단계 완료 정리.
    - **Bash 치명 문법 오류 수정 (`scripts/build-android-apk.sh`, `scripts/fetch-lok-prebuilt.sh`)**: `lok-prebuilt.lock` 파싱의 `key="${key//[$'\r\n[:space:]]/}"`에 닫는 작은따옴표가 누락돼 Linux/AVF Bash 실행 시 즉시 `syntax error`로 중단되던 버그를 `key="${key//[[:space:]]/}"` + EOF 개행 누락 방어(`|| [[ -n "$raw_key" ]]`)로 수정(전 `.sh` 3종 `bash -n` · `--help` · lockfile 파싱 13종 검증 통과).
    - `scripts/build-android-apk.sh`: 서명 키 자동 탐색 후보에 `$HOME/.libre-signing/keystore.properties` 추가(`/home/droid` 고정 계정 의존 제거, 기존 `/home/droid` 폴백 유지).
    - `scripts/verify_16kb_elf_alignment.sh`: NDK 내부 `llvm-readelf` 탐색 조건을 `-type f`에서 `\( -type f -o -type l \)`로 확장해 심볼릭 링크 배포판에서도 누락 없이 16KB ELF 정렬 검증 수행.
  - **2026-12-15 스모크 테스트 경미한 UI 3건 수정 + `build-android-apk.sh` SIGPIPE 버그 수정 + Full-LOK Release APK 빌드 (ARM64 Linux VM)**:
    1. **저장 후 홈 최근 문서 크기 갱신** (`LibreDatabase.kt`, `WorkingCopyOriginSync.kt`, `WorkingCopyCoordinator.kt`): `RecentDocumentDao.updateFileSize`를 추가해 일반·암호화·서명·강제·종료 시 원본 저장 성공 직후 실제 파일 크기를 DB에 갱신(`isPinned` 유지, `WorkingCopyCoordinatorTest` +2건).
    2. **시트 전환 직후 Calc 셀 커서 오버레이 복원** (`LokSelectionCallbackParser.kt`, `DefaultLokEngineGateway.kt`): `selectPart`에서 이전 선택 리셋(`prepareForPartSwitch`)과 `currentPartIndex` 갱신을 `nativeBackend.setPart` **이전**으로 이동해 동기 도착한 새 시트 `CELL_CURSOR`가 지워지지 않도록 수정하고, LOK 콜백이 생략된 경우 Full LOK Calc에서 `getCommandValues(".uno:CellCursor")`로 폴백 조회(`DefaultLokEngineGatewayTest` +2건, `LokSelectionCallbackParserTest` +1건).
    3. **저배율 Calc 헤더 숫자 겹침 방지** (`CalcHeaderGeometry.kt`, `CalcHeadersDrawer.kt`): 생 픽셀 임계값(`12f`/`16f`)을 제거하고 밀도·폰트 메트릭 기반 `planCalcHeaderLabels`(최소 `7dp`까지 적응형 축소, 겹침 없는 간격 스킵, 활성 행/열 우선 배치, 가로 폭 자동 맞춤, `clipRect` 클리핑) 도입(`CalcHeaderTouchRegionTest` +4건).
    4. **빌드 스크립트 수정 (`scripts/build-android-apk.sh`)**: `set -o pipefail` 환경에서 `unzip -l "$vt" | grep -q ...`가 SIGPIPE(141)로 정상 APK를 누락 오판하던 버그를 `vt_entries="$(unzip -l "$vt")"` + `grep -Fq ... <<< "$vt_entries"`로 수정.
    5. **최종 검증 및 Release APK**: `verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **44개 스위트 · 325건 / 실패 0 / 오류 0 / 스킵 0**. `scripts/fetch-lok-prebuilt.sh --abi arm64-v8a,x86_64` → `bash scripts/build-android-apk.sh --release`로 `dist-apk/LibreProject-1.0.0-android-release.apk`(**413.22 MB / 433,295,431 bytes**, SHA-256 `98fd9c314dd238f88fff7fba5ebafeae4b959af027759d1baad8d18172f7718a`, Full LOK `26.2.7.3` `arm64-v8a`+`x86_64` `.so` 34개 16KB 정렬·`STORED`·v2 서명 PASS, 빌드 캐시 4,343.8 MB 회수) 생성 완료.
  - **2026-12-15 실기기 검은 화면 깨짐 수정 + MS Office/LibreOffice 전 파일 형식 호환 + 데스크톱 LibreOffice 메뉴바·JSDialog 확장 + 후속 8건 정밀 감사 수정 (Windows PC)**:
    1. **검은 화면 깨짐 근본 해결 (`ARCHITECTURE.md` ADR-04 개정, `LibreTiledSurfaceView.kt`, `HardwareBufferTileCache.kt`, `DocumentTiledSurface.kt`, `PartImageRenderer.kt`)**:
       - `SurfaceView` + `holder.lockHardwareCanvas()`(별도 SurfaceFlinger 투명 구멍·`BLASTBufferQueue` 거부·이중 `HardwareRenderer` 충돌) → Compose와 동일 프레임·단일 `HardwareRenderer`를 공유하는 하드웨어 가속 `View`(`onDraw`, 60/120fps 팬·줌 리컴포지션 0회 유지)로 전환.
       - GPU 비동기 읽기 중 `bitmap.recycle()` 및 `HardwareBuffer` 재사용(`fence=-1`, `memset(0)`) 경합 제거 → 전 API 불변 네이티브 힙 `ARGB_8888` 타일(`nativePaintTileToBitmap`) 기본 경로 전환, `PartImageRenderer` 직접 `ARGB_8888` 렌더, `onTrimMemory` 회수 시 즉시 재그리기 추가.
    2. **MS Office·LibreOffice 전 파일 형식 생성·저장·다른 이름으로 저장·MIME 호환 (`DocumentModels.kt`, `OfficeFormats.kt`, `OoxmlPackageBuilder.kt`, `SampleDocumentCreator.kt`, `UserPreferencesStore.kt`, `DocumentOriginConnector.kt`, `WorkingCopyCoordinator.kt`, `WorkingCopyAuxiliaryExporter.kt`, `WorkingSandboxCleaner.kt`, `AndroidManifest.xml`, `HomeViewModel.kt`, `HomeScreen.kt`, `EditorPersistence.kt`, `EditorRoute.kt`)**:
       - 새 문서 기본 형식을 **MS Office 호환(`.docx`/`.xlsx`/`.pptx`)**으로 전환하고 홈에서 **MS Office ↔ OpenDocument(`.odt`/`.ods`/`.odp`)** 기본 형식 전환 및 **새 문서 만들기 다이얼로그**(파일명·형식 선택·앱 내 바로 만들기 또는 SAF 기기 폴더 직접 저장) 추가, 표준 ECMA-376 빈 `.docx`/`.xlsx`/`.pptx` 및 빈 ODF 생성 구현.
       - `ExportFormat`을 LibreOfficeKit `init.cxx` 전체 맵으로 확장(`DOCX/ODT/DOC/RTF/TXT/HTML/EPUB/PDF`, `XLSX/ODS/XLS/CSV/HTML/PDF`, `PPTX/ODP/PPT/PDF`, `ODG/SVG/PNG/PDF`, `ODF/PDF`)하고 **다른 이름으로 저장 (`SaveAsDocument`)** 시 편집 가능 형식은 저장 후 새 파일로 자동 전환.
       - 확장자 없는 SAF 파일의 `.odt` 강제 폴백 버그(`OfficeFormats.resolveExtension`), 읽기 전용 "사본으로 편집"의 ODF 강제 버그(`editableCopyFor`), `AndroidManifest.xml` 구형 Office(`.doc`/`.xls`/`.ppt`/`.rtf`/`.html`/`.epub`/`.svg`/`.ott`/`.ots`/`.otp`) MIME 누락 수정.
    3. **데스크톱 LibreOffice 메뉴바·모바일 메뉴 시트 & JSDialog 런처 (`LibreMenuCatalog.kt`, `LibreMenuChrome.kt`, `EditorTopBar.kt`, `EditorAdaptiveWorkspace.kt`, `EditorScreen.kt`, `EditorSheetsAndDialogs.kt`, `EditorContract.kt`, `EditorDocumentServicesHandler.kt`, `EditorViewModel.kt`)**:
       - 태블릿/가로(`!isCompact`) 상단 `LibreMenuBar` 및 폰(`isCompact`) `LibreMenuBottomSheet`로 **파일·편집·보기·삽입·서식·표/데이터/슬라이드/도형·도구** 전 메뉴와 실 LibreOffice UNO/JSDialog(`FontDialog`, `FormatCellDialog`, `FormatLine`, `FormatArea`, `InsertSymbol`, `InsertBookmark`, `SpellDialog`, `AutoCorrectDlg`, `DataSubTotals`, `TextToColumns`, `ControlCodes`, `Ruler`, `ToggleSheetGrid`, 기기 이미지 삽입 등) 연결.
    4. **후속 전체 정밀 감사에서 추가 발견·수정한 결함 8건**:
       - **세션 전환 시 캔버스 고정 버그(Critical)** (`DocumentTiledSurface.kt`): `AndroidView`를 `key(session.sessionId)`로 감싸 Save As·사본으로 편집·충돌 재열기 시 이전 닫힌 `LibreTiledSurfaceView`/타일 캐시/입력 컨트롤러를 해제하고 새 세션 뷰로 완전 교체.
       - **백그라운드 복귀·저메모리 회수 후 빈 타일 방어(High)** (`LibreTiledSurfaceView.kt`): `onWindowVisibilityChanged(View.VISIBLE)` 재요청 및 `onDraw` 중 캐시 미스 자가 복구(`needsTileDispatch`, `failedTileKeys` 재시도 무한 루프 차단) 추가.
       - **프리페치 중 화면 진입 타일 미갱신(High)** (`LibreTiledSurfaceView.kt`): 타일 완료 시 `isCurrentlyVisible(key)` 판정을 추가해 프리페치 중 팬으로 화면에 들어온 타일이 즉시 리페인트되도록 보강.
       - **비-ODF 문서 서명 시 원본 손상 차단(High)** (`DocumentSecurityInspector.kt`): `signDocumentArchive`에서 `OdfFormats.OPEN_DOCUMENT_EXTENSIONS` 검증을 강제해 `.docx`/`.xlsx`/`.pptx` 등에 ODF ZIP 서명을 덮어쓰는 데이터 손상을 차단(`DocumentSecurityHardeningTest` +1건).
       - **Save As·사본으로 편집 후 멀티윈도우 URI/태스크 제목 동기화(Medium-High)** (`DocumentActivity.kt`, `EditorRoute.kt`): `onActiveDocumentChanged` → `updateClaimedDocument`로 `DocumentWindowRegistry` 소유 URI 교체 및 `TaskDescription` 갱신.
       - **비-ODF 암호화/서명 다이얼로그 사전 안내(Medium)** (`EditorSecurityDialogs.kt`, `EditorSheetsAndDialogs.kt`, `feature/editor-shell/src/main/res/values/strings.xml`): `.docx`/`.xlsx`/`.pptx`에서 ODF 전용 암호화/ZIP 서명 제한을 사전 안내하고 네이티브 LibreOffice 서명(`.uno:Signature`) 사용 유도.
       - **폰 Compact 상단바 공간 확보(Medium)** (`EditorTopBar.kt`): Compact 폭에서 메뉴 시트(`Menu`)와 중복되는 `MoreVert`를 제거해 문서 제목·동기화 배지 가독성 확보(+48dp).
       - **좁은 폰 새 문서 다이얼로그 버튼 오버플로우 및 예외 복구(Medium)** (`HomeScreen.kt`, `HomeViewModel.kt`): `NewDocumentDialog` 버튼 세로 풀폭 배치 및 `creatingFlow` `try/finally` 정리.
    5. **단위 테스트·검증 결과 및 다음 인계 메모**:
       - 신규·갱신 테스트: `LibreMenuCatalogTest`(신규 스위트), `ExportFormatTest`, `CommonUtilitiesR4Test`, `PerformanceAndStressTest`, `WorkingCopyCoordinatorTest`, `DocumentSecurityHardeningTest`, `OdbDatabaseRepositoryTest`, `HomeViewModelTest`, `EditorViewModelTest` (`d140c20` 대비 +1 스위트 / +12건).
       - `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **45개 스위트 · 337건 / 실패 0 / 오류 0 / 스킵 0**. **`main`은 미완성 코드 없음.**
       - **인계 주의사항**: ① 추후 실기기 확인 포인트 — 빠른 스크롤/키보드 개폐/백그라운드 복귀 시 검은 화면 재발 여부, `.docx`/`.xlsx`/`.pptx` 생성·편집·저장 및 다른 이름으로 저장(`.doc`/`.xls`/`.ppt`/`.odt`/`.ods`/`.odp`/`.pdf`) 호환성, 데스크톱 메뉴바·JSDialog 동작. ② 사용자 선호 — 사용자가 먼저 요청하기 전에는 릴리즈 APK 빌드를 먼저 언급·제안하지 않음.
  - **2026-12-15 Full-LOK Release APK 빌드 + Android `내 파일` MediaStore 캐시·AVF `virtiofs` `copy_file_range` 크래시 재발 방지 (ARM64 Linux VM)**:
    1. **`6868455` 기준 Full-LOK Release APK 빌드·검증 완료**: `bash scripts/build-android-apk.sh --release`로 `dist-apk/LibreProject-1.0.0-android-release-20261215-043144-6868455.apk`(**413.31 MB / 433,385,327 bytes**, SHA-256 `6f10ede1c5f96c47d1d6d81b39efee552f5bb23fc18241c436abc21b1e43c2d8`, Full LOK `26.2.7.3` `arm64-v8a`+`x86_64` `.so` 34개 16KB 정렬·`STORED`·v2 서명 PASS, 빌드 캐시 `4,374.7 MB` 회수) 생성 완료.
    2. **Android `내 파일` 옛 크기(5 MB) 캐시 원인 규명 및 재발 방지 (`scripts/build-android-apk.sh`, `scripts/build-android-apk.ps1`)**:
       - 기존 `cp -f`가 12월 6~10일자 `5.62 MB` Preview APK와 같은 파일명·inode를 제자리 덮어쓰기해 `virtiofs`(`/mnt/shared`) 경유 시 Android MediaStore 캐시가 갱신되지 않던 문제를 규명.
       - 양 플랫폼 빌드 스크립트에 **빌드별 고유 파일명**(`LibreProject-<ver>-android[abi]-<suffix>-<YYYYMMDD-HHMMSS>-<git_short>.apk/.aab`)과 **동일 변종 구버전 자동 정리**(`publish_dist_artifact` / `Publish-DistArtifact`, 타 변종 `-arm64`/`-unsigned`/`-preview` 보존)를 적용하고, 현재 APK도 신규 파일명·신규 inode로 갱신 완료.
    3. **AVF `virtiofs` 내부 `cp` VM 크래시 원인 규명 및 방어 (`scripts/build-android-apk.sh`, `~/.gemini/GEMINI.md`)**:
       - `/mnt/shared`(`virtiofs`) 내부 동종 파일시스템 복사 시 GNU coreutils `9.7` `cp`/`cat`이 `copy_file_range()`/`FICLONE`을 호출해 Android 16 AVF `crosvm` VM을 0바이트 시점에서 즉시 강제 재부팅시키는 현상을 확인(`journalctl`, `nm -D`).
       - `scripts/build-android-apk.sh`의 `publish_dist_artifact`를 순수 `read`/`write` 기반 **`dd if=... of=... bs=4M status=none` + `sync` + 원자적 `mv`**로 교체(`bash -n`, `--help`, 변종 필터 테스트 통과)하고, 해당 운영 규칙을 전역 메모리(`~/.gemini/GEMINI.md`, `~/.claude/CLAUDE.md` 자동 공유)에 반영.
  - **브랜치 정책: `main` 하나만 사용(WIP 브랜치 만들지 않음).** 보류 작업은 `patches/`에 patch 파일로 보관.
  - **보류 patch 없음**: 기존 `patches/calc-header-touch.patch`는 2026-12-14 Calc 핸들 터치 UX(B안) 구현과 함께 통합 완료 후 삭제됨.
  - **Windows PC 검증 (2026-12-14, Full LOK 26.2.7.3 + 전체 High + Medium/인스펙터 덱 공통화 + 미사용 코드 정리 완료)**:
    - **완료 총괄**: ① Full LibreOfficeKit `26.2.7.3` 통합·프리빌트 번들링 파이프라인(1~4단계), ② 캔버스 High 8/8 완료(`patches/calc-header-touch.patch` 통합 삭제·Calc 핸들 B안·API 26~28 Bitmap 폴백·Calc 뷰포트 인셋·타일 twip 무드리프트·QHD/4K 적응형 타일 풀), ③ 보안 High 6/6 완료(PKIX CA/암호 서명 검증·전 엔트리 AES-256-GCM 60만회·`allowBackup=false`/임시파일 자동 정리·`file://`+`BROWSABLE` 제거/Intent 검증·`TRUSTED_ONLY` 매크로 강제·Zip Bomb 방어), ④ 기타 High 6/6 완료(비차단 스낵바·Base 폼 dirty/DML 가드·뒤로가기 닫기 오버레이·외부 디스플레이 레터박스/HDMI 즉시 푸시·전환 슬라이더 디바운스), ⑤ Medium 12건 + 인스펙터 덱 공통화(`SharedInspectorDecks.kt`, 순 -532줄) + 미사용 코드 5건 정리 완료.
    - **검증 결과**: JDK `17.0.12` / Gradle 8.14.3에서 `verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **38개 테스트 스위트 · 단위 테스트 255건 / 실패 0건 / 오류 0건 / 스킵 0건**, `lok_bridge_jni.cpp` NDK 27 `arm64-v8a`·`x86_64` `clang++` `-Wall -Wextra -Werror` 교차 컴파일 통과. *(참고: 앞서 빌드한 `dist-apk/LibreProject-1.0.0-android-arm64-release-unsigned.apk` [207.62 MB, SHA-256 `3d81ceca…`] 이후 변경분이 추가되었으므로 실기기 배포 전 Release APK 재빌드 필요.)*
  - **이전 Windows PC 검증 (2026-12-07)**: JDK `17.0.12` / Gradle 8.14.3에서 `verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug` 통과 — **main: 단위 테스트 215건 / 실패 0건**, patch 적용 시: 218건 / 실패 0건. 검증 후 Gradle 데몬 종료.
  - **이전 빌드/테스트 상태 (2026-12-06)**: aarch64 Linux(JDK `17.0.21` / Android SDK, `/home/droid/libre-build` ext4 스테이징)에서 `verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug` 통과(**exit 0, 단위 테스트 202건 / 실패 0건**). 검증 후 Gradle 데몬 종료 확인.
  - **Release APK 재빌드 확인 (2026-12-10, `cd4aa4e`)**: `bash scripts/build-android-apk.sh --release`로 `dist-apk/LibreProject-1.0.0-android-release.apk`(5.62 MB / 5,892,759 bytes, SHA-256 `679196fe94f4330029b02920869394416ad47c7c54eab495546e2b02d081cf54`, v2 서명 및 `.so` 8개 16KB 정렬 PASS) 생성 확인. **단, 저장소에 `liblo-native-code.so` 본체와 런타임 에셋이 없어 현재 APK(Release/Debug 공통)는 편집 엔진 없이 읽기 전용 Embedded Preview 모드로만 실행됨(아래 최우선 과제 참조).**
  - **이전 Release APK·서명 키 기록 (2026-12-06)**: 빌드 스크립트 2종(`build-android-apk.sh`·`.ps1`)에서 삭제된 `embedded_rasterizer.cpp` 컴파일 항목 제거, **누락돼 있던 `-ljnigraphics` 추가(+`-Wl,--no-undefined`로 미해결 심볼을 링크 단계에서 차단)** — 이전 스크립트 빌드본(`ec06b22` 이전 산출물 포함)은 `AndroidBitmap_*`가 미해결이라 `liblok_bridge.so` 로드 실패 위험이 있었음. 이제 `Android.mk`와 컴파일·링크 옵션 일치. 이 PC에 LibreProject 전용 **테스트 서명 키**를 새로 만들어 `/home/droid/.libre-signing/`(`libre-release.keystore` + `keystore.properties`, 저장소 밖·비추적, HopAppProject 키와 별개)에 두었고, `bash scripts/build-android-apk.sh --release`가 자동 v2 서명. 다른 PC에는 이 키가 없으므로 그 PC에서 만든 APK는 미서명이거나 다른 키로 서명됨(설치 전 기존 앱 삭제 필요). 스토어 배포 시에는 별도 정식 키 사용.
- **이번 세션 완료 항목 — Full LOK 5단계 에뮬레이터 스모크 테스트 + 결함 6건 수정 (2026-12-14 밤, Windows PC)**
  - **환경**: JDK 21.0.13(Temurin) / Gradle 8.14.3 / Android SDK + **NDK `27.3.13750724` 신규 설치**(`sdkmanager`) / Emulator + `system-images;android-35;google_apis;x86_64`(AVD `libre_smoke_api35`, Pixel 7, WHPX). **실기기 미연결** → 실기기 대신 x86_64 에뮬레이터에서 Full LOK 스모크 테스트 수행.
  - **Windows 빌드 주의(이 PC)**: 저장소 경로에 한글(`바탕 화면`)이 있어 AGP가 빌드를 거부함 → ASCII 정션 `C:\Users\princ\lp` → 저장소(`New-Item -ItemType Junction`)를 만들어 그 경로에서 빌드. `subst` 드라이브는 백그라운드 셸에서 보이지 않아 사용 불가. Claude Code 셸에는 `NoDefaultCurrentDirectoryInExePath=1`이 설정돼 있어 `cmd /c gradlew.bat`(맨 이름)이 실패함 → `.\gradlew.bat`로 호출.
  - **테스트 서명 키(이 PC)**: `%USERPROFILE%\.libre-signing\`(`libre-release.keystore` + `keystore.properties`, 저장소 밖·비추적, Linux PC 키와 별개)를 새로 생성. 빌드 시에만 저장소 루트로 `keystore.properties`를 복사하고 빌드 후 삭제. 엔진 프리빌트 캐시: `%USERPROFILE%\.libre-lok-prebuilt\26.2.7.3`(arm64-v8a·x86_64, 415.5 MB).
  - **스모크 테스트 통과 항목**: `LokBridgeJNI: Initialized full LibreOfficeKit runtime: {"ProductVersion":"26.2","ProductExtension":".7.3","BuildId":"08dfbf04…"}` 확인 / Writer 새 문서 열기·타일 렌더·탭+키 입력(문단 끝 추가)·글꼴 상태 콜백·저장(배지 수정됨→저장됨)·재열기 시 편집 유지 / PDF 내보내기(SAF `Download/`, `%PDF-1.7`, 편집 내용 포함) / Calc 열기·수식 `=B2+C2` 계산(900)·수식줄/셀 주소 동기화·시트 전환(`setPart`)·헤더 인셋 / Impress 열기·사각형 삽입 렌더·슬라이드쇼(몰입 안내·다음 슬라이드·발표자 노트·레이저/판서 UI)·Escape 종료 / Draw 열기 / 암호화 저장(AES-256) → 재열기 시 암호 창, 틀린 비밀번호 안내, 맞는 비밀번호로 열기.
  - **발견·수정한 결함 6건**:
    1. **재사용 타일 버퍼의 이전 내용이 페이지 밖에 비침**(`lok_bridge_jni.cpp` `paintLokTileIntoRgba`): LOK는 페이지/슬라이드 바깥 픽셀을 건드리지 않는데 R4의 버퍼 풀이 이전 타일 버퍼를 재사용 → 그리기 전 투명(0)으로 초기화.
    2. **첫 배율이 A4 기본값으로 맞춰지고 실제 문서 크기로 재계산되지 않음**(`ViewportController`, `DocumentTiledSurface`): 서피스 크기가 먼저 정해지면 기본 `A4_PAGE` 폭으로 맞춘 뒤 `configureDocument(fitToWidth = false)`라 Writer 페이지·Impress 슬라이드가 화면보다 넓고 Calc는 약 30%로 작게 표시 → 새 세션은 실제 크기로 폭 맞춤, **Calc는 100%로 시작**(`configureDocument(initialZoomMilli)`, 이후 첫 `updateViewportSize`가 덮어쓰지 않음). `ViewportControllerTest` +3건.
    3. **대화상자 키보드가 닫힌 뒤 캔버스가 키보드 높이에서 잘린 채 멈춤**(`LibreTiledSurfaceView`): `surfaceChanged(1731)` 직후 첫 프레임이 아직 이전 크기(911) 버퍼로 그려져 `BLASTBufferQueue: rejecting buffer`로 버려지고, 캔버스는 필요할 때만 그려서 화면이 갱신되지 않음 → 크기 변경 뒤 3 vsync 동안 다시 그림. 서피스 수명주기·잠금/게시 실패 로그(`LibreTiledSurface`, 실패는 최대 5회) 추가.
    4. **폰 폭에서 상단 동기화 배지가 한 글자씩 세로 줄바꿈되고 문서 이름이 사라짐**(`EditorTopBar`): 배지를 한 줄 고정, compact 폭에서는 패밀리 배지 숨김.
    5. **Impress/Draw 샘플 문서가 실제 LibreOffice에서 빈 화면**(`SampleDocumentCreator`): `<draw:frame>`에 위치·크기가 없어 크기 0으로 배치됨 → `svg:x/y/width/height` + 채우기/테두리 없는 그래픽 자동 스타일 지정.
    6. **Windows 스크립트 2종**: `fetch-lok-prebuilt.ps1`의 다운로드 안내가 `Write-Output`이라 `$apkPath` 배열에 섞여 첫 다운로드가 항상 실패 → `Write-Host`. `build-android-apk.ps1`은 `cmd /c gradlew.bat`가 `NoDefaultCurrentDirectoryInExePath` 환경에서 실패 → `.\gradlew.bat`.
  - **최종 검증**: `verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **44개 스위트 · 316건 / 실패 0 / 오류 0 / 스킵 0**. NDK 27 `aarch64`·`x86_64` `-std=c++20 -Wall -Wextra -Werror` JNI 교차 컴파일 통과. 최종 서명 APK: `dist-apk/LibreProject-1.0.0-android-arm64-release.apk`(207.7 MB / 217,793,460 bytes, SHA-256 `88c104a9eb9a24e388ceed79976405f0f55196ffadea2b4c3568c155e57143c3`, v2 서명·`.so` 17개 16KB 정렬·STORED·Full LOK PASS), 에뮬레이터용 `…-x86_64-release.apk`(217.4 MB).
  - **관찰된 경미한 후속 항목**: ~~홈 최근 문서 크기가 저장 후에도 "1 KB"로 갱신되지 않음(저장 자체는 정상), 시트 전환 직후 Calc 셀 커서 오버레이가 보이지 않음, Calc 행 헤더 숫자가 작은 배율에서 겹쳐 보일 수 있음.~~ **✅ 2026-12-15 전 3건 수정 및 단위 테스트 검증 완료.**
- **직전 세션 완료 총괄 — 전체 코드 재점검 후속 묶음 R1~R4 완결 (2026-12-14, Windows PC)**
  - **범위**: 2026-12-14 전체 재점검 인계서의 묶음 R1(회귀 테스트 16건 및 엄격 내보내기/충돌 해제 보정) · R2(명령 순서·입력·읽기 전용) · R3(JSDialog·Calc·Impress·LOK 엔진) · R4(캔버스 성능·데이터 보안/내구성·중복 제거/리팩터링·에디터 UX 고도화) **전 항목 구현·검증 완료**.
  - **핵심 변경 요약**:
    - **R1 회귀 검증(+16건)**: 복구본+암호 문서·fail-closed 정리·백업 보존·암호화/서명 충돌 검사·네이티브 세션 누수·Base SQL `ORDER BY`·`suspendRunCatching`·엄격 내보내기/인쇄 회귀 테스트 확충.
    - **R2(+8건)**: 문서 변경 명령 단일 `P0_REALTIME` FIFO 정렬, DPI 변경 시 `ViewportController.updateDpi` 생존, 전 경로 읽기 전용 강제(`ReadOnly=true`/`nativeIsDocumentReadOnly`/UNO·JSDialog·매크로·수식줄 가드), `launchEngine`/포인터 큐 예외 격리, `UNDISPATCHED` 초기 콜백 버퍼링, `LoadingPhase.Closed`, 영속 내부 실행 토큰.
    - **R3(+15건, +1 스위트)**: JSDialog 파서/머저/팝업 분리/`widgetType`/SpinField 초안 안정화, Calc 틀 고정/수식 커서/차트 활성 가드·StarMath 이중 입력 제거, Impress 미동작 전환 UI 정리·변경 추적 탭 제거·다중 선택 일괄 작업·몰입 슬라이드쇼·`PresentationNotesParser`·draw-phase 판서/레이저, LOK 파트 무효화/주석 작성자/원자적 저장/TLS JNI/초기화 진단.
    - **R4(+19건, +4 스위트)**: 캔버스 3패스 대체 타일·유한 버퍼 풀·0ms 단일 탭·`CalcAxisLayoutIndex` O(log K)·`CursorAnchorInfo`/IME 연동·파일 분할(`CalcHeadersOverlay`, `LokInputConnection`), 스트리밍 AES-256-GCM 세션 키 캐시·C14N/XAdES/패키지 커버리지(`PARTIAL`)·DOM 매크로 스캔·`fsync` 원자 교체·`KeystoreErrorPolicy`·Base SQL/쿼리 폴더 보존, `WorkingCopyCoordinator` 세션 `Mutex`+4분할, 미사용 모듈 의존성 정리+`verifyModuleDependencies` `check` 연결, M3 23개 컬러 롤·`CollectSideEffects`, `lok-prebuilt.lock`·`.ps1` 로그 수정, `LokCallbackType`/`LokRuntimeStrategies`/JNI `withDoc`/`getCommandValues`/`UNO_COMMAND_RESULT(16)`, 충돌 선택 UI·SAF **"사본으로 편집"**·암호 읽기 전용 열기·Calc 툴바 확장·슬라이드 썸네일/자동 스크롤/삭제 확인 다이얼로그.
  - **최종 검증 결과**: JDK `17.0.12` / Gradle 8.14.3에서 `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **44개 테스트 스위트 · 단위 테스트 313건 / 실패 0건 / 오류 0건 / 스킵 0건**(`1883446` 대비 +6 스위트 / +58건). NDK 27 `aarch64-linux-android26-clang++`·`x86_64-linux-android26-clang++`로 `lok_bridge_jni.cpp` `-std=c++20 -Wall -Wextra -Werror -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,--no-undefined` 교차 컴파일 통과.
- **직전 세션 완료 항목 — 전체 재점검 + 묶음 R1 데이터 손실·크래시 수정 (2026-12-14, Windows PC)**
  - 6개 영역 병렬 정밀 점검 결과를 아래 [전체 코드 재점검 인계서 (2026-12-14)]에 묶음 R1~R4로 정리(High 항목은 코드로 직접 재확인).
  - R1 8건 수정(상세는 해당 절): 복구본+암호 문서 열기 시 미반영 편집 삭제, 정리 작업 fail-open, 원본 백업 삭제, 암호화·서명 저장 충돌 검사 누락, 네이티브 세션 누수(게이트웨이 열기/닫기 취소·중복 열기), Base `ORDER BY` 크래시, `suspendRunCatching` 도입, 정리 작업·열기 경쟁 및 인쇄/내보내기 실패 은폐.
  - 검증 (2026-12-14 후속 완료): 기존 실패 1건(`EditorViewModelTest.TestLokGateway.saveWorkingCopy`가 R1-8 엄격 내보내기 검증에 맞춰 출력 파일을 생성하지 않던 문제) 보정 + `EditorPersistence` 암호화/서명 저장 성공 시 `activeConflict = null` 정리 + **R1 회귀 테스트 16건 추가**(`SuspendResultTest` +2, `WorkingCopyCoordinatorTest` +7, `OdbSqlEngineTest` +2, `DefaultLokEngineGatewayTest` +3, `EditorViewModelTest` +2). JDK `17.0.12` / Gradle 8.14.3에서 `verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon` 통과 — **39개 테스트 스위트 · 단위 테스트 271건 / 실패 0건 / 오류 0건 / 스킵 0건**.
- **★ [완료] Full LibreOfficeKit 편집 엔진 통합 및 번들링 — 1~5단계 완료 (2026-12-14)**
  - **확정 엔진 버전**: 공식 F-Droid 오픈소스(MPL 2.0 / LGPLv3+) **LibreOffice `26.2.7.3`** (`git tag libreoffice-26.2.7.3`, `buildId=08dfbf04dcac895fc3a8d30dbf5a00de1b9dda5e`). `arm64-v8a`(`org.documentfoundation.libreoffice_135.apk`)·`x86_64`(`_133.apk`) 모두 `liblo-native-code.so` + 12개 NSS 종속 `.so`가 이미 Android 15+ 16KB 정렬(`PT_LOAD=0x4000`) 충족.
  - **단계별 완료 현황**:
    1. ✅ **바이너리 확보·16KB 검증 자동화 (`scripts/fetch-lok-prebuilt.ps1`·`.sh`)**:
       - `26.2.7.3` `arm64-v8a` / `x86_64` APK의 SHA-256을 고정 검증하고 `liblo-native-code.so` + 12개 NSS `.so`(`libfreebl3.so`~`libssl3.so`) + 런타임 에셋 86개(`program/`, `share/`, `unpack/`, `dexopt/` 제외) + MPL 2.0/폰트 고지(`THIRD_PARTY_LOK_NOTICE.txt`)를 Git 외부 캐시(`~/.libre-lok-prebuilt/26.2.7.3` 또는 `LIBRE_LOK_PREBUILT_DIR`)에 전개 및 전 `.so` 16KB `PT_LOAD >= 0x4000` 검증.
       - `.gitignore`를 `core/lok-engine/src/main/jniLibs/**/*.so` 및 `core/lok-engine/src/main/assets/`로 확장해 대용량 바이너리 커밋 차단.
    2. ✅ **런타임 에셋 전개 및 Android 부트스트랩 연동 (`LokRuntimeAssetUnpacker.kt`, `NativeLokBridge.kt`, `lok_bridge_jni.cpp`)**:
       - 앱 최초 실행·버전 갱신 시 `assets/unpack/`(`sofficerc`, `udkapi.rdb`/`offapi.rdb`/`oovbaapi.rdb`, 호환 폰트 32종, `etc/fonts/fonts.conf`)을 `<dataDir>`로 전개(스탬프 기반 고속 스킵).
       - `fonts.conf`의 하드코딩된 `/data/data/org.documentfoundation.libreoffice/fontconfig`를 앱 캐시 경로로 치환하고 번들 폰트·사용자 폰트 보관함(`LokUserProfile.fontsDir`) `<dir>` 및 데스크톱/한글 폰트 별칭(`Calibri`↔`Carlito`, `맑은 고딕`↔`Noto Sans CJK KR` 등) 자동 등록.
       - `NativeLokBridge.initialize()`가 NSS 12종 + `c++_shared` + `lo-native-code`를 의존 순서대로 `System.loadLibrary` 선행 로드 후, `lok_bridge_jni.cpp`에서 `libreofficekit_set_javavm` → `libreofficekit_initialize(dataDir, cacheDir, apkFile, GlobalRef(AssetManager))` → `libreofficekit_hook("<dataDir>/program")` 호출(`libreofficekit_hook_2`에 비-null 프로필을 넘기면 업스트림 `init.cxx`가 `BRAND_BASE_DIR`를 덮어써 `/assets/share/registry` 로드가 깨지는 문제 원천 회피).
       - `documentLoad`/`saveAs` 경로를 RFC-3986 퍼센트 인코딩 `file://` URL(`toLokFileUrl`)로 변환해 한글·공백·`#`/`%`/`?` 파일명 보호.
    3. ✅ **LOK `26.2.7.3` C ABI·메모리 안전성·메타데이터 정합성 (`lok_abi.h`, `lok_bridge_jni.cpp`, `DefaultLokEngineGateway.kt`, `LokNativeCallbackRouter.kt`)**:
       - `lok_abi.h`를 `libreoffice-26.2.7.3` 공식 헤더와 1:1 대조하고 `static_assert`로 핵심 vtable 슬롯 오프셋 컴파일 타임 고정 + `LIBREOFFICEKIT_HAS`/`LIBREOFFICEKIT_DOCUMENT_HAS` 크기 가드 적용.
       - **치명 버그 일괄 수정**: `paintPartTile` 4번째 인자 `const int nMode = 0` 추가, `LOK_EXT_TEXTINPUT_END` 오기(`1`→`2`, 한글 IME 확정 복구), `26.2.7.3`의 `Office::sendDialogEvent`/`Document::sendDialogEvent` 슬롯 복원 및 연결(이전 `trimMemory` 슬롯 밀림도 함께 해결), `LokNativeCallbackRouter.CALLBACK_JSDIALOG` `50`→`46`(50은 `INVALIDATE_SHEET_GEOMETRY`) 수정 + `CALLBACK_SET_PART(14)` 처리 추가.
       - `ScopedHardwareBuffer` RAII(`AHardwareBuffer_acquire`/`release`)로 `nativePaintTileToHardwareBuffer`/`nativeBlitBitmapToHardwareBuffer` 참조 수명 보장.
       - `DefaultLokEngineGateway.openSession`에서 `FULL_LIBREOFFICE_KIT`일 때 `EmbeddedDocumentParser` 선실패 없이 LOK으로 직접 열고 `getDocumentType`·`getPartsCount`·`getCurrentPart`·`getPartName`·`getPartHash`·`getDocumentSizeTwips`로 실제 문서 구조 조회(시트/슬라이드 전환 시 크기 재조회 및 구조 변경 UNO 후 파트 목록 재동기화 포함).
       - `Android.mk`·빌드 스크립트에 `-Wl,-z,common-page-size=16384` 추가.
    4. ✅ **빌드 스크립트 프리빌트 자동 주입 및 오빌드 방지 (`build-android-apk.ps1`·`.sh`)**:
       - `--lok-prebuilt` / `-LokPrebuiltDir`, `LIBRE_LOK_PREBUILT_DIR`, 기본 `~/.libre-lok-prebuilt/26.2.7.3`에서 `.so` 13종 + 런타임 에셋을 스테이징 복사·패키징하고, 빌드 종료 시 스테이징 복사본만 정리(사용자 프리빌트 캐시 원본 보호).
       - Release 빌드에서 프리빌트 미준비 시 즉시 실패하며, 의도적인 미리보기 전용 APK는 `--preview-only` / `-PreviewOnly`로 명시 분리(파일명 `-preview` 구분 및 요약에 `Engine : FULL LibreOfficeKit 26.2.7.3 (editable)` 명시).
       - `arm64-v8a` Full-LOK Release APK(207.62 MB) 빌드 + `.so` 17개 16KB 정렬·`STORED`·`zipalign -c -P 16 4`·무점유 정리 검증 완료.
    5. ✅ **Full LOK 스모크 테스트 (x86_64 API 35 에뮬레이터 완료, 실기기 항목 제외)**:
       - 에뮬레이터에서 `LokBridgeJNI: Initialized full LibreOfficeKit runtime`(`26.2.7.3`) 및 Writer/Calc/Impress/Draw 열기·편집·저장·PDF 내보내기·슬라이드쇼·암호화 저장/복호화 스모크 테스트 통과 및 결함 6건 수정 완료.
- **이번 세션 완료 항목 — 캔버스 High ④ 툴바·단축키 줌 시 타일 미갱신 (2026-12-07, Windows PC)**
  - **원인**: `EditorRoute`의 줌 버튼(`onZoomStep`)·`Ctrl +/-/0`은 `viewportController.setZoomMilli`만 호출. 리비전 리스너는 `viewportRevision`만 올려 오버레이는 다시 그려지지만, 타일 요청(`surfaceView.onViewportTransformed()`)은 제스처 핸들러에서만 불려 다음 터치 전까지 옛 배율 타일이 남음.
  - **수정**: `DocumentTiledSurface`의 리비전 리스너에서 `surfaceView.onViewportTransformed()` 호출 → 줌·`ensureVisible`·크기 보고 등 모든 뷰포트 변경이 경로와 무관하게 타일까지 반영. 제스처 핸들러의 중복 호출 2곳 제거. `ViewportController.updateSnapshot`은 값이 그대로면 리스너를 부르지 않음(가장자리 팬·한계 배율에서 불필요한 취소·재요청 방지). 모든 변경은 메인 스레드에서 일어남(제스처·Compose 효과·SurfaceHolder 콜백).
  - 신규 테스트: `ViewportControllerTest` 2건 — `setZoomMilli`(툴바·단축키 경로)·`ensureVisible`·크기 변경 시 리스너 통지(수정이 기대는 계약 테스트, 이전 코드에서도 통과), 변화 없는 단계는 미통지(새 동작). 리스너→서피스 연결 자체는 Android View라 JVM 테스트 불가 → **실기기에서 툴바 줌 직후 선명한 타일 확인 필요.**
- **이번 세션 완료 항목 — 캔버스 High ③ 하드웨어 키보드 데드키 크래시·AltGr 입력 불가 (2026-12-07, Windows PC)**
  - **원인**: 데드키의 `unicodeChar`는 `KeyCharacterMap.COMBINING_ACCENT`(부호 비트)가 켜진 음수인데 그대로 `Character.toChars`에 넘겨 `IllegalArgumentException` 크래시. AltGr(오른쪽 Alt)은 `isAltPressed`로 잡혀 `@`·`€` 같은 문자가 전부 무시됨.
  - **수정** (`LokInputConnection.kt`의 `LokInputController`): 데드키는 액센트(`COMBINING_ACCENT_MASK`)를 보류했다가 다음 문자와 `KeyCharacterMap.getDeadChar`로 결합(^+e→ê, ^+공백·^ 두 번→^, 결합 불가→둘 다 입력, 다른 데드키→첫 액센트 입력 후 새 액센트 보류). Backspace는 보류만 취소, 방향키·Enter·단축키 등 문자 아닌 키는 보류를 버리고 원래 동작, Shift 등 수식 키는 보류 유지. **단독 액센트는 데스크톱처럼 ASCII로**: Android는 ^ ` ~ 데드키를 수식 글자 ˆ ˋ ˜(U+02C6/02CB/02DC)로 보고하므로 그대로 두면 Calc `=2^3`이 `=2ˆ3`이 됨 → `standaloneAccent`로 ^ ` ~ 변환. ^+공백은 `getDeadChar`(구버전 Android는 0 반환)에 맡기지 않고 직접 처리. AltGr은 `KeyEvent` 오버로드에서 "Alt를 뺀 문자와 다를 때"만 문자로 인정(`altSelectsCharacter`) → 일반 Alt+문자는 기존처럼 시스템에 넘김. 코드 포인트는 `Character.isValidCodePoint`로 한 번 더 방어. 결합 함수는 생성자 인자 `deadCharCombiner`(기본 `KeyCharacterMap::getDeadChar`)로 주입해 JVM 테스트 가능.
  - **재점검 보완**: 보류 액센트가 오래 남아 나중 글자와 결합하던 문제 → 소프트 키보드 입력(`onCommitText`·`onSetComposingText`)과 캔버스 포커스 상실(`LibreTiledSurfaceView.onFocusChanged` → `dropPendingDeadKey`) 때 버림(내부 입력은 `commitText`로 분리). AltGr 판정을 순수 함수 `altSelectsCharacter`로 분리해 테스트.
  - 신규 테스트: `LokInputControllerTest` 7건 — 보류 액센트 폐기(소프트 키보드·포커스), `altSelectsCharacter` 규칙, 데드키+문자 결합(Shift 대문자 포함, 음수 입력 무크래시), 공백·두 번·비결합 숫자에서 ASCII `^`(실제 Android 액센트 값 U+02C6, 공백을 처리하지 않는 구버전 결합 함수로 검증), 데드키 연속, Backspace·방향키로 취소, AltGr `@`(키 입력)·`€`(텍스트 커밋)과 일반 Alt 무시. **실기기(유럽 배열 외장 키보드) 확인 필요.**
- **이번 세션 완료 항목 — 캔버스 High ② 문서 크기 변경 시 스크롤 초기화 (2026-12-07, Windows PC)**
  - **원인**: `ViewportController.configureDocument`가 호출마다 스크롤을 0으로 덮어씀. 엔진의 `DocumentSizeOrPartsChanged`(내용이 늘거나 줄 때마다)와 읽기 전용 전환 시에도 호출돼, 문서 끝에서 입력하면 화면이 첫 페이지로 튀었음.
  - **수정**: 파트가 바뀌거나 `resetScroll = true`일 때만 왼쪽 위로 초기화하고, 그 외에는 현재 스크롤을 유지한 채 새 크기로 clamp. `fitToWidth`로 배율이 바뀌면 스크롤을 배율 비로 환산해 왼쪽 위 문서 지점 유지. `DocumentTiledSurface`는 컨트롤러가 라우트 단위로 세션보다 오래 살기 때문에 처음 보는 세션에서만 `resetScroll = true`(LaunchedEffect 키에 `sessionId` 추가).
  - 신규 테스트: `ViewportControllerTest` 4건 — 크기 증가·동일 크기 재보고 시 유지, 축소 시 clamp, 다른 파트·`resetScroll` 시 초기화, 폭 맞춤 배율 변경 시 왼쪽 위 지점 유지.
  - **알려진 한계(후속)**: 파트 변경을 인덱스로만 판정 → 활성 시트·슬라이드를 삭제해 이웃이 같은 인덱스로 오면 초기화 대신 이전 스크롤(clamp) 유지. 슬라이드쇼 중에는 캔버스가 컴포지션에서 빠졌다 돌아오므로(`EditorScreen`의 조기 `return`) 종료 후 초기화(수정 전과 동일). 고도화 후보: 파트별 스크롤 기억(데스크톱 Calc처럼 시트마다 보기 위치 유지) + 시트 전환 후 셀 커서 보이게.
- **이번 세션 완료 항목 — 재점검 보완: 핸들을 누른 채 있으면 문서 롱프레스가 겹침 (2026-12-07, Windows PC)**
  - `DocumentTiledSurface`의 롱프레스 감지기(`detectDragGesturesAfterLongPress`)는 자식이 소비한 down도 받아들이고 타임아웃은 이벤트 없이 발동하므로, 핸들을 가만히 누르고 있으면 문서 롱프레스가 겹침(Writer: 핸들 아래 단어 선택, Calc 핸들이 열리면: 마우스 DOWN 후 첫 이동 때 CANCEL의 UP이 자동 채우기·범위 드래그를 끊음). 같은 동작의 `awaitEachGesture` 루프로 바꾸고 `down.isConsumed`면(핸들·헤더·주석 핀) 시작하지 않음. 일반 문서 터치는 down을 소비하는 노드가 없어 동작 동일. Compose 제스처라 JVM 테스트 없음 → **실기기에서 Writer 핸들 누른 채 대기 시 단어 선택이 안 바뀌는지 확인.**
- **이번 세션 완료 항목 — 캔버스 High ① Calc 헤더 터치 분리 + Calc 핸들 터치 UX (B안) 통합 완료 (2026-12-14, Windows PC)**
  - **헤더 분리 (`CalcHeadersOverlay.kt`, 기존 `patches/calc-header-touch.patch` 적용 및 삭제)**: 전체 크기 `Canvas`의 `pointerInput`을 제거하고 그리기 전용 `Canvas` + `AbsoluteAlignment.TopLeft` 고정 열 헤더 띠(26dp)·행 헤더 띠(44dp) 2개에만 제스처 핸들러를 연결(`hitTestCalcHeaderRegion`). 본문 영역의 `SelectionOverlayCanvas` 핸들(자동 채우기·범위·도형)이 형제 히트 테스트에 막히지 않게 함.
  - **Calc 핸들 터치 UX B안 (`SelectionHandleGeometry.kt`, `SelectionOverlayCanvas.kt`, `DocumentTiledSurface.kt`, `EditorCanvasInputHandler.kt`)**: Writer 물방울·도형 핸들은 무변경, Calc 셀 핸들(`CELL_AUTO_FILL`·`CELL_RANGE_TOP_LEFT`)에만 적용:
    - ⓐ `down`을 소비하지 않아 탭·더블탭은 항상 문서로 통과(이웃 셀 선택·키보드 열림 유지, `markModified()` 오발 차단).
    - ⓑ `evaluateCalcHandleTouchDecision` 순수 함수로 판정: 단일 손가락이 `longPressTimeoutMillis` 안에 `touchSlop`을 초과 이동할 때만 핸들 드래그 점유(가만히 누르면 문서 롱프레스, 두 손가락 핀치 줌·이미 소비된 이벤트는 통과).
    - ⓒ `computeCalcHandleDragPoint`: 드래그 점유 시 `DOWN`을 손가락 위치가 아닌 정확한 손잡이 중심(`knobCenter`)으로 전송하고, 이후 `MOVE`/`UP`을 `knobCenter + (current − down)` 1:1 델타로 연속 변환(항상 `try/finally`로 `UP` 보장).
    - ⓓ `CALC_HANDLE_HIT_RADIUS_DP = 18f`로 축소(28dp → 18dp), `hitTestCalcHandleTarget`에서 좁은 셀의 두 손잡이 중 최단 거리 손잡이 우선(동점 시 `CELL_AUTO_FILL` 우선).
    - ⓔ 읽기 전용 보호: `isReadOnly` 세션에서는 `SelectionOverlayCanvas`가 `CELL_AUTO_FILL` 히트 테스트를 건너뛰고 `EditorCanvasInputHandler.dragSelectionHandle`도 읽기 전용 AutoFill/도형 드래그를 차단(범위 선택은 유지).
  - 신규 테스트 7건: `CalcHeaderTouchRegionTest`(3), `SelectionOverlayHitTestTest`(3 — 18dp 반경·최단거리·읽기 전용, `evaluateCalcHandleTouchDecision` 전 분기, `computeCalcHandleDragPoint`), `EditorViewModelTest.readOnlyCalcSession_ignoresAutoFillHandleDragWhileAllowingRangeHandle`(1). **Compose 히트 테스트·실제 Calc 자동 채우기/범위 선택 반응은 Full LOK 실기기 스모크 테스트에서 최종 확인 필요.**
- **이번 세션 완료 항목 — 잔여 캔버스 High 4건 + 보안 High 6건 일괄 완료 (2026-12-14, Windows PC, 단위 테스트 247건 통과)**
  - **캔버스 High 4건**:
    1. **API 26–28 소프트웨어 Bitmap 타일/슬라이드 폴백** (`lok_bridge_jni.cpp` `nativePaintTileToBitmap` + `LokEngineGateway.renderTileToBitmap` + `TileRenderingStrategy` + `HardwareBufferTileCache.putBitmap` + `LibreTiledSurfaceView` + `PartImageRenderer`): API 29+ Zero-Copy `AHardwareBuffer` 경로는 무변경 유지하고 API 26–28에서는 `ARGB_8888` 소프트웨어 `Bitmap`으로 타일·슬라이드 이미지를 정상 렌더링.
    2. **Calc 뷰포트 Content Inset** (`ViewportController.setContentInsets` + `DocumentTiledSurface` + `LibreTiledSurfaceView`): Calc 시트일 때 `contentInsetLeftPx=44dp`, `contentInsetTopPx=26dp`를 적용하고 `clamped`/`zoomAt`/`ensureVisible`/`screenPointToDocumentTwips`/`documentTwipRectToScreenRect`/`computeTileGrid`/타일 클리핑 전 구간에 반영해 1행·A열이 헤더 아래에 가려지지 않도록 수정.
    3. **타일 twip 경계 누적 드리프트 제거** (`TwipConverter.pxToTwip(Double)` + `ViewportController.computeTileGrid`): `col * roundedTileTwipSpan` 곱셈 대신 `pxToTwip(col * tileSizePx)`~`pxToTwip((col+1) * tileSizePx)` 절대 픽셀 경계로 산출해 고DPI·비정수 배율·대형 시트에서도 누적 오차 0 및 타일 이음새 정합 보장.
    4. **QHD/4K 적응형 타일 풀** (`BoundedTilePool.resize` + `HardwareBufferTileCache.recommendedCapacityForViewport`/`adaptCapacityForViewport` + `LibreTiledSurfaceView`): 뷰포트 해상도에 맞춰 가시 그리드+1타일 프리페치 링+여유분을 수용하도록 동적 확장(96~256타일, 최대 64 MiB 상한)해 QHD/4K 재렌더 스래싱 차단.
  - **보안 High 6건**:
    1. **전자서명 위조 차단 및 PKIX CA/암호 서명 검증** (`DocumentSecurityInspector.kt`, `EditorSecurityDialogs.kt`): 문서 내부 `trusted="true"` XML 속성 신뢰 완전 제거(`parseXmlDsigSummaries` 항상 `isTrusted=false`), 누락/불일치 `<ds:DigestValue>`는 `INVALID` 강제, 실제 `<ds:X509Certificate>`는 시스템 CA `PKIX` 체인 검증 + `<ds:SignatureValue>` 암호학적 검증 통과 시에만 `VALID`(로컬 자체 서명은 `UNTRUSTED_CERT`).
    2. **전 엔트리 AES-256-GCM 암호화 + PBKDF2 600,000회** (`DocumentSecurityInspector.kt`): `mimetype`/`META-INF/` 외 모든 페이로드(`content.xml`, `styles.xml`, `meta.xml`, `Thumbnails/`, `Pictures/`, `Basic/` 등)를 아카이브당 1회 PBKDF2-HMAC-SHA256(600,000회) 키 유도 + 엔트리별 고유 12바이트 랜덤 IV + 경로 바인딩 GCM AAD로 암호화(기존 v1 `10,000`회 `content.xml.enc` 아카이브 복호화 하위 호환 + 과다 `iteration-count` DoS 방어).
    3. **백업 차단 + 평문 임시파일·세션 자동 정리** (`AndroidManifest.xml`, `backup_rules.xml`, `data_extraction_rules.xml`, `DocumentPrintAdapter.kt`, `WorkingCopyCoordinator.kt`, `LibreDatabase.kt`, `LibreApplication.kt`): `allowBackup="false"` 및 클라우드 백업/기기 전송 제외 규칙 추가, 인쇄 종료 시 `onFinish()`에서 PDF 삭제, 세션 정상 종료 시 `print_spool`/`compare_cache`/작업 사본 디렉터리 정리, 앱 시작 시 `cleanupStaleTempArtifacts()`로 잔여 임시파일·`.origin_write_backups`·고아 세션 정리(복구 세션·`conflicts/` 보존).
    4. **외부 `file://` + `BROWSABLE` 제거 및 Intent 런타임 검증** (`AndroidManifest.xml`, `DocumentIntentValidator.kt`, `DocumentActivity.kt`): `DocumentActivity` 외부 `VIEW` 필터에서 `BROWSABLE`·`file://` 제거(`content://`만 허용), 런타임에서 프로세스 전용 내부 실행 토큰(또는 Recents 복원) + 정규화 경로 화이트리스트(`local_documents/`, `working_sessions/conflicts/`)를 검증해 `databases/`·`shared_prefs/`·작업 세션 접근 및 경로 탐색 차단.
    5. **`MacroExecutionPolicy.TRUSTED_ONLY` 강제** (`EditorDocumentServicesHandler.kt`, `EditorSecurityDialogs.kt`, `EditorSheetsAndDialogs.kt`, `strings.xml`): `isMacroExecutionAllowed`로 `TRUSTED_ONLY`일 때 `SignatureState.VALID` 문서만 실행 허용(미검증/로컬 서명/무서명 문서 차단 및 UI 버튼 비활성화+경고 문구 표시).
    6. **Zip Bomb 방어 및 선택적 ZIP 해제** (`BoundedZipReader.kt`, `OdfPackage.kt`, `EmbeddedDocumentParser.kt`, `SampleDocumentCreator.kt`, `DocumentSecurityInspector.kt`): 스트리밍 실해제 바이트·엔트리 수 상한 강제 및 중앙 디렉터리 필터링으로 `inspectSecurity`/`scanStarBasicMacros`/`isPasswordSealedArchive`에서 불필요한 대형 미디어 압축 해제 제거.
  - 신규/보강 테스트 +20건: `ViewportControllerTest`(+2), `PerformanceAndStressTest`(+2), `BoundedZipReaderTest`(+4), `DocumentSecurityHardeningTest`(+5), `WorkingCopyCoordinatorTest`(+2), `DocumentIntentValidatorTest`(+4), `EditorViewModelTest`(+1).
- **이번 세션 완료 항목 — 잔여 기타 High 6건 일괄 완료 (2026-12-14, Windows PC, 단위 테스트 252건 통과 — 전체 High 항목 0건 잔여)**
  1. **스낵바 비차단 (`EditorRoute.kt`, `BaseStudioScreen.kt`, `HomeScreen.kt`)**: `sideEffects.collect` 안에서 `showSnackbar`를 직접 suspend 호출하던 구조를 별도 자식 코루틴 `launch`(직전 스낵바 취소·교체)로 분리해 닫기(`FinishDocumentActivity`/`CloseStudio`)·인쇄·파일 피커·문서 이동 이벤트가 스낵바 표시(~4초)에 막히지 않도록 수정(Base "저장 후 닫기" 직후 4초 유령 편집 유실 원천 제거).
  2. **Base 폼 입력 dirty 추적 및 저장 쿼리 DML 실행 가드 (`BaseStudioViewModel.kt`, `BaseFormsAndReportsTabs.kt`, `BaseStudioScreen.kt`, `base-studio/strings.xml`)**: 폼 입력 필드를 로컬 `mutableStateListOf`에서 `BaseStudioUiState.Loaded.formFieldDraft` + `UpdateFormField`로 상태 호이스팅해 미제출 폼 입력도 뒤로가기 확인 다이얼로그에 감지되며, "저장 후 닫기"/저장 시 자동 반영(원본 복구 시 dirty 해제). `LoadSavedQuery`는 `isReadOnlySelectSql`로 단일 순수 `SELECT`만 즉시 실행하고 `INSERT`/`UPDATE`/`DELETE`/`CREATE`/다중 문은 편집기에만 로드+안내.
  3. **뒤로가기 저장 중 진행 표시·입력 차단 (`EditorContract.kt`, `EditorPersistence.kt`, `EditorViewModel.kt`, `EditorScreen.kt`, `editor-shell/strings.xml`)**: `EditorUiState.isClosing`을 도입해 뒤로가기 저장·종료 중 중복 백/편집 인텐트를 차단하고 전체 화면 포인터 소비 스크림 + `CircularProgressIndicator`("저장 후 문서를 닫는 중…") 표시(저장 실패 시 즉시 `isClosing = false`로 복구).
  4. **외부 디스플레이 레이저·판서 레터박스 정합 (`ExternalSlideDisplay.kt`)**: `computeLetterboxedSlideBounds`·`mapNormalizedPointToSlideBounds`로 중앙 레터박스 영역(`slideRect`)을 계산해 비트맵·대체 텍스트·잉크 스트로크·레이저 좌표를 동일 영역 기준으로 매핑하고 클리핑.
  5. **발표 중 HDMI 연결 즉시 갱신 (`ImpressSlideshowOverlay.kt`)**: `DisplayListener`에서 새 `ExternalSlidePresentation` 생성 직후 `latestExternalFrame`을 즉시 푸시하고 `externalPresentationGeneration`·`isLaserActive`·`activeInkColorHex`·`slideAspectRatio`를 `LaunchedEffect` 키에 포함해 연결 직후 빈 화면 제거.
  6. **슬라이드 전환 시간 슬라이더 드래그 디바운스 (`ImpressDrawDeckPanels.kt`)**: 드래그 중 로컬 `sliderDurationDraft`만 `0.1s` 스냅 갱신(`snapTransitionDurationSec`)하고 `onValueChangeFinished`에서 실제로 값이 바뀐 경우(`shouldCommitTransitionDuration`)에만 1회 `onApplyTransition` 호출.
  - 신규 테스트 +5건: `EditorViewModelTest`(+1), `BaseStudioViewModelTest`(+2), `SlideGestureMathTest`(+2).
- **이번 세션 완료 항목 — Medium 항목 일괄 수정 + 인스펙터 덱 공통화 리팩터링 (2026-12-14, Windows PC, 단위 테스트 264건 통과)**
  1. **인스펙터 덱 3중 복제 공통화 (`SharedInspectorDecks.kt`, `WriterInspectorDecks.kt`, `CalcInspectorDecks.kt`, `CalcDataAndStylesDecks.kt`, `ImpressDrawInspectorDecks.kt`, `ImpressDrawDeckPanels.kt`, `WriterReviewDecks.kt`·`CalcReviewDecks.kt` 삭제)**: `SuiteInspectorScaffold`, `inspectorZoomSection`, `inspectorEngineModeItem`, `inspectorPartsSection`, `SharedStylesDeck`, `SharedCommentsDeck`, `SharedTrackChangesDeck`(`TrackChangesDeckMode`)로 통합해 중복 파일 2종 삭제 및 순 **532줄 감축**(공개 API·Preview 유지).
  2. **비-ODF 암호화 실패 롤백 (`WorkingCopyCoordinator.applyPasswordProtectionAndSave`, `EditorPersistence.encryptAndSave`)**: ODF 확장자 사전 검증 + 저장 실패 시 `sealingPasswords` 이전 상태 복원으로 `.docx`/`.xlsx` 등의 후속 일반 저장이 깨지지 않도록 수정.
  3. **복구 크래시 루프 차단 (`WorkingCopyCoordinator.acquireAndOpenSession`)**: 네이티브 크래시로 `STATE_OPENING`에 잔류한 저널이나 비-암호 로드 실패 복구본을 격리(`STATE_CLOSED_CLEAN` + 세션 디렉터리 삭제)하고 원본에서 새 작업 사본으로 자동 폴백.
  4. **WebDAV URL 인코딩·재시도 분류·API 26–30 가드 (`WebDavSyncEngine.kt`, `WebDavSyncWorker.kt`)**: `buildRemoteUrl`·`buildConflictRemoteUrl` RFC-3986 UTF-8 세그먼트 인코딩(이중 인코딩 방지), `WebDavHttpException` + `isPermanentWebDavFailure`(401/403/404 등 영구 4xx 및 5회 초과 시 `Result.failure()`, 408/429/5xx만 재시도), API 31+(`Build.VERSION_CODES.S`)에서만 `.setExpedited(...)` 적용.
  5. **SAF 영구 권한 읽기 폴백 및 해제 (`HomeScreen.kt`, `DocumentOriginConnector.kt`, `RecentDocumentsStore.kt`, `WorkingCopyCoordinator.kt`)**: 읽기 전용 SAF 문서에서 `READ|WRITE` 실패 시 `READ` 권한으로 폴백하고, 최근 문서 삭제(`remove`/`removeRecent`) 시 `releasePersistableUriPermission` 호출.
  6. **WebDAV Keystore 복구 및 예외 보호 (`WebDavCredentialStore.kt`, `HomeViewModel.kt`)**: 키 무효화(`GeneralSecurityException`/`ProviderException`) 시 `KEY_ALIAS` 재생성 1회 자동 복구 + `HomeViewModel`에서 예외 크래시 대신 `ShowErrorMessage` 발행.
  7. **Room 업그레이드 파괴 마이그레이션 차단 (`DataModule.kt`)**: `fallbackToDestructiveMigration` → `fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)`로 변경해 예기치 않은 스키마 업그레이드 시 복구 저널 무음 삭제 방지.
  8. **엔진 호출 취소 전파 및 이벤트 버퍼 확장 (`LokCommandDispatcher.kt`, `DefaultLokEngineGateway.kt`)**: 호출자 코루틴 `CancellationException` 시 대기 중인 큐 작업 즉시 취소·제거, `_events` `extraBufferCapacity` `128 → 512`.
  9. **Base Studio 한글 SQL 식별자 및 메인 스레드 오프로드 (`OdbSqlEngine.kt`, `BaseStudioViewModel.kt`)**: `sanitizeSqlIdentifier` + `[\p{L}_][\p{L}\p{N}_]*`로 한글·유니코드 테이블/열명 DDL·DML 전 구간 지원, `@DefaultDispatcher` 주입으로 SQL 실행을 메인 스레드 밖에서 비동기 처리(동시 편집 스냅샷 가드 포함).
  10. **Calc 함수 마법사 수식 결합 (`CalcFormulaBar.kt`)**: `=A1` 상태에서 함수 삽입 시 `=A1SUM(` 대신 `=A1+SUM(` 생성(연산자·구분자로 끝날 때만 직접 결합).
  11. **StarMath 커서 위치 추적 (`StarMathEditorPanel.kt`, `InPlaceOleContextualBar.kt`, `EditorContract.kt`, `EditorPresentationHandler.kt`, `EditorAdaptiveWorkspace.kt`, `EditorBottomChrome.kt`)**: `TextFieldValue` + `EditorIntent.UpdateStarMathCursor`로 실제 캐럿 위치에 기호 토큰 삽입.
  12. **슬라이드쇼 화면 꺼짐 방지 및 리모컨/키보드 탐색 (`ImpressSlideshowOverlay.kt`, `SlideshowStage.kt`, `SlideGestureMath.kt`)**: `FLAG_KEEP_SCREEN_ON` 수명 주기 관리(기존 플래그 보존) + `SlideGestureMath.remoteKeyAction`(Page/Volume/Escape 항상 활성, Space/Enter/방향키/Del은 발표자 노트 미포커스 시 활성).
  - 신규/보강 테스트 +12건(잠재 `HomeViewModelTest.kt` `findRecoverableSessionIds()` 누락 수정 포함): `HomeViewModelTest`(+2), `WorkingCopyCoordinatorTest`(+3), `Milestone6DataServicesTest`(+1), `OdbSqlEngineTest`(+1), `LokCommandDispatcherTest`(+1), `BaseStudioViewModelTest`(+1), `SlideGestureMathTest`(+1), `EditorViewModelTest`(+2), `CalcFormulaHelperTest` 보강.
- **이번 세션 완료 항목 — 잔여 미사용 코드 5건 정리 (2026-12-14, Windows PC, 단위 테스트 255건 통과)**
  1. **도달 불가 `EmbeddedPartEditor` 제거 (`core/lok-engine`)**: `EmbeddedPartEditor.kt`·`EmbeddedPartEditorTest.kt` 삭제 및 `DefaultLokEngineGateway.applyEmbeddedPartCommand` 제거(`EMBEDDED_PREVIEW_ENGINE`은 항상 읽기 전용); `DefaultLokEngineGatewayTest`는 실제 Full LOK Impress 슬라이드 추가/삭제 파트 갱신 검증으로 전환.
  2. **1:1 위임 래퍼 `JsDialogParser` 제거 (`core/jsdialog-compose`)**: `JsDialogParser.kt`·`JsDialogParserTest.kt` 삭제, 고유 테스트 케이스(`malformed JSON`, `sidebar` colorpicker/switch 병합)를 `core/common/JsDialogJsonDecoderTest.kt`로 이관.
  3. **미사용 `OdbArchiveInspector` 제거 (`core/data`)**: `SampleDocumentCreator.kt`에서 제거하고 `WorkingCopyCoordinatorTest`가 실 프로덕션 `OdbDatabaseRepository.openDatabase`로 `.odb` 샘플을 검증하도록 전환.
  4. **미연결 `WebDavSyncEngine.syncWorkingCopy`/`WebDavSyncResult`/`downloadFile` 정리 (`core/data`)**: `WebDavSyncEngine`을 `object`로 단순화하고 `uploadWithConflictCheck`를 추출해 `WebDavSyncWorker.doWork()`와 `Milestone6DataServicesTest`에 직접 연결.
  5. **미사용 `EditorIntent.SendDocumentLongPress` 제거 (`feature/editor-shell`)**: `EditorContract.kt`·`EditorCanvasInputHandler.kt`에서 제거하고 `EditorViewModelTest`를 현행 `SendDocumentLongPressDrag(START)` 경로로 갱신.
- **직전 세션 완료 항목 — 전체 재점검 후 데이터 손실 4건 수정 (2026-12-06, 단위 테스트 202건 통과)**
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
  - **보류 패치 없음.** 아래는 2026-12-06 전체 재점검(모듈 6개 묶음 병렬 검토 + High 이상 직접 재확인)에서 나온 **잔여 미수정 항목**입니다. ✔=코드로 직접 재확인, ○=검토 근거 있음, △=실기기·엔진 버전 의존.
  - **캔버스 High**: ~~전 항목 완료~~ — ~~✔ Calc 헤더 터치 막힘~~ **✅ 2026-12-14**, ~~✔ 문서 크기 변경 시 스크롤 초기화~~ **✅ 2026-12-07**, ~~✔ 하드웨어 키보드 데드키/AltGr~~ **✅ 2026-12-07**, ~~✔ 툴바·단축키 줌 타일 미갱신~~ **✅ 2026-12-07**, ~~✔ API 26~28 `wrapHardwareBuffer` 미지원~~ **✅ 2026-12-14**, ~~○ Calc 헤더 1행·A열 겹침(뷰포트 인셋)~~ **✅ 2026-12-14**, ~~○ 타일 twip 폭 반올림 누적 드리프트~~ **✅ 2026-12-14**, ~~○ 타일 캐시 96칸 < QHD 그리드~~ **✅ 2026-12-14**.
  - **보안 High**: ~~전 항목 완료~~ — ~~✔ 문서 내부 `trusted="true"` 위조·X.509 체인 미검증~~ **✅ 2026-12-14**, ~~✔ `content.xml`만 암호화·PBKDF2 10,000회~~ **✅ 2026-12-14**, ~~✔ `allowBackup` 백업 규칙 부재·임시파일 미삭제~~ **✅ 2026-12-14**, ~~✔ `file://`+`BROWSABLE` 노출~~ **✅ 2026-12-14**, ~~○ `MacroExecutionPolicy.TRUSTED_ONLY` 미적용~~ **✅ 2026-12-14**, ~~○ ZIP 3회 무제한 메모리 해제~~ **✅ 2026-12-14**.
  - **기타 High**: ~~전 항목 완료~~ — ~~○ 스낵바 닫기·인쇄 이벤트 차단(`EditorRoute`/Base/홈)~~ **✅ 2026-12-14**, ~~○ Base 폼 dirty 누락·저장 쿼리 DML 즉시 실행~~ **✅ 2026-12-14**, ~~○ 뒤로가기 저장 진행 표시·입력 차단 부재~~ **✅ 2026-12-14**, ~~✔ 외부 디스플레이 레이저·판서 레터박스 무시~~ **✅ 2026-12-14**, ~~✔ 발표 중 HDMI 연결 시 빈 화면~~ **✅ 2026-12-14**, ~~✔ 전환 시간 슬라이더 프레임마다 UNO 전송~~ **✅ 2026-12-14**, ~~○ `AHardwareBuffer` 참조 획득 누락~~ **✅ 2026-12-14**, ~~○ Full LOK 문서 구조 Embedded 파서 의존~~ **✅ 2026-12-14**.
  - **Full LOK 번들 ABI 정합성**: ~~✔ `paintPartTile`에 `nMode` 누락~~ **✅ 2026-12-14 수정(`libreoffice-26.2.7.3` 고정, `paintPartTile` `nMode=0`, `LOK_EXT_TEXTINPUT_END=2`, `26.2.7.3` `sendDialogEvent` 슬롯·`CALLBACK_JSDIALOG=46` 정렬 및 `static_assert` 가드 추가)**. *(참고: `libreoffice-26.2.7.3`은 `master`와 달리 Office/Document vtable에 `sendDialogEvent`와 `LOK_CALLBACK_JSDIALOG=46`이 존재하므로, 향후 `26.8+`/`master`로 엔진을 올릴 때는 반드시 해당 태그의 `LibreOfficeKit.h`와 재대조할 것.)*
  - **Medium 요약**: ~~비 ODF 암호화 세션 저장 실패~~ **✅ 2026-12-14**, ~~복구 크래시 루프 원본 복귀 불가~~ **✅ 2026-12-14**, ~~WebDAV URL 미인코딩·영구 오류 무한 재시도·API 26–30 expedited 실패~~ **✅ 2026-12-14**, ~~SAF 영구 권한 미반환/읽기 폴백 없음~~ **✅ 2026-12-14**, ~~한글 테이블·열 이름 `__` 변환~~ **✅ 2026-12-14**, ~~대형 테이블 SQL 메인 스레드 실행~~ **✅ 2026-12-14**, ~~WebDAV Keystore 저장 실패 크래시~~ **✅ 2026-12-14**, ~~엔진 호출 취소 미전파·이벤트 버퍼 128~~ **✅ 2026-12-14**, ~~함수 마법사 `=A1SUM(`~~ **✅ 2026-12-14**, ~~StarMath 커서 위치 미추적~~ **✅ 2026-12-14**, ~~발표 중 화면 꺼짐·리모컨 키 미처리~~ **✅ 2026-12-14**. **잔여(엔진 버전·실기기 확인 의존 △)**: Calc·Impress 주석 덱 Writer 전용 UNO 호환 확인(△), `.uno:MovePage` 업스트림 지원 여부 확인(△).
  - **리팩터링**: ~~인스펙터 덱(주석·변경 추적·스타일·탭 틀) 3중 복제~~ **✅ 2026-12-14 `SharedInspectorDecks.kt` 공통화(-532줄, `WriterReviewDecks.kt`·`CalcReviewDecks.kt` 삭제)**, ~~Room `fallbackToDestructiveMigration`~~ **✅ 2026-12-14 `fallbackToDestructiveMigrationOnDowngrade` 전환**, ~~미사용 코드(`EmbeddedPartEditor`, `JsDialogParser`, `OdbArchiveInspector`, 미연결 `syncWorkingCopy`, `SendDocumentLongPress`)~~ **✅ 2026-12-14 전량 정리 완료**.
  - ⑮ 관련: `ImpressSlideshowOverlay.kt`만 518줄(본체 Composable 하나가 389줄)로 목표(≤500)를 약간 초과.
  - ⑮ 범위 밖 500줄 초과 파일: `DocumentModels.kt`(714), ~~`LokInputConnection.kt`(630)~~ **✅ R4 3분할**, `ImpressSlideSorter.kt`(621), ~~`CalcHeadersOverlay.kt`(610)~~ **✅ R4 3분할**, ~~`WorkingCopyCoordinator.kt`(532)~~ **✅ R4 4협력자 분할** — 잔여 2개는 필요 시 후속 분할.
  - 메뉴 열림 상태(`showExportMenu`/`showMoreMenu`)는 `EditorTopBar` 내부로 옮겨져 슬라이드쇼 종료 후 닫힌 상태로 돌아옴(그 외 다이얼로그 상태는 기존처럼 유지).
  - **⑭ 잔여 과제 유지**: WebDAV 백그라운드 업로드 ETag 미전달, `ShowError.detail` 영문 원문, 다크 모드 페이지 색, `values-en` 부재, 범위 밖 하드코딩 색·문자열.
  - **⑭ 관련 실기기 미검증**: `HiltWorkerFactory`로 `WebDavSyncWorker` 생성(on-demand WorkManager 초기화), 다크 모드에서 캔버스 데스크/플레이스홀더 색 전환.
  - **실기기 미검증 (묶음 1~3)**: Full LOK 전 경로(교정된 함수 테이블, 암호 콜백, stride/BGRA, 슬라이드쇼 `paintPartTile` 이미지, `user/fonts` 적재), 키보드 표시 시 캐럿 스크롤, 가로 폰 레이아웃, 외부 디스플레이 출력, Keystore 키 생성, SAF `ContentResolverWriteTarget`·스와이프 복구·`configChanges`·`intoExisting`, `setTextSelection`/`setGraphicSelection`·`restartInput` 후 조합.
  - **알려진 잔여 위험(후속 과제)**: (a) 뒤로가기 저장(`flushAndCloseSession`)은 충돌 검사 없이 원본을 덮어씀, (b) Drive류 프로바이더의 비동기 타임스탬프 갱신 시 허위 충돌 가능성, (c) `onCleared()` 시점 진행 중 네이티브 저장과 백그라운드 해제의 동시 실행 가능성, ~~(d) `working_sessions/.origin_write_backups/` 잔존 정리 로직 없음~~ **✅ 2026-12-14 정리 완료**, (e) 도형 핸들 드래그 중 리사이즈 미리보기 없음, (f) 조합 확정 대기 중 크롬 인텐트 최대 한 프레임 지연, ~~(g) 미사용 `EditorIntent.SendDocumentLongPress` 호환 유지~~ **✅ 2026-12-14 제거**, (h) **JSDialog**: 고정 버전 `libreoffice-26.2.7.3`에서 `LOK_CALLBACK_JSDIALOG = 46`과 `sendDialogEvent` 슬롯이 연결됨(단, `26.8+`/`master`에서는 슬롯이 제거돼 업그레이드 시 재대조 필요, 실기기 JSDialog 미검증), (i) 앱 자체 암호화 형식(AES-256-GCM, 전 엔트리 `*.enc`)은 LibreOffice 데스크톱과 비호환 — 앱 안에서만 열림, (j) 서명은 이후 편집·재저장 시 사라짐, (k) 새로 가져온 글꼴은 앱 재실행 후 적용, (l) WebDAV 동기화는 기기 내 `file://` 문서만(SAF 미지원), Keystore 초기화 시 암호 재입력 필요, (m) Embedded 미리보기는 편집 불가(의도된 동작).
  - **로컬 빌드 기본 정책 (`GEMINI.md` 5절)**: 디버그 APK 생략, Release APK만 스크립트로 생성 후 데몬·캐시 정리.
- **다음 PC 첫 작업 지시서**
  - `git pull --ff-only origin main` 후 `.\gradlew.bat verifyModuleDependencies :core:model:test testDebugUnitTest :app:hiltJavaCompileDebug --no-daemon`으로 **55개 스위트 · 393건** 통과를 확인하세요. (Windows에서 저장소 경로에 한글이 있으면 ASCII 경로의 정션에서 빌드)
  - **프로젝트 현황**: 마일스톤 1~7, Full LibreOfficeKit `26.2.7.3` 통합 및 에뮬레이터 스모크 테스트, 전체 코드 재점검 묶음 R1~R4, 실기기 검은 화면 깨짐 수정(ADR-04), MS Office/LibreOffice 전 형식 생성·다른 이름으로 저장, 데스크톱 LibreOffice 메뉴바/JSDialog 확장(45개 스위트 · 337건) 및 빌드 스크립트 고유 파일명·`virtiofs` 안전 게시(`dd bs=4M`) 개선까지 완료되었습니다.
  - **선택적 후속 과제**:
    - 실기기 확인 포인트 검증: 빠른 스크롤/키보드 개폐/백그라운드 복귀 시 검은 화면 재발 여부, `.docx`/`.xlsx`/`.pptx` 생성·편집·저장 및 다른 이름으로 저장(`.doc`/`.xls`/`.ppt`/`.odt`/`.ods`/`.odp`/`.pdf`) 호환성, 데스크톱 메뉴바·JSDialog 동작.
    - *(최신 서명 Full-LOK Release APK는 ARM64 Linux VM에서 `6868455` 기준 빌드 완료: `dist-apk/LibreProject-1.0.0-android-release-20261215-043144-6868455.apk`, SHA-256 `6f10ede1...`)*
---

## [전체 분석 통합 리포트 (2026-12-22)]

> 제미나이가 시작하고 클로드가 완료한 분석. 기준 코드는 `51a8fe9`. **아래 항목은 모두 미수정 상태**이며, 고친 묶음은 제목에 ✅와 커밋을 적는다.
>
> - **확정**: 코드 경로를 확인함. **◎**: 확정 항목 중 두 번 확인한 것. **추정**: 코드만으로는 단정할 수 없음.
> - "원본"은 LibreOffice 태그 `libreoffice-26.2.7.3`의 소스를 뜻한다.
>
> **구성**: R10~R13 결함 → 새로 찾은 결함(R10-14~17, R12-17) → R14 구조 정리(A 추상화 · D 중복 · F 파일 분리) → E 고도화 → N 기능 아이디어 → 권장 작업 순서 → 보고서 정정 → 사용자 결정 항목

### 공통 원인

1. **가짜 게이트웨이 테스트의 한계**: 테스트가 "명령을 보냈는지"만 확인해 명령 이름·인자 이름·JSON 타입이 틀려도 통과한다. 실제와 다른 값을 고정한 테스트도 있다(R10-2, R10-5, R11-2).
2. **엔진 상태를 읽지 않고 UI가 추측함**: 숨김·보호·열 너비·틀 고정·보기 모드·수식 내용을 앱이 임의로 기억한다.
3. **실패가 사용자에게 보이지 않음**: WebDAV 실패, 매크로 미실행, 체크포인트 실패가 성공처럼 표시되거나 조용히 끝난다.

### 묶음 R10 — 엔진 명령 계약·데이터 손실 (최우선)

> R10-14~17과 R10-4의 해결 방법은 아래 "재분석에서 새로 찾은 결함"에 있다.

| # | 심각도 | 위치 | 문제 | 수정 방향 | 상태 |
|---|---|---|---|---|---|
| 1 | 높음 | `LokJson.kt:32, 41` | `"double"`·`"unsigned long"`은 원본 `JsonToPropertyValues`에 없는 타입이라 값이 비어 전달됨. 글꼴 크기(`WriterFormattingBar.kt:298`), 열 너비·행 높이(`EditorCalcHandler.kt:216, 220`), Draw 레이어 전환(`EditorPresentationHandler.kt:297`)에 영향 | `Float64`→`"float"`, `UnsignedInt32`→`"uint32"` | ✅ 수정 완료 (2026-12-22) |
| 2 | 높음 | `EditorCalcHandler.kt:216` | 열 너비 인자가 `Width`인데 원본 이름은 `ColumnWidth`. 1번만 고쳐서는 동작하지 않음 | 이름 변경, `EditorViewModelTest.kt:697`도 수정 | ✅ 수정 완료 (2026-12-22) |
| 3 | 높음 | `EditorCalcHandler.kt:79-101` | 시트 이동·복제가 `DocName=""`만 보내 엔진이 "새 문서로"로 해석. 이동은 새 문서로 옮긴 뒤 **원본 시트를 삭제하는 경로**. 오른쪽 이동 인덱스도 하나 모자람 | `UseCurrentDocument=true` 추가. 이동 `Index = if (to > from) to + 2 else to + 1`, 복제 `+2`는 유지 | ✅ 수정 완료 (2026-12-22) |
| 4 | 높음 | `EditorPresentationHandler.kt:393-420` | StarMath "적용"이 `COMMITTED`만 보내는데 원본은 이 단계의 텍스트를 버림. 화면은 적용된 것처럼 표시. 기존 수식을 읽지 않아 다른 수식을 열어도 이전 내용이 남음 | 수식 창을 대상으로 하는 경로를 따로 설계하고 기존 마크업을 읽어 채움. **`COMPOSING`만 추가하지 말 것**: 포커스가 본문이면 `SelectAll` 뒤 본문 전체가 바뀔 수 있음(추정) | ✅ 수정 완료 (2026-12-22). 문서 안 기존 수식은 읽는 API가 없어 안내로 대신함 |
| 5 | 중간 | `EditorCalcHandler.kt:227-280`, `DocumentModels.kt:223-224` | `.uno:FreezePanesFirstRow`/`FirstColumn`은 원본에 없음. UI만 "고정됨"이 되고, 이어서 "해제"를 누르면 오히려 고정됨. 1행에서는 `coerceAtLeast(1)` 때문에 행 수도 틀림 | `FreezePanesRow`/`FreezePanesColumn`(`Index`) 사용, 엔진 상태로 동기화, `EditorViewModelTest.kt:1627-1630` 수정 | ✅ 수정 완료 (2026-12-22) |
| 6 | 중간 | `EditorDocumentServicesHandler.kt:53-61` | `.uno:RunMacro`는 인자가 없고 선택 대화상자를 여는 명령. 지정한 매크로가 실행되지 않는데 "실행됨"으로 안내 | ~~스크립트 URL 실행 경로로 교체~~(번들에 실행 부품이 없어 불가능). `ALWAYS_DIALOG`에 추가하고 "지원하지 않음"으로 안내 | ✅ 수정 완료 (2026-12-22) |
| 7 | 중간 | `EditorPersistence.kt:383-398, 415-435` | "다른 이름으로 저장" 중에 입력한 내용이 `hasUnsavedChanges=false`로 닫히며 사라짐 | 내보내기 전후 `editTracker.snapshot()` 비교 또는 입력 차단 | ✅ 수정 완료 (2026-12-22) |
| 8 | 높음 | `BaseStudioViewModel.kt:260-271, 300-310` | Base 폼에 입력하고 "레코드 저장" 없이 레코드·폼을 바꾸면 초안이 경고 없이 사라짐. 표 변경·SQL 실행도 같음 | 해당 인텐트 앞에서 `commitPendingFormDraft` 호출 | ✅ 수정 완료 (2026-12-22) |
| 9 | 높음 | `BaseStudioViewModel.kt:420-432`, `OdbDatabaseRepository.kt:180-201` | 원본 수정 시각을 기록만 하고 비교하지 않아, 다른 곳에서 바뀐 `.odb`의 표·쿼리를 덮어씀 | 에디터처럼 저장·복구 전에 충돌 검사 | ✅ 수정 완료 (2026-12-22) |
| 10 | 높음 | `HomeScreen.kt:431, 701`, `RecentDocumentsStore.kt:53` | 앱에서 만든 문서(`local_documents/`)를 최근 목록에서 제거하면 파일은 남지만 앱에서 다시 열 방법이 없음 | 내부 문서 목록 제공, 또는 제거 전 내보내기·삭제 확인 | ✅ 수정 완료 (2026-12-22) |
| 11 | 높음 | `DocumentActivity.kt:89-109` | A를 연 창에서 B로 다른 이름 저장한 뒤 홈에서 A를 열면, 같은 창으로 인텐트가 되돌아와 `onNewIntent`가 반복될 수 있음 | 전달 인텐트에 `FLAG_ACTIVITY_MULTIPLE_TASK` 추가 | ✅ 수정 완료 (2026-12-22) |
| 12 | 중간 | `DocumentActivity.kt:127-133` | 다른 이름 저장 대상이 다른 창에서 열려 있어도 `claim` 결과를 무시해 두 창이 같은 원본에 씀 | 저장 전 레지스트리 확인 후 거절 | ✅ 수정 완료 (2026-12-22) |
| 13 | 중간 | `EditorRoute.kt:85-163`, `EditorPersistence.kt:159` | 파일 선택 중 프로세스가 종료되면, 복원 직후 세션이 없어 저장·이미지 삽입·비교 요청이 조용히 사라짐 | 세션이 준비될 때까지 요청 보관 | ✅ 수정 완료 (2026-12-22) |

**R10의 핵심 작업은 UNO 계약 테스트다.** 명령 이름·인자 이름·JSON 타입을 원본 `.sdi`에서 뽑은 표와 대조하는 단위 테스트를 먼저 두면 1·2·5·6번 같은 결함이 다시 생기는 것을 막을 수 있다. 3번은 인자 이름이 맞고 값과 누락이 문제라 이 테스트로 막지 못하므로 빌더 단위 테스트(A2)를 따로 둔다.

### 묶음 R11 — 엔진 상태 읽기·댓글·Calc 눈금

| # | 심각도 | 위치 | 문제 | 수정 방향 | 상태 |
|---|---|---|---|---|---|
| 1 | 높음 | `DefaultLokEngineGateway.kt:834-848, 872-881` | `getPartInfo`를 호출하지 않아 항상 "보임·보호 안 됨". 숨긴 슬라이드를 다시 표시하거나 시트 보호를 해제하는 명령이 나가지 않고, 숨긴 슬라이드도 슬라이드쇼에 나옴 | `getPartInfo` JNI 연결, Hide/Show/Protect 뒤 파트 갱신. 탭 색은 별도 경로 필요. 암호 걸린 시트는 엔진이 대화상자를 열므로 따로 처리 | ✅ 수정 완료 (2026-12-22, 보호 설정·탭 색은 엔진 한계로 제외) |
| 2 | 높음 | `LokCommentCallbackParser.kt:72` | Writer 댓글 본문은 `html` 필드로만 오는데 `text`만 읽어 빈 칸으로 표시됨 | `html`을 평문으로 변환, `DefaultLokEngineGatewayTest.kt:385` 부근 페이로드를 실제 형식으로 교체 | ✅ 수정 완료 (2026-12-22) |
| 3 | 중간 | `LokCommentCallbackParser.kt:31-44, 85` | Calc(`cellRange`+`tab`)·Impress(`rectangle`+`parthash`)의 위치 정보를 읽지 않아 댓글 핀이 표시되지 않음. Impress/Draw 기존 댓글은 `comments`가 배열이 아닌 객체라 목록도 비어 있음 | 형식별 파싱과 **파트 필터를 함께** 추가(필터가 없으면 다른 시트·슬라이드에 핀이 번짐) | ✅ 수정 완료 (2026-12-22) |
| 4 | 높음 | `EditorCalcHandler.kt:203-213`, `CalcHeadersOverlay.kt:72-76` | 파일의 실제 열 너비·행 높이를 읽지 않고 시트별로 나누지도 않음. 머리글을 누르면 다른 열·행이 선택될 수 있음 | 열기·시트 전환·콜백 33·Undo 때 `.uno:SheetGeometryData`를 조회해 시트별 저장. `.uno:ViewRowColumnHeaders`의 `size`는 twip이 아니라 현재 배율의 누적 픽셀이므로 주의 | ✅ 수정 완료 (2026-12-22) |
| 5 | 중간 | `CalcHeadersDrawer.kt:123-158` | 틀 고정이 선만 그리고 내용은 스크롤됨 | 고정 영역 타일을 따로 그림 | ✅ 수정 완료 (2026-12-22) |
| 6 | 중간 | `DocumentTiledSurface.kt:573-588` | Calc 셀을 두 번 누르면 셀 편집이 아니라 확대됨 | 읽기 전용이 아닌 Calc는 `onDocumentDoubleTap`으로 전달 | ✅ 수정 완료 (2026-12-22) |
| 7 | 중간 | `LibreInputHostView.kt:154-156` | 커서 위치를 항상 0으로 알리면서 `CAP_SENTENCES`를 켜, 영문 단어마다 대문자가 될 수 있음 | 플래그 제거 또는 `getCursorCapsMode` 재정의 | ✅ 수정 완료 (2026-12-22) |
| 8 | 중간 | `EditorPresentationHandler.kt:341-379` | 노트·마스터 보기에서 기본 보기로 돌아오는 명령이 없고, 그 상태로 슬라이드쇼가 시작됨 | 보기 모드를 상태로 관리하고 시작 전 기본 보기로 복귀 | ✅ 수정 완료 (2026-12-22) |

### 묶음 R12 — 데이터·보안·WebDAV·Base

> R12-17과 R12-10 보충 내용은 아래 "재분석에서 새로 찾은 결함"에 있다.

| # | 심각도 | 위치 | 문제 | 수정 방향 | 상태 |
|---|---|---|---|---|---|
| 1 | 높음 | `DocumentSecurityInspector.kt:822-836` | 패키지 항목의 C14N `Transform`을 무시하고 원본 바이트를 해시. 데스크톱 LibreOffice로 정상 서명한 ODF가 "변조됨"으로 표시될 것으로 보임 | 패키지 항목에도 C14N 적용, 모르는 Transform은 실패 처리, 실제 서명 파일로 테스트 추가 | ✅ 수정 완료 (2026-12-22) |
| 2 | 중간 | `EditorSecurityDialogs.kt:183, 317` | 목록 키가 `serialHex`·`scriptUri`뿐이라 같은 인증서로 두 번 서명한 문서 등에서 키 중복으로 크래시 가능 | 키에 인덱스 포함 | ✅ 수정 완료 (2026-12-22) |
| 3 | 중간 | `DocumentSecurityInspector.kt:795-838, 864-913` | 서명 범위를 전체 서명의 합집합으로 계산. 빈 `SignatureValue`는 `INVALID`가 아니라 `UNTRUSTED_CERT`. 인증서 순서가 뒤바뀐 정상 서명은 실패 | 서명별로 범위 계산, 빈 값은 `INVALID`, 인증서 체인 정렬 | ✅ 수정 완료 (2026-12-22) |
| 4 | 중간 | `WorkingCopyCoordinator.kt:315-324`, `LibreDatabase.kt:42` | 고정한 문서(Base 제외)를 다시 열면 고정이 풀림 | 충돌 시 `isPinned`를 보존하는 원자 upsert | ✅ 수정 완료 (2026-12-22) |
| 5 | 중간 | `WebDavSyncWorker.kt:125-129` | 계정 단위 고유 작업 이름과 `REPLACE` 때문에 대기 중인 다른 문서 업로드가 취소됨 | 이름에 `remoteUrl` 해시 포함 | ✅ 수정 완료 (2026-12-22) |
| 6 | 중간 | `WebDavSyncWorker.kt:153-163` | 정렬이 고정 우선이라 "가장 최근"이 아닌 고정 문서가 업로드됨 | `lastOpenedEpochMillis` 최댓값으로 선택, 안내에 파일명 표시 | ✅ 수정 완료 (2026-12-22) |
| 7 | 중간 | `WebDavSyncEngine.kt:185-201` | 서버에서 파일이 삭제돼도 `If-Match`를 보내 계속 412로 실패 | 파일이 없으면 `If-Match` 제외, 412는 충돌 사본으로 처리 | ✅ 수정 완료 (2026-12-22) |
| 8 | 중간 | `HomeViewModel.kt:304-310` | 업로드 실패(401·412·평문 차단)가 표시되지 않고 "예약됨"으로 끝남 | `WorkInfo` 관찰, 마지막 동기화 시각 표시 | ✅ 수정 완료 (2026-12-22) |
| 9 | 중간 | `HomeVaultSheets.kt:278`, `WebDavSyncEngine.kt:97-111` | `http://`와 빈 호스트 허용. 업로드 본문 전체를 메모리에 버퍼링. PUT 리다이렉트를 성공으로 오인 | https와 호스트 필수, `setFixedLengthStreamingMode`, PUT은 리다이렉트 끔 | ✅ 수정 완료 (2026-12-22) |
| 10 | 중간 | `HomeViewModel.kt:208-216, 277, 296`, `BaseStudioViewModel.kt:368-413` | 예외 처리 없는 `launch`에서 DataStore·Room 쓰기가 실패하면 앱 종료 | `launchReportingFailure`로 통일 | ✅ 수정 완료 (2026-12-22) |
| 11 | 중간 | `OdbSqlEngine.kt:48-52, 85-88, 160-163, 206-209, 263-266` | `SELECT` 바로 뒤나 열 목록·WHERE 안에서 줄바꿈하면 거절. 큰따옴표 식별자는 `CREATE`에서만 허용돼 만든 표를 조회할 수 없음 | 토크나이저 하나로 통합 | ✅ 수정 완료 (2026-12-22) |
| 12 | 중간 | `OdfPackage.kt:129-134` | `media-type`을 먼저 쓰는 템플릿은 MIME 교체가 안 돼 새 문서가 열리지 않을 수 있음 | 속성 순서와 무관하게 파싱 | ✅ 수정 완료 (2026-12-22) |
| 13 | 낮음 | `LibreDatabase.kt:75-76`, `WorkingCopyCoordinator.kt:186-221` | 닫힌 저널이 계속 쌓임. 편집 없이 종료된 `ACTIVE` 저널이 남아 URI 권한이 해제되지 않음 | 정상 종료 시 삭제, 다시 열 때 정리 | ✅ 수정 완료 (2026-12-22) |
| 14 | 낮음 | `TemplateAndFontVault.kt:176-184`, `FontFamilyNameReader.kt:23-25` | 에디터를 열 때마다 사용자 글꼴 전체를 메모리에 읽음. TTC는 첫 패밀리만 표시 | 헤더만 임의 접근으로 읽기 | ✅ 수정 완료 (2026-12-22) |
| 15 | 낮음 | `OdbDatabaseRepository.kt:102-104, 130-132, 442`, `BaseSqlQueriesTab.kt:76` | 이름의 XML 이스케이프 미복원. 폴더가 다른 동명 쿼리에서 키 중복 크래시, 저장 시 서로 덮어씀 | `XmlText.unescape` 적용, 폴더 경로를 키에 포함 | ✅ 수정 완료 (2026-12-22) |
| 16 | 낮음 | `BaseStudioViewModel.kt:65-71, 162, 530-536, 596` | 바인딩 표가 없는 폼의 초안이 다른 표에 저장될 수 있음. 버려진 SQL 변경을 성공으로 표시. 실패한 체크포인트를 완료로 기록 | 초안에 표 이름을 묶고, 결과 확인 후 상태 갱신 | ✅ 수정 완료 (2026-12-22) |

### 묶음 R13 — 화면·슬라이드쇼·접근성 (✅ 전체 완료 2026-12-22)

> 아래 위치(파일·줄)는 수정 전 기준이다.

- **중간**
  - `ImpressSlideshowOverlay.kt:167-178, 335-348`: 발표 중 폭이 바뀌면(회전·키보드) 외부 화면이 잠시 텍스트로 바뀜. 새 이미지가 준비될 때까지 이전 이미지를 유지한다. (확정)
  - `ImpressSlideshowOverlay.kt:163, 278, 453`: 외부 화면에 폰 크기 이미지를 확대해 씀. 외부 화면 폭으로 따로 렌더한다. (확정)
  - `ImpressSlideshowOverlay.kt:481-531, 537-605`: 폰에서 발표자 화면이 눌리고, 판서를 켜면 이전/다음 버튼이 밀려남. (구조 확정, 정도 추정)
  - `ImpressSlideshowOverlay.kt:137-139`: 노트·판서를 슬라이드 번호로 저장해 순서를 바꾸면 다른 슬라이드에 나옴. `part.hash`를 키로 쓴다. (확정)
  - `ImpressSlideshowOverlay.kt:297-309`: 외부 화면 표시에 실패해도 "출력 중"으로 표시. (확정)
  - `NativeInsertDialogs.kt:86-93, 226-256`: 하이퍼링크 대화상자가 선택한 글자를 URL로 바꿀 수 있음. (추정)
  - `WriterFindReplaceBar.kt:99-107`: Ctrl+F로 열어도 검색창에 포커스가 가지 않음. (확정)
  - `ImpressDrawInspectorDecks.kt:60-65, 124`: Impress/Draw "스타일" 탭이 빈 화면. (확정)
  - `BaseSqlQueriesTab.kt:162-177`, `BaseFormsAndReportsTabs.kt:203-242`: 결과 행 전체를 한 번에 그림. `items(rows)`로 나눈다. (구조 확정, 지연 추정)
  - `BaseTablesTab.kt:264`, `HomeScreen.kt:514-573`, `HomeVaultSheets.kt:217`: 대화상자·시트에 세로 스크롤이 없어 가로 화면이나 키보드가 뜬 상태에서 잘림. (코드 확정)
- **낮음**
  - 입력: 개수 칸을 비울 수 없음(`NativeInsertDialogs.kt:201-205`), `example.com:8080`을 스킴으로 오인(`:65-83`), 새 시트 이름 중복(`CalcSheetTabBar.kt:302`), 함수 마법사가 커서를 무시(`CalcFormulaBar.kt:125-141`), 중복 레이어 이름을 조용히 무시(`ImpressDrawInspectorDecks.kt:205-207`)
  - 슬라이드: 폰 체크박스 미동작(`ImpressSlideSorter.kt:545-558`), 삭제 안내 개수 불일치(`:266, 397`), 드래그 가장자리 스크롤 없음(`:291-352`), 리모컨 키 반복(`ImpressSlideshowOverlay.kt:355`), 외부 화면 선 굵기 고정(`ExternalSlideDisplay.kt:183, 197`)
  - 에디터: 최대 2048² 비트맵을 메인 스레드에서 처리(`PartImageRenderer.kt:61-76`), 연속 탭 직후 이전 파트에 명령 적용 가능(`EditorHandlerSupport.kt:99-116`), 읽기 전용 비교 무반응(`EditorWriterHandler.kt:127`), 이름 상자 목록에 머리글 선택이 쌓임(`EditorCalcHandler.kt:40-51`), 읽기 전용 사유 오표시(`EditorLayout.kt:75-79`)
  - Base: 표 머리글과 행 폭 불일치(`BaseTablesTab.kt:109-151`), 쿼리 템플릿이 `QTY`·`ID`로 고정(`BaseSqlQueriesTab.kt:56-57`), 삭제·WHERE 없는 변경에 확인 없음
  - 문자열·접근성: `"Author"` 하드코딩(`SharedInspectorDecks.kt:346`), 보안 화면 하드코딩(`EditorSecurityDialogs.kt:130, 160`), 홈의 여러 오류가 "문서를 생성하지 못했습니다"로 표시(`HomeScreen.kt:197`), 삭제 아이콘·색 견본·서식 기호에 설명 없음

### 재분석에서 새로 찾은 결함 (해당 묶음에서 함께 수정)

R14 보강 중에 나온 결함이다. 코드와 LibreOffice 원본을 두 번 대조했다.

| # | 심각도 | 위치 | 문제 | 수정 방향 | 상태 |
|---|---|---|---|---|---|
| R10-14 | 높음 | `EditorWriterHandler.kt:126-148`, `UnoDialogPolicy.kt:92` | 문서 비교가 번들에 없는 변경 내용 대화상자를 염(ADR-05 위반). Writer는 차이가 있을 때, Calc는 비교 후 항상. 충돌 해결의 "비교"도 같은 경로 | Writer는 `NoAcceptDialog=true` 추가. Calc는 끄는 인자가 없으므로 비교를 숨김 | ✅ 수정 완료 (2026-12-22) |
| R10-15 | 중간 | `LibreMenuCatalog.kt:121-126`, `CalcInspectorDecks.kt:127-133`, `SharedInspectorDecks.kt:454-532` | Calc 변경 추적 4개(`TrackChanges`, `ShowTrackedChanges`, `AcceptAll…`, `RejectAll…`)는 Writer 전용 명령이라 Calc에서 동작하지 않음 | 우선 Calc에서 숨김. 기록만 살리려면 `TraceChangeMode`를 **반드시 인자와 함께** 보냄(끄면 기록이 삭제되므로 먼저 확인). `ShowChanges`는 대화상자 명령이므로 쓰지 말 것 | ✅ 수정 완료 (2026-12-22), Calc에서 숨김 |
| R10-16 | 중간 | `LibreMenuCatalog.kt:118, 119, 177, 222`, `DrawShapeToolbarStrip.kt:213`, `ImpressDrawDeckPanels.kt:106` | Impress/Draw의 수식 삽입(`InsertObjectStarMath`)과 서식 지우기(`ResetAttributes`)는 Writer/Calc 전용. Math의 "서식 없이 붙여넣기"·"전체 선택"도 해당 명령 없음 | Impress/Draw는 `InsertMath`·`SetDefault` 사용, Math에서는 두 메뉴 숨김 | ✅ 수정 완료 (2026-12-22) |
| R10-17 | 높음 | `lok_bridge_jni.cpp:520-530` | CSV를 옵션 없이 엶. 원본은 LOK에서 CSV 옵션 대화상자를 항상 요청하는데 해당 `.ui`가 번들에 없어 열기가 실패할 수 있음. "CSV로 다른 이름 저장" 뒤 다시 열 때도 같음 | CSV/TSV만 `documentLoadWithOptions`에 `구분자,34,인코딩,1,…,Batch=true` 전달. BOM → UTF-8 → CP949 순으로 판별 | ✅ 수정 완료 (2026-12-22) |
| R10-18 | 중간 | `DrawShapeToolbarStrip.kt`, `ImpressDrawDeckPanels.kt` | (A1 작업 중 발견) "균등 배분"이 보내는 `DistributeSelection`은 원본에서 실행할 수 없는 메뉴 이름이라 동작하지 않음 | `DistributeHorzDistance`·`DistributeVertDistance` 두 항목으로 교체 | ✅ 수정 완료 (2026-12-22) |
| R10-19 | 낮음 | `EditorTopBar.kt`, `LibreMenuCatalog.toolsSection`, `MacroSandboxSheet` 등 | 번들 엔진으로 매크로를 실행할 수 없어(R10-6) 매크로 화면의 정책 선택과 실행 버튼이 쓸모없음 | 메뉴와 화면 제거(B안, 아래 "기존 항목 보충" 참조) | ✅ 수정 완료 (2026-12-22) |
| R10-20 ✅ | 높음 | `lok_bridge_jni.cpp`(타일·`saveAs`), 엔진 `doc_getDocumentType`·`doc_saveAs` | (R10-4 작업 중 발견) 독립 수식 문서(`.odf`)는 엔진이 LOK 문서 종류로 인정하지 않음. 타일을 그리지 못하고 `saveAs`가 항상 실패해 자동 저장도 되지 않음 | (완료) 앱이 `.odf`를 직접 저장하고, 화면은 임시 `.odt`에 담아 그림(ADR-06) | 경로 확정, 증상 추정 |
| R10-21 | 중간 | `DelimitedTextFormat.loadOptions` | (R10-17 작업 중 발견) CSV의 `010…` 전화번호·우편번호 같은 앞자리 0과 16자리 이상 숫자가 숫자로 읽혀, 저장하면 값이 바뀔 수 있음(데스크톱 LibreOffice의 기본 동작과 같음) | 앞자리 0이나 긴 숫자가 있는 열을 찾아 옵션의 열 형식을 "문자"로 지정 | ✅ 수정 완료 (2026-12-22) |
| R10-22 | 중간 | Calc 셀 입력 | (R10-21 작업 중 발견) 열려 있는 시트의 빈 셀에 `010…`을 새로 입력하면 숫자로 바뀌어 앞자리 0이 사라질 수 있음(데스크톱의 기본 동작과 같음). 연락처 CSV에 행을 추가하는 경우가 대표적. 이미 있던 문자 셀을 고치는 것은 해당 없음 | 문자 열의 새 셀에는 문자 형식을 먼저 지정하거나, 숫자만으로 된 `0…` 입력을 문자로 보냄 | ✅ 수정 완료 (2026-12-22) |
| R12-17 | 중간 | `DocumentSecurityInspector.kt:783-791, 828-831` | 서명 대상이 항목당 64MiB나 합계 128MiB를 넘으면 예외가 빈 목록으로 바뀌어 "변조됨"으로 표시 | 스트리밍으로 해시하고, 검사하지 못한 경우를 별도 상태로 표시 | ✅ 수정 완료 (2026-12-22) |

기존 항목 보충:

- **R10-19 매크로 화면 제거 (B안, 2026-12-22 사용자 결정, ✅ 완료)** — 아래는 작업 전에 정리한 범위임
  - **검토한 안**: A 보기 전용, **B 메뉴에서 제거(선택)**, C 그대로 두기. B를 하면 문서에 매크로가 들어 있는지 앱에서 알 수 없게 됨.
  - **제거할 화면**: 더보기 메뉴의 "StarBasic 매크로 샌드박스 (개수)"(`EditorTopBar.kt`), 도구 메뉴 항목(`LibreMenuCatalog.toolsSection`, `LibreMenuAction.OpenMacroSheet`), `MacroSandboxSheet`(`EditorSecurityDialogs.kt`)와 표시 상태 `showMacroSandboxSheet`(`EditorSheetsAndDialogs.kt`, `EditorScreen.kt`)
  - **함께 정리할 코드**: 인텐트 `SetMacroPolicy`·`ApproveAndRunMacro`, 상태 `macroPolicy`·`detectedMacros`, `isMacroExecutionAllowed`, 문서를 열 때의 `scanStarBasicMacros`, 모델 `StarBasicMacroEntry`·`MacroExecutionPolicy`, 설정 `macroPolicyName`, 매크로 문자열. 설정 JSON은 `ignoreUnknownKeys`라 저장된 옛 값이 남아 있어도 읽는 데 문제없음.
  - **남길 것**: `UnoDialogPolicy.ALWAYS_DIALOG`의 `.uno:RunMacro`(엔진으로 보내지 않게 막는 장치). 문서 안의 `Basic/` 파일은 읽거나 지우지 않고 그대로 보존해야 함.
  - **영향**: 도구 메뉴는 Calc의 시트 보호만 남고, 다른 앱에서는 빈 메뉴라 자동으로 사라짐. `LibreMenuCatalogTest`의 메뉴 목록을 고쳐야 함.
  - **고칠 테스트**: `EditorViewModelTest`, `DataSecurityAndBaseR4Test`, `DocumentSecurityHardeningTest`, `Milestone6DataServicesTest`의 매크로 부분. 다른 검증이 섞여 있으므로 테스트를 통째로 지우지 말고 매크로 부분만 뺄 것.
  - **고칠 문서**: `README.md`의 공통 고급 기능·Milestone 6, `ARCHITECTURE.md`의 Q5·Milestone 6에 있는 "매크로 실행" 문구
  - **겹치는 항목**: R12-2의 `scriptUri` 키 중복은 화면과 함께 없어짐. `serialHex`(서명 목록)는 그대로 고쳐야 함.
- **R10-4**: 수식 전체 교체는 `.uno:ConfigName`에 같은 이름의 문자열 인자를 보내면 된다(`smath.sdi:127`, starmath `document.cxx:984-990`). `SelectAll`과 IME 전송은 제거한다. Writer·Calc·Impress에는 없는 명령이라 본문을 덮어쓸 위험이 없다. 문서 안 기존 수식을 읽는 LOK API는 없음을 확인했다. ✅ 수정 완료. (실행 결과는 추정)
- **R12-10**: 에디터에도 같은 문제가 있다. `WorkingCopyCoordinator.kt:407-420`의 `checkpointWorkingCopy`가 Room 쓰기를 감싸지 않아 자동 저장 중 DB 오류로 앱이 종료될 수 있다. 여기부터 `suspendRunCatching`으로 감싼다. ✅ 수정 완료.

### 묶음 R14 — 추상화·중복·리팩토링 (재분석 반영)

> 분석한 제안을 다른 에이전트가 코드와 다시 대조해 정정한 결과다. 줄 수 증감은 모두 추정이다.
>
> **적용 시점 변경**: R14를 맨 뒤에 몰아서 하지 않고, **관련 결함을 고치기 직전에** 한다. 같은 줄을 두 번 고치지 않기 위해서다. 단, 데이터 손실(R10-3·7·8·9)은 구조 정리를 기다리지 않는다.
>
> **커밋 분리**: ① 코드 이동만 → ② 중복 제거 → ③ 동작이 바뀌는 결함 수정.

#### 추상화

| # | 우선 | 내용 | 막거나 돕는 결함 | 주의 |
|---|---|---|---|---|
| A1 ✅ | 높음 | **(완료 2026-12-22)** **UNO 계약표와 테스트**: 원본 `.sdi`에서 명령 이름·지원 앱·인자 이름·타입을 뽑아 테스트 자료로 둔다. 명령 상수, 앱별 메뉴, `LokJson` 타입을 대조하고, `EditorViewModelTest`의 가짜 `postUnoCommand`로 들어온 모든 호출도 대조한다 | R10-1·2·5·6·15·16 | 표는 `core:model`의 `testFixtures`에 둔다(일반 테스트 리소스는 다른 모듈에서 읽을 수 없음). **R10-3·4는 막지 못함.** 차트 명령은 `.sdi`에 없어 예외 목록 필요 |
| A2 ✅ | 중간 | **(완료 2026-12-22, `EngineCommands`·`UnoCommandPolicy`)** **계산이 있는 명령만 빌더로**: 시트 이동·복제·이름 변경, 열 너비·행 높이, 틀 고정, 레이어, 파일 URL 등 약 12종. 기존 `NativeInsertCommands`를 확장한다. 3개 파일에 흩어진 명령 분류 집합 6개는 `effect`·`dialog`·`allowedReadOnly`를 가진 표 하나로 모은다 | R10-2·3·5 | 인자 있는 32종 전체를 옮기면 단순 전달 계층이 됨(ADR-03). `DataSort` 정책을 바꾸면 `ARCHITECTURE.md` 3.3절도 수정 |
| A3 ✅ | 높음 | **(완료 2026-12-22)** **엔진 상태는 엔진에서만 읽기**: ① 이미 오는 `FreezePanesColumn/Row` 상태를 해석하고 추측 갱신 제거 ② `getPartInfo` JNI 연결(숨김·보호·보기 모드) ③ `SheetGeometryData`를 시트별로 저장 | R10-5, R11-1·4·5·8 | ③은 행별로 펼치지 말고 원본처럼 **구간 목록**으로 보관(최대 1,048,576행). `CalcAxisLayoutIndex`도 구간 기반으로 바꿔야 해 별도 작업으로 나눔. 현재 시트 값만 조회됨 |
| A4 ✅ | 중간 | **(완료 2026-12-22)** **실패 보고 통일**: `core:common`에 `CoroutineScope.launchReporting(onFailure, onFinally, block)`을 두고 처리 없는 `launch`를 교체. 홈 12곳, Base 5곳, 에디터 13곳(일부는 이미 내부에서 처리) | R12-10·16, R13 오류 문구 | 취소 예외는 다시 던짐. 효과 타입은 기능별로 유지. 업로드 실패(R12-8)는 `WorkInfo` 관찰이 따로 필요 |
| A5 ✅ | 중간 | **(완료 2026-12-22)** **작업 사본 공통 부품**: 최근 문서 등록과 권한 해제를 `RecentDocumentsStore`로 모으고, 원본별 대기 작업만 작은 `internal` 클래스로 추출. 최근 목록 확인 3곳은 DAO 단건 조회로 변경 | R12-4·13 | `WorkingCopyCoordinator`와 `OdbWorkingCopyStore`는 잠금 단위와 파일 형식이 달라 **합치지 않음**. 정상 닫기가 아닌 격리·열기 취소에서는 권한을 해제하면 안 됨 |

#### 중복

| # | 우선 | 중복 내용 | 합칠 곳 | 함께 할 결함 | 합치면 안 되는 차이 |
|---|---|---|---|---|---|
| D1 ✅ | 높음 | **(완료 2026-12-22)** 테스트 fake: connector 12, RecentDocumentDao 5, SessionJournalDao 5, DataStore 4. DER 인증서 빌더 2. `EditorViewModelTest`의 준비 코드 50곳 이상 | `core:data` 테스트 공용 패키지 → `testFixtures`, `EditorFixture`. 테스트 약 -450줄 | 모든 수정의 준비 작업 | 시각 조작·고의 실패·호출 기록용 fake는 유지 |
| D2 ✅ | 높음 | 다른 이름 저장 2종, 저장 완료 처리 **4곳**(`EditorPersistence.kt:182, 209, 261, 309`) | `exportThenSwitch`, `applyOriginSaved(snapshot, millis)` | R10-7, 닫기 실패를 무시하는 `:391, 423` | 서명 경로의 알림·상태 순서 |
| D3 | 중간 | 핸들러의 `postUnoCommand` 직접 호출 12곳, 슬라이드별 반복 3곳, 터치 클릭 2곳 | `EditorHandlerSupport`의 `suspend` 헬퍼, `postOnParts` | R10-3·6 | 삭제는 뒤에서부터, 한 장은 남김 |
| D4 ✅ | 중간 | **(완료 2026-12-22)** 게이트웨이의 문서 크기 조회 5곳, 크기·파트 이벤트 생성 7곳 | `readDocumentSize`, 이벤트를 **돌려주는** `sizeOrPartsEvent` | R11-1·4 | `emitPartsChanged`로 모두 모으면 확대·스크롤 때마다 타일 전체를 다시 그림 |
| D5 ✅ | 중간 | **(완료 2026-12-22)** ODF ZIP 쓰기 **5곳**, 항목 열거 6곳, 제한 읽기 2곳 | `OdfPackage.writeOdf`, `BoundedZipReader.listEntries` | F1 직후 | OOXML은 `mimetype` 항목이 없어야 함. `.odb`의 스트리밍 복사 유지 |
| D6 ✅ | 중간 | **(완료 2026-12-22)** `.odb` 표 변환 2쌍, 속성 정규식 10곳, 폼·보고서 읽기 2벌 | `OdbSerialization.kt`, `OdbContentXml` | R12-15 | 전체 검색·태그 안 검색, 빈 값 허용 여부가 다름 |
| D7 ✅ | 중간 | **(완료 2026-12-22)** 홈 문서 생성 3종, 가져오기 2종. 템플릿 경로만 연속 탭 방지가 없음 | `launchCreate`, 기존 `launchReportingFailure` | R12-10, R13 | — |
| D8 ✅ | 중간 | **(완료 2026-12-22)** 도구막대: 실행 취소 3벌, 글자·정렬 토글 2벌, 띠 틀 7곳, 차트 바 2벌, 메뉴 항목. 폰·태블릿 연결 코드 2벌 | `ToolbarParts.kt`, `SuiteToolbarSlots.kt` | R13 접근성 앞 | 간격과 읽기 전용 표시 조건이 다름 |
| D9 ✅ | 중간 | **(완료 2026-12-22)** Writer·Calc·Impress 인스펙터 덱의 같은 매개변수 16개, 댓글 분기 3벌 | `InspectorCommonState`/`InspectorCommonActions` 약 -100줄 | R13 | 묶음은 `remember`로 한 번만 생성 |
| D10 ✅ | 중간 | **(완료 2026-12-22)** `AlertDialog` 17곳의 틀, Base 표 3벌 | `designsystem`의 `LibreFormDialog`(세로 스크롤 기본), `OdbGrid` | R13 대화상자 잘림·많은 행 그리기 | 암호·충돌 창은 유지. 스크롤 본문 안에 높이 제한 없는 `LazyColumn` 금지 |
| D11 | 낮음 | `SafeOriginWriter`의 원자적 쓰기, `parseXml`·열 이름 변환, 색 파싱 4곳 | `AtomicFiles`, `XmlText`, `columnIndexToLabel`, `HexColor` | 해당 파일을 고칠 때 | 빈 원본 거부 유지. 서명 정규화 이스케이프와 "색 없음"(-1) 처리는 제외 |
| D12 | 낮음 | 미사용 문자열 **80개**(suite-editors 41, editor-shell 32, base-studio 7), 미사용 매개변수 9개, ~~`onUpdateLaser`와 `laserPoint` 연쇄~~(2026-12-22 삭제), `DeleteDrawLayer`, `readFilteredStream`, `FIND_ALL`, ~~`observeRecentDocuments`·`togglePinRecent`~~(2026-12-22 삭제) | 삭제 | 기능 아이디어 채택을 정한 뒤 | `ImpressCompactSlidePillBar`의 콜백 4개는 R13에서 연결함(2026-12-22) |

#### 파일 분리

약 400줄 이상인 운영 파일을 책임·결합·변경 빈도·테스트 기준으로 검토했다.

| # | 우선 | 파일 | 분리안 | 시점 |
|---|---|---|---|---|
| F1 ✅ | 높음 | **(완료 2026-12-22, `StarBasicMacroScanner`는 R10-19로 불필요)** `DocumentSecurityInspector.kt`(1,256줄) | `OdfArchiveSealer`, `OdfSignatureVerifier`, `StarBasicMacroScanner`(주입하지 않는 `internal object`) | R12-1·3·17 앞 |
| F2 ✅ | 높음 | **(완료 2026-12-22)** `DocumentTiledSurface.kt`(926줄, 함수 하나가 618줄·매개변수 25개) | `DocumentTileCompositor`, `DocumentPointerGestures`, `TapHistory`. 포인터 처리 순서를 바꾸지 말 것 | R11-5·6 앞 |
| F3 ✅ | 중간 | **(1차 완료 2026-12-22, `UnoCommand`·`ExportFormat`만)** `DocumentModels.kt`(892줄, 타입 52개) | 같은 패키지에서 `UnoCommand.kt`·`ExportFormat.kt` 먼저, 이후 Calc·발표·Base·보안 모델 | A1 앞 |
| F4 ✅ | 중간 | `BaseStudioViewModel.kt`(724줄) | 계약, 순수 편집 함수, `BaseDraftCheckpointer`. `update` 람다 안에서 안내를 보내는 `:188`도 수정 | R10-8, R12-16과 함께 |
| F5 | 중간 | `EditorRoute.kt`(468줄 함수) | ~~`EditorDocumentPickers`~~ ✅(2026-12-22), `EditorCanvasHost` | 캔버스 연결 코드를 고칠 때 |
| F6 ✅ | 중간 | **(완료 2026-12-22)** `EditorPresentationHandler.kt`(421줄) | `EditorSlideshowHandler`, `EditorMathHandler` | R10-4, R11-8 앞 |
| F7 ✅ | 중간 | **(완료 2026-12-22)** `DefaultLokEngineGateway.kt`(883줄) | 파일은 유지. `loadDocument`(142줄)를 둘로 나누고 이벤트 순번 처리만 `LokEventStream`으로 이동 | R11-1·4 앞 |
| F8 ✅ | 중간 | **(완료 2026-12-22)** `OdbSqlEngine.kt`(775줄) | 따옴표 스캐너 5개를 토크나이저 하나로 통합. 전체 재작성은 하지 않음 | R12-11과 함께 |
| F9 ✅ | 중간 | **(완료 2026-12-22)** `ImpressSlideshowOverlay.kt`(504줄 함수), `ImpressSlideSorter.kt`(820줄) | 창 효과·외부 화면·조작부 / 폰 막대·썸네일 카드 | R13 슬라이드 항목과 함께 |
| F10 | 낮음 | `HomeScreen.kt`, `SelectionOverlayCanvas.kt`, Calc 도구막대·시트 탭 | 해당 화면을 고칠 때만 | N3, R13 |

**그대로 둘 파일**: `lok_bridge_jni.cpp`(공통 틀이 있고 네이티브 테스트가 없음), `NativeLokBridge`, `EditorViewModel`과 나머지 핸들러, `WorkingCopyCoordinator`(A5만 적용), `ViewportController`, `TileRenderScheduler`, `LokInputController`, `SelectionHandleGeometry`, `CalcHeaderGeometry`, `LokSelectionCallbackParser`, `EditorScreen`, `EditorAdaptiveWorkspace`, JSDialog 관련 파일(현재 도달하지 않음).

### 고도화 (E) — 이미 동작하는 기능의 품질·성능 개선

| # | 우선 | 내용 | 근거와 방법 | 시점 |
|---|---|---|---|---|
| E1 ✅ | 높음 | **(완료 2026-12-23)** **CI 자동 검증** | main push마다 기준 검증 명령을 실행(`.github/workflows/verify.yml`). 컴파일 오류가 커밋된 사고(`a95e815`) 재발을 바로 발견 | R10 앞 |
| E2 ✅ | 중간 | **(완료 2026-12-22)** **엔진 메모리 회수 정상화** | Android 레벨(최대 80)을 그대로 넘기지만 LOK는 1000 이상에서만 동작해 **현재 호출이 모두 무효**. `nativeTrimMemory` 바로 앞에서 변환. `malloc_trim`은 Android에서 쓰이지 않으므로 힙 반환은 `mallopt(M_PURGE)`(API 28+)가 따로 필요 | 독립 |
| E3 ✅ | 중간 | **(완료 2026-12-22)** **마우스 휠 스크롤·Ctrl+휠 확대** | 휠 처리 코드 0곳. 멈춘 뒤 `endZoomGesture`를 지연 호출해야 함 | 독립 |
| E4 ✅ | 중간 | **(완료 2026-12-22)** **커서 이동 때 불필요한 화면 재실행 제거** | 태블릿에서 `EditorScreen.kt:102`(새 람다)와 `EditorAdaptiveWorkspace.kt:196`(새 Set)이 메뉴 막대·슬라이드 목록의 건너뛰기를 깸. 약 10줄 | 독립 |
| E5 ✅ | 중간 | **(완료 2026-12-23)** **구간 추적과 측정 모듈** | 엔진 초기화·열기·타일·저장에 `android.os.Trace`(`LibreTrace`), Macrobenchmark는 `:benchmark`. Baseline Profile 파일은 아직 없음 | 성능 작업 앞 |
| E6 ✅ | 중간 | **(완료 2026-12-23)** **보이게 된 타일의 우선순위 승격** | 미리 요청한 타일이 화면에 들어오면 대기 순위를 P2에서 P1로 올림(`LokCommandDispatcher.promoteTile`) | E5 뒤 |
| E7 ✅ | 중간 | **(완료 2026-12-23)** **최신 타일을 버리고 다시 그리는 낭비 제거** | 엔진이 매긴 무효화 번호와 그리기 직전의 번호를 비교해, 그린 뒤에 바뀐 타일만 다시 그림(`InvalidateTiles.sequence`) | E6 뒤 |
| E8 ✅ | 중간 | **(완료 2026-12-22)** **슬라이드 이미지를 실제 비율로 렌더** | 정사각형으로 그린 뒤 잘라 16:9에서 약 44%를 버림. 직사각형 렌더와 썸네일 캐시 도입 | R13과 함께 |
| E9 ✅ | 중간 | **(완료 2026-12-22)** **서명 검증·생성 스트리밍** | 패키지나 서명 항목 전체를 메모리에 적재. 스트리밍 해시로 바꾸면 R12-17도 해결 | R12-1·3과 함께 |
| E10 ✅ | 중간 | **(완료 2026-12-23)** **가려진 문서 창의 타일 캐시 회수** | 창이 가려지면 타일 요청을 멈추고 1분 뒤 창당 24~64MiB를 비움(`TileRenderScheduler.onWindowHidden`) | E2와 함께 |
| E11 ✅ | 중간 | **(완료 2026-12-23)** **엔진 실패 원인 표시** | 엔진이 시작하지 못하면 읽기 전용 안내에서 이유를 펼쳐 볼 수 있음(`EditorUiState.engineFailure`) | 독립 |
| E12 ✅ | 중간 | **(완료 2026-12-23)** **마우스 드래그 선택과 단축키 도움말** | 왼쪽 단추를 엔진에 누름·이동·뗌으로 전달(`MouseSelection`), Ctrl+/로 단축키 목록(`CanvasShortcut`, `ShortcutHelpDialog`) | E3 뒤 |
| E13 ✅ | 낮음 | **(완료 2026-12-23)** 화면 밖 강조 사각형 생략(약 10줄), 쓰지 않는 상태 콜백 걸러내기, `ORDER BY` 숫자 변환 재사용, 파일 크기 단위 표시 | 작은 정리. 상태 콜백은 R11 뒤에 | 관련 파일을 고칠 때 |

**제미나이 성능 제안 3건 판정**: 드로우 단계 할당은 사실이나 효과가 작음(E13의 사각형 생략만 채택). Compose 안정성 설정은 Kotlin 2.1.21의 강한 건너뛰기 때문에 효과가 거의 없어 제외하고 E4로 대체. 글꼴 전체 읽기는 사실(R12-14), ZIP은 서명·검증·템플릿 생성만 사실(E9).

**보류 또는 하지 않음**

- 타일 묶음 렌더: 효과 미측정, 입력 지연 우려. E5 측정 뒤 결정
- 홈에서 엔진 미리 초기화: 홈에서 등록한 글꼴이 앱을 다시 시작할 때까지 보이지 않게 됨
- 타일 비트맵 재사용, 512px 타일, 엔진 다중 스레드: ADR-04 또는 LibreOffice 구조와 충돌
- 영어 번역: 배포 지역을 정한 뒤 결정

### 기능 아이디어 (재평가 순위)

난이도는 추정이다. "엔진"은 LibreOffice 26.2.7.3 원본에서 확인한 지원 여부다.

| 순위 | 기능 | 난이도 | 엔진 | 첫 버전과 주의점 | 선행 |
|---|---|---|---|---|---|
| N1 ✅ | **(완료 2026-12-22)** **글자색·형광펜·셀 배경·줄 간격** | 작음~중간 | 지원: `.uno:Color`, `CharBackColor`, `BackgroundColor`(RGB `long`), `SpacePara1/15/2` | 현재 명령 사용 0곳으로 가장 큰 공백. 시트 탭 색 대화상자와 견본 UI를 공유. 도형 색은 다음 단계(상태가 JSON이라 라우터 수정 필요) | A1 |
| N2 ✅ | **(완료 2026-12-22)** **단어 수·선택 셀 합계** | 작음 | 지원: `StateWordCount`, `StateTableCell`이 이미 전달됨 | 영어 문장에서 숫자만 추출. 선택이 있을 때의 형식도 처리 | — |
| N3 ✅ | **(완료 2026-12-23)** **앱 내부 문서 보관함, 충돌·복구 사본 관리** | 중간 | 불필요 | R10-10은 최근 목록과 확인 창으로 먼저 해결함(2026-12-22). 남은 것은 충돌·복구 사본임. 복구 사본은 `DocumentIntentValidator` 허용 폴더에 없고 원래 이름도 기록되지 않아 함께 보완. 이후 문서당 5개 버전 기록 | R10-10 |
| N4 ✅ | **(완료 2026-12-23)** **PDF 옵션과 공유**: 페이지 범위·화질·암호, 원본·PDF 보내기 | 작음~중간 | 지원: `saveAs` 옵션 JSON. 현재 항상 `nullptr` | **PDF/A와 암호는 동시 선택 금지**(엔진이 암호를 조용히 끔). 쉼표가 든 암호는 이스케이프. 암호 문서 공유 시 안내 | R10-17과 같은 옵션 전달 구조 |
| N5 ✅ | **(완료 2026-12-23)** **Android 클립보드 연동** | 중간 | 지원: `getClipboard`, `setClipboard`, `paste` | 텍스트·HTML 양방향부터, 이후 이미지. ABI 순서를 원본 헤더와 대조 | — |
| N6 ✅ | **(완료 2026-12-23)** **설정 화면**: 작성자 이름·테마·자동 저장 간격·기본 배율 | 작음 | 불필요 | 저장 코드는 있으나 사용처 0곳 | R12-10 |
| N7 ✅ | **(완료 2026-12-23)** **Calc 다중 기준 정렬** | 작음~중간 | 지원: 인자 있는 `.uno:DataSort` | `Col1~3`은 선택 범위 순번이 아니라 **시트 전체 열 번호**(A=1). 대화상자 정책 변경 필요 | A2 |
| N8 ✅ | **(완료 2026-12-23)** **Writer 용지 방향·크기·여백** | 작음~중간 | 지원: `Orientation`, `AttributePageSize`, `PageLRMargin`, `PageULMargin` | 같은 쪽 스타일 전체에 적용됨을 안내 | A1 |
| N9 ✅ | **(완료 2026-12-23)** **변경 내용 목록과 개별 수락·거절**(Writer) | 중간 | 지원: `getCommandValues`의 `redlines`, id 인자 | Calc는 개별 처리 명령이 없어 제외 | N6(작성자 이름) |
| N10 ✅ | **(완료 2026-12-23)** **문서의 전체 스타일 선택** | 작음~중간 | 지원: `getCommandValues(".uno:StyleApply")` | Writer·Calc부터. `Commands`·`HeaderFooter` 묶음 제외 | — |
| N11 ✅ | **(완료 2026-12-23)** **폰 이름 상자 입력, 함수 추천** | 작음~중간 | 불필요 | 넓은 화면에는 주소 입력이 이미 있음 | R13 함수 마법사 커서 |
| N12 ✅ | **(완료 2026-12-23)** **발표 중 슬라이드 점프·화면 가리기** | 작음~중간 | 불필요 | `onGoToSlide`가 이미 있어 격자 UI만 추가. 보기 전환은 R11-8에서 처리 | R11-1 |
| N13 ✅ | **(완료 2026-12-23)** **실제로 고정되는 틀 고정, 숨긴 행·열 표시** | 작음~중간 | 지원 | 틀 고정은 R11-5, 숨긴 행·열 표시와 다시 표시하기는 N13에서 완료 | R10-5 → R11-4 → R11-5 |
| N14 ✅ | **(완료 2026-12-23)** **Base 실행 취소, CSV 가져오기·내보내기** | 중간 | 불필요 | 실행 취소부터. 내보낼 때 `=`·`+`·`-`·`@`로 시작하는 값 처리 | R10-8·9 |
| N15 ✅ | **(완료 2026-12-23)** **Writer 제목 개요 이동** | 중간 | 이동만 지원: `.uno:JumpToMark` | 목록은 임시 ODT에서 읽음. 같은 제목과 숫자로 시작하는 제목은 문단 검색으로 이동 | — |
| N16 ✅ | **(완료 2026-12-23)** **템플릿으로 저장, Markdown 내보내기** | 작음 | 지원: `ott`·`ots`·`otp`, `md`(Writer만) | 비밀번호가 걸린 문서는 템플릿으로 저장하지 않음 | R12-12 |
| N17 ✅ | **(완료 2026-12-23)** **WebDAV 폴더 열기·내려받기, 양방향 동기화** | 큼 | 불필요 | 둘 다 바뀌면 충돌 사본. 서버의 새 내용은 열거나 동기화를 누를 때 받음 | R12-5~9 |
| N18 ✅ | **(완료 2026-12-23)** **DOCX 콘텐츠 컨트롤 입력** | 중간 | Writer만 지원: 콜백 55, `sendContentControlEvent` | 드롭다운·콤보 상자·날짜. 그림 입력란은 제외 | N5 |
| 보류 | TalkBack 문단 탐색 | 큼 | API는 있으나 번들에서 켜져 있는지 미확인 | R13 접근성 항목을 먼저 처리 | R13 |

**현재 구조로는 어려운 기능**

- 번들에 대화상자 파일이 없음(ADR-05): 조건부 서식·유효성 검사 만들기, 피벗 생성, 차트 종류·범위 편집, 슬라이드 전환·애니메이션 설정, 필터 값 목록
- 별도 라이브러리나 사전 필요: PDF 양식 입력, OCR, 최신 HWP/HWPX, 맞춤법 검사(번들 사전 0개)
- 문서가 외부 서버로 전송됨: 클라우드 AI 요약·번역, 원격 문법 검사

### 권장 작업 순서 (R10~R14·E·N 통합)

1. **준비**: ✅ D1(테스트 공용화), ✅ F3(`UnoCommand` 분리), ✅ E1(CI)
2. **데이터 손실 먼저**: ✅ R10-3·7·8·9 (D2, F4와 함께)
3. **엔진 명령 정리**: ✅ A1 → ✅ R10-1·2·4·5·6·14~22 → ✅ A2 → ✅ R10-10~13. **묶음 R10 전체 완료**
4. **효과가 큰 작은 기능**: ✅ N1, ✅ N2, ✅ E2, ✅ E3, ✅ E4
5. **R11**: ✅ F2·F6·F7·D4 → ✅ A3. **묶음 R11 전체 완료**
6. **R12**: ✅ F1·D5·E9 → ✅ A4·A5·D6·D7·F8. **묶음 R12 전체 완료**
7. **R13**: ✅ F9·D8·D9·D10·E8. **묶음 R13 전체 완료**
8. **나머지**: ✅ N3~N18, ✅ E5~E7, ✅ E10~E13. **고도화 E 전체 완료**

### 제미나이 보고서 정정 (이 항목은 고치지 말 것)

| 제미나이 주장 | 판정 | 근거 |
|---|---|---|
| 문서를 닫을 때 콜백 use-after-free (CRITICAL) | 오류 | 콜백과 `doc_destroy`가 모두 SolarMutex로 직렬화됨. `destroy` 전 `registerCallback(nullptr)` 한 줄은 선택적 보강 |
| WebDAV 리다이렉트로 인증 정보 유출, SSRF | 오류 | 호스트가 바뀌면 플랫폼이 `Authorization`을 제거. 서버 주소는 사용자가 직접 입력하는 값 |
| `#`·`?`가 든 로컬 경로 잘림 | 도달 불가 | 운영 코드의 URI는 인코딩된 `file:`이거나 `content://` |
| WebDAV 경로 이탈·쿼리 손상·SAF 제외 | 오류 | 보안 경계가 아니거나 의도된 동작 |
| 템플릿·글꼴 삭제 경로 이탈 (HIGH) | 낮음 | ID가 앱 내부 파일 목록에서만 옴 |
| 다중 행 `INSERT` 데이터 손상 | 오류 | 값 개수 불일치로 거절되며 데이터는 그대로임 |
| JSDialog 결함 5건 | 현재 도달 불가 | 번들 엔진에 해당 `.ui`가 없음(ADR-05). `.ui` 포함 엔진으로 바꿀 때 처리 |
| 콜백 50(`INVALIDATE_SHEET_GEOMETRY`)이 버려짐 | 오류 | 현재 설정에서는 발생하지 않음. 실제 신호는 콜백 33 |
| `deleteSurroundingText`를 `removeTextContext`로 교체 | 효과 없음 | 원본도 Backspace를 반복할 뿐임 |
| twip 32비트 넘침 | 오류 | 최대 행에서도 `Int` 범위 안 |
| 저장 전 원본 백업이 과도함 | 의도된 설계 | R1에서 데이터 보호용으로 도입 |
| 두 퍼센트 인코더 통합 | 하지 말 것 | 문자 집합이 달라 합치면 서명 Reference URI가 바뀜 |

### 사용자 결정이 필요한 항목

- Calc 셀을 한 번 눌렀을 때 키보드를 계속 띄울지. 현재는 과거 기록에 따른 의도된 동작임.
- 발표 중 홈으로 나갔을 때 외부 화면을 유지할지. 정해질 때까지 현재처럼 유지함.
- ~~GitHub Actions로 main push마다 자동 검증을 돌릴지(E1)~~ → 2026-12-23 결정: **사용함**. E1로 추가함.
- ~~매크로 화면을 어떻게 할지~~ → 2026-12-22 결정: **메뉴에서 제거(B안)**. R10-19로 완료함.
- ~~성능 측정용 `androidx.benchmark`·`profileinstaller` 의존성을 추가할지(E5)~~ → 2026-12-23 결정: **추가함**. E5로 완료함.

---

## [전체 코드 재점검 인계서 (2026-12-14)]

> 6개 영역(lok-engine+스크립트 / data / document-canvas+designsystem / editor-shell+app / suite-editors / model·common·jsdialog·home·base·빌드) 병렬 정밀 점검 결과. 약 120건 중 중복을 합쳐 정리. ✔=코드로 직접 재확인, △=업스트림 LO 동작·실기기 확인 필요. 위 "중단 지점 및 주의사항"에 이미 있던 알려진 항목은 제외.

### 공통 원인 (모듈 횡단)
1. `suspend` 안의 `runCatching`이 `CancellationException`까지 삼킴(게이트웨이·`WorkingCopyCoordinator`·타일 렌더) → 취소가 실패 Result로 바뀌어 잘못된 UI 상태·자원 누수.
2. fail-open 기본값·결과 무시: DB 조회 실패 시 정리 작업이 전부 삭제, 인쇄 실패 시 가짜 PDF, 내보내기 파일 부재 시 작업 사본으로 대체, `trySend` 결과 미확인.
3. 예외 핸들러 없는 fire-and-forget 엔진 호출 → 앱 크래시 또는 포인터 큐 루프 종료(이후 터치 무시).
4. 읽기 전용 검사가 핸들러마다 제각각이고 엔진 로드 옵션으로 전달되지 않음 → 화면에서는 편집되고 조용히 사라지는 경로 다수.
5. `remember` 키·수명 불일치 및 `rememberSaveable` 미사용 → 재생성·회전 시 상태 분열·유실.

### 묶음 R1 — 데이터 손실·크래시 (최우선) — ✅ 2026-12-14 수정 및 회귀 테스트 검증 완료 (39개 스위트 · 271건 통과)

> **수정 내역** (변경 모듈: `core/common`, `core/lok-engine`, `core/data`, `feature/editor-shell`)
> - R1-1: `openPreparedSession`이 실패·취소 시 `abandonOpening`으로 `STATE_OPENING` 해제 — 복구본은 `CLOSED_UNFLUSHED`(복구 유지), 새 사본은 `CLOSED_CLEAN` + 디렉터리 삭제. 엔진용으로 복호화된 봉인 문서는 다시 봉인하고, 실패하면 평문을 남기지 않도록 삭제. 열린 엔진 세션은 `NonCancellable`로 닫음. (부수 효과: 새 사본의 `OPENING` 행이 더 오래된 복구 행을 가리던 문제도 해소)
> - R1-2: `cleanupStaleTempArtifacts`가 저널 조회 실패 시 세션 디렉터리 정리를 건너뜀(fail-closed).
> - R1-3: `.origin_write_backups/` 잔존 백업은 삭제하지 않고 `preserved_origin_backups/`로 이동(자동 삭제 없음 — 노출·복원 UI는 R4 충돌 UI와 함께 후속).
> - R1-4: 공용 `writeOriginUnlessChangedExternally`로 일반 저장·암호화 저장·서명 저장이 모두 충돌 검사. `applyPasswordProtectionAndSave`/`writeWorkingCopyToOrigin`은 `baselineOriginModifiedMillis`를 받고 `SaveOriginOutcome`을 반환, `EditorPersistence.onConflictPreserved`로 충돌 처리 통일.
> - R1-5: 게이트웨이 `openSession`은 핸들 획득 후 실패 시 `closeDocument`, 호출자 취소 시 큐 뒤에 `closeSession` 예약. `closeSession`은 `NonCancellable` + 엔진 스레드에서 제거·닫기. `LokSessionRecord.docHandle`은 닫힌 뒤 접근 시 예외(닫기 전에 큐에 들어간 백그라운드 타일·저장이 해제된 핸들을 쓰지 않음). `EditorSessionController`는 `openJob`으로 중복 열기 차단, UI가 세션을 받기 전 취소되면 `releaseSessionInBackground`.
> - R1-6: `OdbSqlEngine.SQL_VALUE_ORDER`(숫자 우선 전순서), WHERE 중첩 64단계 제한, `execute`의 `RuntimeException`을 오류 결과로 변환.
> - R1-7: `core/common/SuspendResult.kt`의 `suspendRunCatching` 도입, `WorkingCopyCoordinator` suspend 경로와 게이트웨이 `openSession`에 적용. (타일 렌더 `runCatching`은 호출부의 버퍼 정리가 Result 실패에 의존하므로 R4 캔버스 작업 때 함께 전환)
> - R1-8: 콜드 스타트 정리 작업 경쟁은 `liveSessionIds`(디렉터리 생성 전 등록)로 차단, 인쇄는 Full LOK에서 내보내기 실패 시 오류 반환(가짜 PDF는 Embedded 미리보기 전용), 내보내기 결과 파일이 없으면 작업 사본으로 대체하지 않고 실패.
> - 테스트 갱신·검증 완료: `EditorViewModelTest.TestLokGateway` 내보내기 출력 보정 + `EditorPersistence` 암호화/서명 저장 성공 시 `activeConflict = null` 정리 + R1 회귀 테스트 16건 추가(`SuspendResultTest` +2, `WorkingCopyCoordinatorTest` +7, `OdbSqlEngineTest` +2, `DefaultLokEngineGatewayTest` +3, `EditorViewModelTest` +2). 전체 39개 스위트 · 271건 통과.

- ✔ **R1-1** 복구본 + 엔진 암호 문서: `openPreparedSession`이 저널을 `STATE_OPENING`으로 둔 채 `DocumentPasswordRequiredException`을 던짐 → 암호 입력 후 재시도 시 크래시로 오인해 `quarantineBrokenRecovery` → **미반영 편집 삭제** (`WorkingCopyCoordinator`).
- ✔ **R1-2** `cleanupStaleTempArtifacts`가 `findRecoverableSessionIds()` 실패 시 빈 집합으로 간주 → 복구본 포함 모든 세션 디렉터리 삭제(fail-open).
- ✔ **R1-3** `SafeOriginWriter`가 복원 실패 시 보존을 약속한 백업을 앱 시작 정리 작업이 `.origin_write_backups/`째 삭제(테스트도 삭제를 단언). 쓰기 도중 프로세스가 죽어 남은 백업도 유일한 원본 사본일 수 있음.
- ✔ **R1-4** 암호화 저장(`applyPasswordProtectionAndSave`)·서명 저장(`writeWorkingCopyToOrigin`)이 충돌 검사 없이 원본 덮어씀.
- ✔ **R1-5** 네이티브 세션 누수: `openSession`에서 핸들 획득 후 실패·취소 시 `closeDocument` 미호출, `closeSession`이 `sessions.remove` 후 suspend(취소 시 영구 누수). 에디터 쪽 `EditorSessionController.open()`이 Job을 추적하지 않아 다시 시도/암호 확인 연타·로딩 중 뒤로가기 시 세션 중복·고아 발생.
- **R1-6** Base `ORDER BY` 비교자가 숫자/문자 혼합에서 비추이적 → 32행 이상에서 TimSort `IllegalArgumentException`, `executeSql` 호출부에 catch 없음 → 앱 크래시. 깊은 괄호 중첩 시 재귀 파서 StackOverflow.
- **R1-7** 공통 `suspendRunCatching`(취소는 재전파) 도입 후 위 경로부터 적용.
- **R1-8** 콜드 스타트 시 정리 작업과 문서 열기 경쟁(새 작업 사본 삭제 가능), 인쇄 PDF 생성 실패 시 가짜 PDF 인쇄, 내보내기 결과 파일 부재 시 작업 사본을 대상에 기록.

### 묶음 R2 — 명령 순서·입력·읽기 전용 — ✅ 2026-12-14 수정 및 단위 테스트 검증 완료 (39개 스위트 · 279건 통과, NDK 27 JNI 교차 컴파일 통과)

> **수정 내역** (변경 모듈: `core/lok-engine`, `core/document-canvas`, `feature/editor-shell`, `app`)
> - R2-1: `DefaultLokEngineGateway`의 모든 문서·세션 명령(`openSession`, `closeSession`, `selectPart`, `postUnoCommand`, `postTouchEvent`, `setTextSelection`, `setGraphicSelection`, `postImeExtTextInput`, `postKeyEvent`, `sendJsDialogAction`, `saveWorkingCopy`)을 단일 `P0_REALTIME` FIFO 등급으로 통일하고, 가시 타일은 `P1_UI_COMMAND`, 프리페치 타일·`trimNativeMemory`는 `P2_BACKGROUND`로 분리.
> - R2-2: `ViewportController.updateDpi` 추가(배율/좌상단 문서 좌표 유지) 및 `rememberViewportController`가 단일 인스턴스를 유지하도록 변경, `DocumentTiledSurface`의 `DisposableEffect`를 세션/입력 수명과 뷰포트 리스너로 분리하고 `LibreTiledSurfaceView.updateViewportController` 연동 + `LokInputController`/`CanvasInputSequencer` 소비 루프 예외 격리.
> - R2-3: `lok_bridge_jni.cpp`에서 `readOnly` 요청 시 `documentLoadWithOptions(..., "ReadOnly=true")` 호출 및 `LOK_CALLBACK_DOCUMENT_PASSWORD_TO_MODIFY`에 `nullptr` 응답 후 로드된 문서를 `nativeIsDocumentReadOnly`로 Kotlin에 보고(`effectiveReadOnly`). `EditorViewModel.executeUno`(`READ_ONLY_ALLOWED_UNO_COMMANDS` 화이트리스트)·`dispatchJsDialogEvent`(닫기 외 차단)·`EditorDocumentServicesHandler.ApproveAndRunMacro`(읽기 전용 오류·UI 버튼 비활성화)·`EditorPresentationHandler`(베지어·레이어·StarMath)·`EditorCalcHandler`(수식줄) 읽기 전용 가드 일괄 적용.
> - R2-4: `EditorHost.launchEngine {}` 도입해 모든 fire-and-forget 엔진 호출을 보호하고 `EditorCanvasInputHandler.pointerQueue` 루프에 step별 `try/catch` 적용(예외 시 `ShowError` 발행 및 큐 생존 보장).
> - R2-5: `EditorSessionController.open()`에서 `acquireAndOpenSession` 호출 전 `CoroutineStart.UNDISPATCHED`로 `gateway.events`를 선행 구독해 초기 `ContextChanged` 및 보안 스캔 중 도착한 콜백을 버퍼링 후 `Ready` 시점 해당 세션 이벤트만 드레인.
> - R2-6: `EditorUiState.LoadingPhase.Closed` 추가 — `EditorPersistence.closeDocumentFromBack` 성공 시 `Closed` 전환(`isClosing = false`), `EditorRoute`에서 `LaunchedEffect(uiState.loadingPhase)`로 상태 기반 종료 보장.
> - R2-7: `DocumentIntentValidator.internalLaunchToken(filesDir)`를 앱 비공개 영속 토큰(`.internal_launch_token`)으로 전환해 `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` 우회 경로 제거(프로세스 재시작 후 Recents 복원은 영속 토큰으로 정상 동작), `resolveDocumentFamily`가 유효한 내부 토큰이 있을 때만 `EXTRA_DOCUMENT_FAMILY`를 신뢰하도록 차단(`DocumentActivity.onNewIntent` 포함).
> - 테스트 추가(+8건): `DefaultLokEngineGatewayTest`(+2: FIFO 전 명령 순서·읽기 전용 옵션/네이티브 폴백), `ViewportControllerTest`(+1: `updateDpi` 스크롤 보정/알림), `EditorViewModelTest`(+4: 읽기 전용 전 경로 차단·`launchEngine`/포인터 큐 예외 생존·초기 이벤트 버퍼링·`Closed` 상태 전환), `DocumentIntentValidatorTest`(+1 및 갱신: history 우회 차단·영속 토큰·외부 `EXTRA_DOCUMENT_FAMILY` 무시).

- ✔ 디스패처 우선순위 역전: 입력·마우스·`setPart`·타일=P0, UNO=P1, 저장=P2 → "굵게" 뒤에 친 글자가 먼저 실행, 수식 확정 직후 탭한 셀에 값 입력, 저장 지연. 문서 변경 명령은 단일 FIFO 등급으로, 우선순위는 타일에만.
- ✔ density 변경(DeX·외부 디스플레이) 시 `rememberViewportController`가 새 컨트롤러 생성 → `DisposableEffect`가 `inputSequencer`/`inputController`를 영구 close → 이후 타이핑 무시, 오버레이·타일 컨트롤러 분열 (`DocumentTiledSurface.kt`).
- 읽기 전용 강제: 엔진 로드 옵션 전달, `ExecuteUno`·JSDialog·매크로·레이어/베지어 토글 가드. 수정 암호에 null 응답 시 LO는 읽기 전용으로 여는데 세션은 편집 가능으로 보고(△).
- fire-and-forget 엔진 호출 공용 `launchEngine {}` + 포인터 큐 step별 try/catch.
- 열기 직후 이벤트(`ContextChanged` 등) 유실: 구독이 보안 스캔 이후 시작.
- 닫기가 일회성 이벤트에만 의존(유실 시 `isClosing` 영구 잠금) → `Closed` 상태로 표현.
- `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`만으로 실행 토큰 우회 가능, 외부 `EXTRA_DOCUMENT_FAMILY` 신뢰.

### 묶음 R3 — JSDialog·Impress·Calc 기능 오류 — ✅ 2026-12-14 수정 및 단위 테스트 검증 완료 (40개 스위트 · 294건 통과, NDK 27 JNI 교차 컴파일 통과)

> **수정 내역** (변경 모듈: `core/model`, `core/common`, `core/jsdialog-compose`, `core/data`, `core/lok-engine`, `feature/suite-editors`, `feature/editor-shell`)
> - **JSDialog**: `JsDialogJsonDecoder`에서 미지원 `action` 거부(빈 위젯 덮어쓰기 차단), `.jsonPrimitive`/`.jsonObject` 직접 접근 전면 제거 및 자식 단위 오류 격리, 10진 정수 색상(`123456`·`-1`) vs 접두사 16진(`#`/`0x`) 구분 수정. `JsDialogTreeMerger`에서 대상 없거나 ID 불일치인 `PARTIAL_CONTROL_UPDATE` 무시. `EditorUiState.activePopupJsDialog` 분리·`NOTEBOOKBAR` 무시·Back 우선순위(팝업→모달). `JsWidgetNode.widgetType`→`LokJson.dialogEvent`의 `"type"` 필드 전달. `RenderSpinField` 로컬 초안 유지 및 포커스 해제/Done/스텝 버튼에서만 clamp·전송.
> - **Calc·StarMath**: `EditorCalcHandler.toggleFreezePanes`에서 비고정 상태 `UNFREEZE` 무시 및 고정 중 `AT_CURSOR` 재고정 처리. `EditorPresentationHandler.commitStarMathMarkup`의 `.uno:EnterString` 이중 입력 제거(`SelectAll` + 단일 IME `COMMITTED`). `CalcFormulaBar`를 `TextFieldValue`로 전환해 함수 마법사 삽입 시 커서를 수식 끝으로 자동 이동. `CalcDataAndStylesDecks`의 차트 종류·데이터 범위 버튼을 `activeChartEditing`일 때만 활성화.
> - **Impress·Draw·슬라이드쇼**: 미동작 전환 칩·슬라이더·가짜 `markModified` 제거 후 `.uno:SlideChangeWindow` 패널 열기 버튼으로 정리. `SuiteInspectorScaffold(availableDecks)` 도입해 Impress/Draw에서 미지원 `TRACK_CHANGES` 탭·`COMPARE_ONLY` 제거(`EditorViewModel` 클램프 포함). `ImpressSlideSorterPanel` 다중 선택 일괄 복제·숨김/표시·삭제(역순·최소 1장 유지)·선택 해제 연결. `ImpressSlideshowOverlay`에 플랫폼 `WindowInsetsController`(API 30+)/`IMMERSIVE_STICKY` 몰입 모드 추가. `PresentationNotesParser`(`.odp`/`.pptx` Zip-Bomb 방어 파싱)로 발표자 노트 자동 로드 + `.uno:NotesMode` 문서 노트 편집 진입 추가. 레이저·판서 드래그 상태를 `SlideshowLiveAnnotationState`(draw-phase 전용 + 외부 모니터 명령형 푸시)로 분리해 이동 중 전체 리컴포지션 제거.
> - **LOK 엔진·JNI**: `lok_abi.h`·`lok_bridge_jni.cpp`에 `LOK_FEATURE_PART_IN_INVALIDATION_CALLBACK`·`LOK_FEATURE_NO_TILED_ANNOTATIONS` 설정 및 `initializeForRendering`에 `{".uno:Author":...}` 전달. `LokNativeCallbackRouter`에서 5/6-튜플 및 `"EMPTY, part"` 파트 인덱스 파싱. `DefaultLokEngineGateway.saveWorkingCopy` 기본 저장을 동일 확장자 형제 임시 파일 + 원자 교체(`Files.move`)로 전환. `lok_bridge_jni.cpp`에 `thread_local ThreadLocalJniAttachment` 적용(콜백별 attach/detach 제거) 및 `nativeGetLastInitError()` / `LokEngineGateway.lastInitDiagnostic` Full LOK 초기화 실패 진단 추가.
> - **테스트 추가(+15건, +1 스위트)**: `JsDialogJsonDecoderTest`(+4), `JsDialogEditInputTest`(+1), `PresentationNotesParserTest`(신규 +2), `DefaultLokEngineGatewayTest`(+3), `CalcFormulaHelperTest`(+1), `SlideGestureMathTest`(갱신), `EditorLokEventReducerTest`(+1), `EditorViewModelTest`(+3).
> - **다음 작업 인계**: 묶음 R4(성능·중복·리팩터링·고도화) 또는 실기기 Full-LOK Release APK 재빌드·스모크 테스트 진행.

- ✔ 슬라이드 전환: `.uno:SlideChangeWindow`는 사이드바 패널 토글 → 칩·슬라이더가 아무것도 적용하지 않고 `markModified`만.
- ✔ `JsDialogJsonDecoder`: 미지원 `action`을 FULL_UPDATE로 처리해 빈 위젯으로 대화상자 덮어씀, 대상 없는 부분 갱신이 대화상자 전체가 됨, 비-사이드바 종류가 모두 모달 슬롯 공유.
- JSDialog 이벤트에 위젯 `type` 누락(△), SpinField 키 입력마다 clamp 전송, `.jsonPrimitive` 직접 접근으로 노드 하나 이상 시 대화상자 전체 폐기, 10진 색상값 오해석.
- 틀 고정 해제가 토글 명령, StarMath 적용 시 수식 이중 입력, 함수 마법사 후 커서 위치 미갱신, 차트 버튼 상시 활성.
- Impress/Draw에 미지원 변경 추적·비교 탭 노출, 슬라이드 정렬기 다중 선택 미연결, 슬라이드쇼 몰입 모드 없음, 발표자 노트 문서 미연동, 판서·레이저 이동마다 전체 리컴포지션.
- 엔진: `INVALIDATE_TILES` 파트 무시(`LOK_FEATURE_PART_IN_INVALIDATION_CALLBACK` 미설정), 주석 콜백 플래그·작성자 미설정(△), 기본 저장이 로드 중 작업 파일에 직접 `saveAs`(비원자), 콜백마다 JNI attach/detach, Full LOK 초기화 실패 무진단.

### 묶음 R4 — 성능·중복·리팩터링·고도화 — ✅ 2026-12-14 수정 및 단위 테스트 검증 완료 (44개 스위트 · 313건 통과, NDK 27 JNI 교차 컴파일 통과)

> **수정 내역** (전 모듈: `core/model`, `core/common`, `core/designsystem`, `core/lok-engine`, `core/document-canvas`, `core/data`, `core/jsdialog-compose`, `feature/home`, `feature/base-studio`, `feature/suite-editors`, `feature/editor-shell`, `scripts/`)
> - **캔버스 성능 · 분할 · IME**: `LibreTiledSurfaceView` 3패스 렌더링(플레이스홀더→이전 배율 대체 타일 스케일링→정배율 타일)으로 핀치 줌 깜빡임 제거, `ViewportController.prefetchDocumentTwipRect(1)` 기반 프리페치 취소 병합 및 `HardwareBufferTileCache` 유한 재활용 풀(`MAX_RECYCLED_BUFFERS=24`)로 팬 중 버퍼 할당/해제 반복 해소. `DocumentTiledSurface` 커스텀 `awaitEachGesture`로 핀치 중 Compose 리컴포지션 0화 및 단일 탭 0ms 즉시 응답 + `isDoubleTapMatch` 분리. `CalcHeadersOverlay.kt` 3분할(`CalcHeaderGeometry.kt` O(log K) prefix-sum 이진 탐색 `CalcAxisLayoutIndex` · `CalcHeadersDrawer.kt` · `CalcHeadersOverlay.kt` 헤더 스와이프 팬 분리) 및 `LokInputConnection.kt` 3분할(`LokKeyMapping.kt` · `LokInputController.kt` · `LokInputConnection.kt` `CursorAnchorInfo`/`updateSelection` 연동). `DefaultLokEngineGateway` 타일 렌더 `suspendRunCatching` 전환(R1-7 완결).
> - **데이터 보안 · 내구성 · Base**: `core/common` 공용 유틸 4종(`XmlText`, `AtomicFiles`, `OdfFormats`, `HexColor`) 추출 및 `OdfPackage`/`SafeOriginWriter`/`DocumentOriginConnector`/`SampleDocumentCreator`/`PresentationNotesParser` 전반에 `fsync` + 원자적 교체·XXE 방어 DOM 파싱 적용. `DocumentSecurityInspector`에 `SealingKeyMaterial` 세션 캐싱 + 스트리밍 entry-by-entry AES-256-GCM 봉인/복호화(재저장 시 PBKDF2 60만 회 재실행·2배 RAM 적재 제거), `XmlDsigCanonicalizer`(Inclusive/Exclusive C14N 1.0) + XAdES `#id`·`SigningCertificateV2` 검증 + 패키지 커버리지(`SignatureState.PARTIAL`) 판별, DOM 기반 StarBasic 매크로 스캔(`<`/`>` 비교식 보존·접근 제어자 지원) 구현. `WebDavCredentialStore`에 `KeystoreErrorPolicy` 도입해 일시적 Keystore/TEE 오류 시 키 재생성·자격증명 삭제 차단. `TemplateAndFontVault` `BoundedZipReader` + `STORED` `mimetype` + `manifest.xml` 루트 MIME 치환 전환. `OdbSqlEngine` `CREATE TABLE` 괄호/따옴표 인식 파서(`DECIMAL(10,2)`·테이블 제약 조건 처리) 및 `OdbDatabaseRepository` `<db:query-collection>` 폴더 보존 패치 적용.
> - **리팩터링 · 의존성 · 테마 · 스크립트 · LOK/JNI**: `WorkingCopyCoordinator`를 세션별 `Mutex` 직렬화 + 4개 `internal` 협력자(`SessionSealingStore`, `WorkingCopyOriginSync`, `WorkingCopyAuxiliaryExporter`, `WorkingSandboxCleaner`)로 분해. `BaseStudioViewModel` `Dispatchers.Default` 기본값 제거. 미사용 모듈 의존성 정리(`base-studio`, `suite-editors`, `jsdialog-compose`, `home`) 및 루트 `build.gradle.kts`의 `verifyModuleDependencies`를 전 서브프로젝트 `check` 태스크에 연결. `LibreTheme.kt` Light/Dark M3 `colorScheme` 누락 23개 롤 완성 및 `core/designsystem/SideEffectHelpers.kt`(`CollectSideEffects`·`SnackbarReplacer`) 도입(`HomeRoute`·`BaseStudioRoute`·`EditorRoute` 공용). `scripts/lok-prebuilt.lock` 단일화 및 `scripts/build-android-apk.ps1` 빌드 실패 시 로그 tail 미출력 버그 수정. `LokCallbackType` 단일화, `LokRuntimeStrategies`(`FullLokRuntimeStrategy`/`EmbeddedPreviewRuntimeStrategy`), `lok_bridge_jni.cpp` `withSession`/`withDoc`/`returnLokOwnedString` 리팩터링 + `getCommandValues`·`LOK_CALLBACK_UNO_COMMAND_RESULT(16)` 연결.
> - **에디터 중복 제거 · UX 고도화**: `EditorHandlerSupport`(`editableSession`/`editUno`/`editUnoOnPart`/`emitError`)·`EditorPersistence.runExclusiveWrite {}`(내보내기 `sessionReleased` 누락 보완) 통합. 충돌 선택 UI(`SyncConflictDialog` 내 변경 덮어쓰기/원본 다시 불러오기/Writer·Calc 비교 + `SyncStatusPill` 클릭 재열기), 읽기 전용 SAF **"사본으로 편집"** 원탭 생성·즉시 열기(`ExportFormat.editableCopyFor`·`ODG`/`ODF` 추가), 암호 창 취소·빈 입력 비활성·편집 암호 문서 **"읽기 전용으로 열기"**, `CalcToolbarStrip` 읽기 전용 유지(틀 고정 허용) + 글꼴/크기/밑줄/취소선/정렬/날짜/행·열 메뉴 확장, `ImpressSlideSorterPanel`/`ImpressCompactSlidePillBar` 실제 썸네일 렌더링 + 자동 스크롤 + 단일/일괄 삭제 확인 다이얼로그 및 `CalcSheetTabBar` 자동 스크롤 + 시트 삭제 확인 다이얼로그 적용.
> - **테스트 추가(+19건, +4 스위트)**: `CommonUtilitiesR4Test`(신규 +3), `CanvasR4EnhancementsTest`(신규 +5), `LokEngineR4Test`(신규 +2), `DataSecurityAndBaseR4Test`(신규 +6), `EditorViewModelTest`(+3), `ExportFormatTest`(갱신). 전체 **44개 스위트 · 313건 통과(0 실패/오류/스킵)** + `verifyModuleDependencies`·`:app:hiltJavaCompileDebug`·NDK 27 C++20 JNI(`arm64-v8a`/`x86_64`) 통과.
> - **다음 작업 인계**: 묶음 R1~R4 전체 완료 및 `origin/main` 커밋·푸시 반영 완료. 다음 단계는 무점유 Release APK(`scripts/build-android-apk.ps1 -Release` / `scripts/build-android-apk.sh --release`) 재빌드 및 실기기 Full LOK 26.2.7.3 스모크 테스트(5단계) 진행.

- ✔ **캔버스 성능**: 핀치 줌 중 플레이스홀더 깜빡임(이전 배율 타일 대체 그리기 없음), 팬 중 프리페치 매번 취소 + HardwareBuffer 할당/해제 반복, 줌 프레임마다 전체 리컴포지션, Calc 헤더 계산 O(rows)/프레임, 헤더 스와이프 시 행·열 선택, 단일 탭 ~300ms 지연.
- ✔ **data 기타**: sealing 저장마다 PBKDF2 60만 회 + 패키지 전체 메모리 적재, fsync 없는 원자 교체, WebDAV Keystore 일시 오류에 키 재생성·값 삭제, 템플릿 생성이 `BoundedZipReader` 우회(zip bomb·ODF mimetype 규칙 위반), 서명 검증 C14N/XAdES 미지원·패키지 커버리지 미확인, 매크로 스캔이 `<`·`>` 비교식에서 Sub 누락, `OdbSqlEngine` 정규식 파싱(`DECIMAL(10,2)`·`PRIMARY KEY(...)` 가짜 열), 데스크톱 .odb 저장 시 쿼리 폴더 구조 손실.
- ✔ **중복/추상화**: 핸들러 `editUno()`/`emitError()`, `EditorPersistence.runExclusiveWrite {}`, `CollectSideEffects()`·`SnackbarReplacer`, core/common `XmlText`·`AtomicFiles`·`OdfFormats`·`HexColor`, `LokCallbackType` 단일화, `scripts/lok-prebuilt.lock`, `FullLokRuntimeStrategy`/`EmbeddedPreviewRuntimeStrategy`, JNI `withDoc()` + RAII.
- ✔ **리팩터링**: `WorkingCopyCoordinator` 분할(원본 동기화·암호 봉인·내보내기/인쇄·정리) + 세션 단위 Mutex 내재화, 미사용 모듈 의존성 제거(base-studio→lok-engine/jsdialog/editor-shell, suite-editors→data/canvas/common, jsdialog·home→common), `verifyModuleDependencies`의 `check` 연결, `LokInputConnection.kt`·`CalcHeadersOverlay.kt` 분할, `BaseStudioViewModel`의 `Dispatchers.Default` 기본값 제거, M3 colorScheme 누락 23개 롤 완성, `.ps1` 빌드 실패 시 `Write-Error`로 로그 tail 미출력 수정.
- ✔ **고도화**: 충돌 사본 비교/선택 UI, 읽기 전용 SAF "사본으로 편집", 암호 창 취소·읽기 전용 열기, IME `CursorAnchorInfo`/`updateSelection`, `getCommandValues`·UNO 결과 콜백(16) 연결, 슬라이드 정렬기 썸네일·자동 스크롤, Calc 툴바 확장, 시트·슬라이드 삭제 확인.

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
  - 추후 Linux 빌드 호스트에서 크로스 컴파일한 프리빌트 `liblo-native-code.so`를 `core/lok-engine/src/main/jniLibs/<abi>/`에 배치하면 `NativeLokBridge`의 `dlopen`이 이를 찾아 Full LibreOfficeKit 모드 진입을 시도함. *(2026-12-14 정정: `.so` 배치만으로는 동작하지 않음 — 런타임 에셋 번들링·초기화 경로 연동·`paintPartTile` `nMode` 수정 등이 함께 필요. 상단 "★ 최우선 신규 과제" 참조.)*
