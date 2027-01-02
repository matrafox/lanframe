# LanFrame

**Turn an old Android tablet into an ad-free digital photo frame.**

LanFrame shows the photos you already have at home - on your PC, NAS or Immich server - on any
Android tablet from **Android 4.4 (KitKat)** up. No ads, no account, no cloud: photos are read
straight from your local network and cached on the tablet, so the slideshow keeps running even
when the PC is off.

> Status: 1.0 - used daily on an Android 4.4 tablet. Immich support is new; feedback welcome.

## Features

**Photo sources**
- Windows shares and NAS over SMB 2/3 - several named connections, with a share/folder browser
- Immich - own and shared albums (uses Immich's ~1440 px previews, date and place come from Immich)
- Folders on the tablet (internal storage or SD card)
- The same photo in several places (e.g. NAS and Immich) is shown only once

**Slideshow**
- True shuffle: every photo once per cycle; the end of one cycle is kept away from the start of the next,
  and photos taken on the same day are spread apart
- Order: random, by name or by date; resumes where it left off after a restart
- Fit or fill, orientation auto (sensor, ignores rotation lock) / landscape / portrait
- Two portrait photos side by side on a landscape screen (optional)
- Swipe for next / previous, tap to pause (with an on-screen pause / play icon)
- Blurred background instead of black bars (optional)
- "On this day": photos from the same date in other years come up more often (optional)
- Hide a photo you do not want on the frame (long press) and bring it back from a list of thumbnails;
  the files themselves are never touched
- Photo date (EXIF or file name) and place (GPS -> town name), position and size configurable

**Clock and weather**
- Clock and date, current weather, today's min/max and tomorrow's forecast (Open-Meteo, no API key)
- Weather temperatures in Celsius (default) or Fahrenheit, selectable in Weather settings
- Location from GPS / network or a city name; position and size configurable

**Runs unattended**
- Starts with the tablet, e.g. after a power cut (optional; Android 10 and newer may block it)
- Background download of new photos (Wi-Fi only / always / off), cache on internal storage or SD card,
  size limit, cached resolution matched to the screen
- Keeps showing cached photos when a source is offline and picks it up again when it is back
- Night schedule: screen off at night, on in the morning; power button or tap wakes it for 15/30/60 min
- Brightness follows the room light (light sensor, optional)
- Overheat protection: screen off when the battery or CPU gets too hot
- Battery care: switches a smart plug (Shelly, Tasmota, OpenBeken... any HTTP GET) to keep the battery
  between two thresholds (default 40 % - 80 %)

**Network control (optional)**
- Small HTTP server with an access key: next, previous, pause, resume, screen off/on, status (JSON)
- Browser remote page, auto-discovery via mDNS / DNS-SD - see [docs/API.md](docs/API.md)
- Works with Home Assistant, scripts or monitoring tools

**Languages:** English and Romanian (automatic or chosen in settings).

## Requirements
- Android 4.4 or newer (tested on 4.4; targets Android 9 APIs and installs on current versions)
- Photos on an SMB share, an Immich server or the tablet itself

## Install
1. Download the latest `lanframe-x.y.z.apk` from [Releases](../../releases).
2. On the tablet allow installing from unknown sources and open the APK
   (or `adb install lanframe-x.y.z.apk`).
3. Start LanFrame and **long-press the screen** to open the settings
   (once photos are shown: long-press, then Settings).

## Setup
- **Windows / NAS share:** Settings -> Photo sources -> Connections -> Add. Enter the PC name or IP,
  user and password, then tick the folders to show.
- **Immich:** in Immich open Account Settings -> API Keys -> New API Key. In LanFrame add the server
  (`http://IP:2283`) and the key, then pick the albums.
  The key needs the permissions `album.read`, `asset.read` and `asset.view`.
  HTTPS works too; for a self-signed certificate LanFrame shows its SHA-256 fingerprint to confirm.
  Compare it with the one on the server: `openssl x509 -in cert.pem -noout -fingerprint -sha256`.
- **Local folders:** Settings -> Photo sources -> Local folders.
- Tip: give the tablet a fixed IP (DHCP reservation in your router) if you use the network control.

## Privacy
LanFrame has no analytics and no account. It connects only to:
- your own sources (SMB shares, Immich servers)
- Open-Meteo for the weather (only if the weather is shown)
- Android's geocoder or OpenStreetMap Nominatim to turn photo GPS coordinates into town names (only if
  "photo place" is on; each place is looked up once and cached)

## Building
See [docs/BUILD.md](docs/BUILD.md). Plain Java, no Kotlin, no AndroidX UI - so it still runs on KitKat.

## License
LanFrame is free software under the [GNU General Public License v3.0](LICENSE).

Third-party components: [jcifs-ng](https://github.com/AgNO3/jcifs-ng) (LGPL-2.1),
[Conscrypt](https://github.com/google/conscrypt) (Apache-2.0), AndroidX MultiDex (Apache-2.0) and the
root certificates of Mozilla's CA program via [certifi](https://github.com/certifi/python-certifi) (MPL-2.0).
