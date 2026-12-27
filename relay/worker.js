// Aura's relay: lets Google Home and SmartThings reach bulbs that run Aura's own software.
//
// Each bulb keeps one line open to here. What travels over it is sealed with a key that only the bulb and this relay
// have, so it needs no certificates, which a bulb has no memory for. The relay can only change the light: the bulb
// refuses anything else from it. One Durable Object holds everything, because it all belongs to one home.
import { DurableObject } from "cloudflare:workers";

const MINUTE = 60_000, HOUR = 60 * MINUTE;
const CODE_LASTS = 10 * MINUTE, ACCESS_LASTS = 24 * HOUR, PAGE_LASTS = HOUR;
const COOLEST = 6500, WARMEST = 2700; // Kelvin at warmth 0 and 100
const LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // without I, O, 0 and 1

const SERVICES = {
  google: {
    name: "Google Home", client: "google-home",
    redirect: u => /^oauth-redirect(-sandbox)?\.googleusercontent\.com$/.test(u.hostname) && u.pathname.startsWith("/r/"),
  },
  smartthings: {
    name: "SmartThings", client: "smartthings",
    redirect: u => u.hostname.endsWith(".smartthings.com") && u.pathname === "/oauth/callback",
  },
};

const text = new TextEncoder();
const hex = bytes => Array.from(new Uint8Array(bytes), b => b.toString(16).padStart(2, "0")).join("");
const unhex = s => Uint8Array.from(s.match(/../g) ?? [], h => parseInt(h, 16));
const sha256 = async s => hex(await crypto.subtle.digest("SHA-256", text.encode(s)));
const random = bytes => crypto.getRandomValues(new Uint8Array(bytes));
const token = () => hex(random(32));
const newCode = () => Array.from(random(8), b => LETTERS[b % 32]).join("");
const plainCode = s => String(s ?? "").toUpperCase().replace(/[^A-Z0-9]/g, "");
const clamp = (n, low, high) => Math.min(high, Math.max(low, Math.round(n)));
const parse = s => { try { return JSON.parse(s); } catch { return null; } };

const json = (body, status = 200) => Response.json(body, { status, headers: { "Cache-Control": "no-store" } });

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const known = /^\/(app\/[a-z]+|authorize|token|google|smartthings|callback|bulb\/[0-9A-F]{6})?$/.test(url.pathname);
    if (!known) return new Response("Not found", { status: 404 });
    // Only a bulb may come without HTTPS, because it brings its own encryption.
    const secure = url.protocol === "https:" || url.hostname === "localhost" || url.hostname === "127.0.0.1";
    if (!secure && !url.pathname.startsWith("/bulb/")) return new Response("Use https", { status: 403 });
    if (Number(request.headers.get("Content-Length") ?? 0) > 100_000) return new Response("Too long", { status: 413 });
    return env.HOME.getByName("home").fetch(request);
  },
};

