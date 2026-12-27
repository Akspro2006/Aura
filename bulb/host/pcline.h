#pragma once
#include <link.h>

#include <windows.h>
#include <bcrypt.h>

#include <string.h>

/** The encryption of a Line, done by Windows. */
struct PcLine : Line {
  void random(uint8_t* out, size_t bytes) override { BCryptGenRandom(nullptr, out, ULONG(bytes), BCRYPT_USE_SYSTEM_PREFERRED_RNG); }
  void hmac(const uint8_t key[32], const uint8_t* data, size_t bytes, uint8_t out[32]) override {
    BCryptHash(BCRYPT_HMAC_SHA256_ALG_HANDLE, const_cast<uint8_t*>(key), 32, const_cast<uint8_t*>(data), ULONG(bytes), out, 32);
  }
  bool crypt(bool seal, const uint8_t key[16], const uint8_t iv[12], uint8_t* data, size_t bytes, uint8_t tag[16]) override {
    BCRYPT_KEY_HANDLE k;
    if (BCryptGenerateSymmetricKey(BCRYPT_AES_GCM_ALG_HANDLE, &k, nullptr, 0, const_cast<uint8_t*>(key), 16, 0)) return false;
    BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO info;
    BCRYPT_INIT_AUTH_MODE_INFO(info);
    info.pbNonce = const_cast<uint8_t*>(iv);
    info.cbNonce = 12;
    info.pbTag = tag;
    info.cbTag = 16;
    ULONG done = 0;
    uint8_t none[1];
    uint8_t* d = bytes ? data : none;
    NTSTATUS s = seal ? BCryptEncrypt(k, d, ULONG(bytes), &info, nullptr, 0, d, ULONG(bytes), &done, 0)
                      : BCryptDecrypt(k, d, ULONG(bytes), &info, nullptr, 0, d, ULONG(bytes), &done, 0);
    BCryptDestroyKey(k);
    return s == 0;
  }
};
