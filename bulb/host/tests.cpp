// Runs the bulb's real logic on a PC with pretend flash, Wi-Fi and phones.
#include <math.h>
#include <stdio.h>
#include <chrono>
#include <memory>
#include <random>

#include "fakes.h"
#include "pcline.h"

static int failures = 0, checks = 0;
#define CHECK(x) (checks++, (x) ? (void)0 : (void)(failures++ < 25 && printf("    line %d: %s\n", __LINE__, #x)))

struct Rig {
  FakeFlash flash;
  FakeChip chip;
  std::unique_ptr<Bulb> bulb;
  uint32_t now = 1000;
  bool wifi = false;

  explicit Rig(uint8_t fill = 0xFF) : flash(fill) {}
  Bulb& boot(Reset why = Reset::PowerOn, uint32_t at = 1000) {
    now = at;
    for (auto& s : chip.said) s.clear();
    bulb.reset(new Bulb(chip, flash, 0xABC123));
    bulb->begin(why, now);
    return *bulb;
  }
  void run(uint32_t ms, uint32_t step = 50) {
    for (uint32_t t = 0; t < ms; t += step) bulb->tick(now += step, wifi && bulb->station());
  }
  /** Connects a phone and lets the bulb finish its greeting. */
  void join(uint8_t c = 0) {
    bulb->connected(c, now);
    for (int i = 0; i < 60; i++) bulb->tick(now, wifi && bulb->station());
  }
  void say(const std::string& line, uint8_t c = 0) {
    std::string text = line + "\n";
    bulb->receive(c, reinterpret_cast<const uint8_t*>(text.data()), text.size(), now);
  }
  bool heard(const std::string& part, uint8_t c = 0) {
    for (auto& s : chip.said[c]) if (s.find(part) != std::string::npos) return true;
    return false;
  }
  void joinWifi() {
    boot();
    bulb->connected(0, now);
    say(R"({"wifi":{"ssid":"Home","pass":"password1"}})");
    wifi = true;
    run(20000);
  }
};

static void show(Light& light, const Look& look, uint32_t now, bool warm) {
  light.show(look, EFFECTS[look.scene].pattern, now, warm, 450);
}

struct Rec { uint32_t a, b; };

static void storageSurvivesPowerCuts() {
  // Cut the power after every possible number of bytes, during plain saves and during the sector change.
  for (int before : {0, 1, 7, 15, 16, 31, 32, 40}) {
    FakeFlash base;
    { Journal j(base, 0, 256); Rec r; j.load(&r, sizeof r); for (int i = 1; i <= before; i++) { r = {uint32_t(i), uint32_t(~i)}; CHECK(j.save(&r, sizeof r)); } }
    for (long cut = 0; cut <= 4096 + 260; cut += cut < 300 || cut > 4080 ? 1 : 61) {
      FakeFlash f = base;
      Rec old = {0, 0}, now = {77777, 88888};
      Journal j(f, 0, 256);
      CHECK(j.load(&old, sizeof old) == (before > 0));
      f.budget = cut;
      bool saved = j.save(&now, sizeof now);
      f.budget = -1;
      Rec got = {0, 0};
      Journal again(f, 0, 256);
      again.load(&got, sizeof got);
      bool isOld = got.a == old.a && got.b == old.b, isNew = got.a == now.a && got.b == now.b;
      CHECK(isOld || isNew);
      CHECK(!saved || isNew);
      Rec next = {5, 6}, back = {0, 0};  // And it still works afterwards.
      CHECK(again.save(&next, sizeof next));
      Journal last(f, 0, 256);
      CHECK(last.load(&back, sizeof back) && back.a == 5 && back.b == 6);
    }
  }
}

static void storageStartsOnLeftoverData() {
  std::mt19937 rnd(4);
  for (int round = 0; round < 60; round++) {
    FakeFlash f(round == 0 ? 0x00 : 0xFF);
    if (round) for (auto& b : f.bytes) b = uint8_t(rnd());
    if (round % 3 == 0) for (size_t i = 0; i < 4096; i++) f.bytes[i] = 0xFF;
    Journal j(f, 0, 32);
    Rec r = {9, 9};
    CHECK(!j.load(&r, sizeof r) && r.a == 9);
    for (uint32_t i = 0; i < 300; i++) { Rec w = {i, i * 3}; CHECK(j.save(&w, sizeof w)); }
    Journal k(f, 0, 32);
    CHECK(k.load(&r, sizeof r) && r.a == 299 && r.b == 897);
  }
}

static void storageIsGentleOnFlashAndGrows() {
  FakeFlash f;
  Journal j(f, 0, 32);
  Rec r = {1, 2};
  j.load(&r, sizeof r);
  j.save(&r, sizeof r);
  long writes = f.writes;
  for (int i = 0; i < 50; i++) j.save(&r, sizeof r);
  CHECK(f.writes == writes);  // Saving the same thing again writes nothing.
  for (uint32_t i = 0; i < 12800; i++) { r.a = i + 10; j.save(&r, sizeof r); }
  CHECK(f.erases <= 101);  // One erase per 128 saves.
  struct Bigger { Rec old; uint32_t added = 42; } big;
  Journal k(f, 0, 32);
  CHECK(k.load(&big, sizeof big) && big.old.a == 12809 && big.added == 42);
}

static void lightStaysWithinThePowerSupply() {
  std::mt19937 rnd(7);
  for (bool warm : {false, true}) {
    Light light;
    uint32_t now = 0xFFFFF000u;  // The clock wraps around during this test.
    Look look;
    float biggest = 0;
    for (int i = 0; i < 60000; i++) {
      if (rnd() % 12 == 0) {
        look.on = rnd() % 5 != 0; look.mode = Mode(rnd() % 3); look.level = uint8_t(1 + rnd() % 100); look.warmth = uint8_t(rnd() % 101);
        look.hue = uint16_t(rnd() % 360); look.sat = uint8_t(rnd() % 101); look.val = uint8_t(1 + rnd() % 100); look.scene = uint8_t(rnd() % EFFECT_COUNT);
        look.speed = uint8_t(1 + rnd() % 100); look.day = rnd() % 4 == 0;
        show(light, look, now, warm);
        light.daylight(int(rnd() % 102) - 1);
      }
      if (rnd() % 60 == 0) light.live({uint16_t(rnd() % 360), uint8_t(rnd() % 101), uint8_t(rnd() % 101)}, now);
      if (rnd() % 200 == 0) light.ramp(Ramp(rnd() % 3), rnd() % 20000, now);
      Duty d = light.step(now += 10);
      float load = d.ch[COLD] + d.ch[WARM] + (d.ch[RED] + d.ch[GREEN] + d.ch[BLUE]) / 3;
      biggest = fmaxf(biggest, load);
      for (float c : d.ch) CHECK(c >= 0 && c <= 1.0001f);
      if (!warm) CHECK(d.ch[WARM] == 0);
    }
    CHECK(biggest <= 1.0005f && biggest > 0.9f);
  }
}

static Duty settled(Look look, bool warm = false) {
  Light light;
  show(light, look, 0, warm);
  return light.step(5000);
}

static void lightLooksRight() {
  Look l;
  l.on = 0;
  for (float c : settled(l).ch) CHECK(c == 0);
  l = Look();
  float last = 0;
  for (int level = 1; level <= 100; level++) {
    l.level = uint8_t(level);
    Duty d = settled(l);
    CHECK(d.ch[COLD] > last && d.ch[RED] + d.ch[GREEN] + d.ch[BLUE] == 0);
    last = d.ch[COLD];
    if (level == 1) CHECK(d.ch[COLD] * 1023 > 5);  // Still visible at 1%.
  }
  CHECK(fabsf(last - 1) < 0.001f);
  l.mode = Mode::Colour;
  struct { int hue; float r, g, b; } wheel[] = {{0, 1, 0, 0}, {60, 1, 1, 0}, {120, 0, 1, 0}, {180, 0, 1, 1}, {240, 0, 0, 1}, {300, 1, 0, 1}};
  for (auto& w : wheel) {
    l.hue = uint16_t(w.hue);
    Duty d = settled(l);
    CHECK(fabsf(d.ch[RED] - w.r) < 0.01f && fabsf(d.ch[GREEN] - w.g) < 0.01f && fabsf(d.ch[BLUE] - w.b) < 0.01f && d.ch[COLD] == 0);
  }
  l = Look();
  l.warmth = 100;
  CHECK(settled(l, true).ch[COLD] == 0 && settled(l, true).ch[WARM] > 0.5f && settled(l, true).ch[RED] == 0);
  Duty mixed = settled(l, false);  // Without warm LEDs the colours make it warmer.
  CHECK(mixed.ch[WARM] == 0 && mixed.ch[RED] > mixed.ch[GREEN] && mixed.ch[GREEN] > 0 && mixed.ch[BLUE] == 0 && mixed.ch[COLD] > 0.2f);
}

