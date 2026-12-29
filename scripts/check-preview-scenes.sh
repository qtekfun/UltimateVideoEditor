#!/usr/bin/env bash
# Plays synthetic scenes through the native preview (DebugPreviewActivity scene mode) and checks that no layer
# freezes the preview: a variable frame rate clip with gaps (like phone video) used to stall every layer of
# the scene and could leave the preview black (docs/QA.md, D24).
#   PKG=com.alforjadigital.ultimatevideoeditor.<suffix> scripts/check-preview-scenes.sh <adb-serial> [seconds]
# Needs ffmpeg and a debug build installed with an id suffix. The clips are copied into the app's private
# files and deleted at the end. Exit 0 when every scene passes.
set -euo pipefail
serial="$1"; secs="${2:-8}"
pkg="${PKG:?set PKG to the suffixed debug package}"
work="$(mktemp -d "${TMPDIR:-$HOME/work-tmp}/uv-scenes.XXXXXX")"
trap 'rm -r "$work"' EXIT

gen() { ffmpeg -hide_banner -loglevel error -y -f lavfi -i "testsrc2=size=1920x1080:rate=$2" -t 10 "${@:3}" \
            -c:v libx264 -preset veryfast -pix_fmt yuv420p "$work/$1.mp4"; }
gen cfr60 60 -g 60
gen cfr30 30 -g 30
# Variable frame rate: every 17th frame missing and jittered timestamps on a 90 kHz clock.
gen vfr 30 -vf "select='not(eq(mod(n\,17)\,5))',setpts='(N*1001/30000+0.006*sin(N*1.7))/TB'" \
    -fps_mode passthrough -video_track_timescale 90000 -g 30

adb -s "$serial" shell mkdir -p /data/local/tmp/uv-scenes
for f in cfr60 cfr30 vfr; do
    adb -s "$serial" push -q "$work/$f.mp4" /data/local/tmp/uv-scenes/
    adb -s "$serial" shell run-as "$pkg" cp "/data/local/tmp/uv-scenes/$f.mp4" files/
done
adb -s "$serial" shell rm -r /data/local/tmp/uv-scenes

fail=0
# scene, expected draws per second (the first clip's rate)
for row in "vfr 30" "cfr60,vfr 60" "cfr60,cfr30 60"; do
    set -- $row
    paths=$(echo "$1" | tr ',' '\n' | sed "s|.*|/data/data/$pkg/files/&.mp4|" | paste -sd,)
    adb -s "$serial" shell am force-stop "$pkg"
    adb -s "$serial" logcat -c
    adb -s "$serial" shell am start -n "$pkg/com.alforjadigital.ultimatevideoeditor.debug.DebugPreviewActivity" \
        --es scene "$paths" --ei seconds "$secs" >/dev/null
    sleep $((secs + 5))
    line=$(adb -s "$serial" logcat -d -s UVPreviewDebug:* | grep "UVQA scene:" | tail -n 1 || true)
    stalls=$(sed -n 's/.*stalls=\([0-9]*\).*/\1/p' <<<"$line")
    drawn=$(sed -n 's/.*drawn=\([0-9]*\).*/\1/p' <<<"$line")
    # The VFR clip alone repeats a picture for each gap, and a repeat is not redrawn: allow 20 % fewer draws.
    min=$(( $2 * secs * 8 / 10 ))
    if [[ -z "$stalls" || "$stalls" -ne 0 || "$drawn" -lt "$min" ]]; then
        echo "FAIL $1: ${line:-no UVQA line} (want stalls=0, drawn>=$min)"; fail=1
    else
        echo "PASS $1: stalls=$stalls drawn=$drawn"
    fi
done
adb -s "$serial" shell am force-stop "$pkg"
for f in cfr60 cfr30 vfr; do adb -s "$serial" shell run-as "$pkg" rm "files/$f.mp4"; done
exit $fail
