#pragma once
#include <ArduinoJson.h>

#include "journal.h"
#include "light.h"
#include "link.h"

#define BULB_VERSION "1.3.0"

/** What the bulb needs from the chip, or from the PC when it is simulated. */
struct Platform {
  virtual void send(uint8_t client, const char* line) = 0;  // adds the line break
  virtual void close(uint8_t client) = 0;                   // does not call Bulb::gone
  virtual void scan() = 0;                                  // the result arrives through Bulb::scanned
  virtual bool updateBegin(uint32_t size, const char* md5) = 0;
  virtual bool updateWrite(const uint8_t* data, size_t bytes) = 0;
  virtual bool updateEnd() = 0;  // checks the MD5 and marks the new software for the next start
  virtual void updateAbort() = 0;
  virtual void restart() = 0;
  virtual ~Platform() {}
};

enum class Reset : uint8_t { PowerOn, Crash, Restart };

struct Network {
  char ssid[33];
  int8_t rssi;
  bool open;
};

/** Everything that makes this a bulb, apart from the chip itself. */
class Bulb {
 public:
  static const uint8_t CLIENTS = 4;  // phones, on this Wi-Fi
  static const uint8_t PIN_COUNT = 5;
  static const uint8_t PINS[PIN_COUNT];  // the only chip pins that are safe to drive on this kind of module
  static const uint8_t NO_PIN = 255;
  static const uint16_t FULL = 1023;
  static const uint8_t FLASH_SECTORS = 14;
  static const uint8_t ALARMS = 8;
  static const uint8_t OWN_EFFECTS = 8;
  static const uint8_t OWNERS = 4;

  Bulb(Platform& platform, Flash& flash, uint32_t id, Line* line = nullptr);

  void begin(Reset why, uint32_t now);
  void tick(uint32_t now, bool wifiUp);
  /** Level for each of PINS, 0..FULL. */
  const uint16_t* levels(uint32_t now);

  void connected(uint8_t client, uint32_t now);
  void gone(uint8_t client);
  void receive(uint8_t client, const uint8_t* data, size_t bytes, uint32_t now);
  void scanned(const Network* list, int count);
  /** Seconds since 1970, from the network or from a phone. */
  void setClock(uint32_t epoch, uint32_t now);

  // What the Wi-Fi radio should be doing. A new attempt number means: connect again with ssid() and pass().
  bool accessPoint() const { return net_ != Net::Normal; }
  bool station() const { return net_ != Net::Setup; }
  uint32_t attempt() const { return attempt_; }
  const char* ssid() const { return net_ == Net::Trying ? offer_.ssid : config_.ssid; }
  const char* pass() const { return net_ == Net::Trying ? offer_.pass : config_.pass; }
  const char* setupName() const { return setupName_; }
  static const char* setupPass() { return "aurabulb"; }
  const char* announcement();

  const Look& look() const { return look_; }
  bool inSetup() const { return net_ == Net::Setup || net_ == Net::Trying; }
  bool trusted() const { return justPowered_ || inSetup(); }
  bool updating() const { return updater_ != NOBODY; }
  /** The connection to the relay for Google Home and SmartThings, if this bulb has one. */
  Link& link() { return link_; }

 private:
  static const uint8_t NOBODY = 255;
  static const uint8_t REMOTE = CLIENTS;  // The relay is treated like one more phone that may only change the light.
  static const uint16_t LINE = 512;
  enum class Net : uint8_t { Setup, Trying, Linger, Normal };

  struct Config {
    char ssid[33] = "";
    char pass[65] = "";
    uint8_t pin[CHANNELS] = {0, 2, 4, 1, NO_PIN};  // index into PINS for red, green, blue, cold, warm
    uint8_t spare = 0;
  };
  static_assert(sizeof(Config) == 104, "Config is stored in flash");
  struct LinkConfig {
    char host[64] = "";
    uint8_t key[32] = {0};
  };
  static_assert(sizeof(LinkConfig) == 96, "LinkConfig is stored in flash");
  /** Keys of the phones that may update and set up this bulb at any time. */
  struct Owners {
    uint8_t key[OWNERS][32] = {};
    uint8_t count = 0, spare[3] = {0, 0, 0};
  };
  static_assert(sizeof(Owners) == 132, "Owners is stored in flash");
  enum Does : uint8_t { NOTHING, TURN_OFF, TURN_ON, SUNRISE, PLAY, DOES };
  struct Alarm {
    uint8_t on = 0, hour = 0, minute = 0;
    uint8_t days = 0;  // one bit per weekday from Monday, or 0 for just once
    uint8_t does = NOTHING;
    uint8_t minutes = 20;  // length of a sunrise
    uint8_t level = 100, scene = 0;
  };
  enum Wake : uint8_t { LAST_LOOK, AS_BEFORE, BRIGHT, WAKES };
  struct Options {
    char name[33] = "";
    uint8_t wake = LAST_LOOK;  // what switching it on at the wall does
    uint8_t flick = 0;         // quick flicks of the wall switch pick bright light or a night light
    uint8_t fade = 4;          // tenths of a second for switching
    int16_t offset = 0;        // minutes ahead of UTC
    uint8_t spare[2] = {0, 0};
    Alarm alarms[ALARMS];
  };
  static_assert(sizeof(Options) == 104, "Options is stored in flash");
  struct OwnEffect {
    char name[24] = "";
    Pattern pattern;
    uint8_t used = 0, spare[3] = {0, 0, 0};
  };
  static_assert(sizeof(OwnEffect) == 56, "OwnEffect is stored in flash");
  struct Own {
    OwnEffect effect[OWN_EFFECTS];
  };
  struct Boots {
    uint8_t quick = 0, crashes = 0, spare[2] = {0, 0};
  };
  struct Client {
    bool open = false, owner = false;
    uint8_t ask[16] = {0};  // a random number that only an owner can answer
    uint8_t greeting = 0;  // the next line of the greeting, or 0 when it is done
    uint16_t used = 0;
    char line[LINE];
  };

