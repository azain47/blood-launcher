#include <android/log.h>
#include <jni.h>
#include <stddef.h>
#include <stdint.h>

extern int32_t blood_android_register_view(uint64_t java_vm);

static JavaVM *g_launcher_vm = NULL;
static jclass g_bridge_cls = NULL;
static jmethodID g_on_cmd_mid = NULL;

int32_t blood_launcher_register_jni(uint64_t java_vm) {
    int32_t ver = blood_android_register_view(java_vm);
    if (ver < 0) return ver;
    JavaVM *vm = (JavaVM *)(uintptr_t)java_vm;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK || !env) {
        return JNI_ERR;
    }
    jclass local_cls = (*env)->FindClass(env, "dev/azain/bloodlauncher/LauncherBridge");
    if (!local_cls) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        __android_log_print(ANDROID_LOG_ERROR, "BloodLauncher", "LauncherBridge class not found");
        return JNI_ERR;
    }
    jmethodID mid = (*env)->GetStaticMethodID(env, local_cls, "onNativeCommand", "(I[B)V");
    if (!mid) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        (*env)->DeleteLocalRef(env, local_cls);
        __android_log_print(ANDROID_LOG_ERROR, "BloodLauncher", "onNativeCommand method not found");
        return JNI_ERR;
    }
    g_bridge_cls = (jclass)(*env)->NewGlobalRef(env, local_cls);
    (*env)->DeleteLocalRef(env, local_cls);
    if (!g_bridge_cls) return JNI_ERR;
    g_on_cmd_mid = mid;
    g_launcher_vm = vm;
    return ver;
}

int32_t blood_launcher_cmd(uint32_t cmd, const uint8_t *payload, size_t len) {
    if (!g_launcher_vm || !g_bridge_cls || !g_on_cmd_mid) return -1;
    JNIEnv *env = NULL;
    bool attached = false;
    jint st = (*g_launcher_vm)->GetEnv(g_launcher_vm, (void **)&env, JNI_VERSION_1_6);
    if (st == JNI_EDETACHED) {
        if ((*g_launcher_vm)->AttachCurrentThread(g_launcher_vm, &env, NULL) != JNI_OK || !env) {
            return -2;
        }
        attached = true;
    } else if (st != JNI_OK || !env) {
        return -3;
    }
    jbyteArray arr = NULL;
    if (payload && len > 0) {
        arr = (*env)->NewByteArray(env, (jsize)len);
        if (arr) {
            (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)payload);
        }
    }
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_on_cmd_mid, (jint)cmd, arr);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
    if (arr) (*env)->DeleteLocalRef(env, arr);
    if (attached) (*g_launcher_vm)->DetachCurrentThread(g_launcher_vm);
    return 0;
}
