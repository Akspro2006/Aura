#include "bulb.h"

#include <stdio.h>
#include <string>
#include <string.h>

namespace {
const uint32_t QUICK_MS = 10000;       // A start shorter than this counts towards the five that open setup.
const uint8_t QUICK_STARTS = 5;
const uint32_t STEADY_MS = 180000;     // Running this long clears the crash count.
const uint8_t CRASH_LIMIT = 4;
const uint32_t TRUST_MS = 300000;      // Setup and updates are allowed this long after the power comes on.
const uint32_t SETUP_MS = 600000;      // Setup closes by itself if the bulb already has a network to go back to.
const uint32_t TRY_MS = 25000;
const uint32_t LINGER_MS = 15000;      // Time for the phone to hear that the bulb has joined.
const uint32_t RETRY_MS = 60000;
const uint32_t SAVE_MS = 3000;
const uint32_t TELL_MS = 80;
const uint32_t REMOTE_TELL_MS = 2000;  // The relay only needs to know where things settle.
const uint32_t TEST_MS = 60000;
const uint32_t UPDATE_STALL_MS = 20000;
const uint32_t MAX_UPDATE = 700 * 1024;

// Present in every build of this software, so an update file without the first part is refused. Aura reads the version.
const char MARK[] = "~aura-bulb-software " BULB_VERSION;
const uint8_t MARK_LENGTH = 19;

const char* const CHANNEL_NAMES[CHANNELS] = {"red", "green", "blue", "white", "warm"};
const char* const MODE_NAMES[] = {"white", "colour", "scene"};
const char* const DOES_NAMES[] = {"", "off", "on", "sunrise", "effect"};
const char* const WAKE_NAMES[] = {"last", "same", "bright"};

int find(const char* text, const char* const* names, int count) {
  for (int i = 0; text && i < count; i++) {
    if (!strcmp(text, names[i])) return i;
  }
  return -1;
}

/** Warmth of daylight-like white for a minute of the day: cool at noon, warm in the evening and at night. */
int daylightWarmth(int minute) {
  static const struct { int minute, warmth; } points[] = {{0, 95}, {330, 95}, {480, 40}, {600, 5}, {960, 5}, {1140, 45}, {1290, 85}, {1440, 95}};
  int i = 1;
  while (minute > points[i].minute) i++;
  const auto &a = points[i - 1], &b = points[i];
  return a.warmth + (b.warmth - a.warmth) * (minute - a.minute) / (b.minute - a.minute);
}

/** Reads a whole number if it is there. Returns false only when it is there but unusable. */
bool number(JsonObjectConst in, const char* key, int low, int high, int& out) {
  JsonVariantConst v = in[key];
  if (v.isNull()) return true;
  if (!v.is<int>()) return false;
  int n = v.as<int>();
  out = n < low ? low : n > high ? high : n;
  return true;
}

bool isHost(const char* s) {
  for (; *s; s++) {
    if (!((*s >= 'a' && *s <= 'z') || (*s >= '0' && *s <= '9') || *s == '.' || *s == '-' || *s == ':')) return false;
  }
  return true;
}

bool unhex(const char* s, uint8_t* out, size_t bytes) {
  if (!s || strlen(s) != 2 * bytes) return false;
  auto digit = [](char c) { return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : -1; };
  for (size_t i = 0; i < bytes; i++) {
    int a = digit(s[2 * i]), b = digit(s[2 * i + 1]);
    if (a < 0 || b < 0) return false;
    out[i] = static_cast<uint8_t>(a << 4 | b);
  }
  return true;
}

bool copyText(JsonVariantConst v, char* out, size_t space) {
  const char* s = v.as<const char*>();
  if (!s || strlen(s) >= space) return false;
  memset(out, 0, space);
  strcpy(out, s);
  return true;
}
}  // namespace

const uint8_t Bulb::PINS[PIN_COUNT] = {4, 5, 12, 13, 14};

Bulb::Bulb(Platform& platform, Flash& flash, uint32_t id, Line* line)
    : platform_(platform), boots_(flash, 0, 16), looks_(flash, 2, 32), configs_(flash, 4, 256),
      optionsSaved_(flash, 6, 256), ownSaved_(flash, 8, 512), linkSaved_(flash, 10, 128), ownersSaved_(flash, 12, 256), line_(line), link_(line), id_(id & 0xFFFFFF) {
  link_.who = this;
  link_.heard = [](void* who, char* text, size_t bytes) {
    JsonDocument doc;
    if (!deserializeJson(doc, static_cast<const char*>(text), bytes) && doc.is<JsonObject>()) static_cast<Bulb*>(who)->remoteCommand(doc.as<JsonObjectConst>());
  };
  memset(levels_, 0, sizeof levels_);
  snprintf(setupName_, sizeof setupName_, "Aura bulb %04X", static_cast<unsigned>(id_ & 0xFFFF));
}

