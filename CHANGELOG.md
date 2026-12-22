# Changelog

## 1.0.0 - 2026-12-21
First public release.

### Photo sources
- SMB 2/3 shares (Windows, NAS): several named connections, share and folder browser, subfolders optional
- Immich: several servers, own and shared albums, ~1440 px previews, date and place from Immich
- Local folders on internal storage or SD card
- Duplicates across sources (same file name and size) are shown once

### Slideshow
- Shuffle in cycles (each photo once per cycle, last quarter of a cycle kept away from the start of the next),
  or order by name / date; position survives restarts and updates
- Interval 5 s - 5 min, crossfade, fit or fill, orientation auto / landscape / portrait / system
- Swipe next / previous (history), tap to pause / resume with an on-screen icon
- Two portrait photos side by side on landscape screens (looks up to 8 photos ahead for a partner)
- Photo date (EXIF, file name or Immich) and place (GPS reverse geocoding, cached per place),
  position auto / top / bottom, 8 sizes

### Clock and weather
- Clock, date (in the app language), current weather, today min/max, tomorrow (Open-Meteo)
- Location from GPS / network or city name, town name, widget position and size

### Unattended use
- Background pre-download (Wi-Fi only / always / off), cache location internal / storage / SD card,
  cache size limit or automatic, cache resolution automatic / 1.5x / Full HD / 2K
- Offline mode per source: keeps showing cached photos and resumes when the source is back
- Night schedule with manual wake (power button or tap) for 15 / 30 / 60 minutes
- Brightness from the light sensor (optional)
- Overheat protection (battery and CPU thresholds, 5 degree hysteresis)
- Smart plug charge control with configurable thresholds (default 40 % / 80 %) and a test button

### Network control
- HTTP server with access key: `/next`, `/prev`, `/pause`, `/resume`, `/toggle`, `/screen/off`,
  `/screen/on`, `/status`; browser remote page; mDNS / DNS-SD announcement

### Other
- English and Romanian, selectable in settings
- Runs on Android 4.4 (KitKat) and newer
