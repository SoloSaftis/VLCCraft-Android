// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.*;
import java.nio.file.*;

/** Local imports accept nonempty text without requiring a provider's header or row count. */
final class KeyFile {
    enum Result { INSTALLED, CURRENT, INVALID, FILE_SYSTEM }
    static final long MAX_DATA = 256L << 20;
    static final int MAX_LINE = 256 * 1024;

    static File target(File root, String folder) { return new File(new File(root, folder), "KEYDB.cfg"); }

    static class Scanner {
        long size;
        private int line;

        boolean feed(byte[] data, int count) {
            size += count;
            if (size > MAX_DATA) return false;
            for (int i = 0; i < count; i++) {
                if (data[i] == 0 || ++line > MAX_LINE) return false;
                if (data[i] == '\n') line = 0;
            }
            return true;
        }
    }

    /** Copies a file the user picked. Like the desktop, any readable text is accepted. */
    static Result importFile(InputStream in, File target) {
        File folder = target.getParentFile();
        if (!folder.isDirectory() && !folder.mkdirs()) return Result.FILE_SYSTEM;
        File next = new File(folder, "KEYDB.next");
        try {
            Scanner scanner = new Scanner();
            try (FileOutputStream out = new FileOutputStream(next)) {
                byte[] block = new byte[256 * 1024];
                for (int n; (n = in.read(block)) >= 0; ) {
                    if (!scanner.feed(block, n)) return Result.INVALID;
                    out.write(block, 0, n);
                }
                out.getFD().sync();
            }
            if (scanner.size == 0) return Result.INVALID;
            Files.move(next.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            return Result.INSTALLED;
        } catch (IOException e) {
            return Result.FILE_SYSTEM;
        } finally { next.delete(); }
    }
}
