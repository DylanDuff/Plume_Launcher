# Settings prototype

`settings.html` is a click-through mockup of Plume's settings panel (light theme, no glass) for discussing
changes before rebuilding the real settings. Open it in a browser, or run `python3 prototype/serve.py` for
http://localhost:8765/ with live reload. No build; fonts load from Google Fonts.

- Arrows move, Enter is OK, Esc is Back. Clicks work too. The address keeps your place (open pages and the
  focused row), so a reload or a shared link lands on the same row.
- **Components** (top right, or `settings.html#components`) shows every part the panel is built from, at rest
  and focused.
- Decisions and open points from our discussions live in [NOTES.md](NOTES.md).

It is a hand-kept copy of `MainActivity.renderSettings()` and the strings at 1.8, with sample apps, channels
and scenes standing in for what the TV supplies. Settings reset on reload.
