package io.github.sami16kazah.openbf2142;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Deflate as NSIS installers hold it. In those of NSIS 2 a stored block has its length only once, without the complement
 * the standard asks for, so java.util.zip stops there; some of NSIS 3 have it. The installer's first stored block shows
 * which kind it is (asking every block would go wrong in a large mod: two bytes of data look like it by chance). One
 * object unpacks all files of an installer. Written from RFC 1951. It may read past the end of the data in the stream.
 */
final class NsisInflate {
    private static final int[] LENGTHS = {3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99,
            115, 131, 163, 195, 227, 258};
    private static final int[] LENGTH_BITS = {0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0};
    private static final int[] DISTANCES = {1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025,
            1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577};
    private static final int[] DISTANCE_BITS = {0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11,
            12, 12, 13, 13};
    private static final int[] ORDER = {16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15};
    private static final int FAST = 10;

    /** The codes of one alphabet: a table for codes up to FAST bits, counting for the longer ones. */
    private static final class Codes {
        final short[] fast = new short[1 << FAST];            // symbol << 4 | length, 0 for a longer code
        final int[] count = new int[16];
        final short[] symbols;

        Codes(int[] lengths, int from, int n) throws IOException {
            symbols = new short[n];
            for (int i = 0; i < n; i++) count[lengths[from + i]]++;
            count[0] = 0;
            int left = 1;
            for (int l = 1; l < 16; l++) if ((left = (left << 1) - count[l]) < 0) throw new IOException("bad data");
            int[] at = new int[17], code = new int[17];
            for (int l = 1; l < 16; l++) {
                at[l + 1] = at[l] + count[l];
                code[l + 1] = code[l] + count[l] << 1;
            }
            for (int i = 0; i < n; i++) {
                int l = lengths[from + i];
                if (l == 0) continue;
                symbols[at[l]++] = (short) i;
                int c = Integer.reverse(code[l]++) >>> 32 - l;
                if (l <= FAST) for (int k = c; k < 1 << FAST; k += 1 << l) fast[k] = (short) (i << 4 | l);
            }
        }
    }

    private InputStream in;
    private OutputStream out;
    private int complement;                                   // 1: stored blocks have it, -1: they do not, 0: not known yet
    private final byte[] read = new byte[1 << 16], window = new byte[1 << 16];
    private int readPos, readEnd, windowPos;
    private boolean full;                                     // the window went round at least once
    private long bits;
    private int bitCount, invented;                           // invented: zero bits put behind the end of the data

    void inflate(InputStream in, OutputStream out) throws IOException {
        this.in = in;
        this.out = out;
        readPos = readEnd = windowPos = bitCount = invented = 0;
        bits = 0;
        full = false;
        boolean last;
        do {
            last = bits(1) == 1;
            int kind = bits(2);
            if (kind == 0) stored();
            else if (kind == 1) packed(fixed(0, 288), fixed(288, 30));
            else if (kind == 2) dynamic();
            else throw new IOException("bad data");
        } while (!last);
        out.write(window, 0, windowPos);
    }

    private static Codes fixed(int from, int n) throws IOException {
        int[] l = new int[318];
        for (int i = 0; i < 318; i++) l[i] = i < 144 ? 8 : i < 256 ? 9 : i < 280 ? 7 : i < 288 ? 8 : 5;
        return new Codes(l, from, n);
    }

    // ---- input --------------------------------------------------------------------------------------------

    private boolean more() throws IOException {
        if (readPos < readEnd) return true;
        readPos = 0;
        readEnd = Math.max(0, in.read(read, 0, read.length));
        return readEnd > 0;
    }

    /** At least 48 bits in the buffer. */
    private void fill() throws IOException {
        while (bitCount < 48) {
            if (more()) bits |= (read[readPos++] & 0xffL) << bitCount;
            else invented += 8;
            bitCount += 8;
        }
    }

    private void drop(int n) throws IOException {
        bits >>>= n;
        bitCount -= n;
        if (bitCount < invented) throw new IOException("bad data");
    }

    private int bits(int n) throws IOException {
        if (bitCount < n) fill();
        int v = (int) (bits & (1L << n) - 1);
        drop(n);
        return v;
    }

    private int symbol(Codes c) throws IOException {
        if (bitCount < 15) fill();
        int quick = c.fast[(int) bits & (1 << FAST) - 1];
        if (quick != 0) {
            drop(quick & 15);
            return quick >> 4 & 0xfff;
        }
        int code = 0, first = 0, index = 0;
        for (int l = 1; l < 16; l++) {
            code |= (int) (bits >>> l - 1) & 1;
            int n = c.count[l];
            if (code - n < first) {
                drop(l);
                return c.symbols[index + code - first];
            }
            index += n;
            first = first + n << 1;
            code <<= 1;
        }
        throw new IOException("bad data");
    }

    // ---- output -------------------------------------------------------------------------------------------

    private void put(int b) throws IOException {
        window[windowPos++] = (byte) b;
        if (windowPos == window.length) turn();
    }

    private void turn() throws IOException {
        out.write(window, 0, windowPos);
        windowPos = 0;
        full = true;
    }

    // ---- blocks -------------------------------------------------------------------------------------------

    private void stored() throws IOException {
        drop(bitCount & 7);
        int n = bits(16);
        if (bitCount < 16) fill();
        boolean has = ((int) bits & 0xffff) == (n ^ 0xffff);
        if (complement == 0) complement = has ? 1 : -1;
        if (complement == 1) {
            if (!has) throw new IOException("bad data");
            drop(16);
        }
        while (n > 0 && bitCount > 0) {
            put(bits(8));
            n--;
        }
        while (n > 0) {
            if (!more()) throw new IOException("bad data");
            int part = Math.min(n, Math.min(readEnd - readPos, window.length - windowPos));
            System.arraycopy(read, readPos, window, windowPos, part);
            readPos += part;
            windowPos += part;
            n -= part;
            if (windowPos == window.length) turn();
        }
    }

    private void dynamic() throws IOException {
        int literals = bits(5) + 257, distances = bits(5) + 1, n = bits(4) + 4;
        int[] l = new int[320];
        for (int i = 0; i < n; i++) l[ORDER[i]] = bits(3);
        Codes c = new Codes(l, 0, 19);
        l = new int[320];
        for (int i = 0; i < literals + distances; ) {
            int s = symbol(c);
            if (s < 16) {
                l[i++] = s;
                continue;
            }
            if (s == 16 && i == 0) throw new IOException("bad data");
            int value = s == 16 ? l[i - 1] : 0, times = s == 16 ? 3 + bits(2) : s == 17 ? 3 + bits(3) : 11 + bits(7);
            if (i + times > literals + distances) throw new IOException("bad data");
            while (times-- > 0) l[i++] = value;
        }
        packed(new Codes(l, 0, literals), new Codes(l, literals, distances));
    }

    private void packed(Codes literals, Codes distances) throws IOException {
        while (true) {
            int s = symbol(literals);
            if (s < 256) {
                put(s);
                continue;
            }
            if (s == 256) return;
            if (s > 285) throw new IOException("bad data");
            int n = LENGTHS[s - 257] + bits(LENGTH_BITS[s - 257]);
            int d = symbol(distances);
            if (d > 29) throw new IOException("bad data");
            int back = DISTANCES[d] + bits(DISTANCE_BITS[d]);
            if (back > windowPos && !full) throw new IOException("bad data");
            for (int from = windowPos - back & window.length - 1; n > 0; n--) {
                put(window[from]);
                from = from + 1 & window.length - 1;
            }
        }
    }
}
