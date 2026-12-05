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
  `stack` (Traditional, the default; the setting is Grouping: Traditional / Grouped / Merged). See `ShowRows`. The row's name always comes from its apps (no Row Name setting).
- Per channel: the first source fills the shows row; every other source is a stacked row in `@id/stack`,
  inflated from `shows_row.xml` (ids cleared). `HomeScroll` wraps the one-screen `content` plus the stack,
  keeps `content` exactly one screen tall, and glides so the focused stacked row sits at `anchor`. Only the
  focused row shows card titles (`labelRows`); app channel rows leave out the app mark.
- A card's app mark sits over its poster's top right corner, 6dp in (`CardParts.mark`, white when plain);
  the detail line under it is text only, shown on the focused card only.
- `CardRow` is the one abstraction for a row of cards (shows row = `shows`, stacked = `stackRows`): lazy
  building (`fill`, `CARDS_AHEAD`; every card costs draw time each frame on slow TVs), last focus, posters, ink.

## Control center

- The top bar has one icon (`controlButton`); everything else is in `ControlCenter`, a full-height card on the right
  laid out as Google TV's own panel (a view added to `root`, not a PopupWindow). `MainActivity.controlTiles()` defines
  each item's icon, live status and action; `ControlCenter`'s `HEADER` (power, Plume, system)/`GRID`/`CARDS` give each key its
  fixed place (no footer); what plays now is `ControlMedia`, at the top under the header (blurred cover, its own
  previous/play/next buttons tagged `media:*`) (Google TV's Google Home slot is Recent apps). No moving or hiding. A missing item closes the gap.
- Settings items open the TV's own screens where it has them: Sound uses `TV_SOUND` (TCL's overlay menu) before
  Android's page; Bluetooth falls back to Remotes & accessories (`TV_ACCESSORIES`). `openSettings(action, also=)`.
- While it is open, `routeKey` hands it every key (`controls.key`) and `homeFocusable(false)` blocks the page.
  `HomeScroll` must stay non-focusable or focus falls onto the page itself.

## Shows sources and order

- **Enabled Apps** (`pickShowSources`) is an `AppChoice` in the All apps grid; OK opens `appShowsMenu` for that
  app. Jellyfin and Seerr are tiles there too (`serviceApps`, `SERVICE_*` pseudo-packages, drawn like HDMI
  tiles): not set up, OK opens their Key page (back to the grid); set up, `serviceMenu` holds their controls. `cw_off` (packages) filters Watch Next items only; `ch_flip` holds channels flipped from `channelOn`'s default.
  `appChannels()` lists `TYPE_PREVIEW` channels only (TCL Live TV writes hundreds of broadcast channels).
- `AppChoice` (title, hint, apps, on, pick, setting) is the one grid picker; Choose apps uses it too.
- Row order: `rows_order` pref (source keys), applied by `ShowRows.ordered`; Move row (`movingRow`) reorders the
  rows already on screen in place (`moveRow`: stacked rows swap places, the shows row and the first stacked row swap
  their card views), so no card or poster is built again.

## App tile marks

- Order: icon pack → `LOGOS` (bundled marks; `true` = wordmark, sized by width via `wordmarkInset`) → a mark
  traced from the adaptive icon (`glyph`; wider than `WORDMARK_RATIO` is treated as a wordmark) → the icon.
- A bundled PNG mark (`drawable-nodpi/logo_*.png`) must be white on transparency, cropped to the mark.

## Wallpaper sources

- Choices are prefixed strings in `wp_light`/`wp_dark` (always equal): `bing`, `plain:`, `file:`, `photo:`, `video:`,
  `unsplash:<topic id>:<title>` (shuffles on `wp_every`), `unsplash-photo:<id>` (pinned), and the shuffles
  `shuffle:photos` / `shuffle:scenes`. A shuffle shows a plain `file:`/`video:` choice: read the picture on screen
  with `shownWallpaper()`, never `currentWallpaper()` (loading, video resume, thumbnails).
- Shuffles and Unsplash topics keep "now and next": the next item is fetched straight after a change, and a change
  only switches to something already on the TV (else the current one stays). Unsplash's next is `unsplash-next.jpg`,
  reported to Unsplash when shown. Shuffle Scenes downloads the next scene on its own thread and deletes only scenes it
  downloaded (`wp_scene_owned`). `ShufflePick` is the photo order (tested).
- Unused catalogue scenes are always deleted, when the settings panel closes (`closeLauncherSettings`), so scenes
  tried while comparing aren't downloaded twice. Own videos, the screensaver's scenes and a shuffle's now/next stay.
