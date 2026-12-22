#include "memory_editor.h"

#include <android/log.h>
#include <cerrno>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <sys/mman.h>
#include <sys/uio.h>
#include <unistd.h>
#include <vector>

#include "patch_loader.h"

#define MEM_LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, "LSPatch-MemEdit", __VA_ARGS__)
#define MEM_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "LSPatch-MemEdit", __VA_ARGS__)

namespace lspd {

namespace {

enum ValueType : int {
    TYPE_I32 = 0,
    TYPE_I64 = 1,
    TYPE_F32 = 2,
    TYPE_F64 = 3,
    TYPE_STR = 4,
};

enum RefineMode : int {
    MODE_EXACT = 0,
    MODE_CHANGED = 1,
    MODE_UNCHANGED = 2,
    MODE_INCREASED = 3,
    MODE_DECREASED = 4,
};

struct ScanMatch {
    uintptr_t addr;
    uint8_t prev[8];
    uint32_t strLen;
};

struct FreezeEntry {
    uintptr_t addr;
    int type;
    std::string value;
};

constexpr size_t MAX_MATCHES = 150000;
constexpr size_t CHUNK_SIZE = 512 * 1024;  // 512 KB chunks

std::mutex g_mutex;
std::vector<ScanMatch> g_matches;
int g_lastType = TYPE_I32;
std::vector<FreezeEntry> g_freezes;
int g_useVmReadv = -1;  // -1 = untested, 1 = use process_vm_readv, 0 = mincore fallback

bool SafeRead(uintptr_t addr, void* out, size_t len) {
    if (addr == 0 || len == 0) return false;
    if (g_useVmReadv != 0) {
        struct iovec local_iov { out, len };
        struct iovec remote_iov { reinterpret_cast<void*>(addr), len };
        ssize_t n = process_vm_readv(getpid(), &local_iov, 1, &remote_iov, 1, 0);
        if (n == static_cast<ssize_t>(len)) {
            g_useVmReadv = 1;
            return true;
        }
        if (g_useVmReadv == -1 && (errno == EPERM || errno == ENOSYS)) {
            g_useVmReadv = 0;
        } else {
            return false;
        }
    }

    // Fallback: check page residency via mincore before memcpy
    long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) pageSize = 4096;
    uintptr_t startPage = addr & ~(static_cast<uintptr_t>(pageSize) - 1);
    uintptr_t endPage = (addr + len - 1) & ~(static_cast<uintptr_t>(pageSize) - 1);
    size_t numPages = (endPage - startPage) / pageSize + 1;
    std::vector<unsigned char> vec(numPages, 0);
    if (mincore(reinterpret_cast<void*>(startPage), numPages * pageSize, vec.data()) != 0) {
        return false;
    }
    for (unsigned char c : vec) {
        if ((c & 1) == 0) {
            // Even if not resident in RAM, mapping exists if mincore returned 0
        }
    }
    std::memcpy(out, reinterpret_cast<const void*>(addr), len);
    return true;
}

bool SafeWrite(uintptr_t addr, const void* data, size_t len) {
    if (addr == 0 || len == 0) return false;
    if (g_useVmReadv == 1) {
        struct iovec local_iov { const_cast<void*>(data), len };
        struct iovec remote_iov { reinterpret_cast<void*>(addr), len };
        ssize_t n = process_vm_writev(getpid(), &local_iov, 1, &remote_iov, 1, 0);
        if (n == static_cast<ssize_t>(len)) return true;
        if (errno != EPERM && errno != ENOSYS) return false;
    }
    long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) pageSize = 4096;
    uintptr_t startPage = addr & ~(static_cast<uintptr_t>(pageSize) - 1);
    uintptr_t endPage = (addr + len - 1) & ~(static_cast<uintptr_t>(pageSize) - 1);
    size_t numPages = (endPage - startPage) / pageSize + 1;
    std::vector<unsigned char> vec(numPages, 0);
    if (mincore(reinterpret_cast<void*>(startPage), numPages * pageSize, vec.data()) != 0) {
        return false;
    }
    std::memcpy(reinterpret_cast<void*>(addr), data, len);
    return true;
}

struct Region {
    uintptr_t start;
    uintptr_t end;
};

