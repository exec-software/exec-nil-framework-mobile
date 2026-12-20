package software.exec.nilmobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.FileObserver;
import android.provider.OpenableColumns;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Messages, questions and file pickers. A dialog belongs to an activity, which
 * Android may replace at any time, so open ones are remembered and shown again.
 *
 * <p>The program works with paths, but Android hands out documents. An opened
 * document is copied to a private file. A saved one gets a private file too,
 * which is copied to the document each time the program has written it.
 *
 * <p>Main thread only, except for the copying.
 */
final class Dialogs {
    private static final int MESSAGE = 0, CONFIRM = 1, OPEN = 2, SAVE = 3;

    private static final class Dialog {
        long handle, window;
        int kind;
        String title, detail, extensions;
        AlertDialog shown;
        boolean picking;
    }

    /** A private file and the document that receives its content. */
    private static final class Saved {
        final File file;
        final Uri document;
        FileObserver observer;
        long time, size; // Of the content copied last.
        Saved(File file, Uri document) { this.file = file; this.document = document; }
    }

    private static final Map<Long, Dialog> open = new HashMap<>();
    private static final List<Saved> saved = new ArrayList<>(); // Guarded by itself.
    private static final ExecutorService copier = Executors.newSingleThreadExecutor();
    private static Context application;
    private static Activity activity;

    private Dialogs() {}

    static void attach(Activity next) {
        activity = next;
        if (application == null) {
            application = next.getApplicationContext();
            File old = directory(); // Files of a process that has ended.
            copier.execute(() -> delete(old));
        }
        for (Dialog dialog : new ArrayList<>(open.values())) present(dialog);
    }

    static void detach() {
        for (Dialog dialog : open.values()) if (dialog.shown != null) { hide(dialog); }
        activity = null;
    }

    private static void hide(Dialog dialog) {
        dialog.shown.setOnDismissListener(null);
        dialog.shown.dismiss();
        dialog.shown = null;
    }

    static void show(long handle, long window, int kind, String title, String detail, String extensions) {
        Dialog dialog = new Dialog();
        dialog.handle = handle; dialog.window = window; dialog.kind = kind;
        dialog.title = title; dialog.detail = detail; dialog.extensions = extensions;
        open.put(handle, dialog);
        present(dialog);
    }

    private static void present(Dialog dialog) {
        if (activity == null || dialog.shown != null || dialog.picking) return;
        if (dialog.kind == OPEN || dialog.kind == SAVE) { pick(dialog); return; }
        boolean[] accepted = {false};
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(dialog.title)
            .setPositiveButton(android.R.string.ok, (d, which) -> accepted[0] = true);
        if (!dialog.detail.isEmpty()) builder.setMessage(dialog.detail);
        if (dialog.kind == CONFIRM) builder.setNegativeButton(android.R.string.cancel, null);
        dialog.shown = builder.create();
        // Back and a tap outside dismiss it as well, as a refusal.
        dialog.shown.setOnDismissListener(d -> finish(dialog.handle, accepted[0], null));
        dialog.shown.show();
    }

    private static void finish(long handle, boolean accepted, String path) {
        if (open.remove(handle) == null) return;
        Ui.event(handle, Ui.DIALOG_FINISHED, accepted, 0, path == null ? null : path.getBytes(StandardCharsets.UTF_8));
    }

    static void dismiss(long handle) {
        Dialog dialog = open.get(handle);
        if (dialog == null) return;
        close(dialog);
        finish(handle, false, null);
    }

    /** A closed window's dialog disappears without an event. */
    static void forget(long window) {
        for (Dialog dialog : new ArrayList<>(open.values()))
            if (dialog.window == window) { open.remove(dialog.handle); close(dialog); }
    }

    private static void close(Dialog dialog) {
        if (dialog.shown != null) hide(dialog);
        if (dialog.picking && activity != null) activity.finishActivity(request(dialog.handle));
    }

    // Files ------------------------------------------------------------------

    private static int request(long handle) { return (int) (handle & 0xffff); }
    private static File directory() { return new File(application.getCacheDir(), "nil-documents"); }

