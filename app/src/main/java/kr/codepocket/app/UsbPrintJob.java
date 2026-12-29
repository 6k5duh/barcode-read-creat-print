package kr.codepocket.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.*;
import android.content.pm.PackageManager;
import android.hardware.usb.*;
import android.os.*;
import android.widget.Toast;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

final class UsbPrintJob {
    enum Printer {
        PT_D600("Brother PT-D600 (USB)", "PT-D600", false),
        ZT411("Zebra ZT411 (USB)", "ZT411", false),
        ZT411_BT("Zebra ZT411 (블루투스)", "ZT411 BT", true);

        final String displayName;
        final String shortName;
        final boolean bluetooth;

        Printer(String displayName, String shortName, boolean bluetooth) {
            this.displayName = displayName;
            this.shortName = shortName;
            this.bluetooth = bluetooth;
        }

        boolean isZebra() {
            return this == ZT411 || this == ZT411_BT;
        }
    }

    static final class BtDeviceInfo {
        final String name;
        final String address;
        final boolean likelyZebra;

        BtDeviceInfo(String name, String address, boolean likelyZebra) {
            this.name = name;
            this.address = address;
            this.likelyZebra = likelyZebra;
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

    @FunctionalInterface
    interface DiagnosticCallback {
        void onResult(String report);
    }

    private static final String PREFS = "printer";
    private static final int BROTHER_VID = 0x04f9, PT_D600_PID = 0x2074;
    private static final int ZEBRA_VID = 0x0a5f, ZT411_PID = 0x0172;
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final AtomicBoolean busy = new AtomicBoolean();

    private final Context context;
    private final UsbManager manager;
    private final UsbDevice device;
    private final BluetoothDevice btDevice;
    private final Printer printer;
    private final BatchJobBuilder jobBuilder;
    private final ZebraZpl.LabelSpec diagnosticSpec;
    private final DiagnosticCallback diagnosticCallback;
    private final Handler main = new Handler(Looper.getMainLooper());

    static Printer selectedPrinter(Context context) {
        int index = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("model", 0);
        Printer[] values = Printer.values();
        return (index >= 0 && index < values.length) ? values[index] : Printer.PT_D600;
    }

    static void setSelectedPrinter(Context context, Printer printer) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("model", printer.ordinal()).apply();
    }

    static boolean hasBluetoothPermission(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S
            || context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    static String savedBtAddress(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("zt411BtAddress", "");
    }

    static String savedBtName(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("zt411BtName", "");
    }

    static void saveBtDevice(Context context, String name, String address) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("zt411BtName", name == null ? "" : name)
            .putString("zt411BtAddress", address == null ? "" : address)
            .apply();
    }

    private static boolean isLikelyZebra(String name, BluetoothClass btClass) {
        if (name != null) {
            String upper = name.toUpperCase(Locale.ROOT);
            if (upper.contains("ZT4") || upper.contains("ZEBRA") || upper.contains("ZTC")) return true;
        }
        return btClass != null && btClass.getMajorDeviceClass() == BluetoothClass.Device.Major.IMAGING;
    }

