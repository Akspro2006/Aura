# How it works

## The rule behind everything

**It has to stay a bulb.** Light comes first, network second. The wall switch always works. Losing the internet, the relay or
the phone never takes the light away.

## The bulb

`bulb/lib/brain` makes all decisions and knows nothing about the chip. `bulb/src/main.cpp` is the thin chip side: LEDs, flash,
Wi-Fi and sockets. The same brain runs in the PC simulator, so most mistakes show up without a bulb.

- **Settings survive power cuts.** Each record is kept in two flash sectors. A save goes to a fresh slot, and the sector with
  the last good copy is never erased. The tests cut the power after every possible byte.
- **Little wear.** Changes are saved three seconds after the last one, not while a slider moves.
- **It can recover.** After four crashes in a row it starts with plain white light. Five quick starts open setup again.
- **Effects are calculated in the bulb** and limited to three flashes a second, whatever speed or colours are chosen.

### Who may do what

| | Change the light | Update, wiring, relay | Wi-Fi details |
|---|---|---|---|
| Anyone on your Wi-Fi | ✅ | – | – |
| An owner's phone | ✅ | ✅ | Only in setup |
| Any phone within 5 minutes of switching the bulb on | ✅ | ✅ and becomes an owner | Only in setup |
| The relay | ✅ | – | – |

The first phone becomes the owner by itself. Each connection starts with a random number from the bulb. An owner answers with
its HMAC-SHA256, so the key isn't sent again and a recorded answer is worthless.

## The app

Kotlin and Jetpack Compose, with no other libraries besides AndroidX. It speaks two languages: Aura's own, and Tuya's local
protocol 3.1 and 3.3.

- `ui/Swing.kt` is a real pendulum with a springy cord. The accelerometer, a finger or a tap set it moving, and it stops asking
  for frames when it hangs still.
- `ui/Light.kt` works out where the light is. Everything drawn with `lit` is brightened by it and throws a shadow on its `Wall`.
- Keys are sealed with a key that stays in Android's keystore.

## The relay

A single Cloudflare Worker with one Durable Object. Each bulb keeps one WebSocket open, and the object sleeps in between.

**Why not TLS?** The ESP8266 has about 40 KB of memory left, too little for a comfortable TLS connection. So the messages
themselves are sealed with AES-128-GCM:

1. Aura gets a random 256-bit key from the relay over HTTPS and hands it to the bulb over your Wi-Fi.
2. For every connection, bulb and relay each add a random number. HMAC-SHA256 turns all of it into one key per direction.
3. Messages are counted, and the counter is part of the encryption. Repeated, missing or changed messages end the connection.

Someone listening can see that a bulb with this id is connected, and when it talks. They can't read or change what it says.

**Signing in.** Google and SmartThings use OAuth 2.0. Instead of a password, you type a code from Aura that works once and for
ten minutes. The relay stores only fingerprints of codes and tokens.
