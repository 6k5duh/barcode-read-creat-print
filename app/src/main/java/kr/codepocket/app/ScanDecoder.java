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
    private boolean candidateTurned;
    private int frameCounter;
    byte[] rotated;
    boolean turned;

    ScanDecoder() {
        EnumSet<BarcodeFormat> formats=EnumSet.of(
            BarcodeFormat.QR_CODE,
            BarcodeFormat.CODE_128,
            BarcodeFormat.CODE_39,
            BarcodeFormat.CODE_93,
            BarcodeFormat.EAN_13,
            BarcodeFormat.EAN_8,
            BarcodeFormat.UPC_A,
            BarcodeFormat.UPC_E,
            BarcodeFormat.ITF,
            BarcodeFormat.CODABAR,
            BarcodeFormat.PDF_417,
            BarcodeFormat.AZTEC
        );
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

    private void rotateClockwise(byte[] data,int w,int h) {
        if(rotated==null || rotated.length!=w*h)rotated=new byte[w*h];
        for(int by=0;by<h;by+=32){
            int yEnd=Math.min(by+32,h);
            for(int bx=0;bx<w;bx+=32){
                int xEnd=Math.min(bx+32,w);
                for(int y=by;y<yEnd;y++){
                    int srcRow=y*w;
                    int dstCol=h-1-y;
                    for(int x=bx;x<xEnd;x++){
                        rotated[x*h+dstCol]=data[srcRow+x];
                    }
                }
            }
        }
    }

    Result decode(byte[] data,int w,int h,boolean matrixOnly) {
        int frame=frameCounter++;
        turned=false;
        BinaryBitmap full=image(data,w,h,0,0,w,h);
        Result result=matrix(full,0,0);
        // Interleave horizontal (0,1) and vertical (2,3) crops across frames to cut per-frame CPU work in half.
        int startCrop=(frame & 1)*2;
        for(int offset=0;result==null && offset<2;offset++){
            int i=startCrop+offset;
            int cw=i<2 ? 3*w/5 : w, ch=i<2 ? h : 3*h/5;
            int x=i==1 ? w-cw : 0, y=i==3 ? h-ch : 0;
            result=matrix(image(data,w,h,x,y,cw,ch),x,y);
        }
        if(result!=null || matrixOnly){candidate=null;consecutive=0;candidateTurned=false;return result;}
        if(candidate!=null && candidateTurned){
            rotateClockwise(data,w,h);
            result=other(image(rotated,h,w,0,0,h,w));
            if(result!=null){turned=true;}
            else{result=other(full);}
        }else{
            result=other(full);
            if(result==null && (frame & 1)==1){
                rotateClockwise(data,w,h);
                result=other(image(rotated,h,w,0,0,h,w));
                turned=result!=null;
            }
        }
        if(result==null){candidate=null;consecutive=0;candidateTurned=false;return null;}
        boolean same=candidate!=null && result.getBarcodeFormat()==candidate.getBarcodeFormat()
            && result.getText().equals(candidate.getText());
        consecutive=same?consecutive+1:1;
        candidate=result;
        candidateTurned=turned;
        return consecutive>=3?result:null;
    }
}