export class Home extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    ctx.blockConcurrencyWhile(async () => {
      this.sql.exec(`
        CREATE TABLE IF NOT EXISTS meta (name TEXT PRIMARY KEY, value TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS bulbs (id TEXT PRIMARY KEY, key TEXT NOT NULL, name TEXT NOT NULL DEFAULT '', version TEXT NOT NULL DEFAULT '',
          effects TEXT NOT NULL DEFAULT '{}', state TEXT, told INTEGER NOT NULL DEFAULT 0);
        CREATE TABLE IF NOT EXISTS grants (id INTEGER PRIMARY KEY AUTOINCREMENT, service TEXT NOT NULL, since INTEGER NOT NULL, callback TEXT);
        CREATE TABLE IF NOT EXISTS tokens (hash TEXT PRIMARY KEY, kind TEXT NOT NULL, grant_id INTEGER, detail TEXT, expires INTEGER);
        CREATE TABLE IF NOT EXISTS tries (ip TEXT NOT NULL, at INTEGER NOT NULL);
      `);
    });
    // Answers a bulb's "are you there" without waking this object up.
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
    this.lines = new Map();   // socket -> its keys and counters
    this.waiting = new Map(); // question number -> who waits for the answer
    this.asked = 0;
  }

  one(query, ...values) { return this.sql.exec(query, ...values).toArray()[0]; }
  all(query, ...values) { return this.sql.exec(query, ...values).toArray(); }
  meta(name) { return this.one("SELECT value FROM meta WHERE name = ?", name)?.value; }
  setMeta(name, value) { this.sql.exec("INSERT OR REPLACE INTO meta VALUES (?, ?)", name, value); }

  async fetch(request) {
    const url = new URL(request.url), at = url.pathname, post = request.method === "POST";
    try {
      if (at.startsWith("/bulb/")) return this.bulbArrives(request, url);
      if (at.startsWith("/app/")) return await this.app(request, at.slice(5));
      if (at === "/google" && post) return await this.google(request);
      if (at === "/smartthings" && post) return await this.smartThings(request);
      if (at === "/token" && post) return await this.giveTokens(request);
      if (at === "/authorize") return post ? await this.authorize(request) : this.askToAuthorize(url.searchParams);
      if (at === "/callback" && post) return await this.keepCallbackValues(request);
      if (at === "/") return post ? await this.openPage(request) : await this.page(request);
      return new Response("Not found", { status: 404 });
    } catch (e) {
      if (e instanceof Refusal) return e.answer;
      console.error(at, e.stack ?? String(e));
      return json({ error: "The relay had a problem." }, 500);
    }
  }

  // --- Codes and tokens. Only their hashes are kept, so nothing in the storage opens a door.

  async issue(kind, lasts, grant = null, detail = null) {
    const t = token();
    this.sql.exec("INSERT INTO tokens VALUES (?, ?, ?, ?, ?)", await sha256(t), kind, grant, detail, lasts ? Date.now() + lasts : null);
    return t;
  }

  async check(kind, t) {
    if (!t) return null;
    const row = this.one("SELECT * FROM tokens WHERE hash = ? AND kind = ?", await sha256(t), kind);
    return row && (!row.expires || row.expires > Date.now()) ? row : null;
  }

  /** Accepts a code from the app, or the setup code from the installation, each of them once. */
  async useCode(code, request, setupToo = false) {
    const ip = request.headers.get("CF-Connecting-IP") ?? "local", now = Date.now();
    this.sql.exec("DELETE FROM tries WHERE at < ?", now - CODE_LASTS);
    const { mine, everyone } = this.one("SELECT COUNT(*) FILTER (WHERE ip = ?) AS mine, COUNT(*) AS everyone FROM tries", ip);
    if (mine >= 6 || everyone >= 200) return "Too many wrong codes. Wait ten minutes and try again.";
    const hash = await sha256(plainCode(code));
    const row = this.one("DELETE FROM tokens WHERE hash = ? AND kind = 'code' RETURNING expires", hash);
    if (row && row.expires > now) return null;
    if (setupToo && this.env.SETUP_HASH && hash === this.env.SETUP_HASH && !this.meta("used " + hash)) {
      this.setMeta("used " + hash, String(now));
      return null;
    }
    this.sql.exec("INSERT INTO tries VALUES (?, ?)", ip, now);
    return "That code is wrong or no longer valid.";
  }

  // --- The Aura app

  async app(request, what) {
    if (request.method !== "POST") return new Response("Not found", { status: 404 });
    const body = parse(await request.text()) ?? {};
    if (what === "join") {
      const problem = await this.useCode(body.code, request, true);
      return problem ? json({ error: problem }, 403) : json({ token: await this.issue("owner", 0) });
    }
    if (!await this.check("owner", bearer(request))) return json({ error: "This phone isn't connected to the relay any more." }, 401);
    if (what === "status") return json(await this.status());
    if (what === "leave") {
      this.sql.exec("DELETE FROM tokens WHERE hash = ?", await sha256(bearer(request)));
      return json({});
    }
    if (what === "code") {
      this.sql.exec("DELETE FROM tokens WHERE expires < ?", Date.now());
      const code = newCode();
      this.sql.exec("INSERT INTO tokens VALUES (?, 'code', NULL, NULL, ?)", await sha256(code), Date.now() + CODE_LASTS);
      return json({ code: code.slice(0, 4) + "-" + code.slice(4), seconds: CODE_LASTS / 1000 });
    }
    if (what === "bulb") {
      if (!/^[0-9A-F]{6}$/.test(body.id ?? "")) return json({ error: "That is not an Aura bulb." }, 400);
      const key = token();
      this.sql.exec("INSERT INTO bulbs (id, key) VALUES (?, ?) ON CONFLICT (id) DO UPDATE SET key = excluded.key", body.id, key);
      this.hangUp(body.id, "new key");
      return json({ host: new URL(request.url).host, key });
    }
    if (what === "forget") {
      if (body.bulb) {
        this.sql.exec("DELETE FROM bulbs WHERE id = ?", String(body.bulb));
        this.hangUp(String(body.bulb), "forgotten");
      }
      if (body.service) this.endGrants("id = ?", Number(body.service));
      return json(await this.status());
    }
    return new Response("Not found", { status: 404 });
  }

  async status() {
    const bulbs = await Promise.all(this.all("SELECT id, name, version FROM bulbs ORDER BY id").map(async b => ({ ...b, online: !!await this.ask(b.id, { get: true }) })));
    return { bulbs, services: this.all("SELECT id, service, since FROM grants ORDER BY since").map(g => ({ ...g, name: SERVICES[g.service].name })) };
  }

  endGrants(where, value) {
    this.sql.exec(`DELETE FROM tokens WHERE grant_id IN (SELECT id FROM grants WHERE ${where})`, value);
    this.sql.exec(`DELETE FROM grants WHERE ${where}`, value);
  }

  // --- The line to a bulb: GET /bulb/<id>?n=<its random number>, then sealed messages both ways

  bulbArrives(request, url) {
    const id = url.pathname.slice(6), theirs = url.searchParams.get("n") ?? "";
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket" || !/^[0-9a-f]{32}$/.test(theirs)) return new Response("This is for bulbs", { status: 400 });
    if (!this.one("SELECT id FROM bulbs WHERE id = ?", id)) return new Response("Unknown bulb", { status: 403 });
    // Anyone can knock with a bulb's id, but only the bulb can go on. Those who don't are shown out as new ones come.
    const strangers = this.ctx.getWebSockets(id).filter(s => !this.line(s).up);
    for (const s of strangers.slice(0, Math.max(0, strangers.length - 3))) s.close(4002, "too slow");
    const [client, server] = Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(server, [id]);
    const line = { id, theirs, ours: hex(random(16)), up: false, received: 0, sent: 0 };
    server.serializeAttachment(line);
    this.lines.set(server, line);
    server.send(unhex(line.ours));
    return new Response(null, { status: 101, webSocket: client });
  }

  line(socket) {
    let line = this.lines.get(socket);
    if (!line) this.lines.set(socket, line = socket.deserializeAttachment() ?? { up: false });
    return line;
  }

  keep(socket, line) {
    const { id, theirs, ours, up, received, sent } = line;
    socket.serializeAttachment({ id, theirs, ours, up, received, sent });
  }

  /** One key for each direction, new for every connection because both sides add a random number. */
  keys(line) {
    return line.keys ??= (async () => {
      const row = this.one("SELECT key FROM bulbs WHERE id = ?", line.id);
      if (!row) throw new Error("unknown bulb");
      const secret = await crypto.subtle.importKey("raw", unhex(row.key), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
      const both = await crypto.subtle.sign("HMAC", secret, new Uint8Array([...text.encode("aura-link 1"), ...unhex(line.theirs), ...unhex(line.ours)]));
      const aes = (from, use) => crypto.subtle.importKey("raw", both.slice(from, from + 16), "AES-GCM", false, [use]);
      return { fromBulb: await aes(0, "decrypt"), toBulb: await aes(16, "encrypt") };
    })();
  }

  send(socket, message) {
    const line = this.line(socket), iv = counter(line.sent++);
    this.keep(socket, line); // Before it is used, so that no number is ever used twice.
    return line.sending = (line.sending ?? Promise.resolve()).then(async () => {
      const { toBulb } = await this.keys(line);
      socket.send(await crypto.subtle.encrypt({ name: "AES-GCM", iv }, toBulb, text.encode(JSON.stringify(message))));
    }).catch(() => {});
  }

  async webSocketMessage(socket, data) {
    const line = this.line(socket);
    if (typeof data === "string" || !line.id) return socket.close(4001, "not sealed");
    const iv = counter(line.received++);
    this.keep(socket, line);
    await (line.reading = (line.reading ?? Promise.resolve()).then(async () => {
      let message;
      try {
        const { fromBulb } = await this.keys(line);
        message = JSON.parse(new TextDecoder().decode(await crypto.subtle.decrypt({ name: "AES-GCM", iv }, fromBulb, data)));
      } catch {
        return socket.close(4001, "wrong key");
      }
      if (!line.up) {
        for (const old of this.ctx.getWebSockets(line.id)) if (old !== socket && this.line(old).up) old.close(4000, "replaced");
        line.up = true;
        this.keep(socket, line);
        await this.send(socket, { ready: true });
      }
      try { await this.heard(line.id, message, line); } catch (e) { console.error("bulb message:", e.message); }
    }));
  }

  webSocketClose(socket) {
    const line = this.line(socket);
    this.lines.delete(socket);
    // A bulb that comes straight back was never away for anyone else.
    if (line.up) return this.ctx.storage.setAlarm(Date.now() + MINUTE);
  }

  webSocketError(socket) { return this.webSocketClose(socket); }

  async alarm() {
    for (const { id, told } of this.all("SELECT id, told FROM bulbs")) if (told && !this.socketOf(id)) await this.tellSmartThings(id, null);
  }

  socketOf(id) { return this.ctx.getWebSockets(id).find(s => s.readyState === 1 && this.line(s).up); }

  hangUp(id, why) { for (const s of this.ctx.getWebSockets(id)) s.close(4000, why); }

  /** Something the bulb said by itself or as an answer. */
  async heard(id, message, line) {
    if (message.hello) {
      this.sql.exec("UPDATE bulbs SET version = ? WHERE id = ?", String(message.version ?? "").slice(0, 20), id);
      line.effects = {}; // Collected until the state ends the greeting, so nobody ever sees half a list.
    }
    if (message.options) this.sql.exec("UPDATE bulbs SET name = ? WHERE id = ?", String(message.options.name ?? "").slice(0, 60), id);
    const effect = message.effect?.id ?? message.gone?.effect;
    if (effect) {
      const effects = line.effects ?? parse(this.one("SELECT effects FROM bulbs WHERE id = ?", id)?.effects) ?? {};
      if (message.gone) delete effects[effect];
      else if (Object.keys(effects).length < 60) effects[String(effect).slice(0, 20)] = String(message.effect.name).slice(0, 40);
      if (!line.effects) this.sql.exec("UPDATE bulbs SET effects = ? WHERE id = ?", JSON.stringify(effects), id);
    }
    if (line.effects && message.on !== undefined && message.n === undefined) {
      this.sql.exec("UPDATE bulbs SET effects = ? WHERE id = ?", JSON.stringify(line.effects), id);
      line.effects = null;
    }
    if (typeof message.on === "boolean") {
      const { n, left, rest, error, ...state } = message, now = JSON.stringify(state);
      const before = this.one("SELECT state FROM bulbs WHERE id = ?", id)?.state;
      this.sql.exec("UPDATE bulbs SET state = ? WHERE id = ?", now, id);
      if (now !== before || !this.one("SELECT told FROM bulbs WHERE id = ?", id)?.told) this.ctx.waitUntil(this.tellSmartThings(id, state));
    }
    if (message.n !== undefined) this.waiting.get(message.n)?.(message);
  }

  /** Sends a bulb a request and waits for the light it then has. Returns null if it doesn't answer. */
  ask(id, request) {
    const socket = this.socketOf(id);
    if (!socket) return Promise.resolve(null);
    const n = this.asked = this.asked % 1e6 + 1;
    return new Promise(done => {
      const end = answer => { clearTimeout(timer); this.waiting.delete(n); done(answer?.on === undefined ? null : answer); };
      const timer = setTimeout(end, 2500);
      this.waiting.set(n, end);
      this.send(socket, { n, ...request });
    });
  }

  bulbs() { return this.all("SELECT * FROM bulbs ORDER BY id").map(b => ({ ...b, name: b.name || "Aura bulb", effects: parse(b.effects) ?? {}, state: parse(b.state) })); }

  // --- Signing in from Google or SmartThings (OAuth 2.0, authorization code)

  /** The service that asks, or a refusal. Never sends anyone to an address that isn't Google's or SmartThings' own. */
  asking(values) {
    const key = Object.keys(SERVICES).find(k => SERVICES[k].client === values.get("client_id"));
    let to = null;
    try { to = new URL(values.get("redirect_uri")); } catch { /* handled below */ }
    if (!key || to?.protocol !== "https:" || !SERVICES[key].redirect(to) || values.get("response_type") !== "code") {
      throw new Refusal(html("This link isn't right", "<p>Start again from the Google Home or SmartThings app.</p>", 400));
    }
    return { key, service: SERVICES[key], to };
  }

  askToAuthorize(values, problem = "") {
    const { key, service } = this.asking(values);
    const hidden = ["client_id", "redirect_uri", "response_type", "state", "scope"].map(n => `<input type="hidden" name="${n}" value="${safe(values.get(n) ?? "")}">`).join("");
    const whom = key === "google" ? "Google" : "SmartThings";
    return html(`Link Aura to ${whom}`, `
      <p>In Aura, open <b>Google Home and SmartThings</b> and tap <b>Get a code</b>. Then type it here.</p>
      <form method="post" action="/authorize">${hidden}${codeField(problem)}<button>Agree and link</button></form>
      <p class="soft">By linking, you are authorizing ${whom} to see and control your Aura bulbs. It gets their names, whether they
      are on, and their light. You can end this at any time in Aura.${key === "google" ? ' See <a href="https://policies.google.com/privacy">Google\'s Privacy Policy</a>.' : ""}</p>`);
  }

  async authorize(request) {
    const values = await form(request), { key, to } = this.asking(values);
    const problem = await this.useCode(values.get("code_from_app"), request);
    if (problem) return this.askToAuthorize(values, problem);
    to.searchParams.set("code", await this.issue("grant", CODE_LASTS, null, JSON.stringify([key, values.get("redirect_uri")])));
    if (values.get("state")) to.searchParams.set("state", values.get("state"));
    return new Response(null, { status: 302, headers: { Location: to.href, "Cache-Control": "no-store" } });
  }

  async giveTokens(request) {
    const values = await form(request);
    let id = values.get("client_id"), secret = values.get("client_secret");
    const basic = /^Basic (.+)$/i.exec(request.headers.get("Authorization") ?? "");
    if (basic) try { [id, secret] = atob(basic[1]).split(":").map(decodeURIComponent); } catch { /* refused below */ }
    const refuse = why => { console.log("token refused:", why); return json({ error: "invalid_grant" }, 400); };
    const key = Object.keys(SERVICES).find(k => SERVICES[k].client === id);
    if (!key || !secret || await sha256(secret) !== await sha256(this.secretOf(key))) return refuse("client");
    if (values.get("grant_type") === "authorization_code") {
      const row = await this.check("grant", values.get("code"));
      if (!row) return refuse("code");
      this.sql.exec("DELETE FROM tokens WHERE hash = ?", row.hash);
      const [forWhom, redirect] = parse(row.detail);
      if (forWhom !== key || (values.get("redirect_uri") ?? redirect) !== redirect) return refuse("mismatch");
      const grant = this.one("INSERT INTO grants (service, since) VALUES (?, ?) RETURNING id", key, Date.now()).id;
      return json({ token_type: "Bearer", access_token: await this.issue("access", ACCESS_LASTS, grant), refresh_token: await this.issue("refresh", 0, grant), expires_in: ACCESS_LASTS / 1000 });
    }
    if (values.get("grant_type") === "refresh_token") {
      const row = await this.check("refresh", values.get("refresh_token"));
      if (!row || this.one("SELECT service FROM grants WHERE id = ?", row.grant_id)?.service !== key) return refuse("refresh");
      this.sql.exec("DELETE FROM tokens WHERE expires < ?", Date.now());
      return json({ token_type: "Bearer", access_token: await this.issue("access", ACCESS_LASTS, row.grant_id), expires_in: ACCESS_LASTS / 1000 });
    }
    return refuse("type");
  }

  secretOf(key) {
    let secret = this.meta("secret " + key);
    if (!secret) this.setMeta("secret " + key, secret = token());
    return secret;
  }

  async granted(service, t) {
    const row = await this.check("access", t);
    return row && this.one("SELECT * FROM grants WHERE id = ? AND service = ?", row.grant_id, service);
  }

  // --- Google Home

  async google(request) {
    const grant = await this.granted("google", bearer(request));
    if (!grant) return json({ error: "invalid_token" }, 401);
    const { requestId, inputs } = parse(await request.text()) ?? {}, input = inputs?.[0] ?? {};
    const answer = payload => json({ requestId, payload });
    switch (input.intent) {
      case "action.devices.SYNC":
        return answer({ agentUserId: "aura-home", devices: this.bulbs().map(googleDevice) });
      case "action.devices.QUERY": {
        const states = await Promise.all((input.payload?.devices ?? []).map(async d => [d.id, googleState(await this.ask(d.id, { get: true }))]));
        return answer({ devices: Object.fromEntries(states) });
      }
      case "action.devices.EXECUTE": {
        const wanted = new Map();
        for (const c of input.payload?.commands ?? []) for (const d of c.devices ?? []) wanted.set(d.id, [...wanted.get(d.id) ?? [], ...c.execution ?? []]);
        const commands = await Promise.all([...wanted].map(async ([id, steps]) => {
          const change = this.combine(id, steps, fromGoogle);
          if (!change) return { ids: [id], status: "ERROR", errorCode: "functionNotSupported" };
          const state = await this.ask(id, change);
          if (state?.error) return { ids: [id], status: "ERROR", errorCode: "functionNotSupported" };
          return state ? { ids: [id], status: "SUCCESS", states: googleState(state) } : { ids: [id], status: "OFFLINE", errorCode: "deviceOffline" };
        }));
        return answer({ commands });
      }
      case "action.devices.DISCONNECT":
        this.endGrants("id = ?", grant.id);
        return json({});
    }
    return answer({ errorCode: "protocolError" });
  }

  /** Puts all steps for one bulb into one request, or null if one of them makes no sense. */
  combine(id, steps, translate) {
    const known = parse(this.one("SELECT state FROM bulbs WHERE id = ?", id)?.state) ?? {};
    let change = {};
    for (const step of steps) {
      const next = translate(step, { ...known, ...change, bright: change.bright ?? brightness(known) });
      if (!next) return null;
      change = { ...change, ...next };
    }
    return Object.keys(change).length ? change : null;
  }

  // --- SmartThings

  async smartThings(request) {
    const body = parse(await request.text()) ?? {}, type = body.headers?.interactionType ?? "";
    const answer = (what, more) => json({ headers: { schema: "st-schema", version: "1.0", interactionType: what, requestId: body.headers?.requestId }, ...more });
    const grant = await this.granted("smartthings", body.authentication?.token);
    if (!grant) return answer(type.replace(/Request$/, "Response"), { globalError: { errorEnum: "TOKEN-EXPIRED", detail: "The access token is not valid" } });
    switch (type) {
      case "discoveryRequest":
        return answer("discoveryResponse", { devices: this.bulbs().map(b => ({
          externalDeviceId: b.id, friendlyName: b.name, deviceHandlerType: "c2c-rgbw-color-bulb", deviceUniqueId: "aura-" + b.id,
          manufacturerInfo: { manufacturerName: "Aura", modelName: "Colour bulb", swVersion: b.version || "1" }, deviceContext: { categories: ["light"] },
        })) });
      case "stateRefreshRequest":
        return answer("stateRefreshResponse", { deviceState: await Promise.all((body.devices ?? []).map(async d => this.has(d.externalDeviceId)
          ? { externalDeviceId: d.externalDeviceId, states: thingsStates(await this.ask(d.externalDeviceId, { get: true })) } : deleted(d.externalDeviceId))) });
      case "commandRequest":
        return answer("commandResponse", { deviceState: await Promise.all((body.devices ?? []).map(async d => {
          const id = d.externalDeviceId;
          if (!this.has(id)) return deleted(id);
          const change = this.combine(id, d.commands ?? [], fromThings);
          if (!change) return { externalDeviceId: id, deviceError: [{ errorEnum: "CAPABILITY-NOT-SUPPORTED", detail: "The bulb can't do that" }] };
          return { externalDeviceId: id, states: thingsStates(await this.ask(id, change)) };
        })) });
      case "grantCallbackAccess":
        await this.startCallbacks(grant.id, body);
        return answer("grantCallbackAccess", {});
      case "integrationDeleted":
        this.endGrants("id = ?", grant.id);
        return answer("integrationDeleted", {});
    }
    return answer(type, { globalError: { errorEnum: "INVALID-INTERACTION-TYPE", detail: "Unknown request" } });
  }

  has(id) { return !!this.one("SELECT id FROM bulbs WHERE id = ?", id); }

  /** SmartThings hands over an address and a one-time code, so that changes made elsewhere show up there at once. */
  async startCallbacks(grant, body) {
    const urls = body.callbackUrls ?? {}, own = u => { try { const { protocol, hostname } = new URL(u); return protocol === "https:" && /\.(smartthings|samsungiotcloud)\.com$/.test(hostname); } catch { return false; } };
    if (!own(urls.oauthToken) || !own(urls.stateCallback)) return console.log("callback addresses not accepted");
    await this.callbackTokens(grant, urls, "accessTokenRequest", { grantType: "authorization_code", code: body.callbackAuthentication?.code });
  }

  async callbackTokens(grant, urls, type, proof) {
    const clientId = this.meta("things id"), clientSecret = this.meta("things secret");
    if (!clientId || !clientSecret) return null;
    const answer = await post(urls.oauthToken, { headers: heading(type), callbackAuthentication: { ...proof, clientId, clientSecret } });
    const got = parse(await answer.text())?.callbackAuthentication;
    if (!got?.accessToken) return console.log("SmartThings gave no callback token:", answer.status), null;
    const callback = { urls, access: got.accessToken, refresh: got.refreshToken ?? proof.refreshToken, until: Date.now() + (got.expiresIn ?? 86400) * 1000 - 5 * MINUTE };
    this.sql.exec("UPDATE grants SET callback = ? WHERE id = ?", JSON.stringify(callback), grant);
    return callback;
  }

  async tellSmartThings(id, state) {
    this.sql.exec("UPDATE bulbs SET told = ? WHERE id = ?", state ? 1 : 0, id);
    for (const g of this.all("SELECT id, callback FROM grants WHERE service = 'smartthings' AND callback IS NOT NULL")) try {
      let c = parse(g.callback);
      if (c.until < Date.now()) c = await this.callbackTokens(g.id, c.urls, "refreshAccessTokens", { grantType: "refresh_token", refreshToken: c.refresh });
      if (!c) continue;
      const timestamp = Date.now(), states = thingsStates(state).map(s => ({ ...s, timestamp }));
      const answer = await post(c.urls.stateCallback, { headers: heading("stateCallback"), authentication: { tokenType: "Bearer", token: c.access }, deviceState: [{ externalDeviceId: id, states }] });
      if (!answer.ok) console.log("SmartThings refused a state:", answer.status);
    } catch (e) { console.log("SmartThings could not be told:", e.message); }
  }

  // --- The page for a computer, with the values to paste into Google's and Samsung's own pages

  async page(request, problem = "") {
    if (!await this.check("page", cookie(request))) return html("Aura relay", `
      <p>This is where Google Home and SmartThings reach your Aura bulbs. In Aura, open <b>Google Home and SmartThings</b> and tap <b>Get a code</b>.</p>
      <form method="post" action="/">${codeField(problem)}<button>Open</button></form>`, problem ? 403 : 200);
    const base = new URL(request.url).origin;
    const value = (label, v) => `<label>${label}<input readonly value="${safe(v)}"></label>`;
    const values = (key, target, targetName) => value("Client ID", SERVICES[key].client) + `<details><summary>Show the client secret</summary>${value("Client secret", this.secretOf(key))}</details>` +
      value("Authorization URL", base + "/authorize") + value("Token URL", base + "/token") + value(targetName, base + target);
    return html("Values for linking", `
      <p>Copy these into the matching fields. Keep the secrets to yourself. This page closes by itself after an hour.</p>
      <h2>Google Home Developer Console</h2>${values("google", "/google", "Cloud fulfillment URL")}
      <h2>SmartThings</h2>${values("smartthings", "/smartthings", "Target URL (webhook)")}
      <h2>From SmartThings back to here</h2>
      <p>When you have registered it, SmartThings shows its own client ID and secret once. With them, changes you make in Aura show up in SmartThings at once.</p>
      <form method="post" action="/callback"><label>SmartThings client ID<input name="id" autocomplete="off" value="${safe(this.meta("things id") ?? "")}"></label>
      <label>SmartThings client secret<input name="secret" type="password" autocomplete="off" placeholder="${this.meta("things secret") ? "Saved" : ""}"></label><button>Save</button></form>`);
  }

  async openPage(request) {
    const problem = await this.useCode((await form(request)).get("code_from_app"), request);
    if (problem) return this.page(request, problem);
    return new Response(null, { status: 303, headers: { Location: "/", "Set-Cookie": `page=${await this.issue("page", PAGE_LASTS)}; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=3600` } });
  }

  async keepCallbackValues(request) {
    if (!await this.check("page", cookie(request)) || request.headers.get("Origin") !== new URL(request.url).origin) return new Response("Not allowed", { status: 403 });
    const values = await form(request), id = values.get("id")?.trim(), secret = values.get("secret")?.trim();
    if (id) this.setMeta("things id", id.slice(0, 200));
    if (secret) this.setMeta("things secret", secret.slice(0, 200));
    return new Response(null, { status: 303, headers: { Location: "/" } });
  }
}

