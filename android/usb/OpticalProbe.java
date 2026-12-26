// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.usb;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Single-session, LUN zero Bulk-Only probe. Call on a worker with exclusive access. */
public final class OpticalProbe {
    public interface Pipe {
        int send(byte[] data) throws IOException;
        int receive(byte[] data) throws IOException;
        void reset() throws IOException;
    }

    private final Pipe pipe;
    private int tag;
    private long sectors;
    private byte[] window;
    private long windowStart;
    private long nextDvdRead;
    private boolean pacing;

    private void paceDvd(int bytes) throws IOException {
        long now = System.nanoTime();
        while (pacing && nextDvdRead - now > 0) {
            long delay = nextDvdRead - now;
            try { Thread.sleep(delay / 1000000, (int)(delay % 1000000)); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Drive read cancelled", e);
            }
            now = System.nanoTime();
        }
        pacing = true;
        // Limit even small random USB requests. Never accumulate idle credit.
        nextDvdRead = now + Math.max(4000000L, bytes * 1000000000L / 1500000L);
    }
    public synchronized long size() { return sectors * 2048; }

    private static final class TransferFailure extends IOException {
        TransferFailure(String message) { super(message); }
    }

    private synchronized byte[] blocks(long lba, int count) throws IOException {
        if (count < 1 || count > 64 || lba < 0 || lba > sectors - count)
            throw new IOException("Invalid sector range");
        byte[] cdb = ByteBuffer.allocate(10).put((byte)0x28).put((byte)0)
            .putInt((int)lba).put((byte)0).putShort((short)count).array();
        boolean dvd = medium == Medium.DVD;
        for (int attempt = 0; ; attempt++) {
            if (dvd) paceDvd(count * 2048);
            try { return read(cdb, count * 2048); }
            catch (IOException e) {
                if (dvd) nextDvdRead = System.nanoTime() + 250000000L;
                // Only repeat incomplete transfers. Never retry device refusals,
                // broken protocol state or a failed transport reset.
                if (!(e instanceof TransferFailure) || attempt >= 2 || e.getSuppressed().length != 0)
                    throw e;
                try { Thread.sleep(250L << attempt); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Drive read cancelled", interrupted);
                }
            }
        }
    }

    public synchronized int readAt(long offset, int length, byte[] out) throws IOException {
        if (offset < 0 || length < 0 || length > out.length) throw new IOException("Invalid read");
        if (offset >= size()) return 0;
        int wanted = (int)Math.min(size() - offset, length);
        int done = 0;
        // A bounded last transfer serves overlapping requests. Never speculate
        // beyond the requested sectors or allocate a buffer proportional to LBA.
        int limit = medium == Medium.DVD ? 16 : 32;
        while (done < wanted) {
            long index = offset - windowStart;
            if (window == null || index < 0 || index >= window.length) {
                long lba = offset / 2048;
                int skip = (int)(offset % 2048);
                int span = Math.min(wanted - done, limit * 2048 - skip);
                window = null;
                window = blocks(lba, (span + skip + 2047) / 2048);
                windowStart = lba * 2048L;
                index = skip;
            }
            int take = Math.min(wanted - done, window.length - (int)index);
            System.arraycopy(window, (int)index, out, done, take);
            offset += take;
            done += take;
        }
        return done;
    }

    public enum Medium { DVD, BLURAY, OTHER }
    private Medium medium = Medium.OTHER;
    public synchronized Medium medium() { return medium; }

