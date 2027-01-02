package com.bliss.headless;

/** InputManager injection modes: wait for dispatch result (1) or target completion (2). */
final class TouchInjectionPolicy {
    static int mode(boolean move) { return move ? 1 : 2; }
    private TouchInjectionPolicy() {}
}
