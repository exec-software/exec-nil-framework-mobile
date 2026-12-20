package software.exec.nilmobile;

import android.content.Context;
import android.content.MutableContextWrapper;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

/**
 * Views behind ui_provider.cpp. The program's thread calls the package-private
 * operations; each runs on the main thread and returns once it has finished.
 * The main thread never waits for the program, so the two cannot deadlock.
 */
final class Ui {
    private static final int LABEL = 4, BUTTON = 5, ENTRY = 6, CHECKBOX = 7;
    private static final int CLICKED = 1, TEXT_CHANGED = 2, TOGGLED = 3, CLOSE_REQUESTED = 4;
    private static final int MAX_ENTRY = 16384;
    private static final float TEXT_SIZE = 16; // Scaled with the user's font setting.

    private static final class Window {
        final long handle;
        final ScrollView scroll;
        final Box root;
        String title;
        Window(long handle, ScrollView scroll, Box root) { this.handle = handle; this.scroll = scroll; this.root = root; }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<Long, Window> windows = new HashMap<>();
    private static final Map<Long, View> views = new HashMap<>();
    /** Shown windows; the last one is on screen. */
    private static final List<Window> shown = new ArrayList<>();
    private static MutableContextWrapper context;
    private static HostActivity activity;
    private static boolean quiet;
    private static volatile boolean used;

    private Ui() {}

    static native void event(long handle, int kind, boolean checked, byte[] text);
    static native int[] arrange(int[] items, int spacing, int available);

    // Activity side, on the main thread ------------------------------------

    /** Views outlive an activity, so they see the current one through a wrapper. */
    static void attach(HostActivity next) {
        activity = next;
        if (context == null) context = new MutableContextWrapper(next);
        else context.setBaseContext(next);
        present();
    }

    static void detach(HostActivity old) {
        if (activity != old) return;
        activity = null;
        context.setBaseContext(old.getApplicationContext());
    }

    static boolean used() { return used; }
    static boolean showing() { return !shown.isEmpty(); }

    static void requestClose() {
        if (showing()) event(shown.get(shown.size() - 1).handle, CLOSE_REQUESTED, false, null);
    }

    private static void present() {
        if (activity == null) return;
        Window top = showing() ? shown.get(shown.size() - 1) : null;
        activity.present(top == null ? null : top.scroll, top == null ? null : top.title);
    }

    // Program side ---------------------------------------------------------

    private static <T> T call(Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(work);
        main.post(task);
        return task.get();
    }

    private static String string(byte[] utf8) { return new String(utf8, StandardCharsets.UTF_8); }
    private static float density() { return context.getResources().getDisplayMetrics().density; }
    /** Sizes in the API are density-independent, as on a 1x desktop. */
    private static int pixels(int units) { return Math.min(4096, Math.round(units * density())); }

    static long window(long handle, byte[] title) throws Exception {
        used = true;
        return call(() -> {
            Box root = new Box(context, Box.COLUMN);
            ScrollView scroll = new ScrollView(context);
            scroll.setFillViewport(true);
            scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            Window window = new Window(handle, scroll, root);
            window.title = string(title);
            windows.put(handle, window);
            return 1L;
        });
    }

