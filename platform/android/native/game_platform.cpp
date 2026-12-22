// nil.std.game on Android: the surface from Game.java with EGL and AAudio.
// Defines both functions of the archive's own platform layer, so the linker
// never loads that one.
#include "game_platform.hpp"

#include <EGL/egl.h>
#include <aaudio/AAudio.h>
#include <android/native_window_jni.h>
#include <dlfcn.h>
#include <jni.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <mutex>

namespace ny::game {
namespace {
JavaVM *machine;
jclass host;
jmethodID open_method, close_method, keep_screen_method;
#ifdef NIL_GAME_HAS_TEXT_INPUT
jmethodID text_input_method;
#endif
#ifdef NIL_GAME_HAS_CLIPBOARD
jmethodID write_clipboard_method, read_clipboard_method;

// A failed host call must not poison the program thread's next JNI call.
bool clipboard_error(JNIEnv *env) {
  if (!env->ExceptionCheck()) return false;
  env->ExceptionClear();
  return true;
}
#endif
constexpr std::size_t max_text_bytes = 16384;

// What the main thread hands to the program's thread.
std::mutex lock;
std::condition_variable changed;
std::vector<Input> waiting;
ANativeWindow *offered;
double offered_density = 1.0;
std::uint64_t offer; // counts the surfaces handed over

void push(Input input, bool motion = false) {
  std::lock_guard<std::mutex> guard(lock);
  // Only movement may be dropped when a program does not read its input.
  if (motion && waiting.size() >= 4096) return;
#ifdef NIL_GAME_HAS_CLIPBOARD
  // Consecutive preedits replace each other, but a key, tap or commit
  // between them must still observe the preview that preceded it.
  if (input.kind == Input::Kind::preedit && !waiting.empty() && waiting.back().kind == input.kind) {
    waiting.back() = std::move(input);
    return;
  }
#endif
  waiting.push_back(std::move(input));
  changed.notify_all();
}

JNIEnv *environment() {
  JNIEnv *env = nullptr;
  return machine && machine->AttachCurrentThread(&env, nullptr) == JNI_OK ? env : nullptr;
}

class AndroidPlatform final : public Platform {
public:
  ~AndroidPlatform() override {
    stop_sound();
    if (display_ != EGL_NO_DISPLAY) {
      eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
      drop_surface();
      if (context_ != EGL_NO_CONTEXT) eglDestroyContext(display_, context_);
    }
    if (auto *env = environment()) env->CallStaticVoidMethod(host, close_method);
  }

  bool open(const std::string &title, int width, int height, std::string &error) {
    display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    const EGLint common[] = {EGL_RENDERABLE_TYPE, 0x40, EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8,
                             EGL_BLUE_SIZE, 8, EGL_SAMPLE_BUFFERS, 1, EGL_SAMPLES, 4, EGL_NONE};
    const EGLint plain[] = {EGL_RENDERABLE_TYPE, 0x40, EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8,
                            EGL_BLUE_SIZE, 8, EGL_NONE};
    EGLint count = 0;
    if (!eglInitialize(display_, nullptr, nullptr) ||
        ((!eglChooseConfig(display_, common, &config_, 1, &count) || !count) &&
         (!eglChooseConfig(display_, plain, &config_, 1, &count) || !count)) || !create_context()) {
      error = "games need a graphics driver with OpenGL ES 3.0";
      return false;
    }
    auto *env = environment();
    jstring name = env ? env->NewStringUTF(title.c_str()) : nullptr;
    if (!name) { if (env) env->ExceptionClear(); error = "the window cannot be created"; return false; }
    { std::lock_guard<std::mutex> guard(lock); waiting.clear(); }
    env->CallStaticVoidMethod(host, open_method, name, jboolean(width > height));
    env->DeleteLocalRef(name);
    // Usually a few milliseconds; a program started in the background goes on
    // without a surface and gets one when the player opens it.
    std::unique_lock<std::mutex> guard(lock);
    changed.wait_for(guard, std::chrono::seconds(3), [] { return offered != nullptr; });
    return true;
  }

