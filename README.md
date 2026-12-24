# LCARS Launcher

An Android home screen (launcher) in the style of the LCARS computer displays from Star Trek.
Kotlin, plain Android views, no third-party libraries. Android 8.0 and up.

## Inspiration

Michael Okuda, who designed LCARS, describes the interface in this video:

[![Watch Michael Okuda describe the LCARS interface on YouTube](https://img.youtube.com/vi/ewF5hbJXMtE/hqdefault.jpg)](https://www.youtube.com/watch?v=ewF5hbJXMtE)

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

- `LauncherActivity.kt` screens, menus (shown in the main display, never as pop-ups), gestures
- `Views.kt` the LCARS shapes: elbow, block, app button, A to Z strip
- `AppRepository.kt` installed apps, icons, pinned and hidden apps
- `Predictions.kt` learns when apps are opened and picks the likely ones for the home screen
- `Folder.kt` folders in the side column
- `KeyboardView.kt` the keyboard for app search; `SearchBox.kt` the field that completes app names
- `FileScreen.kt` the file explorer; `FileStore.kt` reads, copies, moves and deletes; `FileRow.kt` draws a file;
  `FileProvider.kt` hands one file, read-only, to the app that opens it
- `Palette.kt` color schemes; add one to `Palette.ALL` and it shows up under Setup
- `Logic.kt` stardate and search

The About screen (tap the LCARS corner, or Setup > About) has the version, links and the notices below.

## Manifesto

I build every project by the principles in my personal manifesto on privacy, freedom, transparency and authenticity. LCARS Launcher has no ads, trackers or internet permission, and its About screen links to the manifesto. Read the full text at [bradploeger.com/manifesto](https://bradploeger.com/manifesto/).

## Legal

STAR TREK ® and related marks are trademarks of CBS Studios Inc. All rights reserved.

LCARS Launcher is in no way affiliated with CBS Studios Inc.

LCARS was designed by graphic artist Michael Okuda.

The font is Antonio, under the SIL Open Font License (`app/src/main/res/raw/antonio_ofl.txt`).
