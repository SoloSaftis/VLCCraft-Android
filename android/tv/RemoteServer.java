// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

/** Listens for remote control on the local network. One command at a time per connection. */
final class RemoteServer implements Closeable {
    interface Handler {
        /** Called on a connection thread. Returns {status, text}. */
        Object[] run(String[] words);
        /** The first valid request of a connection. */
        void connected();
    }

    private static final int CONNECTIONS = 4, FAILURES = 5;
    static final long LOCK_MS = 60_000;
    private final ServerSocket listener;
    private final String token;
    private final Handler handler;
    private final SecureRandom random = new SecureRandom();
    private final Set<Socket> open = Collections.synchronizedSet(new HashSet<>());
    private final Map<InetAddress,long[]> failures = new HashMap<>();    // count, last time

    RemoteServer(int port, String token, Handler handler) throws IOException {
        if (!RemoteProtocol.usable(token)) throw new IOException("No token");
        this.token = token;
        this.handler = handler;
        listener = new ServerSocket();
        listener.setReuseAddress(true);
        listener.bind(new InetSocketAddress(port), 4);
        Thread thread = new Thread(this::accept, "remote-control");
        thread.setDaemon(true);
        thread.start();
    }

    int port() { return listener.getLocalPort(); }

    /** Addresses that a home router never forwards from the internet. */
    static boolean local(InetAddress a) {
        byte[] raw = a.getAddress();
        return a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() ||
            raw.length == 16 && (raw[0] & 0xfe) == 0xfc;
    }

    private void accept() {
        while (!listener.isClosed()) {
            try {
                Socket socket = listener.accept();
                if (!local(socket.getInetAddress()) || locked(socket.getInetAddress()) || open.size() >= CONNECTIONS) {
                    socket.close();
                    continue;
                }
                open.add(socket);
                Thread thread = new Thread(() -> serve(socket), "remote-connection");
                thread.setDaemon(true);
                thread.start();
            } catch (IOException e) {
                if (!listener.isClosed()) try { Thread.sleep(200); } catch (InterruptedException stop) { return; }
            }
        }
    }

    private synchronized boolean locked(InetAddress a) {
        long[] state = failures.get(a);
        if (state == null) return false;
        if (System.nanoTime() / 1_000_000 - state[1] > LOCK_MS) { failures.remove(a); return false; }
        return state[0] >= FAILURES;
    }

    private synchronized void failed(InetAddress a) {
        if (failures.size() > 256) failures.clear();
        long[] state = failures.computeIfAbsent(a, k -> new long[2]);
        state[0]++;
        state[1] = System.nanoTime() / 1_000_000;
    }

    private static String line(InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != '\n';) {
            if (c < 0) return null;
            // A slow sender must not hold a connection open.
            if (text.size() >= RemoteProtocol.LINE_LIMIT || System.nanoTime() > deadline) throw new IOException("Line");
            text.write(c);
        }
        return new String(text.toByteArray(), StandardCharsets.US_ASCII);
    }

    private void serve(Socket socket) {
        boolean trusted = false;
        try (Socket s = socket) {
            s.setTcpNoDelay(true);
            s.setSoTimeout(10_000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            RemoteProtocol protocol = new RemoteProtocol(token, random);
            out.write(protocol.greeting().getBytes(StandardCharsets.US_ASCII));
            while (!listener.isClosed()) {
                String line = line(in, System.nanoTime() + (trusted ? 1_800_000_000_000L : 10_000_000_000L));
                if (line == null) return;
                String[] words;
                try { words = protocol.request(line); }
                catch (RemoteProtocol.Denied e) {
                    if (e.getMessage().equals("token")) failed(s.getInetAddress());
                    out.write("DENIED\n".getBytes(StandardCharsets.US_ASCII));
                    return;
                }
                if (!trusted) {
                    trusted = true;
                    synchronized (this) { failures.remove(s.getInetAddress()); }
                    s.setSoTimeout(1_800_000);
                    handler.connected();
                }
                Object[] result = handler.run(words);
                out.write(protocol.reply((Integer) result[0], (String) result[1]).getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }
        } catch (IOException | RuntimeException closed) {
            // The peer went away or sent something else. There is nothing to answer.
        } finally { open.remove(socket); }
    }

    @Override public void close() {
        try { listener.close(); } catch (IOException ignored) {}
        List<Socket> now;
        synchronized (open) { now = new ArrayList<>(open); }
        for (Socket s : now) try { s.close(); } catch (IOException ignored) {}
    }
}