/** Lightning, bursts and beats are meant to be sudden; these are not. */
static bool gentle(uint8_t scene) {
  Motion m = EFFECTS[scene].pattern.motion;
  return m == Motion::Drift || m == Motion::Breathe || m == Motion::Flicker;
}

static void fadesHaveNoJumps() {
  std::mt19937 rnd(3);
  Light light;
  Look look;
  uint32_t now = 0;
  show(light, look, now, true);
  Duty was = light.step(now);
  float jump = 0;
  for (int i = 0; i < 40000; i++) {
    if (rnd() % 30 == 0) {
      look.on = rnd() % 4 != 0; look.mode = Mode(rnd() % 3); look.hue = uint16_t(rnd() % 360); look.level = uint8_t(1 + rnd() % 100); do look.scene = uint8_t(rnd() % EFFECT_COUNT); while (!gentle(look.scene));
      show(light, look, now, true);
    }
    Duty d = light.step(now += 10);
    for (int c = 0; c < CHANNELS; c++) jump = fmaxf(jump, fabsf(d.ch[c] - was.ch[c]));
    was = d;
  }
  CHECK(jump < 0.23f);  // The quickest fade, 150 ms, moves at most this far in one 10 ms frame.
  // The calm motions have no visible steps at all.
  look = Look(); look.mode = Mode::Scene;
  for (look.scene = 0; look.scene < EFFECT_COUNT; look.scene++) {
    if (!gentle(look.scene)) continue;
    show(light, look, now, true);
    for (int i = 0; i < 100; i++) was = light.step(now += 10);
    float top = 0, low = 9;
    for (int i = 0; i < 3000; i++) {
      Duty d = light.step(now += 10);
      for (int c = 0; c < CHANNELS; c++) CHECK(fabsf(d.ch[c] - was.ch[c]) < 0.08f);
      float sum = d.ch[RED] + d.ch[GREEN] + d.ch[BLUE];
      top = fmaxf(top, sum); low = fminf(low, sum);
      was = d;
    }
    CHECK(low > 0.002f && top <= 3);
  }
}

static void wallSwitchOpensSetup() {
  Rig r;
  r.joinWifi();
  CHECK(!r.bulb->accessPoint() && r.bulb->station());
  for (int i = 1; i <= 5; i++) {
    Bulb& b = r.boot();
    CHECK(b.accessPoint() == (i == 5));
    r.run(i == 5 ? 12000 : 2000);
  }
  CHECK(!strcmp(r.bulb->setupName(), "Aura bulb C123"));
  r.run(560000);
  CHECK(r.bulb->accessPoint());
  r.run(60000);  // Nobody came, so it goes back to the network it knows.
  CHECK(!r.bulb->accessPoint() && r.bulb->station() && !strcmp(r.bulb->ssid(), "Home"));
  for (int i = 0; i < 12; i++) { CHECK(!r.boot().accessPoint()); r.run(11000); }  // Ordinary use never opens setup.
  for (int i = 0; i < 4; i++) { r.boot(); r.run(1000); }
  r.boot(Reset::Restart);
  CHECK(!r.boot().accessPoint());  // The count starts again after anything else.
}

static void switchedOnAtTheWallMeansLight() {
  Rig r;
  r.joinWifi();
  r.say(R"({"on":false,"mode":"colour","hue":200,"sat":80,"val":40})");
  r.run(4000);
  CHECK(!r.boot(Reset::Restart).look().on);  // A restart by itself leaves a dark bedroom dark.
  Bulb& b = r.boot(Reset::PowerOn);
  CHECK(b.look().on && b.look().mode == Mode::Colour && b.look().hue == 200 && b.look().val == 40);
}

static void crashesFallBackToPlainLight() {
  Rig r;
  r.joinWifi();
  r.say(R"({"mode":"scene","scene":"rainbow"})");
  r.run(4000);
  for (int i = 1; i <= 300; i++) {
    Bulb& b = r.boot(Reset::Crash);
    CHECK((b.look().mode == Mode::White) == (i >= 4));
    CHECK(!b.accessPoint() && !strcmp(b.ssid(), "Home"));
  }
  r.run(200000);
  CHECK(r.boot(Reset::Crash).look().mode == Mode::Scene);  // It ran well for a while, so the count started again.
}

static void joinsWifi() {
  Rig r;
  Bulb& b = r.boot();
  CHECK(b.accessPoint() && !b.station() && strstr(b.announcement(), "\"setup\":true"));
  r.join(0);
  CHECK(r.heard("\"hello\":\"aura-bulb\"") && r.heard("\"id\":\"ABC123\""));
  r.say(R"({"scan":true})");
  Network list[] = {{"Home", -40, false}, {"Cafe", -70, true}, {"Home", -60, false}, {"", -50, false}};
  b.scanned(list, 4);
  CHECK(r.chip.scans == 1 && r.heard(R"({"networks":[{"ssid":"Home","rssi":-40,"open":false},{"ssid":"Cafe","rssi":-70,"open":true}]})"));
  for (const char* bad : {R"({"wifi":{}})", R"({"wifi":{"ssid":""}})", R"({"wifi":{"ssid":"Home","pass":"short"}})", R"({"wifi":7})",
                          R"({"wifi":{"ssid":"123456789012345678901234567890123","pass":"password1"}})"}) {
    r.chip.said[0].clear();
    r.say(bad);
    CHECK(r.heard("bad wifi") && !b.station());
  }
  uint32_t attempt = b.attempt();
  r.say(R"({"wifi":{"ssid":"Home","pass":"wrong password"}})");
  CHECK(b.station() && b.accessPoint() && b.attempt() == attempt + 1 && !strcmp(b.pass(), "wrong password"));
  r.run(26000);
  CHECK(r.heard(R"({"wifi":"failed"})") && b.accessPoint() && !b.station());
  r.say(R"({"wifi":{"ssid":"Home","pass":"password1"}})");
  r.wifi = true;
  r.run(1000);
  CHECK(r.heard(R"({"wifi":"connected"})") && b.accessPoint());  // Still reachable while the phone reads that.
  r.run(16000);
  CHECK(!b.accessPoint() && b.station() && strstr(b.announcement(), "\"setup\":false"));
  Bulb& after = r.boot();
  CHECK(!after.accessPoint() && !strcmp(after.ssid(), "Home") && !strcmp(after.pass(), "password1"));
  r.wifi = false;
  attempt = after.attempt();
  r.run(125000);
  CHECK(after.attempt() == attempt + 2 && !after.accessPoint());  // Router down: keeps trying, opens nothing.
}

static void controls() {
  Rig r;
  Bulb& b = r.boot();
  r.join(0);
  r.join(1);
  r.say(R"({"mode":"colour","hue":210,"sat":70,"val":55})");
  CHECK(b.look().mode == Mode::Colour && b.look().hue == 210 && b.look().sat == 70 && b.look().val == 55);
  r.chip.said[1].clear();
  r.run(200);
  CHECK(r.heard(R"("hue":210)", 1));  // Other phones see it too.
  r.say(R"({"on":false})");
  r.run(600);
  for (int i = 0; i < Bulb::PIN_COUNT; i++) CHECK(b.levels(r.now)[i] == 0);
  r.say(R"({"on":true,"mode":"white","level":1000})");
  CHECK(b.look().level == 100);
  r.run(600);
  CHECK(b.levels(r.now)[1] == Bulb::FULL && b.levels(r.now)[0] == 0);
  Look before = b.look();
  for (const char* bad : {R"({"on":"yes"})", R"({"level":"high"})", R"({"level":50,"mode":"disco"})", R"({"level":50,"scene":"nope"})", R"({"hue":1.5,"level":3})", R"({"hue":99999999999})"}) {
    r.chip.said[0].clear();
    r.say(bad);
    CHECK(r.heard("\"error\":\"bad") && b.look() == before);  // All or nothing.
  }
  r.chip.said[0].clear();
  for (int i = 0; i < 100; i++) { r.say("{\"level\":" + std::to_string(1 + i % 90) + "}"); r.run(10, 10); }
  CHECK(r.chip.said[0].size() <= 15);  // A moving slider does not flood the phones.
  long writes = r.flash.writes;
  r.run(10000);
  CHECK(r.flash.writes == writes + 2);  // The look once it settles, and the start counter.
}