class Refusal extends Error { constructor(answer) { super("refused"); this.answer = answer; } }

const bearer = request => /^Bearer (\S+)$/i.exec(request.headers.get("Authorization") ?? "")?.[1];
const cookie = request => /(?:^|;\s*)page=([0-9a-f]{64})/.exec(request.headers.get("Cookie") ?? "")?.[1];
const form = async request => new URLSearchParams(await request.text());
const post = (url, body) => fetch(url, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body), signal: AbortSignal.timeout(8000) });
const heading = interactionType => ({ schema: "st-schema", version: "1.0", interactionType, requestId: crypto.randomUUID() });

/** The number of a message in its direction, as AES-GCM wants it. It isn't sent, so a lost or repeated message is noticed. */
function counter(n) {
  const iv = new Uint8Array(12);
  new DataView(iv.buffer).setBigUint64(4, BigInt(n));
  return iv;
}

// --- Between the bulb's words and those of the two services

const kelvin = warmth => Math.round(COOLEST - (COOLEST - WARMEST) * warmth / 100);
const warmth = kelvin => clamp((COOLEST - kelvin) / (COOLEST - WARMEST) * 100, 0, 100);
const brightness = s => (s.mode === "colour" ? s.val : s.level) ?? 100;
const white = (k, now) => ({ on: true, mode: "white", day: false, warmth: warmth(k), bright: now.bright });
const colour = (hue, sat, now) => ({ on: true, mode: "colour", hue: clamp(hue, 0, 360) % 360, sat: clamp(sat, 0, 100), bright: now.bright });
const dim = level => level > 0 ? { on: true, bright: clamp(level, 1, 100) } : { on: false };

