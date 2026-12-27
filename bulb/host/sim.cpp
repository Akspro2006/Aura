// A bulb on a PC: the real logic from lib/brain behind a normal network socket.
// sim.exe [--port 7780] [--flash file] [--home] [--announce address] [--reset power|crash|restart]
//   --flash keeps the settings between runs, so stopping and starting it is like using the wall switch.
//   --home starts it on Wi-Fi already. Otherwise it opens setup; its pretend network is "Home WiFi" with "password1".
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <bcrypt.h>

#include <stdio.h>
#include <fstream>
#include <memory>

#include "fakes.h"
#include "pcline.h"

static SOCKET sockets[Bulb::CLIENTS];
static bool scanAsked = false, restartAsked = false;

struct PcChip : Platform {
  std::vector<uint8_t> image;
  std::string wantedMd5;
  void send(uint8_t c, const char* line) override {
    std::string text = std::string(line) + "\n";
    ::send(sockets[c], text.data(), int(text.size()), 0);
  }
  void close(uint8_t c) override {
    printf("closed a connection that made no sense\n");
    shutdown(sockets[c], SD_SEND);
    closesocket(sockets[c]);
    sockets[c] = INVALID_SOCKET;
  }
  void scan() override { scanAsked = true; }
  bool updateBegin(uint32_t size, const char* md5) override { return image.clear(), image.reserve(size), wantedMd5 = md5, true; }
  bool updateWrite(const uint8_t* d, size_t n) override { return image.insert(image.end(), d, d + n), true; }
  bool updateEnd() override {
    UCHAR hash[16];
    if (BCryptHash(BCRYPT_MD5_ALG_HANDLE, nullptr, 0, image.data(), ULONG(image.size()), hash, 16)) return false;
    char hex[33];
    for (int i = 0; i < 16; i++) snprintf(hex + i * 2, 3, "%02x", hash[i]);
    printf("update of %zu bytes, md5 %s\n", image.size(), wantedMd5 == hex ? "matches" : "WRONG");
    return wantedMd5 == hex;
  }
  void updateAbort() override { printf("update abandoned, old software kept\n"); }
  void restart() override { restartAsked = true; }
};

/** The connection to a relay. Opening it may wait here, because nobody looks at a simulated light. */
struct SimLine : PcLine {
  SOCKET s = INVALID_SOCKET;
  int opened = 0;  // 1 worked, -1 failed
  void open(const char* host, uint16_t port) override {
    addrinfo want = {}, *list = nullptr;
    want.ai_family = AF_INET;
    want.ai_socktype = SOCK_STREAM;
    opened = -1;
    if (getaddrinfo(host, std::to_string(port).c_str(), &want, &list)) return;
    s = socket(AF_INET, SOCK_STREAM, 0);
    if (connect(s, list->ai_addr, int(list->ai_addrlen)) == 0) opened = 1;
    else shut();
    freeaddrinfo(list);
    printf("relay %s\n", opened > 0 ? "reached" : "not reached");
  }
  bool write(const uint8_t* d, size_t n) override { return s != INVALID_SOCKET && ::send(s, reinterpret_cast<const char*>(d), int(n), 0) == int(n); }
  void shut() override {
    if (s != INVALID_SOCKET) closesocket(s);
    s = INVALID_SOCKET;
  }
};

