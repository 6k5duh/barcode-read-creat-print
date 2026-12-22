package kr.codepocket.app;

// Full ASCII Code 39 maps each ASCII character to one or two basic Code 39 symbols.
final class Extended39 {
    static final String NAME="CODE39FIVE (Full ASCII)";
    static final String SCAN_FORMAT="CODE_39_FULL_ASCII";
    private static final String[] CODES = new String[128];
    private static final byte[][] DECODE_TABLE = new byte[4][26];
    static {
        for (byte[] row : DECODE_TABLE) java.util.Arrays.fill(row, (byte) -1);
        for (int c = 0; c < 128; c++) {
            if (c == 0) CODES[c] = "%U";
            else if (c <= 26) CODES[c] = pair('$', 'A' + c - 1);
            else if (c <= 31) CODES[c] = pair('%', 'A' + c - 27);
            else if (c == ' ' || c == '-' || c == '.' || c >= '0' && c <= '9' || c >= 'A' && c <= 'Z')
                CODES[c] = String.valueOf((char) c);
            else if (c <= ':') CODES[c] = pair('/', 'A' + c - '!');
            else if (c <= '?') CODES[c] = pair('%', 'F' + c - ';');
            else if (c == '@') CODES[c] = "%V";
            else if (c <= '_') CODES[c] = pair('%', 'K' + c - '[');
            else if (c == '`') CODES[c] = "%W";
            else if (c <= 'z') CODES[c] = pair('+', 'A' + c - 'a');
            else CODES[c] = pair('%', 'P' + c - '{');
            if (CODES[c].length() == 2) {
                DECODE_TABLE[prefixIndex(CODES[c].charAt(0))][CODES[c].charAt(1) - 'A'] = (byte) c;
            }
        }
    }
    private static int prefixIndex(char c) {
        switch (c) {
            case '$': return 0;
            case '%': return 1;
            case '+': return 2;
            case '/': return 3;
            default: return -1;
        }
    }
    private static String pair(char prefix, int suffix){ return "" + prefix + (char) suffix; }

    static String encode(String value){
        StringBuilder encoded = new StringBuilder(value.length() * 2);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 128) throw new Symbol.InputError("Full ASCII Code 39에는 ASCII 문자만 입력할 수 있습니다.");
            encoded.append(CODES[c]);
        }
        if (encoded.length() > 80) throw new Symbol.InputError("Full ASCII 변환 후 80기호까지 생성할 수 있습니다.");
        return encoded.toString();
    }

    static String decode(String basic){
        StringBuilder result = new StringBuilder(basic.length());
        for (int i = 0; i < basic.length(); i++) {
            char c = basic.charAt(i);
            int p = prefixIndex(c);
            if (p < 0) { result.append(c); continue; }
            if (i + 1 >= basic.length()) return null;
            char next = basic.charAt(i + 1);
            if (next < 'A' || next > 'Z') return null;
            byte ascii = DECODE_TABLE[p][next - 'A'];
            if (ascii < 0) return null;
            result.append((char) ascii);
            i++;
        }
        return result.toString();
    }
}
