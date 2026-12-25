package com.bliss.headless;

/** (Process-local) Rust decision engine; Android/Shizuku performs the approved operation. */
final class ScreenCore {
    static final int READY = 1, AUTHORIZED = 2, SESSION = 4;
    static final int BAD_ARGUMENT = -1, NEED_PERMISSION = -2, NEED_SESSION = -3;
    static final int NOOP = 1 << 12, MIRROR_X = 1 << 9, MIRROR_Y = 1 << 10;
    private static final boolean LOADED;
    static {
        boolean loaded = false;
        try {
            System.loadLibrary("flip_screen_core");
            loaded = nativeVersion() == 1;
        } catch (LinkageError | SecurityException ignored) { /* fail explicitly in require() */ }
        LOADED = loaded;
    }
    private ScreenCore() {}
    private static native int nativeVersion();
    private static native int nativePlan(String method, int flags, int value, String target, boolean x, boolean y);
    static boolean available() { return LOADED; }

    static final class PolicyException extends RuntimeException {
        final String code;
        PolicyException(String code,String message) { super(message); this.code=code; }
    }

    static int require(String method, int flags, int value, String target, boolean x, boolean y) {
        if (!LOADED) throw new PolicyException("CORE_UNAVAILABLE", "Rust 屏幕控制核心未加载，请重新安装匹配版本。");
        final int result;
        try { result = nativePlan(method, flags, value, target, x, y); }
        catch (LinkageError e) { throw new PolicyException("CORE_UNAVAILABLE", "Rust 屏幕控制核心与应用版本不匹配。"); }
        if (result == BAD_ARGUMENT) throw new PolicyException("BAD_ARGUMENT","输入不符合屏幕操作规则。");
        if (result == NEED_PERMISSION) throw new PolicyException("NOT_AUTHORIZED","请先授权 Shizuku。");
        if (result == NEED_SESSION) throw new PolicyException("NOT_CONNECTED","请先启动折叠会话。");
        if (result < 0) throw new PolicyException("CORE_UNAVAILABLE","Rust 屏幕控制核心返回了未知状态。");
        return result;
    }
}
