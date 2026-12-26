// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.*;
import java.util.*;

/** Only filesystem paths readable by this app. No raw devices or mount operations. */
final class MountedDisc {
    enum Kind { DVD, BLURAY, DIRECTORY, VIDEO }
    final File path;
    final Kind kind;

    private MountedDisc(File path, Kind kind) {
        this.path = path;
        this.kind = kind;
    }

    static File opticalMount(String line) {
        int split = line.indexOf(" - ");
        if (split < 0) return null;
        String fs = line.substring(split + 3);
        if (!fs.startsWith("udf ") && !fs.startsWith("iso9660 ")) return null;
        String[] fields = line.substring(0, split).split(" ");
        if (fields.length < 5) return null;
        String path = fields[4].replace("\\040", " ").replace("\\011", "\t")
                .replace("\\012", "\n").replace("\\134", "\\");
        return path.startsWith("/") && path.length() > 1 ? new File(path) : null;
    }

    static void addOpticalMounts(Set<File> volumes) {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/mountinfo"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                File mount = opticalMount(line);
                if (mount != null) volumes.add(mount);
            }
        } catch (IOException | SecurityException ignored) {
            // StorageManager can still provide public volumes.
        }
    }

    private static boolean marker(File root, String name) throws IOException {
        File f = new File(root, name);
        return f.isFile() && f.canRead() && f.getCanonicalFile().equals(f);
    }

    static List<MountedDisc> scan(File directory) throws IOException {
        File root = directory.getCanonicalFile();
        File[] files = root.listFiles();
        if (files == null) throw new IOException("Volume unavailable");
        List<MountedDisc> rows = new ArrayList<>();
        if (marker(root, "VIDEO_TS/VIDEO_TS.IFO")) rows.add(new MountedDisc(root, Kind.DVD));
        if (marker(root, "BDMV/index.bdmv")) rows.add(new MountedDisc(root, Kind.BLURAY));
        Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        for (File f : files) {
            if (f.isHidden() || !f.canRead() || !f.getCanonicalFile().equals(f)) continue;
            if (f.isDirectory()) rows.add(new MountedDisc(f, Kind.DIRECTORY));
            else if (f.isFile() && f.getName().toLowerCase(Locale.ROOT)
                    .matches(".*[.](vob|m2ts|mts|ts|mpeg|mpg|mkv|mp4|webm|avi|mov|m4v|iso)"))
                rows.add(new MountedDisc(f, Kind.VIDEO));
        }
        return rows;
    }
}