static void strangersCannotCauseHarm() {
  Rig r;
  Bulb& b = r.boot();
  Look before = b.look();
  r.join(0);
  r.say("POST / HTTP/1.1\r\nHost: 192.168.1.5:7780\r\nContent-Length: 12\r\n\r\n{\"on\":false}\n");
  CHECK(r.chip.closed[0] == 1 && b.look() == before);  // A web page cannot reach the light.
  for (const char* bad : {"[1,2]", "7", "null", "{\"on\":", "on:false", "\"on\"", "\x01\x02"}) {
    int closed = r.chip.closed[0];
    r.join(0);
    r.say(bad);
    CHECK(r.chip.closed[0] == closed + 1);
  }
  r.join(0);
  int closed = r.chip.closed[0];
  r.say("{\"x\":\"" + std::string(5000, 'a') + "\",\"on\":false}");
  CHECK(r.chip.closed[0] == closed + 1 && b.look() == before);

  std::mt19937 rnd(11);
  const std::string seeds[] = {R"({"on":true,"mode":"scene","scene":"ocean","level":40})", R"({"wifi":{"ssid":"Home","pass":"password1"}})",
                               R"({"wiring":{"red":0,"green":2,"blue":4,"white":1,"warm":-1}})", R"({"test":3})", R"({"scan":true})",
                               R"({"update":{"size":5000,"md5":"00000000000000000000000000000000"}})", R"({"get":true})",
                               R"({"live":[120,90,80]})", R"({"sleep":{"minutes":1,"dim":true}})", R"({"options":{"name":"Hall","wake":"same","flick":true,"fade":9}})",
                               R"({"alarm":{"slot":3,"hour":6,"minute":30,"days":31,"does":"sunrise","minutes":20,"level":90}})", R"({"alarm":{"slot":3}})",
                               R"({"effect":{"slot":2,"name":"Mine","motion":"jump","step":700,"shades":[[1,2,3],[200,100,100]]}})", R"({"effect":{"slot":2}})",
                               R"({"effect":{"slot":0,"motion":"storm","step":700,"shades":[[1,2,3]]}})", R"({"time":{"epoch":1798441190,"offset":330}})",
                               R"({"scene":"own2","mode":"scene","speed":100,"day":true})"};
  for (int i = 0; i < 40000; i++) {
    uint8_t c = uint8_t(rnd() % Bulb::CLIENTS);
    if (rnd() % 3 == 0) b.connected(c, r.now);
    std::string s = seeds[rnd() % (sizeof seeds / sizeof *seeds)];
    for (int n = rnd() % 4; n > 0; n--) s[rnd() % s.size()] = char(rnd());
    if (rnd() % 5 == 0) s = s.substr(0, rnd() % s.size());
    r.say(s, c);
    if (rnd() % 9 == 0) b.gone(c);
    if (rnd() % 4 == 0) r.run(rnd() % 3000, 100);
    const uint16_t* l = b.levels(r.now);
    for (int p = 0; p < Bulb::PIN_COUNT; p++) CHECK(l[p] <= Bulb::FULL);
    for (auto& said : r.chip.said) said.clear();
  }
  r.boot(Reset::Restart);  // Whatever was saved, it starts and answers.
  r.join(0);
  r.say(R"({"on":true,"mode":"white","level":50})");
  CHECK(r.bulb->look().on && r.bulb->look().level == 50);
}

static void splitPacketsAndSeveralPhones() {
  Rig r;
  Bulb& b = r.boot();
  for (uint8_t c = 0; c < 4; c++) r.join(c);
  std::string x = "{\"level\":33}\r\n", y = "{\"hue\":77}\n{\"sat\":12}\n";
  for (size_t i = 0; i < x.size(); i++) {
    b.receive(0, reinterpret_cast<const uint8_t*>(&x[i]), 1, r.now);
    if (i < y.size()) b.receive(3, reinterpret_cast<const uint8_t*>(&y[i]), i == x.size() - 1 ? y.size() - i : 1, r.now);
  }
  CHECK(b.look().level == 33 && b.look().hue == 77 && b.look().sat == 12);
}

static void settingsNeedTheWallSwitch() {
  Rig r;
  r.joinWifi();
  r.boot();
  r.join(0);
  r.say(R"({"test":2})");
  CHECK(r.heard(R"("test":"on")"));
  r.run(301000, 500);
  const char* guarded[] = {R"({"test":2})", R"({"scan":true})", R"({"wifi":{"ssid":"Evil","pass":"password1"}})", R"({"wiring":{"red":1}})",
                           R"({"update":{"size":5000,"md5":"00000000000000000000000000000000"}})"};
  auto allLocked = [&] {
    for (const char* g : guarded) { r.chip.said[0].clear(); r.say(g); CHECK(r.heard("locked")); }
  };
  allLocked();
  r.say(R"({"on":false})");
  CHECK(!r.bulb->look().on);  // Ordinary control still works.
  r.bulb->tick(r.now = 0xFFFFFF00u, true);
  r.bulb->tick(r.now = 5000, true);  // 49 days later the chip's clock starts from zero again.
  allLocked();
  r.boot(Reset::Crash);
  r.join(0);
  allLocked();  // Making it crash does not help either.
}

static void wiring() {
  Rig r;
  r.boot();
  r.join(0);
  r.say(R"({"test":3})");
  r.run(600);
  for (int p = 0; p < 5; p++) CHECK((r.bulb->levels(r.now)[p] > 0) == (p == 3));
  r.run(61000);
  CHECK(r.bulb->levels(r.now)[3] == 0);  // A forgotten test ends by itself.
  r.join(1);
  r.say(R"({"test":4})", 1);
  r.bulb->gone(0);
  CHECK(r.bulb->levels(r.now)[4] > 0);
  r.bulb->gone(1);
  CHECK(r.bulb->levels(r.now)[4] == 0);  // It also ends when the phone that asked for it leaves.
  r.join(0);
  for (const char* bad : {R"({"wiring":{"red":1,"green":1}})", R"({"wiring":{}})", R"({"wiring":{"red":"x"}})", R"({"wiring":3})", R"({"wiring":{"red":9}})"}) {
    r.chip.said[0].clear();
    r.say(bad);
    CHECK(r.heard("bad wiring"));
  }
  r.say(R"({"wiring":{"red":2,"green":0,"blue":4,"white":1,"warm":3}})");
  r.say(R"({"on":true,"mode":"colour","hue":0,"sat":100,"val":100})");
  r.run(1000);
  CHECK(r.heard(R"("warmth":)") && r.bulb->levels(r.now)[2] == Bulb::FULL && r.bulb->levels(r.now)[0] == 0);
  r.boot();
  r.say(R"({"mode":"white","warmth":100,"level":100})");
  r.join(0);
  r.say(R"({"mode":"white","warmth":100,"level":100})");
  r.run(1000);
  CHECK(r.bulb->levels(r.now)[3] == Bulb::FULL && r.bulb->levels(r.now)[1] == 0);  // Remembered after a power cut.
}

static std::string image(size_t size, bool marked = true) {
  std::string s(size, 'x');
  s[0] = '\xE9';
  if (marked) s.replace(size / 2, 20, "~~aura-bulb-software");
  return s;
}