void Bulb::begin(Reset why, uint32_t now) {
  now_ = bootAt_ = netAt_ = wifiSeen_ = now;
  boots_.load(&boot_, sizeof boot_);
  boot_.quick = why == Reset::PowerOn ? boot_.quick + 1 : 0;
  boot_.crashes = why == Reset::Crash ? boot_.crashes + 1 : 0;
  bool openSetup = boot_.quick >= QUICK_STARTS;
  bool safe = boot_.crashes >= CRASH_LIMIT;
  if (safe) boot_.crashes = CRASH_LIMIT;  // Stays put, so it cannot wrap around to zero.
  const uint8_t flicks = boot_.quick;
  if (openSetup) boot_.quick = 0;
  boots_.save(&boot_, sizeof boot_);
  quickOpen_ = boot_.quick > 0;
  crashOpen_ = boot_.crashes > 0;
  justPowered_ = why == Reset::PowerOn;

  configs_.load(&config_, sizeof config_);
  config_.ssid[sizeof config_.ssid - 1] = config_.pass[sizeof config_.pass - 1] = 0;
  looks_.load(&look_, sizeof look_);
  optionsSaved_.load(&options_, sizeof options_);
  options_.name[sizeof options_.name - 1] = 0;
  ownSaved_.load(&own_, sizeof own_);
  for (OwnEffect& e : own_.effect) e.name[sizeof e.name - 1] = 0;
  linkSaved_.load(&linkConfig_, sizeof linkConfig_);
  linkConfig_.host[sizeof linkConfig_.host - 1] = 0;
  ownersSaved_.load(&owners_, sizeof owners_);
  if (owners_.count > OWNERS) owners_ = Owners();
  if (!safe && isHost(linkConfig_.host)) link_.use(linkConfig_.host, linkConfig_.key, id_, BULB_VERSION);
  if (safe) look_ = Look();  // Something keeps crashing, so start as plainly as possible.
  if (why == Reset::PowerOn) {
    if (options_.wake != AS_BEFORE) look_.on = 1;  // The wall switch works like it does for any other bulb.
    bool bright = options_.wake == BRIGHT, night = false;
    if (options_.flick && flicks == 2) bright = true;
    if (options_.flick && flicks == 3) night = true, bright = false;
    if (bright || night) {
      look_ = Look();
      look_.level = night ? 1 : 100;
      look_.warmth = night ? 100 : 0;
    }
  }
  look_.tidy();
  showLook();
  setNet(openSetup || !config_.ssid[0] ? Net::Setup : Net::Normal, now);
}

void Bulb::setNet(Net net, uint32_t now) {
  if (net == Net::Trying || (net == Net::Normal && net_ == Net::Setup)) attempt_++;
  net_ = net;
  netAt_ = wifiSeen_ = now;
}

void Bulb::tick(uint32_t now, bool wifiUp) {
  now_ = now;
  uint32_t up = now - bootAt_;
  if (quickOpen_ && up >= QUICK_MS) {
    quickOpen_ = false;
    boot_.quick = 0;
    boots_.save(&boot_, sizeof boot_);
  }
  if (crashOpen_ && up >= STEADY_MS) {
    crashOpen_ = false;
    boot_.crashes = 0;
    boots_.save(&boot_, sizeof boot_);
  }
  if (up >= TRUST_MS) justPowered_ = false;  // Never set again, even after the clock wraps around.

  uint32_t inNet = now - netAt_;
  switch (net_) {
    case Net::Setup:
      if (config_.ssid[0] && inNet >= SETUP_MS) setNet(Net::Normal, now);
      break;
    case Net::Trying:
      if (wifiUp) {
        memcpy(config_.ssid, offer_.ssid, sizeof config_.ssid);
        memcpy(config_.pass, offer_.pass, sizeof config_.pass);
        bool saved = configs_.save(&config_, sizeof config_);
        setNet(Net::Linger, now);
        sayAll("wifi", saved ? "connected" : "connected, not saved");
      } else if (inNet >= TRY_MS) {
        setNet(Net::Setup, now);
        sayAll("wifi", "failed");
      }
      break;
    case Net::Linger:
      if (inNet >= LINGER_MS) setNet(Net::Normal, now);
      break;
    case Net::Normal:
      if (wifiUp) wifiSeen_ = now;
      if (now - wifiSeen_ >= RETRY_MS) {
        wifiSeen_ = now;
        attempt_++;
      }
      break;
  }

  followLink(net_ == Net::Normal && wifiUp && !updating());
  for (uint8_t c = 0; c <= REMOTE; c++) {
    if (clients_[c].open && clients_[c].greeting && c != updater_) greet(c);
  }
  runClock();
  if (rest_ != NOTHING && now - restAt_ >= restMs_) {
    if (rest_ == TURN_OFF) look_.on = 0;
    lookChanged();
    endRest();
  }

  if (untold_ && now - toldAt_ >= TELL_MS) {
    untold_ = false;
    toldAt_ = now;
    JsonDocument doc;
    fillState(doc);
    sendAll(doc, true);
  }
  if (unsaved_ && now - changedAt_ >= SAVE_MS && !updating()) saveChanges();
  if (testPin_ != NO_PIN && now - testAt_ >= TEST_MS) testPin_ = NO_PIN;
  if (updating() && now - updateAt_ >= UPDATE_STALL_MS) {
    uint8_t c = updater_;
    endUpdate("the update stopped arriving");
    platform_.close(c);
    gone(c);
  }
  if (restarting_ && now - restartAt_ >= 1000) {
    restarting_ = false;
    platform_.restart();
  }
}

void Bulb::changed(uint8_t what) {
  unsaved_ |= what;
  changedAt_ = now_;
}

/** Called once things have settled, so a moving slider or a pushy client does not wear out the flash. */
void Bulb::saveChanges() {
  if (unsaved_ & LOOK) looks_.save(&look_, sizeof look_);
  if (unsaved_ & OPTIONS) optionsSaved_.save(&options_, sizeof options_);
  if (unsaved_ & OWN) ownSaved_.save(&own_, sizeof own_);
  unsaved_ = 0;
}

