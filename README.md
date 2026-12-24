# FED-MINAL

**A terminal-driven Android project manager for GitHub repositories and releases.**

FED-MINAL lets you explicitly add repositories from the `FEDIBETI` GitHub profile to a personal project catalogue, inspect their details and releases, and download APK assets from GitHub Releases.

<text>Latest release: [FED-MINAL v0.1.0](https://github.com/FEDIBETI/FED-MINAL/releases/tag/v0.1.0) · [Download APK](https://github.com/FEDIBETI/FED-MINAL/releases/download/v0.1.0/FED-MINAL-v0.1.0.apk)</text>

> **Compatibility notice:** FED-MINAL v0.1.0 supports repositories owned by the GitHub account **`FEDIBETI` only**. Repositories owned by other users or organizations are not supported in this version.

## Features

- Dark Eclipse-inspired Android interface with electric-blue accents and official FED-MINAL branding.
- Persistent project catalogue. Projects appear only after you explicitly add them.
- Add repositories from the configured `FEDIBETI` profile through the terminal.
- Browse project icons, descriptions, star counts, and repository details.
- Search the local catalogue by repository name, full name, or description.
- Sort projects by name, star count, or recently added order.
- Inspect release versions, changelogs, release assets, file sizes, and download counts.
- Open repository and release pages in GitHub.
- Copy project and release URLs to the device clipboard.
- Choose and change the APK download folder using Android's system folder picker.
- Track downloads and inspect their status.
- Validate download URLs and redirects, check expected file sizes, verify GitHub SHA-256 digests when available, and validate the downloaded APK archive and Android manifest.
- Avoid overwriting existing files by creating a numbered filename when necessary.
- Back up the catalogue as versioned JSON and restore it through validation and confirmation.
- Persistent terminal command history.
- Native Rust command parsing through JNI, with Kotlin handling Android operations and command execution.

## GitHub account compatibility

This version is intentionally limited to **one GitHub profile: `FEDIBETI`**.

- Only repositories owned by `FEDIBETI` can be added.
- Repositories owned by other GitHub users are not supported.
- Repositories owned by external organizations are not supported.
- Repository lookup, project metadata, release information, and APK downloads are restricted to the configured `FEDIBETI` account.
- FED-MINAL does not automatically add every repository. You choose which supported repositories enter your catalogue.

FED-MINAL v0.1.0 is a personal project manager for the `FEDIBETI` GitHub profile, **not a universal GitHub repository manager**.

## Example commands

Run commands in the app's terminal:

```text
/help
/add app "Draxzix-Player"
/list apps
/search apps "player"
/sort apps name
/project info "Draxzix-Player"
/versions "Draxzix-Player"
/changelog "Draxzix-Player"
/release assets "latest" from "Draxzix-Player"
/open releases "Draxzix-Player"
/download folder
/download version "latest" from "Draxzix-Player"
/downloads
/engine
```

Projects must be added before using project-specific commands. Opening a project or release page does not start a download. APK downloads are initiated through terminal commands.

See [CHANGELOG.md](CHANGELOG.md) for release history.

## Download and installation

1. Open the [v0.1.0 release page](https://github.com/FEDIBETI/FED-MINAL/releases/tag/v0.1.0).
2. Download `FED-MINAL-v0.1.0.apk`.
3. Open the APK on your Android device and follow Android's installation prompts.
4. On first launch, choose the folder where FED-MINAL should save downloaded APK files.

This is an early **debug/testing build**, not a production-signed release. Android may ask you to confirm installation. Downloading an APK does not silently install it.

## Build and technology

- **Kotlin + Jetpack Compose:** Android interface, command execution, and platform integration.
- **Rust:** native terminal command parsing and syntax validation through JNI.
- **Gradle Kotlin DSL:** Android build configuration.
- **GitHub REST API:** repository and release metadata.
- **Android Storage Access Framework:** user-selected download destination.
- **GitHub Actions:** automated Rust checks and Android debug APK builds.

The Android workflow builds the Rust native library for ARM64, ARM32, and x86-64, packages the libraries into the debug APK, and uploads the APK as a workflow artifact.

## Scope and limitations

- Android only.
- GitHub account support is restricted to `FEDIBETI` in v0.1.0.
- Downloads require a published GitHub Release containing an APK asset.
- Android installation confirmation remains under Android's control.
- The catalogue is local to the device; catalogue backup and restore are provided for transferring its saved project entries.

## Credits

- **Created by:** FEDIBETI
- **Repository:** [FEDIBETI/FED-MINAL](https://github.com/FEDIBETI/FED-MINAL)
- **License:** [MIT](LICENSE)

---

*FED-MINAL — Your projects. Your GitHub. Your terminal.*