- Bing keeps one JPEG in `filesDir`; Unsplash keeps its photo (and a topic's next); both go when another wallpaper is
  chosen (`setWallpaper`). `folder:` slideshows were dropped (`retiredWallpaper` maps them to Bing).
- Unsplash: the user's own key (`noBackupFilesDir/unsplash-key`), entered on the TV or via `KeyTransfer`. Keep to the
  API guidelines: use the returned image URLs, hit `download_location` for each photo set, credit the photographer
  (`updateCredit`, the `featured` line). Demo keys get 50 requests/hour, so topic pages are cached for the session
  and a failed shuffle waits for the next interval.
- The 4K pack, Your shows and TMDB were removed; `retiredWallpaper` maps their saved choices back to Bing.

## Invariants that are easy to break

- **Glass**: `GlassLayer` paints blurred wallpaper under registered tiles, positioned from window coordinates
  at draw time. Anything that moves tiles without a layout pass (translation, scroll) must call
  `glass.kick(ms)` for the duration of the motion, or the frost lags behind.
- **Ink**: `fitInk()` picks white or near-black text per wallpaper region (`inkBehind`). New text on the home
  screen must be included there, or it stays the default colour on photos.
- **Focus**: `homeNav()` decides Up/Down/Left/Right on the home screen explicitly; Android's own focus search
  is not relied on. New focusable home views need a case there.
- **GPU budget**: the wallpaper is a SurfaceView the display composes, so the window paints little more than the
  tiles. Never paint a whole-screen picture in the window (the backdrop did: frame time 17 ms → 48 ms), and never
  dim/fade a row with view alpha (an extra buffer per frame); use colour filters or image alpha. Measure row changes
  with `adb shell dumpsys gfxinfo dev.plume reset` before and `dumpsys gfxinfo dev.plume` after.
- **Cue's bars** (`EqBars`) are a z-on-top SurfaceView drawn at 30 fps with a software canvas (a hardware canvas set
  the window redrawing). They draw nothing while `EqBars.covered` (set by `homeFocusable`), and at their views' alpha.
- **SurfaceView alpha** is not applied to the surface on this TV: fade a surface by drawing it translucent at the new
  opacity (`PhotoWallpaperSurface(translucent = true).fade`).
- **Coming back**: `onTrimMemory` keeps the poster cache while Plume is only hidden (halves it under pressure, empties it
  at `TRIM_MEMORY_COMPLETE`). Jellyfin's and Seerr's last lists are kept in `cacheDir/lists.json` (`saveLists`/`loadLists`)
  so their rows show at once after Android closed Plume.
- **Skeleton rows**: `saveSkeleton` keeps the last rows' keys and names (with the Rows choice) in the `skeleton` pref;
  before the first rows come, `showSkeleton` lays them out with stand-in cards (`SKELETON` group, no picture or text, still,
  no animation), so the real cards take their places without a layout shift. OK and hold do nothing on a stand-in.
- **Picture cache**: `decode` reads network pictures through `ImageCache` (`cacheDir/images`, SHA-1 names): kept while
  used, gone after 48 h unused or past 150 MB (least recently used first), pruned on resume at most every 6 h. `content://`
  pictures aren't kept (local, and an app may change what is behind the address).
- **Opened items**: a `ControlTile` with `expand` (Sources, Timers) opens inside the panel instead of running: a box laid out
  once at full size over `content` in `stage`, revealed by an animated rounded outline from the tile (`reveal`, no
  per-frame layout), other items faded and their focus blocked. Back collapses it. Its `ControlChoice`s come from
  `MainActivity.controlSources` (inputs with a signal first), the same on home and over apps.
- **Home Assistant** (`HomeAssistant.kt`): the `homeassistant` tile ("Home"), last in `GRID`, only once a server is set
  up (address + long-lived token via `credentials`, kept in `noBackupFilesDir/homeassistant`). It opens as a grid of tiles
  (`ControlTile.grid`) of the devices chosen in settings (`ha_devices` pref, "id\tname" lines so names show before the
  first answer), then Choose Devices…. OK runs `HomeAssistant.quick` and the panel stays (`ControlChoice.stays`); holding
  OK opens `ControlChoice.detail`, a page of `ControlSetting`s in the opened box (Left/Right `step`, OK `run`, Back
  returns to the grid). Over apps the hold is timed on release (`HomeOverride.LONG_PRESS_MS`). Choices' `icon`/`status`
  and settings' values are lambdas re-read each tick; states are polled only via `HomeAssistant.stale` (from the tile's
  status), so nothing is asked while the shade is shut. `send` shows the new state at once, debounces steps
  (`STEP_WAIT_MS`), and re-asks after `SETTLE_MS`. Kinds: light (brightness, colour temperature, colour, effect), climate
  (power, temperature, mode, fan/preset/swing when present), switch/input_boolean, fan, scene, script. Each tile needs
  its own drawables: a drawable carries its tint. The TV can't resolve local names (`.thinky`): use IP addresses.
