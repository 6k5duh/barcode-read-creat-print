package kr.codepocket.app;

import java.io.ByteArrayOutputStream;

/** PT-D600 raw raster, one 180 dpi label on the 128-dot head. */
final class D600Raster {
    static final int WIDTH = 291, HEIGHT = 128;

    static byte[] encode(int[] pixels) {
        if (pixels.length != WIDTH * HEIGHT) throw new IllegalArgumentException("인쇄 이미지 크기를 확인해 주세요.");
        ByteArrayOutputStream job = new ByteArrayOutputStream();
        byte[] setup = {
            27,64,                   // Initialize
            27,105,97,1,             // Raster mode
            27,105,33,0,             // Enable status notifications
            27,105,122,(byte)0x84,0,24,0,(byte)WIDTH,(byte)(WIDTH >> 8),0,0,0,0,
            27,105,77,64,            // Automatic cut
            27,105,100,0,0,          // Margins already included in the layout
            77,0                     // Uncompressed raster
        };
        job.write(setup,0,setup.length);
        for (int x=0;x<WIDTH;x++) {
            job.write(0x47); job.write(16); job.write(0);
            for (int row=0;row<HEIGHT;row+=8) {
                int bits=0;
                for (int bit=0;bit<8;bit++) {
                    int gray = pixels[(row+bit)*WIDTH+x] & 255;
                    if (gray<128) bits |= 0x80 >> bit;
                }
                job.write(bits);
            }
        }
        job.write(0x1a);             // Print and feed the last page
        return job.toByteArray();
    }
}