void Bulb::showLook() {
  previewFor_ = NOBODY;
  light_.show(look_, patternOf(look_.scene), now_, hasWarm(), options_.fade * 100);
}

void Bulb::lookChanged() {
  showLook();
  changed(LOOK);
  untold_ = true;
}

// Effects

Pattern Bulb::patternOf(uint8_t scene) const {
  if (scene < EFFECT_COUNT) return EFFECTS[scene].pattern;
  uint8_t slot = scene - Look::OWN;
  return slot < OWN_EFFECTS && own_.effect[slot].used ? own_.effect[slot].pattern : EFFECTS[0].pattern;
}

void Bulb::nameScene(uint8_t scene, char out[16]) const {
  if (scene < EFFECT_COUNT) snprintf(out, 16, "%s", EFFECTS[scene].id);
  else snprintf(out, 16, "own%u", static_cast<unsigned>(scene - Look::OWN + 1));
}

int Bulb::findScene(const char* id) const {
  if (!id) return -1;
  for (int i = 0; i < EFFECT_COUNT; i++) {
    if (!strcmp(id, EFFECTS[i].id)) return i;
  }
  int slot = !strncmp(id, "own", 3) && id[3] && !id[4] ? id[3] - '1' : -1;
  return slot >= 0 && slot < OWN_EFFECTS && own_.effect[slot].used ? Look::OWN + slot : -1;
}

/** {"slot":1..8,"name":..,"motion":..,"step":..,"shades":[[hue,sat,val],..]}. Slot 0 only shows it; no shades deletes it. */
void Bulb::changeEffect(uint8_t client, JsonObjectConst in) {
  int slot = -1;
  if (!number(in, "slot", -1, 99, slot) || slot < 0 || slot > OWN_EFFECTS) return say(client, "error", "bad effect");
  OwnEffect next;
  if (in["shades"].isNull()) {
    if (slot == 0) return showLook();
    own_.effect[slot - 1] = next;
    JsonDocument doc;
    char id[16];
    nameScene(static_cast<uint8_t>(Look::OWN + slot - 1), id);
    doc["gone"]["effect"] = id;
    sendAll(doc);
    if (look_.scene == Look::OWN + slot - 1) {
      look_.scene = 0;
      lookChanged();
    }
    return changed(OWN);
  }
  JsonArrayConst shades = in["shades"];
  int motion = find(in["motion"].as<const char*>(), MOTION_NAMES, MOTIONS), step = 3000;
  bool ok = motion >= 0 && shades.size() >= 1 && shades.size() <= MAX_SHADES && number(in, "step", 200, 60000, step);
  if (slot > 0) ok = ok && copyText(in["name"], next.name, sizeof next.name) && next.name[0];
  if (!ok) return say(client, "error", "bad effect");
  next.used = 1;
  next.pattern.motion = static_cast<Motion>(motion);
  next.pattern.stepMs = static_cast<uint16_t>(step);
  next.pattern.count = 0;
  for (JsonVariantConst s : shades) {
    if (!s[0].is<int>() || !s[1].is<int>() || !s[2].is<int>()) return say(client, "error", "bad effect");
    auto within = [&](int i, int high) { int v = s[i].as<int>(); return v < 0 ? 0 : v > high ? high : v; };
    next.pattern.shades[next.pattern.count++] = {static_cast<uint16_t>(within(0, 359)), static_cast<uint8_t>(within(1, 100)), static_cast<uint8_t>(within(2, 100))};
  }
  if (slot == 0) {
    Look trial = look_;
    trial.on = 1;
    trial.mode = Mode::Scene;
    trial.scene = 255;
    trial.speed = 50;
    light_.show(trial, next.pattern, now_, hasWarm(), 300);
    previewFor_ = client;
    return;
  }
  own_.effect[slot - 1] = next;
  changed(OWN);
  JsonDocument doc;
  fillEffect(doc, static_cast<uint8_t>(Look::OWN + slot - 1));
  sendAll(doc);
  if (previewFor_ != NOBODY || look_.scene == Look::OWN + slot - 1) showLook();
}

void Bulb::setLive(uint8_t client, JsonArrayConst in) {
  if (in.size() != 3 || !in[0].is<int>() || !in[1].is<int>() || !in[2].is<int>()) return say(client, "error", "bad live");
  int h = in[0], s = in[1], v = in[2];
  if (h < 0 || h > 359 || s < 0 || s > 100 || v < 0 || v > 100) return say(client, "error", "bad live");
  light_.live({static_cast<uint16_t>(h), static_cast<uint8_t>(s), static_cast<uint8_t>(v)}, now_);
}

// Time, sleep timer and schedule

int32_t Bulb::localMinute() const {
  return static_cast<int32_t>((epoch_ + (now_ - epochAt_) / 1000) / 60) + options_.offset;
}

void Bulb::setClock(uint32_t epoch, uint32_t now) {
  now_ = now;
  epoch_ = epoch;
  epochAt_ = now;
  if (!hasClock_) minute_ = localMinute();  // Alarms from before the time was known are not caught up.
  hasClock_ = true;
  light_.daylight(daylightWarmth(localMinute() % 1440));
}

void Bulb::setTime(uint8_t client, JsonObjectConst in) {
  int offset = options_.offset;
  if (!in["epoch"].is<uint32_t>() || in["epoch"].as<uint32_t>() < 1700000000u || !number(in, "offset", -840, 840, offset)) {
    return say(client, "error", "bad time");
  }
  if (offset != options_.offset) {
    options_.offset = static_cast<int16_t>(offset);
    changed(OPTIONS);
  }
  setClock(in["epoch"].as<uint32_t>(), now_);
}

