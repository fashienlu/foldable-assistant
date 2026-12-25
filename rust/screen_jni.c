#include <jni.h>
#include <stdint.h>

extern int32_t flip_screen_core_version(void);
extern int32_t flip_screen_core_plan(const char *, int32_t, int32_t, const char *, uint8_t, uint8_t);

JNIEXPORT jint JNICALL Java_com_bliss_headless_ScreenCore_nativeVersion(JNIEnv *env, jclass klass) {
    (void)env;
    (void)klass;
    return flip_screen_core_version();
}

JNIEXPORT jint JNICALL Java_com_bliss_headless_ScreenCore_nativePlan(
    JNIEnv *env, jclass klass, jstring method, jint flags, jint value, jstring target,
    jboolean mirror_x, jboolean mirror_y) {
    (void)klass;
    if (method == NULL || target == NULL) return -1;
    const char *method_utf = (*env)->GetStringUTFChars(env, method, NULL);
    if (method_utf == NULL) return -1;
    const char *target_utf = (*env)->GetStringUTFChars(env, target, NULL);
    if (target_utf == NULL) {
        (*env)->ReleaseStringUTFChars(env, method, method_utf);
        return -1;
    }
    jint result = flip_screen_core_plan(method_utf, flags, value, target_utf, mirror_x, mirror_y);
    (*env)->ReleaseStringUTFChars(env, target, target_utf);
    (*env)->ReleaseStringUTFChars(env, method, method_utf);
    return result;
}
