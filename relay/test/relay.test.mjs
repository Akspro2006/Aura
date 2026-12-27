// Runs the relay in Cloudflare's own runtime on this PC, with a pretend bulb and pretend Google and SmartThings.
//   npm install, then: npm test
import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import { once } from "node:events";

const load = createRequire((process.env.MODULES ?? process.cwd()) + "/x.js");
const { Miniflare, convertV4MiniflareOptions, Response: Answer } = load("miniflare"), WebSocket = load("ws");
const crypto = globalThis.crypto, text = new TextEncoder();
const hex = b => Buffer.from(b).toString("hex"), wait = ms => new Promise(r => setTimeout(r, ms));
const SETUP = "TESTSETUPCODE", told = [];
let mf, base, ownerToken, bulb;

before(async () => {
  mf = new Miniflare(convertV4MiniflareOptions({
    name: "relay", modules: true, scriptPath: fileURLToPath(new URL(process.env.WORKER ?? "../worker.js", import.meta.url)), compatibilityDate: "2026-12-01",
    durableObjects: { HOME: { className: "Home", useSQLite: true } },
    bindings: { SETUP_HASH: hex(await crypto.subtle.digest("SHA-256", text.encode(SETUP))) },
    outboundService: async request => {
      const body = await request.json();
      told.push({ url: request.url, body });
      if (!request.url.includes("oauth")) return new Answer(null, { status: 204 });
      return Answer.json({ callbackAuthentication: { accessToken: "things-access-" + told.length, refreshToken: "things-refresh", expiresIn: 86400 } });
    },
  }));
  base = (await mf.ready).origin;
});
after(() => mf.dispose());

// Every caller gets its own address, so that wrong codes in one test don't lock out another.
let caller = 0;
const call = (path, { body, token, ip = "10.0.0." + ++caller, method = body === undefined ? "GET" : "POST", headers = {} } = {}) => fetch(base + path, {
  method, redirect: "manual", body: body === undefined ? undefined : body instanceof URLSearchParams || typeof body === "string" ? body : JSON.stringify(body),
  headers: { "CF-Connecting-IP": ip, ...token && { Authorization: "Bearer " + token }, ...headers },
});
const app = async (what, body = {}) => (await call("/app/" + what, { body, token: ownerToken })).json();
const appCode = async () => (await app("code")).code;