    public synchronized String describe() throws IOException {
        if (sectors == 0) throw new IOException("Identify optical drive first");
        byte[] data = read(new byte[]{0x46,0,0,0,0,0,0,0,8,0},8);
        int profile = Short.toUnsignedInt(ByteBuffer.wrap(data).getShort(6));
        medium = Medium.OTHER;
        switch (profile) {
            case 0x10: case 0x11: case 0x12: case 0x13: case 0x14: case 0x15:
            case 0x16: case 0x17: case 0x18: case 0x1a: case 0x1b: case 0x2a: case 0x2b:
                medium = Medium.DVD; break;
            case 0x40: case 0x41: case 0x42: case 0x43:
                medium = Medium.BLURAY; break;
        }
        String type;
        switch(profile) {
            case 0x08: type = "CD-ROM"; break;
            case 0x09: type = "CD-R"; break;
            case 0x0a: type = "CD-RW"; break;
            case 0x10: type = "DVD-ROM"; break;
            case 0x40: type = "BD-ROM"; break;
            case 0x41: case 0x42: type = "BD-R"; break;
            case 0x43: type = "BD-RE"; break;
            default: type = medium == Medium.DVD
                ? "Recordable DVD" : "Other media";
        }
        String fs = "";
        byte[] header = blocks(16, 8);
        for (int pos = 1; pos < header.length; pos += 2048) {
            String id = new String(header, pos, 5, java.nio.charset.StandardCharsets.US_ASCII);
            if (id.equals("NSR02") || id.equals("NSR03") || id.equals("CD001")) {
                if (!fs.contains(id)) fs += "  " + id;
            }
        }
        return String.format(java.util.Locale.ROOT, "%s  ·  MMC 0x%04x  ·  %.2f GB%s",type,profile,size()/1e9,fs);
    }

    public OpticalProbe(Pipe pipe) { this.pipe = pipe; }

    private byte[] read(byte[] cdb, int size) throws IOException {
        byte[] data = new byte[size], status = new byte[13];
        ByteBuffer command = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN);
        command.putInt(0x43425355).putInt(++tag).putInt(size).put((byte)128)
               .put((byte)0).put((byte)cdb.length).put(cdb);
        int result, actual, residue;
        try {
            if (pipe.send(command.array()) != 31) throw new IOException("Short command");
            actual = pipe.receive(data);
            if (actual < 0 || actual > size) throw new TransferFailure("Data transfer failed");
            if (pipe.receive(status) != 13) throw new IOException("Missing status");
            ByteBuffer csw = ByteBuffer.wrap(status).order(ByteOrder.LITTLE_ENDIAN);
            if (csw.getInt() != 0x53425355 || csw.getInt() != tag)
                throw new IOException("Invalid status signature or tag");
            residue = csw.getInt();
            result = csw.get();
            if (result < 0 || result > 1 || residue < 0 || residue > size)
                throw new IOException("Bulk transport phase error");
        } catch (IOException failure) {
            try { pipe.reset(); } catch (IOException recovery) { failure.addSuppressed(recovery); }
            throw failure;
        }
        if (result == 1) {
            if (cdb[0] == 3) throw new IOException("REQUEST SENSE failed");
            byte[] sense = read(new byte[]{3,0,0,0,18,0}, 18);
            int kind = sense[0] & 127;
            if (kind != 112 && kind != 113) throw new IOException("Unexpected sense format");
            throw new IOException(String.format("SCSI sense %02x/%02x/%02x",
                sense[2] & 15, sense[12], sense[13]));
        }
        if (actual != size || residue != 0) throw new TransferFailure("Incomplete response");
        return data;
    }

    /** Test a data DVD or BD. Never write media or send authentication commands. */
    public synchronized byte[] sector16() throws IOException {
        window = null;
        sectors = 0;
        medium = Medium.OTHER;
        byte[] id = read(new byte[]{0x12,0,0,0,36,0}, 36);
        if ((id[0] & 255) != 5 || (id[4] & 255) < 31)
            throw new IOException("No connected optical peripheral");
        ByteBuffer capacity = ByteBuffer.wrap(read(new byte[]{0x25,0,0,0,0,0,0,0,0,0}, 8));
        if (Integer.toUnsignedLong(capacity.getInt()) < 16 || capacity.getInt() != 2048)
            throw new IOException("Expected a data disc with 2048-byte sectors");
        long lastSector = Integer.toUnsignedLong(capacity.getInt(0));
        if (lastSector == 0xffff_ffffL) throw new IOException("Extended capacity required");
        sectors = lastSector + 1;
        return blocks(16, 1);
    }
}
