#!/bin/bash
# The install itself. start.sh runs it inside the prepared folder. tuya-convert's own servers talk to the bulb.
wifi=$1 me=10.42.42.1 bulb=10.42.42.42 image=aura-bulb.bin
log=/out/$(date +%Y-%m-%d_%H-%M-%S); mkdir -p "$log"; cd /tuya/scripts || exit 1

# The helper overwrites the bulb's own software first and its startup part last. So after a broken install the bulb still
# starts the helper and can try again, but going back would start software that is half gone. This file remembers that,
# also after a restart. It holds the folder with the bulb's own software.
started=/out/install-started
bye="You can restart this PC and take the stick out."; near="Hold the PC close to the bulb."
[ -z "$AURA_VM" ] || { bye="You can close this window."; near="Keep the USB Wi-Fi adapter close to the bulb."; }
say() { printf '\n%s\n' "$@" | fold -s -w 78 | tee -a "$log/screen.log"; }
ask() { printf '\n%s ' "$1"; read -r answer || exit 1; printf '\n%s [%s]\n' "$1" "$answer" >>"$log/screen.log"; }
count() { grep -hoE "AP-STA-CONNECTED [0-9a-f:]+" "$log/wifi.log" 2>/dev/null | sort -u | wc -l; }
there() { ping -c 1 -W 1 -n $bulb >/dev/null 2>&1; }
finish() { pkill -f smartconfig/main.py; kill $(jobs -p) 2>/dev/null; pkill -f psk-frontend.py; pkill -x hostapd; pkill -x dnsmasq; pkill -x mosquitto; sync; } 2>/dev/null
trap finish EXIT
trap 'exit 1' INT TERM HUP
run() { local name=$1; shift; "$@" >"$log/$name.log" 2>&1 & }

# --- A network that only this PC and the bulb use
iw list 2>/dev/null | grep -A 10 "Supported interface modes" | grep -qE "\* AP$" || { say "This PC's Wi-Fi can't make its own network in Linux. Nothing was changed."; exit 1; }
for channel in 1 6 11; do
    printf 'interface=%s\nssid=vtrust-flash\nhw_mode=g\nchannel=%s\n' "$wifi" "$channel" >/tmp/hostapd.conf
    run wifi stdbuf -oL hostapd /tmp/hostapd.conf
    for i in {1..16}; do grep -q AP-ENABLED "$log/wifi.log" && break 2; sleep 0.5; done
    pkill -x hostapd; sleep 1; cp "$log/wifi.log" "$log/wifi-channel-$channel.log"
