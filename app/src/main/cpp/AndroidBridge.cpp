#include "GlassLedger.h"
#include "GlassPipelines.h"
#include "SceneMetrics.h"
#include "Platform/Android/Internal/AndroidGraphicsBridge.h"
#include "UiUiAndroidHost.h"
#include "Vulkan/LayerRenderer.h"
#include <algorithm>
#include <android/native_window_jni.h>
#include <array>
#include <cmath>
#include <jni.h>
#include <memory>
#include <string>
#include <utility>

namespace {
using namespace ledger;
using uiui::android::currentJNIEnv;

// JNI's modified UTF-8 encodes supplementary characters as two surrogate
// sequences. UiUi and Typeset expect standard UTF-8, including in CJK notes.
std::string stringFrom(JNIEnv *env, jstring text) {
    if (!text)
        return {};
    const auto size = env->GetStringLength(text);
    if (size == 0)
        return {};
    std::string result;
    result.reserve(size * 3);
    const auto *data = env->GetStringChars(text, nullptr);
    if (!data)
        return {};
    auto continuation = [&](unsigned c) { result.push_back(char(0x80 | (c & 63))); };
    for (jsize i = 0; i < size; ++i) {
        unsigned c = data[i];
        if (c >= 0xd800 && c <= 0xdfff) {
            if (c < 0xdc00 && i + 1 < size && data[i + 1] >= 0xdc00 && data[i + 1] <= 0xdfff) {
                c = 0x10000 + ((c - 0xd800) << 10) + data[++i] - 0xdc00;
            } else
                c = 0xfffd;
        }
        if (c < 128) {
            result.push_back(char(c));
            continue;
        }
        if (c < 0x800)
            result.push_back(char(0xc0 | (c >> 6)));
        else {
            if (c < 0x10000)
                result.push_back(char(0xe0 | (c >> 12)));
            else {
                result.push_back(char(0xf0 | (c >> 18)));
                continuation(c >> 12);
            }
            continuation(c >> 6);
        }
        continuation(c);
    }
    env->ReleaseStringChars(text, data);
    return result;
}

// Row keys are supplied by Kotlin, not user-visible text. Handle non-ASCII
// keys too without asking NewStringUTF to decode a four-byte scalar.
jstring javaString(JNIEnv *env, const std::string &s) {
    if (std::all_of(s.begin(), s.end(), [](unsigned char c) { return c > 0 && c < 128; }))
        return env->NewStringUTF(s.c_str());
    std::vector<jchar> result;
    result.reserve(s.size());
    for (size_t i = 0; i < s.size();) {
        unsigned c = static_cast<unsigned char>(s[i++]);
        unsigned n = c < 128 ? 0 : c < 224 ? 1 : c < 240 ? 2 : 3;
        if (n)
            c &= (0x3f >> n);
        while (n && i < s.size()) {
            c = (c << 6) | (s[i++] & 63);
            --n;
        }
        if (n || c >= 0x110000)
            c = 0xfffd;
        if (c > 0xffff) {
            c -= 0x10000;
            result.push_back(0xd800 + (c >> 10));
            c = 0xdc00 + (c & 1023);
        }
        result.push_back(static_cast<jchar>(c));
    }
    return env->NewString(result.data(), static_cast<jsize>(result.size()));
}

Row readRow(JNIEnv *env, jobjectArray input) {
    if (!input)
        return {};
    const auto n = env->GetArrayLength(input);
    auto field = [&](int i) -> std::string {
        if (i >= n)
            return {};
        const auto value = static_cast<jstring>(env->GetObjectArrayElement(input, i));
        auto text = stringFrom(env, value);
        env->DeleteLocalRef(value);
        return text;
    };
    Row result{field(0), field(1), field(2), field(3), field(4), field(5), field(6), field(7), field(8), {}};
    for (int i = 9; i < n; ++i)
        result.extras.push_back(field(i));
    return result;
}

std::array<jint, 4> pixels(ipr::Rect r, double scale) {
    return {jint(std::lround(r.origin.x * scale)), jint(std::lround(r.origin.y * scale)),
            jint(std::lround(r.size.width * scale)), jint(std::lround(r.size.height * scale))};
}

struct Callbacks {
    jobject bridge, view;
    jmethodID schedule, impact, status, indicator, pointer, action, path, failure;
    double scale = 1;

