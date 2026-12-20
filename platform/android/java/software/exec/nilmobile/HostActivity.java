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
        current = this;
        render();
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
        if (!Ui.used()) return;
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

    /** Called by Ui with the window to show, or null for the console. */
    void present(View window, CharSequence title) {
        View wanted = window == null ? scroll : window;
        if (title != null) setTitle(title);
        if (content.getChildAt(0) != wanted) {
            content.removeAllViews();
            if (wanted.getParent() != null) ((ViewGroup) wanted.getParent()).removeView(wanted);
            content.addView(wanted);
        }
        if (Build.VERSION.SDK_INT < 33) return;
        if (window != null && back == null) {
            back = Ui::requestClose;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
        } else if (window == null && back != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
            back = null;
        }
    }

    @SuppressWarnings("deprecation") // Android 12 and earlier.
    @Override public void onBackPressed() {
        if (Ui.showing()) Ui.requestClose();
        else super.onBackPressed();
    }

    /** Keeps content clear of system bars, cutouts and the keyboard. */
    @SuppressWarnings("deprecation")
    private static WindowInsets inset(View view, WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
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
        if (Ui.showing()) Menus.fill(Ui.top(), menu);
        return true; // After one refusal Android ignores every later menu.
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        return Ui.showing() && Menus.shortcut(Ui.top(), event) || super.dispatchKeyEvent(event);
    }

    @Override protected void onActivityResult(int request, int result, android.content.Intent data) {
        Dialogs.picked(request, result, data);
    }

    @Override protected void onStart() {
        super.onStart();
        Ui.suspend(false);
    }

    @Override protected void onStop() {
        if (!isChangingConfigurations() && !isFinishing()) Ui.suspend(true);
        super.onStop();
    }

    private void render() {
        console.setText(output);
        scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
    }
}