  void command(uint8_t client, JsonObjectConst in, uint32_t now);
  bool refuse(uint8_t client, const char* why);
  bool changeLook(uint8_t client, JsonObjectConst in);
  void changeOptions(uint8_t client, JsonObjectConst in);
  void changeAlarm(uint8_t client, JsonObjectConst in);
  void changeEffect(uint8_t client, JsonObjectConst in);
  void setSleep(uint8_t client, JsonObjectConst in);
  void setLive(uint8_t client, JsonArrayConst in);
  void setTime(uint8_t client, JsonObjectConst in);
  void runClock();
  void fire(Alarm& alarm);
  void rest(Does kind, uint32_t ms, bool dim);
  void endRest();
  void lookChanged();
  void showLook();
  void changed(uint8_t what);
  void saveChanges();
  int32_t localMinute() const;
  Pattern patternOf(uint8_t scene) const;
  void nameScene(uint8_t scene, char out[16]) const;
  int findScene(const char* id) const;
  bool mayManage(uint8_t client) const { return trusted() || clients_[client].owner; }
  void addOwner(uint8_t client, const char* hex);
  void unlock(uint8_t client, const char* hex);
  void remoteCommand(JsonObjectConst in);
  void changeLink(uint8_t client, JsonObjectConst in);
  void followLink(bool online);
  void offerWifi(uint8_t client, JsonObjectConst in, uint32_t now);
  void rewire(uint8_t client, JsonObjectConst in);
  void beginUpdate(uint8_t client, JsonObjectConst in, uint32_t now);
  void updateBytes(const uint8_t* data, size_t bytes, uint32_t now);
  void endUpdate(const char* problem);
  void setNet(Net net, uint32_t now);
  void send(uint8_t client, JsonDocument& doc);
  void sendAll(JsonDocument& doc, bool state = false);
  void say(uint8_t client, const char* key, const char* value);
  void sayAll(const char* key, const char* value);
  void greet(uint8_t client);
  void fillState(JsonDocument& doc) const;
  void fillOptions(JsonDocument& doc) const;
  void fillAlarm(JsonDocument& doc, uint8_t slot) const;
  void fillEffect(JsonDocument& doc, uint8_t scene) const;
  bool hasWarm() const { return config_.pin[WARM] != NO_PIN; }

  Platform& platform_;
  Journal boots_, looks_, configs_, optionsSaved_, ownSaved_, linkSaved_, ownersSaved_;
  Boots boot_;
  Look look_;
  Config config_, offer_;
  Options options_;
  Own own_;
  Light light_;
  Client clients_[CLIENTS + 1];
  LinkConfig linkConfig_;
  Owners owners_;
  Line* line_;
  Link link_;
  Look remoteLook_;  // what the relay was last told
  uint16_t levels_[PIN_COUNT];

  uint32_t id_, bootAt_ = 0, netAt_ = 0, wifiSeen_ = 0, attempt_ = 0;
  uint32_t changedAt_ = 0, toldAt_ = 0, testAt_ = 0, restartAt_ = 0, updateAt_ = 0;
  Net net_ = Net::Setup;
  bool justPowered_ = false, quickOpen_ = false, crashOpen_ = false;
  bool untold_ = false, restarting_ = false;
  enum : uint8_t { LOOK = 1, OPTIONS = 2, OWN = 4 };
  uint8_t unsaved_ = 0;

  uint32_t now_ = 0, epoch_ = 0, epochAt_ = 0, restAt_ = 0, restMs_ = 0, remoteAt_ = 0;
  int32_t minute_ = 0;
  bool hasClock_ = false;
  Does rest_ = NOTHING;  // SUNRISE while waking, TURN_OFF while a sleep timer runs
  uint8_t previewFor_ = NOBODY;
  uint8_t testPin_ = NO_PIN, testFor_ = NOBODY, scanFor_ = NOBODY;

  uint8_t updater_ = NOBODY;
  uint32_t updateLeft_ = 0;
  uint8_t markAt_ = 0;
  bool marked_ = false, firstByte_ = false;

  char setupName_[20], announcement_[96];
};