std::vector<Region> GetTargetRegions(int regionFilter) {
    std::vector<Region> regions;
    FILE* fp = std::fopen("/proc/self/maps", "r");
    if (!fp) return regions;

    char line[512];
    while (std::fgets(line, sizeof(line), fp)) {
        unsigned long long start = 0, end = 0;
        char perms[8] = {0};
        unsigned long long offset = 0;
        char dev[16] = {0};
        unsigned long inode = 0;
        char path[256] = {0};

        int fields = std::sscanf(line, "%llx-%llx %7s %llx %15s %lu %255[^\n]",
                                 &start, &end, perms, &offset, dev, &inode, path);
        if (fields < 3) continue;
        if (perms[0] != 'r' || perms[1] != 'w') continue;
        if (end <= start) continue;

        // Trim leading spaces from path
        const char* p = path;
        while (*p == ' ' || *p == '\t') ++p;

        if (std::strncmp(p, "/dev/", 5) == 0 ||
            std::strstr(p, "[vvar]") ||
            std::strstr(p, "[vdso]") ||
            std::strstr(p, "[vectors]") ||
            std::strstr(p, "dmabuf") ||
            std::strstr(p, "kgsl")) {
            continue;
        }

        if (regionFilter == 0) {
            // Anonymous / Heap / BSS only
            bool isAnon = (*p == '\0') ||
                          (std::strncmp(p, "[anon:", 6) == 0) ||
                          (std::strcmp(p, "[heap]") == 0) ||
                          (std::strncmp(p, "[anon_bss", 9) == 0);
            if (!isAnon) continue;
        }

        regions.push_back({static_cast<uintptr_t>(start), static_cast<uintptr_t>(end)});
    }
    std::fclose(fp);
    return regions;
}

bool ParseTargetBytes(int type, const std::string& valStr, std::vector<uint8_t>& outBytes) {
    char* endPtr = nullptr;
    errno = 0;
    switch (type) {
        case TYPE_I32: {
            long long v = std::strtoll(valStr.c_str(), &endPtr, 10);
            if (endPtr == valStr.c_str() || errno == ERANGE) return false;
            int32_t i = static_cast<int32_t>(v);
            outBytes.resize(4);
            std::memcpy(outBytes.data(), &i, 4);
            return true;
        }
        case TYPE_I64: {
            long long v = std::strtoll(valStr.c_str(), &endPtr, 10);
            if (endPtr == valStr.c_str() || errno == ERANGE) return false;
            int64_t i = static_cast<int64_t>(v);
            outBytes.resize(8);
            std::memcpy(outBytes.data(), &i, 8);
            return true;
        }
        case TYPE_F32: {
            float v = std::strtof(valStr.c_str(), &endPtr);
            if (endPtr == valStr.c_str() || errno == ERANGE) return false;
            outBytes.resize(4);
            std::memcpy(outBytes.data(), &v, 4);
            return true;
        }
        case TYPE_F64: {
            double v = std::strtod(valStr.c_str(), &endPtr);
            if (endPtr == valStr.c_str() || errno == ERANGE) return false;
            outBytes.resize(8);
            std::memcpy(outBytes.data(), &v, 8);
            return true;
        }
        case TYPE_STR: {
            if (valStr.empty()) return false;
            outBytes.assign(valStr.begin(), valStr.end());
            return true;
        }
        default:
            return false;
    }
}

std::string FormatValue(const uint8_t* buf, int type, uint32_t strLen) {
    char tmp[128];
    switch (type) {
        case TYPE_I32: {
            int32_t v;
            std::memcpy(&v, buf, 4);
            std::snprintf(tmp, sizeof(tmp), "%d", v);
            return tmp;
        }
        case TYPE_I64: {
            int64_t v;
            std::memcpy(&v, buf, 8);
            std::snprintf(tmp, sizeof(tmp), "%lld", static_cast<long long>(v));
            return tmp;
        }
        case TYPE_F32: {
            float v;
            std::memcpy(&v, buf, 4);
            std::snprintf(tmp, sizeof(tmp), "%.4g", v);
            return tmp;
        }
        case TYPE_F64: {
            double v;
            std::memcpy(&v, buf, 8);
            std::snprintf(tmp, sizeof(tmp), "%.6g", v);
            return tmp;
        }
        case TYPE_STR: {
            size_t n = strLen > 48 ? 48 : strLen;
            std::string s(reinterpret_cast<const char*>(buf), n);
            for (char& c : s) {
                if (static_cast<unsigned char>(c) < 0x20) c = '.';
            }
            return s;
        }
        default:
            return "?";
    }
}

size_t TypeSize(int type, uint32_t strLen) {
    switch (type) {
        case TYPE_I32:
        case TYPE_F32:
            return 4;
        case TYPE_I64:
        case TYPE_F64:
            return 8;
        case TYPE_STR:
            return strLen;
        default:
            return 4;
    }
}

bool ValuesEqual(int type, const uint8_t* a, const uint8_t* b, uint32_t strLen) {
    if (type == TYPE_F32) {
        float fa, fb;
        std::memcpy(&fa, a, 4);
        std::memcpy(&fb, b, 4);
        if (std::isnan(fa) || std::isnan(fb)) return false;
        return std::fabs(fa - fb) < 1e-3f;
    }
    if (type == TYPE_F64) {
        double da, db;
        std::memcpy(&da, a, 8);
        std::memcpy(&db, b, 8);
        if (std::isnan(da) || std::isnan(db)) return false;
        return std::fabs(da - db) < 1e-5;
    }
    return std::memcmp(a, b, TypeSize(type, strLen)) == 0;
}

