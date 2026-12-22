package software.exec.nilmobile;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;

/**
 * The window of a nil.std.game program: one full-screen surface, which the
 * program's own thread draws on. This class only hands over the surface and
 * the player's input; platform/android/native/game_platform.cpp does the rest.
 */
final class Game {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Context context;
    private static Screen view;
    private static boolean used, landscape;
    private static String title = "";

    private Game() { }

    private static native void surface(Surface surface, float density);
    private static native void pointer(int id, float x, float y, boolean down, boolean motion);
    private static native void key(String name, boolean down);
    private static native void commit(byte[] utf8);
    private static native void scroll(float x, float y, float lines);
    /** 0 cancel, 1 close, 2 suspend, 3 resume; see game_platform.cpp. */
    private static native void signal(int kind);

    static void attach(Context application) { context = application; }
    static boolean used() { return used; }
    static boolean showing() { return view != null; }
    static SurfaceView view() { return view; }
    static String title() { return title; }
    static int orientation() {
        return landscape ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
    }

    /** Called by the program's thread. */
    static void open(String name, boolean wide) {
        used = true;
        main.post(() -> {
            title = name;
            landscape = wide;
            view = new Screen(context);
            HostActivity.refresh();
        });
    }

    /** Called by the program's thread. */
    static void close() {
        main.post(() -> {
            if (view != null && view.editing) view.setEditing(false);
            view = null;
            HostActivity.refresh();
        });
    }

    /** A new tap in the same field can reopen a dismissed keyboard. */
    static void textInput(boolean enabled) {
        main.post(() -> { if (view != null) view.setEditing(enabled); });
    }

    /** An idle application should respect the user's screen timeout. */
    static void keepScreenOn(boolean active) {
        main.post(() -> { if (view != null) view.setKeepScreenOn(active); });
    }

    static void requestClose() { signal(1); }
    static void suspend(boolean hidden) {
        if (view == null) return;
        if (hidden) view.tracking = false;
        signal(hidden ? 2 : 3);
    }

    /** Returns whether the key belongs to the game. Volume and the like do not. */
    static boolean key(KeyEvent event) {
        boolean editing = view != null && view.editing;
        if (editing && event.getAction() == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(event.getKeyCode())) {
            view.finishComposition();
        }
        if (event.getAction() == KeyEvent.ACTION_MULTIPLE) {
            if (!editing || event.getCharacters() == null) return false;
            commit(event.getCharacters().getBytes(StandardCharsets.UTF_8));
            return true;
        }
        String name = name(event.getKeyCode());
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (name != null && (editing || event.getRepeatCount() == 0)) key(name, down);
        boolean typed = editing && down && view.type(event);
        return name != null || typed;
    }

