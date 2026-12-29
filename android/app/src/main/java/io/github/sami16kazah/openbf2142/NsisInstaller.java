package io.github.sami16kazah.openbf2142;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.CRC32;

/**
 * Unpacks installers made with NSIS (many Battlefield mods are one) without running them: behind the Windows program
 * lie a header with the installer's steps and then its files. The steps "set the folder" and "extract a file" say what
 * goes where. The file is read once from front to back, and its checksum is compared at the end.
 */
final class NsisInstaller {
    interface Target {
        /** The files, as paths from the game folder. The ones it takes out of the set are left out. */
        void choose(Set<String> paths) throws IOException;
        OutputStream create(String path) throws IOException;
        /** The installer puts a file it holds once in two places. */
        void copy(String from, String to) throws IOException;
    }

    private static final byte[] SIGNATURE = {(byte) 0xEF, (byte) 0xBE, (byte) 0xAD, (byte) 0xDE,
            'N', 'u', 'l', 'l', 's', 'o', 'f', 't', 'I', 'n', 's', 't'};
    private static final int PROGRAM_AT_MOST = 16 << 20, HEADER_AT_MOST = 64 << 20;
    private static final int SET_FOLDER = 11, EXTRACT = 20, SET_VARIABLE = 25;
    // in a text, a variable is one character of Unicode's private area: VARIABLE + its number
    private static final char VARIABLE = 0xE000, SPECIAL = 0xF8FF;
    private static final int INSTDIR = 21, OUTDIR = 22, USER = 32;

    private final Source in;
    private final Target target;
    private final TreeMap<Integer, List<String>> files = new TreeMap<>();      // where the data is -> the paths it goes to
    private static final int UNKNOWN = 0, DEFLATE = 1, LZMA = 2, FILTER_LZMA = 3;
    private int method = UNKNOWN;
    private final NsisInflate deflate = new NsisInflate();

    private NsisInstaller(Source in, Target target) {
        this.in = in;
        this.target = target;
    }

