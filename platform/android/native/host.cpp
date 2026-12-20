// Android entry for a NIL program. The build renames the program's generated
// C main to nil_mobile_main, because a shared library has no process entry.
#include <android/log.h>
#include <jni.h>
#include <unistd.h>

#include <cstdio>
#include <cstdlib>
#include <string>
#include <thread>

extern "C" int nil_mobile_main(int argc, char **argv);

namespace {
JavaVM *machine;

// Forward whole lines, so a UTF-8 sequence is never split between two reads.
void forward(int input, jclass host, jmethodID emit) {
  JNIEnv *env = nullptr;
  if (machine->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
  const auto send = [&](const std::string &line) {
    __android_log_write(ANDROID_LOG_INFO, "nil", line.c_str());
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(line.size()));
    if (!bytes) { env->ExceptionClear(); return; }
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(line.size()),
                            reinterpret_cast<const jbyte *>(line.data()));
    env->CallStaticVoidMethod(host, emit, bytes);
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
} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
  machine = vm;
  return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL
Java_software_exec_nilmobile_HostActivity_run(JNIEnv *env, jclass type, jstring directory) {
  // An app starts in "/", which it cannot write. Relative paths should land in
  // its private storage, as they land in the working directory on a desktop.
  if (const char *path = env->GetStringUTFChars(directory, nullptr)) {
    if (chdir(path) == 0) setenv("HOME", path, 1);
    env->ReleaseStringUTFChars(directory, path);
  }
  const auto host = static_cast<jclass>(env->NewGlobalRef(type));
  const jmethodID emit = env->GetStaticMethodID(type, "emit", "([B)V");
  int ends[2];
  if (!emit || pipe(ends) != 0) return 70;
  dup2(ends[1], STDOUT_FILENO);
  dup2(ends[1], STDERR_FILENO);
  close(ends[1]);
  setvbuf(stdout, nullptr, _IOLBF, 0);
  std::thread reader(forward, ends[0], host, emit);

  char name[] = "nilapp";
  char *arguments[] = {name, nullptr};
  const int code = nil_mobile_main(1, arguments);

  fflush(stdout);
  fflush(stderr);
  // Closing both write ends is what lets the reader drain and finish before
  // the exit code is reported. freopen keeps the descriptors valid.
  freopen("/dev/null", "w", stdout);
  freopen("/dev/null", "w", stderr);
  reader.join();
  return code;
}
