// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

/** Native software decoding of one owned elementary-stream range. */
final class RecoveryDecodeEngine {
    static final String WORKER = "recovery-decode";
    static final long MAX_INPUT_BYTES = 64L * 1024 * 1024;
    static final boolean AVAILABLE;
    static final String ERROR;

    static {
        boolean available = false;
        String error = "";
        try {
            System.loadLibrary("dierecovery");
            available = true;
        } catch (LinkageError failure) {
            error = failure.toString();
        }
        AVAILABLE = available;
        ERROR = error;
    }

    static native String decodeFd(int descriptor, long offset, long bytes, boolean audio);

    private RecoveryDecodeEngine() {}
}
