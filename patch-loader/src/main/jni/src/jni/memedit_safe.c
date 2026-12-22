#define _GNU_SOURCE
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <pthread.h>
#include <android/log.h>

#define TAG "LSPatch-MemEdit"
#define MAX_PIPE_CHUNK 16384
#define PAGE_SIZE_BYTES 4096

#define TYPE_I32 0
#define TYPE_I64 1
#define TYPE_F32 2
#define TYPE_F64 3
#define TYPE_STR 4
#define TYPE_I16 5
#define TYPE_I8  6

static pthread_mutex_t g_pipe_lock = PTHREAD_MUTEX_INITIALIZER;
static int g_pipe_fds[2] = {-1, -1};
static size_t g_pipe_cap = PAGE_SIZE_BYTES;

static int ensure_pipe_locked(void) {
    if (g_pipe_fds[0] >= 0 && g_pipe_fds[1] >= 0) {
        return 0;
    }
    if (pipe2(g_pipe_fds, O_CLOEXEC | O_NONBLOCK) != 0) {
        g_pipe_fds[0] = -1;
        g_pipe_fds[1] = -1;
        return -1;
    }
#ifdef F_SETPIPE_SZ
    fcntl(g_pipe_fds[1], F_SETPIPE_SZ, 65536);
#endif
#ifdef F_GETPIPE_SZ
    int sz = fcntl(g_pipe_fds[1], F_GETPIPE_SZ);
    if (sz >= PAGE_SIZE_BYTES) {
        g_pipe_cap = (size_t)sz;
        if (g_pipe_cap > MAX_PIPE_CHUNK) g_pipe_cap = MAX_PIPE_CHUNK;
    } else {
        g_pipe_cap = PAGE_SIZE_BYTES;
    }
#else
    g_pipe_cap = PAGE_SIZE_BYTES;
#endif
    return 0;
}

static void drain_pipe_locked(void) {
    uint8_t trash[4096];
    while (read(g_pipe_fds[0], trash, sizeof(trash)) > 0) {
    }
}

static ssize_t safe_read_via_pipe(uintptr_t addr, uint8_t *dst, size_t len) {
    if (addr == 0 || dst == NULL || len == 0 || len > MAX_PIPE_CHUNK) {
        return -1;
    }

    pthread_mutex_lock(&g_pipe_lock);
    if (ensure_pipe_locked() != 0) {
        pthread_mutex_unlock(&g_pipe_lock);
        return -1;
    }

    size_t chunk = (len <= g_pipe_cap) ? len : g_pipe_cap;
    ssize_t written = write(g_pipe_fds[1], (const void *)addr, chunk);
    if (written <= 0) {
        if (errno == EAGAIN) {
            drain_pipe_locked();
            written = write(g_pipe_fds[1], (const void *)addr, chunk);
        }
        if (written <= 0) {
            pthread_mutex_unlock(&g_pipe_lock);
            return -1;
        }
    }

    size_t total = 0;
    while (total < (size_t)written) {
        ssize_t r = read(g_pipe_fds[0], dst + total, (size_t)written - total);
        if (r > 0) {
            total += (size_t)r;
        } else if (r < 0 && errno == EINTR) {
            continue;
        } else {
            break;
        }
    }
    if (total != (size_t)written) {
        drain_pipe_locked();
        pthread_mutex_unlock(&g_pipe_lock);
        return -1;
    }
    pthread_mutex_unlock(&g_pipe_lock);
    return (ssize_t)total;
}

