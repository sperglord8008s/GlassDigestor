// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

/** Native software decoding and descriptor-only MP4 rebuilding. */
final class RecoveryDecodeEngine {
    static final String WORKER = "recovery-decode";
    static final String REMUX_WORKER = "recovery-remux-mp4";
    static final String TIMED_AVC_WORKER = "recovery-timed-avc";
    static final int MAX_FPS = 240;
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

    static native String remuxMp4Fd(int source, int output, long offset, long bytes);

    static native String timedAvcFd(int source, int output, long bytes, int prefixBytes, int fpsOverride);

    private RecoveryDecodeEngine() {}
}
