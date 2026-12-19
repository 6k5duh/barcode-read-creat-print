package kr.codepocket.app;

import java.io.ByteArrayOutputStream;

/** PT-D600 raw raster, one 180 dpi label on the 128-dot head. */
final class D600Raster {
    static final int WIDTH = 291, HEIGHT = 128;

    static int minLength(Symbol code){
        return Math.max(30,(int)Math.ceil(code.minWidth()*25.4/180));
    }

    static int[] generatedPixels(Symbol code,int lengthMm,int barHeight){
        int minimum=minLength(code);
        if(lengthMm<minimum || lengthMm>999)
            throw new Symbol.InputError("출력 길이를 "+minimum+"~999 mm로 입력해 주세요.");
        int width=(int)Math.round(lengthMm*180/25.4);
        int[] pixels=new int[width*HEIGHT];
        java.util.Arrays.fill(pixels,0xffffffff);
        if(code.linear){
            // Round module boundaries to printer dots while preserving the two quiet zones.
            double scale=(double)width/code.minWidth();
            int left=(int)Math.round((width-code.modules.getWidth()*scale)/2);
            for(int x=0;x<code.modules.getWidth();x++){
                if(!code.modules.get(x,0))continue;
                int start=left+(int)Math.round(x*scale);
                int end=left+(int)Math.round((x+1)*scale);
                for(int y=4;y<barHeight-4;y++)java.util.Arrays.fill(pixels,y*width+start,y*width+end,0xff000000);
            }
        }else{
            int scale=Math.min(width/code.minWidth(),HEIGHT/code.minHeight());
            if(scale<1)throw new Symbol.InputError("이 코드는 24 mm 테이프의 인쇄 높이를 초과합니다. 내용을 줄여 주세요.");
            int left=(width-code.modules.getWidth()*scale)/2, top=(HEIGHT-code.modules.getHeight()*scale)/2;
            for(int y=0;y<code.modules.getHeight();y++)for(int x=0;x<code.modules.getWidth();x++){
                if(!code.modules.get(x,y))continue;
                int start=(top+y*scale)*width+left+x*scale;
                for(int dy=0;dy<scale;dy++,start+=width)java.util.Arrays.fill(pixels,start,start+scale,0xff000000);
            }
        }
        return pixels;
    }

    static byte[] encode(int[] pixels) {
        return encode(pixels, WIDTH);
    }

    static byte[] encode(int[] pixels,int width) {
        if (width<=0 || width>65535 || pixels.length != width * HEIGHT) throw new IllegalArgumentException("인쇄 이미지 크기를 확인해 주세요.");
        byte[] setup = {
            27,64,                   // Initialize
            27,105,97,1,             // Raster mode
            27,105,33,0,             // Enable status notifications
            27,105,122,(byte)0x84,0,24,0,(byte)width,(byte)(width >> 8),0,0,0,0,
            27,105,77,64,            // Automatic cut
            27,105,100,0,0,          // Margins already included in the layout
            77,0                     // Uncompressed raster
        };
        ByteArrayOutputStream job = new ByteArrayOutputStream(setup.length + width * 19 + 1);
        job.write(setup,0,setup.length);
        for (int x=0;x<width;x++) {
            job.write(0x47); job.write(16); job.write(0);
            for (int row=0;row<HEIGHT;row+=8) {
                int bits=0;
                for (int bit=0;bit<8;bit++) {
                    int gray = pixels[(row+bit)*width+x] & 255;
                    if (gray<128) bits |= 0x80 >> bit;
                }
                job.write(bits);
            }
        }
        job.write(0x1a);             // Print and feed the last page
        return job.toByteArray();
    }
}
