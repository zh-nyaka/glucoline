/*
 * FreeStyle Libre 2: bridge between the app (Kotlin) and Abbott's
 * libDataProcessing.so extracted from the installed LibreLink APK.
 *
 * Algorithmic port of Juggluco (GPL-3.0) libre2.cpp (linklib, doabbottinit,
 * callAbbottAlg, processBlue, patchtimevalues) — rev primary 2026-11; see
 * docs/PROTOCOL_RESEARCH.md, "Provenance log".
 *
 * Resolution follows Juggluco's two proven paths:
 *  1. older libraries export their JNI symbols directly
 *     (Java_com_abbottdiabetescare_flashglucose_sensorabstractionservice_
 *      dataprocessing_DataProcessingNative_<name>) — resolved with dlsym;
 *  2. modern libraries register them from JNI_OnLoad — the substitute env's
 *     RegisterNatives intercepts the registration and captures the pointers.
 *
 * The binary is NEVER distributed with the app: the Kotlin side extracts it
 * on-device from the user's own LibreLink installation (Abbott proprietary
 * code, personal use; see KNOWN_LIMITATIONS.md).
 */

#include "abbott_jni_substitute.h"

#include <android/log.h>
#include <dlfcn.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>

#include <cmath>
#include <cstdio>
#include <cstring>
#include <mutex>

#define LOG_TAG "AbbottBridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

#define JNI_EXPORT_NAME(name) \
    Java_org_universalcgm_drivers_libre2abbott_AbbottBridge_##name

namespace universalcgm::abbott {

// Sensor time base: 2010-01-01T00:00:00Z (Juggluco libre2.hpp basesecs).
static constexpr int64_t BASE_SECS = 1262304000L;
// Magic int passed to every Abbott call (Juggluco libre2.cpp parsertype).
static constexpr jint PARSER_TYPE = 1095774808;
// Auth token blob (Juggluco libre2.cpp tokenar).
static constexpr unsigned char TOKEN[] = {
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x27, 0x2B, 0xCD, 0x3B,
    0xF3, 0xCC, 0xA0, 0xB8, 0x56, 0xCE, 0x96, 0x1F, 0xDB, 0xA5, 0x6B, 0xB6,
    0x17, 0xB2, 0x1B, 0xD6, 0x57, 0x0D, 0xF3, 0x5F, 0x00, 0x6D, 0x4C, 0xD4,
    0x62, 0x66, 0x26, 0x54, 0x1F, 0xF9, 0x5C, 0x87, 0xAE, 0x63, 0xD9, 0x7F,
    0x53, 0x6E, 0xB6, 0x80, 0xE7, 0x71, 0x2E, 0x59, 0xCF, 0xE4, 0x50, 0xC0,
    0xC8, 0x53, 0x1A, 0x33, 0x61, 0xE2, 0xDB, 0x32, 0xF2, 0x2A, 0xC1, 0xB6};

static constexpr const char *SYMBOL_PREFIX =
    "Java_com_abbottdiabetescare_flashglucose_sensorabstractionservice_"
    "dataprocessing_DataProcessingNative_";

static void *g_lib = nullptr;
static data_t *g_token = nullptr;
static std::mutex g_mutex;

// --- Abbott call shapes (Juggluco libre2.cpp call sites) --------------------

using initialize_t = void (*)(JNIEnv *, jobject, jobject);
using initializeNative_t = void (*)(JNIEnv *, jobject, jobject, jobject);
using dpSetMaxAlgorithmVersion_t = void (*)(JNIEnv *, jobject, jint, jbyteArray);
using P1_t = jint (*)(JNIEnv *, jobject, jint, jint, jobject, jobject, jbyteArray);
using getProductFamily_t = jint (*)(JNIEnv *, jobject, jint, jbyteArray, jbyteArray);
using getPatchTimeValues_t = jboolean (*)(JNIEnv *, jobject, jint, jbyteArray, jobject, jobject, jbyteArray);

// processStream, pre-P1 (old) signature: no info argument, no token.
using processStreamOld_t = jint (*)(JNIEnv *, jobject, jint, jobject, jobject, jobject, jobject,
                                    jbyteArray, jbyte, jbyteArray, jint, jint, jint, jint,
                                    jbyteArray, jbyteArray, jbyteArray, jobject, jobject,
                                    jobject, jobject, jobject, jobject, jobject, jobject);
// processStream 2_7: + info after ident, + token at the end.
using processStream2_7_t = jint (*)(JNIEnv *, jobject, jint, jobject, jobject, jobject, jobject,
                                    jbyteArray, jbyteArray, jbyte, jbyteArray, jint, jint, jint, jint,
                                    jbyteArray, jbyteArray, jbyteArray, jobject, jobject,
                                    jobject, jobject, jobject, jobject, jobject, jobject, jbyteArray);
// processStream 2_10: + isstreaming after wear.
using processStream2_10_t = jint (*)(JNIEnv *, jobject, jint, jobject, jobject, jobject, jobject,
                                     jbyteArray, jbyteArray, jbyte, jbyteArray, jint, jint, jint, jint, jboolean,
                                     jbyteArray, jbyteArray, jbyteArray, jobject, jobject,
                                     jobject, jobject, jobject, jobject, jobject, jobject, jbyteArray);
// processScan 2_7: ... uid, info, fram, start, last, warmup, wear, timeoffset,
// COMP, ATTE, MESS, starttime, endtime, confinsert, removed, compo, attenu,
// messstate, outalgres, patchEvents, person, token.
using processScan2_7_t = jint (*)(JNIEnv *, jobject, jint,
                                  jobject, jobject, jobject, jobject,
                                  jbyteArray, jbyteArray, jbyteArray,
                                  jint, jint, jint, jint, jint,
                                  jbyteArray, jbyteArray, jbyteArray,
                                  jobject, jobject, jobject, jobject, jobject,
                                  jobject, jobject, jobject, jobject, jobject,
                                  jbyteArray);
// processScan 2_10: + vitc after the configurations, + isstreaming after wear.
using processScan2_10_t = jint (*)(JNIEnv *, jobject, jint,
                                   jobject, jobject, jobject, jobject, jboolean,
                                   jbyteArray, jbyteArray, jbyteArray,
                                   jint, jint, jint, jint, jboolean, jint,
                                   jbyteArray, jbyteArray, jbyteArray,
                                   jobject, jobject, jobject, jobject, jobject,
                                   jobject, jobject, jobject, jobject, jobject,
                                   jbyteArray);

static data_t *to_data(JNIEnv *env, jbyteArray arr) {
    if (arr == nullptr) return nullptr;
    const jsize len = env->GetArrayLength(arr);
    auto *dat = data_t::alloc(len);
    if (dat == nullptr) return nullptr;
    env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte *>(dat->data()));
    return dat;
}

