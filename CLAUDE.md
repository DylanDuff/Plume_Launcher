# Plume Launcher (fork)

Android TV / Google TV launcher. Kotlin, framework Views only, **no dependencies on purpose** (RAM and APK size
on slow TVs). Do not add libraries.

## Remotes and branches

- `origin` = `DylanDuff/Plume_Launcher` (this fork), `upstream` = `aradhyas8/Plume_Launcher`.
- Fork work happens on `rework`; push there as commits land.

## Build, test, install

- JDK 17: `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home` (Gradle 9 / AGP 9).
- `./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`. Without `keystore.properties`
  the release build is signed with the local debug key; an install over a build signed with another key fails.
- Unit tests (JVM, no Android framework): `./gradlew testDebugUnitTest`. Instrumented tests in `app/src/androidTest`.
- The build reads `CHANGELOG.md`: `versionName` must have a `## <version>` section or the build fails.
- Install: `adb -s <tv>:5555 install -r app/build/outputs/apk/release/app-release.apk`.
- Never disable the stock launcher with `pm disable-user` (see README); Home is taken over by the Home button
  accessibility service instead.

## Architecture

- `MainActivity.kt` (~8k lines) is the home screen, settings panel and most behaviour. Other files are focused
  helpers (`Glass.kt`, `SnapScrollView.kt`, `ShowRows.kt`, `Cue*.kt`, ...). Pure logic lives in `internal`
  objects/functions so `app/src/test` can cover it without Android.
- Settings live in one `SharedPreferences` (`prefs`). Toggle lists store only the entries flipped from their
  default (e.g. `ch_flip`, `cw_off`), so new apps/channels get their default without a migration.
- Layout (`activity_main.xml`) is sized in dp for a 960x540dp canvas. Rows are `SnapScrollView`s that glide by
  whole items and clip 16dp outside the content edge (room for the focus lift).

## Shows rows (Continue Watching)

- Sources: Android TV Watch Next plus other apps' preview channels (`TvContract`), read with
  `READ_TV_LISTINGS`. `programColumns()` must list columns explicitly (some TVs lack `split_id`).
- `cards_rows` pref: `mixed` (one row), `title` (one row, Left/Right on the title switches source),
  `stack` (Per channel). See `ShowRows`.
- Cards are built lazily (`CARDS_AHEAD`): every card costs draw time each frame on slow TVs.

## Invariants that are easy to break

- **Glass**: `GlassLayer` paints blurred wallpaper under registered tiles, positioned from window coordinates
  at draw time. Anything that moves tiles without a layout pass (translation, scroll) must call
  `glass.kick(ms)` for the duration of the motion, or the frost lags behind.
- **Ink**: `fitInk()` picks white or near-black text per wallpaper region (`inkBehind`). New text on the home
  screen must be included there, or it stays the default colour on photos.
- **Focus**: `homeNav()` decides Up/Down/Left/Right on the home screen explicitly; Android's own focus search
  is not relied on. New focusable home views need a case there.
- **Overlays**: `homeFocusable(false)` blocks focus behind All apps / settings; new home containers must be
  covered by it.

## Conventions

- Comments explain why, in full sentences, as the existing code does.
- User-facing strings go in `res/values/strings.xml` (translations in `values-*`; missing ones are not a
  lint error).
- Brand marks for apps: `LOGOS` and `BRAND_COLOURS` in `MainActivity`'s companion object, keyed by package.