static void updates() {
  const std::string begin = R"({"update":{"size":9000,"md5":"0123456789abcdef0123456789abcdef"}})";
  auto feed = [](Rig& r, const std::string& data, size_t piece) {
    for (size_t i = 0; i < data.size(); i += piece) {
      std::string part = data.substr(i, piece);
      r.bulb->receive(0, reinterpret_cast<const uint8_t*>(part.data()), part.size(), r.now);
    }
  };
  for (size_t piece : {1, 7, 536, 1024, 9000}) {
    Rig r;
    r.boot(); r.join(0); r.join(1);
    r.say(begin);
    CHECK(r.heard(R"("update":"ready")"));
    r.say(R"({"level":12})", 1);
    CHECK(r.bulb->look().level == 12);  // The light still answers.
    r.say(R"({"test":1})", 1);
    CHECK(r.heard("busy", 1));
    std::string file = image(9000);
    feed(r, file, piece);
    CHECK(r.chip.installs == 1 && r.heard(R"("update":"done")") && std::string(r.chip.image.begin(), r.chip.image.end()) == file);
    CHECK(r.chip.restarts == 0);
    r.run(1500);
    CHECK(r.chip.restarts == 1);
    CHECK(r.boot(Reset::Restart).look().level == 12);
  }
  struct { const char* why; std::string file; bool md5, room; } bad[] = {
      {"not bulb software", image(9000, false), true, true}, {"not bulb software", "PK" + image(8998), true, true},
      {"too long", image(9001), true, true}, {"damaged", image(9000), false, true}, {"no room", "", true, false}};
  for (auto& b : bad) {
    Rig r;
    r.boot(); r.join(0);
    r.chip.md5Good = b.md5; r.chip.room = b.room;
    r.say(begin);
    feed(r, b.file, 9001);
    CHECK(r.heard(b.why) && r.chip.installs == 0 && !r.bulb->updating());
    r.run(2000);
    CHECK(r.chip.restarts == 0);
  }
  for (bool hangUp : {true, false}) {  // The phone leaves, or just goes quiet.
    Rig r;
    r.boot(); r.join(0);
    r.say(begin);
    feed(r, image(9000).substr(0, 5000), 500);
    if (hangUp) r.bulb->gone(0); else r.run(21000);
    CHECK(r.chip.aborts == 1 && r.chip.installs == 0 && !r.bulb->updating());
    r.join(0);
    r.say(begin);
    feed(r, image(9000), 1000);
    CHECK(r.chip.installs == 1);  // Trying again works.
  }
}

static void greetingNeverHoldsUpTheLight() {
  Rig r;
  r.joinWifi();
  r.boot();
  r.bulb->connected(0, r.now);
  CHECK(r.chip.said[0].size() == 1 && r.heard("hello"));
  r.say(R"({"mode":"colour","hue":77})");
  size_t before = 1;
  int rounds = 0;
  for (; rounds < 200 && !r.heard("\"on\""); rounds++) {
    r.run(100, 100);
    CHECK(r.chip.said[0].size() <= before + 1);  // One short line per round, so a slow phone costs next to nothing.
    before = r.chip.said[0].size();
  }
  CHECK(rounds == EFFECT_COUNT + 2);
  CHECK(r.chip.said[0].back().find("\"hue\":77") != std::string::npos);  // The newest state ends the greeting.
}

/** Most flashes in any one second: pairs of opposing brightness changes of at least a tenth of full brightness. */
static float worstFlashes(Light& light, uint32_t& now, int seconds) {
  std::vector<uint32_t> turns;
  float low = 9, high = -1;
  int going = 0;
  for (int i = 0; i < seconds * 100; i++) {
    Duty d = light.step(now += 10);
    float lum = d.ch[COLD] + d.ch[WARM] + 0.3f * d.ch[RED] + 0.6f * d.ch[GREEN] + 0.1f * d.ch[BLUE];
    if (going >= 0) high = fmaxf(high, lum);
    if (going <= 0) low = fminf(low, lum);
    if (going <= 0 && lum - low >= 0.1f) going = 1, high = lum, turns.push_back(now);
    else if (going >= 0 && high - lum >= 0.1f) going = -1, low = lum, turns.push_back(now);
  }
  size_t worst = 0;
  for (size_t a = 0, b = 0; b < turns.size(); b++) {
    while (turns[b] - turns[a] >= 1000) a++;
    worst = worst > b - a + 1 ? worst : b - a + 1;
  }
  return worst / 2.0f;
}

static void nothingFlashesTooFast() {
  uint32_t now = 0;
  Look look;
  look.mode = Mode::Scene;
  look.level = 100;
  float busiest = 0;
  for (int speed : {1, 50, 75, 100}) {
    look.speed = uint8_t(speed);
    for (look.scene = 0; look.scene < EFFECT_COUNT; look.scene++) {
      Light light;
      show(light, look, now, false);
      float f = worstFlashes(light, now, 60);
      busiest = fmaxf(busiest, f);
      if (f > 3) printf("    %s at speed %d: %.1f flashes a second\n", EFFECTS[look.scene].id, speed, f);
      CHECK(f <= 3);
    }
  }
  // The harshest effects anyone could make: black against full white, as fast as the app allows.
  Pattern p;
  p.count = 2;
  p.stepMs = 200;
  p.shades[0] = {0, 0, 0};
  p.shades[1] = {0, 0, 100};
  for (int m = 0; m < MOTIONS; m++) {
    for (int swap = 0; swap < 2; swap++) {
      std::swap(p.shades[0], p.shades[1]);
      p.motion = Motion(m);
      Light light;
      look.scene = 0;
      look.speed = 100;
      light.show(look, p, now, false, 100);
      float f = worstFlashes(light, now, 120);
      if (f > 3) printf("    own %s: %.1f flashes a second\n", MOTION_NAMES[m], f);
      CHECK(f <= 3);
    }
  }
  CHECK(busiest > 0.5f);  // The counter does count something.
}

static void effectsAreAllDifferentAndKeepTime() {
  for (int i = 0; i < EFFECT_COUNT; i++) {
    const Effect& e = EFFECTS[i];
    CHECK(e.pattern.count >= 1 && e.pattern.count <= MAX_SHADES && e.pattern.stepMs >= 400 && strncmp(e.id, "own", 3));
    for (int j = 0; j < i; j++) CHECK(strcmp(e.id, EFFECTS[j].id) && strcmp(e.name, EFFECTS[j].name));
  }
  // At the natural pace, one step of the rainbow brings the next colour. Faster and slower follow the speed.
  for (int speed : {1, 50, 100}) {
    Look look;
    look.mode = Mode::Scene; look.level = 100; look.speed = uint8_t(speed);
    while (strcmp(EFFECTS[look.scene].id, "rainbow")) look.scene++;
    Light light;
    show(light, look, 0, false);
    uint32_t now = 0, reached = 0;
    while (!reached && now < 30000) if (light.step(now += 10).ch[GREEN] > 0.98f) reached = now;
    float expected = 2600 / powf(2, (speed - 50) / 31.5f);
    CHECK(fabsf(reached - expected) < expected * 0.12f + 100);
  }
}

const uint32_t MONDAY = 20815u * 86400u;
static void setTime(Rig& r, uint32_t day, int h, int m, int s, int offset = 0) {
  r.say("{\"time\":{\"epoch\":" + std::to_string(MONDAY + day * 86400 + h * 3600 + m * 60 + s - offset * 60) + ",\"offset\":" + std::to_string(offset) + "}}");
}
static float brightness(Rig& r) {
  const uint16_t* l = r.bulb->levels(r.now);
  float sum = 0;
  for (int i = 0; i < Bulb::PIN_COUNT; i++) sum += l[i] / 1023.0f;
  return sum;
}
static void settle(Rig& r, uint32_t ms, uint32_t step = 50) {
  for (uint32_t t = 0; t < ms; t += step) { r.run(step, step); r.bulb->levels(r.now); }
}

