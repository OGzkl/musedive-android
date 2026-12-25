#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
base=https://raw.githubusercontent.com/facebookincubator/muse-gadget-sdk/6a1630e38ee1444b648beea70b02a2ef10bc9ac1/esp32
mkdir -p build/pixel
cd build/pixel
rm -f verified
tmp=$(mktemp ./pixel.XXXXXX)
trap 'rm -f "$tmp"' EXIT
checksum=(shasum -a 256)
if ! command -v shasum >/dev/null; then checksum=(sha256sum); fi
matches() {
    [[ -f "$1" ]] && [[ "$("${checksum[@]}" "$1" | cut -d ' ' -f 1)" == "$2" ]]
}
offline=$1
fetch() {
    local file=${1##*/}
    matches "$file" "$2" && return 0
    if [[ "$offline" == true ]] || ! curl -fsSL --max-time 15 -o "$tmp" "$base/$1" || ! matches "$tmp" "$2"; then
        echo "Muse avatar omitted: no verified $file." >&2
        exit 0
    fi
    mv "$tmp" "$file"
}
fetch avatar/muse_pixel.c 9495dbf389fe02ce66ff6fcadf5b71f5bd31f4be44ec05a99437f4707adb94f7
fetch components/muse/muse_pixel.h 10a708e92ff1d9740e8e8535139b0ed2563e34afe4857020c35ebfdd877c0420
fetch components/muse/muse_speaking.h 1d2c7ef3002f37a83add97a05074f42d6d78493f502d0b4ff4357b8b7bd2a848
fetch components/muse/muse_state.h 68880db1ef787564d40f26ea44e97b8df10f34e5d3a1ff423fb0d993cdaec779
touch verified
