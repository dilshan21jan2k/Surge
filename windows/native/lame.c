/* The bridge between Surge (engine/stream/Mp3.kt) and the LAME encoder. Built by tools/lame.sh. */
#include <jni.h>
#include <stdint.h>
#include <lame.h>

#define NAME(f) Java_com_surge_dm_engine_stream_Lame_##f
#define LAME(h) ((lame_global_flags *) (intptr_t) (h))

JNIEXPORT jlong JNICALL NAME(open)(JNIEnv *env, jclass c, jint rate, jint channels, jint kbps) {
    lame_global_flags *g = lame_init();
    if (!g) return 0;
    lame_set_in_samplerate(g, rate);
    lame_set_num_channels(g, channels);
    lame_set_mode(g, channels == 1 ? MONO : JOINT_STEREO);
    lame_set_VBR(g, vbr_off);
    lame_set_brate(g, kbps);
    lame_set_quality(g, 2);
    lame_set_write_id3tag_automatic(g, 0);
    if (lame_init_params(g) < 0) { lame_close(g); return 0; }
    return (jlong) (intptr_t) g;
}

JNIEXPORT jint JNICALL NAME(encode)(JNIEnv *env, jclass c, jlong h, jshortArray pcm, jint count, jbyteArray out) {
    lame_global_flags *g = LAME(h);
    jshort *in = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (!in) return -2;
    jbyte *to = (*env)->GetByteArrayElements(env, out, NULL);
    int n = -2;
    if (to) {
        int size = (*env)->GetArrayLength(env, out);
        n = lame_get_num_channels(g) == 1
            ? lame_encode_buffer(g, in, in, count, (unsigned char *) to, size)
            : lame_encode_buffer_interleaved(g, in, count / 2, (unsigned char *) to, size);
        (*env)->ReleaseByteArrayElements(env, out, to, 0);
    }
    (*env)->ReleaseShortArrayElements(env, pcm, in, JNI_ABORT);
    return n;
}

JNIEXPORT jint JNICALL NAME(flush)(JNIEnv *env, jclass c, jlong h, jbyteArray out) {
    jbyte *to = (*env)->GetByteArrayElements(env, out, NULL);
    if (!to) return -2;
    int n = lame_encode_flush(LAME(h), (unsigned char *) to, (*env)->GetArrayLength(env, out));
    (*env)->ReleaseByteArrayElements(env, out, to, 0);
    return n;
}

JNIEXPORT jint JNICALL NAME(info)(JNIEnv *env, jclass c, jlong h, jbyteArray out) {
    jbyte *to = (*env)->GetByteArrayElements(env, out, NULL);
    if (!to) return -2;
    int n = (int) lame_get_lametag_frame(LAME(h), (unsigned char *) to, (*env)->GetArrayLength(env, out));
    (*env)->ReleaseByteArrayElements(env, out, to, 0);
    return n;
}

JNIEXPORT void JNICALL NAME(close)(JNIEnv *env, jclass c, jlong h) { lame_close(LAME(h)); }