static void schedules() {
  Rig r;
  r.joinWifi();
  r.boot(); r.join(0);
  r.say(R"({"on":false})");
  r.say(R"({"alarm":{"slot":0,"hour":7,"minute":30,"days":31,"does":"on"}})");
  CHECK(r.heard(R"("slot":0,"on":true,"hour":7,"minute":30,"days":31,"does":"on")"));
  settle(r, 5000);
  setTime(r, 5, 7, 29, 55, 330);  // Saturday
  settle(r, 20000);
  CHECK(!r.bulb->look().on);
  setTime(r, 7, 7, 29, 55, 330);  // Monday, in India's time zone
  settle(r, 4000);
  CHECK(!r.bulb->look().on);
  settle(r, 2000);
  CHECK(r.bulb->look().on);
  r.say(R"({"on":false})");
  setTime(r, 7, 7, 29, 58, 330);  // The clock was a few seconds fast.
  settle(r, 10000);
  CHECK(!r.bulb->look().on);
  setTime(r, 8, 6, 0, 0, 330);
  setTime(r, 8, 9, 0, 0, 330);  // Hours skipped are not caught up.
  settle(r, 2000);
  CHECK(!r.bulb->look().on);

  r.boot(); r.join(0);
  CHECK(r.heard(R"("alarm":{"slot":0)"));  // Kept through a power cut, even the time zone.
  r.bulb->setClock(MONDAY + 9 * 86400 + 7 * 3600 + 29 * 60 + 58 - 330 * 60, r.now);
  r.say(R"({"on":false})");
  settle(r, 5000);
  CHECK(r.bulb->look().on);

  r.say(R"({"alarm":{"slot":1,"hour":22,"minute":0,"does":"off"}})");
  setTime(r, 10, 21, 59, 59, 330);
  settle(r, 3000);
  CHECK(!r.bulb->look().on && r.heard(R"("slot":1,"on":false)"));  // Just once, then it switches itself off.
  r.say(R"({"alarm":{"slot":2,"hour":20,"minute":0,"does":"effect","effect":"diwali","level":60}})");
  setTime(r, 11, 19, 59, 59, 330);
  settle(r, 3000);
  CHECK(r.bulb->look().on && r.bulb->look().mode == Mode::Scene && r.bulb->look().level == 60 && !strcmp(EFFECTS[r.bulb->look().scene].id, "diwali"));
  r.say(R"({"alarm":{"slot":2}})");
  CHECK(r.heard(R"({"gone":{"alarm":2}})"));
  for (const char* bad : {R"({"alarm":{"slot":8,"hour":1,"minute":1,"does":"on"}})", R"({"alarm":{"slot":1,"hour":24,"minute":1,"does":"on"}})", R"({"alarm":{"slot":1,"hour":1,"minute":60,"does":"on"}})",
                          R"({"alarm":{"slot":1,"minute":1,"does":"on"}})", R"({"alarm":{"slot":1,"hour":1,"minute":1,"does":"dance"}})", R"({"alarm":{"slot":1,"hour":1,"minute":1,"does":"effect","effect":"own1"}})", R"({"alarm":{}})"}) {
    r.chip.said[0].clear(); r.say(bad); CHECK(r.heard("bad alarm"));
  }
  r.chip.said[0].clear(); r.say(R"({"time":{"epoch":5}})"); CHECK(r.heard("bad time"));
}

static void schedulesRunForMonths() {
  Rig r;
  r.joinWifi();
  r.boot(); r.join(0);
  r.say(R"({"alarm":{"slot":0,"hour":7,"minute":0,"days":127,"does":"on"}})");
  r.say(R"({"alarm":{"slot":1,"hour":23,"minute":0,"days":127,"does":"off"}})");
  r.say(R"({"on":false})");
  setTime(r, 0, 0, 0, 0);
  int ons = 0;
  bool was = false;
  uint32_t firstOn = 0, lastOn = 0;
  for (uint32_t t = 0; t < 70u * 24 * 360; t++) {  // 70 days without a new time, past the point where the chip's counter wraps.
    r.run(10000, 10000);
    bool on = r.bulb->look().on;
    if (on && !was) { ons++; lastOn = t; if (!firstOn) firstOn = t; }
    was = on;
  }
  CHECK(ons == 70 && lastOn - firstOn == 69u * 24 * 360);
}

static void sunriseAndSleep() {
  Rig r;
  r.joinWifi();
  r.boot(); r.join(0);
  r.say(R"({"on":false})");
  r.say(R"({"alarm":{"slot":0,"hour":6,"minute":0,"days":127,"does":"sunrise","minutes":20,"level":100}})");
  setTime(r, 1, 5, 59, 59);
  settle(r, 3000);
  CHECK(r.bulb->look().on && brightness(r) > 0 && brightness(r) < 0.05f && r.heard(R"("rest":"sunrise")"));
  float last = 0;
  for (int i = 0; i < 118; i++) {
    settle(r, 10000, 500);
    float b = r.bulb->levels(r.now)[1] / 1023.0f + (r.bulb->levels(r.now)[0] + r.bulb->levels(r.now)[2]) / 3069.0f;
    CHECK(b >= last - 0.03f);  // It only ever gets lighter.
    last = b;
  }
  settle(r, 30000, 500);
  CHECK(r.bulb->look().mode == Mode::White && r.bulb->look().level == 100 && r.bulb->levels(r.now)[1] > 700);
  setTime(r, 2, 5, 59, 59);
  r.say(R"({"on":false})");
  settle(r, 60000, 500);
  r.say(R"({"on":false})");  // Five more minutes.
  settle(r, 1500000, 1000);
  CHECK(!r.bulb->look().on && brightness(r) == 0);
  r.say(R"({"on":true,"mode":"colour","hue":200,"val":70})");
  setTime(r, 3, 5, 59, 59);
  settle(r, 5000);
  CHECK(r.bulb->look().mode == Mode::Colour);  // Someone is already up.

  settle(r, 2000);
  float full = brightness(r);
  r.say(R"({"sleep":{"minutes":10,"dim":true}})");
  r.chip.said[0].clear();
  settle(r, 300000, 500);
  r.say(R"({"get":true})");
  CHECK(r.heard(R"("rest":"off")") && r.heard(R"("left":300)") && brightness(r) < full * 0.6f && brightness(r) > 0);
  settle(r, 310000, 500);
  CHECK(!r.bulb->look().on && brightness(r) == 0 && r.bulb->look().val == 70);
  r.say(R"({"on":true})");
  settle(r, 2000);
  CHECK(fabsf(brightness(r) - full) < 0.02f);  // Back to normal afterwards.
  r.say(R"({"sleep":{"minutes":5}})");
  settle(r, 290000, 500);
  CHECK(fabsf(brightness(r) - full) < 0.02f);  // Without dimming it stays as it is until the end.
  r.say(R"({"sleep":{"minutes":0}})");
  settle(r, 60000, 500);
  CHECK(r.bulb->look().on);
  r.say(R"({"sleep":{"minutes":5}})");
  r.say(R"({"on":false})");
  r.say(R"({"on":true})");
  settle(r, 330000, 500);
  CHECK(r.bulb->look().on);  // Switching off by hand ended the timer.
  r.say(R"({"on":false})");
  setTime(r, 4, 5, 59, 59);
  settle(r, 60000, 500);
  r.say(R"({"level":100})");  // Someone wants full light now.
  settle(r, 1000);
  CHECK(r.bulb->look().on && r.bulb->levels(r.now)[1] > 700);
}

static void ownEffects() {
  Rig r;
  r.joinWifi();
  r.boot(); r.join(0); r.join(1);
  r.say(R"({"mode":"white","level":100})");
  settle(r, 1000);
  r.say(R"({"effect":{"slot":0,"motion":"drift","step":5000,"shades":[[120,100,100]]}})");
  settle(r, 1000);
  CHECK(r.bulb->levels(r.now)[2] > 900 && r.bulb->levels(r.now)[1] == 0 && r.bulb->look().mode == Mode::White);  // Only a preview.
  r.bulb->gone(0);
  settle(r, 1000);
  CHECK(r.bulb->levels(r.now)[1] == Bulb::FULL);
  r.join(0);
  r.say("{\"effect\":{\"slot\":3,\"name\":\"Caf\xC3\xA9 night\",\"motion\":\"jump\",\"step\":2000,\"shades\":[[0,100,100],[240,100,100]]}}");
  CHECK(r.heard("Caf\xC3\xA9 night", 1) && r.heard(R"("id":"own3")", 1));
  r.say(R"({"mode":"scene","scene":"own3","speed":80})");
  settle(r, 5000);
  r.boot(); r.join(0);
  CHECK(r.heard("Caf\xC3\xA9 night") && r.bulb->look().scene == Look::OWN + 2 && r.bulb->look().speed == 80 && r.heard(R"("scene":"own3")"));
  settle(r, 1000);
  CHECK(r.bulb->levels(r.now)[0] + r.bulb->levels(r.now)[4] > 900);
  r.say(R"({"effect":{"slot":3}})");
  CHECK(r.heard(R"({"gone":{"effect":"own3"}})") && r.bulb->look().scene == 0);
  for (const char* bad : {R"({"effect":{"slot":9,"name":"x","motion":"jump","shades":[[1,2,3]]}})", R"({"effect":{"slot":1,"motion":"jump","shades":[[1,2,3]]}})", R"({"effect":{"slot":1,"name":"x","motion":"spin","shades":[[1,2,3]]}})",
                          R"({"effect":{"slot":1,"name":"x","motion":"jump","shades":[]}})", R"({"effect":{"slot":1,"name":"x","motion":"jump","shades":[[1,2]]}})", R"({"effect":{"slot":1,"name":"x","motion":"jump","shades":[[1,2,3],[1,2,3],[1,2,3],[1,2,3],[1,2,3],[1,2,3],[1,2,3]]}})",
                          R"({"effect":{"slot":1,"name":"a name that is much too long to keep","motion":"jump","shades":[[1,2,3]]}})", R"({"scene":"own1"})"}) {
    r.chip.said[0].clear(); r.say(bad); CHECK(r.heard("bad effect") || r.heard("bad scene"));
  }
}

