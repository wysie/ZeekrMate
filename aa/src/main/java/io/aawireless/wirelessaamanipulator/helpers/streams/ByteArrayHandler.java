package io.aawireless.wirelessaamanipulator.helpers.streams;

import java.io.IOException;
import java.util.Arrays;

/** A partial maximum-sized FIRST frame followed by one USB read. Single reader. */
public final class ByteArrayHandler {
    static final int READ_SIZE = 65536;
    private static final int LIMIT = 8 + 0xffff + READ_SIZE;
    private byte[] buffer = new byte[0];
    private int start, end;

    public void append(byte[] data, int count) throws IOException {
        int size = available();
        if (count < 0 || count > data.length || count > LIMIT - size)
            throw new IOException("Invalid projection buffer length");
        if (end + count > buffer.length) {
            if (size + count > buffer.length) {
                int capacity = Math.min(LIMIT, Math.max(size + count, buffer.length * 2));
                byte[] next = new byte[capacity];
                System.arraycopy(buffer, start, next, 0, size);
                buffer = next;
            } else {
                System.arraycopy(buffer, start, buffer, 0, size);
            }
            start = 0;
            end = size;
        }
        System.arraycopy(data, 0, buffer, end, count);
        end += count;
    }

    public byte[] peek(int count) {
        if (count <= 0 || count > available()) throw new IllegalArgumentException("Invalid frame length");
        return Arrays.copyOfRange(buffer, start, start + count);
    }

    public byte[] retrieve(int count) {
        byte[] bytes = peek(count);
        start += count;
        if (start == end) start = end = 0;
        return bytes;
    }

    public int available() { return end - start; }
}
