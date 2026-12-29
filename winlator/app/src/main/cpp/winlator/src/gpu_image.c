#include <android/log.h>  // Modified by D2Android (changes 2026-10-09 to 2026-11-16).
#include <android/hardware_buffer.h>
#include <android/native_window.h>

#define EGL_EGLEXT_PROTOTYPES
#define GL_GLEXT_PROTOTYPES

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
#include <jni.h>
#include <string.h>
#include <stdbool.h>
#include <sys/mman.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <unistd.h>
#include <errno.h>
#include <poll.h>
#include <sys/socket.h>
#include <sys/stat.h>

#include "native_handle.h"
#include "winlator.h"

#define HAL_PIXEL_FORMAT_BGRA_8888 5

extern const native_handle_t* _Nullable AHardwareBuffer_getNativeHandle(const AHardwareBuffer* _Nonnull buffer);



static uint64_t hardwareBufferBytes(const AHardwareBuffer_Desc* desc) {
    if (desc->format == AHARDWAREBUFFER_FORMAT_BLOB) return desc->width;
    if (desc->format == AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM || desc->format == HAL_PIXEL_FORMAT_BGRA_8888)
        return (uint64_t)desc->stride * desc->height * (desc->layers ? desc->layers : 1) * 4;
    return 0;
}



static bool isBufferMemoryFd(int fd, uint64_t bytes) {
    int flags = fcntl(fd, F_GETFL);
    if (flags < 0 || (flags & O_ACCMODE) != O_RDWR) return false;
    off_t end = lseek(fd, 0, SEEK_END);
    if (end < 0) return false;
    lseek(fd, 0, SEEK_SET);
    return (uint64_t)end >= bytes && end > 0;
}






int AHardwareBuffer_getFd(AHardwareBuffer* hardwareBuffer) {
    const native_handle_t* nativeHandle = AHardwareBuffer_getNativeHandle(hardwareBuffer);
    if (!nativeHandle || nativeHandle->numFds <= 0) return -1;
    AHardwareBuffer_Desc desc = {0};
    AHardwareBuffer_describe(hardwareBuffer, &desc);
    uint64_t bytes = hardwareBufferBytes(&desc);
    for (int i = 0; i < nativeHandle->numFds; i++) {
        if (isBufferMemoryFd(nativeHandle->data[i], bytes)) return nativeHandle->data[i];
    }
    return nativeHandle->data[0];
}

EGLImageKHR createImageKHR(AHardwareBuffer* hardwareBuffer, int textureId) {
    const EGLint attribList[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};

    if (!hardwareBuffer) {
        __android_log_print(ANDROID_LOG_WARN, "GPUImage", "createImageKHR called with null AHardwareBuffer");
        return NULL;
    }

    EGLClientBuffer clientBuffer = eglGetNativeClientBufferANDROID(hardwareBuffer);
    if (!clientBuffer) {
        __android_log_print(ANDROID_LOG_WARN, "GPUImage", "eglGetNativeClientBufferANDROID failed eglErr=0x%x", eglGetError());
        return NULL;
    }

    EGLDisplay eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLImageKHR imageKHR = eglCreateImageKHR(eglDisplay, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, clientBuffer, attribList);
    if (!imageKHR) {
        __android_log_print(ANDROID_LOG_WARN, "GPUImage", "eglCreateImageKHR failed eglErr=0x%x", eglGetError());
        return NULL;
    }

    glBindTexture(GL_TEXTURE_2D, textureId);
    glEGLImageTargetTexture2DOES(GL_TEXTURE_2D, imageKHR);
    GLenum glErr = glGetError();
    if (glErr != GL_NO_ERROR) {
        __android_log_print(ANDROID_LOG_WARN, "GPUImage", "glEGLImageTargetTexture2DOES glErr=0x%x tex=%d", glErr, textureId);
    }
    glBindTexture(GL_TEXTURE_2D, 0);

    return imageKHR;
}

