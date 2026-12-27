#!/bin/bash
# In Ubuntu started from the USB stick:           sudo bash /cdrom/aura/start.sh
# In an installed Ubuntu with the stick plugged in: sudo bash /media/*/*/aura/start.sh
# Works in memory. The only things it writes are the bulb's backup and the logs, next to this file on the stick.
[ "$(id -u)" = 0 ] || { echo "Please start it with sudo: sudo bash $0"; exit 1; }
here=$(cd "$(dirname "$0")" && pwd)
wifi=${AURA_WIFI:-$(for d in /sys/class/net/*; do [ -e "$d/phy80211" ] && basename "$d"; done | head -1)}
[ -n "$wifi" ] || { echo "Linux can't find this PC's Wi-Fi. Nothing was changed."; exit 1; }

# An installed Ubuntu may run a web server or the like on a port that the bulb needs.
taken=$({ ss -Hltnp '( sport = :53 or sport = :80 or sport = :443 or sport = :1883 or sport = :8886 )'; ss -Hlunp '( sport = :53 or sport = :67 )'; } 2>/dev/null | awk '$4 ~ /^(0\.0\.0\.0|\*|\[::\]):/')
if [ -n "$taken" ]; then
    echo "Another program on this PC is using a network port that the bulb needs: $(grep -oE '"[^"]+"' <<<"$taken" | sort -u | tr '\n' ' ')"
    awk '{print "   " $4}' <<<"$taken" | sort -u; echo "Stop that program and start this again. Nothing was changed."; exit 1
fi

kit= stopped= firewall=
# Lets the bulb's network, and only that one, reach the few ports the install uses.
allow() {
    iptables "$1" INPUT -i "$wifi" -p udp -m multiport --dports 53,67,6666,6667 -j ACCEPT
    iptables "$1" INPUT -i "$wifi" -p tcp -m multiport --dports 53,80,443,1883,8886 -j ACCEPT
    iptables "$1" INPUT -i "$wifi" -p icmp -j ACCEPT
} 2>/dev/null
finish() {
    [ -z "$kit" ] || for m in out sys proc dev; do umount -l "$kit/$m" 2>/dev/null; done
    ip addr flush dev "$wifi" 2>/dev/null
    [ -z "$firewall" ] || allow -D
    [ -z "$stopped" ] || systemctl start $stopped 2>/dev/null
    # Never delete while something is still attached: that would reach the backup on the stick.
    [ -z "$kit" ] || grep -q " $kit/" /proc/mounts || rm -rf --one-file-system "$kit"
    sync
}
trap finish EXIT
trap 'exit 1' INT TERM HUP

echo "Getting ready. This takes a minute."
if ! (cd "$here" && sha256sum --quiet -c aura-linux.sha256); then echo "The files on the stick are damaged. Nothing was changed."; exit 1; fi
kit=$(mktemp -d /tmp/aura-XXXXXX) || exit 1
tar -xzf "$here/aura-linux.tar.gz" -C "$kit" || { echo "Couldn't unpack the installer. Nothing was changed."; exit 1; }

# The stick is read-only at first. The backup has to outlive a restart, so it can't stay in memory.
out="$here/backup"
if ! mkdir -p "$out" 2>/dev/null || ! touch "$out/.try" 2>/dev/null; then
    mount -o remount,rw "$(df --output=target "$here" | tail -1)" 2>/dev/null
    mkdir -p "$out" 2>/dev/null; touch "$out/.try" 2>/dev/null || { echo "Can't save files on the stick, so the bulb couldn't be backed up. Nothing was changed."; exit 1; }
fi
rm -f "$out/.try"

for s in NetworkManager wpa_supplicant iwd; do systemctl is-active -q $s 2>/dev/null && { systemctl stop $s; stopped="$s $stopped"; }; done
if command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q "Status: active"; then firewall=1; allow -I; fi
rfkill unblock wifi 2>/dev/null
mkdir -p "$kit/out" "$kit/proc" "$kit/sys" "$kit/dev"
mount --rbind /sys "$kit/sys"; mount --make-rslave "$kit/sys"; mount --rbind /dev "$kit/dev"; mount --make-rslave "$kit/dev"
mount --bind "$out" "$kit/out"
cp "$here/bulb.sh" "$kit/bulb.sh"
# With its own list of processes, it can't stop programs of the same name that belong to this PC.
unshare --pid --fork --kill-child bash -c 'mount -t proc proc "$1/proc" && exec chroot "$@"' - "$kit" /usr/bin/env PATH=/usr/sbin:/usr/bin:/sbin:/bin TERM="${TERM:-linux}" WAIT="${WAIT:-150}" AURA_VM="$AURA_VM" bash /bulb.sh "$wifi"
