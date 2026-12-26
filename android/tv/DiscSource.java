// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.*;
import java.util.*;

/** Small structure files of a disc. Video data never passes through here. */
interface DiscSource extends Closeable {
    /** File names in a folder, empty when it is missing. */
    List<String> list(String folder);
    /** Null when the file is missing, unreadable or larger than the limit. */
    byte[] read(String file, int limit);
    @Override void close();

    /** A readable disc folder, including a disc that Android mounted itself. */
    static DiscSource folder(File root) {
        return new DiscSource() {
            @Override public List<String> list(String folder) {
                File[] files = new File(root, folder).listFiles(File::isFile);
                List<String> names = new ArrayList<>();
                if (files != null) for (File file : files) names.add(file.getName());
                return names;
            }
            @Override public byte[] read(String name, int limit) {
                File file = new File(root, name);
                if (!file.isFile() || file.length() > limit) return null;
                try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                    byte[] data = new byte[(int) file.length()];
                    in.readFully(data);
                    return data;
                } catch (IOException | SecurityException unavailable) {
                    return null;
                }
            }
            @Override public void close() {}
        };
    }
}
