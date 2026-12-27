#pragma once
#include <stddef.h>
#include <stdint.h>

/** The network and the encryption, which the chip does one way and a PC another. */
struct Line {
  virtual void open(const char* host, uint16_t port) = 0;  // the result arrives through Link::opened
  virtual bool write(const uint8_t* data, size_t bytes) = 0;
  virtual void shut() = 0;  // does not call Link::closed
  virtual void random(uint8_t* out, size_t bytes) = 0;
  virtual void hmac(const uint8_t key[32], const uint8_t* data, size_t bytes, uint8_t out[32]) = 0;
  /** AES-128-GCM in place. [tag] is written when sealing and checked when opening. */
  virtual bool crypt(bool seal, const uint8_t key[16], const uint8_t iv[12], uint8_t* data, size_t bytes, uint8_t tag[16]) = 0;
  virtual ~Line() {}
};

/**
 * Keeps one sealed connection to the relay open, for Google Home and SmartThings: a WebSocket whose messages are
 * encrypted with a key that only this bulb and the relay know. Both add a random number for every connection, so
 * nothing that was recorded can be played back. It never makes the light wait.
 */
class Link {
 public:
  explicit Link(Line* line) : line_(line) {}

  /** Starts over with this relay, or ends the link when [host] is empty. */
  void use(const char* host, const uint8_t key[32], uint32_t id, const char* version);
  void tick(uint32_t now, bool online);
  bool up() const { return state_ == State::Up; }
  bool send(const char* text, size_t bytes);

  void opened(bool ok);
  void received(const uint8_t* data, size_t bytes);
  void closed() { fail(false); }

  /** Gets every opened message. The text may be changed, and ends with a zero. */
  void (*heard)(void* who, char* text, size_t bytes) = nullptr;
  void* who = nullptr;

 private:
  enum class State : uint8_t { Off, Waiting, Opening, Asking, Keys, Proving, Up };
  static const uint16_t BODY = 520;  // the longest message from the relay
  static const uint8_t TAG = 16;

  void fail(bool refused);
  void askToUpgrade();
  void frame(uint8_t opcode, uint8_t* body, size_t bytes);
  void gotFrame();
  void makeKeys(const uint8_t theirs[16]);

  Line* line_;
  State state_ = State::Off;
  char host_[64] = "";
  uint16_t port_ = 80;
  char version_[12] = "";
  uint8_t key_[32] = {0}, mine_[16] = {0}, toRelay_[16] = {0}, fromRelay_[16] = {0};
  uint32_t id_ = 0, sent_ = 0, got_ = 0;
  uint32_t now_ = 0, since_ = 0, wait_ = 0, retry_ = 0, heardAt_ = 0, pingedAt_ = 0;

  uint8_t head_[4] = {0}, headUsed_ = 0, opcode_ = 0;
  uint16_t want_ = 0, used_ = 0, answer_ = 0;
  char status_[13] = "";
  uint8_t ends_ = 0;
  uint8_t body_[BODY + 1];
};