function googleDevice(b) {
  const setting = (id, name) => ({ setting_name: id, setting_values: [{ setting_synonym: [name], lang: "en" }] });
  const effects = Object.entries(b.effects);
  const device = {
    id: b.id, type: "action.devices.types.LIGHT", name: { name: b.name, defaultNames: ["Aura bulb"], nicknames: [b.name] }, willReportState: false,
    traits: ["action.devices.traits.OnOff", "action.devices.traits.Brightness", "action.devices.traits.ColorSetting"],
    attributes: { colorModel: "hsv", colorTemperatureRange: { temperatureMinK: WARMEST, temperatureMaxK: COOLEST } },
    deviceInfo: { manufacturer: "Aura", model: "Colour bulb", swVersion: b.version || "1" },
  };
  if (effects.length) {
    device.traits.push("action.devices.traits.Modes");
    device.attributes.availableModes = [{
      name: "effect", name_values: [{ name_synonym: ["effect", "light effect", "scene"], lang: "en" }], ordered: false,
      settings: [setting("none", "none"), ...effects.map(([id, name]) => setting(id, name))],
    }];
  }
  return device;
}

function googleState(s) {
  if (!s) return { online: false, status: "OFFLINE", errorCode: "deviceOffline" };
  return {
    online: true, status: "SUCCESS", on: s.on, brightness: brightness(s), currentModeSettings: { effect: s.mode === "scene" ? s.scene : "none" },
    color: s.mode === "white" ? { temperatureK: kelvin(s.warmth) } : { spectrumHsv: { hue: s.hue, saturation: s.sat / 100, value: 1 } },
  };
}

