// The real bulb software (sim.exe) and the real relay, talking to each other on this PC.
//   npm install, then: AURA_SIM=<path of sim.exe> npm run test:bulb
import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import { spawn } from "node:child_process";
import { createHash } from "node:crypto";
import { rmSync } from "node:fs";
import net from "node:net";
import os from "node:os";

const { Miniflare, convertV4MiniflareOptions } = createRequire((process.env.MODULES ?? process.cwd()) + "/x.js")("miniflare");
const PORT = 7793, FLASH = os.tmpdir() + "/aura-link-test.flash", SETUP = "TESTSETUPCODE";
const wait = ms => new Promise(r => setTimeout(r, ms));
const until = async (what, ask, ms = 15000) => { for (const end = Date.now() + ms; Date.now() < end; await wait(150)) { const v = await ask(); if (v) return v; } throw new Error("never happened: " + what); };
let mf, base, owner, google, sim;

const start = () => { sim = spawn(process.env.AURA_SIM, ["--port", String(PORT), "--flash", FLASH, "--home"]); sim.log = ""; sim.stdout.on("data", d => sim.log += d); return until("simulator", () => sim.log.includes("ready")); };
const call = (path, body, token, type) => fetch(base + path, { method: "POST", redirect: "manual", body: typeof body === "string" ? body : JSON.stringify(body), headers: { ...token && { Authorization: "Bearer " + token }, ...type && { "Content-Type": type } } });
const app = async (what, body = {}) => (await call("/app/" + what, body, owner)).json();

/** What a phone on the same Wi-Fi sees and says. */
async function phone(...lines) {
  const socket = net.connect(PORT, "127.0.0.1"), said = []; let rest = "";
  socket.on("data", d => { const all = (rest + d).split("\n"); rest = all.pop(); said.push(...all.map(l => JSON.parse(l))); });
  await until("greeting", () => said.some(m => "on" in m));
  for (const l of lines) socket.write(JSON.stringify(l) + "\n");
  await wait(300);
  socket.end();
  return { hello: said[0], light: said.filter(m => "on" in m).at(-1), said };
}

const intent = async (name, payload) => (await (await call("/google", { requestId: "r", inputs: [{ intent: "action.devices." + name, payload }] }, google)).json()).payload;
const run = async (command, params) => (await intent("EXECUTE", { commands: [{ devices: [{ id: "0051A1" }], execution: [{ command: "action.devices.commands." + command, params }] }] })).commands[0];

before(async () => {
  rmSync(FLASH, { force: true });
  mf = new Miniflare(convertV4MiniflareOptions({
    name: "relay", modules: true, scriptPath: fileURLToPath(new URL(process.env.WORKER ?? "../worker.js", import.meta.url)), compatibilityDate: "2026-12-01",
    durableObjects: { HOME: { className: "Home", useSQLite: true } }, bindings: { SETUP_HASH: createHash("sha256").update(SETUP).digest("hex") },
  }));
  base = (await mf.ready).origin;
  await start();
  sim.kill(); // It has joined the Wi-Fi now. From here on it is a bulb in use, switched on a moment ago.
  await wait(300);
  await start();
  owner = (await (await call("/app/join", { code: SETUP })).json()).token;
  // Signs in as Google does.
  const code = async () => (await app("code")).code, form = v => new URLSearchParams(v).toString(), FORM = "application/x-www-form-urlencoded";
  const page = await call("/", form({ code_from_app: await code() }), null, FORM);
  const secret = /Client secret<input readonly value="([0-9a-f]{64})"/.exec(await (await fetch(base, { headers: { Cookie: page.headers.get("Set-Cookie").split(";")[0] } })).text())[1];
  const redirect_uri = "https://oauth-redirect.googleusercontent.com/r/p";
  const back = await call("/authorize", form({ client_id: "google-home", redirect_uri, response_type: "code", code_from_app: await code() }), null, FORM);
  google = (await (await call("/token", form({ client_id: "google-home", client_secret: secret, grant_type: "authorization_code", redirect_uri, code: new URL(back.headers.get("Location")).searchParams.get("code") }), null, FORM)).json()).access_token;
});
after(async () => { sim?.kill(); await mf?.dispose(); rmSync(FLASH, { force: true }); });

const online = async () => (await app("status")).bulbs.some(b => b.online);

test("the bulb links itself and Google sees it", async () => {
  const { host, key } = await app("bulb", { id: "0051A1" });
  const { said } = await phone({ options: { name: "Bedroom" } }, { link: { host, key } });
  assert.ok(said.some(m => m.link === host), JSON.stringify(said.at(-1)));
  await until("online", online);
  const device = await until("whole list", async () => (await intent("SYNC")).devices.find(d => d.attributes.availableModes), 5000);
  assert.equal(device.name.name, "Bedroom");
  assert.equal(device.deviceInfo.swVersion, "1.3.0");
  assert.equal(device.attributes.availableModes[0].settings.length, 24);
});

test("what Google asks for is what the bulb does", async () => {
  assert.deepEqual((await run("ColorAbsolute", { color: { spectrumHSV: { hue: 120, saturation: 1, value: 1 } } })).states.color.spectrumHsv.hue, 120);
  assert.equal((await run("BrightnessAbsolute", { brightness: 33 })).states.brightness, 33);
  let { light } = await phone();
  assert.deepEqual([light.on, light.mode, light.hue, light.val], [true, "colour", 120, 33]);
  assert.equal((await run("SetModes", { updateModeSettings: { effect: "aurora" } })).states.currentModeSettings.effect, "aurora");
  assert.equal((await run("SetModes", { updateModeSettings: { effect: "gone" } })).errorCode, "functionNotSupported");
  assert.equal((await run("OnOff", { on: false })).states.on, false);
  ({ light } = await phone());
  assert.deepEqual([light.on, light.scene], [false, "aurora"]);
});

test("a change on the phone reaches Google", async () => {
  await phone({ on: true, mode: "white", level: 21, warmth: 0 });
  const [state] = Object.values((await intent("QUERY", { devices: [{ id: "0051A1" }] })).devices);
  assert.deepEqual([state.on, state.brightness, state.color.temperatureK], [true, 21, 6500]);
});

test("it answers quickly, also after the relay slept", async () => {
  await mf.unsafeEvictDurableObject("relay", "Home", { name: "home" });
  const from = Date.now();
  for (let i = 1; i <= 20; i++) assert.equal((await run("BrightnessAbsolute", { brightness: i * 5 })).states.brightness, i * 5);
  assert.ok(Date.now() - from < 4000, `${Date.now() - from} ms`);
});

test("it comes back after the wall switch was off", async () => {
  sim.kill();
  await wait(300);
  assert.equal((await run("OnOff", { on: true })).errorCode, "deviceOffline");
  await start();
  await until("online again", online);
  assert.equal((await run("OnOff", { on: false })).states.on, false);
});

test("a bulb that was removed stays out", async () => {
  await app("forget", { bulb: "0051A1" });
  await until("line down", () => sim.log.includes("link is down"));
  await wait(5000);
  assert.deepEqual((await app("status")).bulbs, []);
  assert.deepEqual((await intent("SYNC")).devices, []);
});
