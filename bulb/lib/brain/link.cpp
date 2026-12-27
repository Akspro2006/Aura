#include "link.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <string>

namespace {
const uint32_t FIRST_MS = 3000, LONGEST_MS = 300000;  // Between tries, doubling up to five minutes.
const uint32_t REFUSED_MS = 600000;                   // The relay doesn't know this bulb, so it isn't worth asking often.
const uint32_t HANDSHAKE_MS = 20000;
const uint32_t PING_MS = 50000, SILENT_MS = 75000;    // Quiet connections are cut after about 100 seconds.
const uint32_t STEADY_MS = 60000;
const uint8_t TEXT = 1, BINARY = 2, CLOSE = 8, PING = 9, PONG = 10;

void number(uint32_t n, uint8_t iv[12]) {
  memset(iv, 0, 12);
  for (int i = 0; i < 4; i++) iv[11 - i] = static_cast<uint8_t>(n >> (8 * i));
}
}  // namespace

void Link::use(const char* host, const uint8_t key[32], uint32_t id, const char* version) {
  if (!line_) return;
  if (state_ > State::Waiting) line_->shut();
  state_ = State::Off;
  snprintf(host_, sizeof host_, "%s", host);
  port_ = 80;
  if (char* colon = strchr(host_, ':')) {
    port_ = static_cast<uint16_t>(atoi(colon + 1));
    *colon = 0;
  }
  if (!host_[0]) return;
  memcpy(key_, key, sizeof key_);
  id_ = id;
  snprintf(version_, sizeof version_, "%s", version);
  state_ = State::Waiting;
  since_ = now_;
  retry_ = 0;
  wait_ = FIRST_MS;
}

void Link::fail(bool refused) {
  if (state_ <= State::Waiting) return;
  if (state_ == State::Up && now_ - since_ >= STEADY_MS) retry_ = 0;
  line_->shut();
  state_ = State::Waiting;
  since_ = now_;
  retry_ = retry_ ? (retry_ * 2 < LONGEST_MS ? retry_ * 2 : LONGEST_MS) : FIRST_MS;
  uint8_t dice;
  line_->random(&dice, 1);  // So that many bulbs don't all come back in the same moment after a power cut.
  wait_ = refused ? REFUSED_MS : retry_ + retry_ / 256 * dice / 2;
}

void Link::tick(uint32_t now, bool online) {
  now_ = now;
  if (state_ == State::Off) return;
  if (!online) {
    if (state_ > State::Waiting) fail(false);
    retry_ = 0;
    wait_ = FIRST_MS;
    since_ = now;
    return;
  }
  if (state_ == State::Waiting) {
    if (now - since_ < wait_) return;
    state_ = State::Opening;
    since_ = now;
    line_->open(host_, port_);
    return;
  }
  if (state_ != State::Up) {
    if (now - since_ >= HANDSHAKE_MS) fail(false);
    return;
  }
  if (now - heardAt_ >= SILENT_MS) return fail(false);
  if (now - heardAt_ >= PING_MS && now - pingedAt_ >= PING_MS / 4) {
    pingedAt_ = now;
    uint8_t ping[] = {'p', 'i', 'n', 'g'};
    frame(TEXT, ping, sizeof ping);
  }
}

void Link::opened(bool ok) {
  if (state_ != State::Opening) return;
  if (!ok) return fail(false);
  line_->random(mine_, sizeof mine_);
  char hex[33], request[320];
  for (int i = 0; i < 16; i++) snprintf(hex + 2 * i, 3, "%02x", mine_[i]);
  // The fixed key only tells old proxies apart from WebSockets. What proves who is there are the sealed messages.
  int n = snprintf(request, sizeof request,
                   "GET /bulb/%06X?n=%s HTTP/1.1\r\nHost: %s:%u\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
                   "Sec-WebSocket-Key: YXVyYS1idWxiLWxpbmstMQ==\r\nUser-Agent: aura-bulb/%s\r\n\r\n",
                   static_cast<unsigned>(id_), hex, host_, port_, version_);
  if (port_ == 80) {  // Leaves the usual port out of the name.
    n = snprintf(request, sizeof request,
                 "GET /bulb/%06X?n=%s HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
                 "Sec-WebSocket-Key: YXVyYS1idWxiLWxpbmstMQ==\r\nUser-Agent: aura-bulb/%s\r\n\r\n",
                 static_cast<unsigned>(id_), hex, host_, version_);
  }
  state_ = State::Asking;
  answer_ = ends_ = headUsed_ = 0;
  used_ = want_ = 0;
  sent_ = got_ = 0;
  if (n <= 0 || n >= static_cast<int>(sizeof request) || !line_->write(reinterpret_cast<uint8_t*>(request), n)) fail(false);
}

