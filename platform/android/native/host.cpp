// Android entry for a NIL program. The build renames the program's generated
// C main to nil_mobile_main, because a shared library has no process entry.
#include "ui_provider.hpp"

#include <android/log.h>
#include <jni.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

extern "C" int nil_mobile_main(int argc, char **argv);
namespace ny::game { bool bind_android(JavaVM *vm, JNIEnv *env); }

namespace {
JavaVM *machine;
jclass host;
std::thread reader;
std::once_flag finished;

// Forward whole lines, so a UTF-8 sequence is never split between two reads.
void forward(int input, jclass type, jmethodID emit) {
  JNIEnv *env = nullptr;
  if (machine->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
  const auto send = [&](const std::string &line) {
    __android_log_write(ANDROID_LOG_INFO, "nilapp", line.c_str());
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(line.size()));
    if (!bytes) { env->ExceptionClear(); return; }
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(line.size()),
                            reinterpret_cast<const jbyte *>(line.data()));
    env->CallStaticVoidMethod(type, emit, bytes);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(bytes);
  };
  std::string pending;
  char buffer[4096];
  for (ssize_t count; (count = read(input, buffer, sizeof buffer)) > 0;) {
    pending.append(buffer, static_cast<std::size_t>(count));
    for (std::size_t end; (end = pending.find('\n')) != std::string::npos;) {
      send(pending.substr(0, end + 1));
      pending.erase(0, end + 1);
    }
  }
  if (!pending.empty()) send(pending);
  close(input);
  machine->DetachCurrentThread();
}

// Closing both write ends lets the reader deliver everything and finish.
// freopen keeps the descriptors valid for anything that still prints.
void finish_output() {
  std::call_once(finished, [] {
    fflush(stdout);
    fflush(stderr);
    freopen("/dev/null", "w", stdout);
    freopen("/dev/null", "w", stderr);
    if (reader.joinable()) reader.join();
  });
}
} // namespace

// The build routes the program's and runtime's calls to exit here. Ending the
// process at once would lose a final error message and run destructors under
// Android's still running threads, so the activity decides how to end instead.
extern "C" [[noreturn]] void __wrap_exit(int code) {
  finish_output();
  JNIEnv *env = nullptr;
  if (machine->AttachCurrentThread(&env, nullptr) == JNI_OK) {
    if (env->ExceptionCheck()) env->ExceptionClear();
    const auto method = env->GetStaticMethodID(host, "finished", "(I)V");
    if (method) env->CallStaticVoidMethod(host, method, code);
    if (method && !env->ExceptionCheck()) for (;;) pause();
  }
  _exit(code);
}

// The runtime asks for SQLite by its Linux name. Android packages keep only
// libraries named lib*.so, so the one in the APK has the unversioned name.
extern "C" void *__real_dlopen(const char *name, int mode);
extern "C" void *__wrap_dlopen(const char *name, int mode) {
  return __real_dlopen(name && !strcmp(name, "libsqlite3.so.0") ? "libsqlite3.so" : name, mode);
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
  machine = vm;
  // Here, because only this thread is sure to find the application's classes.
  JNIEnv *env = nullptr;
  if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK || !ny::game::bind_android(vm, env)) return JNI_ERR;
  return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL
Java_software_exec_nilmobile_HostActivity_run(JNIEnv *env, jclass type, jstring directory,
                                              jobjectArray given, jclass ui) {
  // An app starts in "/", which it cannot write. Relative paths should land in
  // its private storage, as they land in the working directory on a desktop.
  if (const char *path = env->GetStringUTFChars(directory, nullptr)) {
    if (chdir(path) == 0) setenv("HOME", path, 1);
    const std::string data = std::string(path) + "/data"; // Apart from the unpacked assets.
    if (mkdir(data.c_str(), 0700) == 0 || errno == EEXIST) setenv("NIL_DATA_DIRECTORY", data.c_str(), 1);
    env->ReleaseStringUTFChars(directory, path);
  }
  host = static_cast<jclass>(env->NewGlobalRef(type));
  const jmethodID emit = env->GetStaticMethodID(type, "emit", "([B)V");
  if (!ny::ui::bind_android(machine, env, ui)) return 70; // A Java exception is pending.
  int ends[2];
  if (!emit || pipe(ends) != 0) return 70;
  dup2(ends[1], STDOUT_FILENO);
  dup2(ends[1], STDERR_FILENO);
  close(ends[1]);
  setvbuf(stdout, nullptr, _IOLBF, 0);
  reader = std::thread(forward, ends[0], host, emit);

  std::vector<std::string> values{"nilapp"};
  for (jsize index = 0; index < env->GetArrayLength(given); ++index) {
    const auto value = static_cast<jstring>(env->GetObjectArrayElement(given, index));
    if (const char *text = env->GetStringUTFChars(value, nullptr)) {
      values.emplace_back(text);
      env->ReleaseStringUTFChars(value, text);
    }
  }
  std::vector<char *> arguments;
  for (auto &value : values) arguments.push_back(&value[0]);
  arguments.push_back(nullptr);
  const int code = nil_mobile_main(static_cast<int>(values.size()), arguments.data());

  finish_output();
  return code;
}
