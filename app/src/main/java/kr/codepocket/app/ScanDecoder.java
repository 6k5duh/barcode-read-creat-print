package kr.codepocket.app;

import com.google.zxing.*;
import com.google.zxing.common.BitArray;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.datamatrix.DataMatrixReader;
import com.google.zxing.pdf417.PDF417Reader;
import java.util.*;

/** Confined to the camera decode worker. Each call counts as one distinct frame. */
final class ScanDecoder {
    private final DataMatrixReader matrixReader = new DataMatrixReader();
    private final MultiFormatReader fallback = new MultiFormatReader();
    private final MultiFormatReader rotatedOneD = new MultiFormatReader();
    private final PDF417Reader pdf417Reader = new PDF417Reader();
    private final Map<DecodeHintType, Object> pdf417Hints;
    private Result candidate;
    private int consecutive;
    private boolean candidateTurned;
    private int frameCounter;
    private BitMatrix horizCropMatrix;
    private BitMatrix vertCropMatrix;
    private BitArray rowBuffer;
    byte[] rotated;
    boolean turned;

    /** Lightweight binarizer wrapping an already-binarized BitMatrix slice. */
    private static final class PreBinarized extends Binarizer {
        private final BitMatrix matrix;

        PreBinarized(BitMatrix matrix) {
            super(new DummyLuminance(matrix.getWidth(), matrix.getHeight()));
            this.matrix = matrix;
        }

        @Override public BitArray getBlackRow(int y, BitArray row) {
            return matrix.getRow(y, row);
        }

        @Override public BitMatrix getBlackMatrix() {
            return matrix;
        }

        @Override public Binarizer createBinarizer(LuminanceSource source) {
            return new HybridBinarizer(source);
        }
    }

    private static final class DummyLuminance extends LuminanceSource {
        DummyLuminance(int width, int height) { super(width, height); }
        @Override public byte[] getRow(int y, byte[] row) { throw new UnsupportedOperationException(); }
        @Override public byte[] getMatrix() { throw new UnsupportedOperationException(); }
    }

    ScanDecoder() {
        EnumSet<BarcodeFormat> oneDFormats = EnumSet.of(
            BarcodeFormat.CODE_128,
            BarcodeFormat.CODE_39,
            BarcodeFormat.CODE_93,
            BarcodeFormat.EAN_13,
            BarcodeFormat.EAN_8,
            BarcodeFormat.UPC_A,
            BarcodeFormat.UPC_E,
            BarcodeFormat.ITF,
            BarcodeFormat.CODABAR
        );
        EnumSet<BarcodeFormat> allFormats = EnumSet.copyOf(oneDFormats);
        allFormats.add(BarcodeFormat.QR_CODE);
        allFormats.add(BarcodeFormat.PDF_417);
        allFormats.add(BarcodeFormat.AZTEC);

        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, allFormats);
        hints.put(DecodeHintType.TRY_HARDER, true);
        fallback.setHints(hints);

        Map<DecodeHintType, Object> oneDHints = new EnumMap<>(DecodeHintType.class);
        oneDHints.put(DecodeHintType.POSSIBLE_FORMATS, oneDFormats);
        oneDHints.put(DecodeHintType.TRY_HARDER, true);
        rotatedOneD.setHints(oneDHints);