void Link::received(const uint8_t* data, size_t bytes) {
  heardAt_ = now_;
  for (size_t i = 0; i < bytes && state_ > State::Opening; i++) {
    const uint8_t b = data[i];
    if (state_ == State::Asking) {
      if (answer_ < 12) status_[answer_] = static_cast<char>(b), status_[answer_ + 1] = 0;
      if (++answer_ > 4096) return fail(false);
      ends_ = b == (ends_ % 2 ? '\n' : '\r') ? ends_ + 1 : b == '\r' ? 1 : 0;
      if (ends_ < 4) continue;
      if (strcmp(status_ + 8, " 101")) return fail(!strcmp(status_ + 8, " 403"));
      state_ = State::Keys;
      continue;
    }
    if (headUsed_ < 2 || (headUsed_ < 4 && (head_[1] & 127) == 126)) {
      head_[headUsed_++] = b;
      if (headUsed_ < 2) continue;
      const uint8_t length = head_[1] & 127;
      if (length == 126 && headUsed_ < 4) continue;
      opcode_ = head_[0] & 15;
      want_ = length == 126 ? static_cast<uint16_t>(head_[2] << 8 | head_[3]) : length;
      used_ = 0;
      // One whole, unmasked frame at a time. The relay sends nothing else.
      if ((head_[0] & 0xF0) != 0x80 || (head_[1] & 128) || length == 127 || want_ > BODY) return fail(false);
      if (want_) continue;
    } else {
      body_[used_++] = b;
      if (used_ < want_) continue;
    }
    headUsed_ = 0;
    gotFrame();
  }
}

void Link::gotFrame() {
  if (opcode_ == PING) return frame(PONG, body_, used_);
  if (opcode_ == PONG || opcode_ == TEXT) return;  // "pong". Hearing it is all that matters.
  if (opcode_ != BINARY) return fail(false);
  if (state_ == State::Keys) {
    if (used_ != 16) return fail(false);
    makeKeys(body_);
    state_ = State::Proving;
    send("{\"here\":true}", 13);
    return;
  }
  uint8_t iv[12];
  number(got_++, iv);
  if (used_ < TAG || !line_->crypt(false, fromRelay_, iv, body_, used_ - TAG, body_ + used_ - TAG)) return fail(false);
  body_[used_ - TAG] = 0;
  if (state_ == State::Proving) {  // Only the real relay can have sealed this.
    state_ = State::Up;
    since_ = pingedAt_ = now_;
    return;
  }
  if (heard) heard(who, reinterpret_cast<char*>(body_), used_ - TAG);
}

void Link::makeKeys(const uint8_t theirs[16]) {
  uint8_t text[11 + 32], both[32];
  memcpy(text, "aura-link 1", 11);
  memcpy(text + 11, mine_, 16);
  memcpy(text + 27, theirs, 16);
  line_->hmac(key_, text, sizeof text, both);
  memcpy(toRelay_, both, 16);
  memcpy(fromRelay_, both + 16, 16);
}

bool Link::send(const char* text, size_t bytes) {
  if (state_ < State::Proving) return false;
  if (sent_ == 0xFFFFFFFFu) return fail(false), false;  // A number must never be used twice with one key.
  std::string sealed(text, bytes);
  sealed.resize(bytes + TAG);
  uint8_t* data = reinterpret_cast<uint8_t*>(&sealed[0]);
  uint8_t iv[12];
  number(sent_++, iv);
  if (!line_->crypt(true, toRelay_, iv, data, bytes, data + bytes)) return fail(false), false;
  frame(BINARY, data, sealed.size());
  return state_ >= State::Proving;
}

void Link::frame(uint8_t opcode, uint8_t* body, size_t bytes) {
  uint8_t head[8] = {static_cast<uint8_t>(0x80 | opcode)}, n = 2;
  if (bytes < 126) head[1] = static_cast<uint8_t>(0x80 | bytes);
  else head[1] = 0x80 | 126, head[2] = static_cast<uint8_t>(bytes >> 8), head[3] = static_cast<uint8_t>(bytes), n = 4;
  uint8_t* mask = head + n;
  line_->random(mask, 4);
  std::string all(reinterpret_cast<char*>(head), n + 4);
  all.reserve(n + 4 + bytes);
  for (size_t i = 0; i < bytes; i++) all += static_cast<char>(body[i] ^ mask[i % 4]);
  if (!line_->write(reinterpret_cast<const uint8_t*>(all.data()), all.size())) fail(false);
}