    Callbacks(JNIEnv *env, jobject owner, jobject hostView)
        : bridge(env->NewGlobalRef(owner)), view(env->NewGlobalRef(hostView)) {
        auto hostClass = env->GetObjectClass(view);
        schedule = env->GetMethodID(hostClass, "scheduleFrame", "()V");
        impact = env->GetMethodID(hostClass, "performUiUiHaptic", "(ID)V");
        status = env->GetMethodID(hostClass, "onStatusBarStyleFromNative", "(I)V");
        indicator = env->GetMethodID(hostClass, "onHomeIndicatorAutoHiddenFromNative", "(Z)V");
        pointer = env->GetMethodID(hostClass, "setDrawsPointer", "(Z)V");
        env->DeleteLocalRef(hostClass);
        auto ownerClass = env->GetObjectClass(bridge);
        action = env->GetMethodID(ownerClass, "onEvent", "(Ljava/lang/String;Ljava/lang/String;FFFFJ)V");
        path = env->GetMethodID(ownerClass, "glyph", "(Ljava/lang/String;)Ljava/lang/String;");
        failure = env->GetMethodID(ownerClass, "onSurfaceFailure", "()V");
        env->DeleteLocalRef(ownerClass);
    }
    ~Callbacks() {
        if (auto *env = currentJNIEnv()) {
            env->DeleteGlobalRef(view);
            env->DeleteGlobalRef(bridge);
        }
    }

    template <typename... Args> void notify(jmethodID method, Args... args) const {
        if (auto *env = currentJNIEnv(); env && !env->ExceptionCheck())
            env->CallVoidMethod(view, method, args...);
    }

    void emit(const Node &node) const {
        if (auto *env = currentJNIEnv(); env && !env->ExceptionCheck()) {
            auto key = javaString(env, node.key);
            auto value = javaString(env, node.value);
            const auto p = pixels(node.bounds, scale);
            env->CallVoidMethod(bridge, action, key, value, jfloat(p[0]), jfloat(p[1]), jfloat(p[2]),
                                jfloat(p[3]), jlong(node.selectionId));
            env->DeleteLocalRef(key);
            env->DeleteLocalRef(value);
        }
    }

    std::string lookup(const std::string &name) const {
        auto *env = currentJNIEnv();
        if (!env || env->ExceptionCheck())
            return {};
        auto arg = javaString(env, name);
        auto text = static_cast<jstring>(env->CallObjectMethod(bridge, path, arg));
        env->DeleteLocalRef(arg);
        auto result = stringFrom(env, text);
        env->DeleteLocalRef(text);
        return result;
    }
};

// One session per Activity. The host may retain a scene or animate a dismissed
// controller after the Java surface goes away. Their callbacks own no Activity.
struct Session {
    std::shared_ptr<Callbacks> callbacks;
    std::unique_ptr<GlassLedger> ledger;
    std::shared_ptr<uiui::AndroidHost> host;
    uiui::EdgeInsets safe{};
    double radius = 0;
    std::optional<bool> dark;
    bool systemDark = false, rtl = false, failed = false;

    bool start(JNIEnv *env, jobject owner, jobject view) {
        callbacks = std::make_shared<Callbacks>(env, owner, view);
        if (env->ExceptionCheck())
            return false;
        std::weak_ptr<Callbacks> weak = callbacks;
        ledger = std::make_unique<GlassLedger>(
            [weak](const Node &event) {
                if (auto c = weak.lock())
                    c->emit(event);
            },
            [weak](const std::string &name) {
                if (auto c = weak.lock())
                    return c->lookup(name);
                return std::string{};
            });
        host = uiui::AndroidHost::create({}, nullptr, [this] { return ledger->root(); });
        if (!host)
            return false;
        host->setWakeCallback([weak] {
            if (auto c = weak.lock())
                c->notify(c->schedule);
        });
        host->setHapticCallback([weak](int kind, double strength) {
            if (auto c = weak.lock())
                c->notify(c->impact, kind, strength);
        });
        host->setStatusBarStyleCallback([weak](uiui::StatusBarStyle style) {
            if (auto c = weak.lock())
                c->notify(c->status, static_cast<jint>(style));
        });
        host->setHomeIndicatorAutoHiddenCallback([weak](bool hidden) {
            if (auto c = weak.lock())
                c->notify(c->indicator, jboolean(hidden));
        });
        std::weak_ptr<uiui::WindowScene> scene = host->windowScene();
        host->windowScene()->setDrawnPointerRequestHandler([weak, scene](bool draws) {
            if (auto c = weak.lock())
                c->notify(c->pointer, jboolean(draws));
            if (auto s = scene.lock())
                s->setDrawsPointer(draws);
        });
        return true;
    }

