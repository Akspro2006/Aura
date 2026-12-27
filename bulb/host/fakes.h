#pragma once
#include <bulb.h>

#include <string.h>
#include <string>
#include <vector>

/** Flash that behaves like the real thing: writing only clears bits, and power can fail after any byte. */
struct FakeFlash : Flash {
  std::vector<uint8_t> bytes;
  long budget = -1;  // Bytes that can still be changed before the power fails; -1 means it never does.
  long erases = 0, writes = 0;
  explicit FakeFlash(uint8_t fill = 0xFF) : bytes(Bulb::FLASH_SECTORS * SECTOR, fill) {}
  bool spend() { return budget < 0 || budget-- > 0; }
  bool read(uint32_t a, uint32_t* d, size_t n) override {
    if (a % 4 || a + n > bytes.size()) return false;
    memcpy(d, &bytes[a], n);
    return true;
  }
  bool write(uint32_t a, const uint32_t* d, size_t n) override {
    if (a % 4 || n % 4 || a + n > bytes.size()) return false;
    writes++;
    for (size_t i = 0; i < n; i++) {
      if (!spend()) return budget = 0, false;
      bytes[a + i] &= reinterpret_cast<const uint8_t*>(d)[i];
    }
    return true;
  }
  bool erase(uint32_t s) override {
    if ((s + 1) * SECTOR > bytes.size()) return false;
    erases++;
    for (size_t i = 0; i < SECTOR; i++) {
      if (!spend()) return budget = 0, false;
      bytes[s * SECTOR + i] = 0xFF;
    }
    return true;
  }
};

struct FakeChip : Platform {
  std::vector<std::string> said[Bulb::CLIENTS];
  std::vector<uint8_t> image;
  std::string md5;
  int closed[Bulb::CLIENTS] = {}, scans = 0, restarts = 0, aborts = 0, installs = 0;
  bool md5Good = true, room = true;
  void send(uint8_t c, const char* line) override { said[c].push_back(line); }
  void close(uint8_t c) override { closed[c]++; }
  void scan() override { scans++; }
  bool updateBegin(uint32_t, const char* m) override { return md5 = m, image.clear(), room; }
  bool updateWrite(const uint8_t* d, size_t n) override { return image.insert(image.end(), d, d + n), true; }
  bool updateEnd() override { return md5Good ? installs++, true : false; }
  void updateAbort() override { aborts++; }
  void restart() override { restarts++; }
};
