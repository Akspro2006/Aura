#!/bin/bash
# Rehearses the real start.sh with simulated Wi-Fi radios, inside the virtual machine. Usage: radio.sh <case> <last answer> <expected exit code>
case=${1:-works} last=${2:-yes} want=${3:-0} W=/root/r; pkill -f "rehearse.py bulb"; rmmod mac80211_hwsim 2>/dev/null
rm -rf $W/{in,screen,bulb,out}; mkdir -p $W/far; modprobe mac80211_hwsim radios=3 || exit 9; sleep 1
phy() { basename "$(readlink -f /sys/class/net/$1/phy80211)"; }
[ -e $W/far/tuya ] || tar -xzf /aura/aura-linux.tar.gz -C $W/far
for n in phone far; do ip netns del $n 2>/dev/null; ip netns add $n; ip -n $n link set lo up; done
iw phy "$(phy wlan1)" set netns name phone; iw phy "$(phy wlan2)" set netns name far; ip -n far link set wlan2 name b0
mkdir -p $W/far/shared $W/far/dev $W/far/proc; cp /aura/test/rehearse.py $W/far/
printf '#!/bin/sh\nip addr flush dev $interface\n[ "$1" = bound ] && ip addr add $ip/24 dev $interface\nexit 0\n' >$W/far/shared/dhcp; chmod +x $W/far/shared/dhcp
mountpoint -q $W/far/dev || mount --rbind /dev $W/far/dev; mountpoint -q $W/far/proc || mount -t proc proc $W/far/proc
# ip netns exec gives it the /sys that belongs to its own radio
ip netns exec far env RADIO=1 chroot $W/far python3 -u /rehearse.py bulb "$case" >$W/bulb 2>&1 & bulb=$!
mkfifo $W/in; WAIT=70 bash /aura/start.sh <$W/in >$W/screen 2>&1 & main=$!
exec 7>$W/in; start=$SECONDS; phone= first= second=
while kill -0 $main 2>/dev/null && [ $((SECONDS - start)) -lt 110 ]; do
    if [ -z "$phone" ] && grep -q "Waiting for your phone" $W/screen; then phone=1
        ip -n phone link set wlan1 up; ip netns exec phone iw dev wlan1 set power_save on; ip netns exec phone iw dev wlan1 connect vtrust-flash; fi
    [ -n "$first" ] || ! grep -q "press Enter:" $W/screen || { first=1; echo >&7; }
    [ -n "$second" ] || ! grep -qE "words and press Enter:|or type stop:" $W/screen || { second=1; echo "$last" >&7; }
    sleep 0.3
done
kill -0 $main 2>/dev/null && { kill $main; echo "STUCK"; }
wait $main; got=$?; exec 7>&-; kill $bulb 2>/dev/null; pkill -f "rehearse.py bulb"
echo "RESULT $case: ended with $got, expected $want, after $((SECONDS - start))s"; echo "--- bulb"; tail -12 $W/bulb; echo "--- screen"; tail -14 $W/screen; echo "--- end"
