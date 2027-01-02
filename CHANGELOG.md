# Changelog

All notable FED-MINAL changes are documented here.

## [Unreleased] — v0.2.0 development

### Added
- Download-manager progress panel with percentage, transferred/total size, transfer speed, estimated time remaining, and pause/resume/cancel controls.
- Generic latest-release asset downloads by exact filename, including APK, ZIP, JAR, and other release files.
- File-type-aware MIME handling, ZIP/JAR archive checks, APK manifest validation, and SHA-256 verification when GitHub supplies a digest.

### Fixed
- Download history now transitions from Queued to Downloading and no longer creates duplicate records for APK downloads.

### Added
- Public GitHub repository search across all users, with optional creator filters.
- Public repository listing for a specified creator.
- GitHub user search and profile information.
- Public repository information lookup.
- Explicit adding of repositories owned by other GitHub users and organizations.
- Owner-aware release version, changelog, asset, open, copy, and APK download commands.
- Initial Settings screen for download-folder selection, catalogue sorting, command-history controls, and app information.
- Scrolling support in Settings for smaller displays.

### Added
- Username/password account foundation and GitHub OAuth sign-in/linking flow (backend deployment and OAuth configuration still required).
- Account registration UI includes a separate password-confirmation field matching the backend's registration contract.
- Encrypted local storage for account sessions.
- Early graphical Creator dashboard with account analytics, user moderation, report/appeal review, and audit history.
- Creator-only `CREATOR PANEL` shortcut in Settings; access is checked again through the account backend before the dashboard opens.
- Cloudflare Workers + D1 backend foundation, including schema and incremental GitHub OAuth handoff migration.

### Improved
- Release asset filenames now replace control characters, trim unsafe trailing dots/spaces, and have a bounded length to avoid invalid or excessively long destination names.
- Removed the unused legacy APK-only download path; all release assets now use the shared verified download pipeline, avoiding duplicate validation and file-copy implementations.
- Download ETA rounds up partial seconds and resets its speed sample after a pause, avoiding misleading estimates after resuming.
- Resume-range validation now rejects overflowing inclusive byte lengths, with regression tests for offsets, totals, malformed headers, and response lengths.
- Download progress callbacks now ignore stale queued updates after cancellation, completion, or failure, preventing the UI from reverting to an active state.
- Fresh asset downloads now require a complete HTTP 200 response; unexpected partial responses are rejected before saving, including when GitHub does not provide an asset size.
- Fresh downloads now validate GitHub's `Content-Length` against the release asset metadata before streaming, rejecting malformed or mismatched lengths early.
- Android CI artifacts now include a `build-info.txt` file with the workflow run, source commit, APK size, checksum, and run URL.
- Android CI now verifies the generated build metadata against the actual APK checksum, filename, source commit, and workflow run before uploading the artifact.
- Download ETA is now displayed in readable days, hours, minutes, and seconds instead of a raw seconds count.
- Resumed downloads now validate the complete HTTP `Content-Range` metadata, expected total size, and response length before appending bytes.
- Added automated unit tests for resumed-download range metadata, safe asset filename sanitization, SHA-256 digest validation, and download-size boundary checks; Android CI runs them before building the APK.
- Centralized release-asset filename sanitization and SHA-256 digest validation so malformed GitHub metadata is rejected consistently.
- Downloads now stop immediately if transferred bytes exceed the declared asset size, with automated tests for exact, incomplete, unknown-size, and over-limit transfer boundaries.
- APK downloads no longer have a 1 GB hard cap; files declared over 1 GB require explicit confirmation before downloading. Invalid release asset filenames are sanitized.
- Added Rust JSON-boundary tests covering multiline arguments, Unicode with escaped quotes, and structured invalid-quote responses.
- Expanded Rust parser regression coverage for mixed quote styles and escaped whitespace.
- Android, Rust, and backend workflows cancel superseded runs on the same branch.
- Account API requests reject redirects and disable HTTP caching to reduce session-token exposure and stale account data.
- Backend CI runs the combined type-check and security-test command through `npm test`.
- Android debug build artifacts are retained for 14 days.
- Backend type-checking and security tests can be run together with `npm test`.
- Repository references now resolve using owner/repository identity rather than assuming every repository belongs to FEDIBETI.
- Quoted owner and repository arguments are parsed more consistently.
- Rust parser coverage now includes Unicode whitespace, multiline quoted values, escaped backslashes, and mixed whitespace separators.
- Restored terminal history is capped at the app's 50-entry limit.
- Public repository search results remain separate from the local catalogue until the user explicitly adds a repository.

### Scope
- Public repositories only; private repository access is not included.
- v0.2.0 is still in development and has not been published as a release.

## [0.1.0] - 2026-12-24

**Initial public testing release.**

### Added
- Android app with an Eclipse-inspired dark interface, electric-blue accents, and custom FED-MINAL branding.
- Terminal-driven project management and a persistent graphical project catalogue.
- Explicit repository adding from the configured `FEDIBETI` GitHub profile.
- Repository details, local catalogue search, sorting, refresh, and confirmation-based removal.
- GitHub release version, changelog, and asset inspection.
- Repository and release page opening, plus clipboard copy commands.
- APK downloads from GitHub Releases to a user-selected folder.
- Download tracking, duplicate filename protection, redirect validation, file-size checks, optional SHA-256 verification, and APK archive/manifest validation.
- Persistent command history and local catalogue statistics.
- Catalogue backup and validated restore with confirmation.
- Native Rust terminal command parsing integrated into Android through JNI.
- Automated Rust checks and Android debug APK builds with GitHub Actions.

### Compatibility
- Repository support is restricted to repositories owned by the GitHub account `FEDIBETI`.
- Repositories owned by other GitHub users or external organizations are not supported in this release.
- The release is a debug/testing build.

[0.1.0]: https://github.com/FEDIBETI/FED-MINAL/releases/tag/v0.1.0


### Added
- Terminal account commands for username/password registration and login, GitHub sign-in/linking, account lookup, GitHub unlinking, and logout. Credential commands are excluded from saved command history and their passwords are redacted from terminal output.
