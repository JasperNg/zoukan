# Releasing Zoukan desktop

Installers, the update check and crash logs. GitHub Actions builds both installers and publishes
a release when triggered manually on `master` (Actions > **Desktop installers** > **Run workflow**);
merges to `master` do not publish a release on their own, and the published installers are unsigned.
Nothing is published unless it passed two gates on the same commit: the CI check (`ci.yml`, called
by `desktop-build.yml` as its tests job) and the clean-install check of each installer (below), which
`desktop-build.yml` runs on the installer it is about to publish. The CI check runs the offline
checks: Spotless, the build and unit tests, the wiring tests, the whole unit tier on Windows and
macOS (on pull requests and on master alike), the Android compile and unit tests, and the offline
journeys on Windows. `nightly.yml` runs the extension wiring check every night and does not gate a
release.

## Installers

| OS | Command | Output |
|---|---|---|
| Windows x64 | `.\gradlew.bat :desktop:packageMsi` | `desktop/build/packaging/installers/Zoukan-<version>-windows-x64.msi` |
| macOS arm64 | `./gradlew :desktop:packageDmg` | `desktop/build/packaging/installers/Zoukan-<version>-macos-arm64.dmg` |
| macOS arm64 | `./gradlew :desktop:notarizeDmg` | the same DMG, notarized and stapled |
| either | `./gradlew :desktop:createDistributable` | the app folder alone (`desktop/build/packaging/app`) |

Each installer carries its own Java runtime, built with jlink from every module of the packaging
JDK (extensions are arbitrary code and may use any module). The packaging JDK is
`-Pzoukan.packageJdk=<JDK home>` or `ZOUKAN_PACKAGE_JDK`, else the JDK running Gradle; it must be a
full JDK 21 with `jmods/` (releases use JetBrains Runtime 21, the `jbrsdk` download;
Temurin 21 works too).

- **Windows**: the MSI installs for the current user under `%LOCALAPPDATA%` without an
  administrator prompt, adds Start menu and desktop shortcuts, and upgrades an older Zoukan in
  place (fixed upgrade code). jpackage needs WiX Toolset 3; when `candle.exe` is not on the PATH
  the build downloads WiX 3.14 once into `desktop/build/packaging/wix`.
- **macOS**: the DMG holds `Zoukan.app` (bundle id `app.zoukan.desktop`) to drag to Applications.

Zoukan's version floor is `zoukan.versionFloor` in `gradle.properties` (MAJOR.MINOR.PATCH, MAJOR
from 1 to 255). It is separate from the Android app's version, which extensions still see.

`zoukan.hostVersion` in `gradle.properties` tracks the version of the native host shell (the
`jpackage` app image, bundled JDK 21 runtime, JVM flags, and `zoukan-launcher.jar`). Bump
`zoukan.hostVersion` **only** when the bundled JDK, JVM flags, native launcher, or `jpackage` layout
changes. Hot updates compare the release's `minHostVersion` against the installed `hostVersion` to
decide whether an in-place JAR update can run or whether the user must install the full MSI or DMG.

Compose Multiplatform's Gradle plugin is not used: its `compose` extension clashes with the
upstream `compose` version catalog. `desktop/packaging.gradle.kts` calls jlink and jpackage itself.

## Releases built on GitHub

`.github/workflows/desktop-build.yml` picks the version and publishes on `ubuntu-26.04`, and builds
the Windows x64 MSI (`windows-2025-vs2026`) and the Apple Silicon DMG (`macos-26`, an arm64 image)
with JetBrains Runtime 21 when triggered manually from `master` (Actions > **Desktop installers** >
**Run workflow**), then publishes both as a GitHub release tagged `desktop-v<version>`, which the
update check finds. Merging to `master` does not publish a release automatically. Nothing is built
on a local machine for a release. A release is published only after the CI check of that commit
passed. Running the workflow on a commit that already has a `desktop-v*` tag rebuilds the
installers without publishing again. Setting the `prerelease` input marks the release as a
pre-release instead of `latest`. The runner images are pinned (`ci.yml` runs on `ubuntu-26.04` too);
moving to a newer image is a deliberate change made in both workflows and here. `ci.yml`'s "Android
compile and unit tests" job (see `desktop/TESTING.md`) uses the image's preinstalled Android SDK, so
a new Linux image must still ship the `compileSdk` platform.

