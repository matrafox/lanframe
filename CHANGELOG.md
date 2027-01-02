# Changelog

## 1.1.0 - 2027-01-02
### Added
- Hide a photo: long-press it on the frame (for two portrait photos, choose the left or the right one),
  with Undo for a few seconds. Settings -> Hidden photos shows them as thumbnails; tap one to see it
  large and show it again, tick several, or show all again. The original files are never touched.
- Blurred background (optional): a blurred copy of the photo instead of black bars.
- On this day (optional): photos taken on today's date in other years come up more often, with the
  number of years.
- Weather in Fahrenheit (optional), contributed by @wsurritte (#1). Celsius is now shown as "2°C".
- Text and icon size in settings (100 % - 200 %, default 125 %).
- Start with the tablet (optional): opens the frame after a restart. During the night schedule the
  screen stays off. Android 10 and newer may block this.

### Changed
- Shuffle keeps photos taken on the same day away from each other, so similar photos no longer come up
  within minutes. Each photo still appears once per cycle.
- A long press now opens a small menu: hide the photo or open the settings.

## 1.0.1 - 2026-12-22
Not released separately; included in 1.1.0.

### Added
- Immich over HTTPS with a self-signed certificate: the certificate's SHA-256 fingerprint is shown and,
  once confirmed, only that certificate is accepted for that server. A changed certificate is refused
  and has to be confirmed again.

### Fixed
- HTTPS on old Android versions (below 10): LanFrame now brings its own TLS library (Conscrypt 2.5.3,
  TLS 1.3 and modern ciphers) and up-to-date root certificates, so servers with Let's Encrypt
  certificates or a strict TLS configuration should work.
- Immich v3: choosing albums no longer depends on the removed `shared` parameter.
- Swiping back to two portrait photos shown side by side brings back both, not only the first one.
- Weather and place names no longer fall back to unencrypted HTTP when HTTPS fails.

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