  void poll(std::vector<Input> &events, bool wait) override {
    // Only cross to the UI thread when the loop switches modes. A continuous
    // game can also wait while suspended and will re-enable this on return.
    if (waiting_for_input_ != wait) {
      if (auto *env = environment()) {
        env->CallStaticVoidMethod(host, keep_screen_method, jboolean(!wait));
        waiting_for_input_ = wait;
      }
    }
    {
      std::unique_lock<std::mutex> guard(lock);
      if (wait && waiting.empty()) changed.wait_for(guard, std::chrono::milliseconds(250));
      events.insert(events.end(), waiting.begin(), waiting.end());
      waiting.clear();
    }
    for (const auto &event : events) {
      if (event.kind == Input::Kind::suspend) { hidden_ = true; if (stream_) AAudioStream_requestPause(stream_); }
      if (event.kind == Input::Kind::resume) { hidden_ = false; if (stream_) AAudioStream_requestStart(stream_); }
    }
    // Headphones came or went: continue on the device of this moment.
    if (broken_.exchange(false) && mixer_) { close_stream(); open_stream(); }
  }

  bool surface(int &width, int &height, bool &recreated) override {
    ANativeWindow *window = nullptr;
    {
      std::lock_guard<std::mutex> guard(lock);
      if (seen_ != offer) {
        seen_ = offer; window = offered;
        if (window) {
          ANativeWindow_acquire(window);
          density_ = offered_density;
        }
        fresh_ = true;
      }
    }
    if (fresh_) {
      fresh_ = false;
      retried_loss_ = false;
      eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
      drop_surface();
      window_ = window;
      if (window_) surface_ = eglCreateWindowSurface(display_, config_, window_, nullptr);
    }
    if (surface_ == EGL_NO_SURFACE) return false;
    if (lost_ || !eglMakeCurrent(display_, surface_, surface_, context_)) {
      if (!lost_ && eglGetError() != EGL_CONTEXT_LOST) return false;
      // The driver dropped everything, as some do in the background.
      if (context_ != EGL_NO_CONTEXT) eglDestroyContext(display_, context_);
      recreated = true;
      // Keep recovery pending if EGL is not ready until a later lifecycle event.
      lost_ = !create_context() || !eglMakeCurrent(display_, surface_, surface_, context_);
      if (lost_) { request_recovery(); return false; }
    }
    EGLint wide = 0, high = 0;
    eglQuerySurface(display_, surface_, EGL_WIDTH, &wide); eglQuerySurface(display_, surface_, EGL_HEIGHT, &high);
    width = wide; height = high;
    return true;
  }
#ifdef NIL_GAME_HAS_DENSITY
  double density() override { return density_; }
#endif
#ifdef NIL_GAME_HAS_TEXT_INPUT
  void text_input(bool enabled) override {
    if (auto *env = environment()) env->CallStaticVoidMethod(host, text_input_method, jboolean(enabled));
  }
#endif
#ifdef NIL_GAME_HAS_CLIPBOARD
  bool write_clipboard(const std::string &text) override {
    if (hidden_ || text.size() > max_text_bytes) return false;
    auto *env = environment();
    if (!env) return false;
    auto length = static_cast<jsize>(text.size());
    auto bytes = env->NewByteArray(length);
    if (clipboard_error(env) || !bytes) return false;
    if (length) env->SetByteArrayRegion(bytes, 0, length, reinterpret_cast<const jbyte *>(text.data()));
    const bool ok = !clipboard_error(env) && env->CallStaticBooleanMethod(host, write_clipboard_method, bytes);
    env->DeleteLocalRef(bytes);
    return !clipboard_error(env) && ok;
  }

  bool read_clipboard(std::string &text) override {
    text.clear();
    if (hidden_) return false;
    auto *env = environment();
    if (!env) return false;
    auto bytes = static_cast<jbyteArray>(env->CallStaticObjectMethod(host, read_clipboard_method));
    if (clipboard_error(env) || !bytes) return false;
    const auto length = env->GetArrayLength(bytes);
    bool ok = !clipboard_error(env) && length >= 0 && static_cast<std::size_t>(length) <= max_text_bytes;
    if (ok && length) {
      text.resize(static_cast<std::size_t>(length));
      env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte *>(text.data()));
      if (clipboard_error(env)) { text.clear(); ok = false; }
    }
    env->DeleteLocalRef(bytes);
    return ok;
  }
#endif
  void present() override {
    if (eglSwapBuffers(display_, surface_)) {
      retried_loss_ = false;
      return;
    }
    lost_ = eglGetError() == EGL_CONTEXT_LOST;
    if (lost_) request_recovery();
  }
  void *function(const char *name) override {
    if (auto *found = reinterpret_cast<void *>(eglGetProcAddress(name))) return found;
    static void *library = dlopen("libGLESv3.so", RTLD_NOW);
    return library ? dlsym(library, name) : nullptr;
  }
  bool embedded() const override { return true; }

