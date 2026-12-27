// The chip side of the bulb: LEDs, flash, Wi-Fi and sockets. All decisions are made in lib/brain, which also runs on a PC.
#include <Arduino.h>
#include <ESP8266WiFi.h>
#include <Updater.h>
#include <WiFiUdp.h>
#include <Schedule.h>
#include <bearssl/bearssl.h>
#include <bulb.h>
#include <flash_hal.h>
#include <lwip/dns.h>

#include <time.h>

#include <memory>
#include <string>

static const uint16_t PORT = 7780, ANNOUNCE_PORT = 7781;
static const uint32_t SILENT_MS = 30000, REPLACE_MS = 12000, FRAME_MS = 10, ANNOUNCE_MS = 3000;

struct ChipFlash : Flash {
  bool read(uint32_t a, uint32_t* d, size_t n) override { return ESP.flashRead(FS_PHYS_ADDR + a, d, n); }
  bool write(uint32_t a, const uint32_t* d, size_t n) override { return ESP.flashWrite(FS_PHYS_ADDR + a, d, n); }
  bool erase(uint32_t s) override { return ESP.flashEraseSector(FS_PHYS_ADDR / SECTOR + s); }
};

static WiFiServer server(PORT);
static WiFiUDP udp;
static WiFiClient sockets[Bulb::CLIENTS];
static bool inUse[Bulb::CLIENTS];
static uint32_t heardAt[Bulb::CLIENTS];
static bool scanning = false;

struct Chip : Platform {
  void send(uint8_t c, const char* line) override {
    std::string text(line);
    text += '\n';
    // A phone that stopped listening is dropped here, and the loop then tells the bulb it has gone.
    if (sockets[c].write(text.data(), text.size()) != text.size()) sockets[c].stop();
  }
  void close(uint8_t c) override {
    sockets[c].flush(200);
    sockets[c].stop();
    inUse[c] = false;
  }
  void scan() override {
    WiFi.scanNetworks(true);
    scanning = true;
  }
  bool updateBegin(uint32_t size, const char* md5) override { return Update.begin(size, U_FLASH) && Update.setMD5(md5); }
  bool updateWrite(const uint8_t* d, size_t n) override { return Update.write(const_cast<uint8_t*>(d), n) == n; }
  bool updateEnd() override { return Update.end(); }
  void updateAbort() override { Update.end(); }  // Unfinished, so this discards it and the old software stays.
  void restart() override { ESP.restart(); }
};

/** The connection to the relay. Its encryption takes well under a millisecond per message. */
struct ChipLine : Line {
  WiFiClient socket;
  uint16_t port = 80;
  uint32_t attempt = 0;                      // so that a late answer from the last name lookup is ignored
  enum : uint8_t { IDLE, LOOKING, FOUND, FAILED } lookup = IDLE;
  ip_addr_t address;

  static void found(const char*, const ip_addr_t* ip, void* arg);
  void open(const char* host, uint16_t p) override {
    port = p;
    lookup = LOOKING;
    err_t e = dns_gethostbyname_addrtype(host, &address, found, reinterpret_cast<void*>(++attempt), LWIP_DNS_ADDRTYPE_IPV4);
    if (e == ERR_OK) lookup = FOUND;
    else if (e != ERR_INPROGRESS) lookup = FAILED;
  }
  bool write(const uint8_t* d, size_t n) override { return socket.write(d, n) == n; }
  void shut() override {
    attempt++;
    lookup = IDLE;
    socket.stop();
  }
  void random(uint8_t* out, size_t n) override { ESP.random(out, n); }
  void hmac(const uint8_t key[32], const uint8_t* data, size_t n, uint8_t out[32]) override {
    br_hmac_key_context k;
    br_hmac_context c;
    br_hmac_key_init(&k, &br_sha256_vtable, key, 32);
    br_hmac_init(&c, &k, 0);
    br_hmac_update(&c, data, n);
    br_hmac_out(&c, out);
  }
  bool crypt(bool seal, const uint8_t key[16], const uint8_t iv[12], uint8_t* data, size_t n, uint8_t tag[16]) override {
    static br_aes_small_ctr_keys aes;  // Kept off the small stack.
    static br_gcm_context gcm;
    br_aes_small_ctr_init(&aes, key, 16);
    br_gcm_init(&gcm, &aes.vtable, br_ghash_ctmul32);
    br_gcm_reset(&gcm, iv, 12);
    br_gcm_flip(&gcm);
    br_gcm_run(&gcm, seal, data, n);
    if (!seal) return br_gcm_check_tag(&gcm, tag);
    br_gcm_get_tag(&gcm, tag);
    return true;
  }
};