int main(int argc, char** argv) {
  int port = 7780;
  std::string file, to, reset = "power";
  bool home = false;
  for (int i = 1; i < argc; i++) {
    std::string a = argv[i];
    auto next = [&] { return i + 1 < argc ? std::string(argv[++i]) : std::string(); };
    if (a == "--port") port = atoi(next().c_str());
    else if (a == "--flash") file = next();
    else if (a == "--announce") to = next();
    else if (a == "--reset") reset = next();
    else if (a == "--home") home = true;
  }
  setvbuf(stdout, nullptr, _IONBF, 0);
  WSADATA wsa;
  WSAStartup(MAKEWORD(2, 2), &wsa);
  for (SOCKET& s : sockets) s = INVALID_SOCKET;

  FakeFlash flash;
  if (std::ifstream in{file, std::ios::binary}) in.read(reinterpret_cast<char*>(flash.bytes.data()), flash.bytes.size());
  PcChip chip;
  SimLine line;
  bool linked = false;
  auto fresh = [&] { return std::make_unique<Bulb>(chip, flash, 0x51A1, &line); };
  auto bulb = fresh();
  auto clock = [] { return uint32_t(GetTickCount64()); };
  bulb->begin(reset == "crash" ? Reset::Crash : reset == "restart" ? Reset::Restart : Reset::PowerOn, clock());
  if (home && bulb->inSetup()) {
    std::string wifi = "{\"wifi\":{\"ssid\":\"Home WiFi\",\"pass\":\"password1\"}}\n";
    bulb->connected(0, clock());
    bulb->receive(0, reinterpret_cast<const uint8_t*>(wifi.data()), wifi.size(), clock());
    bulb->tick(clock(), true);
    bulb->gone(0);
  }

  // Like the chip, have everything stored before anyone can pull the plug.
  long saved = 0;
  auto keep = [&] {
    if (file.empty() || flash.writes == saved) return;
    saved = flash.writes;
    std::ofstream(file, std::ios::binary).write(reinterpret_cast<char*>(flash.bytes.data()), flash.bytes.size());
  };
  keep();

  SOCKET server = socket(AF_INET, SOCK_STREAM, 0), udp = socket(AF_INET, SOCK_DGRAM, 0);
  sockaddr_in at = {};
  at.sin_family = AF_INET;
  at.sin_port = htons(u_short(port));
  at.sin_addr.s_addr = htonl(INADDR_LOOPBACK);  // Only this PC, and phones connected to it with adb, can reach it.
  if (bind(server, reinterpret_cast<sockaddr*>(&at), sizeof at) || listen(server, 4)) return printf("port %d is taken\n", port), 1;
  printf("bulb 0051A1 ready on port %d, %s\n", port, bulb->inSetup() ? "setup open" : "on Wi-Fi");

  std::string shown;
  uint32_t shownAt = 0, announcedAt = 0;
  uint16_t last[Bulb::PIN_COUNT] = {};
  bool wasSetup = bulb->accessPoint();
  while (true) {
    fd_set ready;
    FD_ZERO(&ready);
    FD_SET(server, &ready);
    for (SOCKET s : sockets) if (s != INVALID_SOCKET) FD_SET(s, &ready);
    if (line.s != INVALID_SOCKET) FD_SET(line.s, &ready);
    timeval wait = {0, 10000};
    select(0, &ready, nullptr, nullptr, &wait);
    uint32_t now = clock();
    if (FD_ISSET(server, &ready)) {
      SOCKET s = accept(server, nullptr, nullptr);
      uint8_t c = 0;
      while (c < Bulb::CLIENTS && sockets[c] != INVALID_SOCKET) c++;
      if (c == Bulb::CLIENTS) closesocket(s);
      else sockets[c] = s, printf("phone connected\n"), bulb->connected(c, now);
    }
    for (uint8_t c = 0; c < Bulb::CLIENTS; c++) {
      if (sockets[c] == INVALID_SOCKET || !FD_ISSET(sockets[c], &ready)) continue;
      char data[1024];
      int n = recv(sockets[c], data, sizeof data, 0);
      if (n <= 0) {
        closesocket(sockets[c]);
        sockets[c] = INVALID_SOCKET;
        bulb->gone(c);
        continue;
      }
      if (!bulb->updating() && !strstr(std::string(data, n).c_str(), "ping")) printf("got %.*s", n, data);
      bulb->receive(c, reinterpret_cast<uint8_t*>(data), n, now);
    }
    if (line.opened) {
      bool ok = line.opened > 0;
      line.opened = 0;
      bulb->link().opened(ok);
    } else if (line.s != INVALID_SOCKET && FD_ISSET(line.s, &ready)) {
      uint8_t data[1024];
      int n = recv(line.s, reinterpret_cast<char*>(data), sizeof data, 0);
      if (n > 0) bulb->link().received(data, n);
      else bulb->link().closed();
    }
    if (bulb->link().up() != linked) {
      linked = !linked;
      printf("link is %s\n", linked ? "up" : "down");
    }
    if (scanAsked) {
      scanAsked = false;
      Network list[] = {{"Home WiFi", -48, false}, {"Neighbour", -71, false}, {"Cafe Guest", -80, true}};
      bulb->scanned(list, 3);
    }
    bool rightPassword = !strcmp(bulb->ssid(), "Home WiFi") && !strcmp(bulb->pass(), "password1");
    bulb->tick(now, bulb->station() && rightPassword);
    if (bulb->accessPoint() != wasSetup) {
      wasSetup = !wasSetup;
      printf("setup network is now %s\n", wasSetup ? "on" : "off");
    }

    const uint16_t* levels = bulb->levels(now);
    bool still = !memcmp(levels, last, sizeof last);
    memcpy(last, levels, sizeof last);
    char text[96];
    snprintf(text, sizeof text, "leds red=%d green=%d blue=%d white=%d other=%d", levels[0], levels[2], levels[4], levels[1], levels[3]);
    if (shown != text && (still || now - shownAt > 1000)) printf("%s\n", (shown = text).c_str()), shownAt = now;

    if (!to.empty() && now - announcedAt > 3000) {
      announcedAt = now;
      sockaddr_in dest = {};
      dest.sin_family = AF_INET;
      dest.sin_port = htons(7781);
      inet_pton(AF_INET, to.c_str(), &dest.sin_addr);
      const char* words = bulb->announcement();
      sendto(udp, words, int(strlen(words)), 0, reinterpret_cast<sockaddr*>(&dest), sizeof dest);
    }
    keep();
    if (restartAsked) {
      restartAsked = false;
      printf("restarting\n");
      for (SOCKET& s : sockets) if (s != INVALID_SOCKET) closesocket(s), s = INVALID_SOCKET;
      line.shut();
      bulb = fresh();
      bulb->begin(Reset::Restart, now);
    }
  }
}