void Bulb::runClock() {
  if (!hasClock_) return;
  if (now_ - epochAt_ >= 3600000u) {  // Keeps this right when the chip's own counter starts again after 49 days.
    epoch_ += 3600;
    epochAt_ += 3600000u;
  }
  const int32_t m = localMinute(), ahead = m - minute_;
  if (ahead == 0) return;
  if (ahead > 0 && ahead <= 5) {
    for (int32_t k = minute_ + 1; k <= m; k++) {
      const int day = (k / 1440 + 3) % 7, minute = k % 1440;  // 1 January 1970 was a Thursday.
      for (Alarm& a : options_.alarms) {
        if (a.does && a.on && a.hour * 60 + a.minute == minute && (!a.days || a.days >> day & 1)) fire(a);
      }
    }
  }
  // A clock that was corrected backwards by a little must not run the same alarms twice.
  if (ahead > 0 || ahead < -5) minute_ = m;
  light_.daylight(daylightWarmth(m % 1440));
}

void Bulb::fire(Alarm& a) {
  if (!a.days) {
    a.on = 0;
    changed(OPTIONS);
    JsonDocument doc;
    fillAlarm(doc, static_cast<uint8_t>(&a - options_.alarms));
    sendAll(doc);
  }
  if (a.does == SUNRISE && look_.on && rest_ != TURN_OFF) return;  // Someone is already up.
  endRest();
  if (a.does == TURN_OFF) look_.on = 0;
  if (a.does == TURN_ON) look_.on = 1;
  if (a.does == PLAY) {
    look_.on = 1;
    look_.mode = Mode::Scene;
    look_.scene = a.scene;
    look_.level = a.level;
  }
  if (a.does == SUNRISE) {
    look_.on = 1;
    look_.mode = Mode::White;
    look_.level = a.level;
    look_.warmth = 20;
  }
  look_.tidy();
  lookChanged();
  if (a.does == SUNRISE) rest(SUNRISE, a.minutes * 60000u, false);
}

void Bulb::rest(Does kind, uint32_t ms, bool dim) {
  rest_ = kind;
  restAt_ = now_;
  restMs_ = ms;
  light_.ramp(kind == SUNRISE ? Ramp::Sunrise : dim ? Ramp::Sleep : Ramp::None, ms, now_);
  untold_ = true;
}

void Bulb::endRest() {
  if (rest_ == NOTHING) return;
  rest_ = NOTHING;
  light_.ramp(Ramp::None, 0, now_);
  untold_ = true;
}

void Bulb::setSleep(uint8_t client, JsonObjectConst in) {
  int minutes = -1;
  if (!number(in, "minutes", 0, 600, minutes) || minutes < 0) return say(client, "error", "bad sleep");
  endRest();
  if (minutes && look_.on) rest(TURN_OFF, minutes * 60000u, in["dim"] | false);
  untold_ = true;
}

/** {"slot":0..7,"on":..,"hour":..,"minute":..,"days":..,"does":..,"minutes":..,"level":..,"effect":..}. Only a slot deletes it. */
void Bulb::changeAlarm(uint8_t client, JsonObjectConst in) {
  int slot = -1;
  if (!number(in, "slot", -1, 99, slot) || slot < 0 || slot >= ALARMS) return say(client, "error", "bad alarm");
  JsonDocument doc;
  if (in["does"].isNull()) {
    options_.alarms[slot] = Alarm();
    doc["gone"]["alarm"] = slot;
  } else {
    int hour = -1, minute = -1, days = 0, minutes = 20, level = 100, does = find(in["does"].as<const char*>(), DOES_NAMES, DOES), scene = 0;
    bool ok = does > NOTHING && number(in, "hour", -1, 24, hour) && number(in, "minute", -1, 60, minute) && number(in, "days", 0, 127, days) &&
              number(in, "minutes", 1, 120, minutes) && number(in, "level", 1, 100, level) && hour >= 0 && hour < 24 && minute >= 0 && minute < 60;
    if (ok && does == PLAY) ok = (scene = findScene(in["effect"].as<const char*>())) >= 0;
    if (!ok) return say(client, "error", "bad alarm");
    Alarm& a = options_.alarms[slot];
    a.on = in["on"] | true;
    a.hour = static_cast<uint8_t>(hour);
    a.minute = static_cast<uint8_t>(minute);
    a.days = static_cast<uint8_t>(days);
    a.does = static_cast<uint8_t>(does);
    a.minutes = static_cast<uint8_t>(minutes);
    a.level = static_cast<uint8_t>(level);
    a.scene = static_cast<uint8_t>(scene);
    fillAlarm(doc, static_cast<uint8_t>(slot));
  }
  changed(OPTIONS);
  sendAll(doc);
}

void Bulb::changeOptions(uint8_t client, JsonObjectConst in) {
  Options next = options_;
  int fade = next.fade, wake = next.wake;
  bool ok = number(in, "fade", 1, 50, fade);
  if (!in["name"].isNull()) ok = ok && copyText(in["name"], next.name, sizeof next.name);
  if (!in["wake"].isNull()) ok = ok && (wake = find(in["wake"].as<const char*>(), WAKE_NAMES, WAKES)) >= 0;
  if (!in["flick"].isNull()) ok = ok && in["flick"].is<bool>();
  if (!ok) return say(client, "error", "bad options");
  next.flick = in["flick"] | (next.flick != 0);
  next.fade = static_cast<uint8_t>(fade);
  next.wake = static_cast<uint8_t>(wake);
  options_ = next;
  changed(OPTIONS);
  JsonDocument doc;
  fillOptions(doc);
  sendAll(doc);
}

