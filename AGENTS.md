# Repository Guidelines

## Project Structure & Module Organization

This Windows dashboard manages installed psmux services with Clojure, reitit/Ring, H2, htmx, and
hyperscript. Application namespaces live in `src/psmux_dashboard/`: `core` starts Jetty, `web`
handles routing and authorization, `views` renders HTML, `db` owns SQL, `auth` hashes passwords, and
`service` coordinates the `process` adapter.

Keep the schema in `resources/schema.sql`, static assets in `resources/public/`, and tests in
`tests/psmux_dashboard/`. Local H2 files belong in ignored `data/`.

`directories` lists server folders for administrators. Service stop modes are `command` and
`interrupt`; health checks are optional. Keep schema upgrades idempotent and preserve existing
services' command stop mode.

## Build, Test, and Development Commands

Use JDK 21, Clojure CLI, Node.js 22+, PowerShell 7, and installed psmux.

- `clojure -P -M:test`: download dependencies.
- `npm ci`: install pinned Tailwind CSS, daisyUI, and Lucide build dependencies.
- `npm run build:icons`: regenerate the selected Lucide sprite and license.
- `npm run build:css`: generate `resources/public/app.css` before running or packaging.
- `npm run watch:css`: watch CSS/Hiccup changes in a separate development terminal.
- `clojure -M:run`: start the dashboard at `127.0.0.1:3000`.
- `clojure -M:dev`: start development mode with debounced beholder/tools.namespace refresh.
- `clojure -M:dev-test`: verify watcher events, reload recovery, and session preservation.
- `clojure -M:test`: run the automated suite.
- `clojure -M:lint`: run clj-kondo on source and tests.
- `pwsh -NoProfile -File tests/dev_scripts_test.ps1`: test dev scripts with mocked processes.
- `git diff --check`: check tracked changes for whitespace errors.

CSS source lives in `assets/styles/app.css`; generated CSS and `node_modules/` are ignored. Use
daisyUI components with emerald (light) and dark themes and Tailwind layout utilities. Write full
class strings in
Hiccup `:class` attributes for source detection. Commit `package-lock.json`. Follow `README.md` for
initial credentials. Pin Clojure dependencies in `deps.edn`.

`config.clj` loads `.env` once at startup and caches the settings map. Nonblank OS environment
variables override file values. Keep `.env.example` updated when adding settings; never track
`.env`.

The stable supervisor in `dev/` preserves settings and sessions across refreshes. Resolve
application Vars afresh there; never retain aliases to reloadable namespaces. Environment,
dependency, schema, and supervisor edits require a process restart.

Login sessions use encrypted cookies with an eight-hour expiry. `session.clj` initializes a
persistent random key in ignored `data/session.key` (override with `DASHBOARD_SESSION_KEY_FILE`).
Never commit this key. Preserve the key across restarts and validate expiry for HTTP and WebSocket.

## Coding Style & Naming Conventions

Use two-space indentation, kebab-case function and namespace names, and underscore-separated
namespace directories. Mark mutating functions with `!` and predicates with `?`. Parameterize SQL
and escape user content with Hiccup. Isolate process execution from HTTP handlers. Keep authored
code lines at 100 characters or fewer. Separate function definitions with one blank line. Run
clj-kondo; no automatic formatter is configured. Generated files, dependency lockfiles, and vendored
libraries are exempt from the line limit.

Use `views/icon` for Lucide icons. Keep visible text labels; decorative SVGs use `aria-hidden`.
Add icon names to `scripts/build-icons.mjs`, run `npm run build:icons`, and commit the sprite
and license in `resources/public/vendor/lucide/`.
No browser initialization is needed after htmx swaps.

## UI Design Rules

- Remove taglines, brand subtitles, and eyebrow/overline copy.
- Remove instructional copy that explains how actions work.
- Use radio buttons when a selection has three or fewer options.
- Avoid duplicate UI code: implement reusable components for UI used in two or more places.
- Prevent layout shifts on state changes. Reserve space and keep component dimensions stable
  across loading, success, error, and other states.
