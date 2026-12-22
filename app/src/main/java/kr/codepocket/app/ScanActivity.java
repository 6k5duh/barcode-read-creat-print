package kr.codepocket.app;

import android.content.Intent;
import android.graphics.*;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("deprecation")
public class ScanActivity extends ThemedActivity implements TextureView.SurfaceTextureListener {
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final ScanDecoder scanner = new ScanDecoder();
    private final AtomicBoolean decoding = new AtomicBoolean();
    private boolean matrixOnly;
    private boolean extended39;
    private TextureView preview;
    private Camera camera;
    private boolean resumed;
    private volatile int sessionId;
    private Camera.Size size;
    private int angle;
    private byte[] frameBuffer;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        matrixOnly = getIntent().getBooleanExtra("matrixOnly", false);
        extended39 = getIntent().getBooleanExtra("extended39", false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this); root.setOrientation(1); root.setBackgroundColor(paper);
        TextView title = new TextView(this); title.setText(matrixOnly ? "Data Matrix 전용 스캔" : "Data Matrix 우선 스캔"); title.setTextColor(ink); title.setTextSize(22);
        int pad = (int)(20 * getResources().getDisplayMetrics().density);
        title.setPadding(pad, pad, pad, pad); root.addView(title);
        preview = new TextureView(this); preview.setSurfaceTextureListener(this);
        root.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView hint = new TextView(this); hint.setText("코드 전체를 화면 중앙에 맞춰 주세요."); hint.setTextColor(ink); hint.setTextSize(16);
        hint.setPadding(pad, pad, pad, pad); root.addView(hint);
        Button close = new Button(this); close.setText("닫기"); close.setOnClickListener(v -> finish()); root.addView(close); setContentView(root);
    }
    @Override protected void onResume(){ super.onResume(); resumed = true; open(); }
    @Override protected void onPause(){ resumed = false; releaseCamera(); super.onPause(); }
    @Override protected void onDestroy(){ sessionId++; decoder.shutdownNow(); super.onDestroy(); }
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height){ open(); }
    public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h){ fit(); }
    public boolean onSurfaceTextureDestroyed(SurfaceTexture s){ releaseCamera(); return true; }
    public void onSurfaceTextureUpdated(SurfaceTexture s){}

    private void open(){
        if (!resumed || camera != null || !preview.isAvailable() || isFinishing()) return;
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            int chosen = 0;
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { chosen = i; break; }
            }
            Camera.getCameraInfo(chosen, info);
            camera = Camera.open(chosen);
            int degrees = getWindowManager().getDefaultDisplay().getRotation() * 90;
            angle = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                ? (360 - (info.orientation + degrees) % 360) % 360
                : (info.orientation - degrees + 360) % 360;
            camera.setDisplayOrientation(angle);
            Camera.Parameters p = camera.getParameters();
            size = p.getPreviewSize();
            List<Camera.Size> sizes = p.getSupportedPreviewSizes();
            if (sizes != null) {
                for (Camera.Size s : sizes) {
                    if (Math.abs(s.width * s.height - 1280 * 720) < Math.abs(size.width * size.height - 1280 * 720)) size = s;
                }
            }
            p.setPreviewSize(size.width, size.height);
            p.setPreviewFormat(ImageFormat.NV21);
            List<String> focusModes = p.getSupportedFocusModes();
            if (focusModes != null) {
                if (focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                    p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                } else if (focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO)) {
                    p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO);
                }
            }
            camera.setParameters(p);
            camera.setPreviewTexture(preview.getSurfaceTexture());
            fit();
            int bytes = size.width * size.height * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8;
            // Allocate a fresh buffer if an in-flight decode task is still reading the previous one.
            if (frameBuffer == null || frameBuffer.length != bytes || decoding.get()) {
                frameBuffer = new byte[bytes];
            }
            final Camera current = camera;
            final int activeSession = ++sessionId;
            try {
                decoder.execute(scanner::reset);
            } catch (RejectedExecutionException ignored) {}
            current.setPreviewCallbackWithBuffer((data, source) -> {
                if (source != camera || data == null || decoder.isShutdown()) return;
                final int w = size.width, h = size.height, displayAngle = angle;
                if (!decoding.compareAndSet(false, true)) {
                    current.addCallbackBuffer(data);
                    return;
                }
                try {
                    decoder.execute(() -> {
                        try {
                            if (sessionId != activeSession) return;
                            final Result result = scanner.decode(data, w, h, matrixOnly);
                            if (result == null) {
                                decoding.set(false);
                                runOnUiThread(() -> {
                                    if (current == camera && !isFinishing()) current.addCallbackBuffer(data);
                                });
                                return;
                            }
                            boolean turned = scanner.turned;
                            byte[] picture = thumbnail(turned ? scanner.rotated : data, turned ? h : w, turned ? w : h,
                                (displayAngle + (turned ? 270 : 0)) % 360, result.getResultPoints());
                            String value = result.getText();
                            String format = result.getBarcodeFormat().toString();
                            if (result.getBarcodeFormat() == BarcodeFormat.CODE_39 && extended39) {
                                String decoded = Extended39.decode(value);
                                if (decoded != null) { value = decoded; format = Extended39.SCAN_FORMAT; }
                            }
                            if (sessionId != activeSession) return;
                            boolean saved = true;
                            try (ScanHistory history = new ScanHistory(getApplicationContext())) {
                                history.record(System.currentTimeMillis(), format, value, picture);
                            } catch (android.database.SQLException e) {
                                saved = false;
                            }
                            final String finalValue = value, finalFormat = format;
                            final boolean historySaved = saved;
                            runOnUiThread(() -> {
                                if (current != camera || isFinishing()) return;
                                setResult(RESULT_OK, new Intent()
                                    .putExtra("value", finalValue)
                                    .putExtra("format", finalFormat)
                                    .putExtra("historySaved", historySaved));
                                finish();
                            });
                        } finally {
                            decoding.set(false);
                        }
                    });
                } catch (RejectedExecutionException e) {
                    decoding.set(false);
                }
            });
            camera.startPreview();
            camera.addCallbackBuffer(frameBuffer);
        } catch (Exception e) {
            releaseCamera();
            Toast.makeText(getApplicationContext(), "카메라를 열 수 없습니다. 카메라 사용 상태를 확인해 주세요.", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void fit(){
        if (size == null || preview.getWidth() == 0 || preview.getHeight() == 0) return;
        float ratio = angle % 180 == 0 ? (float) size.width / size.height : (float) size.height / size.width;
        float scale = ratio * preview.getHeight() / preview.getWidth();
        Matrix matrix = new Matrix();
        matrix.setScale(Math.max(1, scale), Math.max(1, 1 / scale), preview.getWidth() / 2f, preview.getHeight() / 2f);
        preview.setTransform(matrix);
    }

    private void releaseCamera(){
        sessionId++;
        if (camera != null) { camera.setPreviewCallbackWithBuffer(null); camera.release(); camera = null; }
    }

    // Use the luminance frame that actually decoded, including formats without a writer.
    private byte[] thumbnail(byte[] frame, int width, int height, int rotation, ResultPoint[] points){
        float left = width, top = height, right = 0, bottom = 0;
        if (points != null) for (ResultPoint point : points) {
            if (point == null) continue;
            left = Math.min(left, point.getX()); right = Math.max(right, point.getX());
            top = Math.min(top, point.getY()); bottom = Math.max(bottom, point.getY());
        }
        float span = Math.max(right - left, bottom - top);
        int x = 0, y = 0, endX = width, endY = height;
        if (span > 4) {
            float pad = Math.max(20, span * 0.32f);
            x = Math.max(0, (int) (left - pad)); y = Math.max(0, (int) (top - pad));
            endX = Math.min(width, (int) Math.ceil(right + pad)); endY = Math.min(height, (int) Math.ceil(bottom + pad));
        }
        int stride = Math.max(1, (Math.max(endX - x, endY - y) + 511) / 512);
        int w = (endX - x + stride - 1) / stride, h = (endY - y + stride - 1) / stride;
        int rot = ((rotation % 360) + 360) % 360;
        boolean swap = rot == 90 || rot == 270;
        int outW = swap ? h : w, outH = swap ? w : h;
        int[] pixels = new int[outW * outH];
        for (int row = 0; row < h; row++) {
            int srcRowOffset = (y + row * stride) * width + x;
            for (int col = 0; col < w; col++) {
                int gray = frame[srcRowOffset + col * stride] & 255;
                int argb = 0xff000000 | (gray * 0x010101);
                int dstX, dstY;
                if (rot == 90) { dstX = h - 1 - row; dstY = col; }
                else if (rot == 180) { dstX = w - 1 - col; dstY = h - 1 - row; }
                else if (rot == 270) { dstX = row; dstY = w - 1 - col; }
                else { dstX = col; dstY = row; }
                pixels[dstY * outW + dstX] = argb;
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.RGB_565);
        java.io.ByteArrayOutputStream stream = new java.io.ByteArrayOutputStream(16384);
        bitmap.compress(Bitmap.CompressFormat.JPEG, 86, stream);
        bitmap.recycle();
        return stream.toByteArray();
    }
}
