package kr.codepocket.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Shared print-rendering helpers for MainActivity and HistoryActivity. */
final class PrintJobs {
    static final float ZEBRA_FRONT_WIDTH_MM = 41f;
    static final float ZEBRA_FRONT_HEIGHT_MM = 34f;

    private PrintJobs() {}

    static FrontLabel tryFrontLabel(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try { return new FrontLabel(raw); }
        catch (IllegalArgumentException e) { return null; }
    }

    static String visibleCaption(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder visible = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 32) visible.append((char) (0x2400 + c));
            else visible.append(c == 127 ? '␡' : c);
        }
        return visible.toString();
    }

    static int captionBand(int height) {
        return Math.max(10, Math.min(height / 4, 64));
    }

    static void drawCaption(Bitmap image, String caption, int band) {
        int w = image.getWidth(), h = image.getHeight();
        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setColor(Color.BLACK);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTypeface(Typeface.MONOSPACE);
        ink.setTextSize(band * 0.78f);
        float measured = ink.measureText(caption);
        if (measured > w * 0.92f) ink.setTextSize(ink.getTextSize() * w * 0.92f / measured);
        new Canvas(image).drawText(caption, w / 2f, h - band / 2f - (ink.ascent() + ink.descent()) / 2, ink);
    }

    static byte[] brotherSymbol(Symbol target, int lengthMm, String caption) {
        Bitmap page = null;
        try {
            int height = D600Raster.HEIGHT;
            int band = (caption == null || caption.isEmpty()) ? 0 : captionBand(height);
            int[] pixels = D600Raster.generatedPixels(target, lengthMm, height - band);
            int width = pixels.length / height;
            if (band > 0) {
                page = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                page.setPixels(pixels, 0, width, 0, 0, width, height);
                drawCaption(page, caption, band);
                page.getPixels(pixels, 0, width, 0, 0, width, height);
            }
            return D600Raster.encode(pixels, width);
        } finally {
            if (page != null) page.recycle();
        }
    }

    static byte[] zebraSymbol(Symbol target, ZebraZpl.LabelSpec spec, String caption, int dpi) {
        Bitmap page = null;
        try {
            int paperWidthDots = ZebraZpl.mmToDots(spec.widthMm, dpi);
            int paperHeightDots = ZebraZpl.mmToDots(spec.paperHeightMm, dpi);
            int originX = ZebraZpl.mmToOffsetDots(spec.leftMm, dpi);
            int printWidthDots = Math.min(ZebraZpl.mmToDots(spec.printWidthMm(), dpi),
                Math.max(1, paperWidthDots - originX));
            int logicalW = spec.rotate90 ? paperHeightDots : printWidthDots;
            int logicalH = spec.rotate90 ? printWidthDots : paperHeightDots;
            String areaDesc = spec.rotate90
                ? spec.paperHeightMm + "×" + spec.printWidthMm() + " mm"
                : spec.printWidthMm() + "×" + spec.paperHeightMm + " mm";
            int band = (caption == null || caption.isEmpty()) ? 0 : Math.max(10, Math.min(logicalH / 4, dpi / 3));
            int[] pixels = ZebraZpl.generatedPixels(target, logicalW, logicalH, dpi, logicalH - band, areaDesc);
            if (band > 0) {
                page = Bitmap.createBitmap(logicalW, logicalH, Bitmap.Config.ARGB_8888);
                page.setPixels(pixels, 0, logicalW, 0, 0, logicalW, logicalH);
                drawCaption(page, caption, band);
                page.getPixels(pixels, 0, logicalW, 0, 0, logicalW, logicalH);
            }
            if (spec.rotate90) {
                pixels = ZebraZpl.rotateClockwise(pixels, logicalW, logicalH);
            }
            return ZebraZpl.encodeGraphic(pixels, printWidthDots, paperHeightDots,
                paperWidthDots, paperHeightDots, originX, 0);
        } finally {
            if (page != null) page.recycle();
        }
    }

    static byte[] brotherFrontLabel(Context context, FrontLabel front) throws Exception {
        Bitmap image = null;
        try {
            image = renderBrotherPdf(context, front.pdf(true), true);
            int[] pixels = new int[D600Raster.WIDTH * D600Raster.HEIGHT];
            image.getPixels(pixels, 0, D600Raster.WIDTH, 0, 0, D600Raster.WIDTH, D600Raster.HEIGHT);
            return D600Raster.encode(pixels);
        } finally {
            if (image != null) image.recycle();
        }
    }

    static byte[] zebraFrontLabel(Context context, FrontLabel front,
                                  ZebraZpl.LabelSpec spec, int dpi) throws Exception {
        Bitmap image = null;
        try {
            int paperWidthDots = ZebraZpl.mmToDots(spec.widthMm, dpi);
            int paperHeightDots = ZebraZpl.mmToDots(spec.paperHeightMm, dpi);
            int originX = ZebraZpl.mmToOffsetDots(spec.leftMm, dpi);
            int printWidthDots = Math.min(ZebraZpl.mmToDots(spec.printWidthMm(), dpi),
                Math.max(1, paperWidthDots - originX));
            int logicalW = spec.rotate90 ? paperHeightDots : printWidthDots;
            int logicalH = spec.rotate90 ? printWidthDots : paperHeightDots;
            image = renderZebraFrontLabel(front, logicalW, logicalH, dpi);
            int[] pixels = new int[logicalW * logicalH];
            image.getPixels(pixels, 0, logicalW, 0, 0, logicalW, logicalH);
            if (spec.rotate90) {
                pixels = ZebraZpl.rotateClockwise(pixels, logicalW, logicalH);
            }
            return ZebraZpl.encodeGraphic(pixels, printWidthDots, paperHeightDots,
                paperWidthDots, paperHeightDots, originX, 0);
        } finally {
            if (image != null) image.recycle();
        }
    }

    /** Render ZT411-specific 41×34 mm front label into an ARGB Bitmap at the given dimensions and DPI. */
    static Bitmap renderZebraFrontLabel(FrontLabel front, int width, int height, float dpi) throws WriterException {
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            drawZebraFrontLabel(new Canvas(image), front, width, height, dpi);
            return image;
        } catch (WriterException | RuntimeException e) {
            image.recycle();
            throw e;
        }
    }

    /** Export ZT411-specific 41×34 mm front label as a real-size vector PDF. */
    static byte[] zebraFrontLabelPdf(FrontLabel front) throws WriterException, IOException {
        int pageW = Math.round(ZEBRA_FRONT_WIDTH_MM * 72f / 25.4f);
        int pageH = Math.round(ZEBRA_FRONT_HEIGHT_MM * 72f / 25.4f);
        int w300 = ZebraZpl.mmToDots(ZEBRA_FRONT_WIDTH_MM, 300);
        int h300 = ZebraZpl.mmToDots(ZEBRA_FRONT_HEIGHT_MM, 300);
        PdfDocument doc = new PdfDocument();
        try {
            PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(pageW, pageH, 1).create());
            Canvas canvas = page.getCanvas();
            canvas.save();
            canvas.scale(pageW / (float) w300, pageH / (float) h300);
            drawZebraFrontLabel(canvas, front, w300, h300, 300f);
            canvas.restore();
            doc.finishPage(page);
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            doc.writeTo(out);
            return out.toByteArray();
        } finally {
            doc.close();
        }
    }

    /**
     * Draw the Zebra ZT411 41×34 mm front label layout (upright; rotated 90° CW into 21~55 mm on print).
     * RH: Data Matrix top-left, 3-line bold sans-serif details top-right (tall condensed dir/color), large serial bottom.
     * LH: 3-line details top-left, Data Matrix top-right, large serial bottom.
     */
    static void drawZebraFrontLabel(Canvas canvas, FrontLabel front, int width, int height, float dpi)
            throws WriterException {
        canvas.drawColor(Color.WHITE);
        float dpmm = dpi / 25.4f;
        float fit = Math.min(1f, Math.min(width / (ZEBRA_FRONT_WIDTH_MM * dpmm),
            height / (ZEBRA_FRONT_HEIGHT_MM * dpmm)));
        float mm = dpmm * fit;
        float ox = (width - ZEBRA_FRONT_WIDTH_MM * mm) / 2f;
        float oy = (height - ZEBRA_FRONT_HEIGHT_MM * mm) / 2f;

        // 1. Sharp integer-dot Data Matrix (13.6 × 13.6 mm box at top-left for RH, top-right for LH)
        BitMatrix matrix = front.dataMatrix();
        int mw = matrix.getWidth(), mh = matrix.getHeight();
        int dotsPerModule = (int) Math.floor(13.8f * mm / Math.max(mw, mh));
        if (dotsPerModule < 2) {
            throw new IllegalArgumentException("라벨에 선명하게 인쇄하기에는 원문이 너무 깁니다.");
        }
        float dmW = mw * dotsPerModule;
        float dmH = mh * dotsPerModule;
        float dmBoxLeftMm = front.leftHand ? 23.2f : 4.2f;
        float dmBoxTopMm = 2.8f;
        float dmLeft = Math.round(ox + (dmBoxLeftMm + 6.8f) * mm - dmW / 2f);
        float dmTop = Math.round(oy + (dmBoxTopMm + 6.8f) * mm - dmH / 2f);
        Paint dmPaint = new Paint();
        dmPaint.setAntiAlias(false);
        dmPaint.setStyle(Paint.Style.FILL);
        dmPaint.setColor(Color.BLACK);
        for (int y = 0; y < mh; y++) {
            float topY = dmTop + y * dotsPerModule;
            for (int x = 0; x < mw; ) {
                if (!matrix.get(x, y)) { x++; continue; }
                int runStart = x++;
                while (x < mw && matrix.get(x, y)) x++;
                canvas.drawRect(dmLeft + runStart * dotsPerModule, topY,
                    dmLeft + x * dotsPerModule, topY + dotsPerModule, dmPaint);
            }
        }

        // 2. Top-side 3-line bold sans-serif details aligned with the Data Matrix band
        float colLeft = ox + (front.leftHand ? 3.8f : 19.5f) * mm;
        float colWidth = 17.7f * mm;
        float colRight = colLeft + colWidth;
        Typeface boldSans = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
        Typeface regularSans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
        Rect bounds = new Rect();

        // Line 1: Date (e.g., 20261228)
        Paint line1 = makeCapPaint(boldSans, 2.85f * mm, 0.92f, 0f, bounds);
        float baseline1 = oy + 2.8f * mm - bounds.top;
        fitPaintWidth(line1, front.date, colWidth);
        canvas.drawText(front.date, colLeft, baseline1, line1);

        // Line 2: Identifier (e.g., AOSBR0001)
        Paint line2 = makeCapPaint(boldSans, 3.15f * mm, 0.80f, 0f, bounds);
        float baseline2 = oy + 6.6f * mm - bounds.top;
        fitPaintWidth(line2, front.identifier, colWidth);
        canvas.drawText(front.identifier, colLeft, baseline2, line2);

        // Line 3: Tall condensed Direction (left) + Color (right) matching ZT411 sample
        Paint line3 = makeCapPaint(boldSans, 4.45f * mm, 0.56f, 0f, bounds);
        float baseline3 = oy + 10.9f * mm - bounds.top;
        float dirW = line3.measureText(front.direction);
        float colorW = line3.measureText(front.color);
        float minGap = 1.8f * mm;
        float line3Span = colWidth - 0.5f * mm;
        if (dirW + colorW + minGap > line3Span && (dirW + colorW) > 0f) {
            float shrink = Math.max(0.35f, (line3Span - minGap) / (dirW + colorW));
            line3.setTextScaleX(line3.getTextScaleX() * shrink);
        }
        canvas.drawText(front.direction, colLeft, baseline3, line3);
        line3.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(front.color, colRight - 0.5f * mm, baseline3, line3);

        // 3. Large clean sans-serif Serial code across the bottom (e.g., FL60, PD17)
        float serialLeft = ox + 5.1f * mm;
        float maxSerialWidth = 31.4f * mm;
        Paint serialPaint = makeCapPaint(regularSans, 7.25f * mm, 1.02f, 0.05f, bounds);
        float serialBaseline = oy + 19.7f * mm - bounds.top;
        float measuredSerial = serialPaint.measureText(front.serial);
        if (measuredSerial > maxSerialWidth) {
            serialPaint.setLetterSpacing(0f);
            measuredSerial = serialPaint.measureText(front.serial);
        }
        if (measuredSerial > maxSerialWidth && measuredSerial > 0f) {
            float ratio = maxSerialWidth / measuredSerial;
            if (ratio >= 0.65f) {
                serialPaint.setTextScaleX(serialPaint.getTextScaleX() * ratio);
            } else {
                serialPaint.setTextScaleX(serialPaint.getTextScaleX() * 0.65f);
                float afterCondense = serialPaint.measureText(front.serial);
                if (afterCondense > maxSerialWidth && afterCondense > 0f) {
                    serialPaint.setTextSize(serialPaint.getTextSize() * (maxSerialWidth / afterCondense));
                    serialPaint.getTextBounds("H0", 0, 2, bounds);
                    serialBaseline = oy + 19.7f * mm + (7.25f * mm - bounds.height()) / 2f - bounds.top;
                }
            }
        }
        canvas.drawText(front.serial, serialLeft, serialBaseline, serialPaint);
    }

    private static Paint makeCapPaint(Typeface typeface, float capHeightPx, float scaleX,
                                      float letterSpacing, Rect outBounds) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.BLACK);
        paint.setTypeface(typeface);
        paint.setTextScaleX(scaleX);
        if (letterSpacing != 0f) paint.setLetterSpacing(letterSpacing);
        paint.setTextSize(capHeightPx / 0.72f);
        paint.getTextBounds("H0", 0, 2, outBounds);
        if (outBounds.height() > 0) {
            paint.setTextSize(paint.getTextSize() * (capHeightPx / outBounds.height()));
            paint.getTextBounds("H0", 0, 2, outBounds);
        }
        return paint;
    }

    private static void fitPaintWidth(Paint paint, String text, float maxWidth) {
        float measured = paint.measureText(text);
        if (measured > maxWidth && measured > 0f) {
            paint.setTextScaleX(paint.getTextScaleX() * (maxWidth / measured));
        }
    }

    static Bitmap renderBrotherPdf(Context context, byte[] pdf, boolean print) throws IOException {
        File file = File.createTempFile("front-label-", ".pdf", context.getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(file)) { out.write(pdf); }
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer renderer = new PdfRenderer(fd);
                 PdfRenderer.Page page = renderer.openPage(0)) {
                int width = print ? D600Raster.WIDTH : FrontLabel.WIDTH_MM * 24;
                int height = print ? D600Raster.HEIGHT : FrontLabel.HEIGHT_MM * 24;
                Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                image.eraseColor(Color.WHITE);
                Matrix scale = new Matrix();
                float factor = print ? 180f / 72 : 24 * 25.4f / 72;
                scale.setScale(factor, factor);
                if (print) scale.postTranslate(0, -21); // 24 mm spans 170 dots, with 128 printable in the middle.
                page.render(image, null, scale, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                return image;
            }
        } finally { file.delete(); }
    }
}
