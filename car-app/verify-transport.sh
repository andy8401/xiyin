#!/usr/bin/env bash
# S3: determine which transport path the Lynk & Co 900 head unit uses for
# steering-wheel keys, without needing the eCarX SDK.
#
# Usage:
#   ./verify-transport.sh <device-serial>
#
# Requires: adb on PATH, target device connected and authorized.
# All dumps are saved under ./transport-probe/<serial>/ for review.
set -uo pipefail

SERIAL="${1:-}"
if [ -z "$SERIAL" ]; then
  echo "Usage: $0 <device-serial>" >&2
  adb devices -l >&2
  exit 2
fi

OUT="transport-probe/$SERIAL"
mkdir -p "$OUT"
ADB="adb -s $SERIAL"

echo "== 0. device =="
$ADB devices -l | tee "$OUT/00-devices.txt"

echo "== 1. media sessions (is our session active / has metadata?) =="
$ADB shell dumpsys media_session > "$OUT/01-media_session.txt" 2>&1
grep -nE "mygo_car|com.andy8401.mygo.car|active=|metadata|session" "$OUT/01-media_session.txt" | head -40 || true

echo "== 2. audio focus owner =="
$ADB shell dumpsys audio > "$OUT/02-audio.txt" 2>&1
grep -nE "Focus|focus|MYGO|mygo|audio focus" "$OUT/02-audio.txt" | head -30 || true

echo "== 3. audio flinger track owner (what is actually rendering) =="
$ADB shell dumpsys media.audio_flinger > "$OUT/03-audio_flinger.txt" 2>&1
grep -nE "mygo|andy8401|pid|UID" "$OUT/03-audio_flinger.txt" | head -20 || true

echo "== 4. users (zone / clone-user mapping) =="
$ADB shell pm list users | tee "$OUT/04-users.txt"

echo "== 5. processes =="
$ADB shell ps -A > "$OUT/05-ps.txt" 2>&1
grep -nE "mygo|ecarx|geely|mediacenter|ambient" "$OUT/05-ps.txt" | head -30 || true

echo "== 6. live logcat during key injection =="
echo "   -> Make sure the app is PLAYING before continuing."
echo "   -> Press ENTER to start a 12s logcat while we inject media keys."
read -r
$ADB logcat -c
(
  $ADB logcat -v threadtime -s TransportDispatch:D GoTransport:D GoMediaOutput:D GoListener:D GeelyAmbientManager:V > "$OUT/06-logcat.txt" 2>&1 &
  LPID=$!
  sleep 1
  echo "   injecting KEYCODE_MEDIA_NEXT ..."
  $ADB shell input keyevent KEYCODE_MEDIA_NEXT
  sleep 2
  echo "   injecting KEYCODE_MEDIA_PLAY_PAUSE ..."
  $ADB shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE
  sleep 2
  echo "   injecting KEYCODE_MEDIA_PLAY_PAUSE again ..."
  $ADB shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE
  sleep 2
  echo "   NOW press the STEERING WHEEL next / play-pause keys manually."
  sleep 5
  kill "$LPID" 2>/dev/null || true
)
echo "   logcat saved to $OUT/06-logcat.txt"

echo "== 7. verdict hints =="
echo "   MediaSession path (B) is used if logcat shows:"
echo "     TransportDispatch: NEXT from media_session -> facade ok"
echo "   eCarX/MediaCenter path (A) is used if steering key works but NO"
echo "     'from media_session' line appears for that press -- then SDK is required."
echo "   Android media key injection (step 6) reaching our dispatcher proves"
echo "     path B works; the steering wheel must still be verified separately."

echo
echo "Dumps written to: $OUT"
