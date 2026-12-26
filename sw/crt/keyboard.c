// The keyboard: scan codes to characters. See board.h.
//
// A key sends its scan code when it goes down (again and again while it is held) and 0xF0 and the code when
// it is let go. The codes are those of scan code set 3: that is what the EGo1's PIC24 sends (seen on the
// board: Caps Lock 0x14, \ 0x5C, F1 0x07). PS/2 keyboards normally use set 2, which has the same codes for
// letters and digits but others for many of the rest. In set 3 every key is one byte, with no 0xE0.
//
// Ctrl: on the board neither Ctrl key sent anything with the one keyboard tried, so do not rely on it.
// kbd_decode still handles it, for a keyboard with which it does arrive.
//
// Shift: with that keyboard the board gets Shift going down but never Shift let go. So until a Shift key has
// been seen let go, Shift counts for the next key only (as long as that key is held, so it can repeat).
// Once one has been seen let go, Shift counts while it is held, as usual.
#include "board.h"

// The key for each scan code on a US keyboard, without Shift. 0: none.
// The number pad always gives digits, whatever Num Lock says.
static const uint16_t plain[] = {
    [0x0e] = '`', [0x16] = '1', [0x1e] = '2', [0x26] = '3', [0x25] = '4', [0x2e] = '5', [0x36] = '6',
    [0x3d] = '7', [0x3e] = '8', [0x46] = '9', [0x45] = '0', [0x4e] = '-', [0x55] = '=', [0x66] = '\b',
    [0x0d] = '\t', [0x15] = 'q', [0x1d] = 'w', [0x24] = 'e', [0x2d] = 'r', [0x2c] = 't', [0x35] = 'y',
    [0x3c] = 'u', [0x43] = 'i', [0x44] = 'o', [0x4d] = 'p', [0x54] = '[', [0x5b] = ']', [0x5c] = '\\',
    [0x1c] = 'a', [0x1b] = 's', [0x23] = 'd', [0x2b] = 'f', [0x34] = 'g', [0x33] = 'h', [0x3b] = 'j',
    [0x42] = 'k', [0x4b] = 'l', [0x4c] = ';', [0x52] = '\'', [0x5a] = '\n',
    [0x1a] = 'z', [0x22] = 'x', [0x21] = 'c', [0x2a] = 'v', [0x32] = 'b', [0x31] = 'n', [0x3a] = 'm',
    [0x41] = ',', [0x49] = '.', [0x4a] = '/', [0x29] = ' ', [0x08] = 0x1b,
    [0x13] = '\\', [0x53] = '\\', // the \ keys of keyboards that are not US ones
    [0x70] = '0', [0x69] = '1', [0x72] = '2', [0x7a] = '3', [0x6b] = '4', [0x73] = '5', [0x74] = '6',
    [0x6c] = '7', [0x75] = '8', [0x7d] = '9', [0x71] = '.', [0x7c] = '+', [0x84] = '-', [0x7e] = '*',
    [0x77] = '/', [0x79] = '\n',
    [0x63] = KEY_UP, [0x60] = KEY_DOWN, [0x61] = KEY_LEFT, [0x6a] = KEY_RIGHT, [0x6e] = KEY_HOME,
    [0x65] = KEY_END, [0x6f] = KEY_PAGE_UP, [0x6d] = KEY_PAGE_DOWN, [0x67] = KEY_INSERT, [0x64] = KEY_DELETE,
    [0x07] = KEY_F1, [0x0f] = KEY_F2, [0x17] = KEY_F3, [0x1f] = KEY_F4, [0x27] = KEY_F5, [0x2f] = KEY_F6,
    [0x37] = KEY_F7, [0x3f] = KEY_F8, [0x47] = KEY_F9, [0x4f] = KEY_F10, [0x56] = KEY_F11, [0x5e] = KEY_F12};
#define CODES (sizeof plain / sizeof plain[0])

// With Shift: only the keys for which that is neither the capital letter nor the same key.
static const char shifted[CODES] = {
    [0x0e] = '~', [0x16] = '!', [0x1e] = '@', [0x26] = '#', [0x25] = '$', [0x2e] = '%', [0x36] = '^',
    [0x3d] = '&', [0x3e] = '*', [0x46] = '(', [0x45] = ')', [0x4e] = '_', [0x55] = '+', [0x54] = '{',
    [0x5b] = '}', [0x5c] = '|', [0x4c] = ':', [0x52] = '"', [0x41] = '<', [0x49] = '>', [0x4a] = '?',
    [0x13] = '|', [0x53] = '|'};

enum { LEFT_SHIFT = 0x12, RIGHT_SHIFT = 0x59, LEFT_CTRL = 0x11, RIGHT_CTRL = 0x58, CAPS_LOCK = 0x14 };

int kbd_decode(uint8_t code) {
  static bool released; // 0xF0 came before this byte
  static bool left_shift, right_shift, left_ctrl, right_ctrl, caps_held; // held down now
  static bool caps_lock;
  static bool shift_let_go; // whether a Shift key was ever seen let go
  static uint8_t shifted_key; // until then: the key that the last Shift counts for, 0 if none yet

  if (code == 0xf0) {
    released = true;
    return -1;
  }
  bool down = !released;
  released = false;

  switch (code) {
  case LEFT_SHIFT:
  case RIGHT_SHIFT:
    if (code == LEFT_SHIFT) left_shift = down;
    else right_shift = down;
    if (!down) shift_let_go = true;
    shifted_key = 0;
    return -1;
  case LEFT_CTRL: left_ctrl = down; return -1;
  case RIGHT_CTRL: right_ctrl = down; return -1;
  case CAPS_LOCK:
    if (down && !caps_held) caps_lock = !caps_lock; // once, however long it is held
    caps_held = down;
    return -1;
  }
  if (!shift_let_go && (left_shift || right_shift)) {
    if (down && shifted_key == 0) shifted_key = code;
    else if (down != (code == shifted_key)) left_shift = right_shift = false; // that key let go, or another one
  }
  if (!down || code >= CODES || plain[code] == 0) return -1;

  int key = plain[code];
  bool shift = left_shift || right_shift;
  if (key >= 'a' && key <= 'z') {
    if (left_ctrl || right_ctrl) return key - 'a' + 1;
    return shift != caps_lock ? key - 'a' + 'A' : key;
  }
  return shift && shifted[code] ? shifted[code] : key;
}

int kbd_poll(void) {
  uint32_t k;
  while ((k = KEYBOARD) & KEYBOARD_VALID) {
    int key = kbd_decode((uint8_t)k);
    if (key >= 0) return key;
  }
  return -1;
}

int kbd_getc(void) {
  int key;
  while ((key = kbd_poll()) < 0) {
  }
  return key;
}
