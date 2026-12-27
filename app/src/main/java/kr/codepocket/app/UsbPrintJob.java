package kr.codepocket.app;

import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.os.*;
import android.widget.Toast;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

final class UsbPrintJob {
    enum Printer {
        PT_D600("Brother PT-D600", "PT-D600"),
        ZT411("Zebra ZT411", "ZT411");

        final String displayName;
        final String shortName;

        Printer(String displayName, String shortName) {
            this.displayName = displayName;
            this.shortName = shortName;
        }
    }

    @FunctionalInterface
    interface JobBuilder {
        byte[] build(int dpi) throws Exception;
    }

    @FunctionalInterface
    interface BatchJobBuilder {
        List<byte[]> buildAll(int dpi) throws Exception;
    }

    private static final String PREFS = "printer";
    private static final int BROTHER_VID = 0x04f9, PT_D600_PID = 0x2074;
    private static final int ZEBRA_VID = 0x0a5f, ZT411_PID = 0x0172;
    private static final AtomicBoolean busy = new AtomicBoolean();

    private final Context context;
    private final UsbManager manager;
    private final UsbDevice device;
    private final Printer printer;
    private final BatchJobBuilder jobBuilder;
    private final Handler main = new Handler(Looper.getMainLooper());

    static Printer selectedPrinter(Context context) {
        int index = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("model", 0);
        Printer[] values = Printer.values();
        return (index >= 0 && index < values.length) ? values[index] : Printer.PT_D600;
    }

