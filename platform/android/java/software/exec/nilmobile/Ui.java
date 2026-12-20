package software.exec.nilmobile;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.MutableContextWrapper;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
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
    private static final int LABEL = 4, BUTTON = 5, ENTRY = 6, CHECKBOX = 7,
        TEXT_AREA = 8, SCROLL = 9, IMAGE = 10,
        PASSWORD = 11, SELECT = 12, RADIO = 13, SLIDER = 14, PROGRESS = 15, SEPARATOR = 16, LIST = 17;
    static final int CLICKED = 1, TEXT_CHANGED = 2, TOGGLED = 3, CLOSE_REQUESTED = 4, SELECTION_CHANGED = 5,
        VALUE_CHANGED = 6, DIALOG_FINISHED = 7, CLIPBOARD_TEXT = 8, SUSPENDED = 9, RESUMED = 10;
    private static final int MAX_ENTRY = 16384, MAX_AREA = 262144;
    /** Android refuses to draw bitmaps near 100 MB, and many GPUs larger textures. */
    private static final int MAX_DRAWN_SIDE = 4096;
    private static final float TEXT_SIZE = 16; // Scaled with the user's font setting.

    private static final class Window {
        final long handle;
        final ScrollView scroll;
        final Box root;
        String title;
        boolean suspended;
        Window(long handle, ScrollView scroll, Box root) { this.handle = handle; this.scroll = scroll; this.root = root; }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<Long, Window> windows = new HashMap<>();
    private static final Map<Long, View> views = new HashMap<>();
    /** Shown windows; the last one is on screen. */
    private static final List<Window> shown = new ArrayList<>();
    /** The item each drop-down or list is known to have selected. */
    private static final Map<View, Integer> selections = new HashMap<>();
    private static MutableContextWrapper context;
    private static HostActivity activity;
    private static boolean quiet;
    private static volatile boolean used;

    private Ui() {}

    static native void event(long handle, int kind, boolean checked, int value, byte[] text);
    static native int[] arrange(int[] items, int spacing, int available);

    // Activity side, on the main thread ------------------------------------

    /** Views outlive an activity, so they see the current one through a wrapper. */
    static void attach(HostActivity next) {
        activity = next;
        if (context == null) context = new MutableContextWrapper(next);
        else context.setBaseContext(next);
        Dialogs.attach(next);
        present();
    }

    static void detach(HostActivity old) {
        if (activity != old) return;
        Dialogs.detach();
        activity = null;
        context.setBaseContext(old.getApplicationContext());
    }

    static boolean used() { return used; }
    static boolean showing() { return !shown.isEmpty(); }

    static void requestClose() {
        if (showing()) event(shown.get(shown.size() - 1).handle, CLOSE_REQUESTED, false, 0, null);
    }

    static long top() { return showing() ? shown.get(shown.size() - 1).handle : 0; }
    static void post(Runnable work) { main.post(work); }

    /** Android may end a process without notice once its activity is stopped. */
    static void suspend(boolean suspended) {
        for (Window window : shown) {
            if (window.suspended == suspended) continue;
            window.suspended = suspended;
            event(window.handle, suspended ? SUSPENDED : RESUMED, false, 0, null);
        }
    }

    private static void present() {
        if (activity == null) return;
        Window top = showing() ? shown.get(shown.size() - 1) : null;
        activity.present(top == null ? null : top.scroll, top == null ? null : top.title);
        activity.invalidateOptionsMenu();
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
                case TEXT_AREA -> view = new EditText(context);
                case SCROLL -> view = new ScrollArea(context);
                case IMAGE -> view = new ImageView(context);
                case PASSWORD -> view = new EditText(context);
                case SELECT -> view = new Spinner(context);
                case RADIO -> view = new RadioButton(context);
                case SLIDER -> view = new SeekBar(context);
                case PROGRESS -> view = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
                case SEPARATOR -> view = line();
                case LIST -> view = new ListView(context);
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
                view.setOnClickListener(v -> event(handle, CLICKED, false, 0, null));
            }
            if (view instanceof CheckBox box)
                box.setOnCheckedChangeListener((b, checked) -> { if (!quiet) event(handle, TOGGLED, checked, 0, null); });
            if (view instanceof RadioButton button)
                button.setOnCheckedChangeListener((b, checked) -> {
                    if (quiet || !checked) return;
                    clearOthers(button);
                    event(handle, TOGGLED, true, 0, null);
                });
            if (view instanceof AdapterView<?> choices) setUpItems(handle, choices, text);
            if (view instanceof ProgressBar) view.setContentDescription(text);
            if (view instanceof SeekBar slider)
                slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onStartTrackingTouch(SeekBar bar) {}
                    @Override public void onStopTrackingTouch(SeekBar bar) {}
                    @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                        if (user) event(handle, VALUE_CHANGED, false, value, null);
                    }
                });
            if (view instanceof ImageView picture) {
                picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
                picture.setContentDescription(text);
            }
            if (view instanceof EditText entry) {
                boolean lines = kind == TEXT_AREA;
                entry.setInputType(InputType.TYPE_CLASS_TEXT | (lines ? InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    : kind == PASSWORD ? InputType.TYPE_TEXT_VARIATION_PASSWORD : 0));
                if (lines) {
                    entry.setGravity(Gravity.TOP | Gravity.START);
                    entry.setVerticalScrollBarEnabled(true);
                    scrollInside(entry);
                } else entry.setMinEms(8);
                int most = lines ? MAX_AREA : MAX_ENTRY;
                entry.setFilters(new InputFilter[] {(added, start, end, old, from, to) ->
                    limit(added, start, end, old, from, to, most)});
                entry.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                    @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                    @Override public void afterTextChanged(Editable s) {
                        if (!quiet) event(handle, TEXT_CHANGED, false, 0, s.toString().getBytes(StandardCharsets.UTF_8));
                    }
                });
            }
            view.setEnabled(enabled);
            Box.Slot slot = new Box.Slot();
            slot.row = row;
            if (kind == SEPARATOR) slot.fixedWidth = slot.fixedHeight = Math.max(1, Math.round(density()));
            box(parent).addView(view, slot);
            views.put(handle, view);
            return 1L;
        });
    }

    private static View line() {
        View line = new View(context);
        android.content.res.TypedArray style = context.obtainStyledAttributes(new int[] {android.R.attr.listDivider});
        line.setBackground(style.getDrawable(0));
        style.recycle();
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return line;
    }

    /** Lets a view scroll its own content before the window does. */
    private static void scrollInside(View view) {
        view.setOnTouchListener((v, touch) -> {
            if (touch.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                    && (v.canScrollVertically(1) || v.canScrollVertically(-1)))
                v.getParent().requestDisallowInterceptTouchEvent(true);
            return false;
        });
    }

    private static void clearOthers(RadioButton chosen) {
        ViewGroup group = (ViewGroup) chosen.getParent();
        boolean before = quiet;
        quiet = true;
        try {
            for (int i = 0; i < group.getChildCount(); i++)
                if (group.getChildAt(i) instanceof RadioButton other && other != chosen) other.setChecked(false);
        } finally { quiet = before; }
    }

    private static void setUpItems(long handle, AdapterView<?> choices, String text) {
        fill(choices, text);
        if (choices instanceof Spinner spinner) {
            // Called later than the change, also for changes by the program.
            spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onNothingSelected(AdapterView<?> parent) {}
                @Override public void onItemSelected(AdapterView<?> parent, View item, int position, long id) {
                    selected(handle, parent, position);
                }
            });
            return;
        }
        ListView list = (ListView) choices;
        list.setChoiceMode(AbsListView.CHOICE_MODE_SINGLE);
        scrollInside(list);
        list.setOnItemClickListener((parent, item, position, id) -> selected(handle, parent, position));
    }

    private static void selected(long handle, View view, int position) {
        Integer known = selections.put(view, position);
        if (known == null || known != position) event(handle, SELECTION_CHANGED, false, position, null);
    }

    /** Each line is an item. A drop-down starts at the first, a list at none. */
    private static void fill(AdapterView<?> view, String text) {
        String[] lines = text.isEmpty() ? new String[0] : text.split("\n", -1);
        boolean list = view instanceof ListView;
        ArrayAdapter<String> adapter = new ArrayAdapter<>(context,
                list ? android.R.layout.simple_list_item_activated_1 : android.R.layout.simple_spinner_item, lines) {
            @Override public View getView(int position, View old, ViewGroup parent) {
                TextView item = (TextView) super.getView(position, old, parent);
                item.setTextSize(TEXT_SIZE);
                return item;
            }
        };
        if (!list) adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        selections.put(view, list || lines.length == 0 ? -1 : 0);
        if (view instanceof ListView plain) { plain.clearChoices(); plain.setAdapter(adapter); }
        else ((Spinner) view).setAdapter(adapter);
    }

    static long items(long handle, byte[] lines) throws Exception {
        return call(() -> {
            fill((AdapterView<?>) view(handle), string(lines));
            return 1L;
        });
    }

    private static void select(View view, int position) {
        selections.put(view, position);
        if (view instanceof Spinner spinner) { spinner.setSelection(position, false); return; }
        ListView list = (ListView) view;
        if (position >= 0) {
            list.setItemChecked(position, true);
            if (position < list.getFirstVisiblePosition() || position > list.getLastVisiblePosition()) list.setSelection(position);
        } else {
            list.clearChoices();
            list.requestLayout();
        }
    }

    static long range(long handle, int minimum, int maximum, int value) throws Exception {
        return call(() -> {
            ProgressBar bar = (ProgressBar) view(handle);
            // Widen first, so that neither bound moves the other.
            bar.setMin(Math.min(minimum, bar.getMin()));
            bar.setMax(Math.max(maximum, bar.getMax()));
            bar.setMin(minimum);
            bar.setMax(maximum);
            bar.setProgress(value);
            return 1L;
        });
    }

    static long hint(long handle, boolean placeholder, byte[] text) throws Exception {
        return call(() -> {
            String hint = text.length == 0 ? null : string(text);
            if (placeholder) ((EditText) view(handle)).setHint(hint);
            else view(handle).setTooltipText(hint);
            return 1L;
        });
    }

    static long menus(long window, byte[] description) throws Exception {
        return call(() -> {
            Menus.describe(window, string(description));
            if (activity != null && top() == window) activity.invalidateOptionsMenu();
            return 1L;
        });
    }

    static long dialog(long handle, long window, int kind, byte[] title, byte[] detail, byte[] extensions) throws Exception {
        return call(() -> {
            Dialogs.show(handle, window, kind, string(title), string(detail), string(extensions));
            return 1L;
        });
    }

    static long dismiss(long handle) throws Exception {
        return call(() -> {
            Dialogs.dismiss(handle);
            return 1L;
        });
    }

    static long copy(byte[] text) throws Exception {
        return call(() -> {
            context.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("", string(text)));
            return 1L;
        });
    }

    /** Android lets only the application in front read the clipboard. */
    static long paste(long window) throws Exception {
        return call(() -> {
            ClipData clip = context.getSystemService(ClipboardManager.class).getPrimaryClip();
            CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
            event(window, CLIPBOARD_TEXT, false, 0, text == null ? null : text.toString().getBytes(StandardCharsets.UTF_8));
            return 1L;
        });
    }

    static long link(byte[] address) throws Exception {
        return call(() -> {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(string(address))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { context.startActivity(intent); } catch (ActivityNotFoundException error) { return 0L; }
            return 1L;
        });
    }

    private static int primaryText() {
        android.util.TypedValue value = new android.util.TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.textColorPrimary, value, true);
        return value.resourceId;
    }

    /** Refuses an insertion that would pass the contract's limit in code points. */
    private static CharSequence limit(CharSequence added, int start, int end, android.text.Spanned old, int from, int to,
                                      int most) {
        int length = Character.codePointCount(old, 0, old.length()) - Character.codePointCount(old, from, to)
            + Character.codePointCount(added, start, end);
        return length > most ? old.subSequence(from, to) : null;
    }

    private static View view(long handle) {
        View view = views.get(handle);
        if (view == null) throw new IllegalStateException("no view for handle " + handle);
        return view;
    }

    /** The layout which holds a container's children. */
    private static Box box(long handle) {
        Window window = windows.get(handle);
        if (window != null) return window.root;
        View view = view(handle);
        return view instanceof ScrollArea area ? area.content : (Box) view;
    }

    /** Sets the size a view asks its container for. A negative one is left to the view. */
    static long size(long handle, int width, int height) throws Exception {
        return call(() -> {
            View view = view(handle);
            Box.Slot slot = (Box.Slot) view.getLayoutParams();
            slot.fixedWidth = Math.round(width * density());
            slot.fixedHeight = Math.round(height * density());
            view.requestLayout();
            return 1L;
        });
    }

    /** Shows an encoded picture. Returns 0, keeping the old one, if it cannot be decoded. */
    static long image(long handle, byte[] encoded, int width, int height) throws Exception {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inScaled = false;
        options.inSampleSize = 1;
        while (Math.max(width, height) / options.inSampleSize > MAX_DRAWN_SIDE) options.inSampleSize *= 2;
        Bitmap bitmap;
        try { bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.length, options); }
        catch (OutOfMemoryError error) { return 0; }
        if (bitmap == null) return 0;
        return call(() -> {
            ((ImageView) view(handle)).setImageBitmap(bitmap);
            return 1L;
        });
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
            if (view(handle) instanceof ImageView picture) {
                picture.setContentDescription(text);
                return 1L;
            }
            if (!(view(handle) instanceof TextView)) { // Only assistive technology reads it.
                view(handle).setContentDescription(text);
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
            if (Menus.has(handle)) {
                Menus.check(handle, value == 1);
                if (activity != null) activity.invalidateOptionsMenu();
                return 1L;
            }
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
                    try {
                        ((CompoundButton) view).setChecked(value == 1);
                        if (view instanceof RadioButton button) clearOthers(button);
                    } finally { quiet = false; }
                    return 1L;
                }
                case 5 -> { box(handle).setSpacing(pixels(value)); return 1L; }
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
                case 13 -> { ((ScrollArea) view).request(Math.round(value * density())); return 1L; }
                case 15 -> { select(view, value); return 1L; }
                default -> throw new IllegalArgumentException("property " + property);
            }
            view.setLayoutParams(params);
            return 1L;
        });
    }

    static long read(long handle, int property) throws Exception {
        return call(() -> {
            if (Menus.has(handle)) return Menus.checked(handle) ? 1L : 0L;
            Window window = windows.get(handle);
            View view = window != null ? window.scroll : view(handle);
            switch (property) {
                case 4: return ((CompoundButton) view).isChecked() ? 1L : 0L;
                case 10: return view.hasFocus() && !(view instanceof Box) && window == null ? 1L : 0L;
                case 11: case 12:
                    if (!view.isLaidOut()) return -1L;
                    return (long) Math.round((property == 11 ? view.getWidth() : view.getHeight()) / density());
                case 13: return (long) Math.round(view.getScrollY() / density());
                case 14: return (long) Math.round(((ScrollArea) view).limit() / density());
                case 15: return (long) selections.get(view);
                case 16: return (long) ((ProgressBar) view).getProgress();
                default: throw new IllegalArgumentException("property " + property);
            }
        });
    }

    static long activate(long handle) throws Exception {
        return call(() -> {
            if (Menus.has(handle)) { Menus.choose(handle); return 1L; }
            view(handle).performClick(); // Its result only reports a click listener.
            return 1L;
        });
    }

    static long remove(long handle) throws Exception {
        return call(() -> {
            Window window = windows.remove(handle);
            if (window != null) {
                forget(window.root);
                Dialogs.forget(handle);
                Menus.forget(handle);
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
        forget(top, views.values());
        forget(top, selections.keySet());
    }
    private static void forget(View top, java.util.Collection<View> from) {
        from.removeIf(view -> {
            for (Object at = view; at instanceof View; at = ((View) at).getParent()) if (at == top) return true;
            return false;
        });
    }
}
