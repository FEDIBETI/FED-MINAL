# FED-MINAL

**A terminal-driven Android project manager for GitHub repositories and releases.**

FED-MINAL lets you add selected repositories from the `FEDIBETI` GitHub account to a personal project catalogue, inspect their details and releases, and queue APK downloads from GitHub Releases.

## Current functionality

- Dark Eclipse-inspired Android interface with electric-blue accents.
- Persistent project catalogue stored on the device.
- Search the saved catalogue by repository name, full name, or description.
- Sort the catalogue by name, star count, or recently added order; the selected sort preference is saved.
- Explicit repository adding through the terminal using the GitHub REST API.
- Project cards with repository icon, description, and star count.
- Project details page with a link to the GitHub repository.
- Open an added project's GitHub repository directly with `/open repo`.
- Open an added project's complete GitHub Releases page with `/open releases` without starting a download.
- Release and changelog lookup for FED-MINAL or an added project.
- Release asset listing with file sizes and download counts.
- Open a selected GitHub release page directly from the terminal without downloading it.
- `/copy release` copies a selected release's GitHub page URL to the device clipboard without downloading it.
- User-selected APK download folder through Android's system folder picker; the choice is saved across app restarts and can be changed with `/download folder`.
- APK downloads are written directly into the selected folder using Android's Storage Access Framework, with HTTPS/GitHub URL validation, redirect-host checks, expected-size verification, optional GitHub SHA-256 digest verification, complete APK archive traversal with Android manifest verification, and duplicate-active-download prevention. Existing filenames are preserved by creating a numbered copy instead of overwriting an earlier APK.
- Track and inspect multiple downloads, including their saved status.
- Clear completed or failed download records with explicit confirmation; this only removes tracking entries and never deletes APK files.
- Persistent command history with a clear-history command.
- `/copy catalogue` copies saved project names and GitHub URLs to the device clipboard.
- Versioned JSON catalogue backups via `/backup catalogue`, copied to the clipboard.
- Validated catalogue restoration via `/restore catalogue`, with explicit confirmation and safe merging that preserves existing projects.
- `/copy project "Repository-Name"` copies one saved project's GitHub URL after validating it.
- `/copy history` copies the saved terminal command history to the device clipboard.
- Local `/stats` summary for saved projects, combined stars, tracked downloads, command history, and catalogue sorting; it does not make a network request.
- `/connection` checks access to the GitHub API and reports public account details without changing the catalogue.
- Clear terminal output independently of saved command history.
- Refresh saved repository metadata from GitHub.
- Confirmation-based project removal with `/remove confirm` and `/remove cancel`; this only changes the local catalogue.
- Native Rust command parsing through JNI, including quoted-argument tokenization and invalid/unclosed-quote checks before Kotlin executes a command.
- `/engine` reports whether the native Rust parser or Kotlin compatibility mode is active.
- View saved project details locally with `/project info` without a network request.
- Excludes VOIDEX and The-ZULFIQAR-Add-On from the catalogue.

## Terminal commands

```text
/help
/add app "Repository-Name"
/list apps
/search apps "query"
/sort apps name|stars|recent
/open repo "Repository-Name"
/open releases "Repository-Name"
/project open "Repository-Name"
/project info "Repository-Name"
/project check "Repository-Name"
/project refresh "Repository-Name"
/remove app "Repository-Name"
/versions
/versions "Repository-Name"
/changelog
/changelog "Repository-Name"
/release assets "latest" [from "Repository-Name"]
/open release "latest" [from "Repository-Name"]
/copy release "latest" [from "Repository-Name"]
/download folder
/download version "latest"
/download version "1.0.0" from "Repository-Name"
/downloads
/downloads clear completed
/downloads clear failed
/downloads clear confirm
/downloads clear cancel
/history
/clear history
/copy project "Repository-Name"
/copy history
/copy catalogue
/backup catalogue
/restore catalogue
/restore confirm
/restore cancel
/stats
/clear terminal
/connection
/engine
/info
```

Projects must be added before using project-specific commands. Opening a project details page does not download anything. Downloads are started only through terminal commands. Android may require user confirmation before installing a downloaded APK.

## Technology

- Kotlin and Jetpack Compose — Android application and interface.
- Gradle Kotlin DSL — Android build configuration.
- GitHub REST API — repository and release metadata.
- Android Storage Access Framework — user-selected APK download destinations.
- Rust terminal core — native command tokenization and syntax validation, compiled for Android ARM64, ARM32, and x86-64 and called through JNI.
- Kotlin — command dispatch, Android UI and platform services, GitHub API access, and downloads.

## Build

GitHub Actions builds the Rust native library for Android ARM64, ARM32, and x86-64, packages it into the debug APK, and uploads the APK artifact. A separate Rust workflow runs the terminal-core unit tests. Android APK builds run on pushes, pull requests, and manual workflow runs.

## Project scope

FED-MINAL is an Android project. The catalogue only contains repositories the user explicitly adds. It does not automatically add every repository in the account.

## License

FED-MINAL is licensed under the MIT License. See [LICENSE](LICENSE).
