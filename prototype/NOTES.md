# Settings rework notes

Decisions and open points for the settings panel, kept as we discuss the prototype. Newest decisions first.

## Decisions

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

## Open: parts that do the same job

From the Components page. Nothing decided yet.

- **Pick one of several** has six forms: chips beside the title, chips under it, picture choices (Size,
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
- Style's and Timers' help mention the top bar's icons; the top bar now has one icon.
- `section_appearance` and `help_appearance` are unused strings.

## Prototype differs from the app

- The Wallpaper page: the app has the In use card and 2-column tiles with caption icons; the prototype has a
  thumbnail row and plain tiles.