    @SuppressLint("MissingPermission")
    static List<BtDeviceInfo> bondedBluetoothDevices(Context context) {
        List<BtDeviceInfo> list = new ArrayList<>();
        if (!hasBluetoothPermission(context)) return list;
        BluetoothManager bm = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) return list;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) return list;
            for (BluetoothDevice d : bonded) {
                String rawName = d.getName();
                String addr = d.getAddress();
                if (addr == null || addr.isEmpty()) continue;
                String display = (rawName != null && !rawName.trim().isEmpty()) ? rawName.trim() : addr;
                list.add(new BtDeviceInfo(display, addr, isLikelyZebra(rawName, d.getBluetoothClass())));
            }
        } catch (SecurityException ignored) {
            return list;
        }
        Collections.sort(list, (a, b) -> {
            if (a.likelyZebra != b.likelyZebra) return a.likelyZebra ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        return list;
    }

    @SuppressLint("MissingPermission")
    private static BluetoothDevice resolveBondedDevice(Context context, BluetoothAdapter adapter) {
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null || bonded.isEmpty()) return null;
            String savedAddr = savedBtAddress(context);
            if (!savedAddr.isEmpty()) {
                for (BluetoothDevice d : bonded) {
                    if (savedAddr.equalsIgnoreCase(d.getAddress())) return d;
                }
                return null;
            }
            BluetoothDevice onlyZebra = null;
            int zebraCount = 0;
            for (BluetoothDevice d : bonded) {
                if (isLikelyZebra(d.getName(), d.getBluetoothClass())) {
                    onlyZebra = d;
                    zebraCount++;
                }
            }
            if (zebraCount == 1 && onlyZebra != null) {
                String n = onlyZebra.getName();
                saveBtDevice(context, (n != null && !n.trim().isEmpty()) ? n.trim() : onlyZebra.getAddress(), onlyZebra.getAddress());
                return onlyZebra;
            }
            return null;
        } catch (SecurityException e) {
            return null;
        }
    }

    static ZebraZpl.LabelSpec zt411LabelSpec(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int width = prefs.getInt("zt411WidthMm", ZebraZpl.DEFAULT_WIDTH_MM);
        int paperHeight = prefs.getInt("zt411PaperHeightMm", ZebraZpl.DEFAULT_PAPER_HEIGHT_MM);
        int left = prefs.getInt("zt411LeftMm", ZebraZpl.DEFAULT_LEFT_MM);
        int right = prefs.getInt("zt411RightMm", ZebraZpl.DEFAULT_RIGHT_MM);
        boolean rotate90 = prefs.getBoolean("zt411Rotate90", ZebraZpl.DEFAULT_ROTATE_90);
        try {
            return new ZebraZpl.LabelSpec(width, paperHeight, left, right, rotate90);
        } catch (IllegalArgumentException e) {
            return new ZebraZpl.LabelSpec(ZebraZpl.DEFAULT_WIDTH_MM, ZebraZpl.DEFAULT_PAPER_HEIGHT_MM,
                ZebraZpl.DEFAULT_LEFT_MM, ZebraZpl.DEFAULT_RIGHT_MM, ZebraZpl.DEFAULT_ROTATE_90);
        }
    }

    static void saveZt411LabelSpec(Context context, ZebraZpl.LabelSpec spec) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("zt411WidthMm", spec.widthMm)
            .putInt("zt411PaperHeightMm", spec.paperHeightMm)
            .putInt("zt411LeftMm", spec.leftMm)
            .putInt("zt411RightMm", spec.rightMm)
            .putBoolean("zt411Rotate90", spec.rotate90)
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

    @SuppressLint("MissingPermission")
    static String connectionStatus(Context context, Printer printer) {
        if (printer == Printer.ZT411_BT) {
            if (!hasBluetoothPermission(context)) return "ZT411 BT · 블루투스 권한 필요";
            BluetoothManager bm = context.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
            if (adapter == null) return "ZT411 BT · 블루투스 미지원";
            if (!adapter.isEnabled()) return "ZT411 BT · 블루투스 꺼짐";
            BluetoothDevice dev = resolveBondedDevice(context, adapter);
            if (dev != null) {
                String name = dev.getName();
                String label = (name != null && !name.trim().isEmpty()) ? name.trim() : dev.getAddress();
                return "ZT411 BT · " + label;
            }
            if (!savedBtAddress(context).isEmpty()) return "ZT411 BT · 페어링 해제됨 (재선택)";
            return "ZT411 BT · 기기 미선택";
        }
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
        startBatch(context, printer, dpi -> Collections.singletonList(jobBuilder.build(dpi)));
    }

    @SuppressLint("MissingPermission")
    static void startBatch(Context context, Printer printer, BatchJobBuilder jobBuilder) throws IOException {
        startInternal(context, printer, jobBuilder, null, null);
    }

    /** Send a tiny text-only ZPL test label to ZT411 (USB or BT) and return a full connection diagnostic report. */
    @SuppressLint("MissingPermission")
    static void diagnoseZebra(Context context, Printer printer, ZebraZpl.LabelSpec spec,
                              DiagnosticCallback callback) throws IOException {
        if (!printer.isZebra()) throw new IOException("ZT411 프린터를 선택해 주세요.");
        startInternal(context, printer, null, spec, callback);
    }

    @SuppressLint("MissingPermission")
    private static void startInternal(Context context, Printer printer, BatchJobBuilder jobBuilder,
                                      ZebraZpl.LabelSpec diagnosticSpec, DiagnosticCallback callback) throws IOException {
        if (printer == Printer.ZT411_BT) {
            if (!hasBluetoothPermission(context))
                throw new IOException("블루투스 출력 권한을 허용해 주세요.");
            BluetoothManager bm = context.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
            if (adapter == null) throw new IOException("이 기기는 블루투스를 지원하지 않습니다.");
            if (!adapter.isEnabled()) throw new IOException("휴대폰의 블루투스를 켜 주세요.");
            BluetoothDevice target = resolveBondedDevice(context, adapter);
            if (target == null)
                throw new IOException("휴대폰 블루투스 설정에서 ZT411을 페어링한 뒤, 앱 설정에서 기기를 선택해 주세요.");
            if (!busy.compareAndSet(false, true))
                throw new IOException("이미 출력 요청을 처리하고 있습니다.");
            UsbPrintJob print = new UsbPrintJob(context.getApplicationContext(), null, null, target, printer,
                jobBuilder, diagnosticSpec, callback);
            print.send();
            return;
        }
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
        UsbPrintJob print = new UsbPrintJob(context.getApplicationContext(), manager, device, null, printer,
            jobBuilder, diagnosticSpec, callback);
        try {
            if (manager.hasPermission(device)) print.send();
            else print.requestAccess();
        } catch (RuntimeException e) {
            busy.set(false);
            throw new IOException("USB 장치 접근을 시작할 수 없습니다.", e);
        }
    }

    private UsbPrintJob(Context context, UsbManager manager, UsbDevice device, BluetoothDevice btDevice,
                        Printer printer, BatchJobBuilder jobBuilder,
                        ZebraZpl.LabelSpec diagnosticSpec, DiagnosticCallback diagnosticCallback) {
        this.context = context;
        this.manager = manager;
        this.device = device;
        this.btDevice = btDevice;
        this.printer = printer;
        this.jobBuilder = jobBuilder;
        this.diagnosticSpec = diagnosticSpec;
        this.diagnosticCallback = diagnosticCallback;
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
        if (diagnosticCallback != null) {
            main.post(() -> diagnosticCallback.onResult(message));
        } else {
            main.post(() -> Toast.makeText(context, message, Toast.LENGTH_LONG).show());
        }
    }

    private void send() {
        String startMsg = diagnosticCallback != null
            ? printer.shortName + " 연결 진단 및 테스트 출력을 시작합니다."
            : (printer.bluetooth
                ? "ZT411 블루투스 연결 및 상태를 확인하고 있습니다."
                : printer.shortName + " 출력 상태를 확인하고 있습니다.");
        main.post(() -> Toast.makeText(context, startMsg, Toast.LENGTH_SHORT).show());
        new Thread(() -> {
            try {
                String message;
                if (diagnosticCallback != null) {
                    message = printer == Printer.ZT411_BT ? runBluetoothDiagnostic() : runUsbDiagnostic();
                } else if (printer == Printer.ZT411_BT) {
                    message = transferZebraBluetooth();
                } else if (printer == Printer.ZT411) {
                    message = transferZebra();
                } else {
                    message = transferBrother();
                }
                finish(message);
            } catch (IOException | IllegalArgumentException e) {
                finish(e.getMessage());
            } catch (OutOfMemoryError e) {
                finish("인쇄 이미지를 생성할 메모리가 부족합니다.");
            } catch (Exception e) {
                finish((printer.bluetooth ? "블루투스" : "USB") + " 연결이 중단되었습니다. 재출력 전에 라벨을 확인해 주세요.");
            }
        }, printer.shortName + "-print").start();
    }

    @SuppressLint("MissingPermission")
    private String transferZebraBluetooth() throws Exception {
        BluetoothSocket socket = null;
        try {
            socket = openBluetoothSocket();
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            drainStream(in);
            int dpi = ZebraZpl.DEFAULT_DPI;
            boolean dpiDetected = false;
            boolean statusSupported = false;

            writeStream(out, "~HI\r\n".getBytes(StandardCharsets.US_ASCII));
            String hi = readZebraStreamResponse(in, 1, 2500);
            drainStream(in);
            int parsedDpi = ZebraZpl.parseDpiFromHostId(hi);
            if (parsedDpi > 0) {
                dpi = parsedDpi;
                dpiDetected = true;
            }
            writeStream(out, "~HS\r\n".getBytes(StandardCharsets.US_ASCII));
            String hs = readZebraStreamResponse(in, 3, 2500);
            drainStream(in);
            ZebraZpl.HostStatus status = ZebraZpl.parseHostStatus(hs);
            if (status != null) {
                statusSupported = true;
                String err = status.errorMessage();
                if (err != null) throw new IOException(err);
            }
            List<byte[]> jobs = jobBuilder.buildAll(dpi);
            if (jobs == null || jobs.isEmpty()) throw new IOException("출력할 라벨이 없습니다.");
            for (int idx = 0; idx < jobs.size(); idx++) {
                writeStream(out, jobs.get(idx));
            }
            String dpiLabel = (dpiDetected ? "" : "기본 ") + dpi + " dpi";
            if (statusSupported) {
                SystemClock.sleep(300);
                long end = SystemClock.elapsedRealtime() + 15000L + (jobs.size() - 1) * 5000L;
                while (SystemClock.elapsedRealtime() < end) {
                    writeStream(out, "~HS\r\n".getBytes(StandardCharsets.US_ASCII));
                    ZebraZpl.HostStatus next = ZebraZpl.parseHostStatus(readZebraStreamResponse(in, 3, 2000));
                    drainStream(in);
                    if (next == null) break;
                    String err = next.errorMessage();
                    if (err != null) throw new IOException(err);
                    if (next.idle()) {
                        return "ZT411 BT (" + dpiLabel + ")가 라벨 " + jobs.size() + "장 출력을 완료했습니다.";
                    }
                    SystemClock.sleep(150);
                }
            } else {
                SystemClock.sleep(400);
            }
            return "ZT411 BT (" + dpiLabel + ")로 라벨 " + jobs.size() + "장을 전송했습니다.";
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (IOException ignored) {}
            }
        }
    }

    @SuppressLint("MissingPermission")
    private BluetoothSocket openBluetoothSocket() throws IOException {
        BluetoothSocket socket = null;
        try {
            socket = btDevice.createRfcommSocketToServiceRecord(SPP_UUID);
            socket.connect();
            return socket;
        } catch (IOException firstErr) {
            if (socket != null) {
                try { socket.close(); } catch (IOException ignored) {}
            }
            socket = btDevice.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
            try {
                socket.connect();
                return socket;
            } catch (IOException secondErr) {
                try { socket.close(); } catch (IOException ignored) {}
                throw new IOException("ZT411 블루투스에 연결할 수 없습니다. 전원·거리·페어링 상태를 확인해 주세요.");
            }
        }
    }

    private static void drainStream(InputStream in) throws IOException {
        byte[] buf = new byte[512];
        while (in.available() > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, in.available()));
            if (n <= 0) break;
        }
    }

    private static void writeStream(OutputStream out, byte[] data) throws IOException {
        for (int pos = 0; pos < data.length; ) {
            int len = Math.min(4096, data.length - pos);
            out.write(data, pos, len);
            out.flush();
            pos += len;
        }
    }

    private static String readZebraStreamResponse(InputStream in, int expectedEtx, int timeoutMs) throws IOException {
        long end = SystemClock.elapsedRealtime() + timeoutMs;
        byte[] chunk = new byte[512];
        StringBuilder sb = new StringBuilder();
        boolean seenStx = false;
        int etxCount = 0;
        int nlCount = 0;
        while (SystemClock.elapsedRealtime() < end) {
            int avail = in.available();
            if (avail <= 0) {
                if (isZebraResponseComplete(sb.length(), seenStx, etxCount, nlCount, expectedEtx)) break;
                SystemClock.sleep(30);
                continue;
            }
            int n = in.read(chunk, 0, Math.min(chunk.length, avail));
            if (n <= 0) break;
            for (int i = 0; i < n; i++) {
                int ch = chunk[i] & 0xFF;
                if (ch == 0x02) seenStx = true;
                if (ch == 0x03) etxCount++;
                if (ch == '\n') nlCount++;
                sb.append((char) ch);
            }
            if (isZebraResponseComplete(sb.length(), seenStx, etxCount, nlCount, expectedEtx)) break;
        }
        return sb.toString();
    }

    private static boolean isZebraResponseComplete(int length, boolean seenStx, int etxCount, int nlCount, int expectedEtx) {
        if (length <= 0) return false;
        if (seenStx || etxCount > 0) return etxCount >= expectedEtx;
        return nlCount >= expectedEtx;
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

    private static final class ZebraUsbChannel {
        final UsbInterface intf;
        final UsbEndpoint in;
        final UsbEndpoint out;
        final boolean hasAltSettings;

        ZebraUsbChannel(UsbInterface intf, UsbEndpoint in, UsbEndpoint out, boolean hasAltSettings) {
            this.intf = intf;
            this.in = in;
            this.out = out;
            this.hasAltSettings = hasAltSettings;
        }
    }

    private static ZebraUsbChannel selectZebraInterface(UsbDevice device) {
        UsbInterface bestIntf = null;
        UsbEndpoint bestIn = null, bestOut = null;
        int bestScore = -1;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface port = device.getInterface(i);
            UsbEndpoint epIn = null, epOut = null;
            for (int j = 0; j < port.getEndpointCount(); j++) {
                UsbEndpoint ep = port.getEndpoint(j);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN && epIn == null) epIn = ep;
                if (ep.getDirection() == UsbConstants.USB_DIR_OUT && epOut == null) epOut = ep;
            }
            if (epOut == null) continue;
            int score = 0;
            if (port.getInterfaceClass() == UsbConstants.USB_CLASS_PRINTER) {
                score += 100;
                if (port.getInterfaceProtocol() == 2) score += 20; // Bidirectional printer protocol
            }
            if (epIn != null) score += 50;
            if (score > bestScore) {
                bestScore = score;
                bestIntf = port;
                bestIn = epIn;
                bestOut = epOut;
            }
        }
        if (bestIntf == null) return null;
        int sameIdCount = 0;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            if (device.getInterface(i).getId() == bestIntf.getId()) sameIdCount++;
        }
        return new ZebraUsbChannel(bestIntf, bestIn, bestOut, sameIdCount > 1 || bestIntf.getAlternateSetting() != 0);
    }

    private String transferZebra() throws Exception {
        UsbDeviceConnection connection = manager.openDevice(device);
        try {
            if (connection == null) throw new IOException("ZT411 USB 연결을 열 수 없습니다.");
            ZebraUsbChannel ch = selectZebraInterface(device);
            if (ch == null) throw new IOException("ZT411 USB 인쇄 인터페이스를 찾지 못했습니다.");
            if (!connection.claimInterface(ch.intf, true))
                throw new IOException("다른 앱의 프린터 연결을 종료한 후 다시 시도해 주세요.");
            try {
                if (ch.hasAltSettings) connection.setInterface(ch.intf);
                int dpi = ZebraZpl.DEFAULT_DPI;
                boolean dpiDetected = false;
                boolean statusSupported = false;
                if (ch.in != null) {
                    drainIn(connection, ch.in);
                    writeZebraUsb(connection, ch.out, "~HI\r\n".getBytes(StandardCharsets.US_ASCII));
                    String hi = readZebraResponse(connection, ch.in, 1, 2000);
                    drainIn(connection, ch.in);
                    int parsedDpi = ZebraZpl.parseDpiFromHostId(hi);
                    if (parsedDpi > 0) {
                        dpi = parsedDpi;
                        dpiDetected = true;
                    }
                    writeZebraUsb(connection, ch.out, "~HS\r\n".getBytes(StandardCharsets.US_ASCII));
                    String hs = readZebraResponse(connection, ch.in, 3, 2000);
                    drainIn(connection, ch.in);
                    ZebraZpl.HostStatus status = ZebraZpl.parseHostStatus(hs);
                    if (status != null) {
                        statusSupported = true;
                        String err = status.errorMessage();
                        if (err != null) throw new IOException(err);
                    }
                    SystemClock.sleep(40);
                }
                List<byte[]> jobs = jobBuilder.buildAll(dpi);
                if (jobs == null || jobs.isEmpty()) throw new IOException("출력할 라벨이 없습니다.");
                for (int idx = 0; idx < jobs.size(); idx++) {
                    writeZebraUsb(connection, ch.out, jobs.get(idx));
                }
                long sentAt = SystemClock.elapsedRealtime();
                String dpiLabel = (dpiDetected ? "" : "기본 ") + dpi + " dpi";
                if (ch.in != null && statusSupported) {
                    SystemClock.sleep(400);
                    long end = sentAt + 15000L + (jobs.size() - 1) * 5000L;
                    boolean sawBusy = false;
                    while (SystemClock.elapsedRealtime() < end) {
                        writeZebraUsb(connection, ch.out, "~HS\r\n".getBytes(StandardCharsets.US_ASCII));
                        ZebraZpl.HostStatus status = ZebraZpl.parseHostStatus(readZebraResponse(connection, ch.in, 3, 1500));
                        drainIn(connection, ch.in);
                        if (status == null) break;
                        String err = status.errorMessage();
                        if (err != null) throw new IOException(err);
                        if (!status.idle()) {
                            sawBusy = true;
                        } else if (sawBusy || SystemClock.elapsedRealtime() - sentAt >= 1200L) {
                            return "ZT411 (" + dpiLabel + ")이 라벨 " + jobs.size() + "장 출력을 완료했습니다.";
                        }
                        SystemClock.sleep(150);
                    }
                } else {
                    SystemClock.sleep(800);
                }
                return "ZT411 (" + dpiLabel + ")로 라벨 " + jobs.size() + "장을 전송했습니다.";
            } finally {
                if (ch.in != null) drainIn(connection, ch.in);
                connection.releaseInterface(ch.intf);
            }
        } finally {
            if (connection != null) connection.close();
        }
    }

    private static byte[] buildDiagnosticZpl(ZebraZpl.LabelSpec spec, int dpi, String transport) {
        int pw = ZebraZpl.mmToDots(spec.widthMm, dpi);
        int ll = ZebraZpl.mmToDots(spec.paperHeightMm, dpi);
        int ox = ZebraZpl.mmToOffsetDots(spec.leftMm, dpi) + ZebraZpl.mmToOffsetDots(3, dpi);
        int oy = ZebraZpl.mmToOffsetDots(4, dpi);
        String orient = spec.rotate90 ? "R" : "N";
        int fontH = Math.max(24, ZebraZpl.mmToDots(3.5, dpi));
        String zpl = String.format(Locale.ROOT,
            "^XA\r\n^PW%d\r\n^LL%d\r\n^LH0,0\r\n^FO%d,%d^A0%s,%d,%d^FDZT411 %s %ddpi OK^FS\r\n^PQ1\r\n^XZ\r\n",
            pw, ll, ox, oy, orient, fontH, fontH, transport, dpi);
        return zpl.getBytes(StandardCharsets.US_ASCII);
    }

    private static String printableAscii(String s) {
        if (s == null || s.isEmpty()) return "(응답 없음)";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 0x02) sb.append("<STX>");
            else if (c == 0x03) sb.append("<ETX>");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\n') sb.append("\\n");
            else if (c >= 0x20 && c < 0x7F) sb.append(c);
            else sb.append(String.format(Locale.ROOT, "<%02X>", (int) c));
        }
        return sb.toString();
    }

    private String runUsbDiagnostic() throws Exception {
        StringBuilder log = new StringBuilder();
        log.append("[ZT411 USB 진단]\n");
        log.append(String.format(Locale.ROOT, "장치: %04X:%04X (%s / %s)\n",
            device.getVendorId(), device.getProductId(),
            device.getManufacturerName() == null ? "-" : device.getManufacturerName(),
            device.getProductName() == null ? "-" : device.getProductName()));
        log.append("인터페이스 수: ").append(device.getInterfaceCount()).append('\n');
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface p = device.getInterface(i);
            log.append(String.format(Locale.ROOT, "  [%d] id=%d alt=%d cls=%d sub=%d proto=%d eps=%d\n",
                i, p.getId(), p.getAlternateSetting(), p.getInterfaceClass(),
                p.getInterfaceSubclass(), p.getInterfaceProtocol(), p.getEndpointCount()));
        }
        UsbDeviceConnection connection = manager.openDevice(device);
        if (connection == null) {
            log.append("결과: openDevice() 실패\n");
            return log.toString();
        }
        try {
            ZebraUsbChannel ch = selectZebraInterface(device);
            if (ch == null) {
                log.append("결과: Bulk OUT 인터페이스를 찾지 못함\n");
                return log.toString();
            }
            log.append(String.format(Locale.ROOT, "선택: id=%d alt=%d OUT=0x%02X(max=%d) IN=%s\n",
                ch.intf.getId(), ch.intf.getAlternateSetting(),
                ch.out.getAddress(), ch.out.getMaxPacketSize(),
                ch.in == null ? "없음" : String.format(Locale.ROOT, "0x%02X(max=%d)", ch.in.getAddress(), ch.in.getMaxPacketSize())));
            boolean claimed = connection.claimInterface(ch.intf, true);
            log.append("claimInterface: ").append(claimed).append('\n');
            if (!claimed) return log.toString();
            try {
                if (ch.hasAltSettings) {
                    boolean setOk = connection.setInterface(ch.intf);
                    log.append("setInterface: ").append(setOk).append('\n');
                }
                byte[] portStatus = new byte[1];
                int psLen = connection.controlTransfer(0xA1, 1, 0, ch.intf.getId(), portStatus, 1, 500);
                if (psLen == 1) {
                    int ps = portStatus[0] & 0xFF;
                    log.append(String.format(Locale.ROOT, "포트상태: 0x%02X (paperEmpty=%b select=%b notErr=%b)\n",
                        ps, (ps & 0x20) != 0, (ps & 0x10) != 0, (ps & 0x08) != 0));
                } else {
                    log.append("포트상태: 미지원(").append(psLen).append(")\n");
                }
                int dpi = ZebraZpl.DEFAULT_DPI;
                if (ch.in != null) {
                    drainIn(connection, ch.in);
                    writeZebraUsb(connection, ch.out, "~HI\r\n".getBytes(StandardCharsets.US_ASCII));
                    String hi = readZebraResponse(connection, ch.in, 1, 2000);
                    drainIn(connection, ch.in);
                    int parsed = ZebraZpl.parseDpiFromHostId(hi);
                    if (parsed > 0) dpi = parsed;
                    log.append("~HI: ").append(printableAscii(hi)).append(" -> DPI=").append(dpi).append('\n');

                    writeZebraUsb(connection, ch.out, "~HS\r\n".getBytes(StandardCharsets.US_ASCII));
                    String hs = readZebraResponse(connection, ch.in, 3, 2000);
                    drainIn(connection, ch.in);
                    ZebraZpl.HostStatus st = ZebraZpl.parseHostStatus(hs);
                    log.append("~HS(전): ").append(st == null ? printableAscii(hs)
                        : String.format(Locale.ROOT, "pause=%b head=%b paper=%b ribbon=%b buf=%d rem=%d",
                            st.paused, st.headUp, st.paperOut, st.ribbonOut, st.formatsInBuffer, st.labelsRemaining)).append('\n');
                    SystemClock.sleep(40);
                }
                byte[] testZpl = buildDiagnosticZpl(diagnosticSpec, dpi, "USB");
                int chunks = writeZebraUsb(connection, ch.out, testZpl);
                log.append("테스트 ZPL 전송: ").append(testZpl.length).append(" bytes (").append(chunks).append(" chunks)\n");
                SystemClock.sleep(800);
                if (ch.in != null) {
                    writeZebraUsb(connection, ch.out, "~HS\r\n".getBytes(StandardCharsets.US_ASCII));
                    String hsAfter = readZebraResponse(connection, ch.in, 3, 1500);
                    drainIn(connection, ch.in);
                    ZebraZpl.HostStatus st = ZebraZpl.parseHostStatus(hsAfter);
                    log.append("~HS(후): ").append(st == null ? printableAscii(hsAfter)
                        : String.format(Locale.ROOT, "pause=%b head=%b paper=%b ribbon=%b buf=%d rem=%d",
                            st.paused, st.headUp, st.paperOut, st.ribbonOut, st.formatsInBuffer, st.labelsRemaining)).append('\n');
                }
                log.append("완료: 프린터에서 'ZT411 USB OK' 테스트 라벨이 출력되었는지 확인해 주세요.");
                return log.toString();
            } finally {
                if (ch.in != null) drainIn(connection, ch.in);
                connection.releaseInterface(ch.intf);
            }
        } finally {
            connection.close();
        }
    }

    @SuppressLint("MissingPermission")
    private String runBluetoothDiagnostic() throws Exception {
        StringBuilder log = new StringBuilder();
        log.append("[ZT411 블루투스 진단]\n");
        log.append("기기: ").append(btDevice.getName()).append(" (").append(btDevice.getAddress()).append(")\n");
        BluetoothSocket socket = null;
        try {
            socket = openBluetoothSocket();
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            drainStream(in);
            int dpi = ZebraZpl.DEFAULT_DPI;
            writeStream(out, "~HI\r\n".getBytes(StandardCharsets.US_ASCII));
            String hi = readZebraStreamResponse(in, 1, 2500);
            drainStream(in);
            int parsed = ZebraZpl.parseDpiFromHostId(hi);
            if (parsed > 0) dpi = parsed;
            log.append("~HI: ").append(printableAscii(hi)).append(" -> DPI=").append(dpi).append('\n');

            writeStream(out, "~HS\r\n".getBytes(StandardCharsets.US_ASCII));
            String hs = readZebraStreamResponse(in, 3, 2500);
            drainStream(in);
            ZebraZpl.HostStatus st = ZebraZpl.parseHostStatus(hs);
            log.append("~HS(전): ").append(st == null ? printableAscii(hs)
                : String.format(Locale.ROOT, "pause=%b head=%b paper=%b ribbon=%b buf=%d rem=%d",
                    st.paused, st.headUp, st.paperOut, st.ribbonOut, st.formatsInBuffer, st.labelsRemaining)).append('\n');

            byte[] testZpl = buildDiagnosticZpl(diagnosticSpec, dpi, "BT");
            writeStream(out, testZpl);
            log.append("테스트 ZPL 전송: ").append(testZpl.length).append(" bytes\n");
            SystemClock.sleep(600);
            log.append("완료: 프린터에서 'ZT411 BT OK' 테스트 라벨이 출력되었는지 확인해 주세요.");
            return log.toString();
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (IOException ignored) {}
            }
        }
    }

    private static void drainIn(UsbDeviceConnection c, UsbEndpoint in) {
        byte[] buf = new byte[512];
        for (int i = 0; i < 6; i++) {
            int n = c.bulkTransfer(in, buf, buf.length, 40);
            if (n <= 0) break;
        }
    }

    private static String readZebraResponse(UsbDeviceConnection c, UsbEndpoint in, int expectedEtx, int timeoutMs) {
        long end = SystemClock.elapsedRealtime() + timeoutMs;
        byte[] chunk = new byte[Math.max(512, in.getMaxPacketSize())];
        StringBuilder sb = new StringBuilder();
        boolean seenStx = false;
        int etxCount = 0;
        int nlCount = 0;
        while (SystemClock.elapsedRealtime() < end) {
            int remaining = (int) Math.min(300, Math.max(20, end - SystemClock.elapsedRealtime()));
            int n = c.bulkTransfer(in, chunk, chunk.length, remaining);
            if (n <= 0) {
                if (isZebraResponseComplete(sb.length(), seenStx, etxCount, nlCount, expectedEtx)) break;
                SystemClock.sleep(30);
                continue;
            }
            for (int i = 0; i < n; i++) {
                int ch = chunk[i] & 0xFF;
                if (ch == 0x02) seenStx = true;
                if (ch == 0x03) etxCount++;
                if (ch == '\n') nlCount++;
                sb.append((char) ch);
            }
            if (isZebraResponseComplete(sb.length(), seenStx, etxCount, nlCount, expectedEtx)) break;
        }
        return sb.toString();
    }

    /** Write Zebra USB data in small offset-0 chunks aligned to maxPacketSize, with short-packet termination. */
    private static int writeZebraUsb(UsbDeviceConnection c, UsbEndpoint out, byte[] data) throws IOException {
        int maxPacket = Math.max(64, out.getMaxPacketSize());
        int chunkLimit = Math.min(4096, Math.max(maxPacket, (1024 / maxPacket) * maxPacket));
        byte[] buf = new byte[chunkLimit];
        int chunks = 0;
        for (int pos = 0; pos < data.length; ) {
            int len = Math.min(chunkLimit, data.length - pos);
            System.arraycopy(data, pos, buf, 0, len);
            int n = c.bulkTransfer(out, buf, len, 5000);
            if (n <= 0) throw new IOException("USB 전송이 중단됐습니다. 다시 누르기 전에 출력물을 확인해 주세요.");
            pos += n;
            chunks++;
            if (pos < data.length) SystemClock.sleep(2);
        }
        if (data.length > 0 && (data.length % maxPacket) == 0) {
            byte[] flush = new byte[]{'\r', '\n'};
            c.bulkTransfer(out, flush, flush.length, 2000);
            chunks++;
        }
        return chunks;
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
                throw new IOException(String.format(Locale.ROOT,
                    "프린터 오류 (%02X/%02X). 테이프와 덮개, 프린터 화면을 확인해 주세요.",
                    packet[8] & 255, packet[9] & 255));
            if (packet[18] == expected) return packet;
        }
        throw new IOException(expected == 0 ? "PT-D600이 응답하지 않습니다. 전원과 케이블을 확인해 주세요." :
            "인쇄 완료 응답을 받지 못했습니다. 재출력 전에 실제 라벨을 확인해 주세요.");
    }
}
