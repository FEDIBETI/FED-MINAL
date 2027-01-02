# FED-MINAL

**A terminal-driven Android project manager for GitHub repositories and releases.**

FED-MINAL lets you explicitly add public GitHub repositories to a personal project catalogue, inspect repository details and releases, and download release assets from GitHub Releases.

Latest published release: [FED-MINAL v0.1.0](https://github.com/FEDIBETI/FED-MINAL/releases/tag/v0.1.0) · [Download APK](https://github.com/FEDIBETI/FED-MINAL/releases/download/v0.1.0/FED-MINAL-v0.1.0.apk)

> **Version status:** v0.1.0 is the latest published build. The features listed under **v0.2.0 development** are being added and verified; they are not all included in the v0.1.0 APK yet.

## Features in the published v0.1.0 build

- Dark Eclipse-inspired Android interface with electric-blue accents and official FED-MINAL branding.
- Persistent project catalogue. Projects appear only after you explicitly add them.
- Add repositories from the configured `FEDIBETI` profile.
- Browse project icons, descriptions, star counts, and repository details.
- Search the local catalogue and sort projects by name, star count, or recently added order.
- Inspect release versions, changelogs, release assets, file sizes, and download counts.
- Open repository and release pages in GitHub, and copy project and release URLs.
- Choose a download folder using Android's system folder picker.
- Validate download URLs and redirects, check expected file sizes, verify GitHub SHA-256 digests when available, and validate downloaded APK archives and Android manifests.
- Run automated Android unit tests for resumed-download range validation, safe asset filenames, SHA-256 digest validation, and download-size boundary checks as part of the GitHub Actions build.
- Avoid overwriting existing files by creating a numbered filename when necessary.
- Back up the catalogue as versioned JSON and restore it through validation and confirmation.
- Persistent terminal command history.
- Native Rust command parsing through JNI, with Kotlin handling Android operations and command execution.

## v0.2.0 development

The next update expands FED-MINAL from a FEDIBETI-only catalogue into a public GitHub repository manager.

Development work includes:

- Search public repositories across GitHub, with an optional creator filter.
- Search GitHub user profiles.
- List public repositories belonging to a selected creator.
- Add a public repository from any GitHub user or organization explicitly.
- Inspect external profile and repository information.
- Browse versions, changelogs, release assets, and release pages for external public repositories.
- Download APK assets by version, or download any exact-named asset (including ZIP and JAR files) from the latest release.
- A download manager with progress, speed, ETA, pause/resume/cancel, safe temporary files, and validation before saving.
- Resumed transfers validate the server's byte range, total size, and response length before continuing; ETA uses rounded-up seconds and resets speed sampling after a pause.
- A Settings screen for download-folder management, catalogue sorting, command-history controls, and app information.

The catalogue remains opt-in: search results do **not** automatically add projects. Use an explicit add command to place a repository in the catalogue. Private repositories are not part of this update's current scope.

### v0.2.0 command examples

```text
/help
/register <USERNAME> <PASS> <CONFIRMPASS>
/login <USERNAME> <PASS>
/login github
/logout
/account
/link github
/unlink github
/search repo "ExampleRepo"
/search repo "ExampleRepo" from "Creator"
/search repos "Minecraft"
/search repos from "Creator"
/search user "Creator"
/profile info "Creator"
/repo info "ExampleRepo" from "Creator"
/add repo "ExampleRepo" from "Creator"
/add repo "Creator/ExampleRepo"
/list apps
/versions "ExampleRepo" from "Creator"
/changelog "ExampleRepo" from "Creator"
/release assets "latest" from "Creator/ExampleRepo"
/open release "latest" from "Creator/ExampleRepo"
/copy release "latest" from "Creator/ExampleRepo"
/download version "latest" from "Creator/ExampleRepo"
/download asset "Example.zip" from "Creator/ExampleRepo"
/download folder
/downloads
```


## Online accounts and Creator tools (in development)

The v0.2.0 development branch also contains an early online-account foundation:

- Username-and-password registration and login (no email address is collected).
- GitHub sign-in and linking to an existing FED-MINAL account.
- Encrypted local storage for the app's account session.
- A Creator dashboard foundation for account overview, user moderation, reports, appeals, analytics, and audit history.
- A Settings shortcut to the Creator dashboard, shown only when the signed-in account has the backend-verified `creator` role.

**Important:** These online-account features are not available to the public yet. The Cloudflare Worker and D1 database have not been deployed or configured, and the GitHub OAuth application credentials and production callback URL still need to be configured. The Creator dashboard and moderation tools are incomplete. Do not treat the current development build as a live account service.

## Backend deployment guide

The online-account backend is intentionally not public until its owner deploys and configures it. Follow [`backend/DEPLOYMENT.md`](backend/DEPLOYMENT.md) for the Cloudflare Worker, D1 schema, required secrets, GitHub OAuth callback, and verification checklist. Never commit credentials or paste secret values into issues, commits, or chat.

## GitHub account compatibility

- **v0.1.0:** supports repositories owned by `FEDIBETI` only.
- **v0.2.0 development:** adds support for public repositories from any GitHub user or organization.
- Private repositories are not supported in the current scope.
- Repositories are added to the local catalogue only after an explicit add command.
- FED-MINAL does not silently install downloaded APKs. Android controls the installation confirmation.

## Download and installation

1. Open the [v0.1.0 release page](https://github.com/FEDIBETI/FED-MINAL/releases/tag/v0.1.0).
2. Download `FED-MINAL-v0.1.0.apk`.
3. Open the APK on your Android device and follow Android's installation prompts.
4. On first launch, choose the folder where FED-MINAL should save downloaded release assets.

The published v0.1.0 APK is an early **debug/testing build**, not a production-signed release. Android may ask you to confirm installation.

## Build and technology

- **Kotlin + Jetpack Compose:** Android interface, command execution, and platform integration.
- **Rust:** native terminal command parsing and syntax validation through JNI.
- **Gradle Kotlin DSL:** Android build configuration.
- **GitHub REST API:** public repository and release metadata.
- **Android Storage Access Framework:** user-selected download destination.
- **GitHub Actions:** automated Rust checks and Android debug APK builds.

The Android workflow builds the Rust native library for ARM64, ARM32, and x86-64, packages the libraries into the debug APK, and uploads the APK as a workflow artifact.

## Scope and limitations

- Android only.
- Public repositories only in the current development scope.
- Downloads require a published GitHub Release containing the requested asset. Resume requires the release host to support HTTP Range requests.
- Downloading an APK does not silently install it.
- The catalogue is local to the device; catalogue backup and restore are available for transferring saved project entries.

## Credits

- **Created by:** FEDIBETI
- **Repository:** [FEDIBETI/FED-MINAL](https://github.com/FEDIBETI/FED-MINAL)
- **License:** [MIT](LICENSE)

---

*FED-MINAL — Your projects. Your GitHub. Your terminal.*