    static void setSelectedPrinter(Context context, Printer printer) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("model", printer.ordinal()).apply();
    }

    static ZebraZpl.LabelSpec zt411LabelSpec(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int width = prefs.getInt("zt411WidthMm", ZebraZpl.DEFAULT_WIDTH_MM);
        int paperHeight = prefs.getInt("zt411PaperHeightMm", ZebraZpl.DEFAULT_PAPER_HEIGHT_MM);
        int printHeight = prefs.getInt("zt411PrintHeightMm", ZebraZpl.DEFAULT_PRINT_HEIGHT_MM);
        int topOffset = prefs.getInt("zt411TopOffsetMm", ZebraZpl.DEFAULT_TOP_OFFSET_MM);
        try {
            return new ZebraZpl.LabelSpec(width, paperHeight, printHeight, topOffset);
        } catch (IllegalArgumentException e) {
            return new ZebraZpl.LabelSpec(ZebraZpl.DEFAULT_WIDTH_MM, ZebraZpl.DEFAULT_PAPER_HEIGHT_MM,
                ZebraZpl.DEFAULT_PRINT_HEIGHT_MM, ZebraZpl.DEFAULT_TOP_OFFSET_MM);
        }
    }

    static void saveZt411LabelSpec(Context context, ZebraZpl.LabelSpec spec) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("zt411WidthMm", spec.widthMm)
            .putInt("zt411PaperHeightMm", spec.paperHeightMm)
            .putInt("zt411PrintHeightMm", spec.printHeightMm)
            .putInt("zt411TopOffsetMm", spec.topOffsetMm)
            .apply();
    }

    static int ptD600LengthMm(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (prefs.contains("ptD600LengthMm")) return prefs.getInt("ptD600LengthMm", 41);
        return context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).getInt("printLength", 41);
    }

    static void savePtD600LengthMm(Context context, int lengthMm) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("ptD600LengthMm", lengthMm).apply();
    }

    private static boolean hasBulkOutPrinterInterface(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface port = device.getInterface(i);
            if (port.getInterfaceClass() != UsbConstants.USB_CLASS_PRINTER) continue;
            for (int j = 0; j < port.getEndpointCount(); j++) {
                UsbEndpoint ep = port.getEndpoint(j);
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.getDirection() == UsbConstants.USB_DIR_OUT) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesPrinter(UsbDevice device, Printer printer) {
        if (printer == Printer.PT_D600) {
            return device.getVendorId() == BROTHER_VID && device.getProductId() == PT_D600_PID;
        }
        if (device.getVendorId() != ZEBRA_VID) return false;
        return device.getProductId() == ZT411_PID || hasBulkOutPrinterInterface(device);
    }

    private static List<UsbDevice> attachedPrinters(UsbManager manager, Printer printer) {
        List<UsbDevice> printers = new ArrayList<>();
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (matchesPrinter(device, printer)) printers.add(device);
        }
        return printers;
    }

    static String connectionStatus(Context context) {
        return connectionStatus(context, selectedPrinter(context));
    }

    static String connectionStatus(Context context, Printer printer) {
        try {
            UsbManager manager = context.getSystemService(UsbManager.class);
            if (manager == null) return printer.shortName + " · USB 확인 불가";
            int count = attachedPrinters(manager, printer).size();
            if (count == 0) return printer.shortName + " · USB 미연결";
            if (count == 1) return printer.shortName + " · USB 연결됨";
            return printer.shortName + " · USB " + count + "대 연결됨";
        } catch (SecurityException e) {
            return printer.shortName + " · USB 확인 불가";
        }
    }

    static void start(Context context, byte[] job) throws IOException {
        start(context, Printer.PT_D600, dpi -> job);
    }

    static void start(Context context, Printer printer, JobBuilder jobBuilder) throws IOException {
        startBatch(context, printer, dpi -> java.util.Collections.singletonList(jobBuilder.build(dpi)));
    }

    static void startBatch(Context context, Printer printer, BatchJobBuilder jobBuilder) throws IOException {
        UsbManager manager = context.getSystemService(UsbManager.class);
        if (manager == null) throw new IOException("이 기기에서 USB 서비스를 사용할 수 없습니다.");
        List<UsbDevice> printers = attachedPrinters(manager, printer);
        if (printers.isEmpty())
            throw new IOException(printer.shortName + " 전원을 켜고 USB OTG 데이터 케이블로 연결해 주세요.");
        if (printers.size() > 1)
            throw new IOException("출력할 " + printer.shortName + " 한 대만 연결해 주세요.");
        UsbDevice device = printers.get(0);
        if (!busy.compareAndSet(false, true))
            throw new IOException("이미 출력 요청을 처리하고 있습니다.");
        UsbPrintJob print = new UsbPrintJob(context.getApplicationContext(), manager, device, printer, jobBuilder);
        try {
            if (manager.hasPermission(device)) print.send();
            else print.requestAccess();
        } catch (RuntimeException e) {
            busy.set(false);
            throw new IOException("USB 장치 접근을 시작할 수 없습니다.", e);
        }
    }

    private UsbPrintJob(Context context, UsbManager manager, UsbDevice device, Printer printer, BatchJobBuilder jobBuilder) {
        this.context = context;
        this.manager = manager;
        this.device = device;
        this.printer = printer;
        this.jobBuilder = jobBuilder;
    }

    private void requestAccess() {
        String action = context.getPackageName() + ".USB_PERMISSION." + UUID.randomUUID();
        PendingIntent reply = PendingIntent.getBroadcast(context, 0,
            new Intent(action).setPackage(context.getPackageName()),
            PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
        AtomicBoolean handled = new AtomicBoolean();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                if (!handled.compareAndSet(false, true)) return;
                main.removeCallbacksAndMessages(null);
                try { context.unregisterReceiver(this); } catch (IllegalArgumentException ignored) {}
                if (manager.hasPermission(device)) send();
                else finish("USB 접근이 허용되지 않았습니다. 연결 상태와 권한을 확인해 주세요.");
            }
        };
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, new IntentFilter(action));
        }
        try {
            manager.requestPermission(device, reply);
        } catch (RuntimeException e) {
            if (handled.compareAndSet(false, true)) {
                try { context.unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) {}
            }
            reply.cancel();
            throw e;
        }
        main.postDelayed(() -> {
            if (!handled.compareAndSet(false, true)) return;
            try { context.unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) {}
            reply.cancel();
            finish("USB 권한 요청이 만료되었습니다. 다시 출력해 주세요.");
        }, 120000);
    }

    private void finish(String message) {
        busy.set(false);
        main.post(() -> Toast.makeText(context, message, Toast.LENGTH_LONG).show());
    }

    private void send() {
        main.post(() -> Toast.makeText(context, printer.shortName + " 출력 상태를 확인하고 있습니다.", Toast.LENGTH_SHORT).show());
        new Thread(() -> {
            try {
                String message = (printer == Printer.ZT411) ? transferZebra() : transferBrother();
                finish(message);
            } catch (IOException | IllegalArgumentException e) {
                finish(e.getMessage());
            } catch (OutOfMemoryError e) {
                finish("인쇄 이미지를 생성할 메모리가 부족합니다.");
            } catch (Exception e) {
                finish("USB 연결이 중단되었습니다. 재출력 전에 라벨을 확인해 주세요.");
            }
        }, printer.shortName + "-print").start();
    }

    private String transferBrother() throws Exception {
        UsbDeviceConnection connection = manager.openDevice(device);
        try {
            if (connection == null) throw new IOException("PT-D600 USB 연결을 열 수 없습니다.");
            for (int i = 0; i < device.getInterfaceCount(); i++) {
                UsbInterface port = device.getInterface(i);
                UsbEndpoint in = null, out = null;
                for (int j = 0; j < port.getEndpointCount(); j++) {
                    UsbEndpoint ep = port.getEndpoint(j);
                    if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep; else out = ep;
                }
                if (in == null || out == null) continue;
                if (!connection.claimInterface(port, true))
                    throw new IOException("다른 앱의 프린터 연결을 종료한 후 다시 시도해 주세요.");
                try {
                    List<byte[]> jobs = jobBuilder.buildAll(180);
                    if (jobs == null || jobs.isEmpty()) throw new IOException("출력할 라벨이 없습니다.");
                    for (int idx = 0; idx < jobs.size(); idx++) {
                        write(connection, out, new byte[]{27, 105, 83});
                        byte[] state = awaitStatus(connection, in, 0, 4000);
                        if (state[19] != 0) throw new IOException("프린터가 사용 중입니다.");
                        if (state[10] != 24) throw new IOException("24 mm 테이프를 장착해 주세요.");
                        write(connection, out, jobs.get(idx));
                        awaitStatus(connection, in, 1, 25000);
                    }
                    return "PT-D600이 라벨 " + jobs.size() + "장 출력 완료를 보고했습니다.";
                } finally {
                    connection.releaseInterface(port);
                }
            }
            throw new IOException("PT-D600 USB 인쇄 인터페이스를 찾지 못했습니다.");
        } finally {
            if (connection != null) connection.close();
        }
    }

    private String transferZebra() throws Exception {
        UsbDeviceConnection connection = manager.openDevice(device);
        try {
            if (connection == null) throw new IOException("ZT411 USB 연결을 열 수 없습니다.");
            UsbInterface chosen = null;
            UsbEndpoint in = null, out = null;
            for (int pass = 0; pass < 2 && chosen == null; pass++) {
                for (int i = 0; i < device.getInterfaceCount(); i++) {
                    UsbInterface port = device.getInterface(i);
                    if (pass == 0 && port.getInterfaceClass() != UsbConstants.USB_CLASS_PRINTER) continue;
                    UsbEndpoint epIn = null, epOut = null;
                    for (int j = 0; j < port.getEndpointCount(); j++) {
                        UsbEndpoint ep = port.getEndpoint(j);
                        if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                        if (ep.getDirection() == UsbConstants.USB_DIR_IN) epIn = ep; else epOut = ep;
                    }
                    if (epOut != null) {
                        chosen = port;
                        in = epIn;
                        out = epOut;
                        break;
                    }
                }
            }
            if (chosen == null || out == null)
                throw new IOException("ZT411 USB 인쇄 인터페이스를 찾지 못했습니다.");
            if (!connection.claimInterface(chosen, true))
                throw new IOException("다른 앱의 프린터 연결을 종료한 후 다시 시도해 주세요.");
            try {
                int dpi = ZebraZpl.DEFAULT_DPI;
                boolean dpiDetected = false;
                boolean statusSupported = false;
                if (in != null) {
                    drainIn(connection, in);
                    write(connection, out, "~HI\r\n".getBytes(StandardCharsets.US_ASCII));
                    String hi = readZebraResponse(connection, in, 1, 2000);
                    int parsedDpi = ZebraZpl.parseDpiFromHostId(hi);
                    if (parsedDpi > 0) {
                        dpi = parsedDpi;
                        dpiDetected = true;
                    }
                    write(connection, out, "~HS\r\n".getBytes(StandardCharsets.US_ASCII));
                    String hs = readZebraResponse(connection, in, 3, 2000);
                    ZebraZpl.HostStatus status = ZebraZpl.parseHostStatus(hs);
                    if (status != null) {
                        statusSupported = true;
                        String err = status.errorMessage();
                        if (err != null) throw new IOException(err);
                    }
                }
                List<byte[]> jobs = jobBuilder.buildAll(dpi);
                if (jobs == null || jobs.isEmpty()) throw new IOException("출력할 라벨이 없습니다.");
                for (int idx = 0; idx < jobs.size(); idx++) {
                    write(connection, out, jobs.get(idx));
                }
                String dpiLabel = (dpiDetected ? "" : "기본 ") + dpi + " dpi";
                if (in != null && statusSupported) {
                    SystemClock.sleep(200);
                    long end = SystemClock.elapsedRealtime() + 15000L + (jobs.size() - 1) * 5000L;
                    while (SystemClock.elapsedRealtime() < end) {
                        write(connection, out, "~HS\r\n".getBytes(StandardCharsets.US_ASCII));
                        ZebraZpl.HostStatus status = ZebraZpl.parseHostStatus(readZebraResponse(connection, in, 3, 1500));
                        if (status == null) break;
                        String err = status.errorMessage();
                        if (err != null) throw new IOException(err);
                        if (status.idle()) {
                            return "ZT411 (" + dpiLabel + ")이 라벨 " + jobs.size() + "장 출력을 완료했습니다.";
                        }
                        SystemClock.sleep(150);
                    }
                }
                return "ZT411 (" + dpiLabel + ")로 라벨 " + jobs.size() + "장을 전송했습니다.";
            } finally {
                connection.releaseInterface(chosen);
            }
        } finally {
            if (connection != null) connection.close();
        }
    }

    private static void drainIn(UsbDeviceConnection c, UsbEndpoint in) {
        byte[] buf = new byte[512];
        for (int i = 0; i < 4; i++) {
            int n = c.bulkTransfer(in, buf, buf.length, 40);
            if (n <= 0) break;
        }
    }

    private static String readZebraResponse(UsbDeviceConnection c, UsbEndpoint in, int expectedEtx, int timeoutMs) {
        long end = SystemClock.elapsedRealtime() + timeoutMs;
        byte[] chunk = new byte[512];
        StringBuilder sb = new StringBuilder();
        int etxCount = 0;
        int nlCount = 0;
        while (SystemClock.elapsedRealtime() < end) {
            int remaining = (int) Math.min(300, Math.max(20, end - SystemClock.elapsedRealtime()));
            int n = c.bulkTransfer(in, chunk, chunk.length, remaining);
            if (n <= 0) {
                if (sb.length() > 0 && (etxCount >= expectedEtx || nlCount >= expectedEtx)) break;
                SystemClock.sleep(30);
                continue;
            }
            for (int i = 0; i < n; i++) {
                int ch = chunk[i] & 0xFF;
                if (ch == 0x03) etxCount++;
                if (ch == '\n') nlCount++;
                sb.append((char) ch);
            }
            if (etxCount >= expectedEtx || nlCount >= expectedEtx) break;
        }
        return sb.toString();
    }

    private static void write(UsbDeviceConnection c, UsbEndpoint out, byte[] data) throws IOException {
        for (int pos = 0; pos < data.length; ) {
            int n = c.bulkTransfer(out, data, pos, Math.min(16384, data.length - pos), 5000);
            if (n <= 0) throw new IOException("USB 전송이 중단됐습니다. 다시 누르기 전에 출력물을 확인해 주세요.");
            pos += n;
        }
    }

    private static byte[] awaitStatus(UsbDeviceConnection c, UsbEndpoint in, int expected, int timeout) throws IOException {
        long end = SystemClock.elapsedRealtime() + timeout;
        byte[] packet = new byte[32];
        int offset = 0;
        while (SystemClock.elapsedRealtime() < end) {
            int count = c.bulkTransfer(in, packet, offset, 32 - offset, 500);
            if (count <= 0) { SystemClock.sleep(40); continue; }
            offset += count;
            if (offset < 32) continue;
            offset = 0;
            if ((packet[0] & 255) != 128 || packet[1] != 32)
                throw new IOException("프린터 상태 응답을 읽을 수 없습니다.");
            if (packet[8] != 0 || packet[9] != 0 || packet[18] == 2)
                throw new IOException(String.format(java.util.Locale.ROOT,
                    "프린터 오류 (%02X/%02X). 테이프와 덮개, 프린터 화면을 확인해 주세요.",
                    packet[8] & 255, packet[9] & 255));
            if (packet[18] == expected) return packet;
        }
        throw new IOException(expected == 0 ? "PT-D600이 응답하지 않습니다. 전원과 케이블을 확인해 주세요." :
            "인쇄 완료 응답을 받지 못했습니다. 재출력 전에 실제 라벨을 확인해 주세요.");
    }
}