    /** Unpacks the installer; false when the file is not one (nothing was created then). */
    static boolean unpack(InputStream file, Target target) throws IOException {
        Source in = new Source(file);
        long start = 0;
        byte[] first = new byte[28];
        while (true) {                                          // the header is at a multiple of 512
            if (!in.tryRead(first)) return false;
            if (start == 0 && (first[0] != 'M' || first[1] != 'Z')) return false;
            boolean here = true;
            for (int i = 0; i < SIGNATURE.length; i++) here &= first[4 + i] == SIGNATURE[i];
            if (here) break;
            start += 512;
            if (start > PROGRAM_AT_MOST || !in.tryRead(new byte[512 - first.length])) return false;
        }
        ByteBuffer b = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN);
        int flags = b.getInt(0), headerSize = b.getInt(20);
        long all = b.getInt(24) & 0xffffffffL;
        if (headerSize <= 0 || headerSize > HEADER_AT_MOST) throw unknown();
        boolean checked = (flags & 4) == 0;
        in.end = start + all;
        try {
            new NsisInstaller(in, target).read(headerSize);
        } catch (IOException e) {
            if (checked && !in.whole()) throw damaged();        // the reason for the error, or it ends too early
            throw "bad data".equals(e.getMessage()) ? unknown() : e;
        }
        if (checked && !in.whole()) throw damaged();
        return true;
    }

    private static IOException unknown() {
        return new IOException("this kind of NSIS installer is not known to the app. Install it on a PC, then add the mod's folder");
    }

    private static IOException damaged() {
        return new IOException("the file is damaged (its checksum is wrong). Download or copy it again; nothing was added");
    }

    // ---- the file --------------------------------------------------------------------------------------------

    /** The file from front to back, with the checksum NSIS writes: from byte 512 up to the last four bytes. */
    private static final class Source extends InputStream {
        private final InputStream raw;
        private final byte[] buf = new byte[1 << 16];
        private int pos, len;
        private long base;                                      // where buf starts in the file
        private final CRC32 crc = new CRC32();
        long end = Long.MAX_VALUE;

        Source(InputStream raw) { this.raw = raw; }

        long position() { return base + pos; }

        private void sum() {
            int from = (int) Math.max(0, Math.min(len, 512 - base)), to = (int) Math.max(0, Math.min(len, end - 4 - base));
            if (to > from) crc.update(buf, from, to - from);
        }

        private boolean more() throws IOException {
            if (pos < len) return true;
            sum();
            base += len;
            pos = 0;
            len = Math.max(0, raw.read(buf, 0, buf.length));
            return len > 0;
        }

        @Override public int read() throws IOException { return more() ? buf[pos++] & 0xff : -1; }

        @Override public int read(byte[] b, int off, int n) throws IOException {
            if (n == 0) return 0;
            if (!more()) return -1;
            n = Math.min(n, len - pos);
            System.arraycopy(buf, pos, b, off, n);
            pos += n;
            return n;
        }

        boolean tryRead(byte[] b) throws IOException {
            for (int at = 0, n; at < b.length; at += n) if ((n = read(b, at, b.length - at)) < 0) return false;
            return true;
        }

        int number() throws IOException {
            byte[] b = new byte[4];
            if (!tryRead(b)) throw cut();
            return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt();
        }

        void goTo(long where) throws IOException {
            if (where < position() || where > end) throw new IOException("bad data");
            while (position() < where) {
                if (!more()) throw cut();
                pos += (int) Math.min(len - pos, where - position());
            }
        }

        /** Reads the rest: is the checksum right? */
        boolean whole() throws IOException {
            if (end - 4 < position()) return false;
            goTo(end - 4);
            int wanted = number();
            sum();
            len = pos = 0;
            return (int) crc.getValue() == wanted;
        }
    }

    private static EOFException cut() {
        return new EOFException("the file is cut short. Download or copy it again; nothing was added");
    }

    /** The next bytes of the file, no more than one packed file has. */
    private static final class Part extends InputStream {
        private final InputStream in;
        private long left;

        Part(InputStream in, long left) {
            this.in = in;
            this.left = left;
        }

        @Override public int read() throws IOException {
            if (left <= 0) return -1;
            int b = in.read();
            if (b < 0) throw cut();
            left--;
            return b;
        }

        @Override public int read(byte[] b, int off, int n) throws IOException {
            if (left <= 0) return -1;
            n = in.read(b, off, (int) Math.min(n, left));
            if (n < 0) throw cut();
            left -= n;
            return n;
        }
    }

    // ---- unpacking -------------------------------------------------------------------------------------------

    private void read(int headerSize) throws IOException {
        byte[] f = new byte[12];
        long start = in.position();
        if (!in.tryRead(f)) throw cut();
        int size = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN).getInt();
        InputStream front = new SequenceInputStream(new ByteArrayInputStream(f), in);
        // the size of a packed header ends with 0x80, but so do the properties of LZMA with its usual 8 MB
        if (size == headerSize || f[3] == (byte) 0x80 && !lzma(f, 0)) {          // header and files packed one by one
            front.skip(4);
            boolean packed = size < 0;
            size &= 0x7fffffff;
            ByteArrayOutputStream header = new ByteArrayOutputStream(headerSize);
            unpackPart(new Part(front, size), packed, header);
            steps(header.toByteArray());
            long data = start + 4 + size;
            for (Map.Entry<Integer, List<String>> e : files.entrySet()) {
                in.goTo(data + e.getKey());
                int n = in.number();
                try (OutputStream out = target.create(e.getValue().get(0))) {
                    unpackPart(new Part(in, n & 0x7fffffffL), n < 0, out);
                }
                copies(e.getValue());
            }
            return;
        }
        try {                                                   // everything in one packed stream
            Part data = new Part(in, in.end - 4 - in.position());                   // the last four bytes: the checksum
            unpackStream(new SequenceInputStream(new ByteArrayInputStream(f), data), f, new Solid(headerSize));
            throw new IOException("bad data");
        } catch (Done ignored) {
        }
    }

    private void copies(List<String> paths) throws IOException {
        for (int i = 1; i < paths.size(); i++) target.copy(paths.get(0), paths.get(i));
    }

    private void unpackPart(InputStream part, boolean packed, OutputStream out) throws IOException {
        if (!packed) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = part.read(buf, 0, buf.length)) > 0; ) out.write(buf, 0, n);
            return;
        }
        byte[] f = new byte[8];
        int n = 0;
        for (int got; n < f.length && (got = part.read(f, n, f.length - n)) > 0; ) n += got;
        unpackStream(new SequenceInputStream(new ByteArrayInputStream(f, 0, n), part), f, out);
    }

    /** f: the stream's first bytes. The installer's first stream shows how all of them are packed. */
    private void unpackStream(InputStream s, byte[] f, OutputStream out) throws IOException {
        if (method == UNKNOWN) {
            if (f[0] == '1' && f[1] >= 0 && f[1] < 14)
                throw new IOException("this installer is packed with bzip2, which the app cannot unpack. Install it on a PC, "
                        + "then add the mod's folder");
            method = lzma(f, 0) ? LZMA : (f[0] == 0 || f[0] == 1) && lzma(f, 1) ? FILTER_LZMA : DEFLATE;
        }
        if (method == DEFLATE) {
            deflate.inflate(s, out);
            return;
        }
        if (method == FILTER_LZMA && s.read() != 0) throw unknown();       // a filter for programs, not for game files
        Lzma.lzma(s, out, -1);
    }

    private static boolean lzma(byte[] f, int at) {
        return f[at] == 0x5D && f[at + 1] == 0 && f[at + 2] == 0 && f[at + 5] == 0;
    }

    private static final class Done extends IOException {
        Done() { super("done"); }
    }

    /** Takes the unpacked stream of an installer packed as a whole: the header, then the files, each after its size. */
    private final class Solid extends OutputStream {
        private final byte[] number = new byte[4];
        private int numberAt;
        private byte[] header;
        private int headerAt;
        private long at;                                        // where in the files' data
        private OutputStream out;
        private long left;

        Solid(int headerSize) { header = new byte[headerSize]; }

        @Override public void write(int b) throws IOException { write(new byte[] {(byte) b}, 0, 1); }

        @Override public void write(byte[] b, int off, int n) throws IOException {
            try {
                take(b, off, n);
            } catch (IOException e) {
                if (out != null) out.close();
                throw e;
            }
        }

        private void take(byte[] b, int off, int n) throws IOException {
            while (n > 0) {
                int part;
                if (out != null) {
                    part = (int) Math.min(n, left);
                    out.write(b, off, part);
                    left -= part;
                    at += part;
                    if (left == 0) finish();
                } else if (header == null && at < files.firstKey()) {
                    part = (int) Math.min(n, files.firstKey() - at);
                    at += part;
                } else if (numberAt < 4) {
                    part = Math.min(n, 4 - numberAt);
                    System.arraycopy(b, off, number, numberAt, part);
                    numberAt += part;
                    if (header == null) at += part;
                    if (numberAt == 4) {
                        left = ByteBuffer.wrap(number).order(ByteOrder.LITTLE_ENDIAN).getInt() & 0xffffffffL;
                        if (header != null && left != header.length) throw unknown();
                        if (header == null) {
                            if (at - 4 != files.firstKey()) throw new IOException("bad data");
                            out = target.create(files.firstEntry().getValue().get(0));
                            if (left == 0) finish();
                        }
                    }
                } else {
                    part = Math.min(n, header.length - headerAt);
                    System.arraycopy(b, off, header, headerAt, part);
                    headerAt += part;
                    if (headerAt == header.length) {
                        steps(header);
                        header = null;
                        numberAt = 0;
                        if (files.isEmpty()) throw new Done();
                    }
                }
                off += part;
                n -= part;
            }
        }

        private void finish() throws IOException {
            out.close();
            out = null;
            numberAt = 0;
            copies(files.pollFirstEntry().getValue());
            if (files.isEmpty()) throw new Done();
        }
    }

    // ---- the installer's steps --------------------------------------------------------------------------------

    private void steps(byte[] header) throws IOException {
        try {
            Texts t = new Texts(header);
            int at = t.h.getInt(4 + 8 * 2), count = t.h.getInt(4 + 8 * 2 + 4);
            Map<Integer, String> variables = new HashMap<>();
            Map<String, String> spelling = new HashMap<>();
            Map<String, Integer> found = new LinkedHashMap<>();
            variables.put(OUTDIR, String.valueOf((char) (VARIABLE + INSTDIR)));
            for (int i = 0; i < count; i++) {
                int e = at + 28 * i, what = t.h.getInt(e);
                if (what == SET_FOLDER && t.h.getInt(e + 8) != 0) {
                    variables.put(OUTDIR, put(t.at(t.h.getInt(e + 4)), variables));
                } else if (what == SET_VARIABLE) {
                    int v = t.h.getInt(e + 4);
                    if (v == INSTDIR || v == OUTDIR) continue;
                    String value = put(t.at(t.h.getInt(e + 8)), variables);
                    boolean cut = t.h.getInt(e + 12) != 0 || t.h.getInt(e + 16) != 0;      // only a part of the text
                    if (!cut && path(value + "\\x", spelling, false) != null) variables.put(v, value); else variables.remove(v);
                } else if (what == EXTRACT) {
                    String name = put(t.at(t.h.getInt(e + 8)), variables);
                    boolean whole = !name.isEmpty() && name.charAt(0) >= VARIABLE && name.charAt(0) <= SPECIAL || name.indexOf(':') >= 0 || name.startsWith("\\");
                    String path = path(whole ? name : variables.get(OUTDIR) + "\\" + name, spelling, true);
                    int data = t.h.getInt(e + 12);
                    if (path != null && data >= 0) found.put(path, data);
                }
            }
            if (found.isEmpty()) throw unknown();
            target.choose(found.keySet());
            for (Map.Entry<String, Integer> f : found.entrySet())
                files.computeIfAbsent(f.getValue(), k -> new ArrayList<>()).add(f.getKey());
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            throw unknown();
        }
    }

    /** A text with the variables that are known put in. */
    private static String put(String s, Map<Integer, String> variables) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            String value = s.charAt(i) >= VARIABLE ? variables.get(s.charAt(i) - VARIABLE) : null;
            if (value != null) b.append(value); else b.append(s.charAt(i));
        }
        return b.toString();
    }

    /**
     * Where a file goes, from the game folder: from "mods" on if the path has that folder, otherwise from the folder the
     * player would choose. Null for files that go elsewhere (Windows' own folders, the installer's pictures). Windows
     * takes MODS\Aix2 and mods\AIX2 for the same folder, Android does not: the first spelling counts.
     */
    private static String path(String full, Map<String, String> spelling, boolean keep) {
        String[] parts = full.split("[\\\\/]+");
        int from = -1;
        for (int i = 0; i < parts.length - 2 && from < 0; i++) if (parts[i].equalsIgnoreCase("mods")) from = i;
        if (from < 0 && parts.length > 1 && parts[0].length() == 1) {
            int v = parts[0].charAt(0) - VARIABLE;
            if (v == INSTDIR || v >= 0 && v < 20 || v >= USER && parts[0].charAt(0) != SPECIAL) from = 1;
        }
        if (from < 0) return null;
        StringBuilder b = new StringBuilder();
        for (int i = from; i < parts.length; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..")) return null;
            for (int k = 0; k < p.length(); k++) if (p.charAt(k) >= VARIABLE && p.charAt(k) <= SPECIAL || p.charAt(k) < ' ') return null;
            if (b.length() > 0) b.append('/');
            String spelled = b + p, lower = spelled.toLowerCase(Locale.ROOT), known = spelling.get(lower);
            if (known == null && keep) spelling.put(lower, spelled);
            b.append(known == null ? p : known.substring(b.length()));
        }
        return b.length() == 0 ? null : b.toString();
    }

    /** The header's texts: one byte a character or two (Unicode), with codes for variables in between. */
    private static final class Texts {
        final ByteBuffer h;
        private final int start, end;
        private final boolean wide, old;                        // old: NSIS 2 has other codes than NSIS 3

        Texts(byte[] header) {
            h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            start = h.getInt(4 + 8 * 3);
            int languages = h.getInt(4 + 8 * 4);
            end = languages > start ? languages : header.length;
            wide = h.get(start) == 0 && h.get(start + 1) == 0;
            int two = 0, three = 0;
            for (int i = start; !wide && i + 2 < end; i++) {
                if (h.get(i + 1) >= 0 || h.get(i + 2) >= 0) continue;
                if (h.get(i) == (byte) 253) two++;
                if (h.get(i) == 3) three++;
            }
            old = two > three;
        }

        String at(int offset) {
            StringBuilder b = new StringBuilder();
            int step = wide ? 2 : 1;
            for (int i = start + offset * step; i < end; i += step) {
                int c = wide ? h.getChar(i) : h.get(i) & 0xff;
                if (c == 0) return b.toString();
                int code = old ? c >= 252 ? 256 - c : 0 : c <= 4 ? c : 0;
                if (wide && c >= 0xE000 && c <= 0xE003) code = 0xE004 - c;            // the Unicode kind of NSIS 2
                if (code == 0) {
                    b.append(c >= VARIABLE && c <= SPECIAL ? '_' : (char) c);
                    continue;
                }
                i += step;
                if (code == 4) {                                // the next character as it is
                    b.append(wide ? h.getChar(i) : (char) (h.get(i) & 0xff));
                    continue;
                }
                int low = h.get(i), high = h.get(i + 1);
                if (!wide) i++;
                int number = low & 0x7f | (high & 0x7f) << 7;
                b.append(code == 3 && VARIABLE + number < SPECIAL ? (char) (VARIABLE + number) : SPECIAL);
            }
            throw new IndexOutOfBoundsException();
        }
    }
}