static void optionsAndWallFlicks() {
  Rig r;
  r.joinWifi();
  r.boot(); r.join(0);
  r.say(R"({"options":{"name":"Bedroom","flick":true,"fade":20}})");
  r.say(R"({"on":true,"mode":"colour","hue":250,"val":50})");
  settle(r, 11000);
  auto boot = [&](uint32_t ms) { r.boot(); r.run(ms); };
  boot(1000);
  CHECK(r.bulb->look().mode == Mode::Colour);
  boot(1000);
  CHECK(r.bulb->look().mode == Mode::White && r.bulb->look().level == 100);
  boot(12000);
  CHECK(r.bulb->look().level == 1 && r.bulb->look().warmth == 100);
  r.boot(); r.join(0);
  CHECK(r.bulb->look().mode == Mode::Colour && r.bulb->look().hue == 250);  // Flicks never change what is remembered.
  CHECK(r.heard(R"("options":{"name":"Bedroom","wake":"last","flick":true,"fade":20})"));
  r.say(R"({"on":false})");
  r.say(R"({"options":{"wake":"same"}})");
  settle(r, 11000);
  CHECK(!r.boot().look().on);
  r.join(0);
  r.say(R"({"options":{"wake":"bright"}})");
  settle(r, 11000);
  CHECK(r.boot().look().on && r.bulb->look().level == 100 && r.bulb->look().mode == Mode::White);
  r.join(0);
  for (const char* bad : {R"({"options":{"wake":"never"}})", R"({"options":{"flick":3}})", R"({"options":{"fade":"slow"}})", R"({"options":{"name":"123456789012345678901234567890123"}})"}) {
    r.chip.said[0].clear(); r.say(bad); CHECK(r.heard("bad options"));
  }
}

static void musicAndDaylight() {
  Rig r;
  r.joinWifi();
  r.boot(); r.join(0);
  r.say(R"({"mode":"white","level":100})");
  settle(r, 12000);
  long writes = r.flash.writes;
  r.chip.said[0].clear();
  for (int i = 0; i < 200; i++) { r.say("{\"live\":[" + std::to_string(i % 360) + ",100," + std::to_string(i % 101) + "]}"); settle(r, 50, 10); }
  CHECK(r.bulb->levels(r.now)[1] == 0 && brightness(r) > 0.5f);
  CHECK(r.chip.said[0].empty() && r.flash.writes == writes);  // No chatter and no wear.
  settle(r, 2500);
  CHECK(r.bulb->levels(r.now)[1] == Bulb::FULL);  // The music stopped, so the light returns.
  r.chip.said[0].clear(); r.say(R"({"live":[1,2]})"); CHECK(r.heard("bad live"));

  r.say(R"({"mode":"white","level":100,"warmth":0,"day":true})");
  auto redAt = [&](int hour) { setTime(r, 2, hour, 0, 0); settle(r, 1000); return int(r.bulb->levels(r.now)[0]); };
  int noon = redAt(12), evening = redAt(21), night = redAt(2);
  CHECK(noon < 80 && evening > 500 && night > evening);
}

/** Both ends of the line: what the bulb writes is answered by a pretend relay that knows the same key. */
struct Relay : PcLine {
  Bulb* bulb = nullptr;
  uint8_t key[32], up[16], down[16];
  uint32_t got = 0, sent = 0;
  int opens = 0, shuts = 0, stage = 0;
  bool reachable = true, honest = true, asked = false;
  std::string raw, host, head, status = "101 Switching Protocols";
  std::vector<std::string> heard;
  Relay() { for (int i = 0; i < 32; i++) key[i] = uint8_t(i * 7 + 1); }

  void open(const char* h, uint16_t p) override { opens++; host = std::string(h) + ":" + std::to_string(p); asked = true; stage = 0; raw.clear(); }
  void shut() override { shuts++; stage = -1; }
  bool write(const uint8_t* d, size_t n) override { raw.append(reinterpret_cast<const char*>(d), n); return stage >= 0; }

  static void number(uint32_t n, uint8_t iv[12]) { memset(iv, 0, 12); for (int i = 0; i < 4; i++) iv[11 - i] = uint8_t(n >> 8 * i); }
  std::string frame(int opcode, const std::string& body) {
    std::string f(1, char(0x80 | opcode));
    if (body.size() < 126) f += char(body.size());
    else f += char(126), f += char(body.size() >> 8), f += char(body.size());
    return f + body;
  }
  std::string sealed(std::string text) {
    uint8_t iv[12];
    number(sent++, iv);
    size_t n = text.size();
    text.resize(n + 16);
    uint8_t* d = reinterpret_cast<uint8_t*>(&text[0]);
    crypt(true, down, iv, d, n, d + n);
    return frame(2, text);
  }
  void give(const std::string& bytes) { bulb->link().received(reinterpret_cast<const uint8_t*>(bytes.data()), bytes.size()); }
  void tell(const std::string& text) { give(sealed(text)); }

  /** Does what the relay would do with everything that has arrived. */
  void work() {
    if (asked) { asked = false; bulb->link().opened(reachable); }
    if (stage == 0) {
      size_t end = raw.find("\r\n\r\n");
      if (end == std::string::npos) return;
      head = raw.substr(0, end);
      raw.erase(0, end + 4);
      std::string nonce = head.substr(head.find("?n=") + 3, 32);
      uint8_t text[43], both[32];
      memcpy(text, "aura-link 1", 11);
      for (int i = 0; i < 16; i++) text[11 + i] = uint8_t(std::stoi(nonce.substr(2 * i, 2), nullptr, 16));
      random(text + 27, 16);
      hmac(key, text, sizeof text, both);
      if (!honest) both[20] ^= 1;
      memcpy(up, both, 16);
      memcpy(down, both + 16, 16);
      got = sent = 0;
      stage = 1;
      std::string hello = "HTTP/1.1 " + status + "\r\nUpgrade: websocket\r\nX: \r\r\n\r\n" + frame(2, std::string(reinterpret_cast<char*>(text + 27), 16));
      for (char c : hello) give(std::string(1, c));  // One byte at a time, as a bad network might deliver it.
    }
    while (stage > 0 && raw.size() >= 6) {
      const uint8_t* r = reinterpret_cast<const uint8_t*>(raw.data());
      CHECK(r[0] & 0x80 && r[1] & 0x80);
      size_t n = r[1] & 127, at = 2;
      if (n == 126) n = size_t(r[2]) << 8 | r[3], at = 4;
      if (raw.size() < at + 4 + n) return;
      std::string body = raw.substr(at + 4, n);
      for (size_t i = 0; i < n; i++) body[i] ^= raw[at + i % 4];
      int opcode = r[0] & 15;
      raw.erase(0, at + 4 + n);
      if (opcode == 1) { CHECK(body == "ping"); heard.push_back("ping"); give(frame(1, "pong")); continue; }
      if (opcode == 10) { heard.push_back("pong " + body); continue; }
      uint8_t iv[12];
      number(got++, iv);
      uint8_t* d = reinterpret_cast<uint8_t*>(&body[0]);
      if (!crypt(false, up, iv, d, n - 16, d + n - 16)) { heard.push_back("UNREADABLE"); return; }
      heard.push_back(body.substr(0, n - 16));
      if (got == 1) tell("{\"ready\":true}");
    }
  }
};

