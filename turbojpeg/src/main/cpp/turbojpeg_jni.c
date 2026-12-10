// JNI bridge: encode one planar I420 frame straight to JPEG with TurboJPEG, into a caller-owned buffer.
#include <jni.h>
#include <stdint.h>
#include <turbojpeg.h>

JNIEXPORT jlong JNICALL
Java_app_dashline_turbojpeg_TurboJpeg_nativeCreate(JNIEnv *env, jclass clazz) {
    return (jlong) (intptr_t) tj3Init(TJINIT_COMPRESS);
}

JNIEXPORT void JNICALL
Java_app_dashline_turbojpeg_TurboJpeg_nativeDestroy(JNIEnv *env, jclass clazz, jlong handle) {
    tj3Destroy((tjhandle) (intptr_t) handle);
}

/** The worst-case JPEG size for a 4:2:0 frame, so the output buffer never has to grow mid-encode. */
JNIEXPORT jlong JNICALL
Java_app_dashline_turbojpeg_TurboJpeg_nativeBufferSize(JNIEnv *env, jclass clazz, jint width, jint height) {
    return (jlong) tj3JPEGBufSize(width, height, TJSAMP_420);
}

/**
 * Encodes [i420] (Y, then U, then V, tightly packed; even width and height) into [out].
 * Returns the JPEG size, or -1 on error.
 */
JNIEXPORT jint JNICALL
Java_app_dashline_turbojpeg_TurboJpeg_nativeCompressI420(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray i420,
        jint width, jint height, jint quality, jboolean fastDct, jboolean optimize, jbyteArray out) {
    tjhandle tj = (tjhandle) (intptr_t) handle;
    if (tj3Set(tj, TJPARAM_QUALITY, quality) || tj3Set(tj, TJPARAM_SUBSAMP, TJSAMP_420) ||
        tj3Set(tj, TJPARAM_FASTDCT, fastDct ? 1 : 0) ||
        tj3Set(tj, TJPARAM_OPTIMIZE, optimize ? 1 : 0) || // per-image Huffman tables, as Skia's encoder uses
        tj3Set(tj, TJPARAM_NOREALLOC, 1)) return -1;

    const size_t ySize = (size_t) width * height;
    if ((size_t) (*env)->GetArrayLength(env, i420) < ySize + ySize / 2) return -1;
    size_t size = (size_t) (*env)->GetArrayLength(env, out);
    unsigned char *src = (*env)->GetPrimitiveArrayCritical(env, i420, NULL);
    unsigned char *dst = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
    int rc = -1;
    if (src && dst) {
        const unsigned char *planes[3] = {src, src + ySize, src + ySize + ySize / 4};
        int strides[3] = {width, width / 2, width / 2};
        rc = tj3CompressFromYUVPlanes8(tj, planes, width, strides, height, &dst, &size);
    }
    if (dst) (*env)->ReleasePrimitiveArrayCritical(env, out, dst, 0);
    if (src) (*env)->ReleasePrimitiveArrayCritical(env, i420, src, JNI_ABORT);
    return rc == 0 ? (jint) size : -1;
}
