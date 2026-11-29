# Settings prototype

`settings.html` is a click-through replica of Plume's settings panel (light theme, no glass), for marking up
changes before rebuilding the real settings. Open it in a browser; it needs no build. Fonts load from Google Fonts.

- Keys: arrows move, Enter is OK, Esc is Back, N attaches a note to the focused row. Clicks work too
  (a click is focus plus OK; a click on a choice picks it).
- The top bar switches the device (Google TV / Android TV / Fire TV) and the facts that show or hide rows
  (HDMI sources, Seerr, Home set up, adb permission, debug build, more under More).
- Notes, settings and device flags are kept in the browser's localStorage. Export notes as Markdown,
  grouped by page.
- **Components** (top bar, or `settings.html#components`) catalogues every kind of part the settings and the
  control center are built from, at rest and focused, at the Kotlin's sizes, with where each is used, a table of
  parts that do the same job, and polish flags. Component notes join the Markdown export.
- The inspector shows the focused row's pref key, string key, condition and the Kotlin behind it.

It is a snapshot: strings, options and conditions were copied from `MainActivity.renderSettings()`,
`strings.xml` and `strings_cue.xml` at 1.8. Sample apps, channels, scenes, leagues and keys stand in for what
the TV supplies. Update it by hand when the settings change, or treat it as the spec the code is rebuilt from.