The version bumps PATCH over the newest `desktop-v*` tag (1.0.2, then 1.0.3, ...) and is passed to
Gradle as `-Pzoukan.version`. `zoukan.versionFloor` in `gradle.properties` is the floor: raise it
there (to 1.1.0, say) and the next release uses that version, then bumps from it. `zoukan.hostVersion`
in `gradle.properties` is baked into the host shell (`zoukan-build.properties` / launcher metadata)
and only needs bumping when the bundled JDK, JVM flags, native launcher, or `jpackage` layout
changes. Each release publishes both the platform installers (`.msi` and `.dmg`) and the split
hot-update bundle (`manifest.json`, `app.zip`, `deps.zip`), all signed with Ed25519. The release
notes list the merged pull requests since the previous release.

These installers are unsigned on purpose: the project does not sign its builds, so no signing
secrets are set. A downloaded copy shows the usual warnings (SmartScreen on Windows; on macOS,
System Settings > Privacy & Security > Open Anyway the first time).

## Signing (local builds only, not used for published releases)

Published releases are unsigned by project decision; these settings exist for local experiments
only. Without them the build works and is unsigned, and says so. Each is an environment
variable or the Gradle property in brackets (`~/.gradle/gradle.properties` keeps them out of the
repository).

### Windows (Authenticode, signtool from the Windows SDK)

| Setting | What |
|---|---|
| `ZOUKAN_WINDOWS_SIGN_PFX` (`zoukan.windows.signPfx`) | A code signing certificate as a .pfx file |
| `ZOUKAN_WINDOWS_SIGN_PASSWORD` (`zoukan.windows.signPassword`) | Its password |
| `ZOUKAN_WINDOWS_SIGN_THUMBPRINT` (`zoukan.windows.signThumbprint`) | Or: the SHA-1 thumbprint of a certificate in the user's store (also hardware tokens and cloud signing that install a certificate) |
| `ZOUKAN_WINDOWS_SIGNTOOL` | signtool.exe, when it is not in the Windows SDK or on the PATH |
| `ZOUKAN_WINDOWS_TIMESTAMP_URL` | Timestamp server, default `http://timestamp.digicert.com` |

`Zoukan.exe` is signed before it goes into the MSI, then the MSI is signed. An unsigned MSI
installs, but SmartScreen warns about an unknown publisher.

### macOS (Developer ID and notarization)

| Setting | What |
|---|---|
| `ZOUKAN_MAC_SIGN_IDENTITY` (`zoukan.mac.signIdentity`) | `Developer ID Application: Name (TEAMID)`, in the login keychain |
| `ZOUKAN_MAC_KEYCHAIN` (`zoukan.mac.keychain`) | Another keychain, optional |
| `ZOUKAN_NOTARY_PROFILE` (`zoukan.mac.notaryProfile`) | A notarytool profile: `xcrun notarytool store-credentials zoukan --apple-id … --team-id …` |
| `ZOUKAN_NOTARY_APPLE_ID`, `ZOUKAN_NOTARY_PASSWORD`, `ZOUKAN_NOTARY_TEAM_ID` | Or these three; the password is an app-specific password, never the account's |

With an identity set, the build signs the native libraries inside the jars (SQLite, JNA, Skia and
the rest; notarization rejects unsigned code anywhere in the app), then the app with the hardened
runtime and `packaging/macos/entitlements.plist` (three exceptions only: `allow-jit`,
`allow-unsigned-executable-memory` and `disable-library-validation`, which a JVM and Chromium need), then the DMG. `notarizeDmg` submits the DMG,
waits, staples the ticket and asks Gatekeeper. Without an identity the app is ad hoc signed:
it runs on the Mac that built it, and a downloaded copy is blocked the first time until System Settings > Privacy & Security > Open Anyway.

The database key is a Keychain item that only the app that created it may read without asking.
A Developer ID build keeps its identity from one version to the next, so the item stays readable.
An ad hoc build is a new identity every time, so the first start of each new ad hoc build on a
Mac that already has a Zoukan profile shows "Zoukan wants to use your confidential information
stored in Zoukan" before the window opens; Zoukan waits there until the user answers. Always Allow
(the login password) lets that build in; Deny stops Zoukan with a crash report (the Keychain refused the key: status -128), and
the database is left as it was.

## Clean-install checks

`desktop-build.yml` runs these scripts with `--skip-build` / `-SkipBuild` on the MSI and DMG it
built, before the release job, and a failure stops the release. They can also be run locally, as
below.

```powershell
# Windows
powershell -ExecutionPolicy Bypass -File desktop\packaging\check\install-check-windows.ps1
```

```bash
# macOS
desktop/packaging/check/install-check-macos.sh
```