struct LinkRig : Rig {
  Relay relay;
  const std::string KEY = [this] { char h[3]; std::string s; for (uint8_t b : relay.key) snprintf(h, 3, "%02x", b), s += h; return s; }();
  Bulb& bootLinked(Reset why = Reset::PowerOn) {
    now = 1000;
    for (auto& s : chip.said) s.clear();
    bulb.reset(new Bulb(chip, flash, 0xABC123, &relay));
    relay.bulb = bulb.get();
    bulb->begin(why, now);
    return *bulb;
  }
  void live(uint32_t ms, uint32_t step = 50) { for (uint32_t t = 0; t < ms; t += step) { bulb->tick(now += step, wifi && bulb->station()); relay.work(); } }
  bool relayHeard(const std::string& part) { for (auto& s : relay.heard) if (s.find(part) != std::string::npos) return true; return false; }
  void start() {
    bootLinked();
    bulb->connected(0, now);
    say(R"({"wifi":{"ssid":"Home","pass":"password1"}})");
    wifi = true;
    live(20000);
    say(R"({"link":{"host":"relay.example.dev","key":")" + KEY + "\"}}");
    live(8000);
  }
};

static void linkComesUp() {
  LinkRig r;
  r.start();
  CHECK(r.heard(R"("link":"relay.example.dev")"));
  CHECK(r.relay.host == "relay.example.dev:80" && r.bulb->link().up());
  CHECK(r.relay.head.find("GET /bulb/ABC123?n=") == 0 && r.relay.head.find("\r\nHost: relay.example.dev\r\n") != std::string::npos);
  CHECK(r.relayHeard("\"hello\":\"aura-bulb\"") && r.relayHeard("\"id\":\"aurora\"") && r.relayHeard("\"mode\":\"white\""));
  CHECK(!r.relayHeard("UNREADABLE") && !r.relayHeard("password1"));
  // It comes back by itself after a power cut, and keeps the line alive when nothing happens.
  r.relay.heard.clear();
  r.bootLinked();
  r.live(6000);
  CHECK(r.bulb->link().up());
  r.live(300000);
  int pings = 0;
  for (auto& s : r.relay.heard) pings += s == "ping";
  CHECK(r.bulb->link().up() && pings >= 4 && pings <= 8);
  r.relay.give(r.relay.frame(9, "hey"));
  r.relay.work();
  CHECK(r.relayHeard("pong hey"));
}

static void relayMayOnlyChangeTheLight() {
  LinkRig r;
  r.start();
  r.relay.heard.clear();
  r.relay.tell(R"({"n":7,"on":true,"mode":"colour","hue":240,"sat":100,"bright":35})");
  r.relay.work();
  CHECK(r.relayHeard(R"("n":7)") && r.bulb->look().hue == 240 && r.bulb->look().val == 35 && r.bulb->look().level != 35);
  r.relay.tell(R"({"n":8,"mode":"white","bright":60})");
  CHECK(r.bulb->look().level == 60 && r.bulb->look().val == 35);
  r.relay.tell(R"({"n":9,"scene":"nonsense"})");
  r.relay.work();
  CHECK(r.relayHeard(R"("error":"not possible","on":true)"));
  // Right after power-on phones may change these. The relay never may.
  const Look before = r.bulb->look();
  const long writes = r.flash.writes;
  for (const char* bad : {R"({"wifi":{"ssid":"Evil","pass":"password1"}})", R"({"scan":true})", R"({"options":{"name":"Evil"}})", R"({"link":{}})",
                          R"({"update":{"size":300000,"md5":"0123456789abcdef0123456789abcdef"}})", R"({"wiring":{"red":0}})", R"({"test":1})", R"({"live":[1,100,100]})",
                          R"({"alarm":{"slot":0,"hour":1,"minute":1,"does":"off"}})", R"({"effect":{"slot":1}})", R"({"sleep":{"minutes":1}})", R"({"time":{"epoch":1800000000}})", "[]", "{", "null"}) r.relay.tell(bad);
  r.live(200);
  CHECK(r.bulb->look() == before && r.bulb->link().up() && !r.bulb->updating() && r.chip.scans == 0 && !r.bulb->inSetup());
  CHECK(r.flash.writes == writes);
  r.say(R"({"get":true})");
  CHECK(!r.heard("Evil"));
}

static void relayHearsWherethingsSettle() {
  LinkRig r;
  r.start();
  r.relay.heard.clear();
  for (int i = 1; i <= 100; i++) { r.say("{\"mode\":\"white\",\"level\":" + std::to_string(i) + "}"); r.live(50); }
  r.live(3000);
  CHECK(r.relay.heard.size() >= 2 && r.relay.heard.size() <= 5 && r.relay.heard.back().find("\"level\":100") != std::string::npos);
  r.relay.heard.clear();
  r.say(R"({"alarm":{"slot":0,"hour":6,"minute":30,"does":"on"}})");
  r.say(R"({"effect":{"slot":1,"name":"Dusk","motion":"drift","step":5000,"shades":[[265,80,70]]}})");
  r.live(3000);
  CHECK(r.relayHeard("Dusk") && !r.relayHeard("alarm"));
}

static void linkResistsAttacks() {
  LinkRig r;
  r.start();
  const Look before = r.bulb->look();
  std::string recorded = r.relay.sealed(R"({"on":false})");
  r.relay.sent--;
  r.relay.give(recorded);
  CHECK(!r.bulb->look().on);
  r.say(R"({"on":true})");
  r.relay.give(recorded);  // Played back.
  CHECK(r.bulb->look() == before && !r.bulb->link().up());
  r.live(10000);
  CHECK(r.bulb->link().up());
  std::string changed = r.relay.sealed(R"({"on":false})");
  changed[8] ^= 1;
  r.relay.give(changed);
  CHECK(r.bulb->look().on && !r.bulb->link().up());
  r.live(20000);
  CHECK(r.bulb->link().up());
  r.relay.give(r.relay.frame(2, "short"));
  CHECK(!r.bulb->link().up());
  // Someone else answers in the relay's place.
  r.relay.honest = false;
  r.relay.heard.clear();
  r.live(120000);
  CHECK(!r.bulb->link().up() && !r.relayHeard("aurora"));
  // Anything at all may arrive.
  r.relay.honest = true;
  std::mt19937 rnd(5);
  for (int round = 0; round < 400; round++) {
    r.live(6000, 500);
    std::string junk;
    for (int i = int(rnd() % 1500); i > 0; i--) junk += char(rnd());
    if (round % 3 == 0) junk = r.relay.frame(int(rnd() % 16), junk);
    r.relay.give(junk);
  }
  CHECK(r.bulb->look() == before);
  r.live(700000, 200);
  CHECK(r.bulb->link().up());
}

static void linkIsPatient() {
  LinkRig r;
  r.start();
  r.relay.reachable = false;
  r.relay.opens = 0;
  r.bulb->link().closed();
  r.live(3600000, 200);
  CHECK(r.relay.opens >= 9 && r.relay.opens <= 25);  // An hour without internet.
  r.relay.reachable = true;
  r.live(460000, 200);
  CHECK(r.bulb->link().up());
  r.relay.status = "403 Forbidden";  // The relay forgot this bulb.
  r.bulb->link().closed();
  r.relay.opens = 0;
  r.live(3600000, 200);
  CHECK(r.relay.opens >= 5 && r.relay.opens <= 8);
  r.relay.status = "101 Switching Protocols";
  r.live(610000, 200);
  CHECK(r.bulb->link().up());
  r.wifi = false;
  r.live(1000);
  CHECK(!r.bulb->link().up());
  r.wifi = true;
  r.live(6000);
  CHECK(r.bulb->link().up());
}

