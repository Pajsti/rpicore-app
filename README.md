# RPIcore for Android and Wear OS

Native Android phone app and Wear OS watch app for **[RPIcore](https://github.com/Pajsti/rpicore-server)**,
a home server for the Raspberry Pi (fish feeder, camera with motion clips, music and Spotify Connect,
climate sensor, Pi-hole, Samba, Tailscale, GPIO automation).

> The phone and watch apps are available in **Czech and English**: choose in the app's settings under
> **Jazyk / Language** (the default follows the system language). Widgets, watch tiles and
> complications use the same language. The guides explain every screen:
> [docs/user-guide.en.md](docs/user-guide.en.md) (English), [docs/user-guide.md](docs/user-guide.md) (česky).

<p align="center">
<img src="docs/images/en/overview.webp" width="19%" alt="Overview">
<img src="docs/images/en/clip.webp" width="19%" alt="A clip with motion marked">
<img src="docs/images/en/climate.webp" width="19%" alt="Climate graphs">
<img src="docs/images/en/media.webp" width="19%" alt="Media">
<img src="docs/images/en/rule.webp" width="19%" alt="A rule">
</p>

## What it does

**Phone**
- Overview: CPU, temperature, memory, SD card, room climate, feeder, last camera picture and what is
  playing (with the Spotify cover when Spotify Connect plays).
- Feeder: feed now (with confirmation), feeding plan, relay timing, history.
- Camera: live view, home/away mode, snapshots and clips, picture controls, and a **timeline of
  recordings** you can zoom from a whole day down to two minutes; clips play inside the app, can show
  where motion was detected, and can be saved to the gallery or shared as an ordinary MP4.
- Intercom: talk through the phone to a speaker by the camera.
- Media: player, volume (also with the phone's volume keys, the notification and the lock screen),
  queue, internet radio, library, sound output (USB DAC, Bluetooth), Spotify Connect engine.
- More: automation and physical buttons, Pi-hole, storage, tunnel, Tailscale, logs, terminal,
  server power, fan, USB DAC repair, WLED LED strip.
- **Instant notifications** pushed by the server (feeding, motion with a picture, module problems,
  high load), with quiet hours and per-module muting.
- Home-screen widgets: overview, climate, feeder, media, LED strip.

**Watch** (works on its own over Wi-Fi/LTE, or through the phone over Bluetooth)
- Overview, feeder, climate, camera, media (volume with the rotating bezel), WLED, system, network
  (Tailscale switches, Wake-on-LAN, Pi-hole pause) and the motion log.
- Tiles (climate, feeding, now playing) and complications (temperature, next feeding).

## Requirements

| | Minimum |
|---|---|
| Server | a Raspberry Pi running [RPIcore](https://github.com/Pajsti/rpicore-server) |
| Phone | Android 14 (API 34) or newer |
| Watch | Wear OS 4 (API 33) or newer; tested on a Galaxy Watch 6 Classic |
| Building | JDK 17 or newer and the Android SDK (Android Studio installs both) |

## Install

### Option A: prebuilt APKs

Download `rpicore-phone.apk` and `rpicore-watch.apk` from the
[Releases](https://github.com/Pajsti/rpicore-app/releases) page.

- **Phone**: open the APK on the phone and allow installing from that source, or run
  `adb install -r rpicore-phone.apk`.
- **Watch**: see [Installing on the watch](#installing-on-the-watch).

The phone app and the watch app must be signed with the **same key** to talk to each other. Install
both from the same release, or build both yourself; never mix the two.

### Option B: build it yourself

```bash
git clone https://github.com/Pajsti/rpicore-app.git
cd rpicore-app
./gradlew :app:assembleRelease :wear:assembleRelease      # on Windows: gradlew.bat …
```

The APKs end up in `app/build/outputs/apk/release/app-release.apk` and
`wear/build/outputs/apk/release/wear-release.apk`. Both are signed with your local Android debug key
(created automatically on the first build), so the pair always matches. Install the phone app with
`adb install -r app/build/outputs/apk/release/app-release.apk`.

> On Samsung phones with a Secure Folder, add `--user 0` to `adb install`, so the app goes into the
> normal profile.

### Installing on the watch

1. Enable developer options on the watch: tap the build number seven times (on a Galaxy Watch:
   **Settings › About watch › Software information › Software version**; on other watches usually
   **Settings › System › About › Build number**).
2. In **Settings › Developer options** turn on **ADB debugging** and **Wireless debugging**.
3. In *Wireless debugging* tap **Pair new device** and note the pairing port and code. Then, on a
   computer on the same Wi-Fi:
   ```bash
   adb pair <watch-ip>:<pairing-port> <code>
   adb connect <watch-ip>:<port shown on the Wireless debugging screen>
   adb -s <watch-ip>:<port> install -r rpicore-watch.apk
   ```

## First setup

1. Install and start RPIcore on the Pi; see the server's
   [getting started guide](https://github.com/Pajsti/rpicore-server/blob/main/docs/getting-started.md).
2. Open the app and enter the server address, e.g. `http://192.168.1.50:8888`, and the dashboard
   password (default `rpicore`).
3. Allow notifications when the app asks.
4. Optional: in **More › Settings › Servers and connection** add a Tailscale
   address such as `http://raspberrypi:8888` or `http://100.x.y.z:8888`. The app uses whichever
   address answers: the local one at home, Tailscale when you're away.
5. Optional: if you have a WLED LED strip, enter its address on the same screen under **Other services**.
   It is saved on the server, so the start page and your other phones get it too. If the server already
   has one, there is nothing to do.
6. Open the watch app. On first start it copies the addresses and the password from the phone.

## Security notes

- Plain `http://` is allowed only to private addresses: LAN ranges, Tailscale (`100.64.0.0/10`,
  `*.ts.net`, single-word MagicDNS names), `.local`, `.lan`, `.home.arpa`. Anything on the public
  internet must use `https://`.
- The password and session cookies are stored encrypted with a key in the Android Keystore.
- When the watch goes through the phone, it can't use the terminal, change passwords or access
  lists, or delete files; it only sends a fixed set of commands.
- Don't expose RPIcore's port 8888 to the internet. Use Tailscale or a Cloudflare tunnel.

## Troubleshooting

| Problem | What to do |
|---|---|
| "The server isn't responding" | Check the address and port. At home the phone must be on the same network; away from home Tailscale must be running on the phone. |
| Login fails | Use the dashboard password. If you changed it in the dashboard (*System › Security*), use the new one. |
| Notifications arrive late | Turn on **Instant alerts (permanent notification)** in the app's notification settings. |
| The watch can't reach the server | Install both apps from the same release or the same build (same signature), sign in on the phone, and keep the watch paired with it. |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | A copy with a different signature is already installed. Uninstall it first. |
| No sound, or the volume looks wrong | Open **More › System › USB / DAC**; see also the server's [audio guide](https://github.com/Pajsti/rpicore-server/blob/main/docs/audio-spotify.md). |

## Development

```bash
./gradlew testDebugUnitTest      # JVM unit tests (logic, models, MKV parser, HTTP client)
./gradlew lintDebug
./gradlew assembleDebug
python3 tools/fake_rpicore.py --port 18888      # fake server: test destructive actions safely
```

Modules: `:core` (network and models, shared by both apps), `:app` (phone), `:wear` (watch).
Toolchain: AGP 9.5, Kotlin 2.4, compileSdk 37, targetSdk 36. More notes (in Czech) are in
[docs/development.md](docs/development.md).

To point a phone connected by USB at the fake server, run `adb reverse tcp:18888 tcp:18888`, then
use `http://127.0.0.1:18888` with the password `rpicore` in the app.

## License

[MIT](LICENSE). Spotify Soloist and other third-party programs the installer downloads keep their own licenses.
