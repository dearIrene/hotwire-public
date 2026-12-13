package dev.moon.hotwire.jar;

import java.util.Arrays;

final class Scratch {
    private byte[] bytes = new byte[1 << 14];
    private int used;

    byte[] take(int size) {
        if (size > this.bytes.length) {
            this.bytes = new byte[Math.max(size, this.bytes.length * 2)];
        } else if (this.used > size) {
            Arrays.fill(this.bytes, size, this.used, (byte) 0);
        }
        this.used = size;
        return this.bytes;
    }
}
