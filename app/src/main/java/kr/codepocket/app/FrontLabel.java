package kr.codepocket.app;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** One-page, vector tape label. Layout coordinates use millimetres from the top left. */
final class FrontLabel {
    static final int WIDTH_MM = 41, HEIGHT_MM = 24;
    private static final Pattern PART_PATTERN = Pattern.compile("[A-Z0-9]{7,}");
    private static final Pattern TRACE_PATTERN = Pattern.compile("[0-9]{6}.*[A-Za-z0-9]{9}");
    private static final Pattern SERIAL_PATTERN = Pattern.compile("[A-Za-z0-9._/-]{1,16}");
    final String serial, date, identifier, direction, color;
    final boolean leftHand;
    private final String payload;
    private BitMatrix cachedMatrix;

    FrontLabel(String raw) {
        payload = raw;
        String prefix = "[)>\03606\035";
        if (!raw.startsWith(prefix) || !raw.endsWith("\036\004"))
            throw new IllegalArgumentException("형식 06 부품 라벨의 전체 원문이 필요합니다.");
        Map<Character,String> fields = new HashMap<>();
        for (String field : raw.substring(prefix.length(), raw.length()-2).split("\035")) {
            if (field.isEmpty()) continue;
            char key = field.charAt(0);
            if ("PSTC".indexOf(key) >= 0 && fields.put(key, field.substring(1)) != null)
                throw new IllegalArgumentException("중복된 필드가 있습니다: " + key);
        }
        String part = fields.getOrDefault('P',"");
        String trace = fields.getOrDefault('T',"");
        serial = fields.getOrDefault('S',"");
        if (!PART_PATTERN.matcher(part).matches() || !TRACE_PATTERN.matcher(trace).matches() || !SERIAL_PATTERN.matcher(serial).matches())
            throw new IllegalArgumentException("P(품번), T(날짜·식별값), S(전면 표기)를 확인해 주세요.");
        char axle = part.charAt(1), side = part.charAt(4);
        if ((axle!='2' && axle!='3') || (side!='1' && side!='2' && side!='3' && side!='4'))
            throw new IllegalArgumentException("품번의 앞뒤 또는 좌우 위치를 판정할 수 없습니다.");
        String end = axle=='2' ? "F" : "R";
        leftHand = side=='1' || side=='3';
        String hand = leftHand ? "L" : "R";
        if (fields.containsKey('C') && !fields.get('C').equals(end + hand + part))
            throw new IllegalArgumentException("P값과 C값의 품번 또는 방향이 일치하지 않습니다.");
        direction = end + "/" + hand + "H";
        color = part.substring(part.length()-2);
        date = "20" + trace.substring(0,6);
        try { LocalDate.parse(date, java.time.format.DateTimeFormatter.BASIC_ISO_DATE); }
        catch (DateTimeException e) { throw new IllegalArgumentException("T값의 날짜를 확인해 주세요."); }
        identifier = trace.substring(trace.length()-9);
    }

    private static String format(String pattern, Object... args) {
        return String.format(Locale.ROOT,pattern,args);
    }

    private static void text(StringBuilder page,String value,double x,double baseline,double size){
        // All displayed fields have been restricted to PDF-safe ASCII.
        page.append(format("BT /F1 %.3f Tf 1 0 0 1 %.3f %.3f Tm (%s) Tj ET\n",
            size,x,HEIGHT_MM-baseline,value));
    }

    byte[] pdf() throws WriterException { return pdf(180.0, false); }

    byte[] pdf(boolean thermal) throws WriterException { return pdf(180.0, thermal); }

    BitMatrix dataMatrix() throws WriterException {
        BitMatrix matrix = cachedMatrix;
        if (matrix == null) {
            matrix = Symbol.create(payload, BarcodeFormat.DATA_MATRIX).modules;
            cachedMatrix = matrix;
        }
        return matrix;
    }

    byte[] pdf(double dpi, boolean thermal) throws WriterException {
        BitMatrix matrix = dataMatrix();
        int mw = matrix.getWidth(), mh = matrix.getHeight();
        StringBuilder page = new StringBuilder(mw * mh * 6 + 512);
        page.append("q\n2.83464567 0 0 2.83464567 0 0 cm\n0 g\n");
        // Keep the thermal dots square and leave blank tape around the finder pattern.
        double dot = 25.4 / dpi;
        int dotsPerModule = (int)(13.8/(dot*Math.max(mw,mh)));
        if(dotsPerModule < 2) throw new IllegalArgumentException("24 mm 라벨에 선명하게 인쇄하기에는 원문이 너무 깁니다.");
        double module = dotsPerModule*dot;
        double x0 = Math.round(((leftHand?32.2:8.8)-mw*module/2)/dot)*dot;
        double y0 = Math.round((9.0-mh*module/2)/dot)*dot;
        if(thermal)y0=Math.max(y0,26*dot);
        page.append(format("q %.6f 0 0 %.6f %.5f %.5f cm\n",module,module,x0,HEIGHT_MM-y0-mh*module));
        for (int y=0;y<mh;y++){
            int pdfY = mh - 1 - y;
            for (int x=0;x<mw;){
                if(!matrix.get(x,y)){x++;continue;}
                int start=x++;
                while(x<mw && matrix.get(x,y)) x++;
                page.append(start).append(' ').append(pdfY).append(' ').append(x-start).append(" 1 re\n");
            }
        }
        page.append("f Q\n");
        double tx=leftHand?2.3:16.6;
        double detailSize=1.625+3*25.4/72; // PDF user space is in millimetres.
        double firstBaseline=y0+0.62*detailSize; // Courier Bold numeral height above the baseline.
        double lineSpacing=detailSize*1.18;
        text(page,date,tx,firstBaseline,detailSize);
        text(page,identifier,tx,firstBaseline+lineSpacing,detailSize);
        text(page,direction,tx,firstBaseline+2*lineSpacing,detailSize);
        text(page,color,tx+11.5,firstBaseline+2*lineSpacing,detailSize);
        // Align the main code with the details and keep longer serials inside that column.
        double columnEnd=leftHand?x0-1.0:WIDTH_MM-2.0;
        double size=Math.min(8.8,(columnEnd-tx)/(0.6*serial.length()));
        text(page,serial,tx,thermal?20.5:21.0,size);
        page.append("Q\n");
        String[] headerObjects={
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            format("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %.6f %.6f] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",WIDTH_MM*72/25.4,HEIGHT_MM*72/25.4),
            "<< /Type /Font /Subtype /Type1 /BaseFont /Courier-Bold >>"
        };
        StringBuilder pdf = new StringBuilder(page.length() + 512);
        pdf.append("%PDF-1.4\n");
        int[] offsets = new int[5];
        for (int i = 0; i < headerObjects.length; i++) {
            offsets[i] = pdf.length();
            pdf.append(i + 1).append(" 0 obj\n").append(headerObjects[i]).append("\nendobj\n");
        }
        offsets[4] = pdf.length();
        pdf.append("5 0 obj\n<< /Length ").append(page.length()).append(" >>\nstream\n")
            .append(page).append("endstream\nendobj\n");
        int xref = pdf.length();
        pdf.append("xref\n0 6\n0000000000 65535 f \n");
        for (int offset : offsets) pdf.append(format("%010d 00000 n \n", offset));
        pdf.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        return pdf.toString().getBytes(StandardCharsets.US_ASCII);
    }
}
