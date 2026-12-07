/*
 * FreeStyle Libre 2: substitute JNI environment implementation.
 *
 * Algorithmic port of Juggluco (GPL-3.0) jnisub.cpp + subtrace.h/.c + the
 * RegisterNatives capture from libre2.cpp (rev primary 2026-11); see the
 * header for the full provenance and the deliberate differences.
 */

#include "abbott_jni_substitute.h"

#include <android/log.h>
#include <dlfcn.h>
#include <unistd.h>

#include <cmath>

#define LOG_TAG "AbbottBridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
// 2026-12-07 live debugging: trace the substitute's calls (Juggluco's subtrace).
#define SUBLOG(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

namespace universalcgm::abbott {

// ---------------------------------------------------------------------------
// data_t / Arena
// ---------------------------------------------------------------------------

data_t *data_t::alloc(int32_t n) {
    auto *p = static_cast<data_t *>(malloc(sizeof(data_t) + static_cast<size_t>(n)));
    if (p == nullptr) return nullptr;
    p->len = n;
    return p;
}

void data_t::release(data_t *p) { free(p); }

data_t *Arena::alloc(int32_t n) {
    constexpr size_t kAlign = 8;
    const size_t need = sizeof(data_t) + static_cast<size_t>(n);
    const size_t start = (pos_ + kAlign - 1) / kAlign * kAlign;
    if (start + need > buf_.size()) {
        try {
            buf_.resize(start + need + 4096);
        } catch (const std::bad_alloc &) {
            return nullptr;
        }
    }
    pos_ = start + need;
    auto *dat = reinterpret_cast<data_t *>(buf_.data() + start);
    dat->len = n;
    return dat;
}

Arena call_arena;

// ---------------------------------------------------------------------------
// Fake classes
// ---------------------------------------------------------------------------

std::unordered_map<std::string, jclasser *> jclasser::classid;
jclasser::jclasser(const char name[], std::vector<Method> &&f) : funcs(std::move(f)) {
    classid.emplace(std::make_pair(std::string(name), this));
}

// --- constructors and methods the Abbott library reaches through the fake env

static jobject newarraylist(va_list) {
    auto *vec = new jniHistory();
    vec->reserve(33);
    return reinterpret_cast<jobject>(vec);
}

static jboolean addtohist(jobject obj, va_list args) {
    auto *vec = reinterpret_cast<jniHistory *>(obj);
    vec->push_back(va_arg(args, GlucoseValue *));
    return 1;
}

static jobject newglucosevalue(va_list args) {
    const jint id = va_arg(args, jint);
    const jint qual = va_arg(args, jint);
    const jint val = va_arg(args, jint);
    return reinterpret_cast<jobject>(new GlucoseValue{id, qual, val});
}

static jobject newpatchevent(va_list args) {
    const jint id = va_arg(args, jint);
    const jint code = va_arg(args, jint);
    return reinterpret_cast<jobject>(new PatchEvent{id, code});
}

static jobject newmemoryregion(va_list args) {
    const jint start = va_arg(args, jint);
    const jint len = va_arg(args, jint);
    // MemoryRegion is only consulted by the NFC region logic upstream, which
    // this bridge does not drive; keep the same shape anyway.
    struct Region {
        int start;
        int len;
    };
    return reinterpret_cast<jobject>(new Region{start, len});
}

static jobject returnint(va_list args) {
    return reinterpret_cast<jobject>(static_cast<intptr_t>(va_arg(args, jint)));
}

static float trend2rate(const int trend) {
    return trend ? (trend - 3.0f) * 1.3f : NAN;
}

/** Abbott's AlgorithmResults(List, GlucoseValue, [F,] TrendArrow, Alarm, Z, I, Z). */
template <int version>
static jobject newalgorithmresults(va_list args) {
    auto *hist = va_arg(args, jniHistory *);
    auto *val = va_arg(args, GlucoseValue *);
    jfloat rate;
    if constexpr (version == 3) {
        rate = static_cast<jfloat>(va_arg(args, double));
    }
    const int trend = static_cast<int>(va_arg(args, intptr_t));
    if constexpr (version != 3) {
        rate = trend2rate(trend);
    }
    const int alarm = static_cast<int>(va_arg(args, intptr_t));
    const jboolean actionable = static_cast<jboolean>(va_arg(args, int));
    const jint waitminutes = va_arg(args, jint);
    const jboolean lsa = static_cast<jboolean>(va_arg(args, int));
    auto *glu = new GlucoseNow(val, trend, rate);
    return reinterpret_cast<jobject>(new AlgorithmResults{
        hist, glu, alarm, waitminutes, actionable, lsa});
}

AlgorithmResults::~AlgorithmResults() {
    delete glu; // deletes the wrapped GlucoseValue (GlucoseNow::owned)
    for (GlucoseValue *g : *hist) delete g;
    delete hist;
}

static jint getLowGlucoseAlarmThreshold(jobject, va_list) { return 70; }
static jint getHighGlucoseAlarmThreshold(jobject, va_list) { return 240; }

static jboolean getIsEnabled(jobject, va_list) { return 0; }
static jboolean getIsProjectedLowGlucoseCheckEnabled(jobject, va_list) { return 0; }
static jboolean getIsVelocityCheckEnabled(jobject, va_list) { return 0; }
static jint getMinimumActionableValue(jobject, va_list) { return 70; }
static jint getMaximumActionableValue(jobject, va_list) { return 500; }
static jint getMinimumActionableId(jobject, va_list) { return 0; }
static jdouble getMinimumNegativeActionableVelocity(jobject, va_list) { return -2.0; }
static jdouble getMaximumPositiveActionableVelocity(jobject, va_list) { return -2.0; }
static jint getGmax(jobject, va_list) { return 500; }
static jint getGmin(jobject, va_list) { return 40; }

static jboolean isEsaDetectionEnabled(jobject, va_list) { return JNI_FALSE; }
static jboolean isLsaDetectionEnabled(jobject, va_list) { return JNI_TRUE; }
static jboolean isEsaCorrectionEnabled(jobject, va_list) { return JNI_TRUE; }
static jboolean isLsaCorrectionEnabled(jobject, va_list) { return JNI_TRUE; }

static jboolean isDebuggerConnected(va_list) { return 0; }
static jint myPid(va_list) { return getpid(); }

static void setout(jobject obj, va_list args) {
    auto *co = reinterpret_cast<algobj *>(obj);
    co->ptr = va_arg(args, void *);
}

#define FUNCTION(x) (void *) (x)

jclasser AlgorithmResultsClass{
    "AlgorithmResults",
    {
        {"<init>",
         "(Ljava/util/List;Lcom/abbottdiabetescare/flashglucose/sensorabstractionservice/"
         "dataprocessing/GlucoseValue;Lcom/abbottdiabetescare/flashglucose/"
         "sensorabstractionservice/TrendArrow;Lcom/abbottdiabetescare/flashglucose/"
         "sensorabstractionservice/Alarm;ZIZ)V",
         FUNCTION(newalgorithmresults<0>)},
        {"<init>",
         "(Ljava/util/List;Lcom/abbottdiabetescare/flashglucose/sensorabstractionservice/"
         "dataprocessing/GlucoseValue;FLcom/abbottdiabetescare/flashglucose/"
         "sensorabstractionservice/TrendArrow;Lcom/abbottdiabetescare/flashglucose/"
         "sensorabstractionservice/Alarm;ZIZ)V",
         FUNCTION(newalgorithmresults<3>)},
    }};

jclasser ArrayListClass{
    "ArrayList",
    {
        {"add", "(Ljava/lang/Object;)Z", FUNCTION(addtohist)},
        {"<init>", "()V", FUNCTION(newarraylist)},
    }};

jclasser GlucoseValueClass{"GlucoseValue", {{"<init>", "(III)V", FUNCTION(newglucosevalue)}}};
jclasser PatchEventClass{"PatchEvent", {{"<init>", "(II)V", FUNCTION(newpatchevent)}}};
jclasser MemoryRegionClass{"MemoryRegion", {{"<init>", "(II)V", FUNCTION(newmemoryregion)}}};
jclasser DataProcessingResultClass{
    "DataProcessingResult",
    {{"fromValue", "(I)Lcom/abbottdiabetescare/flashglucose/sensorabstractionservice/"
                   "dataprocessing/DataProcessingResult;", FUNCTION(returnint)}}};
jclasser AlarmClass{
    "Alarm",
    {{"fromValue", "(I)Lcom/abbottdiabetescare/flashglucose/sensorabstractionservice/"
                   "Alarm;", FUNCTION(returnint)}}};
jclasser TrendArrowClass{
    "TrendArrow",
    {{"fromValue", "(I)Lcom/abbottdiabetescare/flashglucose/sensorabstractionservice/"
                   "TrendArrow;", FUNCTION(returnint)}}};
jclasser ProcessClass{"Process", {{"myPid", "()I", FUNCTION(myPid)}}};
jclasser ByteClass{"Byte", {{"valueOf", "(B)Ljava/lang/Byte;", FUNCTION(returnint)}}};
jclasser IntegerClass{"Integer", {{"valueOf", "(I)Ljava/lang/Integer;", FUNCTION(returnint)}}};
jclasser BooleanClass{"Boolean", {{"valueOf", "(Z)Ljava/lang/Boolean;", FUNCTION(returnint)}}};
jclasser DebugClass{"Debug", {{"isDebuggerConnected", "()Z", FUNCTION(isDebuggerConnected)}}};

jclasser AlarmConfigurationClass{
    "AlarmConfiguration",
    {
        {"getLowGlucoseAlarmThreshold", "()I", FUNCTION(getLowGlucoseAlarmThreshold)},
        {"getHighGlucoseAlarmThreshold", "()I", FUNCTION(getHighGlucoseAlarmThreshold)},
    }};

jclasser NonActionableConfigurationClass{
    "NonActionableConfiguration",
    {
        {"getIsEnabled", "()Z", FUNCTION(getIsEnabled)},
        {"getIsProjectedLowGlucoseCheckEnabled", "()Z", FUNCTION(getIsProjectedLowGlucoseCheckEnabled)},
        {"getIsVelocityCheckEnabled", "()Z", FUNCTION(getIsVelocityCheckEnabled)},
        {"getMaximumActionableValue", "()I", FUNCTION(getMaximumActionableValue)},
        {"getMaximumPositiveActionableVelocity", "()D", FUNCTION(getMaximumPositiveActionableVelocity)},
        {"getMinimumActionableId", "()I", FUNCTION(getMinimumActionableId)},
        {"getMinimumActionableValue", "()I", FUNCTION(getMinimumActionableValue)},
        {"getMinimumNegativeActionableVelocity", "()D", FUNCTION(getMinimumNegativeActionableVelocity)},
    }};

jclasser GlucoseValueRangeClass{
    "GlucoseValueRange",
    {
        {"getGmax", "()I", FUNCTION(getGmax)},
        {"getGmin", "()I", FUNCTION(getGmin)},
    }};

jclasser AttenuationConfigurationClass{
    "AttenuationConfiguration",
    {
        {"isEsaCorrectionEnabled", "()Z", FUNCTION(isEsaCorrectionEnabled)},
        {"isEsaDetectionEnabled", "()Z", FUNCTION(isEsaDetectionEnabled)},
        {"isLsaCorrectionEnabled", "()Z", FUNCTION(isLsaCorrectionEnabled)},
        {"isLsaDetectionEnabled", "()Z", FUNCTION(isLsaDetectionEnabled)},
    }};

extern jclasser OutClass;
jclasser DataProcessingNativeClass{"DataProcessingNative", {}};

outobj::outobj() : algobj(&OutClass) {}

jclasser OutClass{"Out", {{"value", "(Ljava/lang/Object;)V", FUNCTION(setout)}}};

// ---------------------------------------------------------------------------
// The substitute JNIEnv functions (subset that the Abbott library uses;
// everything else is an empty stub, as in Juggluco's subtrace.c).
// ---------------------------------------------------------------------------

static jsize subGetArrayLength(JNIEnv *, jarray jar) {
    if (!jar) return 0;
    return reinterpret_cast<data_t *>(jar)->length();
}

static void subGetByteArrayRegion(JNIEnv *, jbyteArray jar, jsize start, jsize len, jbyte *out) {
    SUBLOG("GetByteArrayRegion(arr=%p, start=%d, len=%d, alen=%d)",
           (void *) jar, int(start), int(len), jar ? int(reinterpret_cast<data_t *>(jar)->length()) : -1);
    auto *ar = reinterpret_cast<data_t *>(jar);
    if (start < 0 || len < 0 || static_cast<size_t>(start) + static_cast<size_t>(len) >
                                 static_cast<size_t>(ar->length())) {
        return;
    }
    memcpy(out, ar->data() + start, static_cast<size_t>(len));
}

static void subSetByteArrayRegion(JNIEnv *, jbyteArray jar, jsize start, jsize len, const jbyte *in) {
    SUBLOG("SetByteArrayRegion(arr=%p, start=%d, len=%d)", (void *) jar, int(start), int(len));
    auto *ar = reinterpret_cast<data_t *>(jar);
    if (start < 0 || len < 0 || static_cast<size_t>(start) + static_cast<size_t>(len) >
                                 static_cast<size_t>(ar->length())) {
        return;
    }
    memcpy(ar->data() + start, in, static_cast<size_t>(len));
}

static jbyte *subGetByteArrayElements(JNIEnv *, jbyteArray ar, jboolean *copy) {
    SUBLOG("GetByteArrayElements(%p)", (void *) ar);
    if (ar == nullptr) return nullptr; // 2026-12-07: a null array must not deref
    jbyte *buf = reinterpret_cast<jbyte *>(reinterpret_cast<data_t *>(ar)->data());
    if (copy) *copy = JNI_FALSE;
    return buf;
}

static void subReleaseByteArrayElements(JNIEnv *, jbyteArray, jbyte *, jint) {}

static jint *subGetIntArrayElements(JNIEnv *, jintArray ar, jboolean *copy) {
    if (ar == nullptr) return nullptr; // 2026-12-07: a null array must not deref
    jint *buf = reinterpret_cast<jint *>(reinterpret_cast<data_t *>(ar)->data());
    if (copy) *copy = JNI_FALSE;
    return buf;
}

static void subReleaseIntArrayElements(JNIEnv *, jintArray, jint *, jint) {}

static void subDeleteLocalRef(JNIEnv *, jobject) {}
static jobject subNewGlobalRef(JNIEnv *, jobject o) { return o; }
static void subDeleteGlobalRef(JNIEnv *, jobject) {}
static jboolean subIsSameObject(JNIEnv *, jobject a, jobject b) { return a == b; }
static jobject subNewLocalRef(JNIEnv *, jobject o) { return o; }
static jint subEnsureLocalCapacity(JNIEnv *, jint) { return 0; }

static jbyteArray subNewByteArray(JNIEnv *env, jsize len) {
    auto *dat = reinterpret_cast<jnidata_t *>(env)->arena->alloc(len);
    return reinterpret_cast<jbyteArray>(dat);
}

static jintArray subNewIntArray(JNIEnv *env, jsize len) {
    auto *dat = reinterpret_cast<jnidata_t *>(env)->arena->alloc(
        static_cast<jsize>(static_cast<size_t>(len) * sizeof(jint)));
    return reinterpret_cast<jintArray>(dat);
}

static jclass subFindClass(JNIEnv *, const char *clname) {
    const char *end = strrchr(clname, '/') + 1;
    jclass cl = reinterpret_cast<jclass>(jclasser::classid[end]);
    if (cl == nullptr) {
        LOGW("subFindClass(%s): unknown class", clname);
    }
    return cl;
}

static jclass subGetObjectClass(JNIEnv *, jobject ob) {
    SUBLOG("GetObjectClass(%p)", (void *) ob);
    return reinterpret_cast<jclass>(reinterpret_cast<algobj *>(ob)->cl);
}

static jboolean subIsInstanceOf(JNIEnv *, jobject, jclass) { return JNI_TRUE; }
static jclass subGetSuperclass(JNIEnv *, jclass) { return nullptr; }
static jboolean subIsAssignableFrom(JNIEnv *, jclass, jclass) { return JNI_TRUE; }

// Method IDs are pointers to the constructor/method functions themselves.
static jmethodID nothingproc(va_list) { // "method not found" placeholder
    return nullptr;
}
static jmethodID nothing = reinterpret_cast<jmethodID>(
    reinterpret_cast<void *>(nothingproc));

static jmethodID subGetStaticMethodID(JNIEnv *, jclass cl, const char *name, const char *sig) {
    SUBLOG("GetMethodID(%s, %s)", name, sig);
    auto *cla = reinterpret_cast<jclasser *>(cl);
    for (const Method &me : cla->funcs) {
        if (strcmp(me.name, name) == 0 && strcmp(me.pat, sig) == 0) {
            return reinterpret_cast<jmethodID>(me.func);
        }
    }
    LOGW("subGetStaticMethodID(%s,%s): not found", name, sig);
    return nothing;
}

static jfieldID subGetFieldID(JNIEnv *env, jclass cl, const char *name, const char *sig) {
    return reinterpret_cast<jfieldID>(subGetStaticMethodID(env, cl, name, sig));
}

// A method call just forwards the varargs into the function as a va_list.
static jobject subCallStaticObjectMethod(JNIEnv *, jclass, jmethodID meth, ...) {
    va_list args;
    va_start(args, meth);
    using f_t = jobject (*)(va_list);
    jobject out = reinterpret_cast<f_t>(meth)(args);
    va_end(args);
    return out;
}

static jint subCallStaticIntMethod(JNIEnv *, jclass, jmethodID meth, ...) {
    va_list args;
    va_start(args, meth);
    using f_t = jint (*)(va_list);
    jint out = reinterpret_cast<f_t>(meth)(args);
    va_end(args);
    return out;
}

static jboolean subCallStaticBooleanMethod(JNIEnv *, jclass, jmethodID meth, ...) {
    va_list args;
    va_start(args, meth);
    using f_t = jboolean (*)(va_list);
    jboolean out = reinterpret_cast<f_t>(meth)(args);
    va_end(args);
    return out;
}

template <typename T>
static T subCallMethod(JNIEnv *, jobject obj, jmethodID meth, ...) {
    va_list args;
    va_start(args, meth);
    using f_t = T (*)(jobject, va_list);
    T out = reinterpret_cast<f_t>(meth)(obj, args);
    va_end(args);
    return out;
}

static void subCallVoidMethod(JNIEnv *, jobject obj, jmethodID meth, ...) {
    va_list args;
    va_start(args, meth);
    using f_t = void (*)(jobject, va_list);
    reinterpret_cast<f_t>(meth)(obj, args);
    va_end(args);
}

static jobject subNewObjectV(JNIEnv *, jclass, jmethodID meth, va_list args) {
    SUBLOG("NewObjectV(%p)", (void *) meth);
    using f_t = jobject (*)(va_list);
    return reinterpret_cast<f_t>(meth)(args);
}

static jobject subNewObjectA(JNIEnv *, jclass, jmethodID, const jvalue *) {
    return nullptr; // array-form construction is not used by the Abbott paths
}

static jobjectArray subNewObjectArray(JNIEnv *, jsize len, jclass, jobject) {
    auto *dat = data_t::alloc(static_cast<int32_t>(static_cast<size_t>(len) * sizeof(jobject)));
    memset(dat->data(), 0, static_cast<size_t>(len) * sizeof(jobject));
    return reinterpret_cast<jobjectArray>(dat);
}

static jobject subGetObjectArrayElement(JNIEnv *, jobjectArray arr, jsize el) {
    auto *dat = reinterpret_cast<data_t *>(arr);
    jobject *objs = reinterpret_cast<jobject *>(dat->data());
    return objs[el];
}

static void subSetObjectArrayElement(JNIEnv *, jobjectArray arr, jsize el, jobject val) {
    auto *dat = reinterpret_cast<data_t *>(arr);
    jobject *objs = reinterpret_cast<jobject *>(dat->data());
    objs[el] = val;
}

static const char *subGetStringUTFChars(JNIEnv *, jstring s, jboolean *) {
    return reinterpret_cast<const char *>(s);
}
static void subReleaseStringUTFChars(JNIEnv *, jstring, const char *) {}

static jstring subNewStringUTF(JNIEnv *, const char *s) {
    return reinterpret_cast<jstring>(const_cast<char *>(s));
}

static jsize subGetStringUTFLength(JNIEnv *, jstring s) {
    return static_cast<jsize>(strlen(reinterpret_cast<const char *>(s)));
}

static jint subThrow(JNIEnv *, jthrowable) { return 0; }
static jboolean subExceptionCheck(JNIEnv *) { return 0; }
static void subExceptionClear(JNIEnv *) {}

static jthrowable subExceptionOccurred(JNIEnv *) {
    static const char thrower[] = "substitute";
    return reinterpret_cast<jthrowable>(const_cast<char *>(thrower));
}

static void subFatalError(JNIEnv *, const char *msg) {
    LOGE("subFatalError: %s", msg ? msg : "(null)");
}

static jint subGetVersion(JNIEnv *) { return JNI_VERSION_1_6; }
static void subExceptionDescribe(JNIEnv *) {}

// Field access: only reached if a fake class declared a field entry; none does
// (the Sibionics branch upstream is not ported), so these are no-ops.
static void subSetLongField(JNIEnv *, jobject, jfieldID, jlong) {}
static void subSetDoubleField(JNIEnv *, jobject, jfieldID, jdouble) {}
static void subSetIntField(JNIEnv *, jobject, jfieldID, jint) {}
static jlong subGetLongField(JNIEnv *, jobject, jfieldID) { return 0; }

// ---------------------------------------------------------------------------
// Fake JavaVM (GetJavaVM may be called by the library)
// ---------------------------------------------------------------------------

static JNIEnv *g_substitute_env_ptr = nullptr;

static jint libre2getenv(JavaVM *, void **envptr, jint) {
    auto *env = reinterpret_cast<JNIEnv **>(envptr);
    // Owner report 2026-12-07 (crash tombstone: env->FindClass with env == null,
    // SEGV at libDataProcessing.so+0x3222d8, 96 frames deep): the library's
    // JNI_OnLoad calls GetEnv FIRST, before call_initialize() ever ran — the lazily
    // initialized pointer handed back null "successfully", and the very first
    // JNI call dereferenced it. Juggluco initializes the env up front; now every
    // path that can hand out the env initializes it too.
    *env = substitute_jnienv();
    return 0;
}

static JNIInvokeInterface libre2vm{
    .DestroyJavaVM = [](JavaVM *) -> jint { return 0; },
    .AttachCurrentThread = [](JavaVM *, JNIEnv **p_env, void *) -> jint {
        *p_env = substitute_jnienv();
        return 0;
    },
    .DetachCurrentThread = [](JavaVM *) -> jint { return 0; },
    .GetEnv = libre2getenv,
    .AttachCurrentThreadAsDaemon = [](JavaVM *, JNIEnv **p_env, void *) -> jint {
        *p_env = substitute_jnienv();
        return 0;
    },
};

static JavaVM substitute_vm{reinterpret_cast<const JNIInvokeInterface *>(&libre2vm)};

JavaVM *substitute_java_vm() { return &substitute_vm; }

static jint subGetJavaVM(JNIEnv *, JavaVM **vm) {
    *vm = &substitute_vm;
    return 0;
}
// ---------------------------------------------------------------------------
// The envbuf table. Field order follows JNINativeInterface exactly; unfilled
// slots default to nullptr (never reached by the Abbott library — upstream
// subtrace.c fills them with empty stubs that only log).
// ---------------------------------------------------------------------------

#define STUB(ret, name, ...) \
    static ret name(__VA_ARGS__) { return ret{}; }

// Signatures mirror jni.h exactly so the envbuf table type-checks.
STUB(jclass, subDefineClass, JNIEnv *, const char *, jobject, const jbyte *, jsize)
STUB(jmethodID, subFromReflectedMethod, JNIEnv *, jobject)
STUB(jfieldID, subFromReflectedField, JNIEnv *, jobject)
STUB(jobject, subToReflectedMethod, JNIEnv *, jclass, jmethodID, jboolean)
STUB(jobject, subToReflectedField, JNIEnv *, jclass, jfieldID, jboolean)
static jint subThrowNew(JNIEnv *, jclass, const char *) { return 0; }
static jint subPushLocalFrame(JNIEnv *, jint) { return 0; }
static jobject subPopLocalFrame(JNIEnv *, jobject res) { return res; }
static jobject subAllocObject(JNIEnv *, jclass) { return nullptr; }

static jobject subCallObjectMethod(JNIEnv *env, jobject obj, jmethodID meth, ...) {
    va_list args;
    va_start(args, meth);
    using f_t = jobject (*)(jobject, va_list);
    jobject out = reinterpret_cast<f_t>(meth)(obj, args);
    va_end(args);
    (void) env;
    return out;
}
static jboolean subCallBooleanMethod(JNIEnv *env, jobject obj, jmethodID meth, ...) {
    return subCallMethod<jboolean>(env, obj, meth);
}
static jint subCallIntMethod(JNIEnv *env, jobject obj, jmethodID meth, ...) {
    return subCallMethod<jint>(env, obj, meth);
}
static jdouble subCallDoubleMethod(JNIEnv *env, jobject obj, jmethodID meth, ...) {
    return subCallMethod<jdouble>(env, obj, meth);
}
static void subCallStaticVoidMethod(JNIEnv *, jclass, jmethodID, ...) {}

static jint subUnregisterNatives(JNIEnv *, jclass) { return 0; }
static jint subMonitorEnter(JNIEnv *, jobject) { return 0; }
static jint subMonitorExit(JNIEnv *, jobject) { return 0; }
static jobjectRefType subGetObjectRefType(JNIEnv *, jobject) { return jobjectRefType{}; }
static void *subGetPrimitiveArrayCritical(JNIEnv *, jarray, jboolean *) { return nullptr; }
static void subReleasePrimitiveArrayCritical(JNIEnv *, jarray, void *, jint) {}

struct JNINativeInterface envbuf{
    .GetVersion = subGetVersion,
    .DefineClass = subDefineClass,
    .FindClass = subFindClass,
    .FromReflectedMethod = subFromReflectedMethod,
    .FromReflectedField = subFromReflectedField,
    .ToReflectedMethod = subToReflectedMethod,
    .GetSuperclass = subGetSuperclass,
    .IsAssignableFrom = subIsAssignableFrom,
    .ToReflectedField = subToReflectedField,
    .Throw = subThrow,
    .ThrowNew = subThrowNew,
    .ExceptionOccurred = subExceptionOccurred,
    .ExceptionDescribe = subExceptionDescribe,
    .ExceptionClear = subExceptionClear,
    .FatalError = subFatalError,
    .PushLocalFrame = subPushLocalFrame,
    .PopLocalFrame = subPopLocalFrame,
    .NewGlobalRef = subNewGlobalRef,
    .DeleteGlobalRef = subDeleteGlobalRef,
    .DeleteLocalRef = subDeleteLocalRef,
    .IsSameObject = subIsSameObject,
    .NewLocalRef = subNewLocalRef,
    .EnsureLocalCapacity = subEnsureLocalCapacity,
    .AllocObject = subAllocObject,
    .NewObject = subCallStaticObjectMethod,
    .NewObjectV = subNewObjectV,
    .NewObjectA = subNewObjectA,
    .GetObjectClass = subGetObjectClass,
    .IsInstanceOf = subIsInstanceOf,
    .GetMethodID = subGetStaticMethodID,
    .CallObjectMethod = subCallObjectMethod,
    .CallObjectMethodV = nullptr,
    .CallObjectMethodA = nullptr,
    .CallBooleanMethod = subCallBooleanMethod,
    .CallBooleanMethodV = nullptr,
    .CallBooleanMethodA = nullptr,
    .CallByteMethod = nullptr,
    .CallByteMethodV = nullptr,
    .CallByteMethodA = nullptr,
    .CallCharMethod = nullptr,
    .CallCharMethodV = nullptr,
    .CallCharMethodA = nullptr,
    .CallShortMethod = nullptr,
    .CallShortMethodV = nullptr,
    .CallShortMethodA = nullptr,
    .CallIntMethod = subCallIntMethod,
    .CallIntMethodV = nullptr,
    .CallIntMethodA = nullptr,
    .CallLongMethod = nullptr,
    .CallLongMethodV = nullptr,
    .CallLongMethodA = nullptr,
    .CallFloatMethod = nullptr,
    .CallFloatMethodV = nullptr,
    .CallFloatMethodA = nullptr,
    .CallDoubleMethod = subCallDoubleMethod,
    .CallDoubleMethodV = nullptr,
    .CallDoubleMethodA = nullptr,
    .CallVoidMethod = subCallVoidMethod,
    .CallVoidMethodV = nullptr,
    .CallVoidMethodA = nullptr,
    .CallNonvirtualObjectMethod = nullptr,
    .CallNonvirtualObjectMethodV = nullptr,
    .CallNonvirtualObjectMethodA = nullptr,
    .CallNonvirtualBooleanMethod = nullptr,
    .CallNonvirtualBooleanMethodV = nullptr,
    .CallNonvirtualBooleanMethodA = nullptr,
    .CallNonvirtualByteMethod = nullptr,
    .CallNonvirtualByteMethodV = nullptr,
    .CallNonvirtualByteMethodA = nullptr,
    .CallNonvirtualCharMethod = nullptr,
    .CallNonvirtualCharMethodV = nullptr,
    .CallNonvirtualCharMethodA = nullptr,
    .CallNonvirtualShortMethod = nullptr,
    .CallNonvirtualShortMethodV = nullptr,
    .CallNonvirtualShortMethodA = nullptr,
    .CallNonvirtualIntMethod = nullptr,
    .CallNonvirtualIntMethodV = nullptr,
    .CallNonvirtualIntMethodA = nullptr,
    .CallNonvirtualLongMethod = nullptr,
    .CallNonvirtualLongMethodV = nullptr,
    .CallNonvirtualLongMethodA = nullptr,
    .CallNonvirtualFloatMethod = nullptr,
    .CallNonvirtualFloatMethodV = nullptr,
    .CallNonvirtualFloatMethodA = nullptr,
    .CallNonvirtualDoubleMethod = nullptr,
    .CallNonvirtualDoubleMethodV = nullptr,
    .CallNonvirtualDoubleMethodA = nullptr,
    .CallNonvirtualVoidMethod = nullptr,
    .CallNonvirtualVoidMethodV = nullptr,
    .CallNonvirtualVoidMethodA = nullptr,
    .GetFieldID = subGetFieldID,
    .GetObjectField = nullptr,
    .GetBooleanField = nullptr,
    .GetByteField = nullptr,
    .GetCharField = nullptr,
    .GetShortField = nullptr,
    .GetIntField = nullptr,
    .GetLongField = subGetLongField,
    .GetFloatField = nullptr,
    .GetDoubleField = nullptr,
    .SetObjectField = nullptr,
    .SetBooleanField = nullptr,
    .SetByteField = nullptr,
    .SetCharField = nullptr,
    .SetShortField = nullptr,
    .SetIntField = subSetIntField,
    .SetLongField = subSetLongField,
    .SetFloatField = nullptr,
    .SetDoubleField = subSetDoubleField,
    .GetStaticMethodID = subGetStaticMethodID,
    .CallStaticObjectMethod = subCallStaticObjectMethod,
    .CallStaticObjectMethodV = nullptr,
    .CallStaticObjectMethodA = nullptr,
    .CallStaticBooleanMethod = subCallStaticBooleanMethod,
    .CallStaticBooleanMethodV = nullptr,
    .CallStaticBooleanMethodA = nullptr,
    .CallStaticByteMethod = nullptr,
    .CallStaticByteMethodV = nullptr,
    .CallStaticByteMethodA = nullptr,
    .CallStaticCharMethod = nullptr,
    .CallStaticCharMethodV = nullptr,
    .CallStaticCharMethodA = nullptr,
    .CallStaticShortMethod = nullptr,
    .CallStaticShortMethodV = nullptr,
    .CallStaticShortMethodA = nullptr,
    .CallStaticIntMethod = subCallStaticIntMethod,
    .CallStaticIntMethodV = nullptr,
    .CallStaticIntMethodA = nullptr,
    .CallStaticLongMethod = nullptr,
    .CallStaticLongMethodV = nullptr,
    .CallStaticLongMethodA = nullptr,
    .CallStaticFloatMethod = nullptr,
    .CallStaticFloatMethodV = nullptr,
    .CallStaticFloatMethodA = nullptr,
    .CallStaticDoubleMethod = nullptr,
    .CallStaticDoubleMethodV = nullptr,
    .CallStaticDoubleMethodA = nullptr,
    .CallStaticVoidMethod = subCallStaticVoidMethod,
    .CallStaticVoidMethodV = nullptr,
    .CallStaticVoidMethodA = nullptr,
    .GetStaticFieldID = subGetFieldID,
    .GetStaticObjectField = nullptr,
    .GetStaticBooleanField = nullptr,
    .GetStaticByteField = nullptr,
    .GetStaticCharField = nullptr,
    .GetStaticShortField = nullptr,
    .GetStaticIntField = nullptr,
    .GetStaticLongField = nullptr,
    .GetStaticFloatField = nullptr,
    .GetStaticDoubleField = nullptr,
    .SetStaticObjectField = nullptr,
    .SetStaticBooleanField = nullptr,
    .SetStaticByteField = nullptr,
    .SetStaticCharField = nullptr,
    .SetStaticShortField = nullptr,
    .SetStaticIntField = nullptr,
    .SetStaticLongField = nullptr,
    .SetStaticFloatField = nullptr,
    .SetStaticDoubleField = nullptr,
    .NewString = nullptr,
    .GetStringLength = nullptr,
    .GetStringChars = nullptr,
    .ReleaseStringChars = nullptr,
    .NewStringUTF = subNewStringUTF,
    .GetStringUTFLength = subGetStringUTFLength,
    .GetStringUTFChars = subGetStringUTFChars,
    .ReleaseStringUTFChars = subReleaseStringUTFChars,
    .GetArrayLength = subGetArrayLength,
    .NewObjectArray = subNewObjectArray,
    .GetObjectArrayElement = subGetObjectArrayElement,
    .SetObjectArrayElement = subSetObjectArrayElement,
    .NewBooleanArray = nullptr,
    .NewByteArray = subNewByteArray,
    .NewCharArray = nullptr,
    .NewShortArray = nullptr,
    .NewIntArray = subNewIntArray,
    .NewLongArray = nullptr,
    .NewFloatArray = nullptr,
    .NewDoubleArray = nullptr,
    .GetBooleanArrayElements = nullptr,
    .GetByteArrayElements = subGetByteArrayElements,
    .GetCharArrayElements = nullptr,
    .GetShortArrayElements = nullptr,
    .GetIntArrayElements = subGetIntArrayElements,
    .GetLongArrayElements = nullptr,
    .GetFloatArrayElements = nullptr,
    .GetDoubleArrayElements = nullptr,
    .ReleaseBooleanArrayElements = nullptr,
    .ReleaseByteArrayElements = subReleaseByteArrayElements,
    .ReleaseCharArrayElements = nullptr,
    .ReleaseShortArrayElements = nullptr,
    .ReleaseIntArrayElements = subReleaseIntArrayElements,
    .ReleaseLongArrayElements = nullptr,
    .ReleaseFloatArrayElements = nullptr,
    .ReleaseDoubleArrayElements = nullptr,
    .GetBooleanArrayRegion = nullptr,
    .GetByteArrayRegion = subGetByteArrayRegion,
    .GetCharArrayRegion = nullptr,
    .GetShortArrayRegion = nullptr,
    .GetIntArrayRegion = nullptr,
    .GetLongArrayRegion = nullptr,
    .GetFloatArrayRegion = nullptr,
    .GetDoubleArrayRegion = nullptr,
    .SetBooleanArrayRegion = nullptr,
    .SetByteArrayRegion = subSetByteArrayRegion,
    .SetCharArrayRegion = nullptr,
    .SetShortArrayRegion = nullptr,
    .SetIntArrayRegion = nullptr,
    .SetLongArrayRegion = nullptr,
    .SetFloatArrayRegion = nullptr,
    .SetDoubleArrayRegion = nullptr,
    .RegisterNatives = subRegisterNatives,
    .UnregisterNatives = subUnregisterNatives,
    .MonitorEnter = subMonitorEnter,
    .MonitorExit = subMonitorExit,
    .GetJavaVM = subGetJavaVM,
    .GetStringRegion = nullptr,
    .GetStringUTFRegion = nullptr,
    .GetPrimitiveArrayCritical = subGetPrimitiveArrayCritical,
    .ReleasePrimitiveArrayCritical = subReleasePrimitiveArrayCritical,
    .GetStringCritical = nullptr,
    .ReleaseStringCritical = nullptr,
    .NewWeakGlobalRef = nullptr,
    .DeleteWeakGlobalRef = nullptr,
    .ExceptionCheck = subExceptionCheck,
    .NewDirectByteBuffer = nullptr,
    .GetDirectBufferAddress = nullptr,
    .GetDirectBufferCapacity = nullptr,
    .GetObjectRefType = subGetObjectRefType,
};

jnidata_t substitute_env{&envbuf, &call_arena};

JNIEnv *substitute_jnienv() {
    g_substitute_env_ptr = reinterpret_cast<JNIEnv *>(&substitute_env);
    return g_substitute_env_ptr;
}

// ---------------------------------------------------------------------------
// RegisterNatives capture (modern libraries register their methods from
// JNI_OnLoad instead of exporting the JNI symbols). Port of Juggluco's
// libre2.cpp subRegisterNatives — the index walk is REPLACED by name matching:
//
// Owner report 2026-12-07: the RU LibreLink registers its natives in an order
// the fixed index walk never anticipated — isPatchSupported at [1],
// getDecryptedNorthStarPayload at [8], processScan outside the walked slots.
// The walk bound processScan to getTotalMemorySize and P1 to
// dpSetMaxAlgorithmVersion; calling those with mismatched signatures crashed
// with SIGBUS at a garbage PC (fault addr == an unaligned code address).
// Capture by NAME is robust to any order and any extra methods; the
// processScan/processStream variant is read from each signature's own
// parameter list ('Z' = the boolean(s) of the 2_10 shape; the old
// pre-info processStream lacks the ident/info/person "[B[BB[B" run).
// ---------------------------------------------------------------------------

AbbottFunctions abbott;

extern "C" jint subRegisterNatives(JNIEnv *, jclass, const JNINativeMethod *methods, jint nr) {
    for (int i = 0; i < nr; i++) {
        const JNINativeMethod &m = methods[i];
        LOGI("RegisterNatives[%d] %s %s", i, m.name, m.signature);
        if (strcmp(m.name, "initializeNative") == 0) {
            abbott.initializeNative = m.fnPtr;
        } else if (strcmp(m.name, "initialize") == 0) {
            abbott.initialize = m.fnPtr;
        } else if (strcmp(m.name, "getPatchTimeValues") == 0) {
            abbott.getPatchTimeValues = m.fnPtr;
        } else if (strcmp(m.name, "getProductFamily") == 0) {
            abbott.getProductFamily = m.fnPtr;
        } else if (strcmp(m.name, "getActivationCommand") == 0) {
            abbott.getActivationCommand = m.fnPtr;
        } else if (strcmp(m.name, "getActivationPayload") == 0) {
            abbott.getActivationPayload = m.fnPtr;
        } else if (strcmp(m.name, "getEnableStreamingPayload") == 0) {
            abbott.getEnableStreamingPayload = m.fnPtr;
        } else if (strcmp(m.name, "getStreamingUnlockPayload") == 0) {
            abbott.getStreamingUnlockPayload = m.fnPtr;
        } else if (strcmp(m.name, "getTotalMemorySize") == 0) {
            abbott.getTotalMemorySize = m.fnPtr;
        } else if (strcmp(m.name, "getNextRegionToRead") == 0) {
            abbott.getNextRegionToRead = m.fnPtr;
        } else if (strcmp(m.name, "processScan") == 0 ||
                   strcmp(m.name, "processScan2_7") == 0 ||
                   strcmp(m.name, "processScan2_10") == 0) {
            abbott.processScan = m.fnPtr;
            // 2_7 has no booleans; 2_10 has vitc + isstreaming (two 'Z').
            abbott.processScanHasStreaming = (strchr(m.signature, 'Z') != nullptr);
            LOGI("processScan variant: %s", abbott.processScanHasStreaming ? "2_10" : "2_7");
        } else if (strcmp(m.name, "processStream") == 0 ||
                   strcmp(m.name, "processStream2_7") == 0 ||
                   strcmp(m.name, "processStream2_10") == 0) {
            abbott.processStream = m.fnPtr;
            abbott.processStreamHasStreaming = (strchr(m.signature, 'Z') != nullptr);
            // The pre-info shape: no [B run between the 4 configurations and person.
            abbott.processStreamIsOld = (strstr(m.signature, "[B[BB[B") == nullptr);
            LOGI("processStream variant: %s%s",
                 abbott.processStreamHasStreaming ? "2_10" : "2_7",
                 abbott.processStreamIsOld ? " (old: no info)" : "");
        } else if (strcmp(m.name, "activationComplete") == 0) {
            abbott.activationComplete = m.fnPtr;
        } else if (strcmp(m.name, "dpSetMaxAlgorithmVersion") == 0) {
            abbott.dpSetMaxAlgorithmVersion = m.fnPtr;
        } else if (strcmp(m.name, "P1") == 0) {
            abbott.P1 = m.fnPtr;
        } else if (strcmp(m.name, "P2") == 0) {
            abbott.P2 = m.fnPtr;
        }
    }
    return 0;
}

} // namespace universalcgm::abbott