    void environment() {
        host->updateEnvironment(callbacks->scale, dark.value_or(systemDark), rtl, safe, radius);
    }

    void fail(JNIEnv *env) {
        if (failed)
            return;
        failed = true;
        if (!env->ExceptionCheck())
            env->CallVoidMethod(callbacks->bridge, callbacks->failure);
    }
};

template <typename Action> void run(JNIEnv *env, jlong handle, Action action) {
    auto *session = reinterpret_cast<Session *>(handle);
    if (!session || session->failed)
        return;
    try {
        action(*session);
    } catch (...) {
        // Never export exception details that could include a user's private ledger.
        session->fail(env);
    }
}

} // namespace

#define BRIDGE(name) Java_com_RichardLiu_notionaccounting_GlassBridge_##name
extern "C" {
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;
    jclass graphics = env->FindClass("me/ktiays/uiui/AndroidPlatformGraphics");
    if (!graphics)
        return JNI_ERR;
    uiui::android::setJavaGraphicsBridge(vm, graphics);
    env->DeleteLocalRef(graphics);
    return JNI_VERSION_1_6;
}

JNIEXPORT jlong JNICALL BRIDGE(create)(JNIEnv *env, jobject owner, jobject view) {
    try {
        auto session = std::make_unique<Session>();
        if (!session->start(env, owner, view))
            return 0;
        return reinterpret_cast<jlong>(session.release());
    } catch (...) {
        return 0;
    }
}

// The device already exists here, but no surface or pipelines have been prepared yet.
JNIEXPORT jboolean JNICALL BRIDGE(restorePipelines)(JNIEnv *env, jobject, jlong handle, jbyteArray bytes) {
    auto *session = reinterpret_cast<Session *>(handle);
    try {
        return session && pipelines::restore(*session->host->device(), env, bytes);
    } catch (...) {
        return false;
    }
}

