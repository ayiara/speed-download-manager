# Contributing to Speed Download Manager

Thank you for your interest in contributing to **Speed Download Manager**!

## Reporting Bugs & Requesting Features

- Before opening a new issue, please search existing [GitHub Issues](https://github.com/ayiara/speed-download-manager/issues) to avoid duplicates.
- For bug reports, include:
  - Android version and device model
  - App version (`Settings → About`)
  - Clear steps to reproduce and expected vs. actual behavior
  - Relevant logcat output if available

## Pull Request Workflow

1. **Fork** the repository and create a new branch from `main`:
   ```bash
   git checkout -b feat/your-feature-name
   ```
2. Keep your changes focused, clean, and consistent with the existing Kotlin, Jetpack Compose, and Material 3 code style.
3. Keep English (`app/src/main/res/values/strings.xml`) and Indonesian (`app/src/main/res/values-in/strings.xml`) string resources 100% in sync without unused resources.
4. Verify your changes locally before opening a Pull Request:
   ```bash
   ./gradlew :app:testDebugUnitTest
   ./gradlew :app:lintDebug
   ./gradlew :app:assembleDebug
   ```
   All unit tests must pass and `lintDebug` must finish with **0 errors** and **0 `UnusedResources`**.
5. Open a Pull Request targeting `main` with a clear summary of what changed and why.
