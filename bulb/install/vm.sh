#!/bin/sh
# Runs as root in current Alpine. Makes a disk for a virtual machine that starts straight into the installer.
# The installer itself comes from the shared folder "aura", so the bulb's backup lands in Windows. Usage: vm.sh <disk.img>
set -eu
IMG=$1 M=/vm
apk add -q syslinux e2fsprogs sfdisk util-linux >/dev/null
umount -R $M 2>/dev/null || true; rm -f "$IMG"; truncate -s 1500M "$IMG"
echo '2048,,L,*' | sfdisk -q "$IMG"
LOOP=$(losetup -f --show -o $((2048 * 512)) "$IMG"); mkfs.ext4 -q -O ^64bit,^metadata_csum -L aura "$LOOP"
mkdir -p $M; mount "$LOOP" $M; mkdir -p $M/etc/apk $M/proc $M/dev $M/sys $M/boot
cp /etc/apk/repositories $M/etc/apk/; cp -r /etc/apk/keys $M/etc/apk/
mkdir -p $M/etc/mkinitfs; echo 'features="base ext4 ata scsi"' >$M/etc/mkinitfs/mkinitfs.conf
mount -t proc proc $M/proc; mount --bind /dev $M/dev
apk --root $M --initdb --no-cache add alpine-base linux-lts bash coreutils tar grep util-linux iproute2 iw wpa_supplicant usbutils procps kbd terminus-font wireless-regdb \
    linux-firmware-rtlwifi linux-firmware-rtw88 linux-firmware-rtw89 linux-firmware-mediatek linux-firmware-ath9k_htc linux-firmware-other >/tmp/vm-apk.log 2>&1 || { tail /tmp/vm-apk.log; exit 1; }
K=$(ls $M/lib/modules); chroot $M mkinitfs -o /boot/initramfs-lts "$K"
echo 'LABEL=aura / ext4 rw,noatime 0 1' >$M/etc/fstab; echo aura >$M/etc/hostname
printf 'vboxguest\nvboxsf\nehci_pci\nxhci_pci\n' >$M/etc/modules-load.d/aura.conf 2>/dev/null || { mkdir -p $M/etc/modules-load.d; printf 'vboxguest\nvboxsf\n' >$M/etc/modules-load.d/aura.conf; }
for s in devfs dmesg mdev hwdrivers; do chroot $M rc-update -q add $s sysinit; done
for s in modules sysctl hostname bootmisc; do chroot $M rc-update -q add $s boot; done
for s in mount-ro killprocs savecache; do chroot $M rc-update -q add $s shutdown; done
cat >$M/usr/local/bin/aura-console <<'CONSOLE'
#!/bin/bash
# What the window shows.
export PATH=/usr/sbin:/usr/bin:/sbin:/bin; dmesg -n 1; clear
setfont /usr/share/consolefonts/ter-132b.psf.gz 2>/dev/null || setfont ter-132b 2>/dev/null
mkdir -p /aura; modprobe -a vboxguest vboxsf 2>/dev/null
until mountpoint -q /aura || mount -t vboxsf aura /aura 2>/dev/null; do echo "Waiting for the shared folder from Windows..."; sleep 3; done
[ ! -e /aura/no-autostart ] || { echo "Test mode."; exec sleep infinity; }
has_wifi() { ls -d /sys/class/net/*/phy80211 >/dev/null 2>&1; }
while true; do
    echo "AURA BULB INSTALLER"
    if ! has_wifi; then
        printf '\nPlug the USB Wi-Fi adapter into the PC. Waiting for it...\n'
        n=0
        until has_wifi; do
            sleep 1; n=$((n + 1))
            # An adapter that was cut off can come back stuck. Taking it away and giving it back in software wakes it.
            [ $((n % 15)) != 0 ] || for d in /sys/bus/usb/devices/*-*/authorized; do echo 0 >"$d"; sleep 1; echo 1 >"$d"; done 2>/dev/null
        done; sleep 2
    fi
    AURA_VM=1 bash /aura/start.sh
    printf '\nTo start again press Enter. To finish, close this window and choose "Power off".\n'; read -r; clear
done
CONSOLE
printf '#!/bin/sh\nexec /bin/bash -l\n' >$M/usr/local/bin/aura-shell; chmod +x $M/usr/local/bin/aura-*
# Linux's own messages go to the second serial port, which is a file in Windows. After a crash it starts again by itself.
# The first serial port is a pipe that only programs on this PC can open. It is for testing.
cat >$M/etc/inittab <<'INIT'
::sysinit:/sbin/openrc sysinit
::sysinit:/sbin/openrc boot
::wait:/sbin/openrc default
tty1::respawn:/usr/local/bin/aura-console
ttyS0::respawn:/sbin/getty -n -l /usr/local/bin/aura-shell -L 115200 ttyS0 dumb
::ctrlaltdel:/sbin/reboot
::shutdown:/sbin/openrc shutdown
INIT
printf 'DEFAULT aura\nPROMPT 0\nTIMEOUT 1\nLABEL aura\n  LINUX /boot/vmlinuz-lts\n  INITRD /boot/initramfs-lts\n  APPEND root=LABEL=aura modules=ext4,sd-mod,ahci console=ttyS1,115200 loglevel=7 oops=panic panic=5\n' >$M/boot/extlinux.conf
extlinux --install $M/boot 2>/dev/null >&2; dd if=/usr/share/syslinux/mbr.bin of="$IMG" conv=notrunc bs=440 count=1 2>/dev/null
echo "kernel $K"
for m in mac80211_hwsim vboxguest vboxsf rtl8xxxu rt2800usb rt73usb mt76x0u mt76x2u mt7601u mt7921u ath9k_htc carl9170 rtl8192cu rtw88_8821cu rtw88_8822bu rtw88_8812au rtw89_8851bu; do find $M/lib/modules -name "$m.ko*" | grep -q . && printf '%s ' $m || printf 'NO:%s ' $m; done; echo
find $M/lib/firmware -name 'rt2870*' -o -name 'rtl8188eufw*' -o -name 'mt7610e*' -o -name 'htc_9271*' | sed "s|$M||" | tr '\n' ' '; echo
rm -rf $M/var/cache/apk/*; df -h $M | tail -1; umount $M/dev $M/proc; umount $M; losetup -d "$LOOP"