function fromGoogle({ command, params = {} }, now) {
  switch (command?.replace("action.devices.commands.", "")) {
    case "OnOff": return { on: !!params.on };
    case "BrightnessAbsolute": return dim(params.brightness);
    case "BrightnessRelative": return dim(Math.max(1, now.bright + (params.brightnessRelativePercent ?? (params.brightnessRelativeWeight ?? 0) * 10)));
    case "ColorAbsolute": {
      const c = params.color ?? {};
      if (c.temperature) return white(c.temperature, now);
      if (c.spectrumHSV) return colour(c.spectrumHSV.hue, c.spectrumHSV.saturation * 100, now);
      return null;
    }
    case "SetModes": {
      const effect = params.updateModeSettings?.effect;
      if (!effect) return null;
      return effect === "none" ? { on: true, mode: "white", bright: now.bright } : { on: true, mode: "scene", scene: effect };
    }
  }
  return null;
}

function thingsStates(s) {
  const state = (capability, attribute, value, unit) => ({ component: "main", capability: "st." + capability, attribute, value, ...unit && { unit } });
  if (!s) return [state("healthCheck", "healthStatus", "offline")];
  return [
    state("healthCheck", "healthStatus", "online"), state("switch", "switch", s.on ? "on" : "off"), state("switchLevel", "level", brightness(s), "%"),
    state("colorControl", "hue", Math.round(s.hue / 3.6 * 10) / 10), state("colorControl", "saturation", s.mode === "white" ? 0 : s.sat),
    state("colorTemperature", "colorTemperature", kelvin(s.warmth), "K"),
  ];
}

