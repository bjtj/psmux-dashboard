# psmux dashboard

psmux 기반 로컬 서비스 관리 대시보드입니다. Clojure + reitit/Ring으로 HTML을 렌더링하고, htmx로 상태를 갱신하며, hyperscript로 다이얼로그와 작업 확인을 처리합니다. 계정 및 서비스 설정은 H2에 저장합니다.

## 실행

Windows, JDK 21, Clojure CLI, Node.js 22 이상, PATH에 설치된 `psmux` 및 PowerShell 7 (`pwsh`)이 필요합니다. 최초 의존성 설치에는 Maven Central/Clojars 및 npm 레지스트리 접근이 필요합니다.

저장소 루트의 `.env`에 `DASHBOARD_ADMIN_USER`와 `DASHBOARD_ADMIN_PASSWORD`(5자 이상)를 입력하세요. 새 체크아웃에서는 `.env.example`을 `.env`로 복사합니다. 나머지 항목은 빈 값이면 기본값을 사용합니다.

```powershell
npm ci
npm run build:css
clojure -M:run
```

[http://127.0.0.1:3000](http://127.0.0.1:3000)에 접속합니다. 계정 생성 이후에는 관리자 환경변수가 없어도 시작합니다. 기존 비밀번호를 환경변수로 덮어쓰지는 않습니다. 기본 DB는 `data/dashboard.mv.db`입니다.

## 기능과 권한

| 기능 | 관리자 | 일반 사용자 |
| --- | --- | --- |
| 서비스 상태 조회 | 가능 | 가능 |
| 서비스 등록·명령 조회 | 가능 | 불가 |
| 시작·종료·재시작 | 가능 | 불가 |
| 계정 생성·목록 조회 | 가능 | 불가 |

역할은 서버에서도 검사합니다. 비밀번호는 PBKDF2-HMAC-SHA256(600,000회, 무작위 솔트)으로 해시하고, POST 요청에는 CSRF 토큰이 필요합니다. 서버 메모리 세션을 사용하므로 앱 재시작 시 다시 로그인해야 합니다.

## 서비스 등록과 제어

서비스 이름, 존재하는 절대 실행 경로, 실행 명령을 입력합니다. 실행 경로는 직접 입력하거나 **폴더 탐색**에서 드라이브·하위 폴더·상위 폴더를 이동해 선택합니다. 탐색 대상은 접속한 PC가 아니라 대시보드 서버이며 관리자만 접근할 수 있습니다. 폴더 목록은 최대 500개를 표시합니다.

종료 방식은 **인터럽트 (Ctrl+C)** 또는 **종료 명령 실행**을 선택합니다. 기본값은 인터럽트이며 종료 명령은 명령 실행 방식을 선택한 경우에만 필수입니다. Health check는 선택 항목입니다. 명령은 실행 경로에서 `pwsh -NoProfile -NonInteractive -EncodedCommand`로 실행되며 서버 계정의 OS 권한으로 동작합니다.

- 실행 명령은 프로세스를 전경에서 유지해야 합니다. `Start-Process`만 호출하고 끝내는 형태는 피하세요.
- 종료 명령은 해당 서비스에 정상 종료를 요청합니다. 성공하면 남은 해당 psmux 세션을 종료합니다. 명령 실패 시 강제 종료나 재시작을 진행하지 않습니다.
- 인터럽트 방식은 `send-keys ... C-c` 전송 후 최대 10초간 세션 종료를 확인합니다. 종료되지 않으면 오류를 표시하고 재시작을 중단하며, 강제로 세션을 종료하지 않습니다. 서비스가 Ctrl+C를 처리해야 합니다.
- health check는 부작용 없이 성공 시 `exit 0`, 실패 시 `exit 1`을 반환하세요. 외부 실행 파일은 `exit $LASTEXITCODE`로 종료 코드를 전달하세요.
- psmux 호출 및 종료·health check 제한 시간은 각각 10초입니다.
- 상태는 10초마다 갱신합니다. 관리 세션이 있으면 `정상`, `점검 실패`, `실행 중 · 상태 검사 없음`으로 표시합니다. 관리 세션이 없어도 health check를 실행하며, 성공 시 `외부 실행 중 · 정상`, 실패 시 `중지됨 · 상태 확인 실패`로 표시합니다. 관리 세션과 health check가 모두 없으면 `관리 세션 없음 · 외부 실행 여부 확인 불가`로 표시합니다. 조회 자체에 예외가 발생하면 `확인 불가`입니다.
- 외부 실행 중에는 시작·종료·재시작 버튼을 비활성화하고 외부 실행을 먼저 종료하도록 안내합니다. 서버도 제어 요청 직전에 상태를 확인해 차단합니다. 외부 종료 후 health check가 실패하면 다음 갱신부터 시작할 수 있습니다. Health check 실패만으로 외부 프로세스 종료를 보장하지는 않습니다.
- Health check는 화면 조회와 관리 세션이 없는 서비스의 제어 요청에서도 실행되므로 가볍고 부작용 없이 작성하세요.

기존 DB는 시작 시 종료 방식 컬럼 추가와 선택 항목의 NULL 허용을 자동 적용합니다. 기존 서비스는 `종료 명령 실행` 방식과 저장된 명령을 유지합니다. 반복 실행해도 데이터가 초기화되지 않습니다.

`psmux -L psmux-dashboard` 네임스페이스의 `svc-<DB id>` 세션만 제어합니다. 재시작은 종료 후 시작하며 앱 내 제어 요청은 직렬화됩니다. 하나의 DB/네임스페이스에 하나의 대시보드 프로세스를 실행하세요.

## 환경변수

앱 시작 시 작업 디렉터리의 `.env`를 UTF-8로 한 번 읽고, OS 환경변수와 병합한 설정 맵을 재사용합니다. 우선순위는 **비어 있지 않은 OS 환경변수 → 비어 있지 않은 `.env` 값 → 기본값**입니다. 파일이 없어도 환경변수와 기본값으로 실행할 수 있습니다. 설정 변경은 앱 재시작 후 반영됩니다.

`KEY=value`, 빈 줄, `#`으로 시작하는 주석, 한 줄짜리 작은따옴표/큰따옴표 값을 지원합니다. 값 내부의 `#`, `=`, Windows 경로의 역슬래시는 그대로 보존합니다. 인라인 주석, 변수 치환, 이스케이프 해석, 여러 줄 값은 지원하지 않습니다. `.env`는 Git에서 제외하고 `.env.example`만 공유합니다.

| 이름 | 기본값 / 용도 |
| --- | --- |
| `DASHBOARD_ADMIN_USER` | 최초 관리자 아이디 (첫 실행 시 필수) |
| `DASHBOARD_ADMIN_PASSWORD` | 최초 관리자 비밀번호 (첫 실행 시 필수, 5자 이상) |
| `DASHBOARD_HOST` | `127.0.0.1` |
| `PORT` | `3000` |
| `DATABASE_URL` | `jdbc:h2:file:./data/dashboard` |
| `PSMUX_BIN` | `psmux` 실행 파일 |
| `PSMUX_SHELL` | `pwsh` 실행 파일 |
| `PSMUX_NAMESPACE` | `psmux-dashboard` |
| `DASHBOARD_SECURE_COOKIE` | HTTPS 리버스 프록시 배포 시 `true` |

기본 사용 범위는 신뢰할 수 있는 로컬 환경입니다. 외부 공개 전에 HTTPS와 네트워크 접근 제한을 구성하세요. H2 콘솔은 제공하지 않습니다. DB 백업은 앱을 종료한 후 수행하세요.

## 개발

```powershell
clojure -P -M:test # 의존성 준비
npm ci             # 고정된 CSS 빌드 의존성 설치
npm run build:css  # Tailwind CSS + daisyUI 정적 CSS 생성
npm run watch:css  # 별도 터미널에서 CSS 감시 빌드
clojure -M:run     # 서버 실행 (먼저 CSS 빌드)
clojure -M:dev     # 개발 서버: Clojure 소스 저장 시 자동 재평가
clojure -M:dev-test # 파일 감시·오류 복구·로그인 유지 통합 검증
clojure -M:test    # clojure.test, 메모리 H2, 가짜 프로세스 실행기
clojure -M:lint    # clj-kondo 정적 검사
clojure -M:smoke   # 선택: 임시 psmux 네임스페이스에서 실제 제어 검증 후 정리
git diff --check
```

개발 서버는 `beholder`로 `src/`의 `.clj`·`.cljc` 생성/수정/삭제를 감시합니다. 연속 이벤트는 300ms로 묶고, `tools.namespace`로 의존 순서에 맞춰 갱신한 뒤 reitit 핸들러를 다시 만듭니다. 갱신 전 진행 중인 요청이 끝나기를 기다리며 새 요청에는 HTTP 503을 반환합니다. 구문·컴파일 오류가 나면 터미널에 오류를 출력하고 503 상태를 유지하다가 다음 저장 시 복구를 시도합니다.

Jetty, 최초 설정 맵, H2 데이터소스, 로그인 세션 저장소, 서비스 제어 락은 유지됩니다. 코드 갱신은 psmux 서비스를 시작하거나 종료하지 않습니다. 브라우저 자동 새로고침은 제공하지 않으므로 화면은 새로고침하세요. CSS는 `npm run watch:css` 또는 `npm run build:css` 후 브라우저 새로고침으로 반영하며 JS도 새로고침이 필요합니다. `.env`·`deps.edn`·DB 스키마·`dev/` 변경은 개발 프로세스를 재시작하세요. `:run`은 파일 감시를 사용하지 않습니다.

UI는 Tailwind CSS 4 + daisyUI 5의 `emerald` 테마를 사용합니다. `assets/styles/app.css`가 CSS 소스이며 `resources/public/app.css`는 빌드 결과로 Git에서 제외합니다. 배포 전 `npm ci && npm run build:css`를 실행하고 생성된 CSS를 포함하세요. CSS가 준비된 서버 실행에는 Node.js가 필요하지 않습니다. 컴포넌트는 daisyUI 클래스로, 배치·반응형은 Tailwind 유틸리티로 구성합니다. Hiccup의 `:class`에는 완전한 클래스 이름을 작성해야 소스 탐지가 가능합니다. 런타임 CDN은 사용하지 않습니다.

감시와 서버 수명주기를 관리하는 코드는 `dev/psmux_dashboard/dev.clj`에 있으며 갱신 대상 밖에 있습니다. `:dev` 의존성과 경로를 사용하는 개발 REPL에서 해당 네임스페이스를 로드하면 `psmux-dashboard.dev/start!`, `reload!`, `stop!`을 사용할 수 있습니다. 개발 통합 테스트는 고유 이름의 임시 소스 파일과 메모리 DB를 만들고 종료 시 정리하며 실제 psmux 서비스에는 접근하지 않습니다.

`src/psmux_dashboard/`에 앱 모듈, `resources/schema.sql`에 스키마, `resources/public/`에 정적 파일, `tests/`에 테스트가 있습니다. 의존성 버전은 `deps.edn`에 고정합니다. Clojure CLI는 별도 잠금 파일을 생성하지 않습니다. 스키마는 첫 실행에 생성되며 이후 변경에는 마이그레이션이 필요합니다.

현재 범위에는 서비스·계정 수정/삭제, 로그 스트리밍, 자동 재시작, 백그라운드 상태 수집이 포함되지 않습니다.

참고: [psmux scripting](https://github.com/psmux/psmux/blob/master/docs/scripting.md), [htmx](https://htmx.org/docs/), [hyperscript](https://hyperscript.org/docs/).

Lucide 아이콘은 `views/icon`으로 렌더링하며, 텍스트 레이블을 함께 유지합니다.
사용하는 아이콘만 `resources/public/vendor/lucide/icons.svg`에 묶어 로컬로 제공합니다.
아이콘을 추가할 때 `scripts/build-icons.mjs`의 목록을 수정하고 `npm run build:icons`를 실행하세요.
생성된 SVG와 라이선스는 함께 커밋합니다. htmx 갱신 후 별도 JavaScript 초기화는 필요 없습니다.
공식 문서: https://lucide.dev/guide/

관리자는 서비스 카드 오른쪽 위 기어에서 최신 설정을 불러와 편집할 수 있습니다.
`Apply changes`는 설정만 저장하며 서비스를 자동 재시작하지 않습니다.
시작 설정은 다음 시작, 종료 설정은 다음 종료, health check는 다음 조회부터 적용됩니다.
`Clear`로 health check를 지울 수 있고, `Clear and use interrupt`는 종료 명령을 제거합니다.
편집 모달은 10초 목록 갱신과 분리되어 있으며, 검증 실패 시 입력값을 유지합니다.

서비스 상태는 daisyUI Status 표시점과 Badge로 표시합니다.
외부 실행이 확인된 경우에만 별도 `External` Badge를 표시합니다.
상태 옆 초 표시는 마지막 조회 결과가 화면에 반영된 후 경과 시간이며,
브라우저에서 계산하므로 추가 서버 요청이 없습니다. 기존 10초 조회 주기는 유지됩니다.
조회가 실패하면 기존 결과의 경과 시간이 계속 증가합니다.

## psmux 개발 서버 스크립트 (PowerShell 7)

아래 명령은 저장소 루트에서 실행합니다. 스크립트는 자신의 위치를 기준으로 프로젝트
루트를 찾으므로 다른 작업 디렉터리에서 절대 경로로 호출해도 됩니다.
먼저 JDK 21의 `JAVA_HOME`, Clojure CLI, psmux를 준비하고 CSS를 빌드하세요.

```powershell
npm ci
npm run build:css
pwsh -NoProfile -File scripts/dev-start.ps1
pwsh -NoProfile -File scripts/dev-status.ps1
pwsh -NoProfile -File scripts/dev-attach.ps1
pwsh -NoProfile -File scripts/dev-restart.ps1
pwsh -NoProfile -File scripts/dev-stop.ps1
```

- 개발 서버는 `psmux-dashboard-dev` 네임스페이스의 `dashboard` 세션에서 실행됩니다.
  명령은 `clojure -M:dev`이며 관리 대상 서비스의 네임스페이스는 변경하지 않습니다.
- 같은 이름의 세션은 하나만 사용합니다. 다른 체크아웃도 이 이름을 공유하므로 동시에
  실행하지 마세요. 기존 서버가 다른 방식으로 실행 중이면 먼저 종료하세요.
- 시작은 `.env` 및 비어 있지 않은 OS 환경변수의 `PORT`, `DASHBOARD_HOST`, `PSMUX_BIN`을
  사용합니다. 다른 포트 사용자가 있으면 중단하고, HTTP 준비 완료까지 최대 120초 기다립니다.
  HTTP 준비 확인은 `/login`의 응답과 대시보드 표식을 확인하며 인증 상태는 확인하지 않습니다.
- 종료는 Ctrl+C 전송 후 최대 30초 기다립니다. 실패하면 강제 종료하지 않으며 재시작도
  진행하지 않습니다. 시작·재시작의 `-TimeoutSeconds`는 시작 대기 시간에 적용됩니다.
- `dev-status.ps1`은 세션과 HTTP가 모두 정상일 때 종료 코드 0, 그 외에는 1을 반환합니다.
- 콘솔에서 Ctrl+B → D로 분리하면 계속 실행됩니다. Ctrl+C는 서버 종료 요청입니다.
- `logs/dev-control-*.log`에 제어 결과, `logs/dev-server-*.log`에 서버 콘솔 기록을 남깁니다.
  로그는 Git에서 제외됩니다. 자동 삭제하지 않으므로 필요에 따라 오래된 로그를 정리하세요.
- `.env`, 의존성, 스키마, `dev/` 변경은 재시작해야 합니다. 일반 `src/` 변경은 자동 반영됩니다.

현재 사용자의 로그인 시 자동 시작을 등록하거나 해제하려면 다음 명령을 실행합니다.
등록 자체는 서버를 시작하지 않으며 해제해도 실행 중인 서버는 종료하지 않습니다.

```powershell
pwsh -NoProfile -File scripts/dev-startup-install.ps1
pwsh -NoProfile -File scripts/dev-startup-uninstall.ps1
```

등록 스크립트는 시작프로그램 폴더에 숨김 PowerShell 실행 바로가기만 만듭니다.
실행 정책을 변경하거나 우회하지 않습니다. 로컬 스크립트 실행이 허용된 환경에서 사용하세요.
로그인 환경에서도 JDK와 CLI 경로를 찾을 수 있도록 사용자 환경변수를 설정해야 합니다.
저장소를 이동하면 기존 위치에서 바로가기를 해제한 뒤 새 위치에서 다시 등록하세요.
이 방식은 로그인 시 시작하며, 로그아웃·재부팅을 넘어 프로세스를 유지하거나 장애 후
자동 복구하는 Windows 서비스가 아닙니다.

실제 서비스를 시작하지 않는 스크립트 검증:

```powershell
pwsh -NoProfile -File tests/dev_scripts_test.ps1
```

주기 조회는 `/service-status`에 10초마다 한 번 요청하고 htmx OOB 교체로 통계,
서비스 상태 라벨, 외부 실행 안내 및 제어 버튼만 갱신합니다. 카드 본문과 명령 펼침 상태는
유지됩니다. 등록·편집 후에는 전체 목록을 새로 반영합니다.
경과 시간은 health check가 설정된 서비스에만 표시합니다. 미설정 서비스도 psmux 세션
조회는 계속하며, health check 결과의 경과 시간은 표시하지 않습니다.


## Service logs

Administrators can open `Logs` on each service card. The modal fetches the latest 200 lines
(up to 64 KiB) every two seconds while open and supports optional auto-scroll.
Output is rendered as text. Log endpoints require administrator access.

Capture begins on the next dashboard-managed start. Existing and external runs cannot be
recovered. Health checks and separate stop commands are not captured. If the session disappears
within the one-second startup check, the dashboard reports an error and points to the logs.
This check does not establish application readiness.

Files live in `logs/services/svc-<id>/current.log`; override with `SERVICE_LOG_DIR` and restart
the dashboard. Each service retains four files of at most 256 KiB, replacing the oldest output.
Individual lines are truncated to 16,000 characters. Start timestamps and normal exit timestamps
and codes are recorded; forced termination can prevent the final entry. Logs may contain sensitive
service output and are ignored by Git.

Validate capture and rotation without starting registered services:

```powershell
pwsh -NoProfile -File tests/service_runner_test.ps1
node --test tests/log_polling_test.cjs
```


Service cards show session and health independently: `Session active`, `No session`, or
`Session unknown` on the left; `Healthy`, `Unhealthy`, `Health unknown`, or `Not configured`
on the right. Health ages appear only when a check is configured. A passing health check without
a managed session displays `Out of control` and disables Start, Stop, and Restart. Stop that
external process before starting it through the dashboard. Settings and saved logs remain available.

Start is disabled while the session is active; Stop is disabled when there is no session.
Restart remains available in both cases. All three controls are disabled when session status is
unknown or the service is out of control. The status refresh updates these buttons every 10 seconds.


## Asynchronous service controls

Start, Stop, and Restart return HTTP 202 after queuing a background job. The card disables all
three controls immediately and displays Starting, Stopping, or Restarting while polling that
service every second. Completion refreshes session and health labels; failures appear on the card.
The normal 10-second refresh continues, and versioned updates prevent stale responses from
unlocking controls. A lost response triggers a status lookup, never an automatic action retry.

Only one job per service is accepted, and settings cannot be saved while it is queued or running.
Different services can run concurrently (four workers, up to 64 queued jobs). Jobs and per-service
locks survive development namespace refreshes. Reload waits for active jobs before unloading code;
this does not restart managed services. Full dashboard process restarts do not preserve job state.
Changes to the stable `jobs.clj` namespace or development supervisor require a dashboard restart.

Run `node --test tests/control_polling_test.cjs` to check immediate disabling and stale responses.
The Clojure suite covers duplicate requests, concurrent services, edit conflicts, and failures.


## Appearance

The navbar icon opens Appearance on every page, including login. Choose Light (emerald), Dark,
or System using the large option cards, then press Apply to save in this browser and close the modal.
Cancel, Close, backdrop dismissal, and Escape discard the selection. Light is the initial default.
System follows OS color-scheme changes. The icon shows the selected mode: sun, moon, or monitor.
`theme.js` applies the saved preference before loading CSS and synchronizes changes across tabs.
If browser storage is blocked, switching still works for the current page.

Run `node --test tests/theme_test.cjs` to verify persistence, system changes, and storage fallback.


## Service links

Add an optional Service URL when creating or editing a service. HTTP and HTTPS addresses are
supported, up to 2048 characters. Clear the field to remove the link. Existing services start with
no URL. Administrators and viewers can use Open service to open the address in a new tab regardless
of session or health status. Links do not start services or run health checks.

Addresses are resolved by the user's browser. Use the server's Tailscale IP or hostname when
accessing from another device; localhost points to the device running the browser.
The idempotent schema upgrade adds a nullable service_url column on dashboard startup.
