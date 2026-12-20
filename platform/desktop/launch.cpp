// Linked into every desktop program. It runs before the program's own main.
#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <commctrl.h>
#include <io.h>
#include <cstdio>
#include <cstdlib>
#endif
#include <filesystem>
#include <string>
#include <system_error>

namespace {
#ifdef _WIN32
std::filesystem::path program() {
  std::wstring path(32768, L'\0');
  path.resize(GetModuleFileNameW(nullptr, path.data(), static_cast<DWORD>(path.size())));
  return path;
}

FILE *captured;

#ifdef NIL_WINDOWED
bool connected(DWORD stream) {
  const HANDLE handle = GetStdHandle(stream);
  return handle && handle != INVALID_HANDLE_VALUE && GetFileType(handle) != FILE_TYPE_UNKNOWN;
}

// A program with windows has no console of its own. Started from a terminal it
// still prints there; otherwise errors are kept for the message box below.
void connect_output() {
  const bool output = connected(STD_OUTPUT_HANDLE), error = connected(STD_ERROR_HANDLE);
  if (output && error) return;
  const bool terminal = AttachConsole(ATTACH_PARENT_PROCESS) != FALSE;
  if (!output) _wfreopen(terminal ? L"CONOUT$" : L"NUL", L"wb", stdout);
  if (error) return;
  if (terminal) {
    _wfreopen(L"CONOUT$", L"wb", stderr);
  } else {
    wchar_t directory[MAX_PATH + 1], file[MAX_PATH + 1];
    if (GetTempPathW(MAX_PATH + 1, directory) && GetTempFileNameW(directory, L"nil", 0, file))
      captured = _wfreopen(file, L"w+bTD", stderr); // Deleted when closed.
  }
  setvbuf(stderr, nullptr, _IONBF, 0);
}
#endif
#else
std::filesystem::path program() {
  std::error_code error;
  return std::filesystem::read_symlink("/proc/self/exe", error);
}
#endif

// A program started from a menu, a shortcut or another directory still finds
// the "assets/..." files packaged beside it.
[[maybe_unused]] const bool ready = [] {
#ifdef _WIN32
#ifdef NIL_WINDOWED
  connect_output();
#endif
  // The manifest selects the current controls; this loads the library that has them.
  const INITCOMMONCONTROLSEX controls{sizeof controls, ICC_STANDARD_CLASSES};
  InitCommonControlsEx(&controls);
#endif
  std::error_code error;
  const auto directory = program().parent_path();
  if (!directory.empty() && std::filesystem::is_directory(directory / "assets", error))
    std::filesystem::current_path(directory, error);
  return true;
}();
} // namespace

#ifdef _WIN32
// The build routes every call to exit here, so that a program which fails
// without a terminal says why instead of just disappearing.
extern "C" [[noreturn]] void __real_exit(int code);
extern "C" [[noreturn]] void __wrap_exit(int code) {
  if (code != 0 && captured) {
    std::string text(4096, '\0');
    fflush(captured);
    const long size = fseek(captured, 0, SEEK_END) == 0 ? ftell(captured) : 0;
    fseek(captured, size > 4096 ? size - 4096 : 0, SEEK_SET);
    text.resize(fread(text.data(), 1, text.size(), captured));
    if (!text.empty()) {
      std::wstring wide(text.size(), L'\0');
      wide.resize(static_cast<std::size_t>(MultiByteToWideChar(
          CP_UTF8, 0, text.data(), static_cast<int>(text.size()), wide.data(), static_cast<int>(wide.size()))));
      MessageBoxW(nullptr, wide.c_str(), program().stem().c_str(), MB_OK | MB_ICONERROR | MB_SETFOREGROUND);
    }
  }
  __real_exit(code);
}
#endif
