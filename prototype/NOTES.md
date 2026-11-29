# Settings rework notes

Decisions and open points for the settings panel, kept as we discuss the prototype. Newest decisions first.

## Implementation (batch 1)

Started 2026-11-29. Ticked as each lands in the app; installed on the TV after each phase.
Answers: Timers off hides them on Cue and the Control Shade's Timers item; Spanish keeps its own casing; your
uploaded videos stay out of both shuffles.

**Phase 1: labels and text** (installed 2026-11-29; other languages keep their old wording until translated)
- [x] Title Case for settings labels (English only)
- [x] Renames: Remotes, Override Control Shade, Weather (Cue), Live Wallpapers, Sent from Phone, Photo of the Day, Change Every, Add from Phone
- [x] Help text: shorter, no "Plume", Control Shade; fix Glass (Clear), Style (top bar), Timers help

**Phase 2: layout** (installed 2026-11-29)
- [x] Main list: no groups; Wallpaper row with a 16:9 preview; Style after Wallpaper
- [x] Permissions page; Cue loses its access rows; "Needs …" second lines
- [x] Advanced page: Backup, Updates, Open Google TV Home, Experiments, debug preview
- [x] Cue: Timers switch (off hides Cue timers + shade item), Weather under Timers, Alerts/Music/Sports subpages
- [x] Row Name dropped; Rows defaults to Per Channel
- [x] Delete Unused Scenes always on, cleared when settings close

**Phase 3: controls** (installed 2026-11-29)
- [x] One switch shape
- [x] Menus for choices (popupMenu under the row, per-option help: Theme, Alert Privacy); OK no longer cycles
- [x] Open YouTube With as a page; Show on Cue is a menu too (short choices rule) rather than Left/Right

**Phase 4: wallpaper pages** (installed 2026-11-29)
- [x] No In Use row; tick at the top right of the source in use
- [x] Sent from Phone page (Add from Phone, your photos); TV and USB Photos dropped, folder wallpapers fall back to Photo of the Day. Shuffle Your Photos lands in Phase 5
- [x] Live Wallpapers: grouped by provider, Uploaded page. Shuffle Scenes lands in Phase 5
- [x] Photo of the Day page with Set as Wallpaper (Bing gives no place name, so the page has no "Today:" line)
- [x] Shuffle group on the Wallpaper page (Change Every, Shuffle Now)

**Phase 5: shuffle and caching** (installed 2026-11-29)
- [x] Now + next for Unsplash, your photos and scenes; clean-up rules. Shuffle Your Photos (Sent from Phone) and
  Shuffle Scenes (Live Wallpapers) added; Change Every marks Every Day for scenes.
  Simplified from the plan: your next photo is decoded at its turn (the current one stays until it's ready, then they
  crossfade) rather than a minute ahead; a scene change uses the existing poster-frame crossfade. Left in the code,
  unreachable: the folder slideshow engine (folderPhoto, nextPhoto, photoKey…), to remove in a cleanup pass.

## Implementation (batch 2)

Started 2026-11-29, made in the app and the prototype together.
- [x] Style is renamed **Appearance**, with Wallpaper as its first row (picture at the end). Its main-list line
  reads "<wallpaper> · <theme>". The Wallpaper row is no longer on the main list.
- [x] Main list order: Appearance, Clock & Weather, Apps Row, Shows Row, Remotes, Screensaver, Cue, Permissions,
  Advanced (Remotes and Cue swapped).
