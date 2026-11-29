package org.fingerprintphone.mvp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

final class PhotoImportLimits {
    static final int MAX_SOURCE_BYTES = 20 * 1024 * 1024;
    static final int MAX_TRANSFER_BYTES = 240 * 1024;
    static final int MAX_SIDE = 1024;
    private static final long MAX_SOURCE_PIXELS = 64_000_000;

    private PhotoImportLimits() {}

    static byte[] readBounded(InputStream input, int limit) throws IOException {
        if (input == null) throw new IOException("No photo stream");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (read == 0 || read > limit - bytes.size()) throw new IOException("Photo size limit");
            bytes.write(buffer, 0, read);
        }
        if (bytes.size() == 0) throw new IOException("Empty photo");
        return bytes.toByteArray();
    }

    static int[] targetSize(int width, int height) {
        if (width < 1 || height < 1 || (long) width * height > MAX_SOURCE_PIXELS) {
            throw new IllegalArgumentException("Invalid photo dimensions");
        }
        int longest = Math.max(width, height);
        if (longest <= MAX_SIDE) return new int[]{width, height};
        return new int[]{Math.max(1, (int) ((long) width * MAX_SIDE / longest)),
                Math.max(1, (int) ((long) height * MAX_SIDE / longest))};
    }

    /** Android's JPEG encoder may emit color-profile and orientation segments even after re-encoding. */
    static byte[] removeEncoderMetadata(byte[] jpeg) throws IOException {
        if (!isJpegEnvelope(jpeg)) throw new IOException("Invalid encoder output");
        ByteArrayOutputStream clean = new ByteArrayOutputStream(Math.min(jpeg.length, MAX_TRANSFER_BYTES));
        clean.write(jpeg, 0, 2);
        for (int offset = 2; offset < jpeg.length;) {
            int marker = markerAt(jpeg, offset);
            if (marker == 0xd9 && offset == jpeg.length - 2) {
                clean.write(jpeg, offset, 2);
                return clean.toByteArray();
            }
            int length = segmentLength(jpeg, offset, marker);
            int end = offset + length + 2;
            if (marker == 0xda) {
                int next = endOfScan(jpeg, end);
                if (next <= end) throw new IOException("Incomplete JPEG scan");
                end = next;
            }
            if (!isAppOrComment(marker) || isJfifHeader(jpeg, offset, length)) {
                int copied = end - offset;
                if (copied > MAX_TRANSFER_BYTES - clean.size() - 2) {
                    throw new IOException("Clean photo exceeds transfer limits");
                }
                clean.write(jpeg, offset, copied);
            }
            offset = end;
        }
        throw new IOException("Missing JPEG end marker");
    }

    /** The fresh encoder output may contain only a standard JFIF header, never APP or COM metadata. */
    static boolean hasNoPrivateJpegMetadata(byte[] jpeg) {
        if (!isJpegEnvelope(jpeg) || jpeg.length > MAX_TRANSFER_BYTES) return false;
        boolean scanned = false;
        try {
            for (int offset = 2; offset < jpeg.length;) {
                int marker = markerAt(jpeg, offset);
                if (marker == 0xd9) return scanned && offset == jpeg.length - 2;
                int length = segmentLength(jpeg, offset, marker);
                if (isAppOrComment(marker) && !isJfifHeader(jpeg, offset, length)) return false;
                offset += length + 2;
                if (marker == 0xda) {
                    int next = endOfScan(jpeg, offset);
                    if (next <= offset) return false;
                    offset = next;
                    scanned = true;
                }
            }
        } catch (IOException invalid) {
            return false;
        }
        return false;
    }

    private static boolean isJpegEnvelope(byte[] jpeg) {
        return jpeg != null && jpeg.length >= 6
                && unsigned(jpeg[0]) == 0xff && unsigned(jpeg[1]) == 0xd8
                && unsigned(jpeg[jpeg.length - 2]) == 0xff && unsigned(jpeg[jpeg.length - 1]) == 0xd9;
    }

    private static int markerAt(byte[] jpeg, int offset) throws IOException {
        if (offset + 1 >= jpeg.length || unsigned(jpeg[offset]) != 0xff) {
            throw new IOException("Invalid JPEG marker");
        }
        return unsigned(jpeg[offset + 1]);
    }

    private static int segmentLength(byte[] jpeg, int offset, int marker) throws IOException {
        if (offset + 3 >= jpeg.length || marker == 0xd8 || marker == 0xd9 || marker == 0 || marker == 0xff) {
            throw new IOException("Invalid JPEG segment");
        }
        int length = (unsigned(jpeg[offset + 2]) << 8) | unsigned(jpeg[offset + 3]);
        if (length < 2 || length > jpeg.length - offset - 2) throw new IOException("Invalid JPEG segment length");
        return length;
    }

    private static boolean isAppOrComment(int marker) {
        return (marker >= 0xe0 && marker <= 0xef) || marker == 0xfe;
    }

    private static boolean isJfifHeader(byte[] jpeg, int offset, int length) {
        return unsigned(jpeg[offset + 1]) == 0xe0 && length == 16
                && jpeg[offset + 4] == 'J' && jpeg[offset + 5] == 'F' && jpeg[offset + 6] == 'I'
                && jpeg[offset + 7] == 'F' && jpeg[offset + 8] == 0
                && jpeg[offset + 16] == 0 && jpeg[offset + 17] == 0;
    }

    private static int endOfScan(byte[] jpeg, int offset) {
        for (int index = offset; index + 1 < jpeg.length; index++) {
            if (unsigned(jpeg[index]) != 0xff) continue;
            int next = unsigned(jpeg[index + 1]);
            if (next != 0 && (next < 0xd0 || next > 0xd7)) return index;
            index++;
        }
        return -1;
    }

    private static int unsigned(byte value) {
        return value & 0xff;
    }
}
