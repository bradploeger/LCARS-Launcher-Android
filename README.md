# LCARS Launcher

An Android home screen (launcher) in the style of the LCARS computer displays from Star Trek.
Kotlin, plain Android views, no third-party libraries. Android 8.0 and up.

## Build

In Android Studio: open this folder and run the `app` configuration. Or on the command line,
`./gradlew assembleRelease` for the APK and `./gradlew testDebugUnitTest` for the tests, which also
save pictures of every screen to `app/build/screens`.

Without the Android SDK: `tools/build-without-sdk.sh` (the needed files are listed at its top).

Raise `versionCode` in `app/build.gradle.kts` for every new version.

### Signing

Android only installs an update over an app that was signed with the same key. Put your
`debug.keystore` in this folder to keep using one key; git ignores it. Without it, builds are signed
with your computer's own debug key, and a phone that has the other version must uninstall it first.

## Code

- `LauncherActivity.kt` screens, menus, gestures
- `Views.kt` the LCARS shapes: elbow, block, app button, A to Z strip
- `AppRepository.kt` installed apps, icons, pinned and hidden apps
- `Predictions.kt` learns when apps are opened and picks the likely ones for the home screen
- `Folder.kt` folders in the side column
- `KeyboardView.kt` the keyboard for app search; `SearchBox.kt` the field that completes app names
- `Palette.kt` color schemes; add one to `Palette.ALL` and it shows up under Setup
- `Logic.kt` stardate and search

The font is Antonio, under the SIL Open Font License (`ANTONIO-OFL.txt`).
Star Trek and LCARS belong to CBS Studios. This is an unofficial fan project.
