# Install without wires

This replaces the Tuya software in the bulb over Wi-Fi, without opening it. It builds on
[tuya-convert](https://github.com/ct-Open-Source/tuya-convert).

> [!WARNING]
> It can't be undone wirelessly. If it breaks off at the wrong moment, the bulb may only be repairable by cable. Many newer
> Tuya bulbs refuse this, or have a chip that Aura can't run on. The installer finds that out first and changes nothing then.

## What you need

- A colour bulb with an **ESP8266** chip and at least 1 MB of flash. The Syska SSK-SMW-7W and SSK-SMW-9W are described that way.
- A PC with built-in Wi-Fi that can run Ubuntu, either installed or from a USB stick
- A second USB stick, or space on the Ubuntu one, for the installer (about 40 MB)
- An Android phone with Aura
- A lamp with a switch within reach

**Not a virtual machine with a USB Wi-Fi adapter.** With a Realtek RTL8188FTV adapter, that ended in a crash of Windows itself.

## 1. Make the installer

It needs Alpine Linux 3.13, because that is what tuya-convert supports. On Windows, WSL does it. Download the
[Alpine 3.13 mini root filesystem](https://dl-cdn.alpinelinux.org/alpine/v3.13/releases/x86_64/alpine-minirootfs-3.13.12-x86_64.tar.gz), then
in PowerShell:

```powershell
wsl --import aura-kit C:\aura-kit alpine-minirootfs-3.13.12-x86_64.tar.gz
wsl -d aura-kit -- sh /mnt/c/path/to/Aura/bulb/install/make-kit.sh /mnt/c/aura-stick
wsl --unregister aura-kit
```

Copy the folder `C:\aura-stick\aura` to the top level of the USB stick. `START HERE.txt` in it has the steps below in short
form. Take a photo of them, because the PC may have to restart.

## 2. Start Ubuntu

**Installed Ubuntu:** plug the stick in, open it once in Files, then run

```bash
sudo bash /media/*/*/aura/start.sh
```

**Live stick:** start the PC from it, choose **Try Ubuntu** (never Install), then run

```bash
sudo bash /cdrom/aura/start.sh
```

The PC loses its internet connection while the installer runs, and gets it back afterwards.

## 3. Follow the three steps

| Step | You do | What happens |
|---|---|---|
| 1 | Join the Wi-Fi `vtrust-flash` with your phone and stay connected | Keeps the network awake for the bulb |
| 2 | Switch the bulb off and on 3 times until it blinks quickly, then press Enter | Checks whether the bulb accepts. Its own software stays in it. |
| 3 | Type `yes` to install, or `back` to leave it as it was | Before you are asked, a copy of the bulb's own software is saved in `aura/backup` |

After `yes`, **don't touch the bulb or the PC until it says DONE.**

## 4. Set the bulb up

1. In Aura, tap **Setup → Set up a new Aura bulb → Connect to the bulb**.
2. Pick the network **Aura bulb** plus four characters, then your home Wi-Fi (2.4 GHz only).
3. Tell Aura which colour lights up.
4. Check in **Settings** that the version is 1.3.0 or newer. Older ones can lock themselves out of updates.

## What the installer may say

| Message | Meaning |
|---|---|
| "refuses a wireless install" | Newer Tuya software. Nothing changed. Only the cable is left. |
| "a different chip" | Aura can't run on it. Nothing changed. |
| "The bulb didn't answer" | Move closer, make it blink quickly again, press Enter |
| "a network port that the bulb needs" | Stop the web server or DNS program it names, then start again |
| It stopped after `yes`, before DONE | Leave the bulb on, run the same command again and type `yes` |

If the bulb wasn't changed, add it to Smart Life again. The copy in `aura/backup` can contain your Wi-Fi password.
