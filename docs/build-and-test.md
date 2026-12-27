# Build and test

## The app

You need JDK 17 and the Android SDK (platform 36).

```bash
./gradlew assembleRelease                      # app/build/outputs/apk/release/
./gradlew testDebugUnitTest lintRelease
```

The release build is signed with your computer's debug key. That is fine for your own phone. Use a private key before you
publish it. An app built on another computer can't update an installed one, because the keys differ.

`AuraBulbTest` runs against the simulated bulb and is skipped without it. Set `AURA_SIM` to the path of `sim.exe` first. The
tests also save pictures of every screen in `app/build/shots`.

## The bulb software

You need [PlatformIO](https://platformio.org).

```bash
pio run -d bulb
cp bulb/.pio/build/bulb/firmware.bin bulb/image/aura-bulb.bin     # the app carries this file
```

Raise `BULB_VERSION` in `bulb/lib/brain/bulb.h`, and Aura offers the update.

The tests and the simulator currently need Windows with Visual Studio's C++ tools:

```powershell
bulb/host/build.ps1 -Out C:\aura-host -ArduinoJson bulb\.pio\libdeps\bulb\ArduinoJson\src
C:\aura-host\tests.exe
C:\aura-host\sim.exe --home
```

`-Checked` adds AddressSanitizer. The simulator only listens on this PC. An emulator or a phone with `adb reverse tcp:7780 tcp:7780`
reaches it at `127.0.0.1`.

## The relay

You need Node.js 22 or newer.

```bash
cd relay
npm install
npm test
AURA_SIM=/path/to/sim.exe npm run test:bulb     # the real bulb software against the relay
```

## The wireless installer

`bulb/install/rehearse.py` plays the whole install with a pretend bulb and phone in twelve ways: accepted, refused, wrong chip,
silent, bad copy, failed, connection lost, resumed, going back, firewall on, port taken, and a part that doesn't start. It needs
root in Linux, the finished kit and an unpacked Ubuntu.

## Where things are

    app/      Android app            aura/ own bulbs · tuya/ Tuya bulbs · ui/ screens
    bulb/     Bulb software          lib/brain decisions · src chip side · host tests and simulator · install wireless installer
    relay/    Cloudflare Worker      worker.js is all of it
    docs/     These guides
