// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import io.github.solosaftis.vlccraft.KeyDatabase.Result;
import io.github.solosaftis.vlccraft.core.OpticalDrive;
import java.io.*;
import java.net.URL;
import java.util.*;
import java.util.function.Consumer;
import javax.net.ssl.HttpsURLConnection;

/**
 * The desktop player's Blu-ray disc keys dialog for a remote control. Databases
 * live in private storage that Android does not back up. Their contents are
 * never logged, and a download starts only after the user confirms it.
 */
final class DiscKeys {
    static final int PICK = 15;
    private static final String PATH = "bluray-keydb", LANGUAGE = "bluray-keydb-language";
    private static DiscKeys current;
    private final Activity activity;
    private final SharedPreferences prefs;
    private final File root;
    private final Handler main = new Handler(Looper.getMainLooper());
    private AlertDialog dialog;
    private TextView notice, status;
    private Button selection, choose, clear, edition, download, remove;
    private volatile HttpsURLConnection transfer;
    private volatile boolean closed;
    private boolean busy;

    private DiscKeys(Activity activity, SharedPreferences prefs) {
        this.activity = activity;
        this.prefs = prefs;
        root = root(activity);
    }

    private static File root(Context c) { return new File(c.getNoBackupFilesDir(), "DiscKeys"); }

    /** Passes the selected database to the engine. Call on a worker. */
    static void arguments(Context context, SharedPreferences prefs, List<String> options) throws IOException {
        OpticalDrive.prepare(context);
        String path = prefs.getString(PATH, "");
        if (!path.isEmpty() && new File(path).isFile()) options.add("--bluray-keydb=" + path);
    }

    static String label(SharedPreferences prefs) {
        String path = prefs.getString(PATH, "");
        return "Blu-ray disc keys  ·  " + (path.isEmpty() || !new File(path).isFile() ? "None" : name(path));
    }

    private static String name(String path) {
        String code = new File(path).getParentFile().getName();
        int i = Arrays.asList(KeyDatabase.CODES).indexOf(code);
        return i < 0 ? "Local file" : KeyDatabase.LANGUAGES[i];
    }

    static AlertDialog show(Activity a, SharedPreferences prefs, String reason) {
        if (current != null && current.activity == a && current.dialog.isShowing()) {
            current.reason(reason);
            return current.dialog;
        }
        current = new DiscKeys(a, prefs);
        return current.open(reason);
    }

    /** Result of the system file picker. */
    static void picked(Activity a, Uri uri) {
        DiscKeys keys = current;
        if (keys == null || keys.activity != a || !keys.dialog.isShowing()) return;
        keys.copy(() -> a.getContentResolver().openInputStream(uri));
    }

    private int dp(int v) { return Math.round(v * activity.getResources().getDisplayMetrics().density); }

    private TextView text(String value, int size, int color) {
        TextView v = new TextView(activity);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        return v;
    }

