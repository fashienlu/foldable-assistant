package com.bliss.headless;

/**
 * Binder protocol shared by the UI process and the Shizuku user service.
 *
 * <p>All commands are synchronous {@code IBinder.transact} calls. JSON commands
 * answer with a JSON string; frame commands answer with
 * {@code int ok, String error, byte[] jpeg}.
 */
final class Protocol {
    private Protocol() {
    }

    static final int VERSION = 10;

    static final int CMD_STATUS = 1;
    static final int CMD_CREATE = 2;
    static final int CMD_RELEASE = 3;
    static final int CMD_LIST_APPS = 4;
    static final int CMD_LAUNCH_APP = 5;
    static final int CMD_CAPTURE = 6;
    static final int CMD_TAP = 7;
    static final int CMD_SWIPE = 8;
    static final int CMD_KEY = 9;
    static final int CMD_TEXT = 10;
    // Shizuku UserService destroy transaction, not the AIDL method index.
    static final int SHIZUKU_DESTROY = 16777115;
    static final int CMD_ATTACH_OWNER = 60;
    static final int CMD_REHEARSE = 61, CMD_PULSE = 62, CMD_END_REHEARSAL = 63, CMD_CONTROLLED = 64;
    static final int CMD_SHUTDOWN = 14;
    static final int CMD_LOG_TAIL = 16;

    // Repackaged clones
    static final int CMD_CLONE_LIST = 20;
    static final int CMD_CLONE_CREATE_INSTALLED = 21;
    static final int CMD_CLONE_CREATE_APK = 22;
    static final int CMD_CLONE_LAUNCH = 23;
    static final int CMD_CLONE_KILL = 24;
    static final int CMD_CLONE_DELETE = 25;
    static final int CMD_AUTH = 27;
    static final int CMD_COVER_FULLSCREEN = 28;
    static final int CMD_COVER_FULLSCREEN_LIST = 29;
    static final int CMD_TOUCH_DEVICES = 30;
    static final int CMD_TOUCH_START = 31;
    static final int CMD_TOUCH_STOP = 32;
    static final int CMD_FOLD_STATES = 33;
    static final int CMD_FOLD_SET_STATE = 34;
    static final int CMD_FOLD_RESET = 35;
    static final int CMD_SCREEN_TOPOLOGY = 36;
    static final int CMD_AUTO_IDLE_MODE = 37;
    // 38 retired; do not reuse the old notification transport command.
    static final int CMD_TOUCH_STATUS = 39;
    static final int CMD_IDLE_DIRECT = 40;
    static final int CMD_IDLE_PRESENTATION_PREPARE = 41;
    static final int CMD_IDLE_PRESENTATION_RESET = 42;
    static final int CMD_COVER_ALLOW_ALL = 43;
    static final int CMD_VIRTUAL_OPERATION = 44;
    static final int CMD_VIRTUAL_FOREGROUND = 45;
    static final int CMD_VIRTUAL_FRAME = 46;
    static final int CMD_TEST_DISPLAY = 47;
    static final int CMD_TEST_DISPLAY_TAP = 51;
    static final int CMD_EMPTY_DISPLAY_PROBE = 52;
    static final int CMD_OPEN_LOCAL_WORKSPACE = 53;
    static final int CMD_CLOSE_LOCAL_WORKSPACE = 54;
    static final int CMD_LOCAL_WORKSPACE_INPUT = 55;
    static final int CMD_LOCAL_WORKSPACE_SURFACE = 56;
    static final int CMD_COVER_MIRROR_OPEN = 57;
    static final int CMD_COVER_MIRROR_TOUCH = 58;
    static final int CMD_COVER_MIRROR_CLOSE = 59;
    // Only physical-screen UI operations and internal session cleanup are dispatched.
    static boolean isHandledTransaction(int code) {
        return switch (code) {
            case CMD_CONTROLLED, CMD_REHEARSE, CMD_PULSE, CMD_END_REHEARSAL,
                 CMD_STATUS, CMD_RELEASE, CMD_LIST_APPS, CMD_SHUTDOWN, CMD_LOG_TAIL,
                 CMD_COVER_FULLSCREEN, CMD_COVER_FULLSCREEN_LIST, CMD_COVER_ALLOW_ALL,
                 CMD_TOUCH_DEVICES, CMD_TOUCH_START, CMD_TOUCH_STOP, CMD_TOUCH_STATUS,
                 CMD_FOLD_STATES, CMD_FOLD_SET_STATE, CMD_FOLD_RESET, CMD_SCREEN_TOPOLOGY,
                 CMD_AUTO_IDLE_MODE, CMD_IDLE_DIRECT, CMD_IDLE_PRESENTATION_RESET -> true;
            default -> false;
        };
    }

    static final String TEST_DISPLAY_NAME = "MixFlip QA Test Display";

    /** Class instantiated by Shizuku inside the shell process. Must stay public. */
    static final String SERVICE_CLASS = "com.bliss.headless.DisplayService";
    static final String SERVICE_TAG = "headless-display";
    static final int SERVICE_VERSION = 35;
}