int CompareValues(int type, const uint8_t* cur, const uint8_t* prev) {
    switch (type) {
        case TYPE_I32: {
            int32_t a, b;
            std::memcpy(&a, cur, 4);
            std::memcpy(&b, prev, 4);
            return (a > b) ? 1 : (a < b ? -1 : 0);
        }
        case TYPE_I64: {
            int64_t a, b;
            std::memcpy(&a, cur, 8);
            std::memcpy(&b, prev, 8);
            return (a > b) ? 1 : (a < b ? -1 : 0);
        }
        case TYPE_F32: {
            float a, b;
            std::memcpy(&a, cur, 4);
            std::memcpy(&b, prev, 4);
            if (std::isnan(a) || std::isnan(b)) return 0;
            if (std::fabs(a - b) < 1e-3f) return 0;
            return (a > b) ? 1 : -1;
        }
        case TYPE_F64: {
            double a, b;
            std::memcpy(&a, cur, 8);
            std::memcpy(&b, prev, 8);
            if (std::isnan(a) || std::isnan(b)) return 0;
            if (std::fabs(a - b) < 1e-5) return 0;
            return (a > b) ? 1 : -1;
        }
        default:
            return 0;
    }
}

std::string JStringToStd(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

jint NativeNewScan(JNIEnv* env, jclass, jint type, jstring valueStr, jint regionFilter) {
    std::string val = JStringToStd(env, valueStr);
    std::vector<uint8_t> target;
    if (!ParseTargetBytes(type, val, target)) return -1;

    std::vector<Region> regions = GetTargetRegions(regionFilter);
    std::vector<uint8_t> chunk(CHUNK_SIZE);
    std::vector<ScanMatch> results;
    results.reserve(1024);

    size_t tSize = target.size();
    size_t step = (type == TYPE_STR) ? 1 : 4;

    for (const auto& reg : regions) {
        if (results.size() >= MAX_MATCHES) break;
        uintptr_t cur = reg.start;
        while (cur < reg.end && results.size() < MAX_MATCHES) {
            size_t toRead = std::min(CHUNK_SIZE, static_cast<size_t>(reg.end - cur));
            if (toRead < tSize) break;
            if (SafeRead(cur, chunk.data(), toRead)) {
                size_t limit = toRead - tSize;
                for (size_t off = 0; off <= limit; off += step) {
                    if (ValuesEqual(type, chunk.data() + off, target.data(), static_cast<uint32_t>(tSize))) {
                        ScanMatch m{};
                        m.addr = cur + off;
                        m.strLen = static_cast<uint32_t>(tSize);
                        std::memcpy(m.prev, chunk.data() + off, std::min<size_t>(tSize, 8));
                        results.push_back(m);
                        if (results.size() >= MAX_MATCHES) break;
                    }
                }
            }
            cur += toRead;
        }
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    g_lastType = type;
    g_matches.swap(results);
    return static_cast<jint>(g_matches.size());
}

jint NativeRefineScan(JNIEnv* env, jclass, jint type, jint mode, jstring valueStr) {
    std::string val = JStringToStd(env, valueStr);
    std::vector<uint8_t> target;
    if (mode == MODE_EXACT) {
        if (!ParseTargetBytes(type, val, target)) return -1;
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    g_lastType = type;
    std::vector<ScanMatch> next;
    next.reserve(g_matches.size() / 4 + 16);

    uint8_t buf[64];
    for (auto& m : g_matches) {
        size_t sz = TypeSize(type, m.strLen);
        if (sz > sizeof(buf)) sz = sizeof(buf);
        if (!SafeRead(m.addr, buf, sz)) continue;

        bool keep = false;
        if (mode == MODE_EXACT) {
            if (sz == target.size()) {
                keep = ValuesEqual(type, buf, target.data(), static_cast<uint32_t>(sz));
            }
        } else if (type != TYPE_STR) {
            int cmp = CompareValues(type, buf, m.prev);
            switch (mode) {
                case MODE_CHANGED: keep = (cmp != 0); break;
                case MODE_UNCHANGED: keep = (cmp == 0); break;
                case MODE_INCREASED: keep = (cmp > 0); break;
                case MODE_DECREASED: keep = (cmp < 0); break;
                default: break;
            }
        }

        if (keep) {
            std::memcpy(m.prev, buf, std::min<size_t>(sz, 8));
            next.push_back(m);
        }
    }
    g_matches.swap(next);
    return static_cast<jint>(g_matches.size());
}

jobjectArray NativeGetResults(JNIEnv* env, jclass, jint offset, jint limit) {
    std::lock_guard<std::mutex> lock(g_mutex);
    jclass strClass = env->FindClass("java/lang/String");
    if (offset < 0 || static_cast<size_t>(offset) >= g_matches.size() || limit <= 0) {
        return env->NewObjectArray(0, strClass, nullptr);
    }
    size_t count = std::min(static_cast<size_t>(limit), g_matches.size() - static_cast<size_t>(offset));
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(count), strClass, nullptr);

    uint8_t buf[64];
    for (size_t i = 0; i < count; ++i) {
        const auto& m = g_matches[static_cast<size_t>(offset) + i];
        size_t sz = TypeSize(g_lastType, m.strLen);
        if (sz > sizeof(buf)) sz = sizeof(buf);
        std::string valStr = SafeRead(m.addr, buf, sz)
                ? FormatValue(buf, g_lastType, static_cast<uint32_t>(sz))
                : "<unreadable>";

        bool isFrozen = false;
        for (const auto& f : g_freezes) {
            if (f.addr == m.addr) {
                isFrozen = true;
                break;
            }
        }
        char row[192];
        std::snprintf(row, sizeof(row), "0x%llx|%s|%d",
                      static_cast<unsigned long long>(m.addr),
                      valStr.c_str(),
                      isFrozen ? 1 : 0);
        jstring js = env->NewStringUTF(row);
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), js);
        env->DeleteLocalRef(js);
    }
    return arr;
}