    private static String type(String extension) {
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.toLowerCase(java.util.Locale.ROOT));
        return type == null ? "*/*" : type;
    }

    private static void pick(Dialog dialog) {
        Intent intent;
        if (dialog.kind == OPEN) {
            List<String> types = new ArrayList<>();
            for (String extension : dialog.extensions.split(",")) if (!extension.isEmpty()) types.add(type(extension));
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
            // One extension without a registered type would otherwise hide its files.
            if (!types.isEmpty() && !types.contains("*/*"))
                intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
        } else {
            String extension = dialog.detail.substring(dialog.detail.lastIndexOf('.') + 1);
            String type = dialog.detail.contains(".") ? type(extension) : "application/octet-stream";
            intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType(type.equals("*/*") ? "application/octet-stream" : type).putExtra(Intent.EXTRA_TITLE, dialog.detail);
        }
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        dialog.picking = true;
        try { activity.startActivityForResult(intent, request(dialog.handle)); }
        catch (ActivityNotFoundException error) {
            report("This device has no file picker", error);
            finish(dialog.handle, false, null);
        }
    }

    static void picked(int request, int result, Intent data) {
        Dialog found = null;
        for (Dialog dialog : open.values()) if (dialog.picking && request(dialog.handle) == request) found = dialog;
        if (found == null) return;
        Dialog dialog = found;
        Uri document = result == Activity.RESULT_OK && data != null ? data.getData() : null;
        if (document == null) { finish(dialog.handle, false, null); return; }
        copier.execute(() -> {
            File file = new File(new File(directory(), Long.toString(dialog.handle)), name(document));
            boolean ready;
            try {
                Files.createDirectories(file.getParentFile().toPath());
                if (dialog.kind == OPEN)
                    try (InputStream input = application.getContentResolver().openInputStream(document)) {
                        if (input == null) throw new IOException("the document has no content");
                        Files.copy(input, file.toPath());
                    }
                else watch(new Saved(file, document));
                ready = true;
            } catch (IOException | RuntimeException error) {
                report("The file could not be opened", error);
                ready = false;
            }
            boolean accepted = ready;
            Ui.post(() -> finish(dialog.handle, accepted, accepted ? file.getAbsolutePath() : null));
        });
    }

    /** The document's own name, reduced to something that is one valid file name here. */
    private static String name(Uri document) {
        String name = null;
        try (Cursor cursor = application.getContentResolver().query(document,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (RuntimeException error) { Log.w("nilapp", "document without a name", error); }
        if (name == null) name = "";
        name = name.replaceAll("[/\\x00-\\x1f]", "_");
        // File names hold 255 bytes. Keep the end, which has the extension.
        while (name.getBytes(StandardCharsets.UTF_8).length > 255) name = name.substring(name.offsetByCodePoints(0, 1));
        return name.isEmpty() || name.equals(".") || name.equals("..") ? "document" : name;
    }

    @SuppressWarnings("deprecation") // The constructor for File needs Android 10.
    private static void watch(Saved target) {
        target.observer = new FileObserver(target.file.getParent(), FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
            @Override public void onEvent(int event, String path) {
                if (target.file.getName().equals(path)) copier.execute(() -> store(target));
            }
        };
        synchronized (saved) { saved.add(target); }
        target.observer.startWatching();
    }

    /** Runs on the copier's thread only. */
    private static void store(Saved target) {
        long time = target.file.lastModified(), size = target.file.length();
        if (!target.file.isFile() || (time == target.time && size == target.size)) return;
        try (OutputStream output = application.getContentResolver().openOutputStream(target.document, "wt")) {
            if (output == null) throw new IOException("the document cannot be written");
            Files.copy(target.file.toPath(), output);
            target.time = time; target.size = size;
        } catch (IOException | RuntimeException error) {
            report(target.file.getName() + " could not be saved", error);
        }
    }

    /** Finishes copying before the process may end. Not on the main thread. */
    static void flush() {
        try {
            copier.submit(() -> {
                List<Saved> all;
                synchronized (saved) { all = new ArrayList<>(saved); }
                for (Saved target : all) store(target);
            }).get(20, TimeUnit.SECONDS);
        } catch (Exception error) { Log.e("nilapp", "saved files may be incomplete", error); }
    }

    private static void report(String message, Exception error) {
        Log.e("nilapp", message, error);
        Ui.post(() -> Toast.makeText(application, message, Toast.LENGTH_LONG).show());
    }

    private static void delete(File file) {
        File[] inner = file.listFiles();
        if (inner != null) for (File child : inner) delete(child);
        file.delete();
    }
}
