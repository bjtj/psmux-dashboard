# psmux dashboard

A web dashboard for managing local services through an installed psmux on Windows.
Built with Clojure, reitit/Ring, H2, htmx, and hyperscript.
The English interface uses Tailwind CSS 4, daisyUI 5, and Lucide icons.

## Installation and first run

Requires Git, JDK 21, Clojure CLI, Node.js 22 or later, PowerShell 7, and psmux.
This guide assumes psmux is already installed. Initial dependency downloads require access to
Maven Central, Clojars, and the npm registry. Run the commands below in PowerShell 7.

### 1. Check the environment

Set `JAVA_HOME` to your JDK 21 installation directory. Replace the example path below.

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
java -version
clojure -Sdescribe
node --version
npm --version
pwsh --version
Get-Command psmux
```

These environment settings apply only to the current terminal. For automatic startup at login,
also configure `JAVA_HOME` and the required CLI paths in your Windows user environment variables.

### 2. Prepare the repository and configuration

```powershell
git clone https://github.com/bjtj/psmux-dashboard.git
cd psmux-dashboard
Copy-Item .env.example .env
notepad .env
```

Copy `.env` only for a new checkout; do not overwrite an existing configuration.
Fill in these two entries. Leave other entries blank to use their defaults.

- `DASHBOARD_ADMIN_USER`: 3–64 ASCII letters, digits, underscores, dots, or hyphens; no spaces.
- `DASHBOARD_ADMIN_PASSWORD`: a password of your choice, 5–256 characters.

The initial administrator is created only when there are no accounts. Afterward, these variables
are optional. Changing them does not update an existing account's password.

### 3. Build and run

Run from the repository root:

```powershell
npm ci
npm run build:css
clojure -M:run
```

Open [http://127.0.0.1:3000](http://127.0.0.1:3000) and sign in with your administrator account.
The server runs in the terminal; press Ctrl+C to stop it. If you configured `DASHBOARD_HOST` or
`PORT`, use the corresponding address and port. The default database file is
`data/dashboard.mv.db`. Its schema is created and upgraded automatically at startup.

Generated CSS is excluded from Git, so build it before starting the server. The Lucide sprite
is included in the repository and does not need to be regenerated for the first run.

## Environment variables and access

The app reads `.env` from its working directory once as UTF-8 and reuses the configuration map.
Precedence is **nonblank OS environment variable → nonblank `.env` value → default**.
Without an `.env` file, OS environment variables and defaults still apply. Restart after changes.

| Name | Default / purpose |
| --- | --- |
| `DASHBOARD_ADMIN_USER` | Initial administrator username; required when no accounts exist |
| `DASHBOARD_ADMIN_PASSWORD` | Initial administrator password, 5–256 characters |
| `DASHBOARD_HOST` | `127.0.0.1`, the address the server listens on |
| `PORT` | `3000`, valid range 1–65535 |
| `DATABASE_URL` | `jdbc:h2:file:./data/dashboard` |
| `PSMUX_BIN` | `psmux`, executable name or path |
| `PSMUX_SHELL` | `pwsh`, PowerShell executable for service commands |
| `PSMUX_NAMESPACE` | `psmux-dashboard`, namespace for managed services |
| `SERVICE_LOG_DIR` | `logs/services`, service log directory |
| `DASHBOARD_SECURE_COOKIE` | `false`; set to `true` for HTTPS deployments |

To use `./data/my` as the database path, set `DATABASE_URL=jdbc:h2:file:./data/my`.
H2 creates `data/my.mv.db`. Local overrides are separate from the project defaults.

The `.env` parser supports `KEY=value`, blank lines, comments starting with `#`, and single-line
quoted values. It preserves `#`, `=`, and Windows path backslashes inside values. Inline comments,
variable substitution, escape processing, and multiline values are unsupported. `.env` is ignored
by Git.

To connect from another device, set `DASHBOARD_HOST=0.0.0.0` and restart. In the browser, use the
server's LAN/Tailscale IP or hostname and `PORT`, rather than `0.0.0.0`. Firewall and network access
must also allow the connection. `localhost` refers to the device running the browser.
The default scope is a trusted local environment. Configure HTTPS and access restrictions before
public exposure. Do not enable Secure Cookie over plain HTTP.

No H2 console is provided. Stop the dashboard before backing up the database.

## Features and permissions

| Feature | Administrator | User |
| --- | --- | --- |
| View service status and open service links | Yes | Yes |
| Register/edit services and view commands | Yes | No |
| Start, stop, restart, and view logs | Yes | No |
| Create and list accounts | Yes | No |
| Choose a theme | Yes | Yes |