/** 1000 × (local − UTC) in seconds, as Juggluco's gettimezoneoffset. */
static jint timezone_offset_millis(const time_t t) {
    struct tm tm_buf{};
    if (localtime_r(&t, &tm_buf) == nullptr) return 0;
    return static_cast<jint>(1000LL * (timegm(&tm_buf) - t));
}

// --- opaque state blob: [u32 magic][u32 version][u32 len][bytes] × 3 --------

static constexpr uint32_t STATE_MAGIC = 0x41425354u; // "ABST"
static constexpr uint32_t STATE_VERSION = 1;

static void put_u32(std::vector<uint8_t> &out, uint32_t v) {
    out.push_back(static_cast<uint8_t>(v));
    out.push_back(static_cast<uint8_t>(v >> 8));
    out.push_back(static_cast<uint8_t>(v >> 16));
    out.push_back(static_cast<uint8_t>(v >> 24));
}

static uint32_t get_u32(const uint8_t *p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

struct StateBlobs {
    data_t *comp = nullptr;
    data_t *atte = nullptr;
    data_t *mess = nullptr;
    data_t *owned[3] = {nullptr, nullptr, nullptr};

    ~StateBlobs() {
        for (auto *p : owned) data_t::release(p);
    }

    bool parse(JNIEnv *env, jbyteArray blob) {
        if (blob == nullptr) return true;
        const jsize len = env->GetArrayLength(blob);
        if (len < 16) return false;
        auto bytes = std::vector<uint8_t>(static_cast<size_t>(len));
        env->GetByteArrayRegion(blob, 0, len, reinterpret_cast<jbyte *>(bytes.data()));
        if (get_u32(bytes.data()) != STATE_MAGIC) return false;
        if (get_u32(bytes.data() + 4) != STATE_VERSION) return false;
        size_t off = 8;
        data_t **slots[3] = {&comp, &atte, &mess};
        for (auto *slot : slots) {
            if (off + 4 > bytes.size()) return false;
            const uint32_t n = get_u32(bytes.data() + off);
            off += 4;
            if (n == 0) {
                *slot = nullptr;
                continue;
            }
            if (off + n > bytes.size()) return false;
            data_t *dat = data_t::alloc(static_cast<int32_t>(n));
            if (dat == nullptr) return false;
            memcpy(dat->data(), bytes.data() + off, n);
            off += n;
            *slot = dat;
        }
        owned[0] = comp;
        owned[1] = atte;
        owned[2] = mess;
        return true;
    }
};

static jbyteArray serialize_state(JNIEnv *env, const data_t *comp, const data_t *atte,
                                   const data_t *mess) {
    std::vector<uint8_t> out;
    put_u32(out, STATE_MAGIC);
    put_u32(out, STATE_VERSION);
    const data_t *blobs[3] = {comp, atte, mess};
    for (const data_t *b : blobs) {
        const uint32_t n = b ? static_cast<uint32_t>(b->length()) : 0u;
        put_u32(out, n);
        if (n) out.insert(out.end(), b->data(), b->data() + n);
    }
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(out.size()));
    if (arr == nullptr) return nullptr;
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(out.size()),
                            reinterpret_cast<const jbyte *>(out.data()));
    return arr;
}

