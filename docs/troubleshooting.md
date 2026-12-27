# Troubleshooting

## The app

| What you see | What to do |
|---|---|
| "Listening for your bulb" and nothing appears | Phone and bulb must be on the same Wi-Fi. Guest networks often keep devices apart. Otherwise use **Enter details myself**. |
| "Connected, view only" | A Tuya bulb without its key. See [Keep the bulb's own software](../README.md#keep-the-bulbs-own-software). |
| "Connected, wrong key" | Pairing with Smart Life made a new key. Get it again. |
| "Not reachable" | Is the wall switch on? The bulb needs about 15 seconds to join. |
| Colours are mixed up | **Settings → Check the bulb's colours** |
| The lamp doesn't swing | Animations are switched off in Android's accessibility or developer settings |

## The bulb

| What you see | What to do |
|---|---|
| New Wi-Fi or a new password | Switch it off and on **five times quickly**. It opens its setup network again and keeps the old details until new ones work. |
| Plain white light after trouble | It crashed four times in a row and started safely. Please open an issue. |
| "This phone isn't an owner" | Use the first phone, or switch the bulb off and on once and try within five minutes |
| Schedules don't run | The wall switch must be on. After a power cut the bulb needs the internet or the app once to learn the time. |

## The relay

| What you see | What to do |
|---|---|
| "The relay can't hear the bulb" | Give it a minute, then tap **Connect it again** |
| "Too many wrong codes" | Wait ten minutes |
| Google doesn't know a new name or effect | Say "Hey Google, sync my devices" |

## The bulb that locked itself

Version 1.1.0 accepted updates only within five minutes of being switched on at the wall. That sounded safe, and every test
passed. On the real bulb it never once unlocked.

The chip reports *why* it started. I took "power on" for the only answer to expect when the power comes on. Many ESP8266 modules
[report "external reset" instead](https://github.com/esp8266/Arduino/issues/3266), because their reset pin rises together with the supply.
The simulator always gave the textbook answer, so nobody noticed until the update that would have fixed it was refused.

What changed in 1.3.0:

- Everything that isn't a crash or a restart by the software now counts as switched on.
- The first phone becomes an owner and can update at any time. No single signal can lock everyone out any more.
- There is a test for exactly this bulb: one that never notices the wall switch.

**If you have 1.1.0 or 1.2.0**, try the update in Aura's settings right after switching the bulb on. If it stays locked, only
[the cable](install-cable.md) helps. No pattern of flicking the switch does.

The lesson: a way to update must never depend on something you haven't seen work on the real device.