- [x] **Header and footer standardised**: no crumbs (dropped after trying them);
  crumb, title and help start 16dp in (the rows' content edge); panel padding 32 top and sides, 10 bottom (was 40/32/32, then 28/24, then 10/10, then 20 top); 20dp
  title → list, 12dp list → help; help always three lines. The list fades out under the header (16–28dp) and the
  help (28–32dp) only when there's more to scroll that way (app: ScrollView fading edge; prototype: CSS mask).
- [x] Page notes (Backup, Rows, Add a Key, key pages, Photo of the Day, Live Wallpapers…) share one style: 14sp,
  16dp in like the title (`pageNote`). Backup's had no inset at all. Text fields' text starts 16dp in too.
- [x] **Editing the apps row**: Move (an app's hold menu) opens the full edit mode: OK picks a tile up or puts it
  down, Left/Right move the one held, OK on another tile picks it up, Back ends. The other tiles fade while one is
  held. The hint above the row is key caps and arrows with a word each ("‹ › Move · OK Place · Back Done").
  Rearrange Apps is dropped from Apps Row.
- [x] **Hold menus**: the home row's is Move, Remove from Row, Uninstall. All Apps gets its own (holding OK used to
  pin the app straight away): Add to Home (Move to Front when it's already there), Change Picture, App Info, Uninstall.
- [x] Apps Row: App Names sits under Order (Choose Apps, Show Inputs, Order, App Names, Icon Style, Icon Pack,
  Size, Position).
- [x] Control Shade header: Plume's settings first, the TV's settings (gear) at the edge; the TV's still opens
  focused (`ControlCenter.DEFAULT`).
- [x] Control Shade: Timers opens inside the panel like Sources (recent lengths, hold OK to remove one; Other
  Length…; Stopwatch; Live Now). Over an app, Other Length… and Live Now open Plume at that page. The popup menu goes.
- [x] Cue opened (focused) stays pinned to the top and grows down; it no longer drops below the bar onto the apps
  when the room beside the clock is short (it keeps 300dp and may reach over the clock column's edge).
- [x] Cue shows each thing as its own pill, side by side, newest first (up to 3 in view). The selected one opens;
  Right past its last button (Left past its first) opens the pill beside. The marks row inside the open tile is gone.
- [x] An open timer looks like iOS's timer Live Activity: round buttons on the left (pause/resume in orange, then
  cancel and +1 in the ink), its name and the time left large in orange on the right; paused, the time dims.
  Same over apps (the overlay draws with cueBind too).
- [x] Cue fixes from the TV: the open tile beside other pills is 340dp (buttons were clipped, a timer's digits cut
  off); timer circles 44dp and digits 40sp; the row of pills moves right to clear the clock column (`placeStack`).
- [x] Open music: art (64dp) and text on top with the app's mark top right, then the seek bar and buttons across the
  tile below.
- [x] Moving between pills: the content slides out the way you pressed and fades, the tile resizes while the pills
  glide and fade into place, and the new content slides in.
- [x] Settings icons are Solar (480 Design, CC BY 4.0): Linear at rest, Bold on the focused row (`so_*` drawables,
  converted from Iconify's SVGs; credited in the README). The home screen, Cue and the shade keep Material Symbols.
  The prototype embeds the same icons.
- [x] Shows Row: Apps and Rows is renamed **Enabled Apps** and comes first. A fresh install shows every app's rows
  (`ch_all_on`, decided once at first launch); existing installs keep the old default (Continue Watching rows only).
  Icons: Enabled Apps tv, Hidden Shows filter-close (Solar has no filter-x), Trending from Seerr eye, Rotten Tomatoes
  a tomato drawn for Plume in Solar's Linear/Bold manner (`so_tomato`).
- [x] Control center icons are Solar too, Bold on the focused tile (`filledIcon`). Wired network uses wi-fi-router
  (Solar has no Ethernet); Plume Settings is smart-home with the settings cog in
  place of its waves (`so_plume_settings`).
- [x] Cue: selecting it only lights the pill; OK opens it, Back closes it, Left/Right move between pills.
- [x] Shade: the now-playing card keeps play/pause in its circle, drawn at 13dp (they fill their box) with play nudged 1dp right.
- [x] Smooth Volume removed (setting and feature): the Home service always filters keys except on Fire OS.
- [x] Appearance: Clock & Weather sits below Glass.
- [x] Shade: no footer (the Plume label is gone); power joins the header: power, Plume Settings, Settings.
- [x] Shade: what plays now sits at the top (under the header) while something plays (`ControlMedia`): blurred,
  darkened cover behind (no artwork thumbnail), title + artist, a progress line, and previous / play-pause / next as buttons.
- [x] Appearance: Control Shade Button (hide it; only while Override Control Shade is on, so the shade and settings
  stay reachable) and Cue Position (Centre / Right; Right ends 8dp before the button, or where it was when hidden).
- [x] Shade: focused items stay outlined; only the player card's buttons are filled.
- [x] Shows Row: App Mark has Off; Rotten Tomatoes Score (Critics / Audience) under Rotten Tomatoes Scores.
- [x] Rotten Tomatoes' spilled popcorn SVG (`ic_popcorn_spilled`).
- [x] Jellyfin: Shows Row → Jellyfin (sign-in), Next Up, Recently Added, Jellyfin Player (when 2+ apps); Advanced →
  Refresh Home Screen.
- [x] Jellyfin items show once (by item id) across Watch Next and Jellyfin's rows.
- [ ] Jellyfin next: Jellyfin's own ratings,
  clear-logo cards.
- [x] Shows Row: Jellyfin and Seerr move into Enabled Apps as tiles (sign-in when not set up, their controls when set
  up); Grouping reads Traditional / Grouped / Merged in that order; App Mark is Provider Icon.
- [x] Editing hint: what moves the tile on the left, OK and Back on the right; key caps a little smaller; 14dp
  between the hint and the row.
- [x] Icon Style's help no longer says "Press Left or Right" (it's a menu).
- [x] Prototype brought in line with batch 1 as built: Theme's per-choice help, Photo of the Day without a
  "Today:" line, Show on Cue as a menu, Glass/Appearance/Theme help as in the app.

## Decisions

- 2026-11-29: Cue's Rain and Snow Soon is labelled **Weather** (`isl_wx_rain_row`); its help still says it's rain or
  snow in the next hour.
- 2026-11-29: **Cue's groups are subpages.** Cue page: Cue, Timers, Weather (switches), then Alerts ›, Music ›, Sports ›
  (value On/Off; "Needs notification access" as the second line when missing). Each
  subpage starts with its own switch, and its options show while it's on: Alerts (Alert Privacy, Alert Apps,
  Alerts Over Apps, Alert Time), Music (Hide Music When Paused), Sports (Games). Alerts comes before Music.
- 2026-11-29: **Timers is an on/off switch** in Cue (pref `isl_timers`, on), no longer a page for starting one:
  the Control Shade's Timers item does that. Help: "Timers and the stopwatch on Cue. Start them from the Control
  Shade." Open: what off does in the app (hide timers on Cue and the shade's Timers item?). `pickCueTimer` goes.
- 2026-11-29: **Menu or page: by what the options need, not how many.** A menu for short lists that explain
  themselves (two options or more). A page of options when each option needs explaining (Rows), the list is long
  (Change Every, Date/Time Format) or comes from the TV (Icon Pack, Open YouTube With, now a page again). While a
  menu is open, an option with its own help shows it in the help line (Alert Privacy: Full / App Only / Calls Only).
- 2026-11-29: **Row Name is dropped.** The Shows row is always named by its apps (Automatic); the `row_name` pref,
  `pickRowName` and its strings go.
- 2026-11-29: **Per Channel is the default** for Shows Row → Rows. The app falls back to Mixed today
  (`ShowRows.mode` returns `MIXED` when nothing is saved); change that fallback to `PER_CHANNEL`.
- 2026-11-29: **Every chip choice is a menu now** (same as Theme): Glass, Clock Style, Clock Size, Units, Order,
  Icon Style, App Names, When to Show, When Hidden, App Mark, Open YouTube With, Hide Music When Paused, Alert
  Privacy, Alert Time. The chips (beside and under the title) and the ‹ › stepped value are gone; Left/Right do
  nothing on these rows. Size and Position keep their picture choices for now. In Kotlin: `choices()` goes; the
  rows in the `choices` map and Icon Style open `popupMenu` from the row.
- 2026-11-29: **Theme is picked from a menu**, the control shade's Timers menu (`popupMenu`/`holdMenu`): the row
  shows the theme with an up-down mark; OK opens a card under the row (#F7F8FA, radius 12, 6dp padding, rows
  40dp+, icon per theme, ✓ on the one in use, focus starts there); Up/Down move, OK picks and closes, Back
  closes. No chips, and Left/Right do nothing on it. In Kotlin: Theme's row action calls `popupMenu` anchored to
  the row instead of `steps[R.string.theme]`.
- 2026-11-29: **Help text voice.** Short, and it doesn't name Plume (the TV is already showing Plume); it names
  settings by their labels. Permission second lines are a few words (Home, Control Shade, remote keys / Cue, Now
  Playing / Cue alerts over apps / Screensaver timing, Home / Shows row). Help now says "Control Shade" where it
  said control center.
- 2026-11-29: Home & Remote is renamed **Remotes** (`section_remote_home`); help that pointed to it says Remotes.
- 2026-11-29: **Open Google TV Home** (the stock home link, `openStockHome`) moves from Home & Remote to Advanced,
  after Updates.
- 2026-11-29: **Permissions** is a top-level page (after Home & Remote): Accessibility, Notification Access, Show
  Over Apps, Secure Settings (adb), TV Listings. Each row: state as its value (Allowed / Give access / Needs ADB /
  Not on this TV), what depends on it as the second line, OK opens Android's screen or the adb steps. Its main-list
  line reads "All allowed" or "N need access". Cue loses its Notification Access and Show Over Apps rows; a feature
  missing a permission says so in its second line ("Needs notification access", "Needs show over apps", "Needs
  accessibility"). Why: notification access also feeds the Control Shade's Now Playing card, and accessibility
  runs the shade over apps, so these aren't Cue's. Home Opens Plume stays a switch in Home & Remote.
- 2026-11-29: Settings Button Opens Control Center is renamed **Override Control Shade** (`settings_key`). Its
  help still explains what it does (the remote's gear button opens Plume's control center).
- 2026-11-29: **No groups on the main list.** One list: (Finish Setup), Wallpaper, Style, Clock & Weather, Apps
  Row, Shows Row, Cue, Screensaver, Home & Remote, **Advanced**. Advanced (icon tune, no second line) opens a page with Backup, Updates, an **Experiments** switch (pref `experiments`, off; not
  wired to anything yet) and, on debug builds, Preview Home Setup Popups.
- 2026-11-29: **One switch shape.** Same 44x24 track and same 18dp white knob (soft shadow) on and off; only the
  track colour and the knob's side change. Off: ink 20% (28% focused), knob left. On: ink 80% (full focused),
  knob right. Replaces Material 3's outlined-off / small-knob style in `switch()`.
- 2026-11-29: **OK doesn't change a choice.** On rows with several options (chips, picture choices, the ‹ ›
  value) only Left and Right step; OK does nothing. In Kotlin: those rows' actions stop calling `steps[k](1)`
  (Theme, Glass, Order, Icon Style, Size, App Names, Position, When to Show, When Hidden, App Mark, Units, Clock
  Style/Size, Cue's choices, Open YouTube With). Games → Show on Cue, which only OK cycles, needs Left/Right too.
- 2026-11-29: **Style sits right under Wallpaper**: Wallpaper, Style, Clock & Weather,
  Apps Row, Shows Row, Cue, Screensaver.
- 2026-11-29: **Live Wallpapers groups scenes by provider** (NASA Earth, Apple Aerial, Amazon Fire TV), as the
  prototype shows, not by category (Nature, Space…) as the app does today. In Kotlin: `pickVideoWallpaper` groups
  `videoScenes()` by `VideoScene.source` instead of `category` (the `nasa_earth`, `apple_aerial` and
  `amazon_fire_tv` strings already exist for the names).
- 2026-11-29: Live Wallpapers groups your own videos under one **Uploaded** row (value "N videos") that opens an
  Uploaded page: Add from Phone first, then your videos, then Remove a Video…. They were three separate rows on
  Live Wallpapers.
- 2026-11-29: **Shuffle for your photos and for scenes.** Sent from Phone gets a Shuffle Your Photos row (every
  photo you sent, in turn); Live Wallpapers gets Shuffle Scenes (downloaded scenes in turn, as the Aerial Views
  screensaver already plays them). The Wallpaper page's group becomes **Shuffle**: Change Every (was Change Photo
  Every; help "How often a shuffling wallpaper moves to the next photo or scene.") and Shuffle Now, shown while
  any shuffle is in use. In Kotlin: new choices (e.g. `shuffle:uploads`, `shuffle:scenes`), `wallpaperTick` covers
  them, and a live shuffle swaps the VideoWallpaper's file. Today only folders and Unsplash topics cycle.
- 2026-11-29: Photo cycling settings sit on the Wallpaper page under the tiles, in a **Changing Photos** group:
  Change Photo Every (always) and Shuffle Now (only while an Unsplash topic shuffles). They are no longer on the
  topic's page.
- 2026-11-29: **Photo of the Day has its own page**: the tile opens it instead of setting the wallpaper. A short note (a new
  photo from Bing every day, today's place) and a Set as Wallpaper row, ticked once Bing is in use.
- 2026-11-29: **No In Use row** on the Wallpaper page. The source in use (and, inside Unsplash, the topic or photo
  in use) has a tick badge at the top right of its picture: a white 22dp circle with a check, the same badge as
  the app picker. Its options page goes: Change Photo Every and Shuffle Now move (see Changing Photos); Preview was only a stand-in for OK on the tile. In Kotlin: drop the `pickWallpaper` summary card and
  `pickActiveWallpaper`; `wallpaperTile`'s bottom-right tick moves to the top right.
- 2026-11-29: **Title Case for every settings label**: row, page, group and tile titles, buttons and choice options
  (e.g. Clock & Weather, Sent from Phone, Apps Move Down, Every 30 Min). Small words (a, and, from, of, to, with…)
  stay lower case unless first or last. Help text, second lines and status values stay sentence case, as do
  units (2 s, 5 min). Help text that names a setting uses its label ("Needs Home Opens Plume"). In Kotlin this is
  strings.xml (and the translations' conventions need a decision).
- 2026-11-29: The Bing wallpaper is **Photo of the Day** everywhere (tile, its page, the Wallpaper row). Briefly
  labelled Bing, then changed back.
- 2026-11-29: **Sent from phone** replaces Your photos as a top-level wallpaper tile and opens the uploads page
  directly; Add from phone is the first row on that page (no separate page in between). **TV and USB photos is
  dropped** from wallpapers, so folder slideshows go: Edit photos now only exists for an Unsplash topic. The
  screensaver's own "Your photos" folder choice is untouched. In Kotlin: `pickMyPhotos` and the wallpaper side of
  `browsePhotoFolders` go; the uploads grid gets the Add from phone row; `folder:` wallpapers need mapping to
  something (as `retiredWallpaper` does for removed sources).
- 2026-11-29: Wallpaper labels. The video tile is **Live wallpapers** (tile and page; it holds your own videos
  too). "Aerial Views" stays the screensaver's name for the downloaded scenes. **Your**, not My, everywhere:
  Your photos, Your uploads. A row or tile's label is the title of the page it opens: Add from phone (was
  "Add from your phone"). Strings: `aerial_views` on the wallpaper tile →
  `video_wallpapers`; `wall_my_photos`, `my_uploads` reworded; `choose_folder` and `add_from_your_phone` titles
  replaced by the labels that open them.
- 2026-11-29: Wallpaper is a normal row, first in the Home screen group (was the big card above it), with the
  wallpaper icon like its neighbours. In place of the chevron it shows a 16:9 preview cropped to fill: 103x58dp,
  5dp in from the plate's top, bottom and right (radius 7, concentric with the plate's 12); name as the second
  line. In Kotlin: drop `heroRow`; settingsRow takes the picture at its end (RowStyle.thumb, resized).
- 2026-11-29: The prototype stays lean: the panel and a Components page only. Notes live here, not in the page.

## Plan: downloading and caching shuffled wallpapers

Agreed 2026-11-29. A change only ever switches to something already on the TV and ready to show; it never waits on
the network, and a failed fetch keeps the current picture and retries later (no loading state, ever).

- **Now and next.** Each shuffling source keeps at most two items: the one showing and the next one. The next is
  fetched in the background straight after each change, so it has a whole interval to arrive (and survives the TV
  sleeping in between). Driven by `wallpaperTick`, which runs while the home screen shows.
- **Unsplash topic**: now + next photo on disk. Report the photo to Unsplash (`download_location`) when it goes on
  screen, not when it's prefetched. Crossfade on change.
- **Photo of the Day**: Bing publishes a day's picture only on that day, so there is no "tomorrow". Fetch the new
  one when it appears and swap only once fully downloaded and decoded (what `Bing.refresh` already does).
- **Shuffle Your Photos**: already local; decode the next photo about a minute before the change (a decoded 4K
  photo is ~33 MB of RAM, so not further ahead).
- **Shuffle Scenes**: the whole catalogue, with only now + next on the TV. Each change downloads one new scene in
  the background. The swap goes through a still frame of the next scene (fade to the still, start the video under
  it, drop the still), since two video decoders at once aren't reliable on slow TVs. Change Every is not capped,
  but the page marks **Every Day** as "Recommended for scenes" while scenes shuffle, and the help says why.
- **Clearing up.**
  - The outgoing item is deleted as soon as the new one is showing (scene playing, photo drawn).
  - Choosing another wallpaper deletes that source's now + next at once (as Bing and Unsplash already do).
  - A failed or interrupted download deletes its partial file.
  - Only files the shuffle fetched itself are deleted: a scene you picked yourself, scenes the Aerial Views
    screensaver uses, and your own uploads are never touched (track shuffle-owned files separately).
  - Before fetching a scene, check free space; if it's short, skip the fetch and keep the current scene.
  - **Unused scenes are always deleted; there is no setting** (Delete Unused Scenes is gone). Scenes the
    wallpaper no longer uses are cleared **when the settings panel closes**, not while it's open, so comparing
    scenes doesn't mean downloading each one again. Your own videos and scenes the screensaver uses stay. In
    Kotlin: the `video_keep_one` pref and row go; the clean-up moves to `closeLauncherSettings()`.

## Open: parts that do the same job

From the Components page. Nothing decided yet.

- **Pick one of several** (now: menu, picture choices, tick page; chips and ‹ › gone) had six forms: chips beside the title, chips under it, picture choices (Size,
  Position), a ‹ › stepped text value (only Icon style), a value that OK cycles (only Games → Show on Cue), and a
  page with a ✓ on the chosen option. Some ✓ pages go back after a pick, some stay.
- **On/off**: the switch, and the words On/Off as a value (Alert apps, an app's shows menu).
- **Pick several**: the app grid with ticks, a list of switches (Seerr seasons), On/Off text. Apps and rows uses
  the tick grid but OK opens a menu.
- **The wallpaper**: settled (row on the main list, ticks on the Wallpaper page). Previews still come in 145dp
  and 182dp.
- **Intro text above a list**: 12, 13, 14 and 15sp, three paddings, two opacities.
- **Opens a page**: some rows have a ›, some only a value, some nothing.
- **Confirmations**: a popup in some places, a page with two rows in others.
- **Send from phone**: two QR pages (size, corners, address shown or not, Done vs Cancel).
- **Focus**: a white plate almost everywhere; photo tiles scale, changelog lines brighten, text fields show no plate.

## Open: labels that don't match the page they open

- Unsplash's Access key tile → opens a page titled Unsplash.
- Updates → opens "What's new in 1.8".

## Open: polish

- Screensaver → Your photos draws its ✓ as a text character, not the check icon.
- Group titles above wallpaper pictures are 8dp tighter than above rows.
- The popup title is bold; every other title is medium.
- Text fields use 14sp inside 16sp rows.
- Glass help still mentions a Clear option (only Off and Frosted exist).
- Style's help mentions the top bar's icons; the top bar now has one icon. (Timers' help is rewritten.)
- `section_appearance` and `help_appearance` are unused strings.

## Prototype differs from the app

- The Wallpaper page: the app has the In use card and 2-column tiles with caption icons; the prototype has a
  thumbnail row and plain tiles.
