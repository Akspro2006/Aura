#include "light.h"

#include <math.h>

namespace {
const float GAMMA = 2.2f;
const float DIMMEST = 0.12f;  // Perceived level at 1%, so the lowest setting is still visible.
const uint32_t LIVE_MS = 1500;

// The shortest step each motion may take at any speed. Together with the shapes below, this keeps every effect under
// three flashes a second, the accepted limit for people with photosensitive epilepsy.
const uint16_t SHORTEST[MOTIONS] = {400, 400, 1200, 400, 900, 3000, 1000, 600};

template <typename T> T clampTo(T v, T lo, T hi) { return v < lo ? lo : v > hi ? hi : v; }
float mix(float a, float b, float t) { return a + (b - a) * t; }
float smooth(float t) { return t * t * (3 - 2 * t); }
float perceived(float percent) { return DIMMEST + (1 - DIMMEST) * (percent - 1) / 99.0f; }
Duty blend(const Duty& a, const Duty& b, float t) {
  Duty d;
  for (int i = 0; i < CHANNELS; i++) d.ch[i] = mix(a.ch[i], b.ch[i], t);
  return d;
}
Duty scaled(Duty d, float by) {
  for (float& c : d.ch) c *= by;
  return d;
}

Duty shadeToDuty(float hue, float sat, float val) {
  Duty d;
  if (sat <= 0) {
    d.ch[COLD] = val / 100.0f;
    return d;
  }
  for (int i = RED; i <= BLUE; i++) {
    // Distance of this channel's peak (0, 120 or 240 degrees) from the hue, folded to 0..180.
    float far = fabsf(fmodf(hue - i * 120.0f + 540.0f, 360.0f) - 180.0f);
    d.ch[i] = (1 - sat / 100.0f * (1 - clampTo(2 - far / 60.0f, 0.0f, 1.0f))) * val / 100.0f;
  }
  return d;
}
Duty shadeToDuty(const Shade& s) { return shadeToDuty(s.hue, s.sat, s.val); }

/** A repeatable random number between 0 and 1 for each [n]. */
float dice(uint32_t n) {
  n = (n ^ 61u) ^ (n >> 16);
  n *= 9u;
  n ^= n >> 4;
  n *= 0x27d4eb2du;
  return ((n ^ (n >> 15)) & 0xFFFF) / 65535.0f;
}

/** Smooth random movement between 0 and 1. It turns at most once per 170 ms, so it cannot reach three flashes a second. */
float noise(uint32_t t) { return mix(dice(t / 170), dice(t / 170 + 1), smooth((t % 170) / 170.0f)); }

/** A flash that starts at 0 ms, peaks after [rise] and dies away over [fall]. */
float flash(float ms, float rise, float fall) {
  if (ms <= 0 || ms >= rise + fall) return 0;
  if (ms < rise) return ms / rise;
  float left = 1 - (ms - rise) / fall;
  return left * left;
}
}  // namespace

const char* const MOTION_NAMES[MOTIONS] = {"drift", "jump", "breathe", "flicker", "pulse", "storm", "burst", "screen"};