    private Button button(LinearLayout box, String label, Runnable action) {
        Button b = new Button(activity);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setTextColor(new android.content.res.ColorStateList(
            new int[][]{{-android.R.attr.state_enabled}, {}}, new int[]{Theme.p.muted, Theme.p.text}));
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setPadding(dp(16), 0, dp(16), 0);
        GradientDrawable focus = new GradientDrawable();
        focus.setColor(Theme.p.selected);
        focus.setStroke(dp(2), Theme.p.accent);
        focus.setCornerRadius(dp(10));
        GradientDrawable plain = new GradientDrawable();
        plain.setColor(Theme.p.field);
        plain.setCornerRadius(dp(10));
        StateListDrawable back = new StateListDrawable();
        back.addState(new int[]{android.R.attr.state_focused}, focus);
        back.addState(new int[]{android.R.attr.state_pressed}, focus);
        back.addState(new int[]{}, plain);
        b.setBackground(back);
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(46));
        p.topMargin = dp(6);
        box.addView(b, p);
        return b;
    }

    private void reason(String reason) {
        notice.setText(reason == null ? "" : reason);
        notice.setVisibility(reason == null || reason.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private AlertDialog open(String reason) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(28), dp(22), dp(28), dp(22));
        TextView title = text("Blu-ray disc keys", 23, Theme.p.text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        notice = text("", 16, Theme.p.accent);
        notice.setTypeface(Typeface.DEFAULT_BOLD);
        notice.setPadding(0, dp(8), 0, 0);
        box.addView(notice);
        reason(reason);
        TextView help = text("Choose a local KEYDB.cfg or download a language edition, then reopen the disc.",
            15, Theme.p.muted);
        help.setPadding(0, dp(8), 0, dp(6));
        box.addView(help);
        edition = button(box, "", this::chooseEdition);
        download = button(box, "Download or update KEYDB…", this::confirm);
        selection = button(box, "", this::chooseInstalled);
        choose = button(box, "Choose a local file…", this::choose);
        clear = button(box, "Use default (no database)", () -> {
            prefs.edit().remove(PATH).apply();
            refresh("No custom database selected. Stored files were kept.");
        });
        remove = button(box, "Delete stored databases…", this::confirmRemoval);
        button(box, "Help", () -> new AlertDialog.Builder(activity).setTitle("Blu-ray disc keys").setMessage(
            "Download or update\nSelect a language and confirm the download. VLCCraft checks the archive before "
            + "replacing its own copy. Use the same button to check for a newer edition. The language affects "
            + "database titles, not movie audio.\n\nUse a local file\nChoose a KEYDB.cfg in Download or on a USB "
            + "disk. Extract ZIP files first. VLCCraft keeps its own private copy.\n\nRetry playback\nReopen the "
            + "disc from Home. If playback still fails, the database may not cover this disc or the drive may be "
            + "incompatible.").setPositiveButton("Close", null).show());
        button(box, "Close", () -> dialog.dismiss());
        status = text("", 15, Theme.p.accent);
        status.setMinLines(2);
        status.setPadding(0, dp(12), 0, 0);
        box.addView(status);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        scroll.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{Theme.p.panel, Theme.p.base}));
        dialog = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_NoActionBar).create();
        dialog.show();
        dialog.setContentView(scroll);
        int screen = activity.getResources().getDisplayMetrics().widthPixels;
        dialog.getWindow().setLayout(Math.min(screen, dp(620)), -2);
        dialog.setOnDismissListener(d -> {
            closed = true;
            HttpsURLConnection running = transfer;
            if (running != null) new Thread(running::disconnect).start();
            if (current == this) current = null;
        });
        refresh(null);
        edition.requestFocus();
        return dialog;
    }

    private String code() { return prefs.getString(LANGUAGE, "eng"); }
    private String language() {
        return KeyDatabase.LANGUAGES[Math.max(0, Arrays.asList(KeyDatabase.CODES).indexOf(code()))];
    }

    private List<File> stored() {
        List<File> files = new ArrayList<>();
        File[] folders = root.listFiles(File::isDirectory);
        if (folders != null) for (File f : folders) {
            File database = new File(f, "KEYDB.cfg");
            if (database.isFile()) files.add(database);
        }
        return files;
    }

    private void refresh(String message) {
        String path = prefs.getString(PATH, "");
        File file = new File(path);
        boolean found = !path.isEmpty() && file.isFile() && file.length() > 0;
        edition.setText("Language edition  ·  " + language());
        selection.setText("Database in use  ·  " + (found ? name(path) : "None"));
        List<File> stored = stored();
        for (Button b : new Button[]{edition, download, choose}) b.setEnabled(!busy);
        selection.setEnabled(!busy && !stored.isEmpty());
        clear.setEnabled(!busy && !path.isEmpty());
        remove.setEnabled(!busy && !stored.isEmpty());
        status.setText(message != null ? message
            : path.isEmpty() ? "No custom database selected."
            : !found ? "The selected database is missing. Choose another one."
            : String.format(Locale.ROOT, "File found, %.1f MB, installed %s. Disc compatibility is checked during playback.",
                file.length() / 1e6, android.text.format.DateFormat.getDateFormat(activity).format(new Date(file.lastModified()))));
    }

    private void chooseEdition() {
        String[] labels = KeyDatabase.LANGUAGES.clone();
        int row = Math.max(0, Arrays.asList(KeyDatabase.CODES).indexOf(code()));
        labels[row] = "✓  " + labels[row];
        Panel.showAt(activity, "Database language edition", labels, row, i -> {
            prefs.edit().putString(LANGUAGE, KeyDatabase.CODES[i]).apply();
            refresh(null);
        });
    }

    private void chooseInstalled() {
        List<File> files = stored();
        String[] labels = new String[files.size()];
        for (int i = 0; i < labels.length; i++) {
            String path = files.get(i).getPath();
            labels[i] = (path.equals(prefs.getString(PATH, "")) ? "✓  " : "") + name(path);
        }
        Panel.show(activity, "Stored databases", labels, i -> select(files.get(i), "Database selected. Reopen the disc."));
    }

    private void select(File file, String message) {
        prefs.edit().putString(PATH, file.getPath()).apply();
        refresh(message);
    }

    private void confirmRemoval() {
        new AlertDialog.Builder(activity).setTitle("Delete stored databases?")
            .setMessage("Deletes the key databases that VLCCraft keeps on this device. Your own original files are not touched.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete", (d, i) -> {
                boolean ok = true;
                for (File f : stored()) ok &= f.delete();
                prefs.edit().remove(PATH).apply();
                refresh(ok ? "Stored databases deleted." : "Some files could not be deleted.");
            }).show();
    }

    // Background work reports back only while this window is open.
    private void run(String message, java.util.concurrent.Callable<Result> work, File target) {
        busy = true;
        refresh(message);
        new Thread(() -> {
            Result result;
            try { result = work.call(); }
            catch (Exception e) { result = null; }
            Result got = result;
            main.post(() -> {
                if (closed || activity.isDestroyed()) return;
                busy = false;
                if (got == Result.INSTALLED) select(target, "Database installed. Reopen the disc.");
                else if (got == Result.CURRENT) select(target, "No newer database available. Reopen the disc.");
                else refresh(got == Result.INVALID ? "Database validation failed. The existing file was kept."
                    : got == Result.FILE_SYSTEM ? "The database could not be saved. Check the free space on this device."
                    : "Download failed or timed out. Check the connection and try again.");
                download.requestFocus();
            });
        }, "disc-keys").start();
    }

    private void confirm() {
        String code = code(), address = KeyDatabase.address(code);
        if (address == null) return;
        AlertDialog ask = new AlertDialog.Builder(activity).setTitle("Download disc database")
            .setMessage("Download the " + language() + " database from FindVUK (" + KeyDatabase.HOST + ")?\n\n"
                + "Only download data you are authorized to use. The provider sees your IP address and language "
                + "choice. No disc identifiers or local keys are sent. A newer version replaces only VLCCraft's "
                + "own copy on this device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Download", (d, i) -> {
                File target = KeyDatabase.target(root, code);
                run("Connecting to FindVUK…", () -> fetch(address, target), target);
            }).show();
        ask.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    private void progress(String message) { main.post(() -> { if (!closed && busy) status.setText(message); }); }

    private Result fetch(String address, File target) throws IOException {
        if (!root.isDirectory() && !root.mkdirs()) return Result.FILE_SYSTEM;
        File archive = new File(root, "download.zip");
        long deadline = SystemClock.elapsedRealtime() + 180000;
        HttpsURLConnection http = (HttpsURLConnection)new URL(address).openConnection();
        transfer = http;
        try {
            http.setInstanceFollowRedirects(false);
            http.setUseCaches(false);
            http.setConnectTimeout(20000);
            http.setReadTimeout(20000);
            // Ask for the archive as it is stored, so its size can be checked.
            http.setRequestProperty("Accept-Encoding", "identity");
            http.setRequestProperty("User-Agent", "Mozilla/5.0");
            if (closed || http.getResponseCode() != 200) return null;
            long length = http.getContentLengthLong(), total = 0, shown = 0;
            if (length == 0 || length > KeyDatabase.MAX_ARCHIVE) return Result.INVALID;
            try (InputStream in = http.getInputStream(); FileOutputStream out = new FileOutputStream(archive)) {
                byte[] block = new byte[64 * 1024];
                for (int n; (n = in.read(block)) >= 0; ) {
                    total += n;
                    if (total > KeyDatabase.MAX_ARCHIVE) return Result.INVALID;
                    if (closed || SystemClock.elapsedRealtime() > deadline) return null;
                    try { out.write(block, 0, n); }
                    catch (IOException e) { return Result.FILE_SYSTEM; }
                    if (total - shown > 256 * 1024) {
                        shown = total;
                        progress(String.format(Locale.ROOT, "Downloading from FindVUK… %.1f MiB", total / 1048576.0));
                    }
                }
            }
            if (length > 0 && length != total) return Result.INVALID;
            progress("Checking the database…");
            return KeyDatabase.install(archive, target);
        } finally {
            transfer = null;
            http.disconnect();
            archive.delete();
        }
    }

    private interface Source { InputStream open() throws IOException; }

    private void copy(Source source) {
        File target = KeyDatabase.target(root, "local");
        run("Copying the database…", () -> {
            try (InputStream in = source.open()) {
                return in == null ? Result.FILE_SYSTEM : KeyDatabase.importFile(in, target);
            } catch (IOException | SecurityException e) { return Result.FILE_SYSTEM; }
        }, target);
    }

    // Android hides files that are not media, so browsing needs its own access.
    private boolean fileAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return activity.checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE")
            == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void choose() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        ComponentName picker = pick.resolveActivity(activity.getPackageManager());
        if (picker != null && !"com.android.tv.frameworkpackagestubs".equals(picker.getPackageName())) {
            try { activity.startActivityForResult(pick, PICK); return; }
            catch (ActivityNotFoundException | SecurityException ignored) {}
        }
        if (fileAccess()) { roots(); return; }
        if (Build.VERSION.SDK_INT < 30) {
            activity.requestPermissions(new String[]{"android.permission.READ_EXTERNAL_STORAGE"}, PICK);
            return;
        }
        new AlertDialog.Builder(activity).setTitle("Allow access to files")
            .setMessage("Android hides KEYDB.cfg from apps until you allow access to all files. VLCCraft uses it "
                + "only to browse for the database. You can turn it off again afterwards.\n\nIn the next screen, "
                + "turn on VLCCraft, press Back and choose the file again.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open settings", (d, i) -> {
                try {
                    activity.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName())));
                } catch (ActivityNotFoundException | SecurityException e) {
                    refresh("This device has no file access setting. Use the download instead.");
                }
            }).show();
    }

    private void roots() {
        Map<String, File> places = new LinkedHashMap<>();
        places.put("Download", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS));
        for (StorageVolume v : activity.getSystemService(StorageManager.class).getStorageVolumes()) {
            File f = null;
            if (Build.VERSION.SDK_INT >= 30) f = v.getDirectory();
            else if (v.isPrimary()) f = Environment.getExternalStorageDirectory();
            else if (v.getUuid() != null) f = new File("/storage", v.getUuid());
            if (f != null && f.isDirectory()) places.put(v.getDescription(activity), f);
        }
        String[] labels = places.keySet().toArray(new String[0]);
        Panel.show(activity, "Where is KEYDB.cfg?", labels, i -> browse(places.get(labels[i]), places.get(labels[i])));
    }

    private void browse(File top, File folder) {
        File[] all = folder.listFiles(f -> !f.isHidden()
            && (f.isDirectory() || f.getName().toLowerCase(Locale.ROOT).endsWith(".cfg")));
        List<File> files = new ArrayList<>();
        if (all != null) Collections.addAll(files, all);
        files.sort(Comparator.comparing((File f) -> f.isDirectory())
            .thenComparing(f -> f.getName().toLowerCase(Locale.ROOT)));
        List<String> labels = new ArrayList<>();
        labels.add("↑  " + (folder.equals(top) ? "Other places" : "Up"));
        boolean any = false;
        for (File f : files) {
            any |= f.isFile();
            labels.add(f.isDirectory() ? f.getName() + "/" : f.getName());
        }
        Panel.showAt(activity, any ? folder.getName() : folder.getName() + "  ·  No .cfg file here",
            labels.toArray(new String[0]), files.isEmpty() ? 0 : 1, i -> {
                if (i == 0) {
                    if (folder.equals(top)) roots(); else browse(top, folder.getParentFile());
                    return;
                }
                File f = files.get(i - 1);
                if (f.isDirectory()) browse(top, f);
                else copy(() -> new FileInputStream(f));
            });
    }

    static void permission(Activity a, boolean granted) {
        if (current == null || current.activity != a || !current.dialog.isShowing()) return;
        if (granted) current.roots();
        else current.refresh("File access was not allowed. Use the download instead.");
    }
}
