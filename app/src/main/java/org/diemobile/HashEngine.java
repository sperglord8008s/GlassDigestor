// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import java.nio.charset.StandardCharsets;

/** Descriptor-only digest bridge; production invocation belongs to the worker. */
final class HashEngine {
    static final boolean AVAILABLE;
    static final String ERROR;
    static {
        boolean available=false;String error="";
        try { System.loadLibrary("diehash");available=true; }
        catch(LinkageError failure) { error=failure.toString(); }
        AVAILABLE=available;ERROR=error;
    }
    /** F_GETFL on a borrowed worker descriptor. Returns -1 on failure. */
    static native int descriptorFlags(int descriptor);
    private static native byte[] probeFd(int descriptor);
    static String scanFd(int descriptor) {
        byte[] bytes=probeFd(descriptor);
        return bytes==null?null:new String(bytes,StandardCharsets.UTF_8);
    }
    private HashEngine() {}
}