AHardwareBuffer* createHardwareBuffer(int width, int height, bool cpuAccess, bool useHALPixelFormatBGRA8888) {
    AHardwareBuffer_Desc buffDesc = {0};
    buffDesc.width = width;
    buffDesc.height = height;
    buffDesc.layers = 1;
    buffDesc.usage = cpuAccess ? AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN : AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT;
    buffDesc.format = useHALPixelFormatBGRA8888 ? HAL_PIXEL_FORMAT_BGRA_8888 : AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;

    AHardwareBuffer* hardwareBuffer = NULL;
    AHardwareBuffer_allocate(&buffDesc, &hardwareBuffer);

    return hardwareBuffer;
}

JNIEXPORT jlong JNICALL
Java_com_winlator_renderer_GPUImage_createHardwareBuffer(JNIEnv *env, jclass obj, jshort width,
                                                         jshort height, jboolean cpuAccess, jboolean useHALPixelFormatBGRA8888) {
    AHardwareBuffer* hardwareBuffer = createHardwareBuffer(width, height, cpuAccess, useHALPixelFormatBGRA8888);
    if (hardwareBuffer) {
        jclass cls = (*env)->GetObjectClass(env, obj);

        AHardwareBuffer_Desc buffDesc = {0};
        AHardwareBuffer_describe(hardwareBuffer, &buffDesc);

        jmethodID setStride = (*env)->GetMethodID(env, cls, "setStride", "(S)V");
        (*env)->CallVoidMethod(env, obj, setStride, (jshort)buffDesc.stride);

        int fd = AHardwareBuffer_getFd(hardwareBuffer);
        if (fd != -1) {
            jmethodID setNativeHandle = (*env)->GetMethodID(env, cls, "setNativeHandle", "(I)V");
            (*env)->CallVoidMethod(env, obj, setNativeHandle, fd);
        }
    }
    return (jlong)hardwareBuffer;
}

JNIEXPORT jlong JNICALL
Java_com_winlator_renderer_GPUImage_createImageKHR(JNIEnv *env, jclass obj,
                                                   jlong hardwareBufferPtr, jint textureId) {
    return (jlong)createImageKHR((AHardwareBuffer*)hardwareBufferPtr, textureId);
}

JNIEXPORT void JNICALL
Java_com_winlator_renderer_GPUImage_destroyHardwareBuffer(JNIEnv *env, jclass obj,
                                                          jlong hardwareBufferPtr, jboolean locked) {
    AHardwareBuffer* hardwareBuffer = (AHardwareBuffer*)hardwareBufferPtr;
    if (hardwareBuffer) {
        if (locked) {
            AHardwareBuffer_unlock(hardwareBuffer, NULL);
            locked = false;
        }
        AHardwareBuffer_release(hardwareBuffer);
    }
}

JNIEXPORT jobject JNICALL
Java_com_winlator_renderer_GPUImage_lockHardwareBuffer(JNIEnv *env, jclass obj,
                                                       jlong hardwareBufferPtr) {
    AHardwareBuffer* hardwareBuffer = (AHardwareBuffer*)hardwareBufferPtr;
    void *virtualAddr;
    AHardwareBuffer_lock(hardwareBuffer, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &virtualAddr);

    AHardwareBuffer_Desc buffDesc = {0};
    AHardwareBuffer_describe(hardwareBuffer, &buffDesc);

    jlong size = buffDesc.stride * buffDesc.height * 4;
    return (*env)->NewDirectByteBuffer(env, virtualAddr, size);
}

JNIEXPORT void JNICALL
Java_com_winlator_renderer_GPUImage_destroyImageKHR(JNIEnv *env, jclass obj, jlong imageKHRPtr) {
    EGLImageKHR imageKHR = (EGLImageKHR)imageKHRPtr;
    if (imageKHR) {
        EGLDisplay eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        eglDestroyImageKHR(eglDisplay, imageKHR);
    }
}

static int lastRecvAhbError = 0;

