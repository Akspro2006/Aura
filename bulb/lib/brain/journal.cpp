#include "journal.h"

#include <string.h>

static const uint16_t MAGIC = 0xA17A;

uint32_t Journal::buffer_[Journal::MAX_SLOT / 4];

static uint32_t checksum(const void* data, size_t bytes, uint32_t crc) {
  crc = ~crc;
  for (const uint8_t* p = static_cast<const uint8_t*>(data); bytes--; p++) {
    crc ^= *p;
    for (int i = 0; i < 8; i++) crc = crc >> 1 ^ (crc & 1 ? 0xEDB88320u : 0);
  }
  return ~crc;
}

bool Journal::valid() const {
  Header h;
  memcpy(&h, buffer_, sizeof h);
  if (h.magic != MAGIC || h.size == 0 || h.size > slot_ - HEADER) return false;
  return h.crc == checksum(buffer_ + HEADER / 4, h.size, h.seq ^ h.size);
}

bool Journal::load(void* data, uint16_t size) {
  static_assert(sizeof(Header) == HEADER, "Header is stored in flash");
  good_ = false;
  uint16_t used[2] = {0, 0};
  for (uint8_t s = 0; s < 2; s++) {
    for (uint16_t i = 0; i < slots(); i++) {
      if (!flash_.read(address(s, i), buffer_, slot_)) {
        used[s] = i + 1;
        continue;
      }
      bool blank = true;
      for (uint16_t w = 0; w < slot_ / 4 && blank; w++) blank = buffer_[w] == 0xFFFFFFFFu;
      if (blank) continue;
      used[s] = i + 1;
      if (!valid()) continue;
      Header h;
      memcpy(&h, buffer_, sizeof h);
      if (good_ && static_cast<int32_t>(h.seq - seq_) <= 0) continue;
      good_ = true;
      goodSector_ = s;
      goodSlot_ = i;
      seq_ = h.seq;
      memcpy(data, buffer_ + HEADER / 4, h.size < size ? h.size : size);
    }
  }
  sector_ = good_ ? goodSector_ : 0;
  next_ = used[sector_];
  return good_;
}

bool Journal::save(const void* data, uint16_t size) {
  if (size > slot_ - HEADER) return false;
  if (good_ && flash_.read(address(goodSector_, goodSlot_), buffer_, slot_) && valid()) {
    Header h;
    memcpy(&h, buffer_, sizeof h);
    if (h.size == size && !memcmp(buffer_ + HEADER / 4, data, size)) return true;  // Nothing new, so spare the flash.
  }
  for (int attempt = 0; attempt < 4; attempt++) {
    if (next_ >= slots()) {
      sector_ = good_ ? goodSector_ ^ 1 : sector_ ^ 1;
      next_ = 0;
      if (!flash_.erase(first_ + sector_)) {
        next_ = slots();
        continue;
      }
    }
    memset(buffer_, 0xFF, slot_);
    Header h = {MAGIC, size, seq_ + 1, checksum(data, size, (seq_ + 1) ^ size)};
    memcpy(buffer_, &h, sizeof h);
    memcpy(buffer_ + HEADER / 4, data, size);
    uint16_t slot = next_++;
    if (!flash_.write(address(sector_, slot), buffer_, slot_)) continue;
    if (!flash_.read(address(sector_, slot), buffer_, slot_) || !valid()) continue;
    Header back;
    memcpy(&back, buffer_, sizeof back);
    if (back.seq != h.seq || memcmp(buffer_ + HEADER / 4, data, size)) continue;
    good_ = true;
    goodSector_ = sector_;
    goodSlot_ = slot;
    seq_ = h.seq;
    return true;
  }
  return false;
}