const Effect EFFECTS[] = {
    {"fireside", "Fireside", "calm", {Motion::Flicker, 3, 1700, {{22, 96, 100}, {30, 88, 90}, {14, 100, 78}}}},
    {"candle", "Candle", "calm", {Motion::Flicker, 2, 2600, {{32, 80, 60}, {28, 88, 50}}}},
    {"aurora", "Aurora", "calm", {Motion::Drift, 4, 6000, {{140, 85, 90}, {172, 80, 85}, {268, 70, 80}, {155, 90, 70}}}},
    {"ocean", "Ocean", "calm", {Motion::Drift, 3, 5000, {{205, 90, 85}, {188, 75, 95}, {228, 95, 70}}}},
    {"sunset", "Sunset", "calm", {Motion::Drift, 4, 9000, {{28, 90, 100}, {10, 88, 90}, {335, 70, 85}, {280, 60, 65}}}},
    {"forest", "Forest", "calm", {Motion::Drift, 3, 7000, {{115, 75, 70}, {88, 70, 80}, {150, 80, 60}}}},
    {"lava", "Lava lamp", "calm", {Motion::Drift, 3, 5000, {{4, 100, 95}, {18, 100, 100}, {345, 95, 80}}}},
    {"galaxy", "Galaxy", "calm", {Motion::Drift, 4, 8000, {{265, 85, 70}, {225, 95, 60}, {300, 75, 80}, {245, 90, 45}}}},
    {"blossom", "Blossom", "calm", {Motion::Drift, 3, 7000, {{335, 50, 95}, {320, 35, 90}, {350, 60, 85}}}},
    {"winter", "Winter", "calm", {Motion::Drift, 3, 7000, {{200, 35, 90}, {215, 60, 80}, {190, 20, 95}}}},
    {"breathe", "Slow breathing", "calm", {Motion::Breathe, 1, 8000, {{190, 60, 80}}}},
    {"tv", "TV at home", "calm", {Motion::Screen, 4, 1400, {{215, 30, 80}, {205, 45, 60}, {35, 30, 75}, {220, 15, 95}}}},
    {"rainbow", "Rainbow", "lively", {Motion::Drift, 6, 2600, {{0, 100, 100}, {60, 100, 100}, {120, 100, 100}, {180, 100, 100}, {240, 100, 100}, {300, 100, 100}}}},
    {"party", "Party", "lively", {Motion::Jump, 6, 900, {{0, 100, 100}, {300, 100, 100}, {50, 100, 100}, {185, 100, 100}, {120, 100, 100}, {265, 100, 100}}}},
    {"neon", "Neon city", "lively", {Motion::Jump, 3, 2600, {{310, 100, 100}, {185, 100, 100}, {275, 100, 95}}}},
    {"storm", "Thunderstorm", "lively", {Motion::Storm, 3, 6000, {{222, 85, 34}, {235, 80, 24}, {0, 0, 100}}}},
    {"fireworks", "Fireworks", "lively", {Motion::Burst, 6, 2400, {{240, 90, 14}, {45, 90, 100}, {350, 90, 100}, {130, 90, 100}, {200, 80, 100}, {300, 80, 100}}}},
    {"heartbeat", "Heartbeat", "lively", {Motion::Pulse, 1, 1300, {{352, 100, 100}}}},
    {"diwali", "Diwali", "festive", {Motion::Flicker, 4, 1800, {{38, 92, 100}, {28, 100, 90}, {330, 85, 90}, {45, 85, 100}}}},
    {"holi", "Holi", "festive", {Motion::Jump, 5, 1500, {{330, 90, 100}, {50, 95, 100}, {130, 85, 90}, {200, 90, 100}, {275, 80, 95}}}},
    {"christmas", "Christmas", "festive", {Motion::Jump, 3, 2500, {{0, 100, 95}, {125, 100, 80}, {42, 85, 95}}}},
    {"halloween", "Halloween", "festive", {Motion::Flicker, 3, 2400, {{24, 100, 95}, {275, 95, 70}, {20, 100, 80}}}},
    {"romance", "Romance", "festive", {Motion::Breathe, 2, 6000, {{345, 90, 80}, {330, 75, 70}}}},
};
const uint8_t EFFECT_COUNT = sizeof(EFFECTS) / sizeof(EFFECTS[0]);

void Look::tidy() {
  on = on ? 1 : 0;
  day = day ? 1 : 0;
  if (static_cast<uint8_t>(mode) > static_cast<uint8_t>(Mode::Scene)) mode = Mode::White;
  level = clampTo<uint8_t>(level, 1, 100);
  warmth = clampTo<uint8_t>(warmth, 0, 100);
  hue %= 360;
  sat = clampTo<uint8_t>(sat, 0, 100);
  val = clampTo<uint8_t>(val, 1, 100);
  speed = clampTo<uint8_t>(speed, 1, 100);
  if (scene >= EFFECT_COUNT && scene < OWN) scene = 0;
}