// --- result mapping ----------------------------------------------------------

static const char *RESULT_CLASS = "org/universalcgm/drivers/libre2abbott/AbbottBridgeResult";
// (IIIDIIZ[I[I[I[B)V
static const char *RESULT_CTOR = "(IIIDIIZ[I[I[I[B)V";

static jobject build_result(JNIEnv *env, AlgorithmResults *alg, jbyteArray state) {
    const GlucoseNow &gl = alg->currentglucose();
    const jniHistory &hist = alg->history();
    const size_t n = hist.size();

    auto minutes = std::vector<jint>(n);
    auto values = std::vector<jint>(n);
    auto quality = std::vector<jint>(n);
    for (size_t i = 0; i < n; i++) {
        minutes[i] = hist[i]->getId();
        values[i] = hist[i]->getValue();
        quality[i] = hist[i]->getQuality();
    }

    jclass cls = env->FindClass(RESULT_CLASS);
    if (cls == nullptr) {
        LOGE("FindClass(%s) failed", RESULT_CLASS);
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(cls, "<init>", RESULT_CTOR);
    if (ctor == nullptr) {
        LOGE("GetMethodID(%s) failed", RESULT_CTOR);
        return nullptr;
    }
    jintArray jmin = env->NewIntArray(static_cast<jsize>(n));
    jintArray jval = env->NewIntArray(static_cast<jsize>(n));
    jintArray jqual = env->NewIntArray(static_cast<jsize>(n));
    if (n) {
        env->SetIntArrayRegion(jmin, 0, static_cast<jsize>(n), minutes.data());
        env->SetIntArrayRegion(jval, 0, static_cast<jsize>(n), values.data());
        env->SetIntArrayRegion(jqual, 0, static_cast<jsize>(n), quality.data());
    }
    return env->NewObject(cls, ctor,
                          static_cast<jint>(gl.getValue()),
                          static_cast<jint>(gl.getQuality()),
                          static_cast<jint>(gl.getId()),
                          static_cast<jint>(gl.trendArrow),
                          static_cast<jdouble>(gl.rateOfChange),
                          static_cast<jint>(alg->alarm),
                          static_cast<jint>(alg->esaMinutesToWait),
                          static_cast<jboolean>(alg->lsaDetected),
                          jmin, jval, jqual, state);
}

// --- library lifecycle -------------------------------------------------------

static void *lsym(void *handle, const char *name) {
    return dlsym(handle, name);
}

/** dlsym the "Java_..._DataProcessingNative_<name>" symbols into `abbott`. */
static bool resolve_static_symbols(void *handle) {
    struct Entry {
        const char *symbol;
        void **target;
        bool required;
    };
    const Entry entries[] = {
        {"initialize", &abbott.initialize, true},
        {"initializeNative", &abbott.initializeNative, false},
        {"getTotalMemorySize", &abbott.getTotalMemorySize, true},
        {"processScan", &abbott.processScan, true},
        {"getEnableStreamingPayload", &abbott.getEnableStreamingPayload, true},
        {"getProductFamily", &abbott.getProductFamily, true},
        {"getPatchTimeValues", &abbott.getPatchTimeValues, true},
        {"getActivationCommand", &abbott.getActivationCommand, false},
        {"getActivationPayload", &abbott.getActivationPayload, false},
        {"getStreamingUnlockPayload", &abbott.getStreamingUnlockPayload, false},
        {"getNextRegionToRead", &abbott.getNextRegionToRead, false},
        {"processStream", &abbott.processStream, true},
        {"dpSetMaxAlgorithmVersion", &abbott.dpSetMaxAlgorithmVersion, false},
        {"activationComplete", &abbott.activationComplete, false},
        {"P1", &abbott.P1, false},
        {"P2", &abbott.P2, false},
    };
    bool ok = true;
    for (const Entry &e : entries) {
        std::string full = std::string(SYMBOL_PREFIX) + e.symbol;
        *e.target = lsym(handle, full.c_str());
        if (*e.target == nullptr && e.required) {
            LOGI("static symbol missing: %s", e.symbol);
            ok = false;
        }
    }
    return ok;
}

static void call_initialize() {
    JNIEnv *env = substitute_jnienv();
    jobject thiz = nullptr;
    // 2026-12-07 live debugging: which init call crashes (owner device, HONOR MTN-NX1).
    LOGI("call_initialize: initializeNative=%p initialize=%p dpSetMaxAlgorithmVersion=%p P1=%p",
         abbott.initializeNative, abbott.initialize, abbott.dpSetMaxAlgorithmVersion, abbott.P1);
    if (abbott.initializeNative != nullptr) {
        LOGI("call_initialize → initializeNative");
        // Juggluco passes a NULL token here (libre2.cpp doabbottinit); the byte[]
        // argument is not the auth token.
        reinterpret_cast<initializeNative_t>(abbott.initializeNative)(env, thiz, thiz, nullptr);
        LOGI("call_initialize ← initializeNative");
    } else if (abbott.initialize != nullptr) {
        LOGI("call_initialize → initialize");
        reinterpret_cast<initialize_t>(abbott.initialize)(env, thiz, thiz);
        LOGI("call_initialize ← initialize");
    }
    if (abbott.dpSetMaxAlgorithmVersion != nullptr) {
        LOGI("call_initialize → dpSetMaxAlgorithmVersion");
        reinterpret_cast<dpSetMaxAlgorithmVersion_t>(abbott.dpSetMaxAlgorithmVersion)(
            env, thiz, 3, reinterpret_cast<jbyteArray>(g_token));
        LOGI("call_initialize ← dpSetMaxAlgorithmVersion");
    }
    if (abbott.P1 != nullptr) {
        LOGI("call_initialize → P1");
        reinterpret_cast<P1_t>(abbott.P1)(env, thiz, 0, 0, nullptr, nullptr,
                                          reinterpret_cast<jbyteArray>(g_token));
        LOGI("call_initialize ← P1");
    }
}

} // namespace universalcgm::abbott