Permissions are also enforced on the server. Passwords use PBKDF2-HMAC-SHA256 with 600,000
iterations and random salts. POST requests require CSRF tokens. Login sessions use encrypted,
signed cookies with an eight-hour lifetime, enforced on HTTP requests and WebSocket connections.
Cookies use HttpOnly and SameSite=Strict; enable `DASHBOARD_SECURE_COOKIE` when serving HTTPS.
The encryption key is generated once in ignored `data/session.key`, so login survives dashboard
and browser restarts until expiry. Override its path with `DASHBOARD_SESSION_KEY_FILE`.
Keep this file private and persistent; replacing it invalidates existing login cookies.
Submitting an expired login form redirects to a fresh form with an expiry notice. Credentials
are not replayed automatically; other requests with invalid CSRF tokens remain blocked.
Create accounts through the Add account modal on the Accounts page.
Choose the Administrator or User role.

Service deletion, account editing/deletion, automatic restart after service failure, and background
status collection independent of page requests are not supported.
Open log panels receive updates over the authenticated WebSocket.

## Registering and editing services

Enter a service name, an existing absolute working directory, and a start command. Enter the
directory manually or select it with the folder browser. Browsing targets the dashboard server
and lists up to 500 folders.

Stop mode is either `Interrupt (Ctrl+C)` or `Run stop command`. Interrupt is the default; a stop
command is required only for Run stop command. Health checks are optional. Commands run in the
specified directory through PowerShell 7 with `-NoProfile -NonInteractive -EncodedCommand`,
using the server account's OS permissions.

- Keep the service process in the foreground. Do not simply call `Start-Process` and exit.
- After a stop command succeeds, any remaining managed psmux session is terminated. A failed stop
  command also cancels a restart.
- Interrupt sends Ctrl+C and waits up to 10 seconds for the session to exit. A timeout reports an
  error and cancels a restart without forcibly terminating the session.
- Health checks should return `exit 0` on success and `exit 1` on failure. Use `exit $LASTEXITCODE`
  to propagate an external executable's exit code. Keep checks lightweight and free of side effects:
  they also run during status requests and some control requests.
- Each psmux call, stop command, and health check has a 10-second timeout.

The gear button at the top right of a card loads its current settings for editing. `Apply changes`
saves settings without restarting the service. Start settings apply on the next start, stop
settings on the next stop, and health checks on the next status request. Validation failures
preserve your input. Use `Clear` to remove the Service URL or health check. Selecting Interrupt
disables the stop command input and removes the saved stop command when you apply the changes.

Startup upgrades existing databases for stop modes, optional fields, and service URLs. Legacy
services retain their command stop mode and stored commands. Repeated upgrades do not reset data.

### Service links

Service URL is optional and accepts HTTP/HTTPS addresses up to 2048 characters. Administrators
and users can select `Open service` to open the address in a new tab. Links work independently of
session or health status and do not start services or run health checks. Addresses are resolved
by the user's browser, so enter a server address that is reachable from the intended devices.

## Service status and controls

Cards display session and health status separately.

| Category | Labels |
| --- | --- |
| Session | `Session active`, `No session`, `Session unknown` |
| Health | `Healthy`, `Unhealthy`, `Health unknown`, `Not configured` |
| External run detected | `Out of control`: health check passes without a managed session |

Health checks run even without a managed session. `Out of control` disables all control buttons.
Stop the external process before starting it through the dashboard. A failed health check alone
does not prove that the external process has stopped. Settings and saved logs remain accessible.

Session active disables Start; No session disables Stop. Restart is available in both cases.
Start, Stop, and Restart are all disabled while checking session status, when Session unknown or
Out of control is shown, or while a control job is pending. The server also checks for external
runs during control operations.

An authenticated, same-origin WebSocket at `/service-stream` pushes statistics, status labels,
external-run notices, and control buttons through htmx OOB swaps. Browsers do not poll status
endpoints. Connected tabs share server-side health checks, run every 10 seconds after the previous
check finishes; job changes are checked every 500 ms and pushed without waiting for health checks.
Creating or editing a service refreshes the list and requests a fresh snapshot. The browser
reconnects with backoff, disables controls while disconnected, and receives the current state
after reconnecting. Logout and session expiry close the connection. Health-result ages are
calculated locally. Log panels use subscriptions on the same connection.

### Asynchronous controls