    private static String name(int code) {
        if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) return String.valueOf((char) ('a' + code - KeyEvent.KEYCODE_A));
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) return String.valueOf((char) ('0' + code - KeyEvent.KEYCODE_0));
        if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F12) return "f" + (code - KeyEvent.KEYCODE_F1 + 1);
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            case KeyEvent.KEYCODE_DPAD_UP: return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "down";
            case KeyEvent.KEYCODE_SPACE: return "space";
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER: return "enter";
            case KeyEvent.KEYCODE_ESCAPE: return "escape";
            case KeyEvent.KEYCODE_TAB: return "tab";
            case KeyEvent.KEYCODE_DEL: return "backspace";
            case KeyEvent.KEYCODE_FORWARD_DEL: return "delete";
            case KeyEvent.KEYCODE_MOVE_HOME: return "home";
            case KeyEvent.KEYCODE_MOVE_END: return "end";
            case KeyEvent.KEYCODE_PAGE_UP: return "pageup";
            case KeyEvent.KEYCODE_PAGE_DOWN: return "pagedown";
            case KeyEvent.KEYCODE_SHIFT_LEFT: case KeyEvent.KEYCODE_SHIFT_RIGHT: return "shift";
            case KeyEvent.KEYCODE_CTRL_LEFT: case KeyEvent.KEYCODE_CTRL_RIGHT: return "control";
            case KeyEvent.KEYCODE_ALT_LEFT: case KeyEvent.KEYCODE_ALT_RIGHT: return "alt";
            default: return null;
        }
    }

    /** Outlives an activity, as the program does. */
    private static final class Screen extends SurfaceView implements SurfaceHolder.Callback {
        private boolean tracking;
        private float density;
        private boolean editing;
        private int accent;
        private Keyboard keyboard;

        Screen(Context context) {
            super(context);
            getHolder().addCallback(this);
            setKeepScreenOn(true);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setContentDescription(title);
        }

        private void setEditing(boolean enabled) {
            boolean changed = editing != enabled;
            editing = enabled;
            InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
            if (!enabled) {
                keyboard = null;
                accent = 0;
                if (changed && ime != null) {
                    ime.hideSoftInputFromWindow(getWindowToken(), 0);
                    ime.restartInput(this);
                }
                return;
            }
            if (!hasWindowFocus() || !requestFocus() || ime == null) return;
            if (changed || keyboard == null) ime.restartInput(this);
            post(() -> {
                if (view == this && editing && hasWindowFocus() && isFocused()) ime.showSoftInput(this, 0);
            });
        }

        @Override public boolean onCheckIsTextEditor() { return editing; }

        // A tap or hardware key can save, move the caret, or switch fields.
        // Deliver pending text first, and discard late commits from that IME session.
        private void finishComposition() {
            if (keyboard == null) return;
            keyboard.widths.clear();
            if (keyboard.getEditable().length() == 0 || !keyboard.finishComposingText()) return;
            keyboard = null;
            InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
            if (ime != null) ime.restartInput(this);
        }

        @Override public InputConnection onCreateInputConnection(EditorInfo editor) {
            if (!editing) return null;
            editor.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            editor.imeOptions = EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
            editor.initialSelStart = editor.initialSelEnd = 0;
            keyboard = new Keyboard();
            return keyboard;
        }

        /** Hardware keys use their layout and modifiers, independently of the game key names. */
        private boolean type(KeyEvent event) {
            if (event.isCtrlPressed() || event.isMetaPressed()) return false;
            int value = event.getUnicodeChar();
            if ((value & KeyCharacterMap.COMBINING_ACCENT) != 0) {
                accent = value & KeyCharacterMap.COMBINING_ACCENT_MASK;
                return true;
            }
            if (!Character.isValidCodePoint(value) || Character.isISOControl(value)) return false;
            if (accent != 0) {
                int combined = KeyEvent.getDeadChar(accent, value);
                if (combined != 0) value = combined;
                else commit(new String(Character.toChars(accent)).getBytes(StandardCharsets.UTF_8));
                accent = 0;
            }
            commit(new String(Character.toChars(value)).getBytes(StandardCharsets.UTF_8));
            return true;
        }

        /** The Matrix control owns the text and caret. Android only holds the
         *  current composition, which repeated setComposingText calls replace. */
        private final class Keyboard extends BaseInputConnection {
            // Android may report a deletion in UTF-16 units, whereas each
            // Matrix Backspace removes a scalar. Keep only recent widths,
            // dropping them when a tap or hardware key can move the caret.
            private final ArrayDeque<Integer> widths = new ArrayDeque<>();

            Keyboard() { super(Screen.this, true); }

            private boolean active() {
                return keyboard == this && view == Screen.this && editing && hasWindowFocus() && isFocused();
            }

            @Override public boolean commitText(CharSequence value, int cursor) {
                if (!active()) return false;
                // Some keyboards commit a newline instead of performing Done.
                if ("\n".contentEquals(value) || "\r".contentEquals(value) || "\r\n".contentEquals(value)) {
                    widths.clear();
                    key("enter", true);
                    key("enter", false);
                } else if (value.length() != 0) {
                    byte[] text = value.toString().getBytes(StandardCharsets.UTF_8);
                    if (text.length > 16384) { getEditable().clear(); return false; }
                    for (int offset = 0; offset < value.length();) {
                        int width = Character.charCount(Character.codePointAt(value, offset));
                        if (widths.size() == 1024) widths.removeFirst();
                        widths.addLast(width);
                        offset += width;
                    }
                    commit(text);
                }
                getEditable().clear();
                return true;
            }

            @Override public boolean finishComposingText() {
                return commitText(getEditable(), 1);
            }

            @Override public void closeConnection() {
                if (keyboard == this) keyboard = null;
                super.closeConnection();
            }

            @Override public boolean sendKeyEvent(KeyEvent event) {
                if (!active()) return false;
                // Keep this connection alive for the matching key-up. Only
                // switches to a different input source need restartInput().
                if (event.getAction() == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(event.getKeyCode())
                        && getEditable().length() != 0 && !finishComposingText()) return false;
                return Game.key(event) || super.sendKeyEvent(event);
            }

            @Override public boolean performEditorAction(int action) {
                return finishComposingText() && super.performEditorAction(action);
            }

            private boolean delete(int before, int after, boolean scalars) {
                if (!active() || before < 0 || after < 0 || before > 1024 || after > 1024) return false;
                while (before > 0) {
                    Integer width = widths.pollLast();
                    before -= scalars || width == null ? 1 : width;
                    key("backspace", true);
                    key("backspace", false);
                }
                for (int i = 0; i < after; i++) { key("delete", true); key("delete", false); }
                return true;
            }

            @Override public boolean deleteSurroundingText(int before, int after) {
                return delete(before, after, false);
            }

            @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
                return delete(before, after, true);
            }
        }

        @Override public void surfaceCreated(SurfaceHolder holder) { }
        @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            density = getResources().getDisplayMetrics().density;
            surface(holder.getSurface(), density);
        }
        @Override protected void onConfigurationChanged(Configuration config) {
            super.onConfigurationChanged(config);
            // Display scaling can change without changing the surface size.
            float next = getResources().getDisplayMetrics().density;
            if (density != 0 && next != density && getHolder().getSurface().isValid()) {
                density = next;
                surface(getHolder().getSurface(), density);
            }
        }
        @Override public void surfaceDestroyed(SurfaceHolder holder) {
            if (tracking) cancelInput();
            density = 0;
            surface(null, 0);
        }
        private void cancelInput() { tracking = false; accent = 0; signal(0); }
        @Override public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (!focused) { keyboard = null; cancelInput(); }
            else if (editing) setEditing(true);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int index = event.getActionIndex();
            int action = event.getActionMasked();
            // After a cancellation, only a fresh gesture may start a drag.
            if (action == MotionEvent.ACTION_DOWN) {
                if (tracking) cancelInput();
                accent = 0;
                finishComposition();
                tracking = true;
            } else if (!tracking) return false;
            switch (action) {
                case MotionEvent.ACTION_DOWN: case MotionEvent.ACTION_POINTER_DOWN:
                    pointer(event.getPointerId(index), event.getX(index), event.getY(index), true, false);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    for (int each = 0; each < event.getPointerCount(); each++)
                        pointer(event.getPointerId(each), event.getX(each), event.getY(each), true, true);
                    return true;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_POINTER_UP:
                    if ((event.getFlags() & MotionEvent.FLAG_CANCELED) != 0) { cancelInput(); return true; }
                    if (action == MotionEvent.ACTION_UP) tracking = false;
                    pointer(event.getPointerId(index), event.getX(index), event.getY(index), false, false);
                    return true;
                case MotionEvent.ACTION_CANCEL: cancelInput(); return true;
                default: return super.onTouchEvent(event);
            }
        }

        /** An attached mouse moves the pointer without pressing. */
        @Override public boolean onHoverEvent(MotionEvent event) {
            if (!tracking) pointer(0, event.getX(), event.getY(), false, true);
            return true;
        }

        @Override public boolean onGenericMotionEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
                float lines = -event.getAxisValue(MotionEvent.AXIS_VSCROLL);
                if (lines != 0) { scroll(event.getX(), event.getY(), lines); return true; }
            }
            return super.onGenericMotionEvent(event);
        }
    }
}
