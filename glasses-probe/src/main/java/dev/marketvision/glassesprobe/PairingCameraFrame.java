package dev.marketvision.glassesprobe;

import java.nio.ByteBuffer;

final class PairingCameraFrame {
    private PairingCameraFrame() {}

    static byte[] copyLuma(ByteBuffer source, int rowStride, int pixelStride, int width, int height) {
        var luma = source.duplicate();
        int start = luma.position();
        byte[] pixels = new byte[width * height];
        for (int y = 0; y < height; y++) {
            int row = start + y * rowStride;
            if (pixelStride == 1) {
                luma.position(row);
                luma.get(pixels, y * width, width);
            } else {
                for (int x = 0; x < width; x++) pixels[y * width + x] = luma.get(row + x * pixelStride);
            }
        }
        return pixels;
    }

    static void preview(ByteBuffer luma, int rowStride, int pixelStride, int width, int height,
                        int rotation, int[] pixels, int size) {
        int side = Math.min(width, height);
        int left = (width - side) / 2;
        int top = (height - side) / 2;
        int start = luma.position();
        for (int y = 0; y < size; y++) {
            int down = (2 * y + 1) * side / (2 * size);
            for (int x = 0; x < size; x++) {
                int across = (2 * x + 1) * side / (2 * size);
                int sourceX;
                int sourceY;
                switch (rotation) {
                    case 90 -> { sourceX = down; sourceY = side - 1 - across; }
                    case 180 -> { sourceX = side - 1 - across; sourceY = side - 1 - down; }
                    case 270 -> { sourceX = side - 1 - down; sourceY = across; }
                    default -> { sourceX = across; sourceY = down; }
                }
                int value = luma.get(start + (top + sourceY) * rowStride + (left + sourceX) * pixelStride) & 255;
                pixels[y * size + x] = 0xff000000 | (value * 0x010101);
            }
        }
    }
}
