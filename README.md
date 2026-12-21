# AI Website Health & API Monitoring Agent

Java CLI agent that scans a website (desktop and mobile web) and an uploaded mobile app build, finds broken links, captures and validates API calls, explains likely root causes, and writes one bug report.

## One build, three sections
| Section | Input | Checks |
|---|---|---|
| Web (desktop) | site URL | links, XHR/fetch APIs, console errors |
| Mobile web | same URL, emulated Pixel 7 (412x915, touch, mobile UA) | same as web, plus viewport meta tag |
| Mobile app build | `.apk` / `.ipa` dropped in `app/` | manifest flags (debuggable, cleartext, backup, targetSdk, sensitive permissions), embedded secrets (Google/AWS keys, private keys), cleartext `http://` endpoints, and health of first-party endpoints found inside the build |

```
cp ~/Downloads/snapdeal.apk app/
# or point to a file anywhere on your machine:
#   ... https://www.snapdeal.com --app ~/Downloads/snapdeal.apk
java -jar target/ai-website-health-api-monitoring-agent-1.0-SNAPSHOT.jar https://www.snapdeal.com --max-pages 3
```
App scanning is static: the build is never installed or run, so in-app API traffic is not captured. Endpoints are taken from strings in the package and only hosts under the target domain are probed. A 4xx from such a URL is capped at MEDIUM because the app may append a path at runtime. IPA support reads embedded strings only. `.aab` and `.xapk` are not supported.
From a terminal use `./scan.sh app`, `./scan.sh web`, `./scan.sh mobile` or `./scan.sh all [url] [options]`.
Pick sections with `--only`: `--only web`, `--only mobile`, `--only app`, or combine like `--only web,mobile`. In IntelliJ use the run configurations "Scan Web only", "Scan Mobile Web only", "Scan App only" and "Scan All".
Other switches: `--no-web`, `--no-mobile`, `--no-app` or `--app PATH` (file or folder, alias `--app-dir`) to change what runs.


## What it does
1. Opens the page in headless Chromium (Playwright). Falls back to plain HTTP if no browser is available.
2. Extracts links and assets (`a`, `link`, `img`, `script`, `iframe`, `source`, media) from the rendered DOM. `--max-pages N` crawls internal pages.
3. Checks each link in parallel (HEAD, then GET if HEAD is rejected). Detects 4xx/5xx, timeouts, DNS, TLS, refused connections, redirect loops.
4. Captures XHR/fetch traffic and failed requests, plus JS console errors.
5. Validates APIs: status, response time, JSON validity, error payloads on 2xx, optional schema rules.
6. Maps each failure to a root cause and fix, and flags hosts with 3+ failures as a host-level problem.
7. Writes `reports/report.md` and `reports/report.json`. With `OPENAI_API_KEY` set, the executive summary is written by an LLM (only finding metadata is sent, never response bodies). Otherwise a rule-based summary is used.

## Build and run
```
mvn package
java -cp target/ai-website-health-api-monitoring-agent-1.0-SNAPSHOT.jar com.microsoft.playwright.CLI install chromium   # one time
java -jar target/ai-website-health-api-monitoring-agent-1.0-SNAPSHOT.jar https://example.com --max-pages 5
```
Options: `--max-pages`, `--timeout-ms`, `--slow-ms`, `--threads`, `--out`, `--rules`, `--no-browser`, `--app-dir`, `--no-web`, `--no-mobile`, `--no-app`.
Exit code is 1 when a HIGH or CRITICAL finding exists, so it can gate CI.

## API rules file
```json
[{"urlContains": "/api/users", "method": "GET", "expectedStatus": 200, "maxResponseMs": 800,
  "required": {"id": "number", "name": "string"}}]
```
Types: string, number, boolean, object, array. For array responses the first element is checked.

Optional env: `OPENAI_BASE_URL` (any OpenAI-compatible endpoint), `OPENAI_MODEL`.