static void scan_buffer(
        int type,
        const uint8_t *buf,
        size_t len,
        uintptr_t baseAddr,
        const uint8_t *target,
        size_t tLen,
        jlong *outAddrs,
        int maxMatches,
        int *hitCount
) {
    if (len < tLen || *hitCount >= maxMatches) return;
    size_t step = (type == TYPE_STR || type == TYPE_I8) ? 1 : (type == TYPE_I16 ? 2 : 4);
    size_t limit = len - tLen;

    if (type == TYPE_I32 && tLen == 4) {
        int32_t tv;
        memcpy(&tv, target, 4);
        for (size_t off = 0; off <= limit; off += 4) {
            int32_t v;
            memcpy(&v, buf + off, 4);
            if (v == tv) {
                outAddrs[(*hitCount)++] = (jlong)(baseAddr + off);
                if (*hitCount >= maxMatches) return;
            }
        }
        return;
    }
    if (type == TYPE_I64 && tLen == 8) {
        int64_t tv;
        memcpy(&tv, target, 8);
        for (size_t off = 0; off <= limit; off += 4) {
            int64_t v;
            memcpy(&v, buf + off, 8);
            if (v == tv) {
                outAddrs[(*hitCount)++] = (jlong)(baseAddr + off);
                if (*hitCount >= maxMatches) return;
            }
        }
        return;
    }
    if (type == TYPE_F32 && tLen == 4) {
        float tv;
        memcpy(&tv, target, 4);
        if (isnan(tv)) return;
        for (size_t off = 0; off <= limit; off += 4) {
            float v;
            memcpy(&v, buf + off, 4);
            if (!isnan(v) && fabsf(v - tv) < 1e-3f) {
                outAddrs[(*hitCount)++] = (jlong)(baseAddr + off);
                if (*hitCount >= maxMatches) return;
            }
        }
        return;
    }
    if (type == TYPE_F64 && tLen == 8) {
        double tv;
        memcpy(&tv, target, 8);
        if (isnan(tv)) return;
        for (size_t off = 0; off <= limit; off += 4) {
            double v;
            memcpy(&v, buf + off, 8);
            if (!isnan(v) && fabs(v - tv) < 1e-5) {
                outAddrs[(*hitCount)++] = (jlong)(baseAddr + off);
                if (*hitCount >= maxMatches) return;
            }
        }
        return;
    }

    if (type == TYPE_I16 && tLen == 2) {
        int16_t tv;
        memcpy(&tv, target, 2);
        for (size_t off = 0; off <= limit; off += 2) {
            int16_t v;
            memcpy(&v, buf + off, 2);
            if (v == tv) {
                outAddrs[(*hitCount)++] = (jlong)(baseAddr + off);
                if (*hitCount >= maxMatches) return;
            }
        }
        return;
    }
    if (type == TYPE_I8 && tLen == 1) {
        int8_t tv = (int8_t)target[0];
        for (size_t off = 0; off <= limit; off += 1) {
            if ((int8_t)buf[off] == tv) {
                outAddrs[(*hitCount)++] = (jlong)(baseAddr + off);
                if (*hitCount >= maxMatches) return;
            }
        }
        return;
    }

    for (size_t off = 0; off <= limit; off += step) {
        if (memcmp(buf + off, target, tLen) == 0) {
            outAddrs[(*hitCount)++] = (jlong)(baseAddr + off);
            if (*hitCount >= maxMatches) return;
        }
    }
}