done
grep -q AP-ENABLED "$log/wifi.log" || { say "This PC's Wi-Fi couldn't start its own network. Nothing was changed."; tail -5 "$log/wifi.log"; exit 1; }
ip link set lo up; ip addr flush dev "$wifi"; ip addr add $me/24 dev "$wifi"; ip link set "$wifi" up; ip route replace 255.255.255.255 dev "$wifi"
run dns dnsmasq -k --no-resolv --no-hosts --interface="$wifi" --bind-interfaces --listen-address=$me --except-interface=lo --dhcp-range=10.42.42.10,10.42.42.40,12h "--address=/#/$me"
run web python3 -u ./fake-registration-server.py
run mqtt mosquitto -v -c ./mosquitto.conf
run psk sh -c "while true; do python3 -u ./psk-frontend.py; sleep 1; done"
run udp python3 -u ./tuya-discovery.py
ready() { curl -s -m 2 http://$me/ | grep -q vtrust && for p in 53 443 1883 8886; do ss -Hltn "sport = :$p" | grep -q . || return 1; done; }
for i in {1..20}; do ready && break; sleep 0.5; done
ready || { say "Part of the installer didn't start. Nothing was changed. The details are in the backup folder."; exit 1; }
[ "$(curl -s http://$me/files/$image | sha256sum)" = "$(sha256sum <../files/$image)" ] || { say "The new bulb software is damaged. Nothing was changed."; exit 1; }

# --- Step 1: the phone keeps the network awake, which the bulb needs to hear it
say "STEP 1 OF 3" "On your phone, open Wi-Fi and join:  vtrust-flash   (it has no password)" \
    "The phone will say there is no internet. Stay connected anyway." "Waiting for your phone..."
until [ "$(count)" -gt 0 ]; do sleep 1; done
echo "Your phone is connected."

# --- Step 2: see whether the bulb lets a helper program in. Its own software stays inside it.
while ! there; do
    say "STEP 2 OF 3" "$near Switch the bulb off and on 3 times, about a second each, until it blinks quickly." \
        "$([ -e $started ] && echo "If it was already being installed, just switch it on." || echo "This only checks the bulb. Its own software stays in it.")"
    ask "When it blinks quickly, press Enter:"
    before=$(count); joined= ; run pairing python3 -u smartconfig/main.py
    end=$((SECONDS + WAIT))
    while [ $SECONDS -lt $end ]; do
        there && break 2
        if grep -q "ID: 02" "$log/psk.log"; then
            say "RESULT: this bulb refuses a wireless install." "Its software is a newer version that blocks this. Nothing in it was changed." \
                "Switch it off and on, then add it to Smart Life again."; exit 2
        fi
        if grep -q "does not use an ESP82xx" "$log/web.log" "$log/udp.log"; then
            say "RESULT: this bulb has a different chip inside, so the new software can't run on it. Nothing in it was changed." "Add it to Smart Life again."; exit 2
        fi
        if [ -z "$joined" ] && [ "$(count)" -gt "$before" ]; then joined=1; printf '\nSomething new joined. Checking whether it is the bulb'; fi
        printf .; sleep 1
    done
    pkill -f smartconfig/main.py
    if [ -n "$joined" ]; then say "The bulb seems to have joined but didn't let the helper program in."; else say "The bulb didn't answer."; fi
    [ -e $started ] || say "Its own software is still in it."
    ask "Press Enter to try again, or type stop:"; [ "$answer" = stop ] && exit 3
done
pkill -f smartconfig/main.py
say "The bulb let the helper program in. KEEP THE BULB SWITCHED ON until this is finished."

# --- Step 3: back up, then decide
for i in {1..15}; do curl -s -m 10 http://$bulb/ >"$log/bulb-info.txt" && [ -s "$log/bulb-info.txt" ] && break; sleep 1; done
good=
[ -e $started ] && [ -s "$(cat $started)/original.bin" ] && good=1
for try in 1 2 3; do
    [ ! -e $started ] || break  # What is in the bulb now is no longer its own software
    echo "Copying the bulb's own software..."
    curl -s -m 90 -o /tmp/original.bin http://$bulb/backup; size=$(stat -c %s /tmp/original.bin 2>/dev/null || echo 0)
    [ "$size" -ge 1048576 ] && [ $((size % 1048576)) = 0 ] && [ "$(head -c 1 /tmp/original.bin | od -An -tx1 | tr -d ' ')" = e9 ] || { sleep 2; continue; }
    cp /tmp/original.bin "$log/original.bin" && sync && cmp -s /tmp/original.bin "$log/original.bin" && { good=1; break; }
done
if [ -e $started ]; then :; elif [ -n "$good" ]; then echo "Saved and checked."; else say "The copy isn't complete, so the new software can't be installed safely."; fi

undo() {
    if curl -s -m 20 http://$bulb/undo >"$log/undo.txt"; then say "The bulb is going back to its own software." "Switch it off and on, then add it to Smart Life again."
    else say "Couldn't reach the bulb. Its own software is still in it. Switch it off and on, and run this again if it doesn't light up."; fi
}
while true; do
    if [ -e $started ]; then say "STEP 3 OF 3   The install was started but isn't finished." "The bulb's own software is partly replaced, so the bulb can't go back. Finish the install."
    else say "STEP 3 OF 3   Nothing has been replaced yet."; fi
    [ -n "$good$(cat $started 2>/dev/null)" ] && echo "  yes    install the new Aura software. This can't be undone wirelessly."
    [ -e $started ] || echo "  back   go back to the bulb's own software"
    ask "Type one of these words and press Enter:"
    case $answer in
        back) [ ! -e $started ] || { say "The bulb can't go back any more. Please finish the install."; continue; }
            undo; exit 4;;
        yes) [ -n "$good" ] || [ -e $started ] || continue
            for i in {1..30}; do there && break; done
            there || { say "The bulb isn't answering. Switch it off and on, wait half a minute, and try again."; continue; }
            [ -e $started ] || echo "$log" >$started; sync
            say "Installing. Don't switch anything off..."
            result=$(curl -s -m 90 "http://$bulb/flash?url=http://$me/files/$image"); echo "$result" >"$log/install.txt"
            if [ -z "$result" ] || grep -qi fail <<<"$result"; then say "The bulb did not confirm the install: ${result:-no answer}" "If your phone now shows a Wi-Fi called Aura bulb, it worked, and you are done. Otherwise switch the bulb off and on, wait half a minute, and type yes to try again."; continue; fi
            rm -f $started
            say "DONE. The new software is in the bulb." "The bulb restarts by itself and opens its own Wi-Fi, called: Aura bulb and four letters or numbers." \
                "Now open Aura on your phone, tap Setup, then: Set up a new Aura bulb." "$bye"; exit 0;;
    esac
done