## Reports
`reports/report.html` is a static, colour-coded report with a title page, one coloured section per platform (web, mobile web, app) and severity-coloured finding cards. It needs no JavaScript and prints cleanly to PDF. Keep it next to the `screenshots/` folder so the images show.

## Dashboard
Every run writes a static dashboard next to the reports: `reports/index.html` (+ `report-data.js`, `report.json`, `report.md`).
Open `reports/index.html` in a browser. It works from disk, filters by severity, platform and category, and has tabs for findings, API calls, links, app builds and notes. "Open another report.json" loads a report from an earlier run.
Response bodies are never written to the reports.

## Free hosting (GitHub Pages + Actions)
`.github/workflows/scan.yml` builds the agent, scans the site on GitHub's free runners, and publishes the dashboard to GitHub Pages. It runs daily and on demand.
1. Push this project to a GitHub repository.
2. Settings > Pages > Source: **GitHub Actions**.
3. Actions > "Website health scan" > Run workflow. Optional inputs: site URL, pages to crawl, and a direct download URL for the Android build (`apk_url`).
4. The dashboard appears at `https://<user>.github.io/<repo>/`.

Notes:
- GitHub Pages only serves static files, so the Java agent runs in the workflow, not on the web server. The dashboard shows the latest scan.
- On a free account the Pages site is public, so the findings are public too. Use a private repo with a paid plan, or skip Pages and open `reports/index.html` locally, if that matters.
- Set repository variables `TARGET_URL` and `APK_URL` to change the scheduled run's target. An optional `OPENAI_API_KEY` secret enables the AI summary.

## Severity levels
- **CRITICAL (fix now):** the site or a page cannot be opened at all.
- **HIGH (fix first):** a feature users rely on is broken now. Internal page/asset 404 or 5xx, failed API call or server error, invalid JSON or schema, one host failing across many URLs, debuggable app build, AWS or private key in the build.
- **MEDIUM (next release):** a real defect with smaller reach. Broken external link, API 4xx, slow API, error hidden behind HTTP 200, cleartext `http://`, embedded Google API key, missing mobile viewport tag, app endpoint answering 4xx.
- **LOW (review when time allows):** minor or not provable from a scanner. Access-restricted links (401/403/405/429), possible app-only or app-store links, console errors, backups allowed, old targetSdk, sensitive permissions.

## Products that open only in the app
Some product pages exist only in the app and return 404 on web. The agent reads the deep links registered in the Android manifest (even with `--only web`). A failing web URL that matches one is reported as `APP_ONLY`, severity LOW, with advice to confirm in the app and add a web fallback. Links to app stores and deep-link services (Play Store, App Store, onelink, branch) are reported as `APP_LINK`, LOW. Without a build in `app/`, the report notes that some 4xx links may be app-only.

## Selenium + TestNG tests
The same checks are also available as a Selenium WebDriver (Chrome) + TestNG suite, so they show up as pass/fail tests in IntelliJ, Maven and CI. The tests reuse the agent's classes (link checker, API validator, root-cause rules, app scanner), so messages match the main report.

| Suite file | Runs |
|---|---|
| `testng-web.xml` | desktop Chrome: page load, broken links, API traffic |
| `testng-mobile.xml` | Chrome with Pixel 7 emulation: the same, plus viewport and horizontal-scroll checks |
| `testng-app.xml` | the `.apk` in `app/`: one test per finding |
| `testng-device.xml` | installs the `.apk` on an emulator or phone, launches it, sends random UI events (see below) |
| `testng-all.xml` | web, mobile web and app (default; the device run is separate because it boots an emulator) |