JNIEXPORT jlongArray JNICALL
Java_org_lsposed_lspatch_loader_LiveMemoryEditor_nativeScanRegions(
        JNIEnv *env,
        jclass clazz,
        jlongArray startsArr,
        jlongArray endsArr,
        jint type,
        jbyteArray targetArr,
        jint maxMatches
) {
    (void)clazz;
    if (startsArr == NULL || endsArr == NULL || targetArr == NULL || maxMatches <= 0) {
        return (*env)->NewLongArray(env, 0);
    }

    jsize regCount = (*env)->GetArrayLength(env, startsArr);
    jsize tLen = (*env)->GetArrayLength(env, targetArr);
    if (regCount <= 0 || tLen <= 0 || tLen > 256) {
        return (*env)->NewLongArray(env, 0);
    }

    jlong *starts = (*env)->GetLongArrayElements(env, startsArr, NULL);
    jlong *ends = (*env)->GetLongArrayElements(env, endsArr, NULL);
    jbyte *targetBytes = (*env)->GetByteArrayElements(env, targetArr, NULL);
    jlong *hits = (jlong *)malloc((size_t)maxMatches * sizeof(jlong));
    int hitCount = 0;
    uint64_t scannedBytes = 0;

    if (starts != NULL && ends != NULL && targetBytes != NULL && hits != NULL) {
        uint8_t chunkBuf[MAX_PIPE_CHUNK];
        uint8_t pageBuf[PAGE_SIZE_BYTES];
        size_t fastStep = g_pipe_cap;

        pthread_mutex_lock(&g_pipe_lock);
        ensure_pipe_locked();
        fastStep = g_pipe_cap;
        pthread_mutex_unlock(&g_pipe_lock);

        for (jsize r = 0; r < regCount && hitCount < maxMatches; r++) {
            uintptr_t cur = (uintptr_t)(uint64_t)starts[r];
            uintptr_t end = (uintptr_t)(uint64_t)ends[r];
            while (cur < end && hitCount < maxMatches) {
                size_t rem = end - cur;
                size_t toRead = (rem < fastStep) ? rem : fastStep;
                if (toRead < (size_t)tLen) break;

                ssize_t n = safe_read_via_pipe(cur, chunkBuf, toRead);
                if (n >= (ssize_t)tLen) {
                    scannedBytes += (uint64_t)n;
                    scan_buffer(type, chunkBuf, (size_t)n, cur,
                                (const uint8_t *)targetBytes, (size_t)tLen,
                                hits, maxMatches, &hitCount);
                    cur += (size_t)n;
                    continue;
                }

                uintptr_t chunkEnd = cur + toRead;
                for (uintptr_t p = cur; p < chunkEnd && hitCount < maxMatches; p += PAGE_SIZE_BYTES) {
                    size_t pRem = chunkEnd - p;
                    size_t pLen = (pRem < PAGE_SIZE_BYTES) ? pRem : PAGE_SIZE_BYTES;
                    if (pLen < (size_t)tLen) break;
                    ssize_t pn = safe_read_via_pipe(p, pageBuf, pLen);
                    if (pn >= (ssize_t)tLen) {
                        scannedBytes += (uint64_t)pn;
                        scan_buffer(type, pageBuf, (size_t)pn, p,
                                    (const uint8_t *)targetBytes, (size_t)tLen,
                                    hits, maxMatches, &hitCount);
                    }
                }
                cur = chunkEnd;
            }
        }
    }

    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "nativeScanRegions: regions=%d scannedBytes=%llu hits=%d",
                        (int)regCount, (unsigned long long)scannedBytes, hitCount);

    if (starts != NULL) (*env)->ReleaseLongArrayElements(env, startsArr, starts, JNI_ABORT);
    if (ends != NULL) (*env)->ReleaseLongArrayElements(env, endsArr, ends, JNI_ABORT);
    if (targetBytes != NULL) (*env)->ReleaseByteArrayElements(env, targetArr, targetBytes, JNI_ABORT);

    jlongArray result = (*env)->NewLongArray(env, hitCount);
    if (result != NULL && hitCount > 0 && hits != NULL) {
        (*env)->SetLongArrayRegion(env, result, 0, hitCount, hits);
    }
    free(hits);
    return result;
}

static int buf_matches_at(int type, const uint8_t *buf, size_t off, const uint8_t *target, size_t tLen) {
    if (type == TYPE_I32 && tLen == 4) {
        int32_t a, b;
        memcpy(&a, buf + off, 4);
        memcpy(&b, target, 4);
        return a == b;
    }
    if (type == TYPE_I64 && tLen == 8) {
        int64_t a, b;
        memcpy(&a, buf + off, 8);
        memcpy(&b, target, 8);
        return a == b;
    }
    if (type == TYPE_F32 && tLen == 4) {
        float a, b;
        memcpy(&a, buf + off, 4);
        memcpy(&b, target, 4);
        return !isnan(a) && !isnan(b) && fabsf(a - b) < 1e-3f;
    }
    if (type == TYPE_F64 && tLen == 8) {
        double a, b;
        memcpy(&a, buf + off, 8);
        memcpy(&b, target, 8);
        return !isnan(a) && !isnan(b) && fabs(a - b) < 1e-5;
    }
    if (type == TYPE_I16 && tLen == 2) {
        int16_t a, b;
        memcpy(&a, buf + off, 2);
        memcpy(&b, target, 2);
        return a == b;
    }
    if (type == TYPE_I8 && tLen == 1) {
        return buf[off] == target[0];
    }
    return memcmp(buf + off, target, tLen) == 0;
}

