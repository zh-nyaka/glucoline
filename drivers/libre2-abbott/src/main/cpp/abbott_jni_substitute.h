/*
 * FreeStyle Libre 2: substitute JNI environment used to call Abbott's
 * libDataProcessing.so WITHOUT any Abbott Java classes.
 *
 * Algorithmic port of Juggluco (https://github.com/j-kaltes/Juggluco,
 * rev primary 2026-11, GPL-3.0) files:
 *   - Common/src/main/cpp/jnisub.cpp        (the substitute JNI functions)
 *   - Common/src/main/cpp/jnisub.hpp        (AlgorithmResults contract)
 *   - Common/src/main/cpp/jnisubin.hpp      (jclasser / algobj / outobj / jnidata_t)
 *   - Common/src/main/cpp/subtrace.h/.c     (the full JNINativeInterface table)
 *   - Common/src/main/cpp/glucose.hpp       (GlucoseValue / GlucoseNow)
 * See docs/PROTOCOL_RESEARCH.md, "Provenance log".
 *
 * Why it exists: the Abbott library is a JNI library. It expects to be called
 * from Java (com.abbottdiabetescare...DataProcessingNative) and to create
 * Abbott Java objects (AlgorithmResults, GlucoseValue, ArrayList, ...) through
 * the JNIEnv. Instead of shipping Abbott's Java classes, this file hands the
 * library a FAKE JNIEnv whose function table maps every JNI call onto C++
 * structures: a jbyteArray is a data_t*, FindClass looks up a jclasser from a
 * static registry of fake classes, NewObject invokes a plain C++ constructor
 * function with a va_list, and "Out.value(x)" stores x into an outobj.
 *
 * The differences from the upstream port are deliberate and recorded:
 * - no Sibionics branch (no AlgorithmContext fields),
 * - no logging macros (plain __android_log_print at the same call sites),
 * - the multimmap state arena is an in-memory bump allocator (Arena),
 * - AttachCurrentThread of the fake JavaVM does not kill the process
 *   (Juggluco's SYS_exit hack targets its debug-clone workflow).
 */

#pragma once

#include <cstdarg>
#include <cstdint>
#include <cstring>
#include <string>
#include <unordered_map>
#include <vector>

#include <jni.h>

namespace universalcgm::abbott {

/** The substitute treats every Java array as this C++ object. */
struct data_t {
    int32_t len;
    uint8_t bytes[];
    uint8_t *data() { return bytes; }
    const uint8_t *data() const { return bytes; }
    int32_t length() const { return len; }
    int32_t size() const { return len; }

    static data_t *alloc(int32_t n);
    static void release(data_t *p);
};

/**
 * Bump arena replacing Juggluco's multimmap: every array the Abbott library
 * allocates during ONE call is placed here. It stays valid until reset() at
 * the start of the NEXT call, so out-blobs (COMP/ATTE/MESS) can be copied out
 * after the call returns.
 */
class Arena {
public:
    data_t *alloc(int32_t n);
    void reset() { pos_ = 0; }

private:
    std::vector<uint8_t> buf_;
    size_t pos_ = 0;
};

/** One (name, signature) entry of a fake class: a constructor, method or field. */
struct Method {
    const char *name;
    const char *pat;
    void *func;
};

/** A fake Java class: a name plus the table of its known members. */
struct jclasser {
    std::vector<Method> funcs;
    static std::unordered_map<std::string, jclasser *> classid;
    jclasser(const char name[], std::vector<Method> &&f);
};

/** Fake Java object: a class pointer plus the value filled by "Out.value". */
struct algobj {
    jclasser *cl;
    void *ptr = nullptr;
    explicit algobj(jclasser *c) : cl(c) {}
    operator jobject() { return reinterpret_cast<jobject>(this); } // NOLINT
    intptr_t toint() const { return reinterpret_cast<intptr_t>(ptr); }
};

struct outobj : algobj {
    outobj();
};

/** The fake JNIEnv instance: function table plus the arena for this call. */
struct jnidata_t {
    const JNINativeInterface *functions;
    Arena *arena;
};

/** Glucose history point produced by the Abbott library (its GlucoseValue). */
struct GlucoseValue {
    const int id;
    const int dataQuality;
    const int value;
    int getId() const { return id; }
    int getQuality() const { return dataQuality; }
    int getValue() const { return value; }
};

/** The current glucose (its GlucoseNow): a GlucoseValue plus trend/rate. */
struct GlucoseNow : GlucoseValue {
    const int trendArrow;
    const float rateOfChange;
    GlucoseValue *owned;
    GlucoseNow(GlucoseValue *val, int trend, float rate)
        : GlucoseValue(*val), trendArrow(trend), rateOfChange(rate), owned(val) {}
};

/** "java.util.List<GlucoseValue>" as created by the substitute's ArrayList. */
struct jniHistory : std::vector<GlucoseValue *> {};

/** Abbott's AlgorithmResults, built through the fake constructor. */
struct AlgorithmResults {
    const jniHistory *hist;
    const GlucoseNow *glu;
    const int alarm;
    const int esaMinutesToWait;
    const jboolean isActionable;
    const jboolean lsaDetected;

    ~AlgorithmResults();
    const jniHistory &history() const { return *hist; }
    const GlucoseNow &currentglucose() const { return *glu; }
};

/** Abbott's PatchEvent (id + errorCode), created but only logged upstream. */
struct PatchEvent {
    const int id;
    const int errorCode;
};

extern Arena call_arena;        // arena of the call currently in flight
extern jnidata_t substitute_env; // the fake JNIEnv (functions + arena)
JNIEnv *substitute_jnienv();

/** The fake JavaVM handed to the library's JNI_OnLoad. */
JavaVM *substitute_java_vm();

/** The full fake class registry (defined in the .cpp). */
extern jclasser AlgorithmResultsClass;
extern jclasser AlarmConfigurationClass;
extern jclasser NonActionableConfigurationClass;
extern jclasser GlucoseValueRangeClass;
extern jclasser AttenuationConfigurationClass;
extern jclasser OutClass;
extern jclasser DataProcessingNativeClass;

/**
 * Captured function pointers, filled either by dlsym (older libraries export
 * their JNI symbols directly) or by subRegisterNatives (modern libraries
 * register them from JNI_OnLoad). Both paths mirror Juggluco linklib().
 */
struct AbbottFunctions {
    // initialize() / initializeNative()
    void *initialize = nullptr;
    void *initializeNative = nullptr;

    void *getPatchTimeValues = nullptr;
    void *getProductFamily = nullptr;
    void *getTotalMemorySize = nullptr;
    void *activationComplete = nullptr;

    void *getActivationCommand = nullptr;
    void *getActivationPayload = nullptr;
    void *getEnableStreamingPayload = nullptr;
    void *getStreamingUnlockPayload = nullptr;
    void *getNextRegionToRead = nullptr;

    void *processScan = nullptr; // one of the three shapes below
    void *processStream = nullptr;
    bool processScanHasStreaming = false; // signature with a boolean (2_10)
    bool processStreamHasStreaming = false;
    bool processStreamIsOld = false; // pre-P1 signature: no info, no token

    void *dpSetMaxAlgorithmVersion = nullptr;
    void *P1 = nullptr;
    void *P2 = nullptr;
};
extern AbbottFunctions abbott;

/** JNI interception used by the modern resolution path. */
extern "C" jint subRegisterNatives(JNIEnv *, jclass, const JNINativeMethod *methods, jint nr);

} // namespace universalcgm::abbott
