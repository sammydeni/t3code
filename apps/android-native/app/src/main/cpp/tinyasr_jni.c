// JNI bridge between dev.t3.mobile.voice.TinyAsr and the TinyASR C API.
#include <android/asset_manager_jni.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"

#define JNI(ret, name) JNIEXPORT ret JNICALL Java_dev_t3_mobile_voice_TinyAsr_##name

static void fail(JNIEnv *env, const char *message) {
    jclass type = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (type) (*env)->ThrowNew(env, type, message);
}

JNI(jlong, load)(JNIEnv *env, jobject self, jobject assets, jstring model_path, jstring vad_path) {
    (void)self;
    AAssetManager *manager = AAssetManager_fromJava(env, assets);
    const char *model_name = (*env)->GetStringUTFChars(env, model_path, NULL);
    if (!model_name) return 0;
    const char *vad_name = (*env)->GetStringUTFChars(env, vad_path, NULL);
    if (!vad_name) {
        (*env)->ReleaseStringUTFChars(env, model_path, model_name);
        return 0;
    }
    AAsset *model = AAssetManager_open(manager, model_name, AASSET_MODE_BUFFER);
    AAsset *vad = AAssetManager_open(manager, vad_name, AASSET_MODE_BUFFER);
    (*env)->ReleaseStringUTFChars(env, model_path, model_name);
    (*env)->ReleaseStringUTFChars(env, vad_path, vad_name);

    const void *model_data = model ? AAsset_getBuffer(model) : NULL;
    const void *vad_data = vad ? AAsset_getBuffer(vad) : NULL;
    char err[256] = "TinyASR model is missing from the app";
    tinyasr_models *models = NULL;
    if (model_data && vad_data)
        models = tinyasr_load(model_data, (size_t)AAsset_getLength64(model), vad_data,
                              (size_t)AAsset_getLength64(vad), err, sizeof err);
    if (model) AAsset_close(model);
    if (vad) AAsset_close(vad);
    if (!models) fail(env, err);
    return (jlong)(intptr_t)models;
}

JNI(void, free)(JNIEnv *env, jobject self, jlong models) {
    (void)env, (void)self;
    tinyasr_free((tinyasr_models *)(intptr_t)models);
}

JNI(jlong, open)(JNIEnv *env, jobject self, jlong models, jstring language) {
    (void)self;
    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    if (!lang) return 0;
    char err[256] = "TinyASR could not start";
    tinyasr_file *file = tinyasr_file_new((tinyasr_models *)(intptr_t)models, lang, 0, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, language, lang);
    if (!file) fail(env, err);
    return (jlong)(intptr_t)file;
}

JNI(void, push)(JNIEnv *env, jobject self, jlong file, jshortArray pcm, jint count) {
    (void)self;
    jshort in[1024];
    float out[1024];
    for (jint at = 0; at < count;) {
        jint n = count - at < 1024 ? count - at : 1024;
        (*env)->GetShortArrayRegion(env, pcm, at, n, in);
        if ((*env)->ExceptionCheck(env)) return;
        for (jint i = 0; i < n; i++) out[i] = in[i] / 32768.0f;
        tinyasr_file_push((tinyasr_file *)(intptr_t)file, out, (size_t)n);
        at += n;
    }
}

JNI(void, finish)(JNIEnv *env, jobject self, jlong file) {
    (void)env, (void)self;
    tinyasr_file_finish((tinyasr_file *)(intptr_t)file);
}

// UTF-8 bytes, not a jstring: NewStringUTF expects Java's modified UTF-8.
JNI(jbyteArray, next)(JNIEnv *env, jobject self, jlong file) {
    (void)self;
    const char *json = tinyasr_file_next((tinyasr_file *)(intptr_t)file);
    if (!json) return NULL;
    jsize n = (jsize)strlen(json);
    jbyteArray bytes = (*env)->NewByteArray(env, n);
    if (bytes) (*env)->SetByteArrayRegion(env, bytes, 0, n, (const jbyte *)json);
    return bytes;
}

JNI(void, close)(JNIEnv *env, jobject self, jlong file) {
    (void)env, (void)self;
    tinyasr_file_free((tinyasr_file *)(intptr_t)file);
}
