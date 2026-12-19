package kr.codepocket.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import java.io.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends ThemedActivity {
    private static final String[] FORMATS={"QR 코드","Code 128","EAN-13","Data Matrix","Code 39",Extended39.NAME};
    private static final BarcodeFormat[] TYPES={BarcodeFormat.QR_CODE,BarcodeFormat.CODE_128,BarcodeFormat.EAN_13,BarcodeFormat.DATA_MATRIX,BarcodeFormat.CODE_39};
    private static final int FULL_39=5;
    private LinearLayout body;
    private EditText input;
    private Spinner spinner;
    private boolean creating;
    private String draft="", generated="", result="", resultType="";
    private int selected, rendered;
    private Symbol symbol;
    private Bitmap previewBitmap;
    private String previewKey;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final long EXIT_CONFIRM_MS=1000L;
    private static final long EXIT_FADE_MS=350L;
    private static final String EXIT_MESSAGE="뒤로가기 한번 더 하면 종료됩니다";
    private final Handler exitHandler=new Handler(Looper.getMainLooper());
    private TextView exitBanner;
    private long lastBackPressMs;
    private Object backCallback;
    private final Runnable fadeExitBanner=()->{
        if(exitBanner==null)return;
        exitBanner.animate().cancel();
        exitBanner.animate().alpha(0f).setDuration(EXIT_FADE_MS)
            .withEndAction(()->{if(exitBanner!=null)exitBanner.setVisibility(View.GONE);})
            .start();
    };
    private int labelExportFormat;
    private int exportWidth, exportHeight, imageFormat;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.TIRAMISU){
            android.window.OnBackInvokedCallback callback=this::handleBackPress;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,callback);
            backCallback=callback;
        }
        if(state!=null){
            creating=state.getBoolean("creating"); draft=state.getString("draft","");
            selected=state.getInt("selected"); rendered=state.getInt("rendered");
            generated=state.getString("generated",""); result=state.getString("result","");
            resultType=state.getString("type","");
            exportWidth=state.getInt("width"); exportHeight=state.getInt("height"); imageFormat=state.getInt("imageFormat"); labelExportFormat=state.getInt("labelFormat");
        }
        screen();
    }
    @Override protected void onDestroy(){
        clearExitBanner();
        worker.shutdown();
        if(previewBitmap!=null){previewBitmap.recycle(); previewBitmap=null; previewKey=null;}
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.TIRAMISU && backCallback!=null){
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                (android.window.OnBackInvokedCallback)backCallback);
            backCallback=null;
        }
        super.onDestroy();
    }
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed(){
        handleBackPress();
    }
    private void handleBackPress(){
        long now=SystemClock.elapsedRealtime();
        if(lastBackPressMs!=0 && now-lastBackPressMs<=EXIT_CONFIRM_MS){
            clearExitBanner();
            finish();
            return;
        }
        lastBackPressMs=now;
        showExitBanner();
    }
    private void showExitBanner(){
        if(exitBanner==null)return;
        exitHandler.removeCallbacks(fadeExitBanner);
        exitBanner.animate().cancel();
        exitBanner.setAlpha(1f);
        exitBanner.setVisibility(View.VISIBLE);
        exitBanner.announceForAccessibility(EXIT_MESSAGE);
        exitHandler.postDelayed(fadeExitBanner,EXIT_CONFIRM_MS);
    }
    private void clearExitBanner(){
        exitHandler.removeCallbacks(fadeExitBanner);
        lastBackPressMs=0;
        if(exitBanner!=null){
            exitBanner.animate().cancel();
            exitBanner.setAlpha(0f);
            exitBanner.setVisibility(View.GONE);
        }
    }
    private void capture(){
        if(input!=null){draft=input.getText().toString(); selected=spinner.getSelectedItemPosition();}
    }
    @Override protected void onSaveInstanceState(Bundle state){
        capture(); super.onSaveInstanceState(state); state.putInt("labelFormat",labelExportFormat);
        state.putInt("width",exportWidth); state.putInt("height",exportHeight); state.putInt("imageFormat",imageFormat);
        state.putBoolean("creating",creating); state.putString("draft",draft); state.putString("generated",generated);
        state.putInt("selected",selected); state.putInt("rendered",rendered); state.putString("result",result); state.putString("type",resultType);
    }
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private GradientDrawable shape(int color,int radius){
        GradientDrawable g=new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(radius)); return g;
    }
    private TextView label(String s,int size,int color,boolean bold){
        TextView t=new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(color);
        if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        return t;
    }
    private Button button(String s,boolean primary,View.OnClickListener click){
        Button b=new Button(this); b.setText(s); b.setTextSize(16); b.setTextColor(primary?paper:ink);
        b.setBackground(shape(primary?ink:secondaryButton,14)); b.setMinHeight(dp(50)); b.setOnClickListener(click); return b;
    }
    private void add(LinearLayout p,View v,int gap){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.topMargin=dp(gap); p.addView(v,lp);
    }
    private void tab(boolean create){
        capture(); creating=create; screen();
    }
    private void screen(){
        clearExitBanner();
        input=null;
        FrameLayout frame=new FrameLayout(this);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(paper);
        ScrollView scroll=new ScrollView(this);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        body=new LinearLayout(this); body.setOrientation(1); body.setPadding(dp(24),dp(24),dp(24),dp(32));
        body.setFocusableInTouchMode(true); scroll.addView(body);
        LinearLayout header=new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(label("코드포켓",30,ink,true),new LinearLayout.LayoutParams(0,-2,1));
        ImageButton settings=new ImageButton(this);
        settings.setImageResource(R.drawable.ic_settings);
        settings.setScaleType(ImageView.ScaleType.CENTER);
        settings.setColorFilter(ink);
        settings.setContentDescription("설정");
        settings.setTooltipText("설정");
        android.util.TypedValue ripple=new android.util.TypedValue();
        if(getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,ripple,true)){
            settings.setBackgroundResource(ripple.resourceId);
        }
        settings.setOnClickListener(v->new AlertDialog.Builder(this)
            .setTitle("설정")
            .setItems(new String[]{"화면 모드"},(dialog,which)->chooseTheme())
            .setNegativeButton("닫기",null).show());
        header.addView(settings,new LinearLayout.LayoutParams(dp(48),dp(48)));
        add(body,header,0);
        LinearLayout tabs=new LinearLayout(this); add(body,tabs,22);
        for(int i=0;i<2;i++){
            final boolean create=i==1;
            Button b=button(create?"코드 만들기":"코드 읽기",creating==create,v->tab(create));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1); if(create)lp.leftMargin=dp(8);
            b.setSelected(create==creating); tabs.addView(b,lp);
        }
        if(creating)generator(); else reader();
        LinearLayout printerRow=new LinearLayout(this);
        printerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView printerStatus=label(UsbPrintJob.connectionStatus(this),16,ink,false);
        printerStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        printerRow.addView(printerStatus,new LinearLayout.LayoutParams(0,-2,1));
        Button refresh=button("갱신",false,v->printerStatus.setText(UsbPrintJob.connectionStatus(this)));
        refresh.setContentDescription("PT-D600 연결 상태 갱신");
        printerRow.addView(refresh);
        printerRow.setPadding(dp(24), dp(6), dp(24), dp(6));
        root.addView(printerRow,new LinearLayout.LayoutParams(-1,-2));
        frame.addView(root,new FrameLayout.LayoutParams(-1,-1));
        exitBanner=label(EXIT_MESSAGE,15,paper,true);
        exitBanner.setBackground(shape(ink,24));
        exitBanner.setPadding(dp(20),dp(12),dp(20),dp(12));
        exitBanner.setElevation(dp(6));
        exitBanner.setGravity(Gravity.CENTER);
        exitBanner.setClickable(false);
        exitBanner.setFocusable(false);
        exitBanner.setAlpha(0f);
        exitBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams bannerParams=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        bannerParams.setMargins(dp(24),0,dp(24),dp(76));
        frame.addView(exitBanner,bannerParams);
        setContentView(frame);
    }
    private void reader(){
        add(body,label("카메라로 읽기",24,ink,true),32);
        add(body,label("QR 코드나 바코드 전체가 화면에 들어오도록 맞춰 주세요.",16,muted,false),8);
        Switch only=new Switch(this);
        only.setText("Data Matrix만 읽기");
        only.setChecked(getPreferences(MODE_PRIVATE).getBoolean("matrixOnly",false));
        only.setOnCheckedChangeListener((v,checked)->getPreferences(MODE_PRIVATE).edit().putBoolean("matrixOnly",checked).apply());
        add(body,only,12);
        Switch extended=new Switch(this); extended.setText("Code 39를 Full ASCII로 해석");
        extended.setChecked(getPreferences(MODE_PRIVATE).getBoolean("extended39",false));
        extended.setOnCheckedChangeListener((v,checked)->getPreferences(MODE_PRIVATE).edit().putBoolean("extended39",checked).apply());
        add(body,extended,4);
        add(body,button("스캔 시작",true,v->{
            if(checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)scan();
            else requestPermissions(new String[]{Manifest.permission.CAMERA},10);
        }),20);
        add(body,button("스캔 기록",false,v->startActivity(new Intent(this,HistoryActivity.class))),10);
        if(!result.isEmpty()){
            add(body,label("읽은 결과 · "+resultType,18,ink,true),30);
            TextView value=label(result.replace((char)29,'␝').replace((char)30,'␞').replace((char)4,'␄'),19,ink,false); value.setTextIsSelectable(true); add(body,value,12);
            QrLink link=QrLink.from(resultType,result);
            if(link!=null)add(body,button(link.label,true,v->link.open(this)),12);
            add(body,button("전면 라벨 출력 · PT-D600",true,v->printFrontLabel()),12);
            add(body,button("전면 바코드 제작",true,v->frontLabelDialog()),12);
            int match=-1;
            for(int i=0;i<TYPES.length;i++) if(TYPES[i].name().equals(resultType)) match=i;
            if(Extended39.SCAN_FORMAT.equals(resultType))match=FULL_39;
            final int target=Math.max(0,match);
            add(body,button(match<0?"읽은 값으로 QR 코드 만들기":"같은 형식으로 다시 만들기",true,v->{
                creating=true; draft=result; selected=target;
                generated=""; symbol=null;
                try { generate(); screen(); }
                catch(IllegalArgumentException | WriterException e){ screen(); input.setError(errorMessage(e)); }
            }),16);
            add(body,button("결과 복사",false,v->{
                ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("코드",result));
                toast("결과를 복사했습니다.");
            }),16);
        }
    }
    private Bitmap labelPreview(byte[] pdf)throws IOException {
        return renderLabel(pdf,false);
    }

    private void printFrontLabel(){
        final FrontLabel front;
        try { front=new FrontLabel(result); }
        catch(IllegalArgumentException e){ toast(e.getMessage()); return; }
        if(worker.isShutdown())return;
        worker.execute(()->{
            Bitmap image=null;
            try {
                image=renderLabel(front.pdf(true),true);
                int[] pixels=new int[D600Raster.WIDTH*D600Raster.HEIGHT];
                image.getPixels(pixels,0,D600Raster.WIDTH,0,0,D600Raster.WIDTH,D600Raster.HEIGHT);
                final byte[] raster=D600Raster.encode(pixels);
                runOnUiThread(()->{
                    if(isFinishing() || isDestroyed())return;
                    try{UsbPrintJob.start(MainActivity.this,raster);}
                    catch(IOException e){toast(e.getMessage());}
                });
            }catch(IllegalArgumentException | IOException e){
                final String msg=e.getMessage();
                runOnUiThread(()->toast(msg));
            }catch(Exception e){
                runOnUiThread(()->toast("인쇄할 전면 라벨을 만들 수 없습니다."));
            }finally{if(image!=null)image.recycle();}
        });
    }

    private Bitmap renderLabel(byte[] pdf,boolean print)throws IOException {
        File file=File.createTempFile("front-label-", ".pdf",getCacheDir());
        try {
            try(FileOutputStream out=new FileOutputStream(file)){out.write(pdf);}
            try(android.os.ParcelFileDescriptor fd=android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                android.graphics.pdf.PdfRenderer renderer=new android.graphics.pdf.PdfRenderer(fd);
                android.graphics.pdf.PdfRenderer.Page page=renderer.openPage(0)){
                int width=print?D600Raster.WIDTH:FrontLabel.WIDTH_MM*24;
                int height=print?D600Raster.HEIGHT:FrontLabel.HEIGHT_MM*24;
                Bitmap image=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
                image.eraseColor(Color.WHITE);
                Matrix scale=new Matrix();
                float factor=print?180f/72:24*25.4f/72;
                scale.setScale(factor,factor);
                if(print)scale.postTranslate(0,-21); // 24 mm spans 170 dots, with 128 printable in the middle.
                page.render(image,null,scale,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                return image;
            }
        }finally{file.delete();}
    }

    private void frontLabelDialog(){
        final FrontLabel front;
        try { front=new FrontLabel(result); }
        catch(IllegalArgumentException e){ toast(e.getMessage()); return; }
        if(worker.isShutdown())return;
        worker.execute(()->{
            Bitmap renderedPreview=null;
            try{
                renderedPreview=labelPreview(front.pdf());
                final Bitmap preview=renderedPreview;
                renderedPreview=null;
                runOnUiThread(()->{
                    if(isFinishing() || isDestroyed()){ preview.recycle(); return; }
                    LinearLayout panel=new LinearLayout(this); panel.setOrientation(1); panel.setPadding(dp(16),dp(10),dp(16),0);
                    ImageView view=new ImageView(this); view.setAdjustViewBounds(true); view.setImageBitmap(preview);
                    view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
                        @Override public void onViewAttachedToWindow(View v){}
                        @Override public void onViewDetachedFromWindow(View v){
                            view.setImageDrawable(null);
                            if(!preview.isRecycled())preview.recycle();
                        }
                    });
                    view.setContentDescription(front.serial+" "+front.direction+" "+front.color); add(panel,view,0);
                    add(panel,label("테이프 폭 24 mm · 길이 41 mm",16,ink,true),10);
                    add(panel,label("실물 크기로 인쇄하려면 PDF를 선택하고 배율을 100%로 설정하세요.",14,muted,false),4);
                    Spinner files=new Spinner(this);
                    String[] types={"PDF (실물 크기)","PNG","JPG"};
                    files.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,types));
                    files.setSelection(labelExportFormat); files.setContentDescription("저장 형식"); add(panel,files,8);
                    ScrollView scroll=new ScrollView(this); scroll.addView(panel);
                    new AlertDialog.Builder(this).setTitle("전면 바코드 미리보기").setView(scroll).setNegativeButton("닫기",null)
                        .setNeutralButton("USB 출력",(d,w)->printFrontLabel())
                        .setPositiveButton("저장",(d,w)->{
                            labelExportFormat=files.getSelectedItemPosition();
                            String[] mime={"application/pdf","image/png","image/jpeg"};
                            String[] extension={".pdf",".png",".jpg"};
                            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType(mime[labelExportFormat]).putExtra(Intent.EXTRA_TITLE,front.serial.replace('/','-')+"-41x24mm"+extension[labelExportFormat]),13);
                        }).show();
                });
            }catch(IllegalArgumentException e){
                final String msg=e.getMessage();
                runOnUiThread(()->toast(msg));
            }catch(Exception e){
                runOnUiThread(()->toast("라벨을 만들 수 없습니다. 스캔 원문을 확인해 주세요."));
            }finally{if(renderedPreview!=null)renderedPreview.recycle();}
        });
    }

    private void saveFrontLabel(Uri uri){
        final String raw=result;
        final int format=labelExportFormat;
        if(worker.isShutdown())return;
        worker.execute(()->{
            Bitmap image=null;
            try {
                byte[] pdf=new FrontLabel(raw).pdf();
                if(format!=0)image=labelPreview(pdf);
                try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                    if(out==null)throw new IOException();
                    if(format==0)out.write(pdf);
                    else if(!image.compress(format==1?Bitmap.CompressFormat.PNG:Bitmap.CompressFormat.JPEG,100,out))throw new IOException();
                }
                runOnUiThread(()->toast("전면 라벨을 저장했습니다."));
            }catch(Exception e){runOnUiThread(()->toast("전면 라벨을 저장하지 못했습니다."));}
            finally{if(image!=null)image.recycle();}
        });
    }

    private void scan(){startActivityForResult(new Intent(this,ScanActivity.class).putExtra("extended39",getPreferences(MODE_PRIVATE).getBoolean("extended39",false)).putExtra("matrixOnly",getPreferences(MODE_PRIVATE).getBoolean("matrixOnly",false)),11);}
    @Override public void onRequestPermissionsResult(int id,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(id,permissions,grants);
        if(id==10 && grants.length>0){
            if(grants[0]==PackageManager.PERMISSION_GRANTED)scan(); else toast("스캔하려면 설정에서 카메라 권한을 허용해 주세요.");
        }
    }
    private void generator(){
        add(body,label("코드 형식",17,ink,true),26);
        spinner=new Spinner(this); ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,FORMATS);
        spinner.setAdapter(a); spinner.setSelection(selected); spinner.setMinimumHeight(dp(48)); add(body,spinner,2);
        add(body,label("내용",17,ink,true),12); input=new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setHint("텍스트, 주소 또는 숫자 입력"); input.setText(draft); input.setMaxLines(5);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(8192)});
        add(body,input,4);
        add(body,button("코드 생성",true,v->{
            capture();
            try{
                generate();
                ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(input.getWindowToken(),0);
                screen();
            }catch(IllegalArgumentException | WriterException e){
                input.setError(errorMessage(e));
            }
        }),14);
        if(!generated.isEmpty()){
            if(symbol==null)try{symbol=makeSymbol(generated,rendered);}catch(Exception e){return;}
            add(body,label("생성 결과 · "+FORMATS[rendered],18,ink,true),26);
            String cap=caption();
            String key=rendered+"\0"+generated+"\0"+cap;
            if(previewBitmap==null || previewBitmap.isRecycled() || !key.equals(previewKey)){
                if(previewBitmap!=null && !previewBitmap.isRecycled())previewBitmap.recycle();
                previewBitmap=draw(symbol,Math.max(symbol.minWidth(),symbol.linear?1200:768),symbol.linear?320:768,cap);
                previewKey=key;
            }
            ImageView preview=new ImageView(this); preview.setImageBitmap(previewBitmap); preview.setAdjustViewBounds(true);
            preview.setMaxHeight(dp(symbol.linear?160:300)); preview.setContentDescription("생성된 "+FORMATS[rendered]); add(body,preview,12);
            if(is39(rendered)){
                CheckBox show=new CheckBox(this); show.setText("하단에 텍스트 표시");
                show.setChecked(getPreferences(MODE_PRIVATE).getBoolean("caption39",false));
                show.setOnCheckedChangeListener((v,on)->{
                    capture();getPreferences(MODE_PRIVATE).edit().putBoolean("caption39",on).apply();screen();
                });
                add(body,show,8);
            }
            add(body,button("PT-D600 출력 · 길이 설정",true,v->printGeneratedDialog()),12);
            add(body,button("이미지 저장",false,v->exportDialog()),12);
        }
    }

    private static boolean is39(int index){return index==4 || index==FULL_39;}

    private static Symbol makeSymbol(String content,int index)throws WriterException{
        if(index==FULL_39)return Symbol.create(Extended39.encode(content),BarcodeFormat.CODE_39);
        return Symbol.create(content,TYPES[index]);
    }

    private String caption(){
        if(!is39(rendered) || !getPreferences(MODE_PRIVATE).getBoolean("caption39",false))return "";
        StringBuilder visible=new StringBuilder();
        for(char c:generated.toCharArray()){
            if(c<32)visible.append((char)(0x2400+c));
            else visible.append(c==127?'␡':c);
        }
        return visible.toString();
    }

    private static int captionBand(int height){return Math.max(10,Math.min(height/4,64));}

    private static void drawCaption(Bitmap image,String caption,int band){
        int w=image.getWidth(),h=image.getHeight();
        Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setColor(Color.BLACK); ink.setTextAlign(Paint.Align.CENTER); ink.setTypeface(Typeface.MONOSPACE);
        ink.setTextSize(band*0.78f);
        float measured=ink.measureText(caption);
        if(measured>w*0.92f)ink.setTextSize(ink.getTextSize()*w*0.92f/measured);
        new Canvas(image).drawText(caption,w/2f,h-band/2f-(ink.ascent()+ink.descent())/2,ink);
    }

    private void printGeneratedDialog(){
        LinearLayout panel=new LinearLayout(this); panel.setOrientation(1); panel.setPadding(dp(24),0,dp(24),0);
        int minimum=D600Raster.minLength(symbol);
        EditText length=dimension(panel,"라벨 길이 (mm)",Math.max(minimum,getPreferences(MODE_PRIVATE).getInt("printLength",41)));
        add(panel,label("24 mm 테이프 · "+minimum+"~999 mm",14,muted,false),4);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(FORMATS[rendered]+" 출력").setView(panel)
            .setNegativeButton("취소",null).setPositiveButton("출력",null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int mm;
            try{mm=Integer.parseInt(length.getText().toString());}
            catch(NumberFormatException e){length.setError("길이를 정수 mm로 입력해 주세요.");return;}
            try{
                String text=caption();
                int height=D600Raster.HEIGHT, band=text.isEmpty()?0:captionBand(height);
                int[] pixels=D600Raster.generatedPixels(symbol,mm,height-band);
                int width=pixels.length/height;
                if(band>0){
                    Bitmap page=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
                    page.setPixels(pixels,0,width,0,0,width,height);drawCaption(page,text,band);
                    page.getPixels(pixels,0,width,0,0,width,height);page.recycle();
                }
                UsbPrintJob.start(this,D600Raster.encode(pixels,width));
                getPreferences(MODE_PRIVATE).edit().putInt("printLength",mm).apply();
                dialog.dismiss();
            }catch(Symbol.InputError e){length.setError(e.getMessage());}
            catch(IOException e){toast(e.getMessage());}
        });
    }

    private String errorMessage(Exception e){
        if(e instanceof Symbol.InputError)return e.getMessage();
        if(selected==2)return "숫자 12자리 또는 검사 숫자가 맞는 13자리를 입력해 주세요.";
        return "이 형식으로 만들 수 없습니다. 문자 종류와 길이를 확인해 주세요.";
    }

    private void generate() throws WriterException {
        Symbol next=makeSymbol(draft,selected);
        if(next.minWidth()>4096)throw new Symbol.InputError("내용이 너무 깁니다. 길이를 줄여 주세요.");
        symbol=next; generated=draft; rendered=selected;
        exportWidth=Math.max(next.minWidth(),next.linear?1200:768);
        exportHeight=next.linear?360:768;
    }

    private static Bitmap draw(Symbol code,int width,int height,String caption){
        Symbol.Layout layout=code.fit(width,height);
        int band=caption.isEmpty()?0:captionBand(height);
        Bitmap image=Bitmap.createBitmap(width,height,Bitmap.Config.RGB_565);
        Canvas canvas=new Canvas(image); canvas.drawColor(Color.WHITE);
        Paint ink=new Paint(); ink.setColor(Color.BLACK); ink.setAntiAlias(false);
        for(int y=0;y<code.modules.getHeight();y++){
            int x=0;
            while(x<code.modules.getWidth()){
                if(!code.modules.get(x,y)){x++;continue;}
                int start=x++;
                while(x<code.modules.getWidth() && code.modules.get(x,y))x++;
                int top=layout.top+y*layout.sy;
                canvas.drawRect(layout.left+start*layout.sx,top,layout.left+x*layout.sx,top+layout.sy-band,ink);
            }
        }
        if(band>0)drawCaption(image,caption,band);
        return image;
    }

    private EditText dimension(LinearLayout panel,String name,int value){
        add(panel,label(name,16,ink,true),12);
        EditText field=new EditText(this); field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setSingleLine(); field.setText(Integer.toString(value)); field.setSelectAllOnFocus(true);
        field.setContentDescription(name); add(panel,field,0);
        return field;
    }

    private void exportDialog(){
        LinearLayout panel=new LinearLayout(this); panel.setOrientation(1); panel.setPadding(dp(24),dp(8),dp(24),0);
        Spinner format=new Spinner(this);
        format.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"PNG","JPG"}));
        format.setSelection(imageFormat); format.setContentDescription("파일 형식"); add(panel,format,4);
        EditText width=dimension(panel,"가로 (px)",exportWidth);
        EditText height=dimension(panel,"세로 (px)",exportHeight);
        ScrollView scroll=new ScrollView(this); scroll.addView(panel);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("이미지 저장").setView(scroll)
            .setNegativeButton("취소",null).setPositiveButton("저장 위치 선택",null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int w,h;
            try{w=Integer.parseInt(width.getText().toString()); h=Integer.parseInt(height.getText().toString());}
            catch(NumberFormatException e){toast("가로와 세로를 픽셀 단위 숫자로 입력해 주세요.");return;}
            try{symbol.fit(w,h);}catch(IllegalArgumentException e){toast(e.getMessage());return;}
            exportWidth=w; exportHeight=h; imageFormat=format.getSelectedItemPosition();
            boolean jpg=imageFormat==1;
            dialog.dismiss();
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(jpg?"image/jpeg":"image/png").putExtra(Intent.EXTRA_TITLE,jpg?"codepocket.jpg":"codepocket.png"),12);
        });
    }
    @Override protected void onActivityResult(int req,int status,Intent data){
        super.onActivityResult(req,status,data); if(status!=RESULT_OK||data==null)return;
        if(req==11){
            result=data.getStringExtra("value"); resultType=data.getStringExtra("format");
            try(ScanHistory history=new ScanHistory(this)){
                history.record(data.getLongExtra("time",System.currentTimeMillis()),resultType,result,data.getByteArrayExtra("image"));
            }catch(android.database.SQLException e){toast("스캔 기록을 저장하지 못했습니다. 휴대폰 저장 공간을 확인해 주세요.");}
            screen();
        }
        if(req==13 && data.getData()!=null)saveFrontLabel(data.getData());
        if(req==12&&data.getData()!=null){
            final Uri uri=data.getData();
            final String content=generated;
            final int index=rendered;
            final String caption=caption();
            final int w=exportWidth,h=exportHeight;
            final boolean jpg=imageFormat==1;
            new Thread(()->{
                Bitmap image=null;
                try{
                    image=draw(makeSymbol(content,index),w,h,caption);
                    try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                        if(out==null||!image.compress(jpg?Bitmap.CompressFormat.JPEG:Bitmap.CompressFormat.PNG,100,out))
                            throw new IOException();
                    }
                    runOnUiThread(()->toast((jpg?"JPG":"PNG")+"를 저장했습니다. ("+w+" × "+h+" px)"));
                }catch(Exception | OutOfMemoryError e){runOnUiThread(()->toast("저장하지 못했습니다. 크기나 저장 위치를 확인해 주세요."));}
                finally{if(image!=null)image.recycle();}
            },"code-image-export").start();
        }
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
}
