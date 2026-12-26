package kr.codepocket.app;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Zebra ZT411 ZPL II generator, ~HI DPI parser, and ~HS status parser. */
final class ZebraZpl {
    static final int DEFAULT_DPI = 203;
    static final int DEFAULT_WIDTH_MM = 55;
    static final int DEFAULT_PAPER_HEIGHT_MM = 41;
    static final int DEFAULT_PRINT_HEIGHT_MM = 25;
    static final int DEFAULT_TOP_OFFSET_MM = 0;

    static final int MIN_WIDTH_MM = 15, MAX_WIDTH_MM = 104;
    static final int MIN_PAPER_HEIGHT_MM = 15, MAX_PAPER_HEIGHT_MM = 999;
    static final int MIN_PRINT_HEIGHT_MM = 10;

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    private static final Pattern DPI_IN_MODEL = Pattern.compile("(203|300|600)\\s*dpi", Pattern.CASE_INSENSITIVE);

    static final class LabelSpec {
        final int widthMm;
        final int paperHeightMm;
        final int printHeightMm;
        final int topOffsetMm;

        LabelSpec(int widthMm, int paperHeightMm, int printHeightMm, int topOffsetMm) {
            validate(widthMm, paperHeightMm, printHeightMm, topOffsetMm);
            this.widthMm = widthMm;
            this.paperHeightMm = paperHeightMm;
            this.printHeightMm = printHeightMm;
            this.topOffsetMm = topOffsetMm;
        }

        static void validate(int widthMm, int paperHeightMm, int printHeightMm, int topOffsetMm) {
            if (widthMm < MIN_WIDTH_MM || widthMm > MAX_WIDTH_MM)
                throw new Symbol.InputError("라벨 가로는 " + MIN_WIDTH_MM + "~" + MAX_WIDTH_MM + " mm로 입력해 주세요.");
            if (paperHeightMm < MIN_PAPER_HEIGHT_MM || paperHeightMm > MAX_PAPER_HEIGHT_MM)
                throw new Symbol.InputError("용지 세로는 " + MIN_PAPER_HEIGHT_MM + "~" + MAX_PAPER_HEIGHT_MM + " mm로 입력해 주세요.");
            if (printHeightMm < MIN_PRINT_HEIGHT_MM || printHeightMm > paperHeightMm)
                throw new Symbol.InputError("인쇄 세로는 " + MIN_PRINT_HEIGHT_MM + "~" + paperHeightMm + " mm로 입력해 주세요.");
            if (topOffsetMm < 0 || topOffsetMm + printHeightMm > paperHeightMm)
                throw new Symbol.InputError("상단 여백은 0~" + (paperHeightMm - printHeightMm) + " mm로 입력해 주세요.");
        }

        String summary() {
            if (topOffsetMm > 0) {
                return widthMm + "×" + paperHeightMm + " mm (인쇄 " + printHeightMm + " mm, 상단 +" + topOffsetMm + " mm)";
            }
            return widthMm + "×" + paperHeightMm + " mm (인쇄 영역 " + widthMm + "×" + printHeightMm + " mm)";
        }
    }

    static final class HostStatus {
        final boolean paperOut;
        final boolean paused;
        final boolean headUp;
        final boolean ribbonOut;
        final int formatsInBuffer;
        final int labelsRemaining;

        HostStatus(boolean paperOut, boolean paused, boolean headUp, boolean ribbonOut,
                   int formatsInBuffer, int labelsRemaining) {
            this.paperOut = paperOut;
            this.paused = paused;
            this.headUp = headUp;
            this.ribbonOut = ribbonOut;
            this.formatsInBuffer = formatsInBuffer;
            this.labelsRemaining = labelsRemaining;
        }

        String errorMessage() {
            if (headUp) return "ZT411 프린트 헤드가 열려 있습니다. 덮개를 닫아 주세요.";
            if (paperOut) return "ZT411 용지가 없습니다. 라벨 용지를 확인해 주세요.";
            if (ribbonOut) return "ZT411 리본이 없습니다. 리본을 확인해 주세요.";
            if (paused) return "ZT411이 일시정지 상태입니다. PAUSE를 해제해 주세요.";
            return null;
        }

        boolean idle() {
            return formatsInBuffer == 0 && labelsRemaining == 0;
        }
    }

    static int mmToDots(double mm, int dpi) {
        return Math.max(1, (int) Math.round(mm * dpi / 25.4));
    }

