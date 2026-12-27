<p align="center"><img src="docs/images/banner.jpg" alt="Aura: your colour bulb, without the company behind it. Three phones show the home screen in purple, the Aurora effect and the schedule."></p>

<p align="center">
  <img alt="Android 8 or newer" src="docs/images/badge-android.svg">
  <img alt="Kotlin and Jetpack Compose" src="docs/images/badge-kotlin.svg">
  <img alt="Bulb software for the ESP8266" src="docs/images/badge-esp8266.svg">
  <img alt="Relay on Cloudflare Workers" src="docs/images/badge-relay.svg">
</p>

<p align="center">
  <a href="https://github.com/Akspro2006/Aura/releases/latest"><b>Download the app</b></a> ·
  <a href="#get-started">Get started</a> ·
  <a href="#documentation">Documentation</a> ·
  <a href="#what-has-been-tested">What has been tested</a>
</p>

My Syska smart bulb worked fine. Its app was so old that it no longer ran on my phone. Aura is what came out of that: a
new app, new software for the bulb itself, and a small private relay for voice assistants. No account, no tracking, and
the light keeps working when the internet doesn't.

| | Part | What it does |
|---|---|---|
| 📱 | **[The app](app)** | Controls the bulb directly over your Wi-Fi. About 1.3 MB. |
| 💡 | **[The bulb software](bulb)** | Replaces Tuya's software inside ESP8266 colour bulbs. |
| ☁️ | **[The relay](relay)** | Optional. Lets Google Home and SmartThings reach the bulb, on your own Cloudflare account. |

## A look at the app

<p align="center">
  <img src="docs/images/home.png" width="24%" alt="Home screen: a purple bulb swinging on its cord above the colour picker">
  <img src="docs/images/effects.png" width="24%" alt="The Aurora effect playing, with brightness and speed">
  <img src="docs/images/maker.png" width="24%" alt="Making an effect of your own from four colours">
  <img src="docs/images/schedule.png" width="24%" alt="Schedule with a sunrise, an evening effect and switching off">
</p>

The bulb on the screen hangs on a real pendulum. Tilt the phone and it swings, pull it down and it switches. Its light
falls on every button, and every button throws a shadow away from it.

## Features

**In the app, with any supported bulb**
- White, colour picker, moods and favourites
- Home screen widget and quick settings tile
- Finds the bulb again when the router gives it a new address

**With Aura's own bulb software**
- 23 effects, from Fireside and Aurora to Diwali and Holi, plus eight of your own
- Colours taken from a photo
- Sleep timer, and eight schedules with sunrise. They run inside the bulb, without the phone.
- White that follows the time of day
- Music: the phone listens for the beat, and nothing is recorded
- Wall switch shortcuts, a name, fading, and what happens after a power cut
- Updates over Wi-Fi with one tap
- No effect flashes more than three times a second, because faster flashing can trigger seizures

**With the relay**
- "Hey Google, make the bedroom light blue", and SmartThings routines
- The relay can only see and change the light. The bulb refuses everything else from it.

## How it fits together

```mermaid
flowchart LR
    subgraph Home["Your Wi-Fi"]
        App["📱 Aura app"]
        Bulb["💡 Bulb<br/>with Aura's software"]
        Tuya["💡 Bulb<br/>with Tuya's software"]
    end
    subgraph Cloud["Your Cloudflare account"]
        Relay["☁️ Relay"]
    end
    App <-->|"JSON on TCP 7780"| Bulb
    App <-->|"Tuya 3.1 / 3.3, local key"| Tuya
    Bulb <-->|"one encrypted line,<br/>light only"| Relay
    Google["Google Home"] --> Relay
    Things["SmartThings"] <--> Relay
```

Everything on the left works without internet. [How it works](docs/how-it-works.md) explains the design.

## Get started

**Just want to look?** Install the app and tap **Try the demo**. No bulb needed.

### Which way fits your bulb?

| Your bulb | What you can do |
|---|---|
| Works in Smart Life, and you want to keep it that way | Use Aura with the bulb's own software. Nothing in the bulb changes. |
| Has an ESP8266 chip and older Tuya software | Install Aura's software [without wires](docs/install-wireless.md). |
| Has an ESP8266 chip but refuses that | Install it [by cable](docs/install-cable.md), if you have the experience. |
| Has another chip (common in newer Tuya bulbs) | Aura's software can't run on it. Keep its own. |