  bool start_sound(Mixer mixer, void *context) override { mixer_ = mixer; mix_context_ = context; return open_stream(); }
  void stop_sound() override { mixer_ = nullptr; close_stream(); }

private:
  void request_recovery() {
#ifdef NIL_GAME_HAS_REDRAW
    // A sleeping canvas needs one more frame to restore a lost context. If
    // EGL keeps failing, wait for input or a new surface instead of spinning.
    if (!retried_loss_) {
      retried_loss_ = true;
      push({Input::Kind::redraw});
    }
#endif
  }
  bool create_context() {
    const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    context_ = eglCreateContext(display_, config_, EGL_NO_CONTEXT, version);
    return context_ != EGL_NO_CONTEXT;
  }
  void drop_surface() {
    if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_, surface_);
    surface_ = EGL_NO_SURFACE;
    if (window_) ANativeWindow_release(window_);
    window_ = nullptr;
  }
  bool open_stream() {
    AAudioStreamBuilder *builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return false;
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setSampleRate(builder, 48000);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setDataCallback(builder, [](AAudioStream *, void *self, void *samples, int32_t frames) -> aaudio_data_callback_result_t {
      auto *platform = static_cast<AndroidPlatform *>(self);
      platform->active_mixer_(platform->mix_context_, static_cast<float *>(samples), std::size_t(frames));
      return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }, this);
    AAudioStreamBuilder_setErrorCallback(builder, [](AAudioStream *, void *self, aaudio_result_t) {
      static_cast<AndroidPlatform *>(self)->broken_ = true;
    }, this);
    active_mixer_ = mixer_;
    const bool opened = AAudioStreamBuilder_openStream(builder, &stream_) == AAUDIO_OK;
    AAudioStreamBuilder_delete(builder);
    if (!opened) { stream_ = nullptr; return false; }
    // Two bursts: the least that survives an occasional late callback.
    AAudioStream_setBufferSizeInFrames(stream_, AAudioStream_getFramesPerBurst(stream_) * 2);
    return hidden_ || AAudioStream_requestStart(stream_) == AAUDIO_OK;
  }
  void close_stream() {
    if (!stream_) return;
    // Closing while the stop is under way is a race inside Android 10 and 11.
    aaudio_stream_state_t state = AAUDIO_STREAM_STATE_STOPPING;
    if (AAudioStream_requestStop(stream_) == AAUDIO_OK)
      AAudioStream_waitForStateChange(stream_, AAUDIO_STREAM_STATE_STOPPING, &state, 200'000'000);
    AAudioStream_close(stream_); // Returns once no callback can run.
    stream_ = nullptr;
  }

  EGLDisplay display_ = EGL_NO_DISPLAY;
  EGLConfig config_ = nullptr;
  EGLContext context_ = EGL_NO_CONTEXT;
  EGLSurface surface_ = EGL_NO_SURFACE;
  ANativeWindow *window_ = nullptr;
  double density_ = 1.0;
  std::uint64_t seen_ = 0;
  bool fresh_ = false, lost_ = false, retried_loss_ = false, hidden_ = false;
  bool waiting_for_input_ = false;
  AAudioStream *stream_ = nullptr;
  Mixer mixer_ = nullptr, active_mixer_ = nullptr;
  void *mix_context_ = nullptr;
  std::atomic<bool> broken_{false};
};
} // namespace

bool bind_android(JavaVM *vm, JNIEnv *env) {
  machine = vm;
  const jclass type = env->FindClass("software/exec/nilmobile/Game");
  if (!type) return false;
  host = static_cast<jclass>(env->NewGlobalRef(type));
  open_method = env->GetStaticMethodID(host, "open", "(Ljava/lang/String;Z)V");
  close_method = env->GetStaticMethodID(host, "close", "()V");
  keep_screen_method = env->GetStaticMethodID(host, "keepScreenOn", "(Z)V");
#ifdef NIL_GAME_HAS_TEXT_INPUT
  text_input_method = env->GetStaticMethodID(host, "textInput", "(Z)V");
  if (!text_input_method) return false;
#endif
#ifdef NIL_GAME_HAS_CLIPBOARD
  write_clipboard_method = env->GetStaticMethodID(host, "writeClipboard", "([B)Z");
  if (!write_clipboard_method) return false;
  read_clipboard_method = env->GetStaticMethodID(host, "readClipboard", "()[B");
  if (!read_clipboard_method) return false;
#endif
  return open_method && close_method && keep_screen_method;
}