const uint16_t* Bulb::levels(uint32_t now) {
  Duty duty = light_.step(now);
  for (uint16_t& l : levels_) l = 0;
  if (testPin_ != NO_PIN) {
    levels_[testPin_] = FULL / 4;
    return levels_;
  }
  for (int c = 0; c < CHANNELS; c++) {
    if (config_.pin[c] < PIN_COUNT) levels_[config_.pin[c]] = static_cast<uint16_t>(duty.ch[c] * FULL + 0.5f);
  }
  return levels_;
}

const char* Bulb::announcement() {
  snprintf(announcement_, sizeof announcement_, "{\"aura\":1,\"id\":\"%06X\",\"version\":\"%s\",\"setup\":%s}",
           static_cast<unsigned>(id_), BULB_VERSION, inSetup() ? "true" : "false");
  return announcement_;
}

// Talking to phones: one JSON object per line, both ways.

void Bulb::send(uint8_t client, JsonDocument& doc) {
  std::string text;
  serializeJson(doc, text);
  if (client == REMOTE) link_.send(text.data(), text.size());
  else platform_.send(client, text.c_str());
}

/** [state] is left out for phones that are still being greeted, because it ends their greeting. */
void Bulb::sendAll(JsonDocument& doc, bool state) {
  std::string text;
  serializeJson(doc, text);
  for (uint8_t c = 0; c < CLIENTS; c++) {
    if (clients_[c].open && c != updater_ && !(state && clients_[c].greeting)) platform_.send(c, text.c_str());
  }
  // The relay hears of names and effects. The state follows in followLink, and the rest is none of its business.
  if (clients_[REMOTE].open && (doc["options"].is<JsonObject>() || doc["effect"].is<JsonObject>() || doc["gone"]["effect"].is<const char*>())) link_.send(text.data(), text.size());
}

void Bulb::say(uint8_t client, const char* key, const char* value) {
  JsonDocument doc;
  doc[key] = value;
  send(client, doc);
}

void Bulb::sayAll(const char* key, const char* value) {
  JsonDocument doc;
  doc[key] = value;
  sendAll(doc);
}

void Bulb::fillState(JsonDocument& doc) const {
  doc["on"] = look_.on != 0;
  doc["mode"] = MODE_NAMES[static_cast<uint8_t>(look_.mode)];
  doc["level"] = look_.level;
  doc["warmth"] = look_.warmth;
  doc["hue"] = look_.hue;
  doc["sat"] = look_.sat;
  doc["val"] = look_.val;
  char scene[16];
  nameScene(look_.scene, scene);
  doc["scene"] = scene;
  doc["speed"] = look_.speed;
  doc["day"] = look_.day != 0;
  if (rest_ != NOTHING) {
    doc["rest"] = DOES_NAMES[rest_];
    uint32_t passed = now_ - restAt_;
    doc["left"] = passed < restMs_ ? (restMs_ - passed) / 1000 : 0;
  }
}

void Bulb::fillOptions(JsonDocument& doc) const {
  JsonObject o = doc["options"].to<JsonObject>();
  o["name"] = options_.name;
  o["wake"] = WAKE_NAMES[options_.wake < WAKES ? options_.wake : 0];
  o["flick"] = options_.flick != 0;
  o["fade"] = options_.fade;
}

void Bulb::fillAlarm(JsonDocument& doc, uint8_t slot) const {
  const Alarm& a = options_.alarms[slot];
  JsonObject o = doc["alarm"].to<JsonObject>();
  o["slot"] = slot;
  o["on"] = a.on != 0;
  o["hour"] = a.hour;
  o["minute"] = a.minute;
  o["days"] = a.days;
  o["does"] = DOES_NAMES[a.does < DOES ? a.does : 0];
  o["minutes"] = a.minutes;
  o["level"] = a.level;
  char scene[16];
  nameScene(a.scene, scene);
  o["effect"] = scene;
}

void Bulb::fillEffect(JsonDocument& doc, uint8_t scene) const {
  const bool builtIn = scene < EFFECT_COUNT;
  const Pattern p = patternOf(scene);
  char id[16];
  nameScene(scene, id);
  JsonObject e = doc["effect"].to<JsonObject>();
  e["id"] = id;
  e["name"] = builtIn ? EFFECTS[scene].name : own_.effect[scene - Look::OWN].name;
  e["group"] = builtIn ? EFFECTS[scene].group : "own";
  e["motion"] = MOTION_NAMES[static_cast<uint8_t>(p.motion) % MOTIONS];
  e["step"] = p.stepMs;
  JsonArray shades = e["shades"].to<JsonArray>();
  for (uint8_t i = 0; i < p.count && i < MAX_SHADES; i++) {
    JsonArray s = shades.add<JsonArray>();
    s.add(p.shades[i].hue);
    s.add(p.shades[i].sat);
    s.add(p.shades[i].val);
  }
}

/**
 * Tells a new phone everything it needs, one short line per call. Sending it all at once would make the light wait for
 * the network. The state comes last, so it means "that was all".
 */
