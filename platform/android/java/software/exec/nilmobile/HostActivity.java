package software.exec.nilmobile;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ScrollView;
import android.widget.TextView;

/** Runs the NIL program once per process and shows what it prints. */
public final class HostActivity extends Activity {
    private static final int MAX_CHARS = 200_000;
    private static final StringBuilder output = new StringBuilder();
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static boolean started;
    private static HostActivity visible;

    private TextView console;
    private ScrollView scroll;

    static { System.loadLibrary("nilapp"); }

    private static native int run(String filesDirectory);

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        console = new TextView(this);
        console.setTypeface(Typeface.MONOSPACE);
        console.setTextIsSelectable(true);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        console.setPadding(pad, pad, pad, pad);
        scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(console);
        setContentView(scroll);
        visible = this;
        render();
        if (!started) {
            started = true;
            String files = getFilesDir().getAbsolutePath();
            // The main thread belongs to Android; the program gets its own,
            // with the stack size a desktop main thread would have.
            new Thread(null, () -> {
                int code = run(files);
                append("\n[exited with " + code + "]\n");
            }, "nil-main", 8L << 20).start();
        }
    }

    @Override protected void onDestroy() {
        if (visible == this) visible = null;
        super.onDestroy();
    }

    /** Called from native code on the output reader thread. */
    static void emit(byte[] utf8) {
        append(new String(utf8, java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void append(String text) {
        ui.post(() -> {
            output.append(text);
            if (output.length() > MAX_CHARS) output.delete(0, output.length() - MAX_CHARS);
            if (visible != null) visible.render();
        });
    }

    private void render() {
        console.setText(output);
        scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
    }
}