bool platform_available() { return host != nullptr; }
std::unique_ptr<Platform> open_platform(const std::string &title, int width, int height, std::string &error) {
  auto platform = std::make_unique<AndroidPlatform>();
  if (!platform->open(title, width, height, error)) return nullptr;
  return platform;
}
} // namespace ny::game

using ny::game::Input;

extern "C" JNIEXPORT void JNICALL Java_software_exec_nilmobile_Game_surface(JNIEnv *env, jclass, jobject surface, jfloat density) {
  std::lock_guard<std::mutex> guard(ny::game::lock);
  // The program's thread may still hold the old surface. It is reference
  // counted, so drawing on it until the next frame fails without harm.
  if (ny::game::offered) ANativeWindow_release(ny::game::offered);
  ny::game::offered = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
  ny::game::offered_density = density > 0 ? density : 1.0;
  ++ny::game::offer;
#ifdef NIL_GAME_HAS_REDRAW
  // The renderer might not enter poll() until after this notification. Keep
  // one wakeup for consecutive surface changes, even on a resize in place.
  auto &events = ny::game::waiting;
  if (events.empty() || events.back().kind != Input::Kind::redraw)
    events.push_back({Input::Kind::redraw});
#endif
  ny::game::changed.notify_all();
}

extern "C" JNIEXPORT void JNICALL Java_software_exec_nilmobile_Game_pointer(JNIEnv *, jclass, jint id, jfloat x, jfloat y,
                                                                         jboolean down, jboolean motion) {
  Input input;
  input.kind = Input::Kind::pointer; input.id = id; input.x = x; input.y = y; input.down = down;
  ny::game::push(std::move(input), motion);
}

extern "C" JNIEXPORT void JNICALL Java_software_exec_nilmobile_Game_key(JNIEnv *env, jclass, jstring name, jboolean down) {
  Input input;
  if (const char *text = env->GetStringUTFChars(name, nullptr)) { input.name = text; env->ReleaseStringUTFChars(name, text); }
  input.down = down;
  ny::game::push(std::move(input));
}

// Java has already encoded the text as standard UTF-8. JNI's modified UTF-8
// encodes supplementary characters as two surrogate sequences instead.
#ifdef NIL_GAME_HAS_TEXT_INPUT
static void push_text(JNIEnv *env, jbyteArray bytes, Input::Kind kind) {
  const auto length = env->GetArrayLength(bytes);
  if (length < 0 || static_cast<std::size_t>(length) > ny::game::max_text_bytes ||
      (length == 0 && kind == Input::Kind::text)) return;
  Input input{kind};
  input.name.resize(static_cast<std::size_t>(length));
  if (length) env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte *>(input.name.data()));
  if (!env->ExceptionCheck()) ny::game::push(std::move(input));
}
#endif

extern "C" JNIEXPORT void JNICALL Java_software_exec_nilmobile_Game_commit(JNIEnv *env, jclass, jbyteArray bytes) {
#ifdef NIL_GAME_HAS_TEXT_INPUT
  push_text(env, bytes, Input::Kind::text);
#else
  (void)env; (void)bytes;
#endif
}

extern "C" JNIEXPORT void JNICALL Java_software_exec_nilmobile_Game_preedit(JNIEnv *env, jclass, jbyteArray bytes) {
#ifdef NIL_GAME_HAS_CLIPBOARD
  push_text(env, bytes, Input::Kind::preedit);
#else
  (void)env; (void)bytes;
#endif
}

extern "C" JNIEXPORT void JNICALL Java_software_exec_nilmobile_Game_scroll(JNIEnv *, jclass, jfloat x, jfloat y, jfloat lines) {
#ifdef NIL_GAME_HAS_TEXT_INPUT
  Input input{Input::Kind::scroll};
  input.x = x; input.y = y; input.lines = lines;
  ny::game::push(std::move(input));
#else
  (void)x; (void)y; (void)lines;
#endif
}

extern "C" JNIEXPORT void JNICALL Java_software_exec_nilmobile_Game_signal(JNIEnv *, jclass, jint kind) {
  const Input::Kind kinds[] = {Input::Kind::cancel, Input::Kind::close, Input::Kind::suspend, Input::Kind::resume};
  if (kind < 0 || kind > 3) return;
  Input input;
  input.kind = kinds[kind];
  ny::game::push(std::move(input));
}
