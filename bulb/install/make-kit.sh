#!/bin/sh
# Makes the folder "aura" for the USB stick. Runs as root in Alpine 3.13 with internet, such as a WSL distribution.
# Usage: make-kit.sh <folder to put it in>
set -eu
OUT=${1:?Usage: make-kit.sh <folder to put it in>}/aura; HERE=$(cd "$(dirname "$0")" && pwd)
grep -q '^3\.13' /etc/alpine-release || { echo "This needs Alpine 3.13, because tuya-convert does."; exit 1; }
apk add -q git tar python3 coreutils
# The exact version that this installer was tested with.
rm -rf /tmp/tuya-convert; git clone -q https://github.com/ct-Open-Source/tuya-convert.git /tmp/tuya-convert
git -C /tmp/tuya-convert checkout -q a34b2c91862ed855542e8a32a14a9ab7573c4de9
sh "$HERE/build.sh" /tmp/tuya-convert "$HERE/../image/aura-bulb.bin"
mkdir -p "$OUT"
tar -C /kit --exclude='./proc/*' --exclude='./sys/*' --exclude='./dev/*' -czf "$OUT/aura-linux.tar.gz" .
cp "$HERE/start.sh" "$HERE/bulb.sh" "$HERE/START HERE.txt" "$OUT/"
(cd "$OUT" && sha256sum aura-linux.tar.gz bulb.sh >aura-linux.sha256)
echo "Done. Copy the folder $OUT to the USB stick."
