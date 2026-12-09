# Zoukan desktop

The desktop app for Windows x64 and Apple Silicon Macs. It includes
the library, browse (sources, extensions, stores, global search, saved searches, the feed), manga
details, updates, history, statistics, settings and per-source settings screens, and the reader,
plus backups, downloads, the local source, scheduled library updates, automatic backups, a tray
icon with notifications, trackers, E-Hentai and ExHentai, merged entries and migration.
[PARITY.md](PARITY.md) compares it with the Android app. It starts the Android compatibility layer (vendored from Suwayomi in
`android-compat/`), installs and loads extensions (`extension-jvm/`), and runs the extension
compatibility harness.

Building needs JDK 21. The Android SDK is not needed: shared code always compiles against the
desktop's own Android layer, with or without an SDK (see `android-stubs/build.gradle.kts`).
[UPSTREAM-MERGES.md](UPSTREAM-MERGES.md) lists the upstream files Zoukan moved, for merging
upstream Komikku.

## Commands

```bash
./gradlew :desktop:run                                     # open the app
./gradlew :desktop:run --args="status"                     # open the encrypted database, list installed extensions
./gradlew :desktop:runTools --args="harness --store <store URL>"  # test a sample of a store's extensions against their sites
./gradlew :desktop:runTools --args="harness --store <store URL> --all --skip-nsfw"  # test every extension in a store
./gradlew :desktop:run --args="browser https://example.org"
./gradlew :desktop:run --args="backup restore <file.tachibk>"     # restore a Komikku, Mihon or SY backup
./gradlew :desktop:run --args="backup create [file] [--private]" # back up (default: <data>/backups)
./gradlew :desktop:runTools --args="backup check <file.tachibk>"       # round trip in a throwaway profile
./gradlew :desktop:run --args="library update --download 1 --report update.md"  # update the library, download each entry's newest chapter
./gradlew :desktop:run --args="selftest --ui"             # check this machine, in a throwaway profile
./gradlew :desktop:run --args="help"
./gradlew :desktop:packageInstaller                        # MSI on Windows, DMG on macOS (see RELEASING.md)
```

On Windows use `.\gradlew.bat` with the same arguments.

## Installers, updates and crash logs

[RELEASING.md](RELEASING.md) has the installers (an MSI for Windows x64 and a DMG for Apple
Silicon, each with its own Java runtime), code signing and notarization, the clean-install checks,
publishing a release, the update check (Settings > About) and where the log and crash logs go
(`<data>/logs`, `<data>/crashes`; `logs.noindex` and `crashes.noindex` on macOS).

## Reader

Reading modes are the Android ones (saved per manga, with a default in Settings): paged
left to right, paged right to left, vertical, webtoon and continuous vertical.

| Keys / mouse | Action |
|---|---|
| Left / Right, J / K, Space, Page Up / Page Down | Previous / next page (follows the reading direction) |
| Home / End | First / last page |
| N or `]`, P or `[` | Next / previous chapter |
| `+` / `-` / `0`, Ctrl or Cmd + wheel, double-click | Zoom in / out / reset |
| Wheel, drag | Pan; at the page edge the wheel turns the page (paged modes) |
| Click the tap zones | Previous / next page (Settings > Reader > Tap zones) |
| Click the middle, M, Enter | Show or hide the menu |
| F, F11 | Full screen |
| R / Shift + R | Retry failed pages / load the shown page first |
| D | Shift double pages by one |
| `/` | Shortcut list |
| Escape, Alt + Left, mouse back button | Back |

## Keyboard shortcuts

| Keys | Action |
|---|---|
| Ctrl/Cmd + 1 to 5 | Library, Updates, History, Browse, More |
| Ctrl/Cmd + `,` | Settings |
| Ctrl/Cmd + Shift + U | Update the library |
| Ctrl/Cmd + F | Search the screen (library, history, browse, a source) |
| Ctrl/Cmd + A | Select everything in the library, or every chapter of an entry |
| Escape | Empty the search box, clear the selection or go back |
| Alt + Left, mouse back button | Back |

The reader's keys win while it is open. Settings > Advanced > Keyboard shortcuts lists them too.

## Trackers, E-Hentai, merged entries