static void linkingNeedsTheWallSwitch() {
  LinkRig r;
  r.start();
  const std::string good = R"({"link":{"host":"other.dev:8080","key":")" + r.KEY + "\"}}";
  for (const char* bad : {R"({"link":{"host":"a.dev"}})", R"({"link":{"host":"a.dev","key":"12"}})", R"({"link":{"host":5}})"}) { r.chip.said[0].clear(); r.say(bad); CHECK(r.heard("bad link")); }
  r.chip.said[0].clear();
  r.say(R"({"link":{"host":"a.dev\r\nX: y","key":")" + r.KEY + "\"}}");
  CHECK(r.heard("bad link") && r.bulb->link().up());
  r.live(310000, 200);
  r.chip.said[0].clear();
  r.say(good);
  CHECK(r.heard("locked") && r.relay.host == "relay.example.dev:80");
  r.bootLinked();
  r.bulb->connected(0, r.now);
  r.live(3000);
  r.say(good);
  r.live(6000);
  CHECK(r.relay.host == "other.dev:8080" && r.relay.head.find("Host: other.dev:8080\r\n") != std::string::npos && r.bulb->link().up());
  r.say(R"({"link":{}})");
  r.relay.opens = 0;
  r.live(60000);
  CHECK(!r.bulb->link().up() && r.relay.opens == 0);
  r.bootLinked();
  r.live(60000);
  CHECK(r.relay.opens == 0);
  // During an update the line is closed, and a phone can still finish it.
  r.bulb->connected(0, r.now);
  r.live(2000);
  r.say(good);
  r.live(6000);
  CHECK(r.bulb->link().up());
  r.say(R"({"update":{"size":300000,"md5":"0123456789abcdef0123456789abcdef"}})");
  r.live(200);
  CHECK(r.bulb->updating() && !r.bulb->link().up());
}

static std::string valueOf(LinkRig& r, const std::string& key, uint8_t c = 0) {
  for (auto& s : r.chip.said[c]) {
    size_t at = s.find("\"" + key + "\":\"");
    if (at != std::string::npos) return s.substr(at + key.size() + 4, s.find('"', at + key.size() + 4) - at - key.size() - 4);
  }
  return "";
}

static std::string proof(LinkRig& r, uint8_t keyByte, uint8_t c = 0) {
  uint8_t key[32], out[32], text[28];
  memset(key, keyByte, sizeof key);
  memcpy(text, "aura-owner 1", 12);
  std::string ask = valueOf(r, "ask", c), hex;
  for (int i = 0; i < 16; i++) text[12 + i] = uint8_t(std::stoi(ask.substr(2 * i, 2), nullptr, 16));
  r.relay.hmac(key, text, sizeof text, out);
  char h[3];
  for (uint8_t b : out) snprintf(h, 3, "%02x", b), hex += h;
  return "{\"unlock\":\"" + hex + "\"}";
}

static std::string owner(uint8_t keyByte) {
  char h[3];
  snprintf(h, 3, "%02x", keyByte);
  std::string k;
  for (int i = 0; i < 32; i++) k += h;
  return "{\"owner\":\"" + k + "\"}";
}

static const char* const UPDATE = R"({"update":{"size":300000,"md5":"0123456789abcdef0123456789abcdef"}})";

/** What went wrong with 1.1.0: the bulb never noticed the wall switch, and nothing else could unlock it. */
static void ownersAreNeverLockedOut() {
  LinkRig r;
  r.start();
  auto connect = [&](Reset why, uint32_t wait) { r.bootLinked(why); r.live(wait, 200); r.bulb->connected(0, r.now); r.live(3000); };
  auto refused = [&] { r.chip.said[0].clear(); r.say(R"({"test":-1})"); return r.heard("locked"); };
  connect(Reset::Restart, 400000);
  CHECK(r.heard("\"owned\":false") && refused());
  r.say(owner(0x11));  // The first phone, long after the start, on a bulb that never saw a power-on.
  CHECK(r.heard("\"owner\":\"saved\"") && !refused());

  connect(Reset::Restart, 400000);
  CHECK(r.heard("\"owned\":true"));
  const std::string right = proof(r, 0x11), wrong = proof(r, 0x22);
  r.say(wrong);
  CHECK(refused());
  r.say(owner(0x22));  // A stranger on the same Wi-Fi.
  CHECK(refused());
  for (const char* bad : {R"({"unlock":""})", R"({"unlock":5})", R"({"unlock":"zz"})", R"({"owner":""})", R"({"owner":"12"})"}) { r.say(bad); CHECK(refused()); }
  r.say(right);
  CHECK(!refused());
  r.bulb->connected(1, r.now);  // It holds for this connection only.
  r.live(3000);
  r.chip.said[1].clear();
  r.say(right, 1);
  r.say(R"({"test":-1})", 1);
  CHECK(r.heard("locked", 1) && !r.heard("\"unlock\"", 1));
  r.say(UPDATE);
  CHECK(r.heard("\"update\":\"ready\"") && r.bulb->updating());

  connect(Reset::Restart, 400000);
  r.say(right);  // Recorded earlier.
  CHECK(refused());

  // A new phone gets in with the wall switch, and the first one stays an owner.
  connect(Reset::PowerOn, 0);
  r.say(owner(0x22));
  connect(Reset::Restart, 400000);
  r.say(proof(r, 0x22));
  CHECK(!refused());
  connect(Reset::Restart, 400000);
  r.say(proof(r, 0x11));
  CHECK(!refused());
  for (uint8_t k = 0x33; k <= 0x35; k++) r.say(owner(k));
  connect(Reset::Restart, 400000);
  r.say(proof(r, 0x11));
  CHECK(refused());  // Five phones: the oldest made room.
  connect(Reset::Restart, 400000);
  r.say(proof(r, 0x35));
  CHECK(!refused());
  const long writes = r.flash.writes;
  r.say(owner(0x35));
  CHECK(r.flash.writes == writes);
  // The relay can't become one.
  r.relay.tell(owner(0x66));
  connect(Reset::Restart, 400000);
  r.say(proof(r, 0x66));
  CHECK(refused());
}

int main() {
  struct { const char* name; void (*run)(); } tests[] = {
      {"storage survives power cuts", storageSurvivesPowerCuts}, {"storage starts on leftover data", storageStartsOnLeftoverData},
      {"storage is gentle on flash and grows", storageIsGentleOnFlashAndGrows}, {"light stays within the power supply", lightStaysWithinThePowerSupply},
      {"light looks right", lightLooksRight}, {"fades have no jumps", fadesHaveNoJumps}, {"wall switch opens setup", wallSwitchOpensSetup},
      {"switched on at the wall means light", switchedOnAtTheWallMeansLight}, {"crashes fall back to plain light", crashesFallBackToPlainLight},
      {"joins wifi", joinsWifi}, {"controls", controls}, {"strangers cannot cause harm", strangersCannotCauseHarm},
      {"split packets and several phones", splitPacketsAndSeveralPhones}, {"settings need the wall switch", settingsNeedTheWallSwitch},
      {"wiring", wiring}, {"updates", updates}, {"nothing flashes too fast", nothingFlashesTooFast},
      {"effects are all different and keep time", effectsAreAllDifferentAndKeepTime}, {"schedules", schedules}, {"schedules run for months", schedulesRunForMonths},
      {"sunrise and sleep", sunriseAndSleep}, {"own effects", ownEffects}, {"options and wall flicks", optionsAndWallFlicks}, {"music and daylight", musicAndDaylight}, {"greeting never holds up the light", greetingNeverHoldsUpTheLight},
      {"link comes up", linkComesUp}, {"relay may only change the light", relayMayOnlyChangeTheLight}, {"relay hears where things settle", relayHearsWherethingsSettle},
      {"link resists attacks", linkResistsAttacks}, {"link is patient", linkIsPatient}, {"linking needs the wall switch", linkingNeedsTheWallSwitch}, {"owners are never locked out", ownersAreNeverLockedOut}};
  int failed = 0;
  for (auto& t : tests) {
    failures = 0;
    auto start = std::chrono::steady_clock::now();
    t.run();
    long ms = long(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count());
    printf("%s  %s (%ld ms)\n", failures ? "FAIL" : "ok  ", t.name, ms);
    failed += failures > 0;
  }
  printf("%d of %d passed, %d checks\n", int(sizeof tests / sizeof *tests) - failed, int(sizeof tests / sizeof *tests), checks);
  return failed;
}