using namespace universalcgm::abbott;

extern "C" {

/*
 * Loads libDataProcessing.so. Returns 0 on success, otherwise an error code:
 *  1 dlopen failed, 2 symbols could not be resolved, 3 init failed,
 *  4 already open, 5 out of memory.
 */
JNIEXPORT jint JNICALL JNI_EXPORT_NAME(openLibrary)(JNIEnv *env, jobject, jstring path) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_lib != nullptr) return 4;

    const char *cpath = env->GetStringUTFChars(path, nullptr);
    if (cpath == nullptr) return 1;
    std::string libpath(cpath);
    env->ReleaseStringUTFChars(path, cpath);

    // Juggluco's environment recipe (linklib, owner report 2026-12-07): the gen2
    // library's anti-tamper init looks for a "libus.so" through PATH — without it
    // the init sabotages itself (a deterministic jump into a mid-instruction
    // address, SIGBUS BUS_ADRALN, observed twice on the owner's device). Give it
    // the extracted library itself under that name, in a dedicated directory.
    {
        const size_t slash = libpath.find_last_of('/');
        const std::string base = (slash == std::string::npos) ? std::string(".") : libpath.substr(0, slash);
        const std::string dir = base + "/xbin";
        mkdir(dir.c_str(), 0700);
        const std::string us = dir + "/libus.so";
        unlink(us.c_str());
        if (symlink(libpath.c_str(), us.c_str()) != 0) {
            FILE *in = fopen(libpath.c_str(), "rb");
            FILE *out = fopen(us.c_str(), "wb");
            if (in && out) {
                char buf[65536];
                size_t n;
                while ((n = fread(buf, 1, sizeof(buf), in)) > 0) fwrite(buf, 1, n, out);
            }
            if (in) fclose(in);
            if (out) fclose(out);
        }
        setenv("PATH", dir.c_str(), 1);
        LOGI("PATH set to %s (libus.so ready)", dir.c_str());
    }

    g_lib = dlopen(libpath.c_str(), RTLD_LAZY);
    if (g_lib == nullptr) {
        LOGE("dlopen(%s): %s", libpath.c_str(), dlerror());
        return 1;
    }

    if (g_token == nullptr) {
        g_token = data_t::alloc(static_cast<int32_t>(sizeof(TOKEN)));
        if (g_token == nullptr) return 5;
        memcpy(g_token->data(), TOKEN, sizeof(TOKEN));
    }

    abbott = AbbottFunctions{};
    if (!resolve_static_symbols(g_lib)) {
        // Modern path: run the library's JNI_OnLoad against the substitute
        // JavaVM; it registers its natives, which subRegisterNatives captures.
        auto onLoad = reinterpret_cast<jint (*)(JavaVM *, void *)>(dlsym(g_lib, "JNI_OnLoad"));
        if (onLoad == nullptr) {
            LOGE("neither static symbols nor JNI_OnLoad in %s", libpath.c_str());
            dlclose(g_lib);
            g_lib = nullptr;
            return 2;
        }
        LOGI("calling library JNI_OnLoad for method registration");
        // 2026-12-07: the env must be ready BEFORE JNI_OnLoad runs — it calls
        // GetEnv before call_initialize() ever ran (see libre2getenv's comment).
        substitute_jnienv();
        jint version = onLoad(substitute_java_vm(), nullptr);
        LOGI("JNI_OnLoad returned %d", int(version));
        if (abbott.processStream == nullptr || abbott.processScan == nullptr) {
            LOGE("JNI_OnLoad did not register processScan/processStream");
            dlclose(g_lib);
            g_lib = nullptr;
            return 2;
        }
    } else {
        // Old libraries: no P1 means the processStream signature predates the
        // info/token arguments (Juggluco's oldprocessStream).
        abbott.processStreamIsOld = (abbott.P1 == nullptr);
    }

    call_initialize();
    if (abbott.processStream == nullptr || abbott.processScan == nullptr) {
        LOGE("init left processScan/processStream unresolved");
        dlclose(g_lib);
        g_lib = nullptr;
        return 3;
    }
    LOGI("libDataProcessing loaded: scan=%s stream=%s oldStream=%d",
         abbott.processScanHasStreaming ? "2_10" : "2_7",
         abbott.processStreamHasStreaming ? "2_10" : "2_7",
         int(abbott.processStreamIsOld));
    return 0;
}