- **Trackers** use the Android tracker code (`app/.../data/track`), compiled into the desktop app
  unchanged (see "How the pieces fit"). Sign in under Settings > Tracking. OAuth trackers open
  their sign-in page in the built-in browser, which catches the `komikku://…-auth` redirect the
  trackers are registered with; "Other browser" takes a redirect pasted from any browser. Komga,
  Kavita and Suwayomi bind when an entry from their source is added to the library.
- **E-Hentai and ExHentai** are the Android app's built-in sources. Turn them on and sign in to
  ExHentai under Settings > E-Hentai (built-in browser, or the three cookies).
- **Merged entries and migration**: Manga > More. Merging searches all sources and creates the
  same merged entry as Android; migration copies or moves chapters, categories, tracking and
  other data by the Android flags.
- **Metadata and MangaDex**: entries from E-Hentai, MangaDex, NHentai, Pururin, 8Muses and LANraragi
  show the source's details and tags by namespace; "More info" opens every metadata field.
  Settings > MangaDex signs in and syncs follows; Settings > Data saver recompresses pages through
  Bandwidth Hero or wsrv.nl.
- **Site sign-in**: the globe button on a source opens its site in the built-in browser, to sign
  in or pass a check. The listing reloads with the new cookies when the window closes.

## Downloads, the local source and background work

The storage folder (the data folder unless moved in Settings) has the Android app's layout, so a
synced or copied folder works on both:

| Folder | What |
|---|---|
| `downloads/<source>/<manga>/<chapter>.cbz` | Downloads, named as Android names them (`Name (LANG)`, `Scanlator_Chapter`, optional URL hash) |
| `local/<manga>/` | The local source: chapters as image folders, CBZ, ZIP, RAR, 7z, TAR or EPUB; `ComicInfo.xml`, `details.json` and `cover.*` as on Android |
| `autobackup/` | Automatic backups, the newest four, every 12 hours by default |

- **Downloads** use the Android settings (CBZ or folder, sources and pages at once, URL hash,
  download new chapters after an update). Password-protected downloads are AES-256, AES-128 or
  standard zip encrypted CBZs, as on Android; the password lives in the OS secret store, and using
  the same password as on Android lets both apps read them. The queue survives a restart. The
  reader reads a downloaded chapter from disk.
- **Library updates** follow LibraryUpdateJob: the update categories, the skip rules (unread, not
  started, completed, outside the release period), five sources at once. Errors go to
  `<data>/reports/library-update-errors.txt` (`reports.noindex` on macOS).
- **Background work** runs while the app is open, in place of WorkManager: the scheduled library
  update and automatic backup are checked every minute against when they last ran, so missed work
  runs soon after launch. Closing the window keeps Zoukan in the tray (Settings > Advanced), from
  where it notifies about updates, downloads and failures.

## Wiring tests

`./gradlew :desktop:wiringTest` runs `InjektRegistrationsTest`, which resolves every type the code
looks up through Injekt, and `ScreenSmokeTest`, which opens every screen and dialog, each in its
own JVM with a throwaway data folder. They catch what compiles but crashes at run time (a missing
registration, a screen that throws when it opens), need no network, and run with every
`:desktop:build` through `check`, so every pull request runs them.

`ScreenSmokeTest` finds the app's Voyager screens in its compiled classes, so a new screen is
covered without a change to the test; a screen whose constructor takes arguments must be added to
`screensWithArguments`, or the test fails and names it. A failed check prints what was on screen.
To run some checks only: `./gradlew :desktop:wiringTest --tests "*ScreenSmokeTest"
-Pzoukan.smoke.only="<regex of check names>"`.

Each release also starts the packaged app before publishing it: the release workflow runs
`Zoukan selftest --ui` on the Windows and macOS builds and stops the release if it fails.

## End-to-end tests

`EndToEndDownloadTest` exercises the download flow end to end: it installs an extension, adds three entries, updates the
library from the Updates tab, downloads chapters from an entry (as a CBZ, then an encrypted one),
reads the download, downloads every entry's newest chapter, reads from the local source and makes
an automatic backup. The offline flows (the local source, browsing, migration, upcoming updates,
metadata) are journeys that need no network and run in `journeyTest`.

```bash
./gradlew :desktop:test -Pzoukan.e2e=true --tests "*EndToEndDownloadTest"
./gradlew :desktop:journeyTest
```