```
mvn test -DskipTests=false                                   # everything, https://www.snapdeal.com
mvn test -DskipTests=false -Dsuite=testng-web.xml            # web only
mvn test -DskipTests=false -Dsuite=testng-app.xml            # app only
mvn test -DskipTests=false -Dtarget.url=https://example.com -Dfail.on=HIGH
```
Options (`-D`): `target.url`, `app.path` (file or folder), `fail.on` (CRITICAL, HIGH, MEDIUM, LOW; default MEDIUM, tests fail at that severity or worse and lower ones are only logged), `slow.ms`, `max.links`, `headless=false` to watch the browser.
Tests are skipped by default (`skipTests=true`) so `mvn package` stays fast and offline. Chrome must be installed; Selenium Manager downloads the matching driver.
Results: `target/surefire-reports/index.html` (TestNG report), failure screenshots in `target/selenium-screenshots/`.
Details: every link is its own test (broken ones name the element that holds them), every XHR/fetch call is its own test (with the calling script), links the Android build claims as deep links are skipped as "possibly app-only", and API traffic is read from Chrome's performance log.

## Running the app on an emulator or phone
`./scan.sh device` (or `--device` / `--only device`) installs the `.apk` from `app/` on an Android emulator or phone and runs it. It needs the Android SDK (`ANDROID_HOME`, or the default Android Studio location). Nothing else to install: it only uses `adb` and the emulator.

1. Uses a running emulator or connected phone. If none, it starts an AVD (`--avd NAME`, default the first one found, headless unless `--emu-window`).
2. Installs with `adb install -r -g` and explains failures: wrong CPU (ABI), minSdk higher than the device, signature or version conflicts, no storage.
3. Launches the app, waits `--settle-sec` seconds, takes a screenshot, and reads logcat and the screen for crashes, ANRs, "keeps stopping" dialogs and error screens. Cold start time is measured.
4. Sends `--monkey N` random UI events (default 100) and checks again.
5. On an emulator the agent points the device at a local recording proxy. HTTPS is tunnelled and not decrypted, so it records which hosts the app contacted, whether each connection worked, and any plain-HTTP requests with their status. Unreachable hosts become findings with the usual root-cause text.

Safety: the proxy setting is restored afterwards. The app is uninstalled and the emulator shut down only if the agent started that emulator; a device or emulator you already had running keeps the app installed. Emulator timings are slower than a phone (especially for ARM builds on an x86 emulator), so check slow starts on a real device. HTTPS responses are not inspected, so status codes of HTTPS calls are not visible.
TestNG: `mvn test -DskipTests=false -Dsuite=testng-device.xml [-Ddevice.avd=Pixel] [-Ddevice.serial=emulator-5554]`.

## Appium (app on an emulator, same capabilities as Appium Inspector)
`src/test/resources/appium/snapdeal-android.json` holds the session capabilities in Appium Inspector's JSON format. Paste a saved Inspector session over it to change device, AVD or app. `"${app.path}"` is replaced by the first `.apk` in `app/` (or `-Dapp.path=...`). Two capabilities were added to the original set, `appium:avdLaunchTimeout` and `appium:avdReadyTimeout` (4 minutes), so Appium can wait for a cold emulator boot.

```
export ANDROID_HOME=$HOME/Library/Android/sdk     # the Appium server must see the SDK
appium                                            # terminal 1 (UiAutomator2 driver installed)
mvn test -DskipTests=false -Dsuite=testng-appium.xml   # terminal 2
```
The emulator can already be running (start it from Android Studio > Device Manager) or Appium starts it from `appium:avd`. Overrides: `-Dappium.url=http://127.0.0.1:4723`, `-Dappium.caps=<file>`, `-Dcap.appium:avd=Pixel`, `-Dcap.appium:platformVersion=14`, `-Dappium.tabs="Home,Category,My Cart"`.
Tests: the app is in the foreground after launch, no crash or "not responding" dialog, each expected tab is visible, each tab opens without crashing the app, no crash in logcat. Screenshots go to `target/appium-screenshots/`. If the Appium server is not running, the suite is skipped with a message.
Notes: `appium:platformVersion` is informational for emulators started by AVD name, so keep it equal to the AVD's real Android version. `noReset=false` clears app data at the start of every session.