static void add_unique_hit(jlong *hits, int *hitCount, int maxMatches, jlong addr) {
    if (*hitCount >= maxMatches) return;
    int checkStart = (*hitCount > 32) ? (*hitCount - 32) : 0;
    for (int i = checkStart; i < *hitCount; i++) {
        if (hits[i] == addr) return;
    }
    hits[(*hitCount)++] = addr;
}

static void group_scan_buffer(
        int type,
        const uint8_t *buf,
        size_t len,
        uintptr_t baseAddr,
        uint8_t **targets,
        const size_t *tLens,
        int targetCount,
        size_t groupRange,
        jlong *outAddrs,
        int maxMatches,
        int *hitCount
) {
    if (targetCount < 2 || len < tLens[0] || *hitCount >= maxMatches) return;
    size_t step = (type == TYPE_STR || type == TYPE_I8) ? 1 : (type == TYPE_I16 ? 2 : 4);
    size_t limit = len - tLens[0];

    for (size_t off = 0; off <= limit; off += step) {
        if (!buf_matches_at(type, buf, off, targets[0], tLens[0])) continue;

        size_t winStart = (off > groupRange) ? (off - groupRange) : 0;
        size_t winEnd = off + groupRange;
        if (winEnd > len) winEnd = len;

        jlong foundLocal[16];
        foundLocal[0] = (jlong)(baseAddr + off);
        int allMatched = 1;

        for (int k = 1; k < targetCount; k++) {
            size_t kl = tLens[k];
            if (winEnd < winStart + kl) {
                allMatched = 0;
                break;
            }
            size_t kLim = winEnd - kl;
            int kFound = 0;
            for (size_t p = winStart; p <= kLim; p += step) {
                if (buf_matches_at(type, buf, p, targets[k], kl)) {
                    foundLocal[k] = (jlong)(baseAddr + p);
                    kFound = 1;
                    break;
                }
            }
            if (!kFound) {
                allMatched = 0;
                break;
            }
        }

        if (allMatched) {
            for (int k = 0; k < targetCount && *hitCount < maxMatches; k++) {
                add_unique_hit(outAddrs, hitCount, maxMatches, foundLocal[k]);
            }
            if (*hitCount >= maxMatches) return;
        }
    }
}

