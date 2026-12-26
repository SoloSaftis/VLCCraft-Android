// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.*;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.widget.*;
import io.github.solosaftis.vlccraft.KeyFile.Result;
import java.io.*;
import java.net.URL;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;

final class KeySource extends DiscKeys {
    private static final String LANGUAGE = "bluray-keydb-language";
    static final String FOLDER = "Download";
    static final String NONE = "VLCCraft includes no keys. You can choose your own key file or download one on this page.";
    static final String INTRO = NONE;
    static final String HELP = "\n\nDownload or update\nUse this only for science and research, with discs you own. "
        + "Choose a language and read the warning first. The same button looks for a newer edition. The language "
        + "affects database titles, not movie audio.";
    static final String WARNING = "This downloads disc keys from an independent website that is not part of VLCCraft or "
        + "VideoLAN. We suggest using it only for science and research, with discs you own. In some countries it is "
        + "against the law to unlock protected discs, even your own. Check the rules where you live. The website "
        + "sees your internet address.";
    static final String ACCESS = " Use the download instead.";
    static final String ERROR = "Download failed or timed out. Check the connection and try again.";

    private Button edition, download;
    private volatile HttpsURLConnection transfer;

    KeySource(Activity activity, SharedPreferences prefs) { super(activity, prefs); }

    static String problem(SharedPreferences prefs, String reason) {
        String path = prefs.getString(PATH, "");
        return !path.isEmpty() && new File(path).isFile() ? reason : NONE;
    }

    @Override void addSources(LinearLayout box) {
        edition = button(box, "", this::chooseEdition);
        download = button(box, "Download or update KEYDB…", this::confirm);
    }

    @Override void refreshSources() {
        edition.setText("Language edition  ·  " + language());
        edition.setEnabled(!busy);
        download.setEnabled(!busy);
    }

    @Override void focus(boolean initial) { (initial ? edition : download).requestFocus(); }

    @Override String success(Result result) {
        return result == Result.CURRENT ? "No newer database available. Reopen the disc." : super.success(result);
    }

    @Override void cancel() {
        HttpsURLConnection running = transfer;
        if (running != null) new Thread(running::disconnect).start();
    }

    static String name(String path) {
        String code = new File(path).getParentFile().getName();
        int i = Arrays.asList(KeyDatabase.CODES).indexOf(code);
        return i < 0 ? "Local file" : KeyDatabase.LANGUAGES[i];
    }

    private String code() { return prefs.getString(LANGUAGE, "eng"); }
    private String language() {
        return KeyDatabase.LANGUAGES[Math.max(0, Arrays.asList(KeyDatabase.CODES).indexOf(code()))];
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

    /** The only way to start a download. Back and the first focus are Cancel. */
    private void confirm() {
        String code = code(), address = KeyDatabase.address(code);
        if (address == null) return;
        AlertDialog ask = new AlertDialog.Builder(activity).setTitle("Before you download")
            .setMessage(WARNING)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Download", (d, i) -> {
                File target = KeyFile.target(root, code);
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
}