- **Service keys**: `credentials(Credentials)` is the one key page (fields, Done, Send from phone via `KeyTransfer`,
  Remove) for Unsplash and Seerr. `KeyForm` is multi-field; values come back percent-decoded (`KeyForm.parse`).
- **Rotten Tomatoes (Seerr)**: `Seerr` finds a card's title through the user's Seerr search and reads
  `/{movie|tv}/{tmdbId}/ratings`. Only cards with a TvContract type of movie or TV (`Prog.kind`) and one clear match
  (`Seerr.match`, year when given) get a score; answers are cached in the `seerr` prefs (14 days found, 2 days none).
  The score goes on the focused card's detail line only (`rating`/`scoreLine`), as Google TV shows it. Only cards from `RT_APPS` (streaming
  services, media servers), Jellyfin and Seerr are looked up (`scored`); YouTube and live TV never are.
  Both scores are cached (`Seerr.Scores`, "critics;audience,time"); Rotten Tomatoes Score (`rt_score`: Off / Critics /
  Audience, `RT_SCORES`, on the Shows Row page; Off and unavailable without Seerr) picks the critics' tomato/splat or the audience's popcorn (`ic_popcorn`, `ic_popcorn_spilled`). All from Rotten Tomatoes' SVGs.
- **Jellyfin rows** (`Jellyfin.kt`, `jellyfinRows`): Next Up and Recently Added as `JELLYFIN_NEXT`/`JELLYFIN_LATEST`
  sources in `splitCards` (not in the mixed row), fetched every `JF_MS` in the background like Seerr's trending. Sign-in by
  user name and password; only the token is kept (`noBackupFilesDir/jellyfin`). Cards carry `Prog.jf` (the item id) and open
  in `jellyfinPlayer()`: `JELLYFIN_PLAYERS` lists the apps that open an item by id (Wholphin, Jellyfin for Android TV).
  A Jellyfin app's own cards get `Prog.jf` from the item id in their link (`jellyfinItem`); `splitCards` shows each item
  once, in the first row in order (Watch Next before Jellyfin's rows). Ids compare via `jellyfinId` (no hyphens).
  Jellyfin's Next Up joins the Watch Next row at its end (`jellyfinNextUp`). Jellyfin's Recently Added (built from the
  server's data, `movieFacts` for year/genres) replaces a Jellyfin app's own "recent" channel in `splitCards` and takes its
  place in `rows_order`. A Jellyfin app's other rows lose their app prefix (Title Case). A score goes first on the detail line.
- **Seerr trending row**: `seerrTrending` adds a `SEERR_TRENDING` source in `splitCards` (`title` / `stack` Grouping only),
  from `Seerr.trending` (released titles, TMDB backdrops). It never blocks the query: the last list is returned and a new
  one fetched in the background every `TREND_MS`, redrawing the rows. Its cards carry `tmdb`, so scores skip the search;
  they have no intent and open nothing yet. `group = "ch:seerr"` so Hide reads "Hide this show".
  Each carries Seerr's media `status`: the detail line says Requested/Available. Hold OK → Request… opens the request
  dialog (`requestSeerr`, a `SeerrDraft` in the settings panel; reuse it from the coming detail page): seasons, quality
  profile (server default first), 4K when Seerr has a 4K server. `Seerr.requestInfo` reads seasons and the Radarr/Sonarr
  servers and profiles through Seerr's `/service` API.
- **Top bar**: `applyTopBar` (on resume and every settings render) shows or hides the shade button (`shadeButtonShown`:
  hidden only while the gear override works) and places Cue (`placeCue`: centred, or `cue_place` right). Focus that
  would go to the button uses `topFocus()`.
- **Settings button**: the remote's gear button sends `KEYCODE_NOTIFICATION` (not `SETTINGS`), which Google TV opens
  its panel with. `HomeOverride.settingsKey` takes it when `Remap.SETTINGS_KEY` is on (a Remote keys mapping wins) and
  toggles the control center: Plume's own (via `MainActivity.front`) when Plume is in front, else `ControlOverlay`.
- **Control center over apps**: `ControlOverlay` is a second `ControlHost` for `ControlCenter`, drawn by the Home service
  as a non-focusable `TYPE_ACCESSIBILITY_OVERLAY` (no draw-over-apps grant); the service routes keys to it, so OK is
  clicked by `ControlCenter.key` (`routesKeys`). Items are shared (`controlItems` + `ControlActions`); ones that need
  Plume's screen open Plume with `OPEN_CONTROL_ITEM`, which shows its control center and `press`es that item. The TV
  has no window blur (`mBlurEnabled=false`, fixed in firmware), so the overlay is solid `#131D23`, Google TV's own.
- **Stock home visit**: the Home service covers the stock home whenever it shows. Opening it on purpose
  (`openStockHome`) sets `HomeWatch.visiting`, which an app window, `goHome` or Plume's `onResume` ends.
- **Editing the app row** starts from Move in an app's hold menu (`startEdit`); OK picks up/places, Back ends.
  Faded tiles fade their image and text (`fadeTile`), never the tile view. The hint uses `KeyCap`/`KeyIcon` spans.
- **App row**: its last child is the All apps tile (tag `ALL_APPS_TILE`), not an app. Code that treats row
  children as apps (editing, saving the order, the hold menu) must stop at `appTileCount()`.
- **Overlays**: `homeFocusable(false)` blocks focus behind All apps / settings; new home containers must be
  covered by it.

## Settings panel conventions

- The main list is one list (no groups): Appearance (Wallpaper first, a row with its picture at the end; Clock & Weather is a page inside it, `groupParent`/`groupRow`),
  Apps Row, Shows Row, Remotes, Screensaver, Cue, Permissions, Advanced. Changes are made in the app and in
  `prototype/settings.html` together, so the two stay in sync. A section is a `Triple` in `renderSettings`'s
  `sections`; Cue's Alerts/Music/Sports are sections too, with Cue as their crumb (`cueGroups`, `groupRow`).
- Labels are Title Case (English); help, second lines and status values are sentence case. Help text doesn't name
  Plume and refers to settings by their labels. Spanish and the other translations keep their own casing.
- Choosing: a row with a few short choices opens a menu under itself (`choiceMenu` → `popupMenu`; `MENU_HELP` or
  `themeHelp()` give per-choice help). A page of ✓ rows when each choice needs explaining, the list is long, or it
  comes from the TV. Size and Position keep picture choices (`ROW_ART`, Left/Right). OK never changes a choice.
- Permissions has every access Plume asks for, each with what depends on it; a feature missing one says so in its
  second line (`subs`, `needs_*` strings) rather than offering the grant itself.
- Settings icons are Solar (`so_*`, Linear; `so_*_fill`, Bold, used on the focused row by `filled()`), credited in the
  README (CC BY 4.0). `_fill` twins are found by name, so `res/raw/keep.xml` keeps them from the release shrinker. The control center uses them too (Bold on the focused item via `filledIcon`); other screens
  use Material Symbols (`ms_*`).
- Panel header and footer: the title only, no crumb (`showPage`'s `crumb` only keys the page for the slide); panel padding 32dp top and sides, 10dp bottom; the help is
  always three lines; the list's ScrollView fades its edges (a fading edge, drawn only where there's more to scroll).
- Design changes are discussed in `prototype/` first: `prototype/NOTES.md` holds decisions and the batch checklist.

## Cue

- One pill per item, side by side in `cueStack`, newest first (`cueArrange`). `@id/cue` is the selected item and the
  only focusable view; the others are reused copies of `cue_body` in `cueBefore`/`cueAfter` (`showPills`). Ids repeat
  across pills, so look up Cue's parts inside `cue`, never on the activity. Left/Right past the buttons' ends call
  `switchCue`. Selecting Cue only lights the pill (`cueExpanded` false): Left/Right go between pills;
  OK opens it (`expandCue`), Back closes it back to the lit pill (`CueView.back`, first in `onBackPressed`).

## Conventions

- `prototype/settings.html` is a hand-kept HTML replica of the settings panel for design review (see its README).
- Comments explain why, in full sentences, as the existing code does.
- User-facing strings go in `res/values/strings.xml` (translations in `values-*`; missing ones are not a
  lint error).
- Brand marks for apps: `LOGOS` and `BRAND_COLOURS` in `MainActivity`'s companion object, keyed by package.
