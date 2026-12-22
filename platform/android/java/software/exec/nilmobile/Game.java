package software.exec.nilmobile;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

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
        main.post(() -> { view = null; HostActivity.refresh(); });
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
        String name = name(event.getKeyCode());
        if (name == null || event.getAction() == KeyEvent.ACTION_MULTIPLE) return false;
        if (event.getRepeatCount() == 0) key(name, event.getAction() == KeyEvent.ACTION_DOWN);
        return true;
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

        Screen(Context context) {
            super(context);
            getHolder().addCallback(this);
            setKeepScreenOn(true);
            setFocusable(true);
            setContentDescription(title);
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
        private void cancelInput() { tracking = false; signal(0); }
        @Override public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (!focused) cancelInput();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int index = event.getActionIndex();
            int action = event.getActionMasked();
            // After a cancellation, only a fresh gesture may start a drag.
            if (action == MotionEvent.ACTION_DOWN) {
                if (tracking) cancelInput();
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
    }
}
