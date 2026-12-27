# The bulb's language

You can control a bulb that runs Aura's software from any program. Connect to **TCP port 7780** and exchange one JSON object
per line. The bulb announces itself on **UDP port 7781** every three seconds:

    {"aura":1,"id":"A1B2C3","version":"1.3.0","setup":false}

## Try it

```python
import json, socket

bulb = socket.create_connection(("192.168.1.20", 7780))
bulb.sendall(b'{"on":true,"mode":"colour","hue":210,"sat":90,"val":60}\n')
for line in bulb.makefile():
    print(json.loads(line))
```

## What it says

It greets with its id and version, options, effects and schedules, one per line. The state comes last. After that it reports
every change. Send something at least every 30 seconds, such as `{"ping":true}`, or it hangs up. Up to four phones can be
connected.

    {"on":true,"mode":"colour","level":80,"warmth":50,"hue":210,"sat":90,"val":60,"scene":"aurora","speed":50,"day":false}

## Changing the light

Send only what should change.

| Key | Values | Meaning |
|---|---|---|
| `on` | true, false | |
| `mode` | `white`, `colour`, `scene` | |
| `level` | 1–100 | Brightness of white and effects |
| `warmth` | 0–100 | 0 is cool |
| `hue`, `sat`, `val` | 0–359, 0–100, 1–100 | The colour |
| `bright` | 1–100 | Brightness, whatever the mode |
| `scene` | an effect's id, such as `aurora` or `own1` | |
| `speed` | 1–100 | Of the effect |
| `day` | true, false | White follows the time of day |

## Everything else

    {"get":true}
    {"live":[120,100,80]}
    {"sleep":{"minutes":30,"dim":true}}
    {"alarm":{"slot":0,"hour":6,"minute":30,"days":31,"does":"sunrise","minutes":20,"level":100}}
    {"alarm":{"slot":0}}
    {"effect":{"slot":1,"name":"Dusk","motion":"drift","step":5000,"shades":[[265,80,70],[330,60,80]]}}
    {"options":{"name":"Bedroom","wake":"last","flick":true,"fade":4}}

- `live` is for music: many colours a second, nothing saved, and the old light returns when it stops.
- `days` has one bit per weekday from Monday. 0 means once. `does` is `on`, `off`, `sunrise` or `effect`.
- Effect slot 0 only plays it. Slots 1 to 8 keep it. A slot without `shades` is deleted.
- `motion` is `drift`, `jump`, `breathe`, `flicker`, `pulse`, `storm`, `burst` or `screen`. `step` is in milliseconds.
- `wake` is `last`, `same` or `bright`. `fade` is in tenths of a second.

## For owners

These answer `{"error":"locked"}` unless the connection is an owner's, the bulb is in setup, or it was switched on less than five
minutes ago.

    {"owner":"64 hex digits"}
    {"unlock":"64 hex digits"}
    {"wiring":{"red":0,"green":2,"blue":4,"white":1}}
    {"test":2}
    {"link":{"host":"relay.example.dev","key":"64 hex digits"}}
    {"update":{"size":340528,"md5":"32 hex digits"}}

- `owner` stores a key. The first one is accepted at any time. The bulb keeps four.
- `unlock` is HMAC-SHA256, with an owner's key, of `aura-owner 1` followed by the 16 bytes of `ask` from the greeting.
- After `update` and the answer `{"update":"ready"}`, send exactly that many raw bytes. The bulb checks them before it uses them.
- `{"scan":true}` and `{"wifi":{"ssid":"..","pass":".."}}` give a new bulb its Wi-Fi. `wifi` only works in setup.