JNIEXPORT void JNICALL JNI_EXPORT_NAME(closeLibrary)(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_lib != nullptr) {
        dlclose(g_lib);
        g_lib = nullptr;
    }
    abbott = AbbottFunctions{};
}

JNIEXPORT jboolean JNICALL JNI_EXPORT_NAME(isOpen)(JNIEnv *, jobject) {
    return g_lib != nullptr;
}

JNIEXPORT jint JNICALL JNI_EXPORT_NAME(productFamily)(JNIEnv *env, jobject, jbyteArray patchInfo) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_lib == nullptr || abbott.getProductFamily == nullptr) return -1;
    data_t *info = to_data(env, patchInfo);
    if (info == nullptr) return -1;
    JNIEnv *sub = substitute_jnienv();
    jint fam = reinterpret_cast<getProductFamily_t>(abbott.getProductFamily)(
        sub, nullptr, PARSER_TYPE, reinterpret_cast<jbyteArray>(info),
        reinterpret_cast<jbyteArray>(g_token));
    data_t::release(info);
    return fam;
}

/** Returns [warmupMinutes, wearMinutes] or null when the library refuses. */
JNIEXPORT jintArray JNICALL JNI_EXPORT_NAME(patchTimeValues)(JNIEnv *env, jobject,
                                                             jbyteArray patchInfo) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_lib == nullptr || abbott.getPatchTimeValues == nullptr) return nullptr;
    data_t *info = to_data(env, patchInfo);
    if (info == nullptr) return nullptr;
    outobj warmup, wear;
    JNIEnv *sub = substitute_jnienv();
    jboolean ok = reinterpret_cast<getPatchTimeValues_t>(abbott.getPatchTimeValues)(
        sub, nullptr, PARSER_TYPE, reinterpret_cast<jbyteArray>(info), warmup, wear,
        reinterpret_cast<jbyteArray>(g_token));
    data_t::release(info);
    if (!ok) return nullptr;
    jint out[2] = {static_cast<jint>(warmup.toint() & 0xFFFF),
                   static_cast<jint>(wear.toint() & 0xFFFF)};
    jintArray arr = env->NewIntArray(2);
    env->SetIntArrayRegion(arr, 0, 2, out);
    return arr;
}

