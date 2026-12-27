package kr.codepocket.app;

import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import java.util.EnumMap;
import java.util.Map;
import java.util.regex.Pattern;

final class Symbol {
    private static final Pattern CODE39_PATTERN = Pattern.compile("[0-9A-Z .$/+%-]{1,80}");
    private static final MultiFormatWriter WRITER = new MultiFormatWriter();
    static final class InputError extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        InputError(String message) { super(message); }
    }

    final BitMatrix modules;
    final int margin;
    final boolean linear;

    private Symbol(BitMatrix modules, int margin, boolean linear) {
        this.modules = modules;
        this.margin = margin;
        this.linear = linear;
    }

    private static boolean isIso88591(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0xFF) return false;
        }
        return true;
    }

    static Symbol create(String text, BarcodeFormat type) throws WriterException {
        if (text.isEmpty()) throw new InputError("내용을 입력해 주세요.");
        Map<EncodeHintType,Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.MARGIN, 0);
        boolean linear = type != BarcodeFormat.QR_CODE && type != BarcodeFormat.DATA_MATRIX
            && type != BarcodeFormat.AZTEC && type != BarcodeFormat.PDF_417;
        if (type == BarcodeFormat.QR_CODE) hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        if (type == BarcodeFormat.DATA_MATRIX && !isIso88591(text)) {
            hints.put(EncodeHintType.DATA_MATRIX_COMPACT, true);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        }
        if (type == BarcodeFormat.CODE_39 && !CODE39_PATTERN.matcher(text).matches()) {
            throw new InputError("Code 39는 영문 대문자, 숫자, 공백, 기호(- . $ / + %)로 최대 80자까지 입력할 수 있습니다.");
        }
        BitMatrix modules = WRITER.encode(text, type, 0, 0, hints);
        return new Symbol(modules, linear ? 16 : 4, linear);
    }

    static Symbol fromScan(String format, String raw) throws WriterException {
        if (raw == null || raw.isEmpty()) throw new InputError("출력할 바코드 내용이 없습니다.");
        if (Extended39.SCAN_FORMAT.equals(format)) {
            return create(Extended39.encode(raw), BarcodeFormat.CODE_39);
        }
        BarcodeFormat type;
        try {
            type = BarcodeFormat.valueOf(format);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new InputError("이 바코드 형식(" + format + ")은 다시 생성하여 출력할 수 없습니다.");
        }
        try {
            return create(raw, type);
        } catch (IllegalArgumentException e) {
            if (e instanceof InputError) throw e;
            throw new InputError("이 바코드 형식(" + format.replace('_', ' ') + ")은 다시 생성하여 출력할 수 없습니다.");
        }
    }

    int minWidth() { return modules.getWidth() + 2 * margin; }
    int minHeight() { return linear ? 32 : modules.getHeight() + 2 * margin; }

    Layout fit(int width, int height) {
        if (width < minWidth() || height < minHeight() || width > 4096 || height > 4096) {
            throw new InputError("가로 " + minWidth() + " px 이상, 세로 " + minHeight()
                + " px 이상으로 입력해 주세요. 각 변의 최대 크기는 4096 px입니다.");
        }
        int sx = width / minWidth();
        if (!linear) sx = Math.min(sx, height / minHeight());
        int sy = linear ? height : sx;
        return new Layout(sx, sy, (width - modules.getWidth() * sx) / 2,
            (height - modules.getHeight() * sy) / 2);
    }

    static final class Layout {
        final int sx, sy, left, top;
        Layout(int sx, int sy, int left, int top) {
            this.sx = sx; this.sy = sy; this.left = left; this.top = top;
        }
    }
}