    /** Parse Zebra ~HI response (e.g. "<STX>ZT411-300dpi,V93.21.29Z,12,8192KB,...<ETX>") to DPI. Returns 0 if unknown. */
    static int parseDpiFromHostId(String response) {
        if (response == null) return 0;
        String clean = stripControl(response).trim();
        if (clean.isEmpty()) return 0;
        String[] parts = clean.split(",");
        if (parts.length >= 3) {
            try {
                int dpmm = Integer.parseInt(parts[2].trim());
                if (dpmm == 8) return 203;
                if (dpmm == 12) return 300;
                if (dpmm == 24) return 600;
            } catch (NumberFormatException ignored) {}
        }
        Matcher m = DPI_IN_MODEL.matcher(clean);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); }
            catch (NumberFormatException ignored) {}
        }
        return 0;
    }

    /** Parse Zebra ~HS 3-line response. Returns null if incomplete or malformed. */
    static HostStatus parseHostStatus(String response) {
        if (response == null || response.isEmpty()) return null;
        String[] rawLines = response.replace('\r', '\n').split("\n+");
        String[] lines = new String[3];
        int count = 0;
        for (String line : rawLines) {
            String cleaned = stripControl(line).trim();
            if (!cleaned.isEmpty() && count < 3) lines[count++] = cleaned;
        }
        if (count < 2) return null;
        String[] l1 = lines[0].split(",");
        String[] l2 = lines[1].split(",");
        if (l1.length < 5 || l2.length < 9) return null;
        boolean paperOut = "1".equals(l1[1].trim());
        boolean paused = "1".equals(l1[2].trim());
        int formatsInBuffer = parseIntSafe(l1[4]);
        boolean headUp = "1".equals(l2[2].trim());
        boolean ribbonOut = "1".equals(l2[3].trim());
        int labelsRemaining = parseIntSafe(l2[8]);
        return new HostStatus(paperOut, paused, headUp, ribbonOut, formatsInBuffer, labelsRemaining);
    }

    private static String stripControl(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c != 0x7F) sb.append(c);
        }
        return sb.toString();
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s.trim()); }
        catch (NumberFormatException e) { return 0; }
    }

    /** Render a generated barcode Symbol into an ARGB pixel buffer sized to the ZT411 print area. */
    static int[] generatedPixels(Symbol code, LabelSpec spec, int dpi, int barHeight) {
        int width = mmToDots(spec.widthMm, dpi);
        int height = mmToDots(spec.printHeightMm, dpi);
        if (width < code.minWidth()) {
            throw new Symbol.InputError("선택한 라벨 가로(" + spec.widthMm + " mm)에 인쇄하기에는 코드 내용이 너무 깁니다.");
        }
        int[] pixels = new int[width * height];
        Arrays.fill(pixels, 0xffffffff);
        int mw = code.modules.getWidth();
        int mh = code.modules.getHeight();
        int marginY = Math.max(4, dpi / 50);
        if (code.linear) {
            double scale = (double) width / code.minWidth();
            int left = (int) Math.round((width - mw * scale) / 2);
            int top = marginY;
            int bottom = barHeight - marginY;
            if (bottom > top) {
                int firstRow = top * width;
                for (int x = 0; x < mw; ) {
                    if (!code.modules.get(x, 0)) { x++; continue; }
                    int runStart = x++;
                    while (x < mw && code.modules.get(x, 0)) x++;
                    int start = Math.max(0, left + (int) Math.round(runStart * scale));
                    int end = Math.min(width, left + (int) Math.round(x * scale));
                    if (end > start) Arrays.fill(pixels, firstRow + start, firstRow + end, 0xff000000);
                }
                for (int y = top + 1; y < bottom; y++) {
                    System.arraycopy(pixels, firstRow, pixels, y * width, width);
                }
            }
        } else {
            int scale = Math.min(width / code.minWidth(), height / code.minHeight());
            if (scale < 1) {
                throw new Symbol.InputError("이 코드는 설정된 인쇄 영역(" + spec.widthMm + "×" + spec.printHeightMm
                    + " mm)에 들어가지 않습니다. 내용을 줄이거나 라벨 크기를 키워 주세요.");
            }
            int left = (width - mw * scale) / 2;
            int top = (height - mh * scale) / 2;
            for (int y = 0; y < mh; y++) {
                int rowStart = (top + y * scale) * width;
                boolean hasBlack = false;
                for (int x = 0; x < mw; ) {
                    if (!code.modules.get(x, y)) { x++; continue; }
                    int runStart = x++;
                    while (x < mw && code.modules.get(x, y)) x++;
                    Arrays.fill(pixels, rowStart + left + runStart * scale, rowStart + left + x * scale, 0xff000000);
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

    /** Encode an ARGB pixel buffer into a complete ZPL II ^GFA print job. */
    static byte[] encodeGraphic(int[] pixels, int width, int height, int paperWidthDots,
                                int paperHeightDots, int originX, int originY) {
        if (width <= 0 || height <= 0 || pixels.length != width * height)
            throw new IllegalArgumentException("인쇄 이미지 크기를 확인해 주세요.");
        int bytesPerRow = (width + 7) / 8;
        int totalBytes = bytesPerRow * height;
        String header = String.format(Locale.ROOT,
            "^XA\r\n^PW%d\r\n^LL%d\r\n^LH0,0\r\n^FO%d,%d^GFA,%d,%d,%d,",
            paperWidthDots, paperHeightDots, originX, originY, totalBytes, totalBytes, bytesPerRow);
        String footer = "^FS\r\n^PQ1\r\n^XZ\r\n";
        byte[] headerBytes = header.getBytes(StandardCharsets.US_ASCII);
        byte[] footerBytes = footer.getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[headerBytes.length + totalBytes * 2 + footerBytes.length];
        System.arraycopy(headerBytes, 0, out, 0, headerBytes.length);
        int pos = headerBytes.length;
        for (int y = 0; y < height; y++) {
            int rowStart = y * width;
            for (int bx = 0; bx < bytesPerRow; bx++) {
                int xBase = bx << 3;
                int b = 0;
                int limit = Math.min(8, width - xBase);
                for (int bit = 0; bit < limit; bit++) {
                    if ((pixels[rowStart + xBase + bit] & 0xFF) < 128) {
                        b |= (0x80 >> bit);
                    }
                }
                out[pos++] = (byte) HEX[(b >>> 4) & 0x0F];
                out[pos++] = (byte) HEX[b & 0x0F];
            }
        }
        System.arraycopy(footerBytes, 0, out, pos, footerBytes.length);
        return out;
    }
}