JNIEXPORT jlongArray JNICALL
Java_org_lsposed_lspatch_loader_LiveMemoryEditor_nativeGroupScanRegions(
        JNIEnv *env,
        jclass clazz,
        jlongArray startsArr,
        jlongArray endsArr,
        jint type,
        jobjectArray targetsArr,
        jint groupRange,
        jint maxMatches
) {
    (void)clazz;
    if (startsArr == NULL || endsArr == NULL || targetsArr == NULL || maxMatches <= 0) {
        return (*env)->NewLongArray(env, 0);
    }

    jsize regCount = (*env)->GetArrayLength(env, startsArr);
    jsize targetCount = (*env)->GetArrayLength(env, targetsArr);
    if (regCount <= 0 || targetCount < 2 || targetCount > 16) {
        return (*env)->NewLongArray(env, 0);
    }

    if (groupRange < 16) groupRange = 16;
    if (groupRange > 4096) groupRange = 4096;

    uint8_t *targets[16] = {NULL};
    size_t tLens[16] = {0};
    for (int i = 0; i < targetCount; i++) {
        jbyteArray ba = (jbyteArray)(*env)->GetObjectArrayElement(env, targetsArr, i);
        if (ba == NULL) {
            for (int j = 0; j < i; j++) free(targets[j]);
            return (*env)->NewLongArray(env, 0);
        }
        jsize blen = (*env)->GetArrayLength(env, ba);
        if (blen <= 0 || blen > 256) {
            (*env)->DeleteLocalRef(env, ba);
            for (int j = 0; j < i; j++) free(targets[j]);
            return (*env)->NewLongArray(env, 0);
        }
        targets[i] = (uint8_t *)malloc((size_t)blen);
        tLens[i] = (size_t)blen;
        (*env)->GetByteArrayRegion(env, ba, 0, blen, (jbyte *)targets[i]);
        (*env)->DeleteLocalRef(env, ba);
    }

    jlong *starts = (*env)->GetLongArrayElements(env, startsArr, NULL);
    jlong *ends = (*env)->GetLongArrayElements(env, endsArr, NULL);
    jlong *hits = (jlong *)malloc((size_t)maxMatches * sizeof(jlong));
    int hitCount = 0;
    uint64_t scannedBytes = 0;

    if (starts != NULL && ends != NULL && hits != NULL) {
        uint8_t chunkBuf[MAX_PIPE_CHUNK];
        uint8_t pageBuf[PAGE_SIZE_BYTES];
        size_t fastStep;

        pthread_mutex_lock(&g_pipe_lock);
        ensure_pipe_locked();
        fastStep = g_pipe_cap;
        pthread_mutex_unlock(&g_pipe_lock);

        for (jsize r = 0; r < regCount && hitCount < maxMatches; r++) {
            uintptr_t cur = (uintptr_t)(uint64_t)starts[r];
            uintptr_t end = (uintptr_t)(uint64_t)ends[r];
            while (cur < end && hitCount < maxMatches) {
                size_t rem = end - cur;
                size_t toRead = (rem < fastStep) ? rem : fastStep;
                if (toRead < tLens[0]) break;

                ssize_t n = safe_read_via_pipe(cur, chunkBuf, toRead);
                if (n >= (ssize_t)tLens[0]) {
                    scannedBytes += (uint64_t)n;
                    group_scan_buffer(type, chunkBuf, (size_t)n, cur,
                                      targets, tLens, targetCount, (size_t)groupRange,
                                      hits, maxMatches, &hitCount);
                    cur += (size_t)n;
                    continue;
                }

                uintptr_t chunkEnd = cur + toRead;
                for (uintptr_t p = cur; p < chunkEnd && hitCount < maxMatches; p += PAGE_SIZE_BYTES) {
                    size_t pRem = chunkEnd - p;
                    size_t pLen = (pRem < PAGE_SIZE_BYTES) ? pRem : PAGE_SIZE_BYTES;
                    if (pLen < tLens[0]) break;
                    ssize_t pn = safe_read_via_pipe(p, pageBuf, pLen);
                    if (pn >= (ssize_t)tLens[0]) {
                        scannedBytes += (uint64_t)pn;
                        group_scan_buffer(type, pageBuf, (size_t)pn, p,
                                          targets, tLens, targetCount, (size_t)groupRange,
                                          hits, maxMatches, &hitCount);
                    }
                }
                cur = chunkEnd;
            }
        }
    }

    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "nativeGroupScanRegions: regions=%d targets=%d range=%d scannedBytes=%llu hits=%d",
                        (int)regCount, (int)targetCount, (int)groupRange,
                        (unsigned long long)scannedBytes, hitCount);

    for (int i = 0; i < targetCount; i++) free(targets[i]);
    if (starts != NULL) (*env)->ReleaseLongArrayElements(env, startsArr, starts, JNI_ABORT);
    if (ends != NULL) (*env)->ReleaseLongArrayElements(env, endsArr, ends, JNI_ABORT);

    jlongArray result = (*env)->NewLongArray(env, hitCount);
    if (result != NULL && hitCount > 0 && hits != NULL) {
        (*env)->SetLongArrayRegion(env, result, 0, hitCount, hits);
    }
    free(hits);
    return result;
}

