package com.bliss.headless;

/** JNI boundary for the Rust build. No device operations are handled here. */
final class RustDisplayPolicy {
    static { System.loadLibrary("mixflip_rust_preview"); }

    private RustDisplayPolicy() {}

    static native int nativeFailure(boolean exists, boolean valid, int flags, int presentationFlag);
}
