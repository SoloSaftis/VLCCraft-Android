// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import io.github.solosaftis.vlccraft.core.Media;
import java.util.*;

/** Answers VLC's login and certificate questions. A saved login is sent without a question only when LoginRequests allows it. */
final class Logins implements Media.Prompts {
    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Long,AlertDialog> shown = new HashMap<>();
    /** Entered in this run without saving. */
    private static final Map<String,String[]> session = new HashMap<>();
    /** Shared, because conversions outlive the activity. */
    private static final LoginRequests requests = new LoginRequests();
    // Conversions can retain this list of choices without retaining the activity.
    static final class Servers {
        private final Set<String> choices = Collections.synchronizedSet(new TreeSet<>());
        LoginRequests.Request opening(String uri) {
            String server = Address.server(uri);
            if (Address.valid(server)) choices.add(server);
            return requests.start(uri);
        }
    }
    final Servers servers = new Servers();

    Logins(Activity a) { activity = a; }

    /** Call before VLC opens the address, and closed() once VLC has finished with it. */
    LoginRequests.Request opening(String uri) {
        return servers.opening(uri);
    }
    static void closed(LoginRequests.Request request) { requests.end(request); }

    static void remember(String uri, String user, String password) {
        synchronized (session) { session.put(Address.server(uri), new String[]{user, password}); }
        requests.changed(Address.server(uri));
    }
    static void forget(String server) { synchronized (session) { session.remove(server); } }
    /** For a direct HTTP request to the same server. */
    static String[] known(Activity a, String server) {
        synchronized (session) { if (session.containsKey(server)) return session.get(server); }
        return Secrets.get(a, server);
    }

    @Override public void login(long id, String title, String text, String user) {
        String only = requests.answer(title, text);
        String[] login = only == null ? null : known(activity, only);
        if (login != null) { Media.answer(id, login[0], login[1]); return; }
        main.post(() -> {
            if (activity.isDestroyed() || activity.isFinishing()) { Media.answer(id, null, null); return; }
            List<String> choices = new ArrayList<>(servers.choices);
            choices.add("Enter a login without saving");
            String warning = "Server unverified. Cancel if you are unsure who is asking.\n" + text;
            Runnable cancel = () -> { shown.remove(id); Media.answer(id, null, null); };
            AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(warning)
                .setItems(choices.toArray(new String[0]), (d, i) -> {
                    String server = i == choices.size() - 1 ? null : choices.get(i);
                    String[] saved = server == null ? null : known(activity, server);
                    boolean stored = server != null && Secrets.get(activity, server) != null;
                    shown.put(id, Ask.form(activity, "Send login?", warning +
                        (server == null ? "" : "\nLogin for " + server),
                        new Ask.Field[]{new Ask.Field("User name", saved == null ? user : saved[0], Ask.TEXT),
                            new Ask.Field("Password", saved == null ? "" : saved[1], Ask.SECRET)},
                        server == null ? null : "Save on this device, encrypted", stored, "Send login", v -> null, (v, save) -> {
                            shown.remove(id);
                            if (server != null) {
                                remember(server, v[0], v[1]);
                                if (save && !Secrets.save(activity, server, v[0], v[1]))
                                    android.widget.Toast.makeText(activity, "Could not save the login", android.widget.Toast.LENGTH_LONG).show();
                                else if (!save && stored) Secrets.remove(activity, server);
                            }
                            Media.answer(id, v[0], v[1]);
                        }, cancel));
                }).setNegativeButton("Cancel", (d, i) -> cancel.run()).setOnCancelListener(d -> cancel.run()).show();
            shown.put(id, dialog);
        });
    }

    @Override public void question(long id, String title, String text, String cancel, String first, String second) {
        main.post(() -> {
            if (activity.isDestroyed() || activity.isFinishing()) { Media.answer(id, 0); return; }
            AlertDialog.Builder b = new AlertDialog.Builder(activity).setTitle(title).setMessage(text)
                .setNegativeButton(cancel.isEmpty() ? "Cancel" : cancel, null)
                .setOnDismissListener(d -> { shown.remove(id); Media.answer(id, 0); });
            if (first != null) b.setPositiveButton(first, (d, i) -> Media.answer(id, 1));
            if (second != null) b.setNeutralButton(second, (d, i) -> Media.answer(id, 2));
            AlertDialog dialog = b.show();
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
            shown.put(id, dialog);
        });
    }

    @Override public void dismissed(long id) {
        main.post(() -> {
            AlertDialog d = shown.remove(id);
            if (d != null) d.dismiss();
        });
    }
}