jboolean NativeWriteValue(JNIEnv* env, jclass, jlong addr, jint type, jstring valueStr) {
    std::string val = JStringToStd(env, valueStr);
    std::vector<uint8_t> bytes;
    if (!ParseTargetBytes(type, val, bytes)) return JNI_FALSE;
    return SafeWrite(static_cast<uintptr_t>(addr), bytes.data(), bytes.size()) ? JNI_TRUE : JNI_FALSE;
}

void NativeSetFreeze(JNIEnv* env, jclass, jlong addr, jint type, jstring valueStr, jboolean frozen) {
    uintptr_t targetAddr = static_cast<uintptr_t>(addr);
    std::string val = JStringToStd(env, valueStr);
    std::lock_guard<std::mutex> lock(g_mutex);
    for (auto it = g_freezes.begin(); it != g_freezes.end(); ++it) {
        if (it->addr == targetAddr) {
            if (!frozen) {
                g_freezes.erase(it);
            } else {
                it->type = type;
                it->value = val;
            }
            return;
        }
    }
    if (frozen) {
        g_freezes.push_back({targetAddr, type, val});
    }
}

void NativeTickFreeze(JNIEnv*, jclass) {
    std::vector<FreezeEntry> snapshot;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_freezes.empty()) return;
        snapshot = g_freezes;
    }
    for (const auto& f : snapshot) {
        std::vector<uint8_t> bytes;
        if (ParseTargetBytes(f.type, f.value, bytes)) {
            SafeWrite(f.addr, bytes.data(), bytes.size());
        }
    }
}

void NativeClearScan(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(g_mutex);
    std::vector<ScanMatch>().swap(g_matches);
}

void NativeClearFreezes(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_freezes.clear();
}

static JNINativeMethod gMemoryMethods[] = {
    {"nativeNewScan", "(ILjava/lang/String;I)I", reinterpret_cast<void*>(NativeNewScan)},
    {"nativeRefineScan", "(IILjava/lang/String;)I", reinterpret_cast<void*>(NativeRefineScan)},
    {"nativeGetResults", "(II)[Ljava/lang/String;", reinterpret_cast<void*>(NativeGetResults)},
    {"nativeWriteValue", "(JILjava/lang/String;)Z", reinterpret_cast<void*>(NativeWriteValue)},
    {"nativeSetFreeze", "(JILjava/lang/String;Z)V", reinterpret_cast<void*>(NativeSetFreeze)},
    {"nativeTickFreeze", "()V", reinterpret_cast<void*>(NativeTickFreeze)},
    {"nativeClearScan", "()V", reinterpret_cast<void*>(NativeClearScan)},
    {"nativeClearFreezes", "()V", reinterpret_cast<void*>(NativeClearFreezes)},
};

}  // namespace

void RegisterMemoryEditor(JNIEnv* env) {
    auto clazz = PatchLoader::Context::GetInstance()->FindClassFromCurrentLoader(
        env, "org.lsposed.lspatch.loader.LiveMemoryEditor");
    if (!clazz) {
        MEM_LOGE("Failed to find LiveMemoryEditor class");
        return;
    }
    if (env->RegisterNatives(clazz.get(), gMemoryMethods,
                             sizeof(gMemoryMethods) / sizeof(gMemoryMethods[0])) != 0) {
        MEM_LOGE("Failed to register LiveMemoryEditor natives");
    } else {
        MEM_LOGD("Registered LiveMemoryEditor natives");
    }
}

}  // namespace lspd