Each builds the installer, removes an installed Zoukan, installs it the way a user would (silent
per-user MSI; DMG copied to a fresh folder), checks shortcuts, signatures, the hardened runtime and
what Gatekeeper says about a downloaded copy, runs the installed app's self-test, uninstalls, and
writes `desktop/build/reports/install/install-check-<os>.md`. `--skip-build` / `-SkipBuild` reuses
the last installer; `--keep-installed` / `-KeepInstalled` leaves it installed.

The self-test is also a command of the installed app: `Zoukan selftest --ui --network --report
<file.md>` (on Windows `Zoukan.exe`, which has no console, so read the report). It uses a throwaway
profile and checks the bundled runtime and its modules, the OS secret store, the encrypted
database, extension loading, crash logs, the window (Skia's native code) and HTTPS to GitHub.
Each check is `pass`, `FAIL` or `skipped`; only a `FAIL` fails the self-test. The update check is
`skipped (rate limited)` when GitHub refuses the request for its rate limit (429, or 403 with no
requests left or a Retry-After), since that says nothing about the installation. With a token in
`ZOUKAN_SELFTEST_GITHUB_TOKEN` the request has its own rate limit and any other failure fails;
the install check scripts set it from `GITHUB_TOKEN`, which `desktop-build.yml` passes them. The
token is kept in memory only and never written to the report or the log.

## Publishing a release

Before triggering a release, review `README.md` (and `desktop/README.md` and `desktop/PARITY.md`
when features changed) to confirm all listed features, settings paths, supported formats,
platform requirements, build commands and links are accurate and up to date with the code.

Trigger **Desktop installers** from the Actions tab (**Run workflow**) on `master`. Releases are
never built or tagged by hand.

## Update check

Settings > About checks the GitHub releases of `JasperNg/zoukan` (`-Pzoukan.releaseRepo=owner/name`
at build time changes it) for the newest `desktop-v*` tag above the running version, once a day
while Zoukan runs and on demand.

### Split bootstrapper and hot updates

Installed builds use a split bootstrapper layout:

- The native `jpackage` entry point launches `zoukan-launcher.jar` against the initial application
  and library JARs packaged under `bundled/` inside the app image.
- Each release publishes a hot-update bundle alongside the full installers: `manifest.json`,
  `app.zip` (Zoukan's own JARs), and `deps.zip` (runtime dependencies), each with a detached
  Ed25519 signature (`<file>.sig`).
- **Automatic background staging and delta JAR reuse**: when "Download updates automatically" is
  enabled (or when downloading from Settings > About) and the release's `minHostVersion` is less
  than or equal to the installed `zoukan.hostVersion`, Zoukan stages the hot update into the user's
  data folder. Unchanged dependency JARs already present in `bundled/` or previously staged
  versions are reused by SHA-256 (delta JAR reuse), so releases that do not change dependencies only
  download `manifest.json` and `app.zip`. Once staged, Zoukan prompts **Restart to update** in the
  navigation rail, the top status banner, and Settings > About.
- **Launch-time verification, trial boot, and automatic rollback**: restarting (or starting Zoukan
  next) lets `zoukan-launcher.jar` wait for the exiting process (`--wait-pid <pid>`), verify the
  staged `manifest.json.sig` with the built-in Ed25519 public key and every JAR's SHA-256 against the
  manifest, and launch `zoukan.desktop.MainKt` in a trial boot (`zoukan.hotUpdate.trialVersion`).
  Once the main window opens (or `selftest` succeeds), Zoukan confirms the boot; if the new version
  fails to start across repeated attempts before confirmation, the launcher automatically rolls back
  to the previous confirmed version (or `bundled/`).
- **Full MSI/DMG fallback**: when `minHostVersion > hostVersion` (for example after a bundled JDK,
  JVM flag, native launcher, or `jpackage` layout change), or when no compatible hot-update bundle
  is available, Zoukan falls back to downloading the platform installer (checking GitHub's SHA-256
  and the Ed25519 release signature) into `<data>/updates` and opening it: on Windows the MSI
  upgrades Zoukan, which quits first; on macOS the DMG opens to drag Zoukan to Applications.

### What an update must pass

Before a hot update is activated by `zoukan-launcher.jar`, or before a full installer is opened and
again when Install is clicked:

- For a hot-update bundle, `manifest.json.sig` (and asset `.sig` signatures) must verify under the
  built-in Ed25519 release key, and every staged JAR must match the SHA-256 recorded in the
  verified manifest.
- For a full installer, GitHub must list a SHA-256 for the asset, and the download must match it.
- The release must carry the detached release signature, `<asset name>.sig`, and it must verify
  under the key built into the app (see "The release signature" below). A missing or wrong
  signature is refused, whatever the SHA-256 says.
- When the running app carries a code signature, a fallback full installer must be signed by the
  same publisher: the same signer certificate public key on Windows (`Get-AuthenticodeSignature`
  must say `Valid`; the check hashes the certificate's public key and compares the hashes), the same
  Developer ID team on macOS (`codesign --verify --strict`). A renewed certificate that reuses
  the key pair passes, so renewals do not interrupt updates. **A certificate with another key or
  subject, or another Apple team, does not**: users on the old publisher's builds must then
  install the new version by hand once.
- The packaging records in the app itself (`signedRelease` in `zoukan-build.properties`) whether
  it was built with a signing certificate. A build that says it shipped signed but carries no
  readable signature is treated as tampered: its updates are refused rather than falling back to
  the SHA-256 alone.
- A release built without a signing certificate (like a development build, and Linux) has no
  publisher to compare with and checks only the SHA-256 for full installers, logging a warning:
  updates go ahead. Users on unsigned builds keep updating this way even after releases start being
  signed.

### The release signature

The installers are not OS-signed, and GitHub's SHA-256 comes from the same release as the
installer, so anyone who can publish a release controls both. The release job therefore signs
every installer and hot-update artifact (`manifest.json`, `app.zip`, `deps.zip`) with Ed25519 and
publishes the signature next to it as `<asset name>.sig` (64 raw bytes). What is signed is the text
`zoukan-release-v1`, the asset's file name and its SHA-256 in lower-case hex, each on its own line;
the app and launcher recompute the SHA-256 of the files they downloaded. The public key is
`desktop/src/main/resources/zoukan-release-key.pem`, compiled into the app and `zoukan-launcher.jar`;
the private key is the repository secret `ZOUKAN_RELEASE_SIGNING_KEY` (PEM), read only by the
`release` job, which fails without it and checks each signature against the public key before
publishing. Apps built before this check do not look at the signature and keep updating.

To rotate the key: make a new Ed25519 key pair, replace the secret, and commit the new public key.
The first release carrying the new public key must still be signed with the **old** private key
(the running apps check it with the old public key). The release job checks signatures against the
committed key, so it cannot publish that one transition release: sign its installers by hand with
the old private key and publish it with `gh release create`, then set the secret to the new key.

## Chromium's checksum

The built-in browser's Chromium (jcefmaven's `jcef-natives-<platform>-<tag>.jar`) is downloaded
on first use and installed only when its SHA-256 is the one in
`src/main/resources/jcef-natives.sha256`. After changing the `jcef` or `jcefmaven` version in
`gradle/zoukan.versions.toml`, download the new jars for windows-amd64, macosx-arm64 and
linux-amd64 from Maven Central, compare them with the same files on jcefmaven's GitHub release,
and replace the lines. `ChromiumNativesTest` fails until they are there.

## One window per data folder

Opening Zoukan while it runs (its icon, the Start menu, the Dock; with "keep running in the tray"
that is how the window comes back) brings the running window to the front instead of starting a
second app on the same library: the first instance holds `<data>/zoukan.lock` and listens for
that request on a loopback port with a random token (`<data>/zoukan.port`).

## Logs and crash logs

| What | Where |
|---|---|
| Log | `<data>/logs/zoukan.log`, 5 MB, three older files kept |
| Crash reports | `<data>/crashes/crash-*.txt`: versions, OS, Java, the stack trace and the end of the log |
| Errors | `<data>/crashes/error-*.txt`: an uncaught exception on a background thread; the app went on |
| Unclean exits | `<data>/crashes/unclean-exit-*.txt`, or `jvm-crash-hs_err_pid*.log` when the JVM itself crashed |

On macOS the folders are `<data>/logs.noindex` and `<data>/crashes.noindex`, which Spotlight does
not index and Time Machine does not back up.

A crash in the window or while starting writes a report, shows a dialog with its path and closes
Zoukan. Each Zoukan process leaves a `<data>/logs/.running-<pid>` marker (`logs.noindex` on macOS) that its shutdown removes;
when the next start finds one whose process is gone (killed, out of memory, a JVM crash), it says
so. Markers of processes still running, such as a command-line run on the same folder, are left
alone. Settings > About opens
both folders. The 30 newest crash reports and the 30 newest error reports are kept.
