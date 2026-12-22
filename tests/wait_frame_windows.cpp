// Drive only the Matrix probe in the test's private Wine session. Use client
// pixels for resize and pointer events, independent of window decorations.
#include <windows.h>
#include <cstdio>
#include <cstdlib>
#include <string_view>

int main(int argc, char **argv) {
    if (argc < 2) return 1;
    HWND window = FindWindowW(L"NILFrameworkGame", L"NIL wait-frame probe");
    DWORD pid = 0;
    if (!window || !GetWindowThreadProcessId(window, &pid)) return 2;
    std::string_view command = argv[1];
    if (command == "pid") {
        std::printf("%lu\n", pid);
        return 0;
    }
    if (argc != 3 || std::strtoul(argv[2], nullptr, 10) != pid) return 3;

    if (command == "small" || command == "large") {
        RECT outer{}, client{};
        if (!GetWindowRect(window, &outer) || !GetClientRect(window, &client)) return 4;
        int scale = command == "small" ? 1 : 2;
        return !SetWindowPos(window, nullptr, 0, 0,
                             240 * scale + outer.right - outer.left - client.right,
                             135 * scale + outer.bottom - outer.top - client.bottom,
                             SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE);
    }
    if (command == "paint") return !InvalidateRect(window, nullptr, FALSE);
    if (command == "down") return !PostMessageW(window, WM_LBUTTONDOWN, MK_LBUTTON, MAKELPARAM(120, 60));
    if (command == "up") return !PostMessageW(window, WM_LBUTTONUP, 0, MAKELPARAM(120, 60));
    if (command == "close") return !PostMessageW(window, WM_CLOSE, 0, 0);
    if (command == "hide") ShowWindow(window, SW_MINIMIZE);
    else if (command == "restore") ShowWindow(window, SW_RESTORE);
    else return 5;
    return 0;
}
