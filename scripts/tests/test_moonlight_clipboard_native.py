#!/usr/bin/env python3
"""Exercise the actual patched text clipboard mailbox with a host C compiler."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile


def main():
    source = Path(sys.argv[1]).read_text()
    start = source.index("#define AMBIENT_CLIPBOARD_TYPE")
    end = source.index("static int intervalGoodFrameCount;", start)
    mailbox = source[start:end]
    harness = r"""
    #include <assert.h>
    #include <stdbool.h>
    #include <stdint.h>
    #include <string.h>
    #include <pthread.h>
    #define LI_AMBIENT_CLIPBOARD_MAX_FRAME 4106
    #define LI_FF_AMBIENT_CLIPBOARD_TEXT 4
    #define SS_ENC_CONTROL_V2 1
    typedef pthread_mutex_t PLT_MUTEX;
    #define PltLockMutex pthread_mutex_lock
    #define PltUnlockMutex pthread_mutex_unlock
    static bool encryptedControlStream = true;
    static bool sunshine = true;
    static unsigned EncryptionFeaturesEnabled = SS_ENC_CONTROL_V2;
    static uint32_t flags = LI_FF_AMBIENT_CLIPBOARD_TEXT;
    #define IS_SUNSHINE() sunshine
    static uint32_t LiGetHostFeatureFlags(void) { return flags; }
    """ + mailbox + r"""
    int main(void) {
        assert(pthread_mutex_init(&ambientClipboardMutex, NULL) == 0);
        unsigned char frame[LI_AMBIENT_CLIPBOARD_MAX_FRAME] = {1, 1, 0, 0, 0, 0, 0, 16, 0, 0};
        unsigned char output[LI_AMBIENT_CLIPBOARD_MAX_FRAME];
        memset(frame + 10, 'a', 4096);
        assert(ambientClipboardFrameValid(frame, sizeof(frame)));
        assert(!ambientClipboardFrameValid(frame, sizeof(frame)-1));
        assert(!ambientClipboardFrameValid(frame, 10));
        assert(!ambientClipboardFrameValid(NULL, sizeof(frame)));
        frame[1] = 2;
        assert(!ambientClipboardFrameValid(frame, sizeof(frame)));
        frame[1] = 1;
        sunshine = false;
        assert(!LiSetAmbientClipboardReception(true));
        sunshine = true;
        flags = 0;
        assert(!LiSetAmbientClipboardReception(true));
        flags = LI_FF_AMBIENT_CLIPBOARD_TEXT;
        EncryptionFeaturesEnabled = 0;
        assert(!LiSetAmbientClipboardReception(true));
        EncryptionFeaturesEnabled = SS_ENC_CONTROL_V2;
        encryptedControlStream = false;
        assert(!LiSetAmbientClipboardReception(true));
        encryptedControlStream = true;
        ambientClipboardReceive(frame, sizeof(frame));
        assert(LiTakeAmbientClipboard(output, sizeof(output)) == 0);
        assert(LiSetAmbientClipboardReception(true));
        ambientClipboardReceive(frame, sizeof(frame));
        frame[10] = 'b';
        ambientClipboardReceive(frame, sizeof(frame));
        assert(LiTakeAmbientClipboard(output, sizeof(output)-1) == 0);
        assert(LiTakeAmbientClipboard(output, sizeof(output)) == sizeof(frame));
        assert(memcmp(frame, output, sizeof(frame)) == 0);
        assert(LiTakeAmbientClipboard(output, sizeof(output)) == 0);
        ambientClipboardReceive(frame, sizeof(frame));
        assert(LiSetAmbientClipboardReception(false));
        assert(LiSetAmbientClipboardReception(true));
        assert(LiTakeAmbientClipboard(output, sizeof(output)) == 0);
        for (size_t i = 0; i < sizeof(ambientClipboardFrame); i++)
            assert(ambientClipboardFrame[i] == 0);
        assert(pthread_mutex_destroy(&ambientClipboardMutex) == 0);
        return 0;
    }
    """
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp)
        (path / "clipboard.c").write_text(harness)
        subprocess.run([os.environ.get("CC", "cc"), "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror",
                        "-pthread", str(path / "clipboard.c"), "-o", str(path / "clipboard")], check=True)
        subprocess.run([str(path / "clipboard")], check=True, timeout=30)
    print("Moonlight clipboard negotiation, size bounds, latest-frame mailbox and reset passed")


if __name__ == "__main__":
    main()