/** Behaves like the software in the bulb, down to refusing whatever isn't about the light. */
class Bulb {
  constructor(id, key) { this.id = id; this.key = key; this.state = { on: true, mode: "white", level: 80, warmth: 50, hue: 200, sat: 90, val: 60, scene: "aurora", speed: 50, day: false }; this.got = []; this.in = this.out = 0; }
  iv(n) { const b = Buffer.alloc(12); b.writeBigUInt64BE(BigInt(n), 4); return b; }
  async knock() {
    this.nonce = hex(crypto.getRandomValues(new Uint8Array(16)));
    this.socket = new WebSocket(`${base.replace("http", "ws")}/bulb/${this.id}?n=${this.nonce}`);
    this.closed = new Promise(r => this.socket.on("close", code => r(code)));
    const [first] = await once(this.socket, "message");
    const secret = await crypto.subtle.importKey("raw", Buffer.from(this.key, "hex"), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
    const both = await crypto.subtle.sign("HMAC", secret, Buffer.concat([text.encode("aura-link 1"), Buffer.from(this.nonce, "hex"), first]));
    const aes = (at, use) => crypto.subtle.importKey("raw", both.slice(at, at + 16), "AES-GCM", false, [use]);
    this.toRelay = await aes(0, "encrypt"); this.fromRelay = await aes(16, "decrypt");
    let chain = Promise.resolve();
    this.socket.on("message", (data, binary) => { if (binary) chain = chain.then(() => this.open(data)); else this.pong?.(String(data)); });
    return this;
  }
  async seal(message) { return Buffer.from(await crypto.subtle.encrypt({ name: "AES-GCM", iv: this.iv(this.out++) }, this.toRelay, text.encode(JSON.stringify(message)))); }
  async say(message) { const sealed = await this.seal(message); this.socket.send(sealed); return sealed; }
  async open(data) {
    const m = JSON.parse(Buffer.from(await crypto.subtle.decrypt({ name: "AES-GCM", iv: this.iv(this.in++) }, this.fromRelay, data)));
    this.got.push(m);
    if (m.ready) return this.greeted?.();
    if (this.deaf) return;
    const { n, get, bright, ...change } = m;
    Object.assign(this.state, change);
    if (bright) this.state[this.state.mode === "colour" ? "val" : "level"] = bright;
    await this.say({ ...this.state, n });
  }
  async connect() {
    await this.knock();
    const ready = new Promise(r => this.greeted = r);
    await this.say({ hello: "aura-bulb", version: "1.2.0" });
    await ready;
    await this.say({ options: { name: "Bedroom" } });
    await this.say({ effect: { id: "aurora", name: "Aurora" } });
    await this.say({ effect: { id: "own1", name: "Terrace party" } });
    await this.say(this.state);
    await wait(50);
    return this;
  }
  hangUp() { this.socket.close(); return this.closed; }
}

async function link(service, redirect) {
  const values = { client_id: service === "google" ? "google-home" : "smartthings", redirect_uri: redirect, state: "a b&c", response_type: "code" };
  const back = await call("/authorize", { body: new URLSearchParams({ ...values, code_from_app: await appCode() }) });
  assert.equal(back.status, 302);
  const to = new URL(back.headers.get("Location"));
  assert.equal(to.searchParams.get("state"), "a b&c");
  assert.ok(to.href.startsWith(redirect));
  return { code: to.searchParams.get("code"), redirect, id: values.client_id };
}

async function secrets() {
  const opened = await call("/", { body: new URLSearchParams({ code_from_app: await appCode() }) });
  const cookie = opened.headers.get("Set-Cookie").split(";")[0];
  const page = await (await call("/", { headers: { Cookie: cookie } })).text();
  const [google, things] = [...page.matchAll(/Client secret<input readonly value="([0-9a-f]{64})"/g)].map(m => m[1]);
  return { google, things, cookie, page };
}

const GOOGLE = "https://oauth-redirect.googleusercontent.com/r/my-project", THINGS = "https://c2c-ap.smartthings.com/oauth/callback";
const exchange = (l, secret, more = {}) => call("/token", { body: new URLSearchParams({ client_id: l.id, client_secret: secret, grant_type: "authorization_code", code: l.code, redirect_uri: l.redirect, ...more }) });

test("only the setup code lets the first phone in, and only once", async () => {
  assert.equal((await call("/app/join", { body: { code: "WRONG" } })).status, 403);
  assert.equal((await call("/app/status", { body: {} })).status, 401);
  assert.equal((await call("/app/status", { body: {}, token: "0".repeat(64) })).status, 401);
  const joined = await call("/app/join", { body: { code: "test-setup-code" } });
  ownerToken = (await joined.json()).token;
  assert.match(ownerToken, /^[0-9a-f]{64}$/);
  assert.equal((await call("/app/join", { body: { code: SETUP } })).status, 403);
  assert.deepEqual(await app("status"), { bulbs: [], services: [] });
});

test("a second phone joins with a code from the first, which works once", async () => {
  const code = await appCode();
  assert.match(code, /^[A-Z2-9]{4}-[A-Z2-9]{4}$/);
  const second = await call("/app/join", { body: { code: code.toLowerCase() } }), token = (await second.json()).token;
  assert.equal(second.status, 200);
  assert.equal((await call("/app/leave", { body: {}, token })).status, 200);
  assert.equal((await call("/app/status", { body: {}, token })).status, 401, "a phone that left stays out");
  assert.equal((await call("/app/status", { body: {}, token: ownerToken })).status, 200);
  assert.equal((await call("/app/join", { body: { code } })).status, 403);
});

test("guessing codes is stopped after six tries, also for the right code", async () => {
  const ip = "10.9.9.9";
  for (let i = 0; i < 6; i++) assert.match((await (await call("/app/join", { body: { code: "GUESS" + i }, ip })).json()).error, /wrong/);
  assert.match((await (await call("/app/join", { body: { code: await appCode() }, ip })).json()).error, /Too many/);
});

test("a bulb gets a key and comes online", async () => {
  assert.equal((await call("/app/bulb", { body: { id: "../../x" }, token: ownerToken })).status, 400);
  const given = await app("bulb", { id: "A1B2C3" });
  assert.equal(given.host, new URL(base).host);
  assert.deepEqual((await app("status")).bulbs, [{ id: "A1B2C3", name: "", version: "", online: false }]);
  bulb = await new Bulb("A1B2C3", given.key).connect();
  assert.deepEqual((await app("status")).bulbs, [{ id: "A1B2C3", name: "Bedroom", version: "1.2.0", online: true }]);
});

test("the line answers a ping by itself", async () => {
  const pong = new Promise(r => bulb.pong = r);
  bulb.socket.send("ping");
  assert.equal(await pong, "pong");
});

test("the line survives the relay falling asleep", async () => {
  for (let i = 0; i < 2; i++) {
    await mf.unsafeEvictDurableObject("relay", "Home", { name: "home" });
    assert.equal((await app("status")).bulbs[0].online, true);
    await bulb.say(bulb.state);
  }
  assert.equal(bulb.socket.readyState, 1);
});

test("strangers can neither take the bulb's place nor push it out", async () => {
  const thief = await new Bulb("A1B2C3", "ab".repeat(32)).knock();
  await thief.say({ hello: "aura-bulb" });
  assert.equal(await thief.closed, 4001);
  const plain = await new Bulb("A1B2C3", bulb.key).knock();
  plain.socket.send("{\"on\":false}");
  assert.equal(await plain.closed, 4001);
  const crowd = [];
  for (let i = 0; i < 8; i++) crowd.push(await new Bulb("A1B2C3", "cd".repeat(32)).knock());
  assert.equal(await crowd[0].closed, 4002);
  await wait(50);
  assert.ok(crowd.filter(c => c.socket.readyState === 1).length <= 4);
  assert.equal((await app("status")).bulbs[0].online, true);
  for (const c of crowd) c.hangUp();
  await assert.rejects(new Bulb("000001", bulb.key).knock(), /403/);
});

test("a recorded message is worth nothing, in the same or another connection", async () => {
  const id = "AAAA01", { key } = await app("bulb", { id });
  const one = await new Bulb(id, key).connect(), recorded = await one.say(one.state);
  one.socket.send(recorded);
  assert.equal(await one.closed, 4001);
  const two = await new Bulb(id, key).knock();
  two.socket.send(recorded);
  assert.equal(await two.closed, 4001);
  await app("forget", { bulb: id });
});

test("a new connection of the bulb replaces the old one, and a new key ends both", async () => {
  const id = "AAAA02", { key } = await app("bulb", { id });
  const one = await new Bulb(id, key).connect(), two = await new Bulb(id, key).connect();
  assert.equal(await one.closed, 4000);
  assert.equal((await app("status")).bulbs.find(b => b.id === id).online, true);
  await app("bulb", { id });
  assert.equal(await two.closed, 4000);
  const old = await new Bulb(id, key).knock();
  await old.say({ hello: "aura-bulb" });
  assert.equal(await old.closed, 4001);
  await app("forget", { bulb: id });
});

test("nobody is sent to a foreign address, and nothing is linked without a code", async () => {
  const ask = values => call("/authorize?" + new URLSearchParams({ client_id: "google-home", redirect_uri: GOOGLE, response_type: "code", state: "s", ...values }));
  const page = await ask({ state: "\"><script>alert(1)</script>" });
  assert.equal(page.status, 200);
  const words = await page.text();
  assert.ok(!words.includes("<script"));
  assert.match(words, /authorizing Google to see and control/);
  assert.match(page.headers.get("Content-Security-Policy"), /default-src 'none'/);
  for (const redirect_uri of ["https://evil.example/r/x", "http://oauth-redirect.googleusercontent.com/r/x", "https://oauth-redirect.googleusercontent.com.evil.example/r/x", THINGS, "x"]) {
    assert.equal((await ask({ redirect_uri })).status, 400, redirect_uri);
    const posted = await call("/authorize", { body: new URLSearchParams({ client_id: "google-home", redirect_uri, response_type: "code", code_from_app: await appCode() }) });
    assert.equal(posted.status, 400, redirect_uri);
  }
  const wrong = await call("/authorize", { body: new URLSearchParams({ client_id: "google-home", redirect_uri: GOOGLE, response_type: "code", code_from_app: "NOPE" }) });
  assert.equal(wrong.headers.get("Location"), null);
  assert.match(await wrong.text(), /wrong or no longer valid/);
});

test("Google links, finds the bulb and controls it", async () => {
  const { google } = await secrets(), l = await link("google", GOOGLE);
  assert.equal((await exchange(l, "bad")).status, 400);
  assert.equal((await exchange(l, google, { client_id: "smartthings" })).status, 400);
  const tokens = await (await exchange(l, google)).json();
  assert.equal(tokens.token_type, "Bearer");
  assert.equal((await exchange(l, google)).status, 400, "a code works once");
  const again = await (await call("/token", { body: new URLSearchParams({ grant_type: "refresh_token", refresh_token: tokens.refresh_token }), headers: { Authorization: "Basic " + btoa("google-home:" + google) } })).json();
  assert.ok(again.access_token && again.access_token !== tokens.access_token);

  const intent = async (name, payload, token = again.access_token) => {
    const answer = await call("/google", { token, body: { requestId: "r1", inputs: [{ intent: "action.devices." + name, payload }] } });
    return answer.status === 200 ? answer.json() : answer.status;
  };
  assert.equal(await intent("SYNC", undefined, "x"), 401);
  assert.equal(await intent("SYNC", undefined, tokens.refresh_token), 401);
  assert.equal(await intent("SYNC", undefined, ownerToken), 401);
  const { requestId, payload } = await intent("SYNC");
  assert.equal(requestId, "r1");
  const [device] = payload.devices;
  assert.equal(device.name.name, "Bedroom");
  assert.deepEqual(device.attributes.availableModes[0].settings.map(s => s.setting_name), ["none", "aurora", "own1"]);

  const query = async () => (await intent("QUERY", { devices: [{ id: "A1B2C3" }] })).payload.devices["A1B2C3"];
  assert.deepEqual(await query(), { online: true, status: "SUCCESS", on: true, brightness: 80, currentModeSettings: { effect: "none" }, color: { temperatureK: 4600 } });
  const run = async (...execution) => (await intent("EXECUTE", { commands: [{ devices: [{ id: "A1B2C3" }], execution: execution.map(([command, params]) => ({ command: "action.devices.commands." + command, params })) }] })).payload.commands[0];

  assert.equal((await run(["OnOff", { on: false }])).states.on, false);
  assert.equal(bulb.state.on, false);
  let done = await run(["ColorAbsolute", { color: { spectrumHSV: { hue: 240, saturation: 1, value: 1 } } }]);
  assert.deepEqual([done.status, done.states.on, done.states.brightness, done.states.color.spectrumHsv.hue], ["SUCCESS", true, 80, 240]);
  done = await run(["BrightnessAbsolute", { brightness: 25 }], ["OnOff", { on: true }]);
  assert.deepEqual([done.states.brightness, bulb.state.val, bulb.state.level], [25, 25, 80]);
  assert.equal((await run(["BrightnessRelative", { brightnessRelativePercent: 30 }])).states.brightness, 55);
  assert.equal((await run(["BrightnessAbsolute", { brightness: 0 }])).states.on, false);
  assert.equal((await run(["SetModes", { updateModeSettings: { effect: "own1" } }])).states.currentModeSettings.effect, "own1");
  done = await run(["ColorAbsolute", { color: { temperature: 2700 } }]);
  assert.deepEqual([done.states.color.temperatureK, bulb.state.warmth, bulb.state.mode], [2700, 100, "white"]);
  assert.equal((await run(["Reboot", {}])).errorCode, "functionNotSupported");

  bulb.deaf = true;
  assert.equal((await run(["OnOff", { on: true }])).errorCode, "deviceOffline");
  bulb.deaf = false;
  assert.equal((await app("status")).services[0].name, "Google Home");
  await intent("DISCONNECT");
  assert.equal(await intent("SYNC"), 401);
  assert.deepEqual((await app("status")).services, []);
});

test("SmartThings links, controls the bulb, and hears of changes made elsewhere", async () => {
  const { things, cookie, page } = await secrets();
  assert.ok(page.includes(base + "/smartthings"));
  const save = origin => call("/callback", { body: new URLSearchParams({ id: "st-id", secret: "st-secret" }), headers: { Cookie: cookie, Origin: origin } });
  assert.equal((await save("https://evil.example")).status, 403);
  assert.equal((await call("/callback", { body: new URLSearchParams({ id: "x" }), headers: { Origin: base } })).status, 403);
  assert.equal((await save(base)).status, 303);
  const { access_token: token } = await (await exchange(await link("smartthings", THINGS), things)).json();
  const send = async (interactionType, more, t = token) => (await call("/smartthings", { body: { headers: { schema: "st-schema", version: "1.0", interactionType, requestId: "q1" }, authentication: { tokenType: "Bearer", token: t }, ...more } })).json();
  assert.equal((await send("discoveryRequest", {}, "bad")).globalError.errorEnum, "TOKEN-EXPIRED");

  const found = await send("discoveryRequest");
  assert.deepEqual([found.headers.interactionType, found.headers.requestId], ["discoveryResponse", "q1"]);
  assert.deepEqual(found.devices.map(d => [d.externalDeviceId, d.friendlyName, d.deviceHandlerType]), [["A1B2C3", "Bedroom", "c2c-rgbw-color-bulb"]]);
  const device = { externalDeviceId: "A1B2C3" }, value = (answer, name) => answer.deviceState[0].states.find(s => s.attribute === name)?.value;
  assert.equal(value(await send("stateRefreshRequest", { devices: [device] }), "healthStatus"), "online");
  const run = (...commands) => send("commandRequest", { devices: [{ ...device, commands: commands.map(([capability, command, ...args]) => ({ component: "main", capability: "st." + capability, command, arguments: args })) }] });
  let answer = await run(["colorControl", "setColor", { hue: 50, saturation: 91 }], ["switchLevel", "setLevel", 40], ["switch", "on"]);
  assert.deepEqual([value(answer, "hue"), value(answer, "saturation"), value(answer, "level"), value(answer, "switch")], [50, 91, 40, "on"]);
  assert.deepEqual([bulb.state.hue, bulb.state.val], [180, 40]);
  answer = await run(["colorTemperature", "setColorTemperature", 6500]);
  assert.deepEqual([value(answer, "colorTemperature"), bulb.state.mode], [6500, "white"]);
  assert.equal((await run(["lock", "unlock"])).deviceState[0].deviceError[0].errorEnum, "CAPABILITY-NOT-SUPPORTED");
  assert.equal((await send("stateRefreshRequest", { devices: [{ externalDeviceId: "FFFFFF" }] })).deviceState[0].deviceError[0].errorEnum, "DEVICE-DELETED");

  const grant = urls => send("grantCallbackAccess", { callbackAuthentication: { grantType: "authorization_code", code: "one-time" }, callbackUrls: urls });
  told.length = 0;
  await grant({ oauthToken: "https://evil.example/oauth", stateCallback: "https://evil.example/state" });
  assert.equal(told.length, 0, "the secret never goes to a foreign address");
  await grant({ oauthToken: "https://c2c-ap.smartthings.com/oauth/token", stateCallback: "https://c2c-ap.smartthings.com/device/events" });
  assert.deepEqual(told[0].body.callbackAuthentication, { grantType: "authorization_code", code: "one-time", clientId: "st-id", clientSecret: "st-secret" });
  bulb.state.level = 12;
  await bulb.say(bulb.state);
  await wait(200);
  const push = told.at(-1).body;
  assert.equal(push.headers.interactionType, "stateCallback");
  assert.equal(push.authentication.token, "things-access-1");
  assert.equal(push.deviceState[0].states.find(s => s.attribute === "level").value, 12);
  const count = told.length;
  await bulb.say({ ...bulb.state });
  await wait(100);
  assert.equal(told.length, count, "nothing is sent when nothing changed");
  await send("integrationDeleted");
  assert.equal((await send("discoveryRequest")).globalError.errorEnum, "TOKEN-EXPIRED");
});

test("everything is answered while the bulb is off, and a forgotten bulb is gone", async () => {
  await bulb.hangUp();
  await wait(50);
  assert.equal((await app("status")).bulbs[0].online, false);
  assert.deepEqual((await app("forget", { bulb: "A1B2C3" })).bulbs, []);
  await assert.rejects(new Bulb("A1B2C3", bulb.key).knock(), /403/);
});

test("odd requests are refused without trouble", async () => {
  for (const [path, body, status] of [["/admin", undefined, 404], ["/app/join", "not json", 403], ["/app/join", undefined, 404], ["/google", "{", 401], ["/token", "", 400], ["/smartthings", "[]", 200], ["/bulb/A1B2C3", undefined, 400], ["/callback", "", 403]]) {
    assert.equal((await call(path, { body })).status, status, path);
  }
});
