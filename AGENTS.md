# Extension testing

- Run all extension tests only on this computer. Do not run or rerun them on GitHub Actions, other CI runners, or remote machines.
- Never retain cached images locally or on GitHub. Use temporary test profiles and remove their image, HTTP, and browser caches after every run, including failures and cancellations. Verify cleanup after the test processes exit.
- Keep cached images out of commits, GitHub Actions caches, artifacts, logs, and reports. Use text diagnostics for extension failures.