JNIEXPORT jboolean JNICALL
Java_com_winlator_renderer_GPUImage_isUnixSocketFd(JNIEnv *env, jclass cls, jint fd) {
    if (fd < 0) return JNI_FALSE;
    struct stat st;
    if (fstat(fd, &st) != 0) return JNI_FALSE;
    return S_ISSOCK(st.st_mode) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_com_winlator_renderer_GPUImage_recvHardwareBufferFromSocket(JNIEnv *env, jobject obj, jint fd) {
    lastRecvAhbError = 0;
    if (fd < 0) {
        lastRecvAhbError = -EINVAL;
        return 0;
    }
    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISSOCK(st.st_mode)) {
        lastRecvAhbError = -ENOTSOCK;
        return 0;
    }

    // Wait up to 2000ms for the sender to enqueue the AHardwareBuffer handle on the socketpair.
    struct pollfd pfd = { .fd = fd, .events = POLLIN };
    int pr;
    do {
        pr = poll(&pfd, 1, 2000);
    } while (pr < 0 && errno == EINTR);
    if (pr <= 0) {
        lastRecvAhbError = pr == 0 ? -ETIMEDOUT : -errno;
        __android_log_print(ANDROID_LOG_WARN, "GPUImage", "poll on AHB socket fd=%d failed: %d", fd, lastRecvAhbError);
        return 0;
    }

    AHardwareBuffer* hardwareBuffer = NULL;
    int rc = AHardwareBuffer_recvHandleFromUnixSocket(fd, &hardwareBuffer);
    if (rc != 0 || !hardwareBuffer) {
        lastRecvAhbError = rc != 0 ? rc : -EIO;
        __android_log_print(ANDROID_LOG_WARN, "GPUImage", "AHardwareBuffer_recvHandleFromUnixSocket(fd=%d) failed rc=%d", fd, rc);
        return 0;
    }

    // Unblock sender if it waits on read(sock_fds[0], ..., 1) after flushing DRI3.
    // Use MSG_NOSIGNAL so a closed peer never kills the process with SIGPIPE.
    uint8_t ack = 1;
    (void)send(fd, &ack, 1, MSG_NOSIGNAL);

    AHardwareBuffer_Desc buffDesc = {0};
    AHardwareBuffer_describe(hardwareBuffer, &buffDesc);

    jclass cls = (*env)->GetObjectClass(env, obj);
    jmethodID setStride = (*env)->GetMethodID(env, cls, "setStride", "(S)V");
    if (setStride) (*env)->CallVoidMethod(env, obj, setStride, (jshort)buffDesc.stride);

    __android_log_print(ANDROID_LOG_INFO, "GPUImage",
                        "imported AHB from socket fd=%d: %ux%u stride=%u fmt=0x%x usage=0x%llx",
                        fd, buffDesc.width, buffDesc.height, buffDesc.stride, buffDesc.format,
                        (unsigned long long)buffDesc.usage);
    return (jlong)hardwareBuffer;
}

JNIEXPORT jint JNICALL
Java_com_winlator_renderer_GPUImage_getLastRecvAhbError(JNIEnv *env, jclass cls) {
    return lastRecvAhbError;
}

JNIEXPORT jstring JNICALL
Java_com_winlator_renderer_GPUImage_describeHardwareBuffer(JNIEnv *env, jclass cls, jlong hardwareBufferPtr) {
    char buf[192];
    AHardwareBuffer* hb = (AHardwareBuffer*)hardwareBufferPtr;
    if (!hb) return (*env)->NewStringUTF(env, "null");
    AHardwareBuffer_Desc d = {0};
    AHardwareBuffer_describe(hb, &d);
    snprintf(buf, sizeof(buf), "%ux%u stride=%u layers=%u fmt=0x%x usage=0x%llx",
             d.width, d.height, d.stride, d.layers, d.format, (unsigned long long)d.usage);
    return (*env)->NewStringUTF(env, buf);
}
