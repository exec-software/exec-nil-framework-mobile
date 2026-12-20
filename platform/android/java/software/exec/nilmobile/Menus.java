package software.exec.nilmobile;

import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.SubMenu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A window's menus, shown as the activity's options menu. ui_provider.cpp
 * sends a complete description whenever an entry changed; whether an item is
 * checked is kept here, because the user changes it. Main thread only.
 */
final class Menus {
    private static final int MENU = 18, ITEM = 19, CHECK = 20; // Others are separators.
    private static final int CONTROL = 1, SHIFT = 2, ALT = 4;
    private static final int FUNCTION = 0x100, DELETE = 0x200; // As in ui_controls.hpp.

    private static final class Entry {
        long handle;
        int kind, modifiers, key;
        boolean enabled, checked;
        String label;
    }

    private static final Map<Long, List<Entry>> windows = new HashMap<>();
    private static final Map<Long, Entry> items = new HashMap<>();

    private Menus() {}

    static void describe(long window, String description) {
        List<Entry> entries = new ArrayList<>();
        Map<Long, Entry> before = new HashMap<>();
        for (Entry old : forget(window)) before.put(old.handle, old);
        for (String line : description.split("\n")) {
            if (line.isEmpty()) continue;
            String[] fields = line.split("\t", 6);
            Entry entry = new Entry();
            entry.kind = Integer.parseInt(fields[0]);
            entry.handle = Long.parseLong(fields[1]);
            entry.enabled = fields[2].equals("1");
            entry.modifiers = Integer.parseInt(fields[3]);
            entry.key = Integer.parseInt(fields[4]);
            entry.label = fields[5];
            Entry old = before.get(entry.handle);
            entry.checked = old != null && old.checked;
            entries.add(entry);
            if (entry.kind == ITEM || entry.kind == CHECK) items.put(entry.handle, entry);
        }
        windows.put(window, entries);
    }

    static List<Entry> forget(long window) {
        List<Entry> old = windows.remove(window);
        if (old == null) return List.of();
        for (Entry entry : old) items.remove(entry.handle);
        return old;
    }

    static boolean has(long handle) { return items.containsKey(handle); }
    static boolean checked(long handle) { return items.get(handle).checked; }
    static void check(long handle, boolean checked) { items.get(handle).checked = checked; }

    static void choose(long handle) {
        Entry entry = items.get(handle);
        if (entry == null || !entry.enabled) return;
        if (entry.kind == CHECK) entry.checked = !entry.checked;
        Ui.event(handle, entry.kind == CHECK ? Ui.TOGGLED : Ui.CLICKED, entry.checked, 0, null);
    }

    /** A window's only menu becomes the options menu itself; several become its submenus. */
    static void fill(long window, Menu options) {
        List<Entry> entries = windows.getOrDefault(window, List.of());
        int menus = 0, group = 0;
        for (Entry entry : entries) if (entry.kind == MENU) menus++;
        Menu target = options;
        options.setGroupDividerEnabled(true);
        for (Entry entry : entries) {
            if (entry.kind == MENU) {
                if (menus < 2) continue;
                SubMenu inner = options.addSubMenu(0, Menu.NONE, Menu.NONE, entry.label);
                inner.getItem().setEnabled(entry.enabled);
                inner.setGroupDividerEnabled(true);
                target = inner;
            } else if (entry.kind != ITEM && entry.kind != CHECK) group++;
            else {
                MenuItem item = target.add(group, Menu.NONE, Menu.NONE, entry.label);
                item.setEnabled(entry.enabled);
                item.setCheckable(entry.kind == CHECK);
                item.setChecked(entry.checked);
                // Shown beside the item when a keyboard is attached.
                if (entry.key > 0 && entry.key < FUNCTION)
                    item.setAlphabeticShortcut(Character.toLowerCase((char) entry.key), meta(entry.modifiers));
                item.setOnMenuItemClickListener(chosen -> { choose(entry.handle); return true; });
            }
        }
    }

    private static int meta(int modifiers) {
        return ((modifiers & CONTROL) != 0 ? KeyEvent.META_CTRL_ON : 0)
            | ((modifiers & SHIFT) != 0 ? KeyEvent.META_SHIFT_ON : 0)
            | ((modifiers & ALT) != 0 ? KeyEvent.META_ALT_ON : 0);
    }

    /** Handles every shortcut, including function keys, which Android menus do not support. */
    static boolean shortcut(long window, KeyEvent event) {
        int code = event.getKeyCode(), key;
        if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) key = 'A' + code - KeyEvent.KEYCODE_A;
        else if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) key = '0' + code - KeyEvent.KEYCODE_0;
        else if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F12) key = FUNCTION + 1 + code - KeyEvent.KEYCODE_F1;
        else if (code == KeyEvent.KEYCODE_FORWARD_DEL) key = DELETE;
        else return false;
        for (Entry entry : windows.getOrDefault(window, List.of())) {
            if (entry.key != key || !event.hasModifiers(meta(entry.modifiers))) continue;
            if (!entry.enabled) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) choose(entry.handle);
            return true;
        }
        return false;
    }
}