/*
 * One decrypted BLE stream packet. `state` is the opaque blob returned by the
 * previous call (null on the first call). Returns an AbbottBridgeResult or
 * null when the library rejected the packet.
 */
JNIEXPORT jobject JNICALL JNI_EXPORT_NAME(processStream)(JNIEnv *env, jobject,
                                                          jbyteArray uid, jbyteArray patchInfo,
                                                          jbyteArray packet,
                                                          jlong sensorStartEpochSec,
                                                          jlong nowEpochSec,
                                                          jint warmupMinutes, jint wearMinutes,
                                                          jbyteArray state) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_lib == nullptr || abbott.processStream == nullptr) return nullptr;

    data_t *ident = to_data(env, uid);
    data_t *info = to_data(env, patchInfo);
    data_t *bluedata = to_data(env, packet);
    if (ident == nullptr || bluedata == nullptr) return nullptr;

    StateBlobs blobs;
    if (!blobs.parse(env, state)) {
        data_t::release(ident);
        if (info) data_t::release(info);
        data_t::release(bluedata);
        LOGE("processStream: unparsable state blob");
        return nullptr;
    }

    algobj alarm{&AlarmConfigurationClass}, nonAction{&NonActionableConfigurationClass};
    algobj range{&GlucoseValueRangeClass}, attenconf{&AttenuationConfigurationClass};
    outobj outstarttime, endtime, confinsert, removed, compo, attenu, messstate, outalgres;

    const jint startsincebase = static_cast<jint>(sensorStartEpochSec - BASE_SECS);
    const jint nusincebase = static_cast<jint>(nowEpochSec - BASE_SECS);
    const jbyte person = 0;
    JNIEnv *sub = substitute_jnienv();
    call_arena.reset();
    reinterpret_cast<jnidata_t *>(sub)->arena = &call_arena;

    jint status = -1;
    if (abbott.processStreamIsOld) {
        status = reinterpret_cast<processStreamOld_t>(abbott.processStream)(
            sub, nullptr, PARSER_TYPE, alarm, nonAction, range, attenconf,
            reinterpret_cast<jbyteArray>(ident),
            person,
            reinterpret_cast<jbyteArray>(bluedata),
            startsincebase, nusincebase, warmupMinutes, wearMinutes,
            reinterpret_cast<jbyteArray>(blobs.comp), reinterpret_cast<jbyteArray>(blobs.atte),
            reinterpret_cast<jbyteArray>(blobs.mess),
            outstarttime, endtime, confinsert, removed, compo, attenu, messstate, outalgres);
    } else if (abbott.processStreamHasStreaming) {
        status = reinterpret_cast<processStream2_10_t>(abbott.processStream)(
            sub, nullptr, PARSER_TYPE, alarm, nonAction, range, attenconf,
            reinterpret_cast<jbyteArray>(ident),
            reinterpret_cast<jbyteArray>(info),
            person,
            reinterpret_cast<jbyteArray>(bluedata),
            startsincebase, nusincebase, warmupMinutes, wearMinutes, JNI_TRUE,
            reinterpret_cast<jbyteArray>(blobs.comp), reinterpret_cast<jbyteArray>(blobs.atte),
            reinterpret_cast<jbyteArray>(blobs.mess),
            outstarttime, endtime, confinsert, removed, compo, attenu, messstate, outalgres,
            reinterpret_cast<jbyteArray>(g_token));
    } else {
        status = reinterpret_cast<processStream2_7_t>(abbott.processStream)(
            sub, nullptr, PARSER_TYPE, alarm, nonAction, range, attenconf,
            reinterpret_cast<jbyteArray>(ident),
            reinterpret_cast<jbyteArray>(info),
            person,
            reinterpret_cast<jbyteArray>(bluedata),
            startsincebase, nusincebase, warmupMinutes, wearMinutes,
            reinterpret_cast<jbyteArray>(blobs.comp), reinterpret_cast<jbyteArray>(blobs.atte),
            reinterpret_cast<jbyteArray>(blobs.mess),
            outstarttime, endtime, confinsert, removed, compo, attenu, messstate, outalgres,
            reinterpret_cast<jbyteArray>(g_token));
    }

    data_t::release(ident);
    if (info) data_t::release(info);
    data_t::release(bluedata);

    auto *alg = static_cast<AlgorithmResults *>(outalgres.ptr);
    if (status != 0 || alg == nullptr) {
        delete alg;
        LOGW("processStream rejected the packet (status=%d)", int(status));
        return nullptr;
    }

    const bool hasGlucose = alg->currentglucose().getValue() != 0;
    const bool goodQuality = alg->currentglucose().getQuality() == 0;
    jbyteArray newState = serialize_state(
        env, static_cast<data_t *>(compo.ptr), static_cast<data_t *>(attenu.ptr),
        static_cast<data_t *>(messstate.ptr));
    jobject result = nullptr;
    if (hasGlucose && goodQuality) {
        result = build_result(env, alg, newState);
    } else {
        LOGI("processStream: quality=%d value=%d (kept state, no reading)",
             alg->currentglucose().getQuality(), alg->currentglucose().getValue());
    }
    // The new state matters even when the reading was rejected (warm-up etc.).
    if (result == nullptr && newState != nullptr) {
        // Wrap a "state-only" result so the driver can still persist progress.
        jclass cls = env->FindClass(RESULT_CLASS);
        if (cls != nullptr) {
            jmethodID ctor = env->GetMethodID(cls, "<init>", RESULT_CTOR);
            if (ctor != nullptr) {
                jintArray empty = env->NewIntArray(0);
                result = env->NewObject(cls, ctor, 0, -1, 0, 0, 0.0, 0, 0, JNI_FALSE,
                                        empty, empty, empty, newState);
            }
        }
    }
    delete alg;
    if (newState != nullptr && result != nullptr) {
        // NewByteArray above is a local ref owned by the result object now.
    } else {
        env->DeleteLocalRef(newState);
    }
    return result;
}

