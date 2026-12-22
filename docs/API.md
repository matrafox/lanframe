# Network control API

Enable it in **Settings -> Remote control (network)**. The settings screen shows the full address
and the access key (tap to copy).

Every request needs the key, either as `?key=KEY` or as the `X-Api-Key` header. Only `GET` is
accepted. Nothing can be deleted or changed through the API.

| Path | Action |
|---|---|
| `/next`, `/prev` | next / previous photo |
| `/pause`, `/resume`, `/toggle` | pause / resume the slideshow |
| `/screen/off` | screen dark (like night mode) |
| `/screen/on` | screen on (also wakes the tablet and starts LanFrame if it was closed) |
| `/status` | JSON: battery, charging, temperatures, paused, screen state, current photo, version, IP |
| `/` | browser remote page (buttons + live status) |

```sh
curl "http://192.168.1.50:8080/next?key=KEY"
curl -H "X-Api-Key: KEY" http://192.168.1.50:8080/status
```

Example `/status`:
```json
{"ok":true,"paused":false,"screen":"on","night_schedule":false,"too_hot":false,"remote_dark":false,
 "interval_sec":15,"photo":"3f2a...._1280.img","name":"Living room","version":"1.0.0",
 "ip":"192.168.1.50","battery":78,"charging":true,"battery_temp":31.5,"cpu_temp":44}
```

## Discovery
The frame announces itself as `LanFrame - <name>` (`_http._tcp`) via mDNS / DNS-SD:
- Linux: `avahi-browse -rt _http._tcp`
- macOS / Windows with Bonjour: `dns-sd -B _http._tcp`

## Home Assistant example
```yaml
rest_command:
  frame_screen_off:
    url: "http://192.168.1.50:8080/screen/off?key=KEY"
  frame_screen_on:
    url: "http://192.168.1.50:8080/screen/on?key=KEY"
```
