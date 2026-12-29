#include <stdio.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <string.h>
#include <fcntl.h>
#include <errno.h>
#include <sys/stat.h>
#include <stdbool.h>
#include <pthread.h>
#include <sys/ipc.h>
#include <sys/syscall.h>
#include <jni.h>
#include <android/log.h>
#include <android/sharedmem.h>

#define __u32 uint32_t
#include <linux/ashmem.h>

int ashmemCreateRegion(const char* name, int64_t size) {
#if __ANDROID_API__ >= 26
    int fd = ASharedMemory_create(name, size);
    if (fd < 0) return -1;
    return fd;
#else
    int fd = open("/dev/ashmem", O_RDWR);
    if (fd < 0) return -1;

    char nameBuffer[ASHMEM_NAME_LEN] = {0};
    strncpy(nameBuffer, name, sizeof(nameBuffer));
    nameBuffer[sizeof(nameBuffer) - 1] = 0;

    int ret = ioctl(fd, ASHMEM_SET_NAME, nameBuffer);
    if (ret < 0) goto error;

    ret = ioctl(fd, ASHMEM_SET_SIZE, size);
    if (ret < 0) goto error;

    return fd;
error:
    close(fd);
    return -1;
#endif
}

static int memfd_create(const char *name, unsigned int flags) {
#ifdef __NR_memfd_create
    return syscall(__NR_memfd_create, name, flags);
#else
    return -1;
#endif
}

int createMemoryFd(const char* name, int64_t size) {
    int fd = memfd_create(name, MFD_ALLOW_SEALING);
    if (fd < 0) return -1;

    int res = ftruncate(fd, size);
    if (res < 0) {
        close(fd);
        return -1;
    }

    return fd;
}

JNIEXPORT jint JNICALL
Java_com_winlator_sysvshm_SysVSharedMemory_ashmemCreateRegion(JNIEnv *env, jobject obj, jint index,
                                                              jlong size) {
    char name[32];
    sprintf(name, "sysvshm-%d", index);
    return ashmemCreateRegion(name, size);
}

static __thread int lastMapErrno = 0;

JNIEXPORT jobject JNICALL
Java_com_winlator_sysvshm_SysVSharedMemory_mapSHMSegment(JNIEnv *env, jobject obj, jint fd, jlong size, jint offset, jboolean readonly) {
    if (fd < 0 || size <= 0) {
        lastMapErrno = EINVAL;
        return NULL;
    }
    errno = 0;
    char *data = mmap(NULL, size, readonly ? PROT_READ : PROT_WRITE | PROT_READ, MAP_SHARED, fd, offset);
    if (data == MAP_FAILED) {
        lastMapErrno = errno;
        __android_log_print(ANDROID_LOG_WARN, "SysVSHM", "mmap failed fd=%d size=%lld off=%d ro=%d errno=%d (%s)",
                            fd, (long long)size, offset, readonly ? 1 : 0, lastMapErrno, strerror(lastMapErrno));
        return NULL;
    }
    lastMapErrno = 0;
    return (*env)->NewDirectByteBuffer(env, data, size);
}

JNIEXPORT jint JNICALL
Java_com_winlator_sysvshm_SysVSharedMemory_getLastMapErrno(JNIEnv *env, jclass cls) {
    return lastMapErrno;
}

JNIEXPORT jlong JNICALL
Java_com_winlator_sysvshm_SysVSharedMemory_getFdSize(JNIEnv *env, jclass cls, jint fd) {
    if (fd < 0) return -1;
    struct stat st;
    if (fstat(fd, &st) == 0 && st.st_size > 0) return (jlong)st.st_size;
    off_t cur = lseek(fd, 0, SEEK_CUR);
    if (cur >= 0) {
        off_t end = lseek(fd, 0, SEEK_END);
        lseek(fd, cur, SEEK_SET);
        if (end >= 0) return (jlong)end;
    }
    return fstat(fd, &st) == 0 ? (jlong)st.st_size : -1;
}

JNIEXPORT jstring JNICALL
Java_com_winlator_sysvshm_SysVSharedMemory_describeFd(JNIEnv *env, jclass cls, jint fd) {
    char procPath[64];
    char target[256];
    if (fd < 0) return (*env)->NewStringUTF(env, "invalid");
    snprintf(procPath, sizeof(procPath), "/proc/self/fd/%d", fd);
    ssize_t len = readlink(procPath, target, sizeof(target) - 1);
    if (len > 0) {
        target[len] = '\0';
        return (*env)->NewStringUTF(env, target);
    }
    struct stat st;
    if (fstat(fd, &st) == 0) {
        snprintf(target, sizeof(target), "mode=0%o size=%lld", (unsigned int)st.st_mode, (long long)st.st_size);
        return (*env)->NewStringUTF(env, target);
    }
    snprintf(target, sizeof(target), "err=%d", errno);
    return (*env)->NewStringUTF(env, target);
}

JNIEXPORT void JNICALL
Java_com_winlator_sysvshm_SysVSharedMemory_unmapSHMSegment(JNIEnv *env, jobject obj, jobject data,
                                                           jlong size) {
    char *dataAddr = (*env)->GetDirectBufferAddress(env, data);
    munmap(dataAddr, size);
}

JNIEXPORT jint JNICALL
Java_com_winlator_sysvshm_SysVSharedMemory_createMemoryFd(JNIEnv *env, jclass obj, jstring name,
                                                          jint size) {
    const char *namePtr = (*env)->GetStringUTFChars(env, name, 0);

    int fd = createMemoryFd(namePtr, size);
    (*env)->ReleaseStringUTFChars(env, name, namePtr);
    if (fd < 0) return -1;

    return fd;
}