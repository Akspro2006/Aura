#!/bin/sh
# Runs as root in Alpine 3.13, the version tuya-convert's own Dockerfile names. Makes /kit: a folder with everything the
# install needs, so that the live Ubuntu needs no internet. Usage: build.sh <tuya-convert folder> <aura-bulb.bin>
set -eu
SRC=$1 IMAGE=$2 ROOT=/kit
rm -rf "$ROOT"; mkdir -p "$ROOT/etc/apk"
cp /etc/apk/repositories "$ROOT/etc/apk/"; cp -r /etc/apk/keys "$ROOT/etc/apk/"
command -v python3 >/dev/null || apk add -q python3
apk --root "$ROOT" --initdb --no-cache add alpine-base bash iw dnsmasq hostapd curl py3-pip py3-wheel python3-dev mosquitto haveged \
    openssl openssl-dev gcc musl-dev linux-headers coreutils grep iproute2 iputils procps ncurses git >/dev/null
cp /etc/resolv.conf "$ROOT/etc/"
# paho-mqtt 2 changed its interface, which tuya-convert's mq_pub_15.py does not know.
chroot "$ROOT" python3 -m pip install -q --no-cache-dir 'paho-mqtt<2' 'tornado<7' 'pycryptodomex<4' git+https://github.com/drbild/sslpsk.git
chroot "$ROOT" python3 -c 'import sslpsk, tornado, paho.mqtt, Cryptodome; print("python parts:", tornado.version, paho.mqtt.__version__, Cryptodome.__version__)'
apk --root "$ROOT" --no-cache del gcc musl-dev linux-headers python3-dev openssl-dev git py3-wheel >/dev/null
mkdir "$ROOT/tuya"; cp -r "$SRC/scripts" "$SRC/files" "$SRC/config.txt" "$SRC/LICENSE" "$ROOT/tuya/"
rm -f "$ROOT/tuya/files/tasmota.bin" "$ROOT/tuya/files/espurna.bin" "$ROOT/etc/resolv.conf"; cp "$IMAGE" "$ROOT/tuya/files/aura-bulb.bin"
# A phone that drops a secure connection crashed this server, and one that said nothing held it up. The bulb needs it.
python3 - "$ROOT/tuya/scripts/psk-frontend.py" <<'PATCH'
import sys
path = sys.argv[1]; text = open(path).read()
for old, new in (('if e and ("NO_', 'if e.reason and ("NO_'), ('\t\ttry:\n\t\t\tssl_sock = sslpsk', '\t\ttry:\n\t\t\ts1.settimeout(10)\n\t\t\tssl_sock = sslpsk'),
                 ('\t\t\ts2 = client(', '\t\t\tssl_sock.settimeout(None)\n\t\t\ts2 = client(')):
    assert text.count(old) == 1, old
    text = text.replace(old, new)
open(path, 'w').write(text)
PATCH
chmod +x "$ROOT"/tuya/scripts/*.py "$ROOT"/tuya/scripts/*.sh "$ROOT"/tuya/scripts/smartconfig/main.py
chroot "$ROOT" python3 -c 'import sslpsk; print("still loads after tidying")'
du -sh "$ROOT" | cut -f1
