package software.exec.nilmobile.inputtest;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Runs only inside the temporary Field Notes test app, using Android's real
 *  InputConnection with deterministic messages in place of a particular IME. */
public final class FieldNotesComposition extends Instrumentation {
    private SurfaceView canvas;
    private InputConnection keyboard;
    private File draft;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    private static SurfaceView findCanvas(View view) {
        if (view instanceof SurfaceView) return (SurfaceView) view;
        if (view instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) view;
            for (int i = 0; i < parent.getChildCount(); i++) {
                SurfaceView child = findCanvas(parent.getChildAt(i));
                if (child != null) return child;
            }
        }
        return null;
    }

    private int top(float scale) {
        return canvas.getHeight() / scale < 400 ? 56 : 94;
    }

    private void openEditor() throws Exception {
        Intent open = new Intent(Intent.ACTION_MAIN)
                .setClassName(getTargetContext(), "software.exec.nilmobile.HostActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity app = startActivitySync(open);
        for (int i = 0; i < 80 && canvas == null; i++) {
            Thread.sleep(100);
            runOnMainSync(() -> {
                SurfaceView view = findCanvas(app.getWindow().getDecorView());
                if (view != null && view.hasWindowFocus() && view.getHeight() > 0) canvas = view;
            });
        }
        if (canvas == null) throw new AssertionError("no focused Field Notes canvas");
        runOnMainSync(() -> {
            float scale = canvas.getResources().getDisplayMetrics().density;
            long start = SystemClock.uptimeMillis();
            for (int kind : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), kind,
                        canvas.getWidth() / 2f, (top(scale) + 24) * scale, 0);
                canvas.dispatchTouchEvent(event);
                event.recycle();
            }
        });
        Thread.sleep(1200); // Wait for the keyboard to finish resizing the surface.
        runOnMainSync(() -> keyboard = canvas.onCreateInputConnection(new EditorInfo()));
        if (keyboard == null) throw new AssertionError("no active input connection");
    }

    // Scan the field interior. The orange caret is narrow, while preedit
    // produces an unbroken horizontal underline below the baseline.
    private boolean underline() throws Exception {
        Bitmap frame = Bitmap.createBitmap(canvas.getWidth(), canvas.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            CountDownLatch copied = new CountDownLatch(1);
            int[] result = {PixelCopy.ERROR_UNKNOWN};
            PixelCopy.request(canvas, frame, status -> {
                result[0] = status;
                copied.countDown();
            }, new Handler(Looper.getMainLooper()));
            if (!copied.await(2, TimeUnit.SECONDS) || result[0] != PixelCopy.SUCCESS)
                throw new AssertionError("cannot read Field Notes surface");
            float scale = canvas.getResources().getDisplayMetrics().density;
            for (int y = Math.round((top(scale) + 31) * scale); y < (top(scale) + 38) * scale; y++) {
                int run = 0;
                for (int x = 0; x < frame.getWidth() / 2; x++) {
                    int color = frame.getPixel(x, y);
                    if (Color.red(color) > 220 && Color.green(color) < 130 && Color.blue(color) < 60) {
                        if (++run > 8 * scale) return true;
                    } else run = 0;
                }
            }
            return false;
        } finally {
            frame.recycle();
        }
    }

    private void expect(String text, boolean preview) throws Exception {
        for (int i = 0; i < 20; i++) {
            Thread.sleep(100);
            if (underline() != preview) continue;
            String saved = draft.exists() ? new String(Files.readAllBytes(draft.toPath()), StandardCharsets.UTF_8) : "";
            if (saved.equals(text)) return;
        }
        throw new AssertionError("unexpected draft or composition underline");
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        try {
            draft = new File(getTargetContext().getFilesDir(), "data/draft.txt");
            openEditor();
            runOnMainSync(() -> {
                keyboard.performContextMenuAction(android.R.id.selectAll);
                keyboard.commitText("Trail ", 1);
            });
            expect("Trail ", false);
            runOnMainSync(() -> keyboard.setComposingText("ma", 1));
            expect("Trail ", true);
            runOnMainSync(() -> keyboard.setComposingText("marker", 1));
            expect("Trail ", true);
            runOnMainSync(() -> keyboard.setComposingText("", 1));
            expect("Trail ", false);
            runOnMainSync(() -> keyboard.setComposingText("cafe", 1));
            expect("Trail ", true);
            runOnMainSync(() -> keyboard.commitText("café", 1));
            expect("Trail café", false);
            runOnMainSync(() -> keyboard.setComposingText(" 🏕", 1));
            expect("Trail café", true);
            runOnMainSync(() -> {
                keyboard.finishComposingText();
                keyboard.finishComposingText();
            });
            expect("Trail café 🏕", false);
            report.putString("composition", "passed");
            finish(Activity.RESULT_OK, report);
        } catch (Exception | AssertionError failure) {
            report.putString("composition", failure.toString());
            finish(Activity.RESULT_CANCELED, report);
        }
    }
}