### Keep the bulb's own software

1. Pair the bulb with **Smart Life** from the Play Store. Pairing changes the bulb's key, so do this first.
2. Install Aura from the [latest release](https://github.com/Akspro2006/Aura/releases/latest) and pick your bulb.
3. Add its local key. On [platform.tuya.com](https://platform.tuya.com), create a cloud project, link your Smart Life account
   under Devices, and type the project's Access ID and Secret into Aura. They are used once and not saved.

Without the key, Aura shows what a protocol 3.1 bulb is doing but can't change it.

### Replace the bulb's software

> [!WARNING]
> This can't be undone wirelessly, and a failed install can ruin the bulb for good. Google Home through Smart Life stops
> working. Read the whole guide before you begin, and only do it with a bulb you can afford to lose.

1. Follow [the wireless guide](docs/install-wireless.md) or [the cable guide](docs/install-cable.md).
2. In Aura, tap **Setup → Set up a new Aura bulb**, and choose your home Wi-Fi.
3. Say which colour lights up when Aura asks, because bulbs are wired differently.

The first phone that opens Aura becomes the bulb's owner. Only owners can update it.

### Add Google Home and SmartThings

Put [the relay](relay/README.md) on your own free Cloudflare account, then link both services with one-time codes from Aura.

## What has been tested

This started with one bulb on one desk, so here is exactly where it stands.

| | On a PC | On real hardware |
|---|---|---|
| App | 85 tests, some against a simulated bulb | Galaxy M33 (Android 16) and Galaxy F55 |
| Bulb software 1.1.0 | ✅ | ✅ One Syska colour bulb, installed without wires |
| Bulb software 1.3.0 | ✅ 32 tests with over a million checks | ❌ **Not yet on any real chip** |
| Relay | ✅ 20 tests, incl. attack attempts | ✅ Online with a simulated bulb. ❌ Not yet with Google's or Samsung's real services |
| Control with a Tuya key | ✅ | ❌ Only reading the state was tried on a real bulb |

If you try one of the open ones, an issue with the result would help everyone.

> [!NOTE]
> Version 1.1.0 had a mistake that locked my own bulb out of updates for good.
> [Lessons learned](docs/troubleshooting.md#the-bulb-that-locked-itself) tells the story and how 1.3.0 prevents it.

## Documentation

| Guide | For |
|---|---|
| [Install without wires](docs/install-wireless.md) | Replacing Tuya's software over Wi-Fi |
| [Install by cable](docs/install-cable.md) | Programming the chip directly, with experience |
| [Google Home and SmartThings](relay/README.md) | Setting up your own relay |
| [Troubleshooting](docs/troubleshooting.md) | When something doesn't work |
| [How it works](docs/how-it-works.md) | The design, and why it is that way |
| [The bulb's language](docs/protocol.md) | Controlling the bulb from your own programs |
| [Build and test](docs/build-and-test.md) | Changing the code |

## Safety

- **A mains bulb can kill.** Never open one that is in a socket, and never put an open or damaged one back in.
- Anyone on your Wi-Fi can change the light, as with most smart bulbs. Updates and settings need an owner.
- Backups of a bulb's memory contain your Wi-Fi password. Don't share them.

## Credits

- [tuya-convert](https://github.com/ct-Open-Source/tuya-convert) (MIT) makes the wireless install possible.
- [ESP8266 Arduino core](https://github.com/esp8266/Arduino) (LGPL 2.1 or later) and [ArduinoJson](https://github.com/bblanchon/ArduinoJson) (MIT) are part of
  the bulb software.
- Jetpack Compose and AndroidX (Apache 2.0) are part of the app.

## Licence

Copyright © 2026 Akshad Sukhia. Aura is free software under the [GNU General Public License, version 3](LICENSE). You may use,
change and share it. If you pass on a changed version, share its source code under the same licence. It comes without any
warranty.

Syska, Tuya, Smart Life, Google Home and SmartThings are names of their owners. This project isn't connected with them.