    static long widget(long handle, int kind, long parent, byte[] label, boolean enabled, int row) throws Exception {
        return call(() -> {
            String text = string(label);
            View view;
            switch (kind) {
                case LABEL -> view = new TextView(context);
                case BUTTON -> view = new Button(context);
                case ENTRY -> view = new EditText(context);
                case CHECKBOX -> view = new CheckBox(context);
                default -> view = new Box(context, kind);
            }
            if (view instanceof TextView control) {
                control.setTextSize(TEXT_SIZE);
                control.setText(text);
            }
            if (kind == LABEL) {
                TextView plain = (TextView) view;
                plain.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                plain.setTextColor(context.getColorStateList(primaryText()));
            }
            if (kind == BUTTON) {
                ((Button) view).setAllCaps(false);
                view.setOnClickListener(v -> event(handle, CLICKED, false, null));
            }
            if (view instanceof CheckBox box)
                box.setOnCheckedChangeListener((b, checked) -> { if (!quiet) event(handle, TOGGLED, checked, null); });
            if (view instanceof EditText entry) {
                entry.setInputType(InputType.TYPE_CLASS_TEXT);
                entry.setMinEms(8);
                entry.setFilters(new InputFilter[] {Ui::limit});
                entry.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                    @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                    @Override public void afterTextChanged(Editable s) {
                        if (!quiet) event(handle, TEXT_CHANGED, false, s.toString().getBytes(StandardCharsets.UTF_8));
                    }
                });
            }
            view.setEnabled(enabled);
            Box.Slot slot = new Box.Slot();
            slot.row = row;
            Window window = windows.get(parent);
            (window != null ? window.root : (Box) view(parent)).addView(view, slot);
            views.put(handle, view);
            return 1L;
        });
    }

    private static int primaryText() {
        android.util.TypedValue value = new android.util.TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.textColorPrimary, value, true);
        return value.resourceId;
    }

    /** Refuses an insertion that would pass the contract's limit in code points. */
    private static CharSequence limit(CharSequence added, int start, int end, android.text.Spanned old, int from, int to) {
        int length = Character.codePointCount(old, 0, old.length()) - Character.codePointCount(old, from, to)
            + Character.codePointCount(added, start, end);
        return length > MAX_ENTRY ? old.subSequence(from, to) : null;
    }

    private static View view(long handle) {
        View view = views.get(handle);
        if (view == null) throw new IllegalStateException("no view for handle " + handle);
        return view;
    }

    static long place(long handle, int column, int row, int columns, int rows) throws Exception {
        return call(() -> {
            View view = view(handle);
            Box.Slot slot = (Box.Slot) view.getLayoutParams();
            slot.column = column; slot.row = row; slot.columns = columns; slot.rows = rows;
            view.requestLayout();
            return 1L;
        });
    }

    static long text(long handle, byte[] value) throws Exception {
        return call(() -> {
            String text = string(value);
            Window window = windows.get(handle);
            if (window != null) {
                window.title = text;
                present();
                return 1L;
            }
            TextView view = (TextView) view(handle);
            quiet = true;
            try {
                view.setText(text);
                if (view instanceof EditText entry) entry.setSelection(entry.length());
            } finally { quiet = false; }
            return 1L;
        });
    }

    static byte[] readText(long handle) throws Exception {
        return call(() -> ((TextView) view(handle)).getText().toString().getBytes(StandardCharsets.UTF_8));
    }

    static long number(long handle, int property, int value) throws Exception {
        return call(() -> {
            Window window = windows.get(handle);
            View view = window != null ? window.root : view(handle);
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
            Box.Slot slot = params instanceof Box.Slot ? (Box.Slot) params : null;
            switch (property) {
                case 0 -> {
                    if (window == null) { view.setVisibility(value == 1 ? View.VISIBLE : View.GONE); return 1L; }
                    shown.remove(window);
                    if (value == 1) shown.add(window);
                    present();
                    return 1L;
                }
                case 1 -> { view.setEnabled(value == 1); return 1L; }
                case 2 -> { if (slot != null) slot.horizontal = value == 1; }
                case 3 -> { if (slot != null) slot.vertical = value == 1; }
                case 4 -> {
                    quiet = true;
                    try { ((CheckBox) view).setChecked(value == 1); } finally { quiet = false; }
                    return 1L;
                }
                case 5 -> { ((Box) view).setSpacing(pixels(value)); return 1L; }
                case 6 -> params.setMarginStart(pixels(value));
                case 7 -> params.setMarginEnd(pixels(value));
                case 8 -> params.topMargin = pixels(value);
                case 9 -> params.bottomMargin = pixels(value);
                case 10 -> {
                    // A control that is not a text field takes focus only
                    // outside touch mode. This does not open the keyboard.
                    boolean taken = !(view instanceof Box) && view.isFocusable()
                        && (view instanceof EditText ? view.requestFocus() : view.requestFocusFromTouch());
                    return taken ? 1L : 0L;
                }
                default -> throw new IllegalArgumentException("property " + property);
            }
            view.setLayoutParams(params);
            return 1L;
        });
    }

    static long read(long handle, int property) throws Exception {
        return call(() -> {
            Window window = windows.get(handle);
            View view = window != null ? window.scroll : view(handle);
            switch (property) {
                case 4: return ((CheckBox) view).isChecked() ? 1L : 0L;
                case 10: return view.hasFocus() && !(view instanceof Box) && window == null ? 1L : 0L;
                case 11: case 12:
                    if (!view.isLaidOut()) return -1L;
                    return (long) Math.round((property == 11 ? view.getWidth() : view.getHeight()) / density());
                default: throw new IllegalArgumentException("property " + property);
            }
        });
    }

    static long activate(long handle) throws Exception {
        return call(() -> {
            view(handle).performClick(); // Its result only reports a click listener.
            return 1L;
        });
    }

    static long remove(long handle) throws Exception {
        return call(() -> {
            Window window = windows.remove(handle);
            if (window != null) {
                forget(window.root);
                if (shown.remove(window)) present();
                return 1L;
            }
            View view = view(handle);
            ((ViewGroup) view.getParent()).removeView(view);
            forget(view);
            return 1L;
        });
    }

    private static void forget(View top) {
        views.values().removeIf(view -> {
            for (Object at = view; at instanceof View; at = ((View) at).getParent()) if (at == top) return true;
            return false;
        });
    }
}
