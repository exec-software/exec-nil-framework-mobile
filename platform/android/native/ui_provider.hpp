#pragma once
#include <jni.h>

namespace ny::ui {
// Connects the provider to software.exec.nilmobile.Ui. Until this succeeds,
// the provider reports itself unavailable.
bool bind_android(JavaVM *machine, JNIEnv *env, jclass type);
} // namespace ny::ui
