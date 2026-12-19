package kr.codepocket.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import java.util.concurrent.*;

@SuppressWarnings("deprecation")
public class ScanActivity extends ThemedActivity implements TextureView.SurfaceTextureListener {
    private final ExecutorService decoder=Executors.newSingleThreadExecutor();
    private final ScanDecoder scanner=new ScanDecoder();
    private boolean matrixOnly;
    private TextureView preview;
    private Camera camera;
    private boolean resumed;
    private Camera.Size size;
    private int angle;
    private byte[] frameBuffer;


    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        matrixOnly=getIntent().getBooleanExtra("matrixOnly",false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root=new LinearLayout(this); root.setOrientation(1); root.setBackgroundColor(paper);
        TextView title=new TextView(this); title.setText(matrixOnly?"Data Matrix 전용 스캔":"Data Matrix 우선 스캔"); title.setTextColor(ink); title.setTextSize(22);
        int pad=(int)(20*getResources().getDisplayMetrics().density);
        title.setPadding(pad,pad,pad,pad); root.addView(title);
        preview=new TextureView(this); preview.setSurfaceTextureListener(this);
        root.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
        TextView hint=new TextView(this); hint.setText("코드 전체를 화면 중앙에 맞춰 주세요."); hint.setTextColor(ink);hint.setTextSize(16);
        hint.setPadding(pad,pad,pad,pad);root.addView(hint);
        Button close=new Button(this); close.setText("닫기");close.setOnClickListener(v->finish());root.addView(close);setContentView(root);
    }
    @Override protected void onResume(){super.onResume(); resumed=true; open();}
    @Override protected void onPause(){resumed=false; releaseCamera(); super.onPause();}
    @Override protected void onDestroy(){decoder.shutdownNow();super.onDestroy();}
    public void onSurfaceTextureAvailable(SurfaceTexture surface,int width,int height){open();}
    public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h){fit();}
    public boolean onSurfaceTextureDestroyed(SurfaceTexture s){releaseCamera();return true;}
    public void onSurfaceTextureUpdated(SurfaceTexture s){}
    private void open(){
        if(!resumed||camera!=null||!preview.isAvailable()||isFinishing())return;
        try{
            Camera.CameraInfo info=new Camera.CameraInfo();
            int chosen=0;
            for(int i=0;i<Camera.getNumberOfCameras();i++){
                Camera.getCameraInfo(i,info); if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK){chosen=i;break;}
            }
            Camera.getCameraInfo(chosen,info);camera=Camera.open(chosen);
            int degrees=getWindowManager().getDefaultDisplay().getRotation()*90;
            angle=info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT?(360-(info.orientation+degrees)%360)%360:(info.orientation-degrees+360)%360;
            camera.setDisplayOrientation(angle);
            Camera.Parameters p=camera.getParameters();
            size=p.getPreviewSize();
            for(Camera.Size s:p.getSupportedPreviewSizes()){
                if(Math.abs(s.width*s.height-1280*720)<Math.abs(size.width*size.height-1280*720))size=s;
            }
            p.setPreviewSize(size.width,size.height); p.setPreviewFormat(ImageFormat.NV21);
            if(p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(p);camera.setPreviewTexture(preview.getSurfaceTexture());fit();
            int bytes=size.width*size.height*ImageFormat.getBitsPerPixel(ImageFormat.NV21)/8;
            if(frameBuffer==null || frameBuffer.length!=bytes)frameBuffer=new byte[bytes];
            final Camera current=camera;
            current.setPreviewCallbackWithBuffer((data,source)->{
                if(source!=camera||data==null||decoder.isShutdown())return;
                final int w=size.width,h=size.height, displayAngle=angle;
                decoder.execute(()->{
                    final Result result=scanner.decode(data,w,h,matrixOnly);
                    boolean turned=scanner.turned;
                    final byte[] picture=result==null?null:thumbnail(turned?scanner.rotated:data,turned?h:w,turned?w:h,
                        (displayAngle+(turned?270:0))%360,result.getResultPoints());
                    runOnUiThread(()->{
                        if(current!=camera||isFinishing())return;
                        if(result==null){current.addCallbackBuffer(data);return;}
                        String value=result.getText(),format=result.getBarcodeFormat().toString();
                        if(result.getBarcodeFormat()==BarcodeFormat.CODE_39 && getIntent().getBooleanExtra("extended39",false)){
                            String decoded=Extended39.decode(value);
                            if(decoded!=null){value=decoded;format=Extended39.SCAN_FORMAT;}
                        }
                        setResult(RESULT_OK,new Intent().putExtra("value",value)
                            .putExtra("image",picture).putExtra("time",System.currentTimeMillis())
                            .putExtra("format",format));finish();
                    });
                });
            });
            camera.startPreview();
            camera.addCallbackBuffer(frameBuffer);
        }catch(Exception e){
            releaseCamera();Toast.makeText(this,"카메라를 열 수 없습니다. 카메라 사용 상태를 확인해 주세요.",Toast.LENGTH_LONG).show();finish();
        }
    }
    private void fit(){
        if(size==null||preview.getWidth()==0||preview.getHeight()==0)return;
        float ratio=angle%180==0?(float)size.width/size.height:(float)size.height/size.width;
        float scale=ratio*preview.getHeight()/preview.getWidth();
        Matrix matrix=new Matrix();matrix.setScale(Math.max(1,scale),Math.max(1,1/scale),preview.getWidth()/2f,preview.getHeight()/2f);
        preview.setTransform(matrix);
    }
    private void releaseCamera(){
        if(camera!=null){camera.setPreviewCallbackWithBuffer(null);camera.release();camera=null;}
    }
    // Use the luminance frame that actually decoded, including formats without a writer.
    private byte[] thumbnail(byte[] frame,int width,int height,int rotation,ResultPoint[] points){
        float left=width,top=height,right=0,bottom=0;
        if(points!=null)for(ResultPoint point:points){
            if(point==null)continue;
            left=Math.min(left,point.getX()); right=Math.max(right,point.getX());
            top=Math.min(top,point.getY()); bottom=Math.max(bottom,point.getY());
        }
        float span=Math.max(right-left,bottom-top);
        int x=0,y=0,endX=width,endY=height;
        if(span>4){
            float pad=Math.max(20,span*0.32f);
            x=Math.max(0,(int)(left-pad)); y=Math.max(0,(int)(top-pad));
            endX=Math.min(width,(int)Math.ceil(right+pad)); endY=Math.min(height,(int)Math.ceil(bottom+pad));
        }
        int stride=Math.max(1,(Math.max(endX-x,endY-y)+511)/512);
        int w=(endX-x+stride-1)/stride,h=(endY-y+stride-1)/stride;
        int[] pixels=new int[w*h];
        for(int row=0;row<h;row++)for(int col=0;col<w;col++){
            int gray=frame[(y+row*stride)*width+x+col*stride]&255;
            pixels[row*w+col]=0xff000000|(gray*0x010101);
        }
        Bitmap bitmap=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888);
        Matrix matrix=new Matrix(); matrix.setRotate(rotation);
        Bitmap upright=Bitmap.createBitmap(bitmap,0,0,w,h,matrix,false);
        java.io.ByteArrayOutputStream stream=new java.io.ByteArrayOutputStream();
        upright.compress(Bitmap.CompressFormat.JPEG,86,stream);
        if(upright!=bitmap)upright.recycle();
        bitmap.recycle();
        return stream.toByteArray();
    }
}