void Bulb::greet(uint8_t client) {
  uint8_t& step = clients_[client].greeting;
  JsonDocument doc;
  int i = step++;
  const int own = 3 + EFFECT_COUNT, alarms = own + OWN_EFFECTS, state = alarms + ALARMS;
  while (i >= own && i < state && (i < alarms ? !own_.effect[i - own].used : client == REMOTE || !options_.alarms[i - alarms].does)) i = step++;
  if (i == 1) {
    char id[8];
    snprintf(id, sizeof id, "%06X", static_cast<unsigned>(id_));
    doc["hello"] = "aura-bulb";
    doc["api"] = 1;
    doc["id"] = id;
    doc["version"] = BULB_VERSION;
    doc["setup"] = inSetup();
    doc["link"] = linkConfig_.host;
    if (line_ && client != REMOTE) {
      char ask[33];
      for (int k = 0; k < 16; k++) snprintf(ask + 2 * k, 3, "%02x", clients_[client].ask[k]);
      doc["ask"] = ask;
      doc["owned"] = owners_.count > 0;
    }
  } else if (i == 2) {
    fillOptions(doc);
  } else if (i < own) {
    fillEffect(doc, static_cast<uint8_t>(i - 3));
  } else if (i < alarms) {
    fillEffect(doc, static_cast<uint8_t>(Look::OWN + i - own));
  } else if (i < state) {
    fillAlarm(doc, static_cast<uint8_t>(i - alarms));
  } else {
    fillState(doc);
    step = 0;
  }
  send(client, doc);
}

void Bulb::connected(uint8_t client, uint32_t now) {
  now_ = now;
  clients_[client].open = true;
  clients_[client].used = 0;
  clients_[client].owner = false;
  if (line_) line_->random(clients_[client].ask, sizeof clients_[client].ask);
  clients_[client].greeting = 1;
  greet(client);
}

void Bulb::gone(uint8_t client) {
  clients_[client].open = clients_[client].owner = false;
  if (scanFor_ == client) scanFor_ = NOBODY;
  if (testFor_ == client) testPin_ = NO_PIN;
  if (previewFor_ == client) showLook();
  if (updater_ == client) {
    updater_ = NOBODY;
    platform_.updateAbort();
  }
}

void Bulb::receive(uint8_t client, const uint8_t* data, size_t bytes, uint32_t now) {
  now_ = now;
  Client& c = clients_[client];
  for (size_t i = 0; i < bytes && c.open; i++) {
    if (updater_ == client) return updateBytes(data + i, bytes - i, now);
    char ch = static_cast<char>(data[i]);
    if (ch == '\r') continue;
    if (ch != '\n') {
      if (c.used < LINE - 1) {
        c.line[c.used++] = ch;
        continue;
      }
    } else if (c.used == 0) {
      continue;
    } else {
      c.line[c.used] = 0;
      JsonDocument doc;
      DeserializationError problem = deserializeJson(doc, static_cast<const char*>(c.line), c.used);
      c.used = 0;
      if (!problem && doc.is<JsonObject>()) {
        command(client, doc.as<JsonObjectConst>(), now);
        continue;
      }
    }
    // Anything else is not a phone talking. Closing at once also stops web pages from posting commands here.
    platform_.close(client);
    gone(client);
  }
}

void Bulb::command(uint8_t client, JsonObjectConst in, uint32_t now) {
  if (in["ping"].is<bool>()) return say(client, "pong", BULB_VERSION);
  if (in["get"].is<bool>()) {
    JsonDocument doc;
    fillState(doc);
    return send(client, doc);
  }
  if (!in["live"].isNull()) return setLive(client, in["live"]);
  if (!in["time"].isNull()) return setTime(client, in["time"]);
  if (!in["sleep"].isNull()) return setSleep(client, in["sleep"]);
  if (!in["alarm"].isNull()) return changeAlarm(client, in["alarm"]);
  if (!in["effect"].isNull()) return changeEffect(client, in["effect"]);
  if (!in["options"].isNull()) return changeOptions(client, in["options"]);
  if (!in["unlock"].isNull()) return unlock(client, in["unlock"]);
  if (!in["owner"].isNull()) return addOwner(client, in["owner"]);
  const bool guarded = !in["wifi"].isNull() || !in["scan"].isNull() || !in["wiring"].isNull() ||
                       !in["test"].isNull() || !in["update"].isNull() || !in["link"].isNull();
  if (!guarded) {
    changeLook(client, in);
    return;
  }
  if (!mayManage(client)) return say(client, "error", "locked");
  if (updating()) return say(client, "error", "busy");
  if (!in["link"].isNull()) return changeLink(client, in["link"]);
  if (net_ == Net::Setup) netAt_ = now;  // Someone is here, so keep setup open.
  if (!in["scan"].isNull()) {
    if (net_ == Net::Trying) return say(client, "error", "busy");
    scanFor_ = client;
    platform_.scan();
  } else if (!in["wifi"].isNull()) {
    offerWifi(client, in["wifi"], now);
  } else if (!in["test"].isNull()) {
    int pin = -1;
    if (!number(in, "test", -1, PIN_COUNT, pin) || pin >= PIN_COUNT) return say(client, "error", "bad test");
    testPin_ = pin < 0 ? NO_PIN : static_cast<uint8_t>(pin);
    testAt_ = now;
    testFor_ = client;
    say(client, "test", pin < 0 ? "off" : "on");
  } else if (!in["wiring"].isNull()) {
    rewire(client, in["wiring"]);
  } else {
    beginUpdate(client, in["update"], now);
  }
}

