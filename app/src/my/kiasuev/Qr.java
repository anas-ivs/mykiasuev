package my.kiasuev;

import java.nio.charset.StandardCharsets;

/** A QR code with low error correction: version 2 for up to 32 bytes, so its squares stay large when drawn small, otherwise version 5 for up to 106. */
final class Qr {

    private Qr() { }

    /** Dark modules as [row][column]. */
    static boolean[][] encode(String text, int mask) {
        byte[] in = text.getBytes(StandardCharsets.UTF_8);
        if (in.length > 106) throw new IllegalArgumentException("too long for this code");
        final boolean small = in.length <= 32;
        final int SIZE = small ? 25 : 37, DATA = small ? 34 : 108, ECC = small ? 10 : 26;
        // Byte mode, length, text, terminator: 4 + 8 bits up front shifts everything by half a byte.
        int[] all = new int[DATA + ECC];
        all[0] = 0x40 | in.length >> 4;
        all[1] = (in.length & 15) << 4;
        for (int i = 0; i < in.length; i++) {
            int b = in[i] & 0xFF;
            all[i + 1] |= b >> 4;
            all[i + 2] = (b & 15) << 4;
        }
        for (int i = in.length + 2, k = 0; i < DATA; i++, k++) all[i] = k % 2 == 0 ? 0xEC : 0x11;
        correction(all, DATA, ECC);

        boolean[][] m = new boolean[SIZE][SIZE], fixed = new boolean[SIZE][SIZE];
        for (int i = 0; i < SIZE; i++) {
            set(m, fixed, 6, i, i % 2 == 0);
            set(m, fixed, i, 6, i % 2 == 0);
        }
        finder(m, fixed, 3, 3);
        finder(m, fixed, 3, SIZE - 4);
        finder(m, fixed, SIZE - 4, 3);
        for (int r = -2; r <= 2; r++)
            for (int c = -2; c <= 2; c++) set(m, fixed, SIZE - 7 + r, SIZE - 7 + c, Math.max(Math.abs(r), Math.abs(c)) != 1);
        format(m, fixed, mask);

        int bit = 0;
        for (int right = SIZE - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            boolean up = ((right + 1) & 2) == 0;
            for (int i = 0; i < SIZE; i++)
                for (int j = 0; j < 2; j++) {
                    int c = right - j, r = up ? SIZE - 1 - i : i;
                    if (fixed[r][c]) continue;
                    boolean dark = bit < all.length * 8 && (all[bit >> 3] >> (7 - (bit & 7)) & 1) == 1;
                    bit++;
                    m[r][c] = dark ^ flip(mask, r, c);
                }
        }
        return m;
    }

    private static boolean flip(int mask, int r, int c) {
        switch (mask) {
            case 0: return (r + c) % 2 == 0;
            case 1: return r % 2 == 0;
            case 2: return c % 3 == 0;
            case 3: return (r + c) % 3 == 0;
            case 4: return (r / 2 + c / 3) % 2 == 0;
            case 5: return r * c % 2 + r * c % 3 == 0;
            case 6: return (r * c % 2 + r * c % 3) % 2 == 0;
            default: return ((r + c) % 2 + r * c % 3) % 2 == 0;
        }
    }

    private static void set(boolean[][] m, boolean[][] fixed, int r, int c, boolean dark) {
        m[r][c] = dark;
        fixed[r][c] = true;
    }

    private static void finder(boolean[][] m, boolean[][] fixed, int cr, int cc) {
        final int SIZE = m.length;
        for (int r = -4; r <= 4; r++)
            for (int c = -4; c <= 4; c++) {
                int d = Math.max(Math.abs(r), Math.abs(c)), y = cr + r, x = cc + c;
                if (y >= 0 && y < SIZE && x >= 0 && x < SIZE) set(m, fixed, y, x, d != 2 && d != 4);
            }
    }

    /** Correction level and mask, written twice, plus the module that is always dark. */
    private static void format(boolean[][] m, boolean[][] fixed, int mask) {
        final int SIZE = m.length;
        int data = 1 << 3 | mask, rem = data;
        for (int i = 0; i < 10; i++) rem = rem << 1 ^ (rem >> 9) * 0x537;
        int bits = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i < 15; i++) {
            boolean b = (bits >> i & 1) == 1;
            if (i < 6) set(m, fixed, i, 8, b);
            else if (i < 8) set(m, fixed, i + 1, 8, b);
            else if (i == 8) set(m, fixed, 8, 7, b);
            else set(m, fixed, 8, 14 - i, b);
            if (i < 8) set(m, fixed, 8, SIZE - 1 - i, b);
            else set(m, fixed, SIZE - 15 + i, 8, b);
        }
        set(m, fixed, SIZE - 8, 8, true);
    }

    /** Reed-Solomon remainder of the data, placed after it. */
    private static void correction(int[] all, int DATA, int ECC) {
        int[] gen = new int[ECC];
        gen[ECC - 1] = 1;
        int root = 1;
        for (int i = 0; i < ECC; i++) {
            for (int j = 0; j < ECC; j++) {
                gen[j] = times(gen[j], root);
                if (j + 1 < ECC) gen[j] ^= gen[j + 1];
            }
            root = times(root, 2);
        }
        int[] rem = new int[ECC];
        for (int i = 0; i < DATA; i++) {
            int f = all[i] ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ECC - 1);
            rem[ECC - 1] = 0;
            for (int j = 0; j < ECC; j++) rem[j] ^= times(gen[j], f);
        }
        System.arraycopy(rem, 0, all, DATA, ECC);
    }

    private static int times(int a, int b) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = z << 1 ^ (z >> 7) * 0x11D;
            z ^= (b >> i & 1) * a;
        }
        return z;
    }
}