bool Look::operator==(const Look& o) const {
  return on == o.on && mode == o.mode && level == o.level && warmth == o.warmth && hue == o.hue && sat == o.sat &&
         val == o.val && scene == o.scene && speed == o.speed && day == o.day;
}

void Light::fade(uint32_t now, uint16_t ms) {
  from_ = shown_;
  fadeStart_ = now;
  fadeMs_ = ms;
}

void Light::show(const Look& look, const Pattern& pattern, uint32_t now, bool hasWarm, uint16_t switchMs) {
  if (started_) step(now);
  // Slider movements follow the finger; switching and changing mode fade gently.
  bool sameKind = started_ && !isLive_ && look.on == look_.on && look.mode == look_.mode && look.scene == look_.scene;
  if (!started_ || look.mode != look_.mode || look.scene != look_.scene) effectMs_ = 0;
  if (!started_) steppedAt_ = now;
  look_ = look;
  pattern_ = pattern;
  pattern_.count = clampTo<uint8_t>(pattern_.count, 1, MAX_SHADES);
  uint16_t shortest = SHORTEST[static_cast<uint8_t>(pattern_.motion)];
  if (pattern_.stepMs < shortest) pattern_.stepMs = shortest;
  pace_ = fminf(powf(2, (look.speed - 50) / 31.5f), pattern_.stepMs / static_cast<float>(shortest));  // a third to three times
  hasWarm_ = hasWarm;
  isLive_ = false;
  started_ = true;
  fade(now, sameKind ? 150 : switchMs);
}

void Light::ramp(Ramp kind, uint32_t ms, uint32_t now) {
  if (kind != Ramp::None || ramp_ != Ramp::None) fade(now, 600);
  ramp_ = kind;
  rampStart_ = now;
  rampMs_ = ms ? ms : 1;
}

void Light::live(const Shade& shade, uint32_t now) {
  step(now);
  live_ = shade;
  liveAt_ = now;
  isLive_ = true;
  fade(now, 100);
}

Duty Light::white(float level, float warmth) const {
  Duty d;
  float warm = warmth / 100.0f;
  if (hasWarm_) {
    d.ch[COLD] = level * powf(1 - warm, 1 / GAMMA);
    d.ch[WARM] = level * powf(warm, 1 / GAMMA);
  } else {
    // Without warm LEDs, some of the white makes room for red and a little green.
    d.ch[COLD] = level * powf(1 - 0.6f * warm, 1 / GAMMA);
    d.ch[RED] = level * powf(warm, 1 / GAMMA);
    d.ch[GREEN] = level * powf(0.35f * warm, 1 / GAMMA);
  }
  return d;
}

