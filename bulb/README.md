# Software for the bulb

Replaces the software inside an ESP8266 colour bulb, so it works on your own Wi-Fi without any company's account, key or
server. Version 1.1.0 ran on a real Syska bulb. **1.3.0 is tested on a PC, but not on a real chip yet.**

## How the bulb behaves

- Switching it on at the wall gives light with the last colour used. Aura can change that to "as it was" or "always
  bright", and can turn on shortcuts: off and on twice quickly for full white, three times for a night light.
- Schedules, your own effects and settings stay in the bulb. It asks `pool.ntp.org` for the time, and a phone that
  connects sets it too.
- No effect flashes more than three times a second, whatever its speed or colours.
- Without Wi-Fi details it opens its own network, "Aura bulb XXXX" (password `aurabulb`), for Aura to set it up.
- Switching it off and on five times quickly opens that network again. The old Wi-Fi details stay until new ones work.
- If it keeps crashing it starts with plain white light.
- With [a relay](../relay/README.md) it keeps one encrypted line to the internet, which may only change the light.

## Which bulbs

The bulb must have an ESP8266 with 1 MB of flash or more, and drive its LEDs from pins 4, 5, 12, 13 and 14. The published
descriptions of the Syska SSK-SMW-7W and SSK-SMW-9W match that. Aura's "Check the colours" page works out which pin is which
colour. If you can, try it on a separate ESP8266 board first.

`image/aura-bulb.bin` is the complete image, with a 1 MB layout and DOUT flash mode. It is under the 512 KB limit for a first
install without wires. Aura carries a copy for updates.

> [!IMPORTANT]
> Versions 1.1.0 and 1.2.0 can lock themselves out of updates on some modules. Don't install them.
> [What happened](../docs/troubleshooting.md#the-bulb-that-locked-itself)

## More

- Install it [without wires](../docs/install-wireless.md) or [by cable](../docs/install-cable.md)
- [The bulb's language](../docs/protocol.md), for your own programs. `node tools/send-update.js <address> image/aura-bulb.bin`
  updates a bulb without Aura, within five minutes of switching it on.
- [Build and test it](../docs/build-and-test.md)

`install/` is the wireless installer. `make-kit.sh` builds it, `start.sh` and `bulb.sh` are what runs in Ubuntu, and
`rehearse.py` tests them. `vm.sh` and `radio.sh` are from an experiment with a virtual machine and a USB Wi-Fi adapter. It
crashed Windows with one adapter, so I don't recommend it.
