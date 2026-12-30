# User guide: phone and watch

The app controls the **RPIcore** home server on a Raspberry Pi. The watch app works on its own or
through the phone. The server is documented in the
[rpicore-server](https://github.com/Pajsti/rpicore-server/tree/main/docs) repository.

The interface is available in Czech and English; the default follows the system language. To change it,
use **Jazyk / Language** under **Více › Nastavení › Vzhled a média** (More › Settings › Appearance and
media) on the phone, or in **Nastavení** (Settings) on the watch. Widgets, watch tiles and complications use the
same language. This guide shows the Czech labels in **bold**, with a translation where it helps.

## First start (phone)

1. Enter the server address, e.g. `http://192.168.1.50:8888`, and the dashboard password.
2. In **Více › Servery a připojení** (More › Servers and connections) you can add more addresses,
   for example Tailscale or a tunnel. The app uses whichever one answers: the local network at home,
   Tailscale when you're away.
3. Allow notifications when the app asks.

## Phone

The menu is at the bottom. When you turn the phone sideways, it moves to the left so that the content gets more room.

### Přehled (Overview)
Server state (CPU, temperature, memory, SD card), room climate, the feeder with a **Nakrmit teď**
(feed now) button, the last camera picture and what's playing. With Spotify Connect the song's
cover comes from Spotify.

Instead of values the **Klima** (climate) card can show **Grafy** (graphs) of **6 h**, **24 h** or
**Jiné** (other), which is any part of the stored history. Tap or drag on a chart to see the values
at that moment. With **Jiné** the upper slider moves the visible part in time and the lower one
changes its length, from 3 hours to the whole history. It needs a server that stores the history
(30 December 2026 or newer).

### Krmítko (Feeder)
Feed now (with confirmation), the feeding plan (the same every day, or a cycle of days), the relay
pulse timing and the feeding history.

### Kamera (Camera)
- **Živý obraz** (live view); **Doma / Pryč** (home / away) mode, where *Doma* means privacy and the
  camera sends no picture; snapshot, save clip, recording.
  - Double-tap or pinch to zoom up to 8×, then drag to move around.
  - Tap the picture or **Celá obrazovka** (full screen) to show it sideways over the whole display. Back closes it.
  - **Čas v obraze** (time in the picture) switches the date and time at the bottom left of the live picture on or off,
    for everybody who watches. Only an Admin sees the button.
- **Mluvit** (talk, the intercom): hold the button and talk, or tap it and talk until the next tap. Your voice plays from
  a speaker connected to the Pi; the camera itself has none. The app asks for the microphone at the first press and never
  turns it on outside the camera screen. Listening is muted meanwhile. Needs a server from the end of December 2026 or newer.
- **Zvuk → Reproduktor pro interkom** (intercom speaker, under the microphone sensitivity): where the voice plays. It is
  independent of the music output in *Média*. **Vyzkoušet** (test) plays a short sound.
- **On mobile data** a short setting appears right under the picture; both switches start turned on:
  - **Šetřit data** (save data): picture and recordings in slightly lower quality, about a quarter of the data
    (needs a server from December 2026 or newer).
  - **Přednačítat záznamy** (preload recordings): downloads the 2 previous and 2 next recordings ahead, always after
    the one you play.
- **Detekce pohybu → Oblasti detekce** (detection zones): draw around places to watch (*Hlídat*) or ignore
  (*Nehlídat*) in the camera picture.
- **Obraz** (picture): focus, exposure, brightness, contrast and mains frequency (50 Hz in Europe). **Datum a čas v
  záznamech** (date and time in recordings) adds a label at the bottom left of the picture in snapshots, clips and
  recordings. Only an Admin changes it.
- **Timeline of recordings**: pick a day. The timeline shows stretches with motion, and snapshots.
  - Pinch to zoom (from the whole day down to 2 minutes), drag to move, or use **+**, **−** and
    **celý den** (whole day).
  - Tap a stretch to play the clip inside the app; it plays while it's still downloading. Zoom and full
    screen work like in the live picture, for snapshots too. In full screen the next recordings follow as well.
  - When it ends, the next recording of that day starts. Go to an older one twice in a row and older ones will
    follow; two newer ones switch it back. The coloured arrow under the video shows the direction.
  - **Ukázat pohyb** (show motion) under the video marks the places that move in the picture, and the moments
    on the slider. It searches while the clip downloads and starts where you are watching. Only the app draws it, the
    file stays as it is. It uses the current zones and sensitivity.
  - **Stáhnout** (download) saves the recording to the phone's gallery (folder RPIcore), **Sdílet** (share) sends it to
    another app. The phone converts it to an ordinary MP4 with sound, because other apps can't play the camera's format.
    For a video it asks for the quality first: **Původní** (original), **Střední** (medium, about half the file) or
    **Malá** (small, a smaller picture that suits messages). It works for snapshots too, those are saved right away.
  - Once the clip you play is downloaded, the 2 previous and 2 next follow in the background, so switching is instant.
  - Downloaded clips are only temporary: they are deleted about 15 minutes after you leave the app and never take
    more than 150 MB.
- **Log pohybu** (motion log) shows the last 5 events; **Zobrazit více** (show more) loads more.

### Média (Media)
- Player with cover, controls and volume. Volume also works with the phone's hardware buttons, from
  the notification and from the lock screen.
- Queue, internet radio and library. Adding to the queue doesn't start playing, ▶ does. You can upload your own cover for a song from the library.
- **Nastavení přehrávání** (playback settings): sound output (USB DAC, Bluetooth speaker), Spotify
  Connect, and the **Program pro Spotify Connect** card. There you choose librespot, the unofficial
  Mix build, or Spotify Soloist, save the Soloist API key, and download or update Soloist.
- While Spotify Connect plays, control playback from the Spotify app.

### Více (More)
- **Domácnost / Síť / Nástroje** (home / network / tools): automation and physical buttons,
  Pi-hole, storage, tunnel, Tailscale, logs, terminal.
- **Domácnost → Automatizace** (home → automation): a rule can have several conditions and several actions. Start
  typing what you want (such as `motion` or `clip`) and pick from the list under the field, or open the whole list with
  the arrow. Tap a rule to edit it.
- **Server**:
  - Restart or stop RPIcore, restart or power off the Pi. Each action asks first.
  - **Ventilátor (rpifan)**: the fan.
  - **Tailscale (mytail)**: Funnel, LAN access, exit node. The app asks before a risky change.
  - **USB / DAC**: the state of the USB sound card. **Opravit** (repair) reloads it without
    restarting the Pi. If the DAC isn't on USB at all, unplug the connector and push it firmly back
    in; only then restart the Pi.
- **Správa → Přístup** (admin → access): what each device may do. Only an Admin sets it, and it applies in the app, on the
  watch and in the dashboard alike.
  - The role **Čtení** (read) only looks, **Editor** also changes settings, but starts, turns off and records nothing,
    **Admin** may do everything. **Výchozí** (default) is for devices nobody has given a role yet, **Vlastní** (custom)
    are permissions for a single device.
  - You can change what a role may do: for all modules at once or for each one (**Vidět** see, **Nastavení** settings,
    **Ovládat** control). So read can, for example, change the settings of the camera only. **Obnovit výchozí** puts the
    original permissions back.
  - What a device may not do is greyed out with a **Jen čtení** (read only) badge, and modules it may not even see are
    missing from the menu.
- **WLED**: the LED strip's web controls inside the app, plus a quick bulb switch in the top bar.

### Notifications
The server sends events instantly: feeding, motion with a picture, modules and load. Tapping a
motion notification opens the recording on the timeline.

- **Tiché hodiny** (quiet hours), **Jen důležité** (important only) and **Ztlumené moduly** (muted
  modules) limit what arrives and when.
- Instant delivery needs the permanent notification *RPIcore hlídá události* (RPIcore is watching
  for events); otherwise Android stops the background service. Two options:
  - Keep **Okamžitá upozornění (trvalé oznámení)** (instant alerts, permanent notification) on and
    just hide the notification: the **Skrýt** (hide) button opens the system setting for that
    channel. The service keeps running and alerts stay instant. This is the recommended option.
  - Turn the option off. The permanent notification disappears, but events arrive only about every
    15 minutes and without live feeding and recording progress.

### Music controls on the phone
The app shows a player in the notification shade and in Live notifications. While Spotify Connect
plays, the player hides so it doesn't get in the way of Spotify's own controls. The option
**Zobrazovat i při Spotify Connect** (show during Spotify Connect too) brings it back.

### Widgets
You can add overview, climate, feeder, media and LED strip widgets to the home screen.

## Watch (Wear OS)

Tested on a Galaxy Watch 6 Classic; needs Wear OS 4 or newer.

- **Connection**: directly over the watch's Wi-Fi or LTE (local address or Tailscale), otherwise
  through the phone. On first start the watch copies the addresses, WLED and password from the
  phone; you can repeat that in Settings.
- **Přehled** (overview), **Krmítko** (feeder, with confirmation), **Klima** (climate), **WLED**.
- **Kamera**: preview, home/away mode, snapshot, clip, recording and recordings. A clip is deleted an
  hour after you close it; the watch keeps at most 60 MB.
- **Média**: cover (from Spotify with Spotify Connect), controls, volume with the rotating bezel,
  library and radio.
- **Systém**:
  - Fan, **USB / DAC**.
  - Restart or stop the service, restart or power off the Pi. Each action asks first.
- **Síť** (network): Tailscale switches, Wake-on-LAN for saved devices, and pausing Pi-hole (when
  the network module runs).
- **Log pohybu**: the last 5 events and **Zobrazit více**.
- **Tiles** (climate, feeding, now playing) and **complications** (temperature, next feeding).

Through the phone, the watch can't reach the terminal, passwords, access lists or file deletion. On
the server it uses only a fixed set of commands.

## Installing and updating

See the [README](../README.md#install). On Samsung phones with a Secure Folder install with
`--user 0`, so the app doesn't end up in the Secure Folder. The watch is paired for installing in
**Developer options › Wireless debugging › Pair new device**.

## Troubleshooting

| Problem | What to do |
|---|---|
| The app says the server isn't responding | Check the addresses in **Více › Servery a připojení**. Away from home, Tailscale must be running on the phone. |
| Notifications arrive late | Turn on **Okamžitá upozornění (trvalé oznámení)**. |
| The volume in the app doesn't match | Move the slider; after a restart the server restores the DAC volume within a minute by itself. |
| No sound | **Více › Server › USB / DAC**. |
| The watch doesn't connect | The watch must be on the same Wi-Fi, or paired with a phone where the app is signed in. |