Start, Stop, and Restart return HTTP 202 after queuing a job. Controls are disabled immediately,
and the session label displays `Starting`, `Stopping`, or `Restarting`. WebSocket updates carry
completion and failure results. Version checks prevent delayed HTTP or WebSocket responses from
re-enabling busy controls.
A lost response triggers a status lookup, never an automatic retry of the control command.

Duplicate jobs and settings saves are rejected while a service has a pending job. Different
services can run concurrently, with four workers and up to 64 queued jobs. Restart stops the
service before starting it. Job state does not survive a full dashboard process restart.
Run only one dashboard process per database/namespace.

By default, the dashboard controls only `svc-<DB id>` sessions in the `psmux-dashboard` namespace.
To attach to a session shown on a card, use the following command with its session name. If you
changed `PSMUX_NAMESPACE`, update the `-L` value too.

```powershell
psmux -L psmux-dashboard attach -t svc-1
```

## Service logs

Administrators can open `Logs` on a card to view the latest 200 lines, up to 64 KiB. The bottom
panel subscribes through the existing WebSocket only while open. The server checks subscribed
logs every 500 ms and sends changed tails; identical subscriptions share a read per check.
Closing the panel stops reads, and reconnecting resumes the subscription with the latest tail.
Output is rendered as text with ANSI colors and optional auto-scroll, never interpreted as HTML.

Capture begins with the next dashboard-managed start. Past logs from existing or external runs
cannot be recovered. Health checks and separate stop command output are not captured. If the
session disappears during the one-second startup check, the dashboard reports an error and
points to the logs. This check does not establish application readiness.

Logs are stored in `logs/services/svc-<id>/current.log`; override the directory with
`SERVICE_LOG_DIR`. Each service retains four files of at most 256 KiB, replacing the oldest
output. Individual lines are limited to 16,000 characters. Start timestamps and normal exit
timestamps/codes are recorded, but forced termination may prevent the final entry. Logs may
contain sensitive output and are ignored by Git.

## Appearance

The navbar icon opens Appearance on every page, including login. Choose Light (emerald), Dark,
or System, then select `Apply` to save the preference in this browser. Cancel, Close, backdrop
dismissal, and Escape discard the selection. Light is the default. System follows OS theme
changes; the icon shows the selected mode as a sun, moon, or monitor.

`theme.js` applies the saved preference before CSS loads and synchronizes changes across tabs.
If browser storage is unavailable, switching applies only to the current page.

## Development and validation

Run the commands you need from the repository root. Use separate terminals for the server and
CSS watcher.

```powershell
clojure -P -M:test  # Prepare test dependencies
clojure -M:dev      # Server with automatic Clojure source reload
npm run watch:css   # Watch CSS in a separate terminal
npm run build:css   # Build CSS once
npm run build:icons # Regenerate the sprite after changing the icon list
clojure -M:test     # Tests using in-memory H2 and mocked processes
clojure -M:dev-test # Watcher, error recovery, and session preservation tests
clojure -M:lint     # clj-kondo static checks
pwsh -NoProfile -File tests/dev_scripts_test.ps1
pwsh -NoProfile -File tests/service_runner_test.ps1
node --test tests/*.cjs
git diff --check
```

The optional `clojure -M:smoke` checks real controls in a temporary psmux namespace, then cleans up.
Unlike the regular tests above, it launches real processes.

Development mode uses beholder to watch `.clj` and `.cljc` changes in `src/`. Events are debounced
for 300 ms, then tools.namespace refreshes code and rebuilds the reitit handler. Reload waits for
active requests and jobs to finish; new requests receive HTTP 503 during refresh. Compilation
errors are printed, and recovery is attempted on the next save. `:run` does not watch files.

Jetty, configuration, the H2 datasource, login sessions, jobs, and per-service locks survive
code refreshes. Refreshing does not start or stop managed services. Browser auto-refresh is not
provided. Build CSS and refresh the browser to see CSS, JavaScript, or view changes.
Changes to `.env`, `deps.edn`, the schema, `dev/`, or the stable `jobs.clj` namespace require a
process restart.

| Path | Purpose |
| --- | --- |
| `src/psmux_dashboard/` | Application code |
| `dev/psmux_dashboard/dev.clj` | Development supervisor outside the reload scope |
| `resources/schema.sql` | Initial schema and idempotent upgrades |
| `resources/public/` | Static assets |
| `assets/styles/app.css` | Tailwind CSS and daisyUI source |
| `tests/` | Clojure, JavaScript, and PowerShell tests |
| `scripts/` | Development server lifecycle and icon build scripts |

In a development REPL with the `:dev` paths and dependencies, load `psmux-dashboard.dev` and call
`start!`, `reload!`, or `stop!`. Dependencies are managed through `deps.edn` and
`package-lock.json`.
Clojure CLI does not generate a separate lockfile.