/*
 * One decrypted NFC FRAM scan. Returns an AbbottBridgeResult (with a new
 * state blob) or null.
 */
JNIEXPORT jobject JNICALL JNI_EXPORT_NAME(processScan)(JNIEnv *env, jobject,
                                                        jbyteArray uid, jbyteArray patchInfo,
                                                        jbyteArray fram,
                                                        jlong sensorStartEpochSec,
                                                        jlong scanEpochSec,
                                                        jint warmupMinutes, jint wearMinutes,
                                                        jbyteArray state) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_lib == nullptr || abbott.processScan == nullptr) return nullptr;

    data_t *ident = to_data(env, uid);
    data_t *info = to_data(env, patchInfo);
    data_t *framData = to_data(env, fram);
    if (ident == nullptr || info == nullptr || framData == nullptr) return nullptr;

    StateBlobs blobs;
    if (!blobs.parse(env, state)) {
        data_t::release(ident);
        data_t::release(info);
        data_t::release(framData);
        LOGE("processScan: unparsable state blob");
        return nullptr;
    }

    algobj alarm{&AlarmConfigurationClass}, nonAction{&NonActionableConfigurationClass};
    algobj range{&GlucoseValueRangeClass}, attenconf{&AttenuationConfigurationClass};
    outobj outstarttime, endtime, confinsert, removed, compo, attenu, messstate, outalgres;
    outobj patchEvents; // doubles as the PatchEvent list, as upstream
    outobj person;

    const jint startsincebase = static_cast<jint>(sensorStartEpochSec - BASE_SECS);
    const jint lastsincebase = static_cast<jint>(scanEpochSec - BASE_SECS);
    const jint timeoffset = timezone_offset_millis(static_cast<time_t>(scanEpochSec));
    const jboolean vitc = JNI_FALSE;
    const jboolean isstreaming = JNI_FALSE;

    JNIEnv *sub = substitute_jnienv();
    call_arena.reset();
    reinterpret_cast<jnidata_t *>(sub)->arena = &call_arena;

    jint status = -1;
    if (abbott.processScanHasStreaming) {
        status = reinterpret_cast<processScan2_10_t>(abbott.processScan)(
            sub, nullptr, PARSER_TYPE, alarm, nonAction, range, attenconf, vitc,
            reinterpret_cast<jbyteArray>(ident), reinterpret_cast<jbyteArray>(info),
            reinterpret_cast<jbyteArray>(framData),
            startsincebase, lastsincebase, warmupMinutes, wearMinutes, isstreaming, timeoffset,
            reinterpret_cast<jbyteArray>(blobs.comp), reinterpret_cast<jbyteArray>(blobs.atte),
            reinterpret_cast<jbyteArray>(blobs.mess),
            outstarttime, endtime, confinsert, removed, compo, attenu, messstate, outalgres,
            patchEvents, person, reinterpret_cast<jbyteArray>(g_token));
    } else {
        status = reinterpret_cast<processScan2_7_t>(abbott.processScan)(
            sub, nullptr, PARSER_TYPE, alarm, nonAction, range, attenconf,
            reinterpret_cast<jbyteArray>(ident), reinterpret_cast<jbyteArray>(info),
            reinterpret_cast<jbyteArray>(framData),
            startsincebase, lastsincebase, warmupMinutes, wearMinutes, timeoffset,
            reinterpret_cast<jbyteArray>(blobs.comp), reinterpret_cast<jbyteArray>(blobs.atte),
            reinterpret_cast<jbyteArray>(blobs.mess),
            outstarttime, endtime, confinsert, removed, compo, attenu, messstate, outalgres,
            patchEvents, person, reinterpret_cast<jbyteArray>(g_token));
    }

    data_t::release(ident);
    data_t::release(info);
    data_t::release(framData);

    auto *alg = static_cast<AlgorithmResults *>(outalgres.ptr);
    if (status != 0 || alg == nullptr) {
        delete alg;
        LOGW("processScan rejected the frame (status=%d)", int(status));
        return nullptr;
    }

    jbyteArray newState = serialize_state(
        env, static_cast<data_t *>(compo.ptr), static_cast<data_t *>(attenu.ptr),
        static_cast<data_t *>(messstate.ptr));
    jobject result = nullptr;
    const bool hasGlucose = alg->currentglucose().getValue() != 0;
    const bool goodQuality = alg->currentglucose().getQuality() == 0;
    if (hasGlucose && goodQuality) {
        result = build_result(env, alg, newState);
    } else {
        LOGI("processScan: quality=%d value=%d", alg->currentglucose().getQuality(),
             alg->currentglucose().getValue());
    }
    if (result == nullptr && newState != nullptr) {
        jclass cls = env->FindClass(RESULT_CLASS);
        if (cls != nullptr) {
            jmethodID ctor = env->GetMethodID(cls, "<init>", RESULT_CTOR);
            if (ctor != nullptr) {
                jintArray empty = env->NewIntArray(0);
                result = env->NewObject(cls, ctor, 0, -1, 0, 0, 0.0, 0, 0, JNI_FALSE,
                                        empty, empty, empty, newState);
            }
        }
    }
    delete alg;
    if (result == nullptr) {
        env->DeleteLocalRef(newState);
    }
    return result;
}

} // extern "C"