JNIEXPORT jbyteArray JNICALL
Java_org_lsposed_lspatch_loader_LiveMemoryEditor_nativeReadBlock(
        JNIEnv *env, jclass clazz, jlong addr, jint len) {
    (void)clazz;
    if (addr == 0 || len <= 0 || len > 4096) {
        return NULL;
    }
    uint8_t buf[4096];
    ssize_t n = safe_read_via_pipe((uintptr_t)addr, buf, (size_t)len);
    if (n <= 0) {
        return NULL;
    }
    jbyteArray out = (*env)->NewByteArray(env, (jsize)n);
    if (out != NULL) {
        (*env)->SetByteArrayRegion(env, out, 0, (jsize)n, (const jbyte *)buf);
    }
    return out;
}

JNIEXPORT jint JNICALL
Java_org_lsposed_lspatch_loader_LiveMemoryEditor_nativeSafeRead(
        JNIEnv *env, jclass clazz, jlong addr, jbyteArray outBuf, jint len) {
    (void)clazz;
    if (outBuf == NULL || len <= 0 || len > MAX_PIPE_CHUNK) {
        return -1;
    }

    uint8_t localBuf[MAX_PIPE_CHUNK];
    ssize_t n = safe_read_via_pipe((uintptr_t)addr, localBuf, (size_t)len);
    if (n <= 0) {
        return -1;
    }

    (*env)->SetByteArrayRegion(env, outBuf, 0, (jsize)n, (const jbyte *)localBuf);
    return (jint)n;
}

static ssize_t safe_write_via_pipe(uintptr_t addr, const uint8_t *src, size_t len) {
    if (addr == 0 || src == NULL || len == 0 || len > PAGE_SIZE_BYTES) {
        return -1;
    }

    pthread_mutex_lock(&g_pipe_lock);
    if (ensure_pipe_locked() != 0) {
        pthread_mutex_unlock(&g_pipe_lock);
        return -1;
    }
    drain_pipe_locked();

    size_t pushed = 0;
    while (pushed < len) {
        ssize_t w = write(g_pipe_fds[1], src + pushed, len - pushed);
        if (w > 0) {
            pushed += (size_t)w;
        } else if (w < 0 && errno == EINTR) {
            continue;
        } else {
            drain_pipe_locked();
            pthread_mutex_unlock(&g_pipe_lock);
            return -1;
        }
    }

    size_t total = 0;
    while (total < len) {
        ssize_t r = read(g_pipe_fds[0], (void *)(addr + total), len - total);
        if (r > 0) {
            total += (size_t)r;
        } else if (r < 0 && errno == EINTR) {
            continue;
        } else {
            // EFAULT on read-only (r--p/r-xp), guard (---p), or unmapped pages without SIGSEGV
            drain_pipe_locked();
            pthread_mutex_unlock(&g_pipe_lock);
            return -1;
        }
    }

    pthread_mutex_unlock(&g_pipe_lock);
    return (ssize_t)total;
}

JNIEXPORT jboolean JNICALL
Java_org_lsposed_lspatch_loader_LiveMemoryEditor_nativeSafeWrite(
        JNIEnv *env, jclass clazz, jlong addr, jbyteArray data, jint len) {
    (void)clazz;
    if (addr == 0 || data == NULL || len <= 0 || len > 4096) {
        return JNI_FALSE;
    }

    uint8_t writeBuf[4096];
    (*env)->GetByteArrayRegion(env, data, 0, (jsize)len, (jbyte *)writeBuf);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return JNI_FALSE;
    }

    ssize_t nw = safe_write_via_pipe((uintptr_t)addr, writeBuf, (size_t)len);
    if (nw != (ssize_t)len) {
        __android_log_print(ANDROID_LOG_WARN, TAG,
                            "nativeSafeWrite skipped unwritable/unmapped addr=0x%llx len=%d nw=%zd",
                            (unsigned long long)addr, (int)len, nw);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}
