package kr.codepocket.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;
import com.google.zxing.client.result.URIParsedResult;
import com.google.zxing.client.result.URIResultParser;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.Result;

final class QrLink {
    private static final Pattern SCHEME_PATTERN = Pattern.compile("(?s)^[a-zA-Z][a-zA-Z0-9+.-]*:.*");
    private static final URIResultParser URI_PARSER = new URIResultParser();
    final String address, scheme, label;
    private QrLink(String address,String scheme,String label){
        this.address=address; this.scheme=scheme; this.label=label;
    }

    static QrLink from(String format,String raw){
        if(!"QR_CODE".equals(format) || raw==null)return null;
        String text=raw.trim();
        if(text.isEmpty())return null;
        // Recognize domains encoded without a scheme, leaving ordinary QR text alone.
        if(!SCHEME_PATTERN.matcher(text).matches()){
            URIParsedResult parsed=URI_PARSER.parse(new Result(text,null,null,BarcodeFormat.QR_CODE));
            if(parsed==null)return null;
            text=parsed.getURI();
        }
        try{
            URI uri=new URI(text);
            if(uri.getScheme()==null || uri.getRawSchemeSpecificPart().isEmpty())return null;
            String scheme=uri.getScheme().toLowerCase(Locale.ROOT);
            String label;
            switch(scheme){
                case "http": case "https":
                    if(uri.getRawAuthority()==null || uri.getRawAuthority().isEmpty())return null;
                    label="웹 링크 열기";break;
                case "tel": label="전화 앱 열기";break;
                case "mailto": label="메일 앱 열기";break;
                case "sms": case "smsto": label="문자 앱 열기";break;
                case "geo": label="지도 앱 열기";break;
                case "file": case "content": case "data": case "javascript": case "android-app":
                case "android.resource": case "about": case "intent": return null;
                default:
                    if(!uri.getRawSchemeSpecificPart().startsWith("//"))return null;
                    label="외부 앱으로 열기";
            }
            return new QrLink(scheme+text.substring(text.indexOf(':')),scheme,label);
        }catch(URISyntaxException e){return null;}
    }

    void open(Activity activity){
        Intent intent;
        Uri uri=Uri.parse(address);
        switch(scheme){
            case "geo": intent=new Intent(Intent.ACTION_VIEW,uri);break;
            case "tel": intent=new Intent(Intent.ACTION_DIAL,uri);break;
            case "mailto": case "sms": case "smsto": intent=new Intent(Intent.ACTION_SENDTO,uri);break;
            default: intent=new Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE);
        }
        try{activity.startActivity(intent);}
        catch(ActivityNotFoundException | SecurityException e){
            Toast.makeText(activity,"이 링크를 열 수 있는 앱이 없습니다.",Toast.LENGTH_LONG).show();
        }
    }
}
