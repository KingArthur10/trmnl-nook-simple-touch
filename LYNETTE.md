# Lynette mode

This fork adds a second mode to the TRMNL Nook app: **Lynette**, a client for the
Lynette Home Assistant app, which renders household dashboards (weather,
calendars, to-dos, house stats, notes) on the server and hands them to the Nook. The TRMNL mode is unchanged;
the launcher shows both apps ("TRMNL" and "Lynette").

## What it does

- **Check-ins on a schedule** the server sets (e.g. hourly, none during sleep hours): an `RTC_WAKEUP` alarm
  turns the screen on, Wi-Fi on, fetches one bundle (all screens, their tap zones, the schedule) and only the
  images whose sha256 changed, shows the home screen, writes it as the NOOK screensaver (and points the
  NOOK's screensaver setting at it, unless turned off in settings), turns Wi-Fi off,
  re-arms the alarms and sleeps (upstream's `SCREEN_OFF_TIMEOUT` trick, see `AGENTS.md`).
- **Night screen:** at the start of sleep hours it wakes once more, without Wi-Fi, to show the night screen.
- **Buttons:** n wakes it and shows the home screen; the page keys step through the cached screens (no Wi-Fi; the pair on the right, or at the bottom in portrait, goes forward);
  tap zones drawn by the server (e.g. a refresh button) act on touch. After the idle timeout it returns to the
  home screen and sleeps. Hold a finger on the screen for 3 s for settings.
- **Telemetry** in the bundle request's headers (battery %, mV, mA, temperature, charging, RSSI, wake reason,
  Wi-Fi connect time, uptime) so the server can estimate battery life.
- **Offline:** keeps its schedule from the last bundle; retries once after 10 minutes, then waits for the next
  slot, and shows "Not updated since …" once the data is old.
- **Home screen option:** an activity-alias (off by default) makes Lynette the HOME app, so the n button comes
  back to it.

Images arrive already rotated to the panel's native 600×800 and tap zones in native coordinates, so the client
never rotates anything.

## Setting it up

Open **Lynette** from the launcher, enter the server (`http://<host>:8099`) and the device token from the
Lynette panel, and save. Or push a file and import it, which keeps the token off the command line:

```sh
printf 'server=http://<host>:8099\ntoken=<token>\nhome=1\n' > lynette.txt   # from a pipe, ideally
adb push lynette.txt /media/lynette.txt && rm lynette.txt
adb shell am start -n com.bpmct.trmnl_nook_simple_touch/.lynette.LynetteSettingsActivity --ez import true
```

The app reads the file, deletes it, saves, and runs the first check-in.

## Code

`src/com/bpmct/trmnl_nook_simple_touch/lynette/`: `LynetteActivity` (display, input, check-in, sleep),
`LynetteAlarmReceiver` (alarms, boot, app update), `Plan` (bundle model and schedule), `Net`, `DeviceInfo`,
`LynettePrefs`, `LynetteSettingsActivity`. API 7, Java 5 style, like the rest of the app.