JNIEXPORT jbyteArray JNICALL BRIDGE(snapshotPipelines)(JNIEnv *env, jobject, jlong handle) {
    auto *session = reinterpret_cast<Session *>(handle);
    try {
        return session ? pipelines::snapshot(*session->host->device(), env) : nullptr;
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT void JNICALL BRIDGE(destroy)(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Session *>(handle);
}

JNIEXPORT void JNICALL BRIDGE(trim)(JNIEnv *env, jobject, jlong handle) {
    run(env, handle, [](Session &s) {
        s.ledger->trimMemory();
        s.host->trimMemory();
    });
}

JNIEXPORT void JNICALL BRIDGE(update)(JNIEnv *env, jobject, jlong handle, jobjectArray rows, jboolean dark,
                                      jfloat font, jboolean reduce, jboolean contrast, jlong selectionThrough) {
    run(env, handle, [&](Session &s) {
        if (!rows)
            return;
        const auto n = env->GetArrayLength(rows);
        if (n < 1)
            return;
        Page page;
        page.dark = dark;
        page.reduceMotion = reduce;
        page.highContrast = contrast;
        page.scale = std::clamp(double(font), 0.85, 2.5);
        page.rows.reserve(n - 1);
        std::vector<Page> covered;
        for (int i = 0; i < n; ++i) {
            auto input = static_cast<jobjectArray>(env->GetObjectArrayElement(rows, i));
            auto row = readRow(env, input);
            env->DeleteLocalRef(input);
            if (i == 0 || row.kind == "page") {
                if (i > 0) {
                    covered.push_back(std::move(page));
                    page = Page{};
                    page.dark = dark;
                    page.reduceMotion = reduce;
                    page.highContrast = contrast;
                    page.scale = std::clamp(double(font), 0.85, 2.5);
                }
                page.selectionThrough = selectionThrough;
                page.header = std::move(row);
            } else {
                page.rows.emplace_back(std::move(row));
            }
        }
        if (s.dark != page.dark) {
            s.dark = page.dark;
            s.environment();
        }
        s.ledger->update(std::move(page), std::move(covered));
        s.callbacks->notify(s.callbacks->schedule);
    });
}

JNIEXPORT jobjectArray JNICALL BRIDGE(nodes)(JNIEnv *env, jobject, jlong handle) {
    auto strings = env->FindClass("[Ljava/lang/String;");
    auto string = env->FindClass("java/lang/String");
    jobjectArray output = nullptr;
    run(env, handle, [&](Session &s) {
        const auto nodes = s.ledger->nodes();
        output = env->NewObjectArray(static_cast<jsize>(nodes.size()), strings, nullptr);
        int i = 0;
        for (const auto &node : nodes) {
            const auto p = pixels(node.bounds, s.callbacks->scale);
            auto row = env->NewObjectArray(6, string, nullptr);
            auto put = [&](int index, const std::string &value) {
                auto item = javaString(env, value);
                env->SetObjectArrayElement(row, index, item);
                env->DeleteLocalRef(item);
            };
            put(0, node.key);
            put(1, node.value);
            for (int j = 0; j < 4; ++j)
                put(j + 2, std::to_string(p[j]));
            env->SetObjectArrayElement(output, i++, row);
            env->DeleteLocalRef(row);
        }
    });
    return output ? output : env->NewObjectArray(0, strings, nullptr);
}

JNIEXPORT jintArray JNICALL BRIDGE(textRect)(JNIEnv *env, jobject, jlong handle, jstring key) {
    jintArray output = nullptr;
    run(env, handle, [&](Session &s) {
        if (auto r = s.ledger->textRect(stringFrom(env, key))) {
            const auto p = pixels(*r, s.callbacks->scale);
            output = env->NewIntArray(4);
            env->SetIntArrayRegion(output, 0, 4, p.data());
        }
    });
    return output ? output : env->NewIntArray(0);
}

JNIEXPORT void JNICALL BRIDGE(focus)(JNIEnv *env, jobject, jlong handle, jstring key) {
    run(env, handle, [&](Session &s) {
        s.ledger->focus(stringFrom(env, key));
        s.callbacks->notify(s.callbacks->schedule);
    });
}

JNIEXPORT void JNICALL BRIDGE(activateCommand)(JNIEnv *env, jobject, jlong handle, jstring key) {
    run(env, handle, [&](Session &s) { s.ledger->activateCommand(stringFrom(env, key)); });
}

JNIEXPORT jboolean JNICALL BRIDGE(scroll)(JNIEnv *env, jobject, jlong handle, jboolean forward) {
    bool handled = false;
    run(env, handle, [&](Session &s) { handled = s.ledger->scroll(forward); });
    return handled;
}

JNIEXPORT void JNICALL BRIDGE(onAttachSurface)(JNIEnv *env, jobject, jlong handle, jobject surface,
                                               jint width, jint height) {
    run(env, handle, [&](Session &s) {
        std::unique_ptr<ANativeWindow, decltype(&ANativeWindow_release)> window(
            ANativeWindow_fromSurface(env, surface), &ANativeWindow_release);
        if (!window || !s.host->attachSurface(window.get(), width, height))
            s.fail(env);
    });
}

JNIEXPORT void JNICALL BRIDGE(onResizeSurface)(JNIEnv *env, jobject, jlong handle, jint width, jint height) {
    run(env, handle, [&](Session &s) { s.host->resizeSurface(width, height); });
}

JNIEXPORT void JNICALL BRIDGE(onDetachSurface)(JNIEnv *env, jobject, jlong handle) {
    run(env, handle, [](Session &s) {
        s.ledger->predictiveBack(GlassLedger::BackPhase::Cancel);
        s.host->cancelAllInput();
        s.host->detachSurface();
    });
}

JNIEXPORT jboolean JNICALL BRIDGE(tick)(JNIEnv *env, jobject, jlong handle, jdouble time, jlongArray metrics) {
    bool more = false;
    run(env, handle, [&](Session &s) {
        if (!metrics) {
            const bool pending = s.ledger->reconcile();
            more = s.host->tick(time) || pending;
            return;
        }
        SceneMetrics stats;
        SceneMetrics::Scope capture(&stats);
        const auto start = SceneMetrics::Clock::now();
        const bool pending = s.ledger->reconcile();
        const auto *renderer = s.host->renderer();
        const auto submitted = renderer->submittedFrameCount();
        const auto hostStart = SceneMetrics::Clock::now();
        more = s.host->tick(time) || pending;
        const auto hostUs = SceneMetrics::elapsed(hostStart);
        const auto reconcileUs = std::chrono::duration_cast<std::chrono::microseconds>(hostStart - start).count();
        // One reusable primitive array per Android window. See GlassTrace.nativeFrame.
        jlong values[29] = {reconcileUs, hostUs, s.ledger->hasPendingPage(), pending,
                            stats.layoutUs, stats.planUs, stats.layouts, stats.measured,
                            stats.reused, stats.mounts, stats.unmounts, stats.cachedGroups, stats.backdrop,
                            stats.bindUs, stats.mountUs, stats.unmountUs};
        // UiUi can tick just to advance a transition or poll a fence. Never
        // attribute the previous Vulkan frame's timings to a no-draw tick.
        if (renderer->submittedFrameCount() != submitted) {
            const auto us = [](double ms) { return static_cast<jlong>(std::lround(ms * 1000)); };
            values[16] = static_cast<jlong>(renderer->submittedFrameCount());
            values[17] = us(renderer->lastAcquireMS());
            values[18] = us(renderer->lastSubmitMS());
            values[19] = us(renderer->lastPresentMS());
            if (renderer->recordsFrameMetrics()) {
                const auto &frame = renderer->frameMetrics();
                values[20] = static_cast<jlong>(frame.sequence);
                values[21] = us(frame.analysisMS);
                values[22] = us(frame.resourcesMS);
                values[23] = us(frame.atlasMS);
                values[24] = us(frame.composeMS);
                values[25] = us(frame.finalEncodeMS);
                values[26] = static_cast<jlong>(frame.atlasRasterAttempts);
                values[27] = static_cast<jlong>(frame.atlasRasterPixels);
                values[28] = static_cast<jlong>(frame.poolAllocations);
            }
        }
        if (env->GetArrayLength(metrics) == static_cast<jsize>(std::size(values)))
            env->SetLongArrayRegion(metrics, 0, std::size(values), values);
    });
    return more;
}

JNIEXPORT void JNICALL BRIDGE(environment)(JNIEnv *env, jobject, jlong handle, jdouble scale, jboolean dark,
                                           jboolean rtl, jdouble top, jdouble left, jdouble bottom,
                                           jdouble right, jdouble radius) {
    run(env, handle, [&](Session &s) {
        s.callbacks->scale = scale > 0 ? scale : 1;
        s.systemDark = dark;
        s.rtl = rtl;
        s.safe = {top, left, bottom, right};
        s.radius = radius;
        s.environment();
    });
}

JNIEXPORT jboolean JNICALL BRIDGE(predictiveBack)(JNIEnv *env, jobject, jlong handle, jint phase,
                                                  jfloat progress, jint edge) {
    using Phase = GlassLedger::BackPhase;
    if (phase < static_cast<int>(Phase::Start) || phase > static_cast<int>(Phase::Commit))
        return false;
    bool handled = false;
    run(env, handle, [&](Session &s) {
        const auto event = static_cast<Phase>(phase);
        if (event == Phase::Start)
            s.host->cancelAllInput();
        handled = s.ledger->predictiveBack(event, progress, edge == 1);
    });
    return handled;
}

JNIEXPORT void JNICALL BRIDGE(onPointerEvent)(JNIEnv *env, jobject, jlong handle, jint phase, jint id,
                                              jint kind, jdouble x, jdouble y, jdouble pressure, jint buttons,
                                              jint modifiers, jdouble time) {
    if (phase < 0 || phase > 3)
        return;
    run(env, handle, [&](Session &s) {
        if (s.ledger->hasPredictiveBack())
            return;
        auto pointer = kind == 1   ? uiui::PointerKind::Touch
                       : kind == 2 ? uiui::PointerKind::Pen
                                   : uiui::PointerKind::Mouse;
        s.host->pointerEvent(static_cast<uiui::PointerPhase>(phase), id, pointer, {x, y}, pressure, buttons,
                             modifiers, time);
        s.ledger->didDispatchPointer();
    });
}

JNIEXPORT void JNICALL BRIDGE(onHoverEvent)(JNIEnv *env, jobject, jlong handle, jdouble x, jdouble y,
                                            jboolean exited, jint modifiers, jdouble time) {
    run(env, handle, [&](Session &s) { s.host->hoverEvent({x, y}, exited, modifiers, time); });
}

JNIEXPORT void JNICALL BRIDGE(onScrollWheelEvent)(JNIEnv *env, jobject, jlong handle, jdouble x, jdouble y,
                                                  jdouble dx, jdouble dy, jint modifiers, jdouble time) {
    run(env, handle, [&](Session &s) { s.host->scrollWheelEvent({x, y}, {dx, dy}, modifiers, time); });
}
} // extern "C"
