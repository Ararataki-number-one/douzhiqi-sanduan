package org.fingerprintphone.mvp;

import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Set;

final class WorkPhotoSanitizer {
    private static final Set<String> PHOTO_TYPES = Set.of("image/jpeg", "image/png", "image/webp");

    private WorkPhotoSanitizer() {}

    static byte[] reencode(byte[] original) throws IOException {
        Bitmap image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(original)),
                (decoder, info, source) -> {
                    if (!PHOTO_TYPES.contains(info.getMimeType()) || info.isAnimated()) {
                        throw new IllegalArgumentException("Unsupported photo format");
                    }
                    int[] size = PhotoImportLimits.targetSize(info.getSize().getWidth(), info.getSize().getHeight());
                    decoder.setTargetSize(size[0], size[1]);
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                });
        try {
            for (int quality : new int[]{84, 66, 48}) {
                ByteArrayOutputStream encoded = new ByteArrayOutputStream();
                if (!image.compress(Bitmap.CompressFormat.JPEG, quality, encoded)) throw new IOException();
                byte[] jpeg = encoded.toByteArray();
                try {
                    byte[] clean = PhotoImportLimits.removeEncoderMetadata(jpeg);
                    if (PhotoImportLimits.hasNoPrivateJpegMetadata(clean)) return clean;
                    Arrays.fill(clean, (byte) 0);
                } catch (IOException invalid) {
                    // Try the next quality to fit the transfer size bound.
                } finally {
                    Arrays.fill(jpeg, (byte) 0);
                }
            }
            throw new IOException("Clean photo exceeds transfer limits");
        } finally {
            image.recycle();
        }
    }
}
