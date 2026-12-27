# Install by cable

For bulbs that refuse the wireless way, and for repairs. This writes the software straight to the ESP8266 through its serial
port.

> [!CAUTION]
> **Mains voltage can kill.** This is for people with experience in electronics. The supply in such bulbs is usually not
> isolated, so every part inside can be live, including the ground of the Wi-Fi module.
>
> - The bulb is **never** in a socket while it is open or wired to anything.
> - Discharge the large capacitor through a resistor (10 kΩ, 5 W) and check with a multimeter that it is under 5 V.
> - Only use it on the mains again once it is completely closed. If the dome cracked, throw the bulb away.
>
> Opening it can also break it. I lost the blue channel of mine that way.

## You need

- USB-to-serial adapter with **3.3 V signals** (CP2102, CH340 or FT232). A NodeMCU board works too: connect its EN to GND.
- 3.3 V supply with at least 500 mA, such as an AMS1117-3.3 module
- Multimeter, fine soldering iron, flux, thin wire
- Python with Espressif's tool: `pip install esptool` (the commands are for version 5)

## 1. Connect

| Wi-Fi module | Connect to |
|---|---|
| 3V3 | 3.3 V supply |
| GND | Ground of the supply **and** the adapter |
| TX | RX of the adapter |
| RX | TX of the adapter |
| GPIO0 | GND while the power comes on |

Find these points from the module's markings, often on small pads. **V+** on the LED board is the LEDs' much higher supply:
never connect the 3.3 V there. With GPIO0 on GND, switch the 3.3 V supply on. Repeat that before each command if needed.

## 2. Check, back up, write

Replace `COM5` with your port (`/dev/ttyUSB0` on Linux). It must say **ESP8266**; stop if it is another chip.

```
esptool --port COM5 flash-id
```

Save what is in it. Writing this file back undoes everything. It contains your Wi-Fi password.

```
esptool --port COM5 --baud 115200 read-flash 0 0x100000 before.bin
```

Write the new software. It must end with "Hash of data verified".

```
esptool --port COM5 --baud 115200 write-flash --flash-mode dout --flash-size keep 0x0 bulb/image/aura-bulb.bin
```

If the bulb already ran Aura, don't erase the whole flash: its settings start at `0xEB000` and stay.

## 3. Test before closing

1. Take off GPIO0, TX and RX, and stay on the 3.3 V supply. The LEDs may stay dark.
2. **New to Aura:** switch the supply on. **Already set up:** switch it on for 2 seconds and off for 2 seconds, five times, and
   leave it on the fifth time.
3. Within a minute a phone should list a Wi-Fi network called **Aura bulb** plus four characters.

If it doesn't appear, don't close the bulb yet.

## 4. Close it

Remove the wires, restore insulation and heat contact, glue the dome with neutral-cure silicone and let it cure fully. Then
[set it up in Aura](install-wireless.md#4-set-the-bulb-up).
