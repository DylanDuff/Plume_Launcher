# Settings rework notes

Decisions and open points for the settings panel, kept as we discuss the prototype. Newest decisions first.

## Decisions

- 2026-11-29: Wallpaper is a normal row, first in the Home screen group (was the big card above it). In place of
  the icon it shows a square of the wallpaper, cropped to fill: 58dp, filling the 68dp row 5dp in from the top,
  bottom and left (radius 7, concentric with the plate's 12); name as the second line, chevron.
  The main list's group title now sits at the top. In Kotlin: drop `heroRow`, give `RowStyle` a picture in place
  of `icon`.
- 2026-11-29: The prototype stays lean: the panel and a Components page only. Notes live here, not in the page.

## Open: parts that do the same job

From the Components page. Nothing decided yet.

- **Pick one of several** has six forms: chips beside the title, chips under it, picture choices (Size,
  Position), a ‹ › stepped text value (only Icon style), a value that OK cycles (only Games → Show on Cue), and a
  page with a ✓ on the chosen option. Some ✓ pages go back after a pick, some stay.
- **On/off**: the switch, and the words On/Off as a value (Alert apps, an app's shows menu).
- **Pick several**: the app grid with ticks, a list of switches (Seerr seasons), On/Off text. Apps and rows uses
  the tick grid but OK opens a menu.
- **The wallpaper**: (main-list card now a row, see Decisions) the main-list card and the Wallpaper page's In use card differ in size, type and corners;
  In use is the only item with a resting fill. Previews come in 145dp and 182dp.
- **Intro text above a list**: 12, 13, 14 and 15sp, three paddings, two opacities.
- **Opens a page**: some rows have a ›, some only a value, some nothing.
- **Confirmations**: a popup in some places, a page with two rows in others.
- **Send from phone**: two QR pages (size, corners, address shown or not, Done vs Cancel).
- **Focus**: a white plate almost everywhere; photo tiles scale, changelog lines brighten, text fields show no plate.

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