bool Bulb::refuse(uint8_t client, const char* why) {
  if (client != REMOTE) say(client, "error", why);
  return false;
}

bool Bulb::changeLook(uint8_t client, JsonObjectConst in) {
  Look next = look_;
  if (!in["on"].isNull()) {
    if (!in["on"].is<bool>()) return refuse(client, "bad on");
    next.on = in["on"].as<bool>();
  }
  if (!in["mode"].isNull()) {
    const char* mode = in["mode"].as<const char*>();
    int found = find(mode, MODE_NAMES, 3);
    if (found < 0) return refuse(client, "bad mode");
    next.mode = static_cast<Mode>(found);
  }
  if (!in["scene"].isNull()) {
    int found = findScene(in["scene"].as<const char*>());
    if (found < 0) return refuse(client, "bad scene");
    next.scene = static_cast<uint8_t>(found);
  }
  if (!in["day"].isNull()) {
    if (!in["day"].is<bool>()) return refuse(client, "bad day");
    next.day = in["day"].as<bool>();
  }
  int bright = 0, level = next.level, warmth = next.warmth, hue = next.hue, sat = next.sat, val = next.val, speed = next.speed;
  if (!number(in, "level", 1, 100, level) || !number(in, "warmth", 0, 100, warmth) || !number(in, "hue", 0, 359, hue) ||
      !number(in, "sat", 0, 100, sat) || !number(in, "val", 1, 100, val) || !number(in, "speed", 1, 100, speed) || !number(in, "bright", 1, 100, bright)) {
    return refuse(client, "bad number");
  }
  if (bright) (next.mode == Mode::Colour ? val : level) = bright;  // For those who don't care which mode it is in.
  next.level = static_cast<uint8_t>(level);
  next.warmth = static_cast<uint8_t>(warmth);
  next.hue = static_cast<uint16_t>(hue);
  next.sat = static_cast<uint8_t>(sat);
  next.val = static_cast<uint8_t>(val);
  next.speed = static_cast<uint8_t>(speed);
  untold_ = true;
  if (next == look_ && previewFor_ == NOBODY && rest_ != SUNRISE) return true;
  look_ = next;
  // Taking over ends a sunrise, and switching off ends a sleep timer. Dimming during a sleep timer keeps it running.
  if (rest_ == SUNRISE || !look_.on) endRest();
  lookChanged();
  return true;
}

// Owners: phones that may update and set up this bulb without the wall switch

/**
 * {"owner":"64 hex digits"} makes a phone an owner. The first one to ask becomes it, which Aura does as soon as it
 * connects. After that it takes an owner or the wall switch, so a lost phone or a fault in one of them locks nobody out.
 */
void Bulb::addOwner(uint8_t client, const char* hex) {
  uint8_t key[32];
  if (!line_ || !unhex(hex, key, sizeof key)) return say(client, "error", "bad owner");
  if (owners_.count && !mayManage(client)) return say(client, "error", "locked");
  bool known = false;
  for (uint8_t i = 0; i < owners_.count; i++) known |= !memcmp(owners_.key[i], key, sizeof key);
  if (!known) {
    Owners next = owners_;
    if (next.count == OWNERS) {  // The oldest makes room.
      memmove(next.key[0], next.key[1], sizeof next.key - sizeof next.key[0]);
      next.count--;
    }
    memcpy(next.key[next.count++], key, sizeof key);
    if (!ownersSaved_.save(&next, sizeof next)) return say(client, "error", "not saved");
    owners_ = next;
  }
  clients_[client].owner = true;
  say(client, "owner", "saved");
}

/** {"unlock":"64 hex digits"}: HMAC-SHA256 of the number from the greeting, made with an owner's key. */
void Bulb::unlock(uint8_t client, const char* hex) {
  uint8_t given[32], right[32], text[12 + 16];
  bool ok = false;
  if (line_ && unhex(hex, given, sizeof given)) {
    memcpy(text, "aura-owner 1", 12);
    memcpy(text + 12, clients_[client].ask, 16);
    for (uint8_t i = 0; i < owners_.count; i++) {
      line_->hmac(owners_.key[i], text, sizeof text, right);
      uint8_t wrong = 0;
      for (int k = 0; k < 32; k++) wrong |= given[k] ^ right[k];
      ok |= wrong == 0;
    }
  }
  if (!ok) return say(client, "error", "locked");
  clients_[client].owner = true;
  say(client, "unlock", "ok");
}

// The relay, for Google Home and SmartThings

/** {"link":{"host":"..","key":"64 hex digits"}} connects this bulb to a relay, and {"link":{}} ends that. */
void Bulb::changeLink(uint8_t client, JsonObjectConst in) {
  LinkConfig next;
  if (!in["host"].isNull() && !(copyText(in["host"], next.host, sizeof next.host) && isHost(next.host) && unhex(in["key"], next.key, sizeof next.key))) {
    return say(client, "error", "bad link");
  }
  if (!linkSaved_.save(&next, sizeof next)) return say(client, "error", "not saved");
  linkConfig_ = next;
  clients_[REMOTE].open = false;
  link_.use(next.host, next.key, id_, BULB_VERSION);
  say(client, "link", next.host);
}

void Bulb::followLink(bool online) {
  link_.tick(now_, online);
  Client& remote = clients_[REMOTE];
  if (remote.open != link_.up()) {
    remote.open = link_.up();
    remote.greeting = remote.open;
    remoteLook_ = look_;
    remoteAt_ = now_;
  }
  if (!remote.open || remote.greeting || look_ == remoteLook_ || now_ - remoteAt_ < REMOTE_TELL_MS) return;
  remoteLook_ = look_;
  remoteAt_ = now_;
  JsonDocument doc;
  fillState(doc);
  send(REMOTE, doc);
}