Generated `resources/public/app.css` and `node_modules/` are ignored by Git. Before deployment,
run `npm ci` and `npm run build:css`, and include the generated CSS. Node.js is not required to
run the server once CSS is built. No runtime CDN is used. Write complete class names in Hiccup
`:class` attributes so CSS source detection can find them.

Lucide icons are rendered with `views/icon`. Update the list in `scripts/build-icons.mjs`, run
`npm run build:icons`, and commit both the sprite and license in `resources/public/vendor/lucide/`.
No separate icon initialization is required after htmx swaps.

## psmux development server and startup at login

Prepare `.env`, JDK 21, Clojure CLI, psmux, and built CSS first. Run the command for the action
you need. Scripts locate the repository root relative to their own location.

```powershell
pwsh -NoProfile -File scripts/dev-start.ps1  # Start in the background
pwsh -NoProfile -File scripts/dev-status.ps1 # Check the session and HTTP endpoint
pwsh -NoProfile -File scripts/dev-attach.ps1 # Attach a terminal
pwsh -NoProfile -File scripts/dev-restart.ps1
pwsh -NoProfile -File scripts/dev-stop.ps1
```

- Runs `clojure -M:dev` in the `dashboard` session of the `psmux-dashboard-dev` namespace.
  It does not terminate the managed-service namespace.
- Other checkouts share the same development session name; do not run them concurrently.
  Stop any dashboard started by another method first.
- Uses `PORT`, `DASHBOARD_HOST`, and `PSMUX_BIN` from `.env` and nonblank OS environment variables.
  Aborts on a port conflict and waits up to 120 seconds for a `/login` response with the dashboard
  marker. This readiness check does not verify successful authentication.
- Stop sends Ctrl+C and waits 30 seconds by default. Failure does not force termination or proceed
  with a restart. For start/restart, `-TimeoutSeconds` controls the startup wait.
- `dev-status.ps1` returns exit code 0 only when both the session and HTTP endpoint are healthy;
  otherwise, it returns 1.
- In an attached console, Ctrl+B followed by D detaches and leaves the server running.
  Ctrl+C requests shutdown.
- Control and console output are recorded in `logs/dev-control-*.log` and `logs/dev-server-*.log`.
  These files are not deleted automatically; remove old logs as needed.

Register or remove automatic startup for the current user's login:

```powershell
pwsh -NoProfile -File scripts/dev-startup-install.ps1
pwsh -NoProfile -File scripts/dev-startup-uninstall.ps1
```

Registration creates a hidden PowerShell shortcut in the Startup folder without starting the
server immediately. Removing it does not stop a running server. The scripts do not change or
bypass execution policies; use an environment that permits local scripts. JDK and CLI paths must
also be available at login. Before moving the repository, unregister from the old location and
register again at the new one. This starts the server at login; it is not a Windows service that
automatically recovers from failures or guarantees continued execution after logout.

## Troubleshooting

- **Missing styles:** Run `npm ci` and `npm run build:css` from the repository root, then refresh.
- **Wrong Java version:** Check `java -version` and `JAVA_HOME`. Development scripts require JDK 21.
- **Command not found:** Check paths with `Get-Command clojure, pwsh, psmux` in PowerShell 7.
  If the psmux executable link is broken, repair the installation or set `PSMUX_BIN` to the actual
  executable path.
- **Port already in use:** Check the existing dashboard or process using the port, then stop it
  or change `PORT`. Do not run multiple dashboards against the same database/namespace.
- **Administrator initialization fails:** Check both administrator entries in `.env` and the
  username/password rules. Editing `.env` does not reset an existing account's password.
- **Settings do not apply:** Nonblank OS environment variables override `.env`. Restart the
  running dashboard after configuration changes.
- **Development server fails to start:** Check `dev-status.ps1`, `dev-attach.ps1`, and
  `logs/dev-server-*.log`. A readiness timeout may leave the session running; inspect it before
  restarting.
- **psmux session not found:** Check the card's session name and the `-L` namespace. The default
  psmux server, managed services, and development server use separate namespaces.
- **Service exits immediately:** Check the card's Logs, working directory, and start command.
  Ensure the server account can run the command and that it keeps a foreground process alive.

## References

- [psmux scripting](https://github.com/psmux/psmux/blob/master/docs/scripting.md)
- [htmx](https://htmx.org/docs/)
- [hyperscript](https://hyperscript.org/docs/)
- [Lucide](https://lucide.dev/guide/)