`EndToEndReadTest` drives the real UI: it adds an extension store, installs an extension, browses
its source, adds the first entry to the library and reads it in paged and webtoon mode. It needs
the network and a display, so it is skipped unless asked for:

```bash
./gradlew :desktop:test -Pzoukan.e2e=true --tests "*EndToEndReadTest"
./gradlew :desktop:test -Pzoukan.e2e=true -Pzoukan.e2e.package=eu.kanade.tachiyomi.extension.en.weebcentral --tests "*EndToEndReadTest"
```

It uses a throwaway data folder and saves screenshots to `desktop/build/reports/e2e/`.

## User journeys (offline)

`./gradlew :desktop:journeyTest` drives the real UI through what a reader does, against a local
fixture server instead of a website, so it runs offline and always sees the same titles:

- `BrowseAndReadJourneyTest` browses the fixture source, opens a title, adds it to the library and
  reads its JPEG, PNG and WebP chapters, checking from a screenshot that each page drew.
- `SourcePreferencesJourneyTest` changes the source's own settings (a switch and a list), checks the
  catalogue follows them, that they are in the source's settings file and that they show again.
- `DownloadJourneyTest` downloads three chapters from the title's screen, checks every page in the
  files, then stops the server and reads a download.
- `BackupRestoreJourneyTest` backs up a title with its category, progress and source settings,
  removes them, restores from the Restore backup screen and checks they are back.

The fixtures live in `src/test/resources/e2e-fixtures/`: `generate.py` makes the page images (one
colour per page, one chapter per format) and `manifest.json`; `FixtureServer` serves them on
127.0.0.1 and `FixtureSource` reads them as an extension would. Each journey runs in its own JVM
with a throwaway data folder and saves screenshots to `desktop/build/reports/journeys/`. They take a
few minutes, so `check` does not run them; `longChecks` does (below).

### Nightly check

`./gradlew :desktop:nightlyCheck --continue` runs the journeys and the extension wiring check
(`extensionWiringTest`). `./gradlew :desktop:longChecks --continue` runs those and the whole button
crawl; GitHub CI runs none of them, so it must pass on Windows before each merge to master
(`desktop/TESTING.md`, "Before merging to master"). On Windows, `desktop\packaging\check\nightly-windows.ps1`
runs `nightlyCheck` on a clone of master it keeps for itself and saves the log and reports to
`%LOCALAPPDATA%\Zoukan-nightly\<date>`; `-Register` adds a scheduled task that runs it every night
at 03:00 and `-Unregister` removes it.

The harness uses its own profile, so it never touches the app's extensions or database, and its
extension jars and browser profile stay out of the roaming profile. It writes one report per store to
`reports/extensions-<store>-<platform>.md` in that profile:

- Windows: `%LOCALAPPDATA%\Zoukan\harness`
- macOS: `~/Library/Application Support/Zoukan-harness`
- Linux: `$XDG_DATA_HOME/zoukan-harness` or `~/.local/share/zoukan-harness`
- with `-Dzoukan.dataDir=<path>` or `ZOUKAN_DATA_DIR` set: the sibling folder `<path>-harness`

The profile is locked while a run uses it, so a second harness run says so and exits with 1. Earlier
versions kept the profile in `<data>/harness`. That folder is no longer used; it can be deleted by hand.

## Data folder

| Platform | Default |
|---|---|
| Windows | `%APPDATA%\Zoukan` |
| macOS | `~/Library/Application Support/Zoukan` |
| Linux (development only) | `~/.local/share/zoukan` |

`-Pzoukan.dataDir=<path>` (Gradle), `-Dzoukan.dataDir=<path>` (JVM) or `ZOUKAN_DATA_DIR` overrides it.

In packaged builds, **Settings > Data and storage > Data folder** lets you choose a custom data
folder (saved in `<default>/data-folder.txt`) or enable **portable mode** (**Use app folder**):
creating a `data` folder beside the app on Windows/Linux (`Zoukan-data` beside `Zoukan.app` on
macOS) makes Zoukan use that folder automatically without writing to the default app-data folder.
Changes take effect after restarting Zoukan; existing files are not moved automatically, and
encryption keys remain in the OS secret store (so moving between computers still requires a
`.tachibk` backup).

