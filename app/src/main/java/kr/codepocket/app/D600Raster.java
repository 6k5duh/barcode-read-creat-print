package kr.codepocket.app;

/** PT-D600 raw raster, one 180 dpi label on the 128-dot head. */
final class D600Raster {
    static final int WIDTH = 291, HEIGHT = 128;

    static int minLength(Symbol code){
        return Math.max(30, (int) Math.ceil(code.minWidth() * 25.4 / 180));
    }

    static void validateLength(Symbol code, int lengthMm) {
        int minimum = minLength(code);
        if (lengthMm < minimum || lengthMm > 999)
            throw new Symbol.InputError("출력 길이를 " + minimum + "~999 mm로 입력해 주세요.");
        if (!code.linear) {
            int width = (int) Math.round(lengthMm * 180 / 25.4);
            int scale = Math.min(width / code.minWidth(), HEIGHT / code.minHeight());
            if (scale < 1) throw new Symbol.InputError("이 코드는 24 mm 테이프의 인쇄 높이를 초과합니다. 내용을 줄여 주세요.");
        }
    }

    static int[] generatedPixels(Symbol code, int lengthMm, int barHeight){
        validateLength(code, lengthMm);
        int width = (int) Math.round(lengthMm * 180 / 25.4);
        int[] pixels = new int[width * HEIGHT];
        java.util.Arrays.fill(pixels, 0xffffffff);
        int mw = code.modules.getWidth();
        int mh = code.modules.getHeight();
        if (code.linear) {
            // Round module boundaries to printer dots while preserving the two quiet zones.
            double scale = (double) width / code.minWidth();
            int left = (int) Math.round((width - mw * scale) / 2);
            if (barHeight > 8) {
                int firstRow = 4 * width;
                for (int x = 0; x < mw; ) {
                    if (!code.modules.get(x, 0)) { x++; continue; }
                    int runStart = x++;
                    while (x < mw && code.modules.get(x, 0)) x++;
                    int start = Math.max(0, left + (int) Math.round(runStart * scale));
                    int end = Math.min(width, left + (int) Math.round(x * scale));
                    if (end > start) java.util.Arrays.fill(pixels, firstRow + start, firstRow + end, 0xff000000);
                }
                for (int y = 5; y < barHeight - 4; y++) {
                    System.arraycopy(pixels, firstRow, pixels, y * width, width);
                }
            }
        } else {
            int scale = Math.min(width / code.minWidth(), HEIGHT / code.minHeight());
            int left = (width - mw * scale) / 2, top = (HEIGHT - mh * scale) / 2;
            for (int y = 0; y < mh; y++) {
                int rowStart = (top + y * scale) * width;
                boolean hasBlack = false;
                for (int x = 0; x < mw; ) {
                    if (!code.modules.get(x, y)) { x++; continue; }
                    int runStart = x++;
                    while (x < mw && code.modules.get(x, y)) x++;
                    java.util.Arrays.fill(pixels, rowStart + left + runStart * scale, rowStart + left + x * scale, 0xff000000);
                    hasBlack = true;
                }
                if (hasBlack) {
                    int span = mw * scale;
                    for (int dy = 1; dy < scale; dy++) {
                        System.arraycopy(pixels, rowStart + left, pixels, rowStart + dy * width + left, span);
                    }
                }
            }
        }
        return pixels;
    }

    static byte[] encode(int[] pixels) {
        return encode(pixels, WIDTH);
    }

    static byte[] encode(int[] pixels, int width) {
        if (width <= 0 || width > 65535 || pixels.length != width * HEIGHT)
            throw new IllegalArgumentException("인쇄 이미지 크기를 확인해 주세요.");
        byte[] setup = {
            27, 64,                   // Initialize
            27, 105, 97, 1,           // Raster mode
            27, 105, 33, 0,           // Enable status notifications
            27, 105, 122, (byte) 0x84, 0, 24, 0, (byte) width, (byte) (width >> 8), 0, 0, 0, 0,
            27, 105, 77, 64,          // Automatic cut
            27, 105, 100, 0, 0,       // Margins already included in the layout
            77, 0                     // Uncompressed raster
        };
        int base = setup.length;
        byte[] out = new byte[base + width * 19 + 1];
        System.arraycopy(setup, 0, out, 0, base);
        // Tile columns in 256-column blocks so row-major pixel reads and output writes stay L1-cache friendly.
        for (int bx = 0; bx < width; bx += 256) {
            int xEnd = Math.min(bx + 256, width);
            for (int x = bx; x < xEnd; x++) {
                int colBase = base + x * 19;
                out[colBase] = 0x47;
                out[colBase + 1] = 16;
            }
            for (int row = 0; row < HEIGHT; row += 8) {
                int byteIdx = 3 + (row >> 3);
                for (int bit = 0; bit < 8; bit++) {
                    int mask = 0x80 >> bit;
                    int srcRow = (row + bit) * width;
                    for (int x = bx; x < xEnd; x++) {
                        if ((pixels[srcRow + x] & 255) < 128) {
                            out[base + x * 19 + byteIdx] |= mask;
                        }
                    }
                }
            }
        }
        out[out.length - 1] = 0x1a;   // Print and feed the last page
        return out;
    }
}
