#pragma once
#include <stddef.h>
#include <stdint.h>

enum class Mode : uint8_t { White, Colour, Scene };

/** How an effect moves through its shades. Saved to flash by number, so only add at the end. */
enum class Motion : uint8_t { Drift, Jump, Breathe, Flicker, Pulse, Storm, Burst, Screen };
const uint8_t MOTIONS = 8;
extern const char* const MOTION_NAMES[MOTIONS];

/** What the person asked for. Saved to flash as it is, so only add fields at the end. */
struct Look {
  uint8_t on = 1;
  Mode mode = Mode::White;
  uint8_t level = 80;   // 1..100, brightness of white light and effects
  uint8_t warmth = 0;   // 0 cool .. 100 warm
  uint16_t hue = 30;    // 0..359
  uint8_t sat = 100;    // 0..100
  uint8_t val = 100;    // 1..100, brightness of colours
  uint8_t scene = 0;    // a number in EFFECTS, or OWN + slot
  uint8_t speed = 50;   // 1..100, 50 is the effect's natural pace
  uint8_t day = 0;      // white light follows the time of day
  uint8_t spare = 0;

  static const uint8_t OWN = 100;
  void tidy();
  bool operator==(const Look& o) const;
};
static_assert(sizeof(Look) == 12, "Look is stored in flash");

enum Channel { RED, GREEN, BLUE, COLD, WARM, CHANNELS };

/** One number per colour of LED, 0..1. */
struct Duty {
  float ch[CHANNELS] = {0, 0, 0, 0, 0};
};

/** Saturation 0 means the white LEDs. */
struct Shade {
  uint16_t hue;
  uint8_t sat, val;
};
static_assert(sizeof(Shade) == 4, "Shade is stored in flash");

const uint8_t MAX_SHADES = 6;

struct Pattern {
  Motion motion = Motion::Drift;
  uint8_t count = 1;
  uint16_t stepMs = 4000;  // time per shade, or per breath, beat, strike or burst
  Shade shades[MAX_SHADES] = {{30, 100, 100}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}};
};

struct Effect {
  const char *id, *name, *group;
  Pattern pattern;
};

/** Saved looks refer to these by position, so only add at the end. */
extern const Effect EFFECTS[];
extern const uint8_t EFFECT_COUNT;

enum class Ramp : uint8_t { None, Sunrise, Sleep };

/** Turns a Look into LED levels, fading between changes. */
class Light {
 public:
  void show(const Look& look, const Pattern& pattern, uint32_t now, bool hasWarm, uint16_t switchMs);
  /** Sunrise rises to the current look over [ms]. Sleep dims the current look to almost nothing. */
  void ramp(Ramp kind, uint32_t ms, uint32_t now);
  /** A colour that lasts a moment, for music. Without another one the look returns by itself. */
  void live(const Shade& shade, uint32_t now);
  /** Warmth for this time of day, used when the look follows the day. Negative when the time is unknown. */
  void daylight(int warmth) { dayWarmth_ = warmth; }
  Duty step(uint32_t now);

 private:
  void fade(uint32_t now, uint16_t ms);
  Duty target(uint32_t now) const;
  Duty white(float level, float warmth) const;
  Duty effect(uint32_t t, float level) const;

  Look look_;
  Pattern pattern_;
  Shade live_ = {0, 0, 0};
  Duty from_, shown_;  // perceived brightness, 0..1
  uint32_t fadeStart_ = 0, steppedAt_ = 0, rampStart_ = 0, rampMs_ = 1, liveAt_ = 0;
  uint32_t effectMs_ = 0;  // the effect's own clock, which runs faster or slower with its speed
  float effectPart_ = 0, pace_ = 1;
  uint16_t fadeMs_ = 0;
  int dayWarmth_ = -1;
  Ramp ramp_ = Ramp::None;
  bool hasWarm_ = false, started_ = false, isLive_ = false;
};