static ChipFlash flash;
static Chip chip;
static ChipLine line;
static Bulb bulb(chip, flash, ESP.getChipId(), &line);

void ChipLine::found(const char*, const ip_addr_t* ip, void* arg) {
  if (reinterpret_cast<uint32_t>(arg) != line.attempt || line.lookup != LOOKING) return;
  if (ip) line.address = *ip;
  line.lookup = ip ? FOUND : FAILED;
}

static void showLight(uint32_t now) {
  static uint16_t shown[Bulb::PIN_COUNT];
  const uint16_t* levels = bulb.levels(now);
  for (uint8_t i = 0; i < Bulb::PIN_COUNT; i++) {
    if (levels[i] != shown[i]) analogWrite(Bulb::PINS[i], shown[i] = levels[i]);
  }
}

static Reset whyStarted() {
  switch (ESP.getResetInfoPtr()->reason) {
    case REASON_WDT_RST:
    case REASON_EXCEPTION_RST:
    case REASON_SOFT_WDT_RST:
      return Reset::Crash;
    case REASON_SOFT_RESTART:
      return Reset::Restart;
    default:  // Modules differ in what they report when the power comes on, so it is whatever is left.
      return Reset::PowerOn;
  }
}

void setup() {
  for (uint8_t pin : Bulb::PINS) {
    digitalWrite(pin, LOW);
    pinMode(pin, OUTPUT);
  }
  analogWriteRange(Bulb::FULL);
  analogWriteFreq(1000);
  bulb.begin(whyStarted(), millis());
  showLight(millis());  // Light first, network second.

  WiFi.persistent(false);  // The chip's own store may still hold the previous software's network.
  WiFi.setAutoConnect(false);
  WiFi.setAutoReconnect(true);
  server.begin();
  server.setNoDelay(true);
}

/** Makes the radio match what the bulb wants. Returns whether it has joined the wanted network. */
static bool followNetwork() {
  static bool ap = false;
  static uint32_t attempt = 0;
  const bool wantAp = bulb.accessPoint(), wantSta = bulb.station();
  if (!scanning) {
    WiFiMode_t mode = wantAp && wantSta ? WIFI_AP_STA : wantAp ? WIFI_AP : WIFI_STA;
    if (WiFi.getMode() != mode) WiFi.mode(mode);
  }
  if (wantAp && !ap) WiFi.softAP(bulb.setupName(), Bulb::setupPass());
  ap = wantAp;
  if (wantSta && attempt != bulb.attempt()) {
    attempt = bulb.attempt();
    WiFi.begin(bulb.ssid(), bulb.pass());
    return false;
  }
  return wantSta && WiFi.status() == WL_CONNECTED && WiFi.SSID() == bulb.ssid();
}

static void finishScan() {
  int found = WiFi.scanComplete();
  if (!scanning || found == WIFI_SCAN_RUNNING) return;
  scanning = false;
  std::unique_ptr<Network[]> list(new Network[found > 0 ? found : 1]);
  for (int i = 0; i < found; i++) {
    strlcpy(list[i].ssid, WiFi.SSID(i).c_str(), sizeof list[i].ssid);
    list[i].rssi = WiFi.RSSI(i);
    list[i].open = WiFi.encryptionType(i) == ENC_TYPE_NONE;
  }
  WiFi.scanDelete();
  bulb.scanned(list.get(), found > 0 ? found : 0);
}

