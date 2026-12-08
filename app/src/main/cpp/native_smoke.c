#include <jni.h>

JNIEXPORT jint JNICALL
Java_com_minimumviablegrind_millstone_nativebridge_NativeSmokeBridge_protocolVersion(
        JNIEnv *environment, jobject bridge) {
    (void)environment;
    (void)bridge;
    return 1;
}
