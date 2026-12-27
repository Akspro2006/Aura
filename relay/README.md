# The relay for Google Home and SmartThings

Google Home and SmartThings only talk to services on the internet. This small one belongs to you alone: it runs on your own
Cloudflare account, and each Aura bulb keeps an encrypted line to it.

> [!NOTE]
> It is tested with pretend versions of Google and SmartThings that follow their documentation, but not with the real services
> yet. Expect that something may need a fix, and please open an issue if it does.

- **It can only see and change the light.** The bulb refuses everything else from it: Wi-Fi, settings, schedules, updates.
- The line is sealed with AES-128-GCM and a key that only the bulb and the relay have. It isn't TLS, because the chip has too
  little memory for that. Others can't read or change the messages, but they can see that a bulb with this id is connected.
- Linking a service or a phone needs a code from Aura that works once and for ten minutes.
- The storage holds the bulbs' keys, names, effects and last light, and only fingerprints of codes and tokens.
- A quiet bulb costs almost nothing, so it should fit in Cloudflare's free plan.

## Set it up once

You need [Node.js](https://nodejs.org) 22 or newer, a free [Cloudflare account](https://dash.cloudflare.com/sign-up), and a bulb with Aura's software 1.3.0 or
newer.

1. **Put it online.** The first command asks you to sign in to Cloudflare. It ends with your relay's address, like
   `https://aura-relay.example.workers.dev`.

       cd relay
       npm install
       npx wrangler deploy

2. **Make a setup code.** It appears on the screen and works once.

       node new-code.mjs | npx wrangler secret put SETUP_HASH

3. **Connect Aura.** Open "Google Home and SmartThings", type the address and the setup code, then tap "Connect the bulb".
4. **On a computer**, open the relay's address and type a code from Aura ("Get a code"). The page shows what to paste below.

### Google Home

1. In the [Google Home Developer Console](https://console.home.google.com/projects), signed in with the account you use in
   Google Home, create a project and add a cloud-to-cloud integration.
2. Name it Aura, choose the device type Light, and upload `icon-144.png`.
3. Paste the client ID, client secret, authorization URL, token URL and cloud fulfillment URL. Save.
4. In the Google Home app, add a "Works with Google Home" device and search for the name. It may show as a test. Enter a
   fresh code from Aura.

### SmartThings

1. In [SmartThings' developer pages](https://developer.smartthings.com/docs/devices/cloud-connected/get-started), signed in with
   your Samsung account, register a SmartThings Schema (cloud connected) app with a webhook endpoint.
2. Paste the same kind of values from the relay's page. The target URL ends in `/smartthings`.
3. SmartThings then shows its own client ID and secret once. Paste them into the relay's page, so that changes made in Aura
   show up in SmartThings at once.
4. In the SmartThings app, switch on developer mode, add a device and look under My Testing Devices.

After renaming the bulb or adding effects, say "Hey Google, sync my devices".

## Change it

After changing `worker.js`, run `npx wrangler deploy` again. If no connected phone is left, repeat step 2 for a new setup code.
`npx wrangler delete` removes everything.

`npm test` runs it on your PC with pretend bulbs, services and attackers. See [Build and test](../docs/build-and-test.md).
