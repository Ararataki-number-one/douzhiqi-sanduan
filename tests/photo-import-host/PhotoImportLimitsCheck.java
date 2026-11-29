package org.fingerprintphone.mvp;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import javax.imageio.ImageIO;

public final class PhotoImportLimitsCheck {
    private PhotoImportLimitsCheck() {}

    public static void main(String[] args) throws Exception {
        byte[] start = bytes(0xff, 0xd8);
        byte[] jfif = bytes(0xff, 0xe0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0);
        byte[] scan = bytes(0xff, 0xda, 0, 8, 1, 1, 0, 0, 63, 0, 13, 0xff, 0, 21, 0xff, 0xd0, 31);
        byte[] end = bytes(0xff, 0xd9);
        byte[] exif = bytes(0xff, 0xe1, 0, 8, 'E', 'x', 'i', 'f', 0, 0);
        byte[] comment = bytes(0xff, 0xfe, 0, 4, 'i', 'd');
        assertState(PhotoImportLimits.hasNoPrivateJpegMetadata(join(start, jfif, scan, end)), "clean image envelope");
        assertState(!PhotoImportLimits.hasNoPrivateJpegMetadata(join(start, jfif, exif, scan, end)), "EXIF rejected");
        assertState(!PhotoImportLimits.hasNoPrivateJpegMetadata(join(start, jfif, scan, exif, end)), "late EXIF rejected");
        assertState(!PhotoImportLimits.hasNoPrivateJpegMetadata(join(start, jfif, comment, scan, end)), "comment rejected");
        assertState(!PhotoImportLimits.hasNoPrivateJpegMetadata(join(start, jfif, scan)), "truncation rejected");
        assertState(!PhotoImportLimits.hasNoPrivateJpegMetadata(join(start, jfif, scan, end, bytes(42, 0xff, 0xd9))),
                "trailing payload rejected");
        assertState(!PhotoImportLimits.hasNoPrivateJpegMetadata(join(start, jfif, scan,
                new byte[PhotoImportLimits.MAX_TRANSFER_BYTES], end)), "transfer cap enforced");
        assertState(Arrays.equals(PhotoImportLimits.targetSize(4096, 2048), new int[]{1024, 512}), "aspect ratio");
        try {
            PhotoImportLimits.targetSize(Integer.MAX_VALUE, Integer.MAX_VALUE);
            throw new AssertionError("unbounded decoded dimensions");
        } catch (IllegalArgumentException expected) { }
        assertState(PhotoImportLimits.readBounded(new ByteArrayInputStream(new byte[16]), 16).length == 16,
                "exact read limit");
        try {
            PhotoImportLimits.readBounded(new ByteArrayInputStream(new byte[17]), 16);
            throw new AssertionError("unbounded source bytes");
        } catch (IOException expected) { }

        byte[] expectedEnvelope = join(start, jfif, scan, end);
        byte[] icc = bytes(0xff, 0xe2, 0, 16, 'I', 'C', 'C', '_', 'P', 'R', 'O', 'F', 'I', 'L', 'E', 0, 1, 1);
        byte[] encodedWithMetadata = join(start, jfif, exif, icc, comment, scan, exif, end);
        assertState(Arrays.equals(PhotoImportLimits.removeEncoderMetadata(encodedWithMetadata), expectedEnvelope),
                "strip APP1, ICC APP2, and comments without touching scan or JFIF");

        byte[] actualPixels = encodeTestImage();
        byte[] withIcc = join(Arrays.copyOf(actualPixels, 2), icc, Arrays.copyOfRange(actualPixels, 2, actualPixels.length));
        byte[] strippedJpeg = PhotoImportLimits.removeEncoderMetadata(withIcc);
        assertState(Arrays.equals(strippedJpeg, actualPixels), "real JPEG scan and headers retained");
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(strippedJpeg));
        assertState(decoded != null && decoded.getWidth() == 137 && decoded.getHeight() == 71,
                "stripped JPEG still decodes");

        byte[] iccPadding = new byte[65_537];
        System.arraycopy(bytes(0xff, 0xe2, 0xff, 0xff), 0, iccPadding, 0, 4);
        byte[] withLargeMetadata = join(start, jfif, iccPadding, iccPadding, iccPadding, iccPadding, scan, end);
        assertState(withLargeMetadata.length > PhotoImportLimits.MAX_TRANSFER_BYTES
                        && Arrays.equals(PhotoImportLimits.removeEncoderMetadata(withLargeMetadata), expectedEnvelope),
                "size limit applies after metadata removal");
        try {
            PhotoImportLimits.removeEncoderMetadata(join(start, bytes(0xff, 0xe2, 0xff, 0xff), scan, end));
            throw new AssertionError("malformed encoder metadata length");
        } catch (IOException expected) { }
        try {
            PhotoImportLimits.removeEncoderMetadata(join(start, jfif, scan,
                    new byte[PhotoImportLimits.MAX_TRANSFER_BYTES], end));
            throw new AssertionError("oversized cleaned JPEG scan");
        } catch (IOException expected) { }
        System.out.println("17 photo import envelope, metadata removal, and bounds checks passed.");
    }

    private static byte[] encodeTestImage() throws IOException {
        BufferedImage image = new BufferedImage(137, 71, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, (x << 16) | (y << 8) | (x ^ y));
            }
        }
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "jpeg", jpeg)) throw new IOException("JDK JPEG encoder unavailable");
        return jpeg.toByteArray();
    }

    private static byte[] bytes(int... values) {
        byte[] result = new byte[values.length];
        for (int index = 0; index < values.length; index++) result[index] = (byte) values[index];
        return result;
    }

    private static byte[] join(byte[]... pieces) {
        int length = Arrays.stream(pieces).mapToInt(piece -> piece.length).sum();
        byte[] result = new byte[length];
        int offset = 0;
        for (byte[] piece : pieces) {
            System.arraycopy(piece, 0, result, offset, piece.length);
            offset += piece.length;
        }
        return result;
    }

    private static void assertState(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
