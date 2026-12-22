package software.exec.nilmobile;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Runs the NIL program once per process. Shows its topmost nil.std.ui window,
 * or what it prints if it opens none.
 */
public final class HostActivity extends Activity {
    private static final int MAX_CHARS = 200_000;
    private static final StringBuilder output = new StringBuilder();
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static boolean started;
    private static HostActivity current;
    private static int nightMode = -1;

    private FrameLayout content;
    private TextView console;
    private ScrollView scroll;
    private OnBackInvokedCallback back;
    private boolean filled;

    static { System.loadLibrary("nilapp"); }

    private static native int run(String filesDirectory, String[] arguments, Class<?> bridge);

    /**
     * Views outlive an activity and keep the colors they were created with, so
     * the light or dark appearance is fixed for the life of the process.
     */
    @Override protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(base);
        if (nightMode < 0)
            nightMode = base.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        Configuration fixed = new Configuration();
        fixed.fontScale = 0; // Unset, so the override changes only uiMode.
        fixed.uiMode = nightMode;
        applyOverrideConfiguration(fixed);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        content = new FrameLayout(this);
        content.setOnApplyWindowInsetsListener(HostActivity::inset);
        console = new TextView(this);
        console.setTypeface(Typeface.MONOSPACE);
        console.setTextIsSelectable(true);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        console.setPadding(pad, pad, pad, pad);
        scroll = new ScrollView(this);
        scroll.addView(console);
        setContentView(content);
        styleSystemBars();
        if (Build.VERSION.SDK_INT >= 30)
            getWindow().getAttributes().layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        current = this;
        render();
        Game.attach(getApplicationContext());
        Ui.attach(this);
        if (!started) {
            started = true;
            String files = getFilesDir().getAbsolutePath();
            // Another application can launch this activity, so arguments are
            // accepted only in debug builds, for tests.
            boolean debug = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            String[] given = debug ? getIntent().getStringArrayExtra("nil.arguments") : null;
            String[] arguments = given == null ? new String[0] : given;
            // The main thread belongs to Android; the program gets its own,
            // with the stack size a desktop main thread would have.
            new Thread(null, () -> finished(unpack() ? run(files, arguments, Ui.class) : 70), "nil-main", 8L << 20).start();
        }
    }

    /** Copies the project's assets to the working directory once per installed version. */
    private boolean unpack() {
        File files = getFilesDir();
        SharedPreferences state = getSharedPreferences("nil-host", MODE_PRIVATE);
        try (ZipFile apk = new ZipFile(getPackageCodePath())) {
            long version = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
            if (state.getLong("assets", 0) == version) return true;
            for (ZipEntry entry : Collections.list(apk.entries())) {
                if (entry.isDirectory() || !entry.getName().startsWith("assets/")) continue;
                File target = new File(files, entry.getName());
                Files.createDirectories(target.getParentFile().toPath());
                try (InputStream input = apk.getInputStream(entry)) {
                    Files.copy(input, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            state.edit().putLong("assets", version).commit();
            return true;
        } catch (Exception error) {
            android.util.Log.e("nilapp", "assets could not be unpacked", error);
            append("The application's files could not be unpacked: " + error.getMessage() + "\n");
            return false;
        }
    }

    /** Called once, by the program's thread or by native code when it calls exit.
     *  A program with windows ends like a desktop one; printed output stays readable. */
    private static void finished(int code) {
        android.util.Log.i("nilapp", "[exited with " + code + "]");
        append("\n[exited with " + code + "]\n");
        if (!Ui.used() && !Game.used()) return;
        Dialogs.flush();
        ui.post(() -> {
            if (current != null) current.finishAndRemoveTask();
            // Not System.exit: that runs native destructors under live threads.
            android.os.Process.killProcess(android.os.Process.myPid());
        });
    }

    @Override protected void onDestroy() {
        if (current == this) current = null;
        content.removeAllViews();
        Ui.detach(this);
        super.onDestroy();
    }

    /** Called when a game's window opens or closes. */
    static void refresh() {
        if (current != null) Ui.attach(current);
    }

    /** A game has the whole screen, without bars, turned the way its canvas is. */
    private void fillScreen(boolean game) {
        if (game == filled) return;
        filled = game;
        content.setBackgroundColor(game ? android.graphics.Color.BLACK : android.graphics.Color.TRANSPARENT);
        setRequestedOrientation(game ? Game.orientation() : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        if (getActionBar() != null) { if (game) getActionBar().hide(); else getActionBar().show(); }
        hideBars();
        content.requestApplyInsets();
    }

    @SuppressWarnings("deprecation") // Android 10.
    private void hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars == null) return;
            bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if (filled) bars.hide(WindowInsets.Type.systemBars()); else bars.show(WindowInsets.Type.systemBars());
        } else {
            getWindow().getDecorView().setSystemUiVisibility(!filled ? 0 : View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && filled) hideBars(); // Android shows them again at times.
    }

    /** Called by Ui with the window to show, or null for the console. */
    void present(View window, CharSequence title) {
        if (Game.showing()) { window = Game.view(); title = Game.title(); }
        fillScreen(Game.showing());
        View wanted = window == null ? scroll : window;
        if (title != null) setTitle(title);
        if (content.getChildAt(0) != wanted) {
            content.removeAllViews();
            if (wanted.getParent() != null) ((ViewGroup) wanted.getParent()).removeView(wanted);
            content.addView(wanted);
        }
        if (Build.VERSION.SDK_INT < 33) return;
        if (window != null && back == null) {
            back = HostActivity::requestClose;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
        } else if (window == null && back != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
            back = null;
        }
    }

    @SuppressWarnings("deprecation") // Android 12 and earlier.
    @Override public void onBackPressed() {
        if (Game.showing() || Ui.showing()) requestClose();
        else super.onBackPressed();
    }

    private static void requestClose() {
        if (Game.showing()) Game.requestClose(); else Ui.requestClose();
    }

    /** Keeps content clear of system bars, cutouts and the keyboard. */
    @SuppressWarnings("deprecation")
    private static WindowInsets inset(View view, WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            // A game draws under the bars it hides, but not under the camera.
            Insets safe = insets.getInsets(Game.showing() ? WindowInsets.Type.displayCutout()
                : WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            // Equal on opposite sides in a game, so that its canvas stays centered.
            if (Game.showing()) {
                int across = Math.max(safe.left, safe.right), along = Math.max(safe.top, safe.bottom);
                // Keep only the cutout padding symmetric. A keyboard takes
                // space on its own edge and resizes the drawable surface.
                safe = Insets.max(Insets.of(across, along, across, along), insets.getInsets(WindowInsets.Type.ime()));
            }
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
        } else {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
        }
        return insets;
    }

    private void styleSystemBars() {
        if (Build.VERSION.SDK_INT < 30) return;
        boolean light = nightMode != Configuration.UI_MODE_NIGHT_YES;
        int both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(light ? both : 0, both);
    }

    /** Called from native code on the output reader thread. */
    static void emit(byte[] utf8) {
        append(new String(utf8, java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void append(String text) {
        ui.post(() -> {
            output.append(text);
            if (output.length() > MAX_CHARS) output.delete(0, output.length() - MAX_CHARS);
            if (current != null) current.render();
        });
    }

    @Override public boolean onPrepareOptionsMenu(android.view.Menu menu) {
        menu.clear();
        if (!Game.showing() && Ui.showing()) Menus.fill(Ui.top(), menu);
        return true; // After one refusal Android ignores every later menu.
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (Game.showing()) return Game.key(event) || super.dispatchKeyEvent(event);
        return Ui.showing() && Menus.shortcut(Ui.top(), event) || super.dispatchKeyEvent(event);
    }

    @Override protected void onActivityResult(int request, int result, android.content.Intent data) {
        Dialogs.picked(request, result, data);
    }

    @Override protected void onStart() {
        super.onStart();
        Ui.suspend(false);
        Game.suspend(false);
    }

    @Override protected void onStop() {
        if (!isChangingConfigurations() && !isFinishing()) { Ui.suspend(true); Game.suspend(true); }
        super.onStop();
    }

    private void render() {
        console.setText(output);
        scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
    }
}
