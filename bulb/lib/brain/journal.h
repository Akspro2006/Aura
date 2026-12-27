#pragma once
#include <stddef.h>
#include <stdint.h>

/** Raw flash. Erasing sets every bit in a sector; writing can only clear bits. */
struct Flash {
  static const uint32_t SECTOR = 4096;
  virtual bool read(uint32_t address, uint32_t* data, size_t bytes) = 0;
  virtual bool write(uint32_t address, const uint32_t* data, size_t bytes) = 0;
  virtual bool erase(uint32_t sector) = 0;
  virtual ~Flash() {}
};

/**
 * Keeps the latest copy of one small record in two flash sectors. Each save is written to a fresh slot and the
 * sector holding the last good copy is never erased, so losing power at any moment leaves the old or new copy.
 */
class Journal {
 public:
  static const uint16_t MAX_SLOT = 512;
  static const uint16_t HEADER = 12;

  /** [slot] is the space set aside per copy: a multiple of 4 that leaves room for the record to grow. */
  Journal(Flash& flash, uint32_t firstSector, uint16_t slot) : flash_(flash), first_(firstSector), slot_(slot) {}

  /** Fills [data] with the latest copy. Without one, or for fields an older copy lacks, [data] is left as it was. */
  bool load(void* data, uint16_t size);
  bool save(const void* data, uint16_t size);

 private:
  struct Header {
    uint16_t magic, size;
    uint32_t seq, crc;
  };
  uint32_t address(uint8_t sector, uint16_t slot) const { return (first_ + sector) * Flash::SECTOR + slot * slot_; }
  uint16_t slots() const { return Flash::SECTOR / slot_; }
  bool valid() const;

  Flash& flash_;
  uint32_t first_;
  uint16_t slot_;
  bool good_ = false;
  uint8_t goodSector_ = 0, sector_ = 0;
  uint16_t goodSlot_ = 0, next_ = 0;
  uint32_t seq_ = 0;
  static uint32_t buffer_[MAX_SLOT / 4];  // shared, because only one journal works at a time
};