Duty Light::effect(uint32_t t, float level) const {
  const Pattern& p = pattern_;
  const uint32_t n = t / p.stepMs;
  const float ms = static_cast<float>(t % p.stepMs), part = ms / p.stepMs;
  auto shade = [&](uint32_t i) { return shadeToDuty(p.shades[i % p.count]); };
  auto drift = [&] { return blend(shade(n), shade(n + 1), smooth(part)); };
  Duty d;
  switch (p.motion) {
    case Motion::Drift:
      d = drift();
      break;
    case Motion::Jump:
      d = blend(shade(n + p.count - 1), shade(n), smooth(clampTo(ms / 160, 0.0f, 1.0f)));
      break;
    case Motion::Breathe:
      d = scaled(shade(n), 0.15f + 0.85f * smooth(1 - fabsf(2 * part - 1)));
      break;
    case Motion::Flicker:
      d = scaled(drift(), 0.78f + 0.22f * noise(static_cast<uint32_t>(t / fmaxf(pace_, 1))));  // never faster than real time
      break;
    case Motion::Pulse: {
      float first = 1 - fabsf(part - 0.12f) / 0.12f, second = 1 - fabsf(part - 0.40f) / 0.16f;
      d = scaled(shade(n), 0.3f + 0.7f * smooth(clampTo(fmaxf(first, second * 0.8f), 0.0f, 1.0f)));
      break;
    }
    case Motion::Storm: {
      float since = ms - p.stepMs * (0.1f + 0.5f * dice(n * 2));
      float bright = flash(since, 40, 300);
      if (dice(n * 2 + 1) > 0.4f) bright = fmaxf(bright, 0.8f * flash(since - 420, 40, 450));
      Duty clouds = p.count > 2 ? blend(shade(0), shade(1), noise(t / 12)) : shade(0);
      d = blend(clouds, shade(p.count - 1), bright);
      break;
    }
    case Motion::Burst: {
      uint32_t which = p.count > 1 ? 1 + static_cast<uint32_t>(dice(n) * 997) % (p.count - 1) : 0;
      d = blend(shade(0), shade(which), flash(ms - p.stepMs * 0.2f * dice(n + 77), 80, p.stepMs * 0.7f));
      break;
    }
    case Motion::Screen: {
      auto picture = [&](uint32_t i) { return scaled(shade(static_cast<uint32_t>(dice(i) * 997)), 0.45f + 0.55f * dice(i + 5000)); };
      d = blend(picture(n), picture(n + 1), smooth(clampTo((ms - p.stepMs + 250) / 250, 0.0f, 1.0f)));
      break;
    }
  }
  return scaled(d, level);
}

Duty Light::target(uint32_t now) const {
  if (isLive_) return live_.val ? shadeToDuty(live_) : Duty();
  if (!look_.on) return Duty();
  float f = ramp_ == Ramp::None ? 0 : clampTo((now - rampStart_) / static_cast<float>(rampMs_), 0.0f, 1.0f);
  float warmth = static_cast<float>(look_.day && dayWarmth_ >= 0 ? dayWarmth_ : look_.warmth);
  if (ramp_ == Ramp::Sunrise) {
    // Deep red, then orange, then the white the person wakes up to.
    Duty sky = scaled(shadeToDuty(6 + 26 * f, 100 - 15 * f, 100), DIMMEST + (1 - DIMMEST) * clampTo(f / 0.6f, 0.0f, 1.0f));
    return blend(sky, white(perceived(look_.level), warmth), smooth(clampTo((f - 0.45f) / 0.55f, 0.0f, 1.0f)));
  }
  Duty d;
  if (look_.mode == Mode::White) {
    d = white(perceived(look_.level), warmth);
  } else if (look_.mode == Mode::Colour) {
    d = scaled(shadeToDuty(look_.hue, look_.sat > 0 ? look_.sat : 0.01f, 100), perceived(look_.val));
  } else {
    d = effect(effectMs_, perceived(look_.level));
  }
  return ramp_ == Ramp::Sleep ? scaled(d, 1 - 0.93f * f) : d;
}

Duty Light::step(uint32_t now) {
  effectPart_ += clampTo<uint32_t>(now - steppedAt_, 0, 200) * pace_;
  uint32_t whole = static_cast<uint32_t>(effectPart_);
  effectMs_ += whole;
  effectPart_ -= whole;
  steppedAt_ = now;
  if (isLive_ && now - liveAt_ >= LIVE_MS) {
    isLive_ = false;
    fade(now, 400);
  }
  uint32_t passed = now - fadeStart_;
  float t = passed >= fadeMs_ ? 1 : smooth(passed / static_cast<float>(fadeMs_));
  shown_ = blend(from_, target(now), t);
  // White and colour LEDs share one power supply. Every look stays within what one side uses alone, and so does any
  // fade between two looks, because x^2.2 curves upwards: a mix never needs more than the larger of its two ends.
  Duty out;
  for (int i = 0; i < CHANNELS; i++) out.ch[i] = powf(shown_.ch[i], GAMMA);
  return out;
}
