package app.luma.twofa;

import java.nio.ByteBuffer;

/** A single in-flight frame. The producer owns the buffer until capture() returns,
 *  the decoder until read() returns. No Image or hardware buffer crosses threads. */
final class FrameDecoder {
    private final Codes.Reader reader = new Codes.Reader();
    private byte[] pixels;
    private int side, phase;

    void capture(ByteBuffer y, int width, int height, int rowStride, int pixelStride, int index) {
        int max = Math.min(width, height);
        phase = index % 6;
        int crop = phase % 3;
        side = crop == 0 ? max : (int) (max * (crop == 1 ? .78f : .5f));
        int left = (width - side) / 2, top = (height - side) / 2;
        long offset = y.position() + (long) top * rowStride + (long) left * pixelStride;
        long last = offset + (long) (side - 1) * (rowStride + (long) pixelStride);
        if (side <= 0 || pixelStride < 1 || rowStride < 1 || last >= y.limit())
            throw new IllegalArgumentException("Invalid Y plane");
        if (pixels == null || pixels.length < side * side) pixels = new byte[max * max];
        int start = (int) offset;
        if (pixelStride == 1 && rowStride == side) {
            y.position(start);
            y.get(pixels, 0, side * side);
        } else {
            for (int row = 0; row < side; row++, start += rowStride) {
                if (pixelStride == 1) {
                    y.position(start);
                    y.get(pixels, row * side, side);
                } else {
                    for (int col = 0; col < side; col++)
                        pixels[row * side + col] = y.get(start + col * pixelStride);
                }
            }
        }
    }

    String read() {
        return reader.camera(pixels, side, phase);
    }
}