The caches that only make sense on one computer (Chromium's natives and profile, the image cache,
FFmpeg's natives and the chapter cache) live in `<cache>`. That is `%LOCALAPPDATA%\Zoukan-local`
for the default Windows data folder, so a roaming profile does not carry them (an older version's
folders are moved there at start), and the data folder itself everywhere else, a chosen or portable
one included.

## Backups

Backups use the Android app's own code, moved into the shared `backup` module (the `.tachibk`
format, the creators and the restorers), so both apps read and write the same files. The desktop
app differs in two ways, so that a restore and backup loses nothing:

- It backs up the settings of every source that has settings, and the metadata of every entry
  that has it, also when the source's extension is not installed. Android only backs up installed
  sources'.
- A restore remembers the source names the backup lists.

`backup check` restores a backup into an empty, throwaway profile (its database key stays in the
profile, not the OS store), backs it up again with every option, and compares the two backups
field by field. `./gradlew :desktop:test` runs it on the synthetic full-field backups and on every
real export in `src/test/resources/backups/`; reports go to `desktop/build/reports/backup/`.

## How the pieces fit

| Piece | Where | Notes |
|---|---|---|
| Android APIs for extensions | `android-compat/` | Suwayomi's AndroidCompat (MPL-2.0), Koin replaced with Injekt |
| Dependency injection | `DesktopAppModule.kt`, `ZoukanRuntime.kt` | Registers what extensions and shared code read from Injekt |
| Database | `db/DesktopDatabase.kt` | SQLCipher 4 (sqlite-jdbc-crypt) with the app's SQLDelight schema, WAL; all database work runs on one thread (`DesktopAppModule`) |
| Database key | `secrets/` | Windows Credential Manager, macOS Keychain; a file only on Linux for development |
| Preferences | `DesktopPreferenceStore` (core/common) | Android SharedPreferences emulation, same keys and value types as the Android app |
| Backups | `backup/` (desktop), `:backup` (shared) | `DesktopBackups`, `BackupCheck`, `BackupComparison` |
| Cookies | `network/PersistentCookieStore.kt` | Shared by OkHttp and the built-in browser |
| Extensions | `extension-jvm/` | Signed jars from stores that publish them (store field 501); dex2jar only for stores without jars |
| Built-in browser | `browser/` | Chromium through jcefmaven, downloaded on first use into `<cache>/browser` (see Data folder) |
| Cloudflare | `CloudflareInterceptor` (core/common desktopMain) | Hidden WebView first, then a browser window (`--interactive`) |
| Android app code | `app-shared.txt`, `compat/` | Trackers, E-Hentai, merged source and some interactors are copied from `app/src/main/java` at build time (`syncAppShared`) and compiled as they are; `compat/` has desktop versions of the Android pieces they call |

Mac builds are unsigned, so after an update macOS may ask whether Zoukan may use its Keychain items
(the database key, the file key and others). Allow it for Zoukan only. "Deny" stops the start with a
message that names the Keychain and changes nothing: no key is replaced, and starting Zoukan again
asks once more.

## Known limits

- Converting APKs with dex2jar fails JVM bytecode verification for R8-minified APKs, which is every
  current APK of the main extension store. Stores without jars only work for unminified extensions.
- Google Drive sync is Android only. See [PARITY.md](PARITY.md) for the
  other differences from Android.
- The local source reads RAR 5 chapters through the system's `tar` command (bsdtar, on macOS and
  Windows 10 and later); RAR 4, 7z and TAR open without it. RAR, 7z and TAR chapters are unpacked
  into `<cache>/cache/archives` (`cache/archives.noindex` on macOS) on first open, encrypted with
  the file key (the last 8 are kept); without the key they are held in memory only, and a chapter
  too large for that is refused.
- Background work runs only while Zoukan runs (in the window or the tray), not as an OS service.
- The UI lives in the `desktop` module (`ui/`), not a shared `ui-shared` module:
  `presentation-core` is Android-only, so the screens are desktop Compose code.

## Debugging Chromium

`-Pzoukan.cefDebug=true` writes a verbose log to `<cache>/browser/chromium.log`.
`-Pzoukan.cefArgs="--switch1 --switch2"` adds Chromium switches.
`--args="convert <apk> <jar>"` runs the APK conversion alone.
