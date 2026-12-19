package kr.codepocket.app;

// Full ASCII Code 39 maps each ASCII character to one or two basic Code 39 symbols.
final class Extended39 {
    static final String NAME="CODE39FIVE (Full ASCII)";
    static final String SCAN_FORMAT="CODE_39_FULL_ASCII";
    private static final String[] CODES=new String[128];
    private static final java.util.Map<String,Character> DECODE_MAP=new java.util.HashMap<>(128);
    static {
        for(int c=0;c<128;c++) {
            if(c==0) CODES[c]="%U";
            else if(c<=26) CODES[c]=pair('$','A'+c-1);
            else if(c<=31) CODES[c]=pair('%','A'+c-27);
            else if(c==' ' || c=='-' || c=='.' || c>='0' && c<='9' || c>='A' && c<='Z')
                CODES[c]=String.valueOf((char)c);
            else if(c<=':') CODES[c]=pair('/','A'+c-'!');
            else if(c<='?') CODES[c]=pair('%','F'+c-';');
            else if(c=='@') CODES[c]="%V";
            else if(c<='_') CODES[c]=pair('%','K'+c-'[');
            else if(c=='`') CODES[c]="%W";
            else if(c<='z') CODES[c]=pair('+','A'+c-'a');
            else CODES[c]=pair('%','P'+c-'{');
            if(CODES[c].length()==2) DECODE_MAP.put(CODES[c],(char)c);
        }
    }
    private static String pair(char prefix,int suffix){return ""+prefix+(char)suffix;}

    static String encode(String value){
        StringBuilder encoded=new StringBuilder(value.length()*2);
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(c>=128)throw new Symbol.InputError("Full ASCII Code 39에는 ASCII 문자만 입력할 수 있습니다.");
            encoded.append(CODES[c]);
        }
        if(encoded.length()>80)throw new Symbol.InputError("Full ASCII 변환 후 80기호까지 생성할 수 있습니다.");
        return encoded.toString();
    }

    static String decode(String basic){
        StringBuilder result=new StringBuilder(basic.length());
        for(int i=0;i<basic.length();i++){
            char c=basic.charAt(i);
            if("$%+/".indexOf(c)<0){result.append(c);continue;}
            if(i+1>=basic.length())return null;
            Character ascii=DECODE_MAP.get(basic.substring(i,i+2));
            if(ascii==null)return null;
            result.append(ascii.charValue()); i++;
        }
        return result.toString();
    }
}