function fromThings({ capability, command, arguments: args = [] }, now) {
  switch (`${capability} ${command}`) {
    case "st.switch on": return { on: true };
    case "st.switch off": return { on: false };
    case "st.switchLevel setLevel": return dim(args[0]);
    case "st.colorControl setColor": return colour((args[0]?.hue ?? 0) * 3.6, args[0]?.saturation ?? 100, now);
    case "st.colorControl setHue": return colour(args[0] * 3.6, now.sat ?? 100, now);
    case "st.colorControl setSaturation": return colour(now.hue ?? 0, args[0], now);
    case "st.colorTemperature setColorTemperature": return white(args[0], now);
  }
  return null;
}

const deleted = externalDeviceId => ({ externalDeviceId, deviceError: [{ errorEnum: "DEVICE-DELETED", detail: "This bulb was removed in Aura" }] });

// --- Pages

const safe = s => String(s).replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`);
const codeField = problem => `${problem ? `<p class="problem" role="alert">${safe(problem)}</p>` : ""}<label>Code from Aura
  <input class="code" name="code_from_app" autocomplete="off" autocapitalize="characters" spellcheck="false" maxlength="12" placeholder="ABCD-EFGH" required autofocus></label>`;

const html = (title, body, status = 200) => new Response(`<!doctype html><html lang="en"><meta charset="utf-8">
<meta name="viewport" content="width=device-width"><meta name="robots" content="noindex"><title>${safe(title)}</title><style>
body{margin:0;min-height:100vh;background:radial-gradient(60rem 40rem at 50% -8rem,#6b522f 0,#2b2620 45%,#0c0d11 100%) #0c0d11 no-repeat;color:#f2f0ea;font:16px/1.5 system-ui,sans-serif}
main{max-width:27rem;margin:auto;padding:4rem 1.25rem}h1{font-size:1.7rem;margin:0 0 1rem;text-shadow:0 .4rem .7rem #0008}h2{font-size:1.1rem;margin:2rem 0 .5rem}
form{margin:1.2rem 0}label{display:block;margin:.8rem 0;color:#c2c4ce;font-size:.9rem}a{color:#ffc98a}.soft{color:#c2c4ce;font-size:.9rem}.problem{color:#ff9a8f}summary{cursor:pointer;color:#ffc98a}
input,button{box-sizing:border-box;width:100%;border:1px solid #fff2;border-radius:16px;padding:.8rem 1rem;font:inherit;color:#f2f0ea;background:#1b1d24;margin-top:.3rem;box-shadow:0 .8rem 1.2rem #0007}
input:focus{outline:2px solid #ffc98a}.code{font-size:1.5rem;letter-spacing:.2em;text-align:center;text-transform:uppercase}button{background:#ffc98a;color:#14151a;font-weight:600;cursor:pointer}
</style><main><h1>${safe(title)}</h1>${body}</main></html>`, {
  status, headers: {
    "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store", "Referrer-Policy": "no-referrer", "X-Content-Type-Options": "nosniff",
    "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'",
  },
});
