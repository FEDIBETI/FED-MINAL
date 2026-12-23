# FED-MINAL

**A terminal-driven Android project manager for your GitHub releases.**

FED-MINAL lets you add selected projects from the `FEDIBETI` GitHub account to a personal app catalogue, inspect their releases, and download release assets through terminal commands.

> **Status:** Early development. Features described below are planned until implemented and tested.

## Planned features

- Terminal-first command interface with a graphical project catalogue.
- Add projects explicitly with `/add app "Repository-Name"`.
- Browse project information, releases, versions, and changelogs.
- Download APK release assets through terminal commands.
- Persistent catalogue across app restarts.
- Eclipse-inspired dark interface with electric-blue accents.

## Example commands

```text
/help
/add app "Draxzix-Player"
/list apps
/info
/versions
/changelog
/download version "latest"
/downloads
/update check
/remove app "Draxzix-Player"
```

Commands will become available as their features are implemented.

## Technology

- Kotlin and Jetpack Compose — Android application and interface.
- Rust — terminal command engine (planned).
- Gradle Kotlin DSL — Android build configuration.
- GitHub REST API — repository and release metadata.

## Project scope

FED-MINAL is intended for Android. Projects appear in the catalogue only after the user explicitly adds them. Adding a project does not download or install it. Downloads are initiated from the terminal. Android may require user confirmation before installing an APK.

## Development

This repository is in early development. Build and contribution instructions will be added when the initial Android project structure is ready.

## License

FED-MINAL is licensed under the MIT License. See [LICENSE](LICENSE).
