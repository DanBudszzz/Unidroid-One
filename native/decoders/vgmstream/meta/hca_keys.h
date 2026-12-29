#ifndef _HCA_KEYS_H_
#define _HCA_KEYS_H_
#include <stdint.h>
// The original lists the keys of known games here. Unidroid takes the key a game gives to its own sound library, so the list is empty.
typedef struct { uint64_t key; } hcakey_info;
static const hcakey_info hcakey_list[] = { {0} };
#endif