- Reserve only minimal space for messages while keeping layouts stable across state changes.
  Avoid excessive blank space when no message is present.

## Website Language

Use English for all web pages, including labels, buttons, titles, validation errors, status
messages, and accessibility text. Set the HTML language to `en`. Preserve user-entered names and
paths as provided.

## Testing Guidelines

Use `clojure.test`, `*_test.clj` filenames, isolated in-memory H2 databases, and a mocked process
adapter. Cover permissions, CSRF, invalid input, command failures, and restart ordering without
touching real services. Add new test namespaces to `test_runner.clj`. No numeric coverage threshold
is established.

## Commit & Pull Request Guidelines

There is no commit history from which to infer a convention. Use concise, imperative commit
subjects, such as `Add session list view`, and keep commits focused.

Pull requests should explain the purpose, summarize behavior changes, link relevant issues, and list
validation performed. Include screenshots for visible interface changes. Explicitly identify checks
that could not be run.

## Security & Configuration

Never commit credentials or H2 data. Preserve administrator-only mutations and dedicated psmux
namespaces. Commands run with the server account's permissions; never interpolate service names into
shell commands. Keep local-only binding as the default.

Development lifecycle scripts live in `scripts/dev-*.ps1`. They use the dedicated
`psmux-dashboard-dev` namespace and must never terminate managed-service namespaces.
Startup shortcut registration is explicit and per-user; do not register it as part of tests.


## Service Logs

`logs.clj` reads bounded tails; `resources/service-runner.ps1` captures future managed launches.
Keep log endpoints and WebSocket subscriptions administrator-only and render output as text.
Subscribe through the status WebSocket only while the log panel is open; stop reads on unsubscribe.
Check bounded tails every 500 ms and send only changes. Resume subscriptions after reconnecting.
Store logs under ignored `logs/services/` (override with `SERVICE_LOG_DIR`). Retain four files of
256 KiB per service and serve at most 200 lines within a 64 KiB read budget. Never start services
in tests. Run `pwsh -NoProfile -File tests/service_runner_test.ps1` for capture and rotation,
and `node --test tests/log_polling_test.cjs` for log subscription and panel lifecycle checks.


## Background Service Controls

`jobs.clj` is a stable namespace: preserve its state and locks across refreshes and resolve
application Vars only inside its code read lock. Supervisor reloads take the matching write lock.
Changes to this namespace require a process restart. Reserve jobs before acknowledging HTTP 202;
reject duplicate actions and settings saves atomically. Keep job versions on status fragments
so delayed polls cannot re-enable busy controls. Never retry a mutation after a lost HTTP response.
Test with mocked processes and `node --test tests/control_polling_test.cjs`.


Appearance preferences live in browser localStorage. Keep `theme.js` synchronous before CSS to
avoid an incorrect initial theme. System mode follows `prefers-color-scheme`; Light remains the
default. Preserve semantic daisyUI colors in both themes.
Test with `node --test tests/theme_test.cjs`.

Service status uses the authenticated, same-origin `/service-stream` WebSocket. Keep control
mutations on CSRF-protected HTTP POSTs and retain the single recovery GET after a lost response.
`stream.clj` is stable across refreshes, resolves application Vars under the jobs code read lock,
and requires a process restart after edits. Stop shared health checks when no clients remain.
Test streaming with `tests/psmux_dashboard/stream_test.clj` and
`node --test tests/service_stream_test.cjs`; never start real services in tests.

Appearance radio changes are drafts: only Apply changes the theme and storage. All dismissals
discard the draft; reopening restores the applied mode.

Let daisyUI components choose their own foreground colors; do not override them with text color
utilities. Use badge-ghost for neutral labels instead of forcing text colors on soft neutral badges.

Track control requests by XMLHttpRequest, not the triggering form. htmx can re-emit completion
from an ancestor after outerHTML swaps; release pending state on completion or transport termination.

Service URLs are optional HTTP/HTTPS addresses, independent of health checks. Validate them
and use target=_blank with rel="noopener noreferrer" for links available to both roles.
