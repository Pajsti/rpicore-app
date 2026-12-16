#!/usr/bin/env bash
# Zachytí REÁLNÉ odpovědi rpicore do fixtures/ (pro modely a testy). Pouze čte – nic nemění
# (žádné start/stop, feed_now, record, restart...). Heslo se nikdy neukládá; z výstupů se maže stream_token.
# Použití: RPICORE_URL=http://192.168.1.50:8888 RPICORE_PASSWORD=... ./capture.sh [out_dir]
set -euo pipefail
URL="${RPICORE_URL:?nastav RPICORE_URL}"; PW="${RPICORE_PASSWORD:?nastav RPICORE_PASSWORD}"
OUT="${1:-$(dirname "$0")/../core/model/src/test/resources/fixtures}"
mkdir -p "$OUT"; JAR="$(mktemp)"; trap 'rm -f "$JAR"' EXIT
redact() { sed -E 's/("stream_token"[[:space:]]*:[[:space:]]*")[^"]*/\1REDACTED/g'; }
save() { redact > "$OUT/$1.json"; echo "ok  $1"; }
get()  { curl -fsS --max-time 15 -b "$JAR" "$URL$1" | save "$2"; }
call() { curl -fsS --max-time 30 -b "$JAR" -H 'Content-Type: application/json' \
           -d "{\"module\":\"$1\",\"method\":\"$2\",\"args\":${4:-[]}}" "$URL/api/call" | save "${3:-$1.$2}"; }
soft() { "$@" || echo "SKIP (modul neběží / chybí oprávnění): $*"; }

curl -fsS --max-time 10 "$URL/manifest.webmanifest" | save manifest
LOGIN=$(curl -fsS --max-time 15 -c "$JAR" -H 'Content-Type: application/json' \
  -d "{\"password\":\"$PW\",\"remember\":true}" "$URL/api/login")
echo "$LOGIN" | grep -q '"ok": *true' || { echo "LOGIN SELHAL: $LOGIN"; exit 1; }

get /api/status status
soft get /api/config/media config.media
soft get /api/config/camera config.camera
soft get "/api/logs?n=20" logs
soft get "/api/files?folder=snapshots" files.snapshots
soft get /api/acl acl
for spec in "media playback_status" "media current_song" "media queue_list" "media get_volume" \
            "media bt_get_volume" "media list_radio" "media list_playlists" "media spotify_state" \
            "media cast_receiver_status" "fishfeeder get_state" "fishfeeder get_history [20]" \
            "camera get_status_info" "camera get_mode" "network pihole_status" "network list_vpn_peers" \
            "storage scan_usb_drives" "storage list_mounts" "smarthome get_overview" \
            "smarthome list_rules" "automation list_rules" "automation list_switches" \
            "googlecast list_devices" "tunnel get_status_info" "tailscale get_status_info" \
            "utility list_jobs" "utility get_throttle_advice" "dev list_scripts" "dev list_processes"; do
  set -- $spec; soft call "$1" "$2" "$1.$2" "${3:-[]}"
done
echo "Hotovo → $OUT  (zkontroluj fixtures před commitem; neobsahují heslo ani stream_token)"