static void serveClients(uint32_t now) {
  if (server.hasClient()) {
    int slot = -1;
    for (int c = 0; c < Bulb::CLIENTS && slot < 0; c++) {
      if (!inUse[c]) slot = c;
    }
    for (int c = 0; c < Bulb::CLIENTS && slot < 0; c++) {
      if (now - heardAt[c] < REPLACE_MS) continue;  // Phones say something every few seconds.
      sockets[c].stop();
      bulb.gone(c);
      slot = c;
    }
    WiFiClient fresh = server.accept();
    if (slot < 0) {
      fresh.stop();
    } else {
      sockets[slot] = fresh;
      sockets[slot].setNoDelay(true);
      sockets[slot].setTimeout(1000);
      inUse[slot] = true;
      heardAt[slot] = now;
      bulb.connected(slot, now);
    }
  }
  static uint8_t buffer[1024];
  bool busy = false;
  for (int c = 0; c < Bulb::CLIENTS; c++) {
    if (!inUse[c]) continue;
    int n = sockets[c].available() ? sockets[c].read(buffer, sizeof buffer) : 0;
    if (n > 0) {
      heardAt[c] = now;
      bulb.receive(c, buffer, n, now);
    } else if (!sockets[c].connected() || now - heardAt[c] > SILENT_MS) {
      sockets[c].stop();
      inUse[c] = false;
      bulb.gone(c);
    }
    busy |= inUse[c];
  }
  static bool awake = false;
  if (busy != awake) WiFi.setSleepMode((awake = busy) ? WIFI_NONE_SLEEP : WIFI_MODEM_SLEEP);  // Quick answers while in use.
}

/** Carries what the relay says to the bulb. Reaching it can take a moment, and the light keeps moving meanwhile. */
static void serveLink() {
  if (line.lookup == ChipLine::FOUND || line.lookup == ChipLine::FAILED) {
    bool ok = line.lookup == ChipLine::FOUND;
    line.lookup = ChipLine::IDLE;
    if (ok) {
      static bool connecting;
      connecting = true;
      schedule_recurrent_function_us([]() {
        if (connecting) showLight(millis());
        return connecting;
      }, FRAME_MS * 1000);
      line.socket.setTimeout(3000);
      ok = line.socket.connect(IPAddress(line.address), line.port);
      connecting = false;
      line.socket.setNoDelay(true);
      line.socket.setTimeout(1000);
    }
    bulb.link().opened(ok);
    return;
  }
  if (line.lookup != ChipLine::IDLE) return;
  uint8_t buffer[256];
  int n = line.socket.available() ? line.socket.read(buffer, sizeof buffer) : 0;
  if (n > 0) bulb.link().received(buffer, n);
  else if (!line.socket.connected()) bulb.link().closed();
}

/** Asks a public time server, so schedules keep working after a power cut without a phone nearby. */
static void followClock(uint32_t now, bool joined) {
  static bool asked = false;
  static uint32_t setAt = 0;
  if (joined && !asked) {
    asked = true;
    configTime(0, 0, "pool.ntp.org");
  }
  if (!asked || (setAt && now - setAt < 600000)) return;
  time_t t = time(nullptr);
  if (t < 1700000000) return;  // No answer yet.
  setAt = now ? now : 1;
  bulb.setClock(static_cast<uint32_t>(t), now);
}

static void announce(bool joined) {
  IPAddress to = joined ? WiFi.broadcastIP() : WiFi.softAPIP();
  if (!joined) to[3] = 255;
  if (!joined && !bulb.accessPoint()) return;
  udp.beginPacket(to, ANNOUNCE_PORT);
  udp.print(bulb.announcement());
  udp.endPacket();
}

void loop() {
  static uint32_t frameAt = 0, announcedAt = 0;
  const uint32_t now = millis();
  bool joined = followNetwork();
  finishScan();
  serveClients(now);
  serveLink();
  followClock(now, joined);
  bulb.tick(now, joined && bulb.station());
  if (now - frameAt >= FRAME_MS) {
    frameAt = now;
    showLight(now);
  }
  if (now - announcedAt >= ANNOUNCE_MS && !bulb.updating()) {
    announcedAt = now;
    announce(joined);
  }
  delay(1);
}
