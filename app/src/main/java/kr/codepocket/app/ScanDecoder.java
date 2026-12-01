package kr.codepocket.app;

import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.datamatrix.DataMatrixReader;
import java.util.*;

/** Confined to the camera decode worker. Each call counts as one distinct frame. */
final class ScanDecoder {
    private final DataMatrixReader matrixReader = new DataMatrixReader();
    private final MultiFormatReader fallback = new MultiFormatReader();
    private Result candidate;
    private int consecutive;
    byte[] rotated;
    boolean turned;

    ScanDecoder() {
        EnumSet<BarcodeFormat> formats=EnumSet.allOf(BarcodeFormat.class);
        formats.remove(BarcodeFormat.DATA_MATRIX);
        Map<DecodeHintType,Object> hints=new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS,formats);
        hints.put(DecodeHintType.TRY_HARDER,true);
        fallback.setHints(hints);
    }

    private static BinaryBitmap image(byte[] frame,int width,int height,int x,int y,int w,int h) {
        return new BinaryBitmap(new HybridBinarizer(new PlanarYUVLuminanceSource(frame,width,height,x,y,w,h,false)));
    }

    private Result matrix(BinaryBitmap image,int x,int y) {
        try {
            Result result=matrixReader.decode(image);
            ResultPoint[] points=result.getResultPoints();
            if(points!=null && (x!=0 || y!=0))for(int i=0;i<points.length;i++){
                if(points[i]!=null)points[i]=new ResultPoint(points[i].getX()+x,points[i].getY()+y);
            }
            return result;
        }catch(ReaderException e){return null;}
        finally{matrixReader.reset();}
    }

    private Result other(BinaryBitmap image) {
        try{return fallback.decodeWithState(image);}
        catch(NotFoundException e){return null;}
        finally{fallback.reset();}
    }

    Result decode(byte[] data,int w,int h,boolean matrixOnly) {
        turned=false;
        BinaryBitmap full=image(data,w,h,0,0,w,h);
        Result result=matrix(full,0,0);
        // On mixed labels the frame centre may land on the neighbouring linear code.
        for(int i=0;result==null && i<4;i++){
            int cw=i<2 ? 3*w/5 : w, ch=i<2 ? h : 3*h/5;
            int x=i==1 ? w-cw : 0, y=i==3 ? h-ch : 0;
            result=matrix(image(data,w,h,x,y,cw,ch),x,y);
        }
        if(result!=null || matrixOnly){candidate=null;consecutive=0;return result;}
        result=other(full);
        if(result==null){
            if(rotated==null || rotated.length!=w*h)rotated=new byte[w*h];
            for(int y=0;y<h;y++)for(int x=0;x<w;x++)rotated[x*h+h-1-y]=data[y*w+x];
            result=other(image(rotated,h,w,0,0,h,w)); turned=result!=null;
        }
        if(result==null){candidate=null;consecutive=0;return null;}
        boolean same=candidate!=null && result.getBarcodeFormat()==candidate.getBarcodeFormat()
            && result.getText().equals(candidate.getText());
        consecutive=same?consecutive+1:1;
        candidate=result;
        return consecutive>=3?result:null;
    }
}
