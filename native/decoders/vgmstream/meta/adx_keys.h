#ifndef _ADX_KEYS_H_
#define _ADX_KEYS_H_
#include <stdint.h>
#include <string.h>
// The original lists the keys of known games here. Unidroid takes the key a game gives to its own sound library, so the list is empty.
typedef struct { uint16_t start, mult, add; const char* key8; uint64_t key9; } adxkey_info;
static const adxkey_info adxkey8_list[] = { {0} };
static const adxkey_info adxkey9_list[] = { {0} };
static const int adxkey8_list_count = 1, adxkey9_list_count = 1;
#endif
