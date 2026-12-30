# User guide: phone and watch

*Česky: [user-guide.md](user-guide.md)*

The app controls the **RPIcore** home server on a Raspberry Pi. The watch app works on its own or
through the phone. The server and its web dashboard are described in the
[rpicore-server](https://github.com/Pajsti/rpicore-server/tree/main/docs) repository.

The pictures show a sample server with made-up data.

**Contents:** [First start](#first-start) · [Overview](#overview) · [Feeder](#feeder) · [Camera](#camera) ·
[Recordings](#recordings) · [Media](#media) · [More](#more) · [Automation](#automation) · [Access](#access) ·
[WLED and Pi-hole](#wled-and-pi-hole) · [Notifications](#notifications) · [Widgets](#widgets) ·
[Watch](#watch-wear-os) · [Troubleshooting](#troubleshooting)

## First start

1. Enter the server address, e.g. `http://192.168.1.50:8888`, and the dashboard password.
2. In **More › Settings › Servers and connection** you can add a second address for when you're away,
   for example Tailscale. The app uses whichever one answers: the local network at home, Tailscale
   elsewhere. The label in the top bar shows which one it is and how fast it answers.
3. Allow notifications when the app asks.

The interface is in English and Czech and follows the system language. To change it, use
**More › Settings › Appearance and media › Jazyk / Language**; on the watch it's in its settings. Widgets,
watch tiles and complications use the same language.

The menu is at the bottom. When you turn the phone sideways, it moves to the left so that the content
gets more room. What this device may not do is greyed out, see [Access](#access).

## Overview

<table><tr>
<td align="center"><img src="images/en/overview.webp" width="240" alt="Overview with the state of the server"><br><sub>The state of the server and the room</sub></td>
<td align="center"><img src="images/en/climate.webp" width="240" alt="Climate graphs with a value card"><br><sub>Graphs: tap or drag to read the values</sub></td>
</tr></table>

State of the Pi (processor, temperature, memory, SD card), room climate, the feeder with **Feed now**,
the last camera picture and what's playing. With Spotify Connect the cover comes from Spotify.

The **Climate** card has two views:

- **Values**: the current temperature, humidity and pressure, how fast they change and the range over the last day.
- **Graphs** of **6 h**, **24 h** or **Other**, which is any part of the stored history. Tap or drag on
  a chart to see all three values at that moment. With **Other** the upper slider moves the visible
  part in time and the lower one changes its length, from 3 hours to the whole history. Long ranges
  show averages. It needs a server from 30 December 2026 or newer.

## Feeder

<table><tr>
<td align="center"><img src="images/en/feeder.webp" width="240" alt="Feeder with the next feeding and the plan"><br><sub>Next feeding and the plan</sub></td>
</tr></table>

- **Feed now** asks first and then shows the progress.
- **Feeding plan**: **The same every day**, or a **Cycle of days** where each day has its own times. After the
  last day the cycle starts again.
- The length of a feeding and the timing of the relay pulses.
- The history of feedings, including the missed ones. A feeding missed because the Pi was off isn't
  made up later; you only get a notification.

## Camera

<table><tr>
<td align="center"><img src="images/en/camera.webp" width="240" alt="Live view of the camera"><br><sub>Live view and the controls under it</sub></td>
<td align="center"><img src="images/en/timeline.webp" width="240" alt="Timeline of recordings"><br><sub>Recordings of one day</sub></td>
<td align="center"><img src="images/en/clip.webp" width="240" alt="Clip with motion marked"><br><sub>A clip with the moving place marked</sub></td>
</tr></table>

### Live view

- **Home / Away**: *Home* means privacy, the camera sends no picture and watches for nothing.
- Double-tap or pinch to zoom up to 8×, then drag to move around. Tap the picture or **Full screen** to
  show it sideways over the whole display. Back closes it.
- **Snapshot** takes a picture. **Save clip** saves the last few seconds and the next few. **Record**
  records until you stop it.
- **Listen** plays the camera's microphone.
- **Talk** (the intercom): hold the button and talk, or tap it and talk until the next tap. Your voice plays
  from a speaker connected to the Pi; the camera itself has none. The app asks for the microphone at the
  first press and never turns it on outside the camera screen. Listening is muted meanwhile.
- **Time in the picture** switches the date and time at the bottom left of the live picture on or off, for
  everybody who watches. Only an Admin sees the button.
- On mobile data a short setting appears under the picture; both switches start turned on:
  - **Save data**: picture and recordings in slightly lower quality, about a quarter of the data.
  - **Preload recordings**: downloads the 2 previous and 2 next recordings ahead, always after the one
    you play.

### Recordings

Pick a day at the top. On the timeline, blue stretches are recordings and yellow dots are snapshots.

- Pinch to zoom from the whole day down to 2 minutes and drag to move, or use the buttons above the timeline.
- Tap a stretch or a row in the list to play the clip; it plays while it's still downloading. Zoom and
  full screen work like in the live view, for snapshots too.
- When it ends, the next recording of that day starts. Go to an older one twice in a row and older ones
  will follow; two newer ones switch it back. The coloured arrow under the video shows the direction.
- **Show motion** marks the places that move, and the moments on the slider. It searches while the
  clip downloads and starts where you are watching. Only the app draws it, the file stays as it is. It uses
  the current zones and sensitivity.
- **Download** saves the recording to the phone's gallery (folder RPIcore), **Share** sends it to another
  app. The phone converts it to an ordinary MP4 with sound, because other apps can't play the camera's
  format. Snapshots are saved right away; for a video the app asks for the quality first:

<table><tr>
<td align="center"><img src="images/en/quality.webp" width="240" alt="Choice of quality"><br><sub>The quality choice before downloading or sharing</sub></td>
</tr></table>

| Quality | Picture | File |
|---|---|---|
| **Original** | as recorded | the biggest |
| **Medium** | the same size | about half |
| **Small** | smaller | the smallest, suits messages |

Clips the app downloads for playing are only temporary: they are deleted about 15 minutes after you leave
the app and never take more than 150 MB.

### Camera settings

- **Motion detection**: sensitivity, the delay between alerts and how many seconds before and after the motion a clip has.
- **Detection zones › Edit**: draw around places to **Watch** or **Ignore**. A curtain or a tree behind the window
  then triggers nothing.
- **Sound**: microphone sensitivity and, under it, the **Intercom speaker**. It is independent of the music
  output in *Media*. **Test** plays a short sound.
- **Picture**: focus, exposure, brightness, contrast and mains frequency (50 Hz in Europe).
  **Date and time in recordings** adds a label at the bottom left of snapshots, clips and recordings. Only an Admin changes it.
- **Resolution**: 640×480 is recommended. On a Pi Zero 2 W a higher one can freeze the Pi, so try it only
  when you're at home; the camera then returns to 640×480 by itself.

## Media

<table><tr>
<td align="center"><img src="images/en/media.webp" width="240" alt="Media player"><br><sub>The player</sub></td>
</tr></table>

- The player with a cover, controls and volume. Volume also works with the phone's hardware buttons, from
  the notification and from the lock screen.
- **Continue with the library** plays on after the last song of the queue.
- Queue, internet radio and library. Adding to the queue doesn't start playing, ▶ does.
- **Upload your own** saves your own cover for a song from the library.
- **Playback settings**: sound output (USB sound card, Bluetooth speaker), Spotify Connect, and
  **Program for Spotify Connect**, where you choose librespot, the unofficial Mix build or Spotify Soloist,
  save the Soloist API key, and download or update Soloist.
- While Spotify Connect plays, control playback from the Spotify app.

The app also shows a player in the notification shade. While Spotify Connect plays, it hides so it
doesn't get in the way of Spotify's own controls. **Show during Spotify Connect too** in
**More › Settings › Appearance and media** brings it back.

## More

<table><tr>
<td align="center"><img src="images/en/more.webp" width="240" alt="The More menu"><br><sub>All other pages</sub></td>
<td align="center"><img src="images/en/network.webp" width="240" alt="Network page"><br><sub>Network: Pi-hole, WireGuard, hotspot, Wake-on-LAN</sub></td>
<td align="center"><img src="images/en/system.webp" width="240" alt="System page"><br><sub>System: server power and tools</sub></td>
</tr></table>

| Page | What it's for |
|---|---|
| **LED strip** | the WLED controls inside the app |
| **Smart home** | Home Assistant, the Pi's own sensors, MQTT and their rules |
| **Automation** | rules, physical buttons, GPIO pins |
| **Google Cast** | Chromecasts and Google Home speakers |
| **Network** | Pi-hole, WireGuard, Wi-Fi hotspot, Wake-on-LAN |
| **Pi-hole** | the Pi-hole administration inside the app |
| **Storage** | network sharing (Samba) and USB disks |
| **Tunnel** | access from the internet through Cloudflare, ngrok or bore |
| **Tailscale** | the private network and its devices |
| **Monitor** | statistics, slowing down under load, scheduled jobs |
| **Development** | file server, scripts, processes |
| **Logs**, **Terminal** | the live log and commands on the Pi |
| **System** | restart, passwords, fan, sound card, module settings |
| **Access** | what each device may do |
| **Event history** | what the server reported and whether it alerted you |
| **Settings** | addresses, notifications, appearance and language |

Pages of modules this device may not see are missing, and so is Pi-hole when it isn't installed on the Pi and the
LED strip when no address is set.

On the **System** page:

- **Restart RPIcore** or **Stop RPIcore**, restart or power off the Pi. Each action asks first.
- **Fan (rpifan)** and **Tailscale (mytail)** with Funnel, LAN access and exit node. The app asks before a
  risky change.
- **USB / DAC**: the state of the USB sound card. **Repair** reloads it without restarting the Pi. If the card isn't
  on USB at all, unplug the connector and push it firmly back in; only then restart the Pi.
- **Security**: change the password of RPIcore, or separately the one for access from the internet.

## Automation

<table><tr>
<td align="center"><img src="images/en/rule.webp" width="240" alt="Editing a rule"><br><sub>A rule: save a clip when there is motion at night</sub></td>
</tr></table>

A rule says: when something happens, do something.

1. Start from **Presets**, tap an existing rule to edit it, or fill in a new one.
2. Under **When** pick a condition. Start typing what you want, such as `motion` or `night`, and choose from the
   list under the field, or open the whole list with the arrow. The line below the field says in words what it means.
3. **Add condition** adds another one. Then choose whether all of them must be true, or any one is enough.
4. Under **Then** pick an action the same way. Several actions run one after another.
5. **Save rule**. The switch in the list turns a rule off without deleting it.

The same actions can be given to **Physical buttons** connected to the Pi: a single, double and triple press and holding.

## Access

<table><tr>
<td align="center"><img src="images/en/access.webp" width="240" alt="Access page"><br><sub>Roles and what they may do</sub></td>
</tr></table>

**More › Access** says what each device may do. Only an Admin sets it, and it applies in the app, on the watch and in
the dashboard alike.

| Role | What it may do |
|---|---|
| **Viewer** | only look |
| **Editor** | also change settings and read logs, but start, turn off and record nothing |
| **Admin** | everything |
| **Default** | for devices nobody has given a role yet |
| **Custom** | permissions for a single device |

You can change what a role may do, for all modules at once or for each one: **See**, **Settings** and **Control**. A
viewer can then, for example, change the settings of the camera only. **Restore defaults** puts the original
permissions back.

What a device may not do is greyed out with a **Read only** badge.

## WLED and Pi-hole

<table><tr>
<td align="center"><img src="images/en/services.webp" width="240" alt="Other services card"><br><sub>The WLED address, saved on the server</sub></td>
</tr></table>

The address of a [WLED](https://kno.wled.ge/) LED strip is stored on the server, so you enter it once: in
**More › Settings › Servers and connection › Other services**, in the dashboard, or with `rpicore portal wled ADDRESS`.
The app then has the **LED strip** page and a bulb in the top bar that switches the strip.

- **Save on the server** on: the address also applies to the server's start page and the other phones. Only
  an Admin sees the switch.
- Off: the address is only for this phone, e.g. when it reaches the strip in another way. An empty field
  goes back to the address from the server.
- No address on either side hides the page and the bulb.

Pi-hole needs no setting, the app finds it on the server. The two fields are for when it runs elsewhere.

## Notifications

The server sends events instantly: feeding, motion with a picture, problems of modules and high load. Tapping
a motion notification opens the recording.

- **Quiet hours**, **Important only** and **Muted modules** limit what arrives and when.
- Instant delivery needs the permanent notification *RPIcore is watching for events*; otherwise Android stops
  the background service. Two options:
  - Keep **Instant alerts (permanent notification)** on and just hide the notification: **Hide** opens the
    system setting for that channel. Alerts stay instant. This is the recommended option.
  - Turn it off. The permanent notification disappears, but events arrive only about every
    15 minutes and without live feeding and recording progress.

## Widgets

You can add overview, climate, feeder, media and LED strip widgets to the home screen. The widget
picker shows what each one looks like.

## Watch (Wear OS)

Tested on a Galaxy Watch 6 Classic; needs Wear OS 4 or newer.

- **Connection**: directly over the watch's Wi-Fi or LTE (local address or Tailscale), otherwise
  through the phone. On first start the watch copies the addresses, WLED and password from the
  phone; you can repeat that in its settings.
- **Overview**, **Feeder** (with confirmation), **Climate**, **WLED**.
- **Camera**: preview, Home / Away, snapshot, clip, recording and recordings. A clip is deleted an
  hour after you close it; the watch keeps at most 60 MB.
- **Media**: cover, controls, volume with the rotating bezel, library and radio.
- **System**: fan, USB / DAC, restart or stop the service, restart or power off the Pi. Each action asks first.
- **Network**: Tailscale switches, Wake-on-LAN for saved devices, and pausing Pi-hole (when
  the network module runs).
- The motion log: the last 5 events and **Show more**.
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
| The app says the server isn't responding | Check the addresses in **More › Settings › Servers and connection**. Away from home, Tailscale must be running on the phone. |
| Notifications arrive late | Turn on **Instant alerts (permanent notification)**. |
| The volume in the app doesn't match | Move the slider; after a restart the server restores the sound card's volume within a minute by itself. |
| No sound | **More › System › USB / DAC**. |
| The LED strip page is missing | Set the address, see [WLED and Pi-hole](#wled-and-pi-hole). |
| A button is greyed out | This device's role doesn't allow it, see [Access](#access). |
| The watch doesn't connect | The watch must be on the same Wi-Fi, or paired with a phone where the app is signed in. |