/** The relay is on the internet, so it can look and change the light, and nothing else exists for it. */
void Bulb::remoteCommand(JsonObjectConst in) {
  JsonDocument doc;
  if (!in["get"].is<bool>() && !changeLook(REMOTE, in)) doc["error"] = "not possible";
  fillState(doc);
  if (in["n"].is<uint32_t>()) doc["n"] = in["n"].as<uint32_t>();
  remoteLook_ = look_;
  remoteAt_ = now_;
  send(REMOTE, doc);
}

void Bulb::offerWifi(uint8_t client, JsonObjectConst in, uint32_t now) {
  if (net_ != Net::Setup) return say(client, "error", net_ == Net::Trying ? "busy" : "not in setup");
  Config next;
  bool ok = copyText(in["ssid"], next.ssid, sizeof next.ssid) && next.ssid[0];
  if (ok && !in["pass"].isNull()) ok = copyText(in["pass"], next.pass, sizeof next.pass);
  size_t length = strlen(next.pass);
  if (!ok || (length > 0 && length < 8)) return say(client, "error", "bad wifi");
  offer_ = next;
  setNet(Net::Trying, now);
  sayAll("wifi", "trying");
}

void Bulb::scanned(const Network* list, int count) {
  if (scanFor_ == NOBODY) return;
  JsonDocument doc;
  JsonArray out = doc["networks"].to<JsonArray>();
  for (int i = 0; i < count && out.size() < 20; i++) {
    bool repeat = !list[i].ssid[0];
    for (int j = 0; j < i && !repeat; j++) repeat = !strcmp(list[i].ssid, list[j].ssid);
    if (repeat) continue;
    JsonObject n = out.add<JsonObject>();
    n["ssid"] = list[i].ssid;
    n["rssi"] = list[i].rssi;
    n["open"] = list[i].open;
  }
  uint8_t c = scanFor_;
  scanFor_ = NOBODY;
  send(c, doc);
}

void Bulb::rewire(uint8_t client, JsonObjectConst in) {
  Config next = config_;
  uint8_t taken = 0;
  for (int c = 0; c < CHANNELS; c++) {
    int pin = -1;
    if (!number(in, CHANNEL_NAMES[c], -1, PIN_COUNT, pin) || pin >= PIN_COUNT) return say(client, "error", "bad wiring");
    if (pin >= 0) {
      if (taken & 1 << pin) return say(client, "error", "bad wiring");
      taken |= 1 << pin;
    }
    next.pin[c] = pin < 0 ? NO_PIN : static_cast<uint8_t>(pin);
  }
  if (!taken) return say(client, "error", "bad wiring");
  if (!configs_.save(&next, sizeof next)) return say(client, "error", "not saved");
  config_ = next;
  testPin_ = NO_PIN;
  showLook();
  say(client, "wiring", "saved");
  untold_ = true;
}

// Updates: {"update":{"size":..,"md5":".."}}, then exactly that many raw bytes on the same connection.

void Bulb::beginUpdate(uint8_t client, JsonObjectConst in, uint32_t now) {
  if (restarting_ || net_ == Net::Trying) return say(client, "error", "busy");
  uint32_t size = in["size"].is<uint32_t>() ? in["size"].as<uint32_t>() : 0;
  const char* md5 = in["md5"].as<const char*>();
  if (size < 4096 || size > MAX_UPDATE || !md5 || strlen(md5) != 32) return say(client, "error", "bad update");
  if (!platform_.updateBegin(size, md5)) return say(client, "error", "no room for the update");
  updater_ = client;
  updateLeft_ = size;
  updateAt_ = now;
  markAt_ = 0;
  marked_ = false;
  firstByte_ = true;
  say(client, "update", "ready");
}

void Bulb::updateBytes(const uint8_t* data, size_t bytes, uint32_t now) {
  updateAt_ = now;
  if (firstByte_ && data[0] != 0xE9) return endUpdate("this is not bulb software");
  firstByte_ = false;
  if (bytes > updateLeft_) return endUpdate("the update is too long");
  for (size_t i = 0; i < bytes && !marked_; i++) {
    // The marker's first character appears nowhere else in it, so this simple search cannot miss it.
    markAt_ = data[i] == static_cast<uint8_t>(MARK[markAt_]) ? markAt_ + 1 : data[i] == static_cast<uint8_t>(MARK[0]) ? 1 : 0;
    if (markAt_ == MARK_LENGTH) marked_ = true;
  }
  if (!platform_.updateWrite(data, bytes)) return endUpdate("the update could not be stored");
  updateLeft_ -= static_cast<uint32_t>(bytes);
  if (updateLeft_) return;
  if (!marked_) return endUpdate("this is not bulb software");
  if (!platform_.updateEnd()) return endUpdate("the update arrived damaged");
  uint8_t c = updater_;
  updater_ = NOBODY;
  saveChanges();
  restarting_ = true;
  restartAt_ = now;
  say(c, "update", "done");
}

void Bulb::endUpdate(const char* problem) {
  uint8_t c = updater_;
  updater_ = NOBODY;
  platform_.updateAbort();
  say(c, "error", problem);
  // The rest of the file may still be on its way, and must not be read as commands.
  platform_.close(c);
  gone(c);
}