        pdf417Hints = new EnumMap<>(DecodeHintType.class);
        pdf417Hints.put(DecodeHintType.TRY_HARDER, true);
    }

    void reset() {
        candidate = null;
        consecutive = 0;
        candidateTurned = false;
        turned = false;
        frameCounter = 0;
    }

    private static BinaryBitmap image(byte[] frame, int width, int height, int x, int y, int w, int h) {
        return new BinaryBitmap(new HybridBinarizer(new PlanarYUVLuminanceSource(frame, width, height, x, y, w, h, false)));
    }

    private static BinaryBitmap fastImage(byte[] frame, int width, int height) {
        return new BinaryBitmap(new GlobalHistogramBinarizer(new PlanarYUVLuminanceSource(frame, width, height, 0, 0, width, height, false)));
    }

    private BitMatrix slice(BitMatrix src, int x, int y, int cw, int ch, boolean horizontal) {
        BitMatrix dst = horizontal ? horizCropMatrix : vertCropMatrix;
        if (dst == null || dst.getWidth() != cw || dst.getHeight() != ch) {
            dst = new BitMatrix(cw, ch);
            if (horizontal) horizCropMatrix = dst;
            else vertCropMatrix = dst;
        } else {
            dst.clear();
        }
        int srcW = src.getWidth();
        if (rowBuffer == null || rowBuffer.getSize() != srcW) {
            rowBuffer = new BitArray(srcW);
        }
        int xEnd = x + cw;
        int firstWord = x >>> 5;
        int lastWord = (xEnd - 1) >>> 5;
        for (int ry = 0; ry < ch; ry++) {
            rowBuffer = src.getRow(y + ry, rowBuffer);
            int[] bits = rowBuffer.getBitArray();
            for (int wi = firstWord; wi <= lastWord; wi++) {
                int word = bits[wi];
                if (word == 0) continue;
                int baseX = wi << 5;
                if (wi == firstWord && (x & 31) != 0) {
                    word &= -1 << (x & 31);
                }
                if (wi == lastWord && (xEnd & 31) != 0) {
                    word &= (1 << (xEnd & 31)) - 1;
                }
                while (word != 0) {
                    int bit = Integer.numberOfTrailingZeros(word);
                    dst.set(baseX + bit - x, ry);
                    word &= word - 1;
                }
            }
        }
        return dst;
    }

    private Result matrix(BinaryBitmap image, int x, int y) {
        try {
            Result result = matrixReader.decode(image);
            ResultPoint[] points = result.getResultPoints();
            if (points != null && (x != 0 || y != 0)) {
                for (int i = 0; i < points.length; i++) {
                    if (points[i] != null) points[i] = new ResultPoint(points[i].getX() + x, points[i].getY() + y);
                }
            }
            return result;
        } catch (ReaderException e) {
            return null;
        } finally {
            matrixReader.reset();
        }
    }

    private Result other(BinaryBitmap image) {
        try { return fallback.decodeWithState(image); }
        catch (NotFoundException e) { return null; }
        finally { fallback.reset(); }
    }

    private Result otherRotated(byte[] rotatedData, int rw, int rh, boolean allowPdf417) {
        // 1D readers only sample rows via getBlackRow(), avoiding a full 2D HybridBinarizer pass.
        try {
            return rotatedOneD.decodeWithState(fastImage(rotatedData, rw, rh));
        } catch (NotFoundException ignored) {
        } finally {
            rotatedOneD.reset();
        }
        if (!allowPdf417) return null;
        try {
            return pdf417Reader.decode(image(rotatedData, rw, rh, 0, 0, rw, rh), pdf417Hints);
        } catch (ReaderException e) {
            return null;
        } finally {
            pdf417Reader.reset();
        }
    }

    private void rotateClockwise(byte[] data, int w, int h) {
        if (rotated == null || rotated.length != w * h) rotated = new byte[w * h];
        for (int by = 0; by < h; by += 32) {
            int yEnd = Math.min(by + 32, h);
            for (int bx = 0; bx < w; bx += 32) {
                int xEnd = Math.min(bx + 32, w);
                for (int y = by; y < yEnd; y++) {
                    int srcRow = y * w;
                    int dstCol = h - 1 - y;
                    for (int x = bx; x < xEnd; x++) {
                        rotated[x * h + dstCol] = data[srcRow + x];
                    }
                }
            }
        }
    }

    Result decode(byte[] data, int w, int h, boolean matrixOnly) {
        int frame = frameCounter++;
        turned = false;
        BinaryBitmap full = image(data, w, h, 0, 0, w, h);
        Result result = matrix(full, 0, 0);
        if (result == null) {
            BitMatrix fullMatrix;
            try { fullMatrix = full.getBlackMatrix(); }
            catch (NotFoundException e) { fullMatrix = null; }
            if (fullMatrix != null) {
                // Interleave horizontal (0,1) and vertical (2,3) crops across frames using the already-binarized matrix.
                int startCrop = (frame & 1) * 2;
                for (int offset = 0; result == null && offset < 2; offset++) {
                    int i = startCrop + offset;
                    boolean horizontal = i < 2;
                    int cw = horizontal ? 3 * w / 5 : w;
                    int ch = horizontal ? h : 3 * h / 5;
                    int x = i == 1 ? w - cw : 0;
                    int y = i == 3 ? h - ch : 0;
                    BitMatrix cropped = slice(fullMatrix, x, y, cw, ch, horizontal);
                    result = matrix(new BinaryBitmap(new PreBinarized(cropped)), x, y);
                }
            }
        }
        if (result != null || matrixOnly) {
            candidate = null; consecutive = 0; candidateTurned = false;
            return result;
        }
        boolean checkRotatedPdf417 = (candidate != null && candidate.getBarcodeFormat() == BarcodeFormat.PDF_417)
            || (frame & 3) == 3;
        if (candidate != null && candidateTurned) {
            rotateClockwise(data, w, h);
            result = otherRotated(rotated, h, w, checkRotatedPdf417);
            if (result != null) { turned = true; }
            else { result = other(full); }
        } else {
            result = other(full);
            if (result == null && (frame & 1) == 1) {
                rotateClockwise(data, w, h);
                result = otherRotated(rotated, h, w, checkRotatedPdf417);
                turned = result != null;
            }
        }
        if (result == null) {
            candidate = null; consecutive = 0; candidateTurned = false;
            return null;
        }
        boolean same = candidate != null && result.getBarcodeFormat() == candidate.getBarcodeFormat()
            && result.getText().equals(candidate.getText());
        consecutive = same ? consecutive + 1 : 1;
        candidate = result;
        candidateTurned = turned;
        return consecutive >= 3 ? result : null;
    }
}
