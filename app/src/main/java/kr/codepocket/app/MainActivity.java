package kr.codepocket.app;

import android.Manifest;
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
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class MainActivity extends ThemedActivity {
    private static final String[] FORMATS = {"QR 코드", "Code 128", "EAN-13", "Data Matrix", "Code 39", Extended39.NAME};
    private static final BarcodeFormat[] TYPES = {BarcodeFormat.QR_CODE, BarcodeFormat.CODE_128, BarcodeFormat.EAN_13, BarcodeFormat.DATA_MATRIX, BarcodeFormat.CODE_39};
    private static final int FULL_39 = 5;
    private static final int REQ_BT_PERMISSION = 14;
    private ScrollView scrollView;
    private LinearLayout body;
    private Button readTab, createTab, refreshPrinterButton;
    private TextView printerStatus;
    private EditText input;
    private Spinner spinner;
    private ImageView previewView;
    private boolean creating;
    private String draft = "", generated = "", result = "", resultType = "";
    private int selected, rendered;
    private Symbol symbol;
    private Bitmap previewBitmap;
    private String previewKey;
    private String cachedFrontRaw;
    private FrontLabel cachedFront;
    private byte[] cachedFrontPdf;
    private boolean frontDialogPending;
    private AlertDialog activeDialog;
    private Runnable pendingBtAction;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final long EXIT_CONFIRM_MS = 1000L;
    private static final long EXIT_FADE_MS = 350L;
    private static final String EXIT_MESSAGE = "뒤로가기 한번 더 하면 종료됩니다";
    private final Handler exitHandler = new Handler(Looper.getMainLooper());
    private TextView exitBanner;
    private long lastBackPressMs;
    private Object backCallback;
    private final Runnable fadeExitBanner = () -> {
        if (exitBanner == null) return;
        exitBanner.animate().cancel();
        exitBanner.animate().alpha(0f).setDuration(EXIT_FADE_MS)
            .withEndAction(() -> { if (exitBanner != null) exitBanner.setVisibility(View.GONE); })
            .start();
    };
    private int labelExportFormat;
    private int exportWidth, exportHeight, imageFormat;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.window.OnBackInvokedCallback callback = this::handleBackPress;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            backCallback = callback;
        }
        if (state != null) {
            creating = state.getBoolean("creating"); draft = state.getString("draft", "");
            selected = state.getInt("selected"); rendered = state.getInt("rendered");
            generated = state.getString("generated", ""); result = state.getString("result", "");
            resultType = state.getString("type", "");
            exportWidth = state.getInt("width"); exportHeight = state.getInt("height");
            imageFormat = state.getInt("imageFormat"); labelExportFormat = state.getInt("labelFormat");
        }
        initLayout();
        renderTab(false);
    }

    @Override protected void onResume() {
        super.onResume();
        updatePrinterStatus();
    }

    private void updatePrinterStatus() {
        UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);
        if (printerStatus != null) printerStatus.setText(UsbPrintJob.connectionStatus(this, printer));
        if (refreshPrinterButton != null) refreshPrinterButton.setContentDescription(printer.shortName + " 연결 상태 갱신");
    }

    private void withBluetoothPermission(Runnable action) {
        if (UsbPrintJob.hasBluetoothPermission(this)) {
            action.run();
            return;
        }
        pendingBtAction = action;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT_PERMISSION);
        }
    }

    private void choosePrinter() {
        UsbPrintJob.Printer[] printers = UsbPrintJob.Printer.values();
        String[] labels = new String[printers.length];
        for (int i = 0; i < printers.length; i++) labels[i] = printers[i].displayName;
        int current = UsbPrintJob.selectedPrinter(this).ordinal();
        showDialog(new AlertDialog.Builder(this)
            .setTitle("프린터 선택")
            .setSingleChoiceItems(labels, current, (dialog, choice) -> {
                dialog.dismiss();
                if (choice != current) {
                    capture();
                    UsbPrintJob.Printer next = printers[choice];
                    UsbPrintJob.setSelectedPrinter(this, next);
                    updatePrinterStatus();
                    renderTab(false);
                    if (next == UsbPrintJob.Printer.ZT411_BT) {
                        withBluetoothPermission(() -> {
                            updatePrinterStatus();
                            if (UsbPrintJob.savedBtAddress(this).isEmpty()) chooseBluetoothDevice();
                        });
                    }
                }
            })
            .setNegativeButton("취소", null).create());
    }

    private void chooseBluetoothDevice() {
        withBluetoothPermission(() -> {
            List<UsbPrintJob.BtDeviceInfo> devices = UsbPrintJob.bondedBluetoothDevices(this);
            if (devices.isEmpty()) {
                toast("블루투스가 켜져 있는지 확인하고, 휴대폰 설정에서 ZT411을 먼저 페어링해 주세요.");
                updatePrinterStatus();
                return;
            }
            String savedAddr = UsbPrintJob.savedBtAddress(this);
            String[] items = new String[devices.size()];
            int checked = -1;
            for (int i = 0; i < devices.size(); i++) {
                UsbPrintJob.BtDeviceInfo d = devices.get(i);
                items[i] = (d.likelyZebra ? "[프린터] " : "") + d.name + "\n" + d.address;
                if (savedAddr.equalsIgnoreCase(d.address)) checked = i;
            }
            showDialog(new AlertDialog.Builder(this)
                .setTitle("ZT411 블루투스 기기 선택")
                .setSingleChoiceItems(items, checked, (dialog, which) -> {
                    UsbPrintJob.BtDeviceInfo picked = devices.get(which);
                    UsbPrintJob.saveBtDevice(this, picked.name, picked.address);
                    dialog.dismiss();
                    updatePrinterStatus();
                    toast("ZT411 블루투스 기기 선택됨 · " + picked.name);
                })
                .setNegativeButton("취소", null).create());
        });
    }

    private void zt411LabelDialog() {
        ZebraZpl.LabelSpec current = UsbPrintJob.zt411LabelSpec(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(4), dp(24), 0);
        EditText widthField = dimension(panel, "용지 가로 (mm)", current.widthMm);
        EditText paperHeightField = dimension(panel, "용지 세로 (mm)", current.paperHeightMm);
        EditText leftField = dimension(panel, "인쇄 시작 가로 (mm)", current.leftMm);
        EditText rightField = dimension(panel, "인쇄 끝 가로 (mm)", current.rightMm);
        CheckBox rotateBox = new CheckBox(this);
        rotateBox.setText("90° 시계방향 회전 (세로 출력)");
        rotateBox.setChecked(current.rotate90);
        add(panel, rotateBox, 10);
        add(panel, label("DPI는 USB/블루투스 연결 시 프린터에서 자동 감지됩니다.", 14, muted, false), 6);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("ZT411 라벨 크기")
            .setView(scroll)
            .setNeutralButton("기본값", null)
            .setNegativeButton("취소", null)
            .setPositiveButton("저장", null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            widthField.setText(Integer.toString(ZebraZpl.DEFAULT_WIDTH_MM));
            paperHeightField.setText(Integer.toString(ZebraZpl.DEFAULT_PAPER_HEIGHT_MM));
            leftField.setText(Integer.toString(ZebraZpl.DEFAULT_LEFT_MM));
            rightField.setText(Integer.toString(ZebraZpl.DEFAULT_RIGHT_MM));
            rotateBox.setChecked(ZebraZpl.DEFAULT_ROTATE_90);
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            ZebraZpl.LabelSpec spec = parseZt411Spec(widthField, paperHeightField, leftField, rightField, rotateBox.isChecked());
            if (spec == null) return;
            UsbPrintJob.saveZt411LabelSpec(this, spec);
            dialog.dismiss();
            toast("ZT411 라벨 크기 저장됨 · " + spec.summary());
        });
    }

    private ZebraZpl.LabelSpec parseZt411Spec(EditText widthField, EditText paperHeightField,
                                              EditText leftField, EditText rightField, boolean rotate90) {
        int w, ph, left, right;
        try { w = Integer.parseInt(widthField.getText().toString().trim()); }
        catch (NumberFormatException e) { widthField.setError("정수 mm로 입력해 주세요."); return null; }
        try { ph = Integer.parseInt(paperHeightField.getText().toString().trim()); }
        catch (NumberFormatException e) { paperHeightField.setError("정수 mm로 입력해 주세요."); return null; }
        try { left = Integer.parseInt(leftField.getText().toString().trim()); }
        catch (NumberFormatException e) { leftField.setError("정수 mm로 입력해 주세요."); return null; }
        try { right = Integer.parseInt(rightField.getText().toString().trim()); }
        catch (NumberFormatException e) { rightField.setError("정수 mm로 입력해 주세요."); return null; }
        try {
            return new ZebraZpl.LabelSpec(w, ph, left, right, rotate90);
        } catch (Symbol.InputError e) {
            toast(e.getMessage());
            return null;
        }
    }

    private void startZebraDiagnostic() {
        UsbPrintJob.Printer current = UsbPrintJob.selectedPrinter(this);
        if (current.isZebra()) {
            runZebraDiagnosticFor(current);
            return;
        }
        String[] modes = {UsbPrintJob.Printer.ZT411.displayName, UsbPrintJob.Printer.ZT411_BT.displayName};
        showDialog(new AlertDialog.Builder(this)
            .setTitle("ZT411 진단 방식 선택")
            .setItems(modes, (d, which) -> runZebraDiagnosticFor(which == 0
                ? UsbPrintJob.Printer.ZT411 : UsbPrintJob.Printer.ZT411_BT))
            .setNegativeButton("취소", null).create());
    }

    private void runZebraDiagnosticFor(UsbPrintJob.Printer target) {
        final ZebraZpl.LabelSpec spec = UsbPrintJob.zt411LabelSpec(this);
        Runnable run = () -> {
            try {
                UsbPrintJob.diagnoseZebra(this, target, spec, report -> {
                    if (isFinishing() || isDestroyed()) return;
                    TextView tv = label(report, 13, ink, false);
                    tv.setTypeface(Typeface.MONOSPACE);
                    tv.setTextIsSelectable(true);
                    tv.setPadding(dp(20), dp(12), dp(20), dp(8));
                    ScrollView scroll = new ScrollView(this);
                    scroll.addView(tv);
                    showDialog(new AlertDialog.Builder(this)
                        .setTitle(target.shortName + " 진단 결과")
                        .setView(scroll)
                        .setNeutralButton("복사", (d, w) -> {
                            ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                                .setPrimaryClip(ClipData.newPlainText("ZT411 진단", report));
                            toast("진단 결과를 복사했습니다.");
                        })
                        .setPositiveButton("닫기", null).create());
                });
            } catch (IOException e) {
                toast(e.getMessage());
            }
        };
        if (target.bluetooth) withBluetoothPermission(run);
        else run.run();
    }

    private String appVersionSummary() {
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            String name = info.versionName != null ? info.versionName : "?";
            long code = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? info.getLongVersionCode() : info.versionCode;
            return "v" + name + " (" + code + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "버전 확인 불가";
        }
    }

    @SuppressWarnings("deprecation")
    private String appSigningFingerprint() {
        try {
            android.content.pm.Signature[] sigs;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(
                    getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                sigs = info.signingInfo != null ? info.signingInfo.getApkContentsSigners() : null;
            } else {
                android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(
                    getPackageName(), PackageManager.GET_SIGNATURES);
                sigs = info.signatures;
            }
            if (sigs == null || sigs.length == 0) return "-";
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < digest.length; i++) {
                sb.append(String.format(java.util.Locale.ROOT, "%02X", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "-";
        }
    }

    private void showAppInfoDialog() {
        String detail = "앱 이름: 코드포켓\n"
            + "버전: " + appVersionSummary() + "\n"
            + "패키지: " + getPackageName() + "\n"
            + "서명(SHA-256): " + appSigningFingerprint() + "...";
        TextView tv = label(detail, 15, ink, false);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(24), dp(14), dp(24), dp(8));
        showDialog(new AlertDialog.Builder(this)
            .setTitle("앱 정보")
            .setView(tv)
            .setNeutralButton("업데이트 확인", (d, w) -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/6k5duh/barcode-read-creat-print/releases/latest")));
                } catch (ActivityNotFoundException e) {
                    toast("브라우저를 열 수 없습니다.");
                }
            })
            .setPositiveButton("닫기", null).create());
    }

    @Override protected void onDestroy() {
        clearExitBanner();
        if (activeDialog != null && activeDialog.isShowing()) activeDialog.dismiss();
        activeDialog = null;
        worker.shutdownNow();
        if (previewView != null) { previewView.setImageDrawable(null); previewView = null; }
        if (previewBitmap != null) { previewBitmap.recycle(); previewBitmap = null; previewKey = null; }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                (android.window.OnBackInvokedCallback) backCallback);
            backCallback = null;
        }
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        handleBackPress();
    }

    private void handleBackPress() {
        long now = SystemClock.elapsedRealtime();
        if (lastBackPressMs != 0 && now - lastBackPressMs <= EXIT_CONFIRM_MS) {
            clearExitBanner();
            finish();
            return;
        }
        lastBackPressMs = now;
        showExitBanner();
    }

    private void showExitBanner() {
        if (exitBanner == null) return;
        exitHandler.removeCallbacks(fadeExitBanner);
        exitBanner.animate().cancel();
        exitBanner.setAlpha(1f);
        exitBanner.setVisibility(View.VISIBLE);
        exitBanner.announceForAccessibility(EXIT_MESSAGE);
        exitHandler.postDelayed(fadeExitBanner, EXIT_CONFIRM_MS);
    }

    private void clearExitBanner() {
        exitHandler.removeCallbacks(fadeExitBanner);
        lastBackPressMs = 0;
        if (exitBanner != null) {
            exitBanner.animate().cancel();
            exitBanner.setAlpha(0f);
            exitBanner.setVisibility(View.GONE);
        }
    }

    private void capture() {
        if (input != null) { draft = input.getText().toString(); selected = spinner.getSelectedItemPosition(); }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        capture(); super.onSaveInstanceState(state); state.putInt("labelFormat", labelExportFormat);
        state.putInt("width", exportWidth); state.putInt("height", exportHeight); state.putInt("imageFormat", imageFormat);
        state.putBoolean("creating", creating); state.putString("draft", draft); state.putString("generated", generated);
        state.putInt("selected", selected); state.putInt("rendered", rendered); state.putString("result", result); state.putString("type", resultType);
    }

    private int dp(int n) { return (int) (n * getResources().getDisplayMetrics().density + .5f); }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(radius)); return g;
    }

    private TextView label(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private void styleButton(Button b, boolean primary) {
        b.setTextColor(primary ? paper : ink);
        b.setBackground(shape(primary ? ink : secondaryButton, 14));
    }

    private Button button(String s, boolean primary, View.OnClickListener click) {
        Button b = new Button(this); b.setText(s); b.setTextSize(16);
        styleButton(b, primary);
        b.setMinHeight(dp(50)); b.setOnClickListener(click); return b;
    }

    private void add(LinearLayout p, View v, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(gap); p.addView(v, lp);
    }

    private void showDialog(AlertDialog dialog) {
        if (activeDialog != null && activeDialog.isShowing()) activeDialog.dismiss();
        activeDialog = dialog;
        dialog.show();
    }

    private void submitWorker(Runnable task) {
        try { worker.execute(task); }
        catch (RejectedExecutionException ignored) {}
    }

    private void tab(boolean create) {
        if (creating == create) return;
        capture(); creating = create; renderTab(true);
    }

    private void initLayout() {
        FrameLayout frame = new FrameLayout(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(paper);
        scrollView = new ScrollView(this);
        root.addView(scrollView, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(24), dp(24), dp(24), dp(32));
        container.setFocusableInTouchMode(true);
        scrollView.addView(container);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(label("코드포켓", 30, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton settings = new ImageButton(this);
        settings.setImageResource(R.drawable.ic_settings);
        settings.setScaleType(ImageView.ScaleType.CENTER);
        settings.setColorFilter(ink);
        settings.setContentDescription("설정");
        settings.setTooltipText("설정");
        android.util.TypedValue ripple = new android.util.TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)) {
            settings.setBackgroundResource(ripple.resourceId);
        }
        settings.setOnClickListener(v -> {
            UsbPrintJob.Printer current = UsbPrintJob.selectedPrinter(this);
            ZebraZpl.LabelSpec spec = UsbPrintJob.zt411LabelSpec(this);
            String btName = UsbPrintJob.savedBtName(this);
            String[] items = {
                "화면 모드",
                "프린터 선택 · " + current.shortName,
                "ZT411 블루투스 기기 · " + (btName.isEmpty() ? "미선택" : btName),
                "ZT411 라벨 크기 · " + spec.widthMm + "×" + spec.paperHeightMm + " (가로 " + spec.leftMm + "~" + spec.rightMm + "mm)",
                "ZT411 테스트 출력 · 연결 진단",
                "앱 정보 · " + appVersionSummary()
            };
            showDialog(new AlertDialog.Builder(this)
                .setTitle("설정")
                .setItems(items, (dialog, which) -> {
                    if (which == 0) chooseTheme();
                    else if (which == 1) choosePrinter();
                    else if (which == 2) chooseBluetoothDevice();
                    else if (which == 3) zt411LabelDialog();
                    else if (which == 4) startZebraDiagnostic();
                    else showAppInfoDialog();
                })
                .setNegativeButton("닫기", null).create());
        });
        header.addView(settings, new LinearLayout.LayoutParams(dp(48), dp(48)));
        add(container, header, 0);

        LinearLayout tabs = new LinearLayout(this);
        add(container, tabs, 22);
        readTab = button("코드 읽기", !creating, v -> tab(false));
        tabs.addView(readTab, new LinearLayout.LayoutParams(0, -2, 1));
        createTab = button("코드 만들기", creating, v -> tab(true));
        LinearLayout.LayoutParams createLp = new LinearLayout.LayoutParams(0, -2, 1);
        createLp.leftMargin = dp(8);
        tabs.addView(createTab, createLp);

        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        add(container, body, 0);

        LinearLayout printerRow = new LinearLayout(this);
        printerRow.setGravity(Gravity.CENTER_VERTICAL);
        printerStatus = label("", 16, ink, false);
        printerStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        printerRow.addView(printerStatus, new LinearLayout.LayoutParams(0, -2, 1));
        refreshPrinterButton = button("갱신", false, v -> {
            if (UsbPrintJob.selectedPrinter(this).bluetooth && !UsbPrintJob.hasBluetoothPermission(this)) {
                withBluetoothPermission(this::updatePrinterStatus);
            } else {
                updatePrinterStatus();
            }
        });
        printerRow.addView(refreshPrinterButton);
        updatePrinterStatus();
        printerRow.setPadding(dp(24), dp(6), dp(24), dp(6));
        root.addView(printerRow, new LinearLayout.LayoutParams(-1, -2));
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        exitBanner = label(EXIT_MESSAGE, 15, paper, true);
        exitBanner.setBackground(shape(ink, 24));
        exitBanner.setPadding(dp(20), dp(12), dp(20), dp(12));
        exitBanner.setElevation(dp(6));
        exitBanner.setGravity(Gravity.CENTER);
        exitBanner.setClickable(false);
        exitBanner.setFocusable(false);
        exitBanner.setAlpha(0f);
        exitBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams bannerParams = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bannerParams.setMargins(dp(24), 0, dp(24), dp(76));
        frame.addView(exitBanner, bannerParams);
        setContentView(frame);
    }

    private void renderTab(boolean resetScroll) {
        clearExitBanner();
        styleButton(readTab, !creating);
        readTab.setSelected(!creating);
        styleButton(createTab, creating);
        createTab.setSelected(creating);
        if (previewView != null) { previewView.setImageDrawable(null); previewView = null; }
        input = null;
        spinner = null;
        body.removeAllViews();
        if (creating) generator(); else reader();
        if (resetScroll && scrollView != null) scrollView.scrollTo(0, 0);
    }

    private void reader() {
        add(body, label("카메라로 읽기", 24, ink, true), 32);
        add(body, label("QR 코드나 바코드 전체가 화면에 들어오도록 맞춰 주세요.", 16, muted, false), 8);
        Switch only = new Switch(this);
        only.setText("Data Matrix만 읽기");
        only.setChecked(getPreferences(MODE_PRIVATE).getBoolean("matrixOnly", false));
        only.setOnCheckedChangeListener((v, checked) -> getPreferences(MODE_PRIVATE).edit().putBoolean("matrixOnly", checked).apply());
        add(body, only, 12);
        Switch extended = new Switch(this); extended.setText("Code 39를 Full ASCII로 해석");
        extended.setChecked(getPreferences(MODE_PRIVATE).getBoolean("extended39", false));
        extended.setOnCheckedChangeListener((v, checked) -> getPreferences(MODE_PRIVATE).edit().putBoolean("extended39", checked).apply());
        add(body, extended, 4);
        add(body, button("스캔 시작", true, v -> {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scan();
            else requestPermissions(new String[]{Manifest.permission.CAMERA}, 10);
        }), 20);
        add(body, button("스캔 기록", false, v -> startActivity(new Intent(this, HistoryActivity.class))), 10);
        if (!result.isEmpty()) {
            add(body, label("읽은 결과 · " + resultType, 18, ink, true), 30);
            TextView value = label(result.replace((char) 29, '␝').replace((char) 30, '␞').replace((char) 4, '␄'), 19, ink, false);
            value.setTextIsSelectable(true); add(body, value, 12);
            QrLink link = QrLink.from(resultType, result);
            if (link != null) add(body, button(link.label, true, v -> link.open(this)), 12);
            UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);
            add(body, button("전면 라벨 출력 · " + printer.shortName, true, v -> printFrontLabel()), 12);
            add(body, button("전면 바코드 제작", true, v -> frontLabelDialog()), 12);
            int match = -1;
            for (int i = 0; i < TYPES.length; i++) if (TYPES[i].name().equals(resultType)) match = i;
            if (Extended39.SCAN_FORMAT.equals(resultType)) match = FULL_39;
            final int target = Math.max(0, match);
            add(body, button(match < 0 ? "읽은 값으로 QR 코드 만들기" : "같은 형식으로 다시 만들기", true, v -> {
                creating = true; draft = result; selected = target;
                generated = ""; symbol = null;
                try { generate(); renderTab(true); }
                catch (IllegalArgumentException | WriterException e) { renderTab(true); if (input != null) input.setError(errorMessage(e)); }
            }), 16);
            add(body, button("결과 복사", false, v -> {
                ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("코드", result));
                toast("결과를 복사했습니다.");
            }), 16);
        }
    }

    private FrontLabel resolveFrontLabel(String raw) {
        if (raw.equals(cachedFrontRaw) && cachedFront != null) return cachedFront;
        FrontLabel parsed = new FrontLabel(raw);
        cachedFrontRaw = raw;
        cachedFront = parsed;
        cachedFrontPdf = null;
        return parsed;
    }

    private Bitmap labelPreview(byte[] pdf) throws IOException {
        return PrintJobs.renderBrotherPdf(this, pdf, false);
    }

    private void printFrontLabel() {
        final FrontLabel front;
        try { front = resolveFrontLabel(result); }
        catch (IllegalArgumentException e) { toast(e.getMessage()); return; }
        final UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);
        final Context appContext = getApplicationContext();
        Runnable run = () -> {
            try {
                if (printer.isZebra()) {
                    final ZebraZpl.LabelSpec spec = UsbPrintJob.zt411LabelSpec(this);
                    UsbPrintJob.start(MainActivity.this, printer, dpi -> PrintJobs.zebraFrontLabel(appContext, front, spec, dpi));
                } else {
                    UsbPrintJob.start(MainActivity.this, printer, dpi -> PrintJobs.brotherFrontLabel(appContext, front));
                }
            } catch (IOException e) {
                toast(e.getMessage());
            }
        };
        if (printer.bluetooth) withBluetoothPermission(run);
        else run.run();
    }

    private void frontLabelDialog() {
        if (frontDialogPending) return;
        final String raw = result;
        final FrontLabel front;
        try { front = resolveFrontLabel(raw); }
        catch (IllegalArgumentException e) { toast(e.getMessage()); return; }
        final UsbPrintJob.Printer currentPrinter = UsbPrintJob.selectedPrinter(this);
        final boolean zebraFormat = currentPrinter.isZebra();
        frontDialogPending = true;
        final byte[] existingPdf = (!zebraFormat && raw.equals(cachedFrontRaw)) ? cachedFrontPdf : null;
        submitWorker(() -> {
            Bitmap renderedPreview = null;
            try {
                final byte[] brotherPdf;
                if (zebraFormat) {
                    brotherPdf = null;
                    int previewW = Math.round(PrintJobs.ZEBRA_FRONT_WIDTH_MM * 24f);
                    int previewH = Math.round(PrintJobs.ZEBRA_FRONT_HEIGHT_MM * 24f);
                    renderedPreview = PrintJobs.renderZebraFrontLabel(front, previewW, previewH, 24f * 25.4f);
                } else {
                    brotherPdf = existingPdf != null ? existingPdf : front.pdf();
                    renderedPreview = labelPreview(brotherPdf);
                }
                final Bitmap preview = renderedPreview;
                renderedPreview = null;
                runOnUiThread(() -> {
                    frontDialogPending = false;
                    if (isFinishing() || isDestroyed()) { preview.recycle(); return; }
                    if (!zebraFormat && raw.equals(cachedFrontRaw)) cachedFrontPdf = brotherPdf;
                    LinearLayout panel = new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL); panel.setPadding(dp(16), dp(10), dp(16), 0);
                    ImageView view = new ImageView(this); view.setAdjustViewBounds(true); view.setImageBitmap(preview);
                    view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                        @Override public void onViewAttachedToWindow(View v) {}
                        @Override public void onViewDetachedFromWindow(View v) {
                            view.setImageDrawable(null);
                            if (!preview.isRecycled()) preview.recycle();
                        }
                    });
                    view.setContentDescription(front.serial + " " + front.direction + " " + front.color); add(panel, view, 0);
                    String sizeNote = zebraFormat
                        ? "ZT411 전용 41 × 34 mm · " + currentPrinter.shortName + " " + UsbPrintJob.zt411LabelSpec(this).summary()
                        : "PT-D600 테이프 폭 24 mm · 길이 41 mm";
                    add(panel, label(sizeNote, 16, ink, true), 10);
                    add(panel, label("실물 크기로 인쇄하려면 PDF를 선택하고 배율을 100%로 설정하세요.", 14, muted, false), 4);
                    Spinner files = new Spinner(this);
                    String[] types = {"PDF (실물 크기)", "PNG", "JPG"};
                    files.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, types));
                    files.setSelection(labelExportFormat); files.setContentDescription("저장 형식"); add(panel, files, 8);
                    ScrollView scroll = new ScrollView(this); scroll.addView(panel);
                    String fileSizeTag = zebraFormat ? "-41x34mm" : "-41x24mm";
                    showDialog(new AlertDialog.Builder(this).setTitle("전면 바코드 미리보기").setView(scroll).setNegativeButton("닫기", null)
                        .setNeutralButton(currentPrinter.bluetooth ? "BT 출력" : "USB 출력", (d, w) -> printFrontLabel())
                        .setPositiveButton("저장", (d, w) -> {
                            labelExportFormat = files.getSelectedItemPosition();
                            String[] mime = {"application/pdf", "image/png", "image/jpeg"};
                            String[] extension = {".pdf", ".png", ".jpg"};
                            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType(mime[labelExportFormat]).putExtra(Intent.EXTRA_TITLE, front.serial.replace('/', '-') + fileSizeTag + extension[labelExportFormat]), 13);
                        }).create());
                });
            } catch (IllegalArgumentException e) {
                final String msg = e.getMessage();
                runOnUiThread(() -> { frontDialogPending = false; if (!isFinishing() && !isDestroyed()) toast(msg); });
            } catch (Exception e) {
                runOnUiThread(() -> { frontDialogPending = false; if (!isFinishing() && !isDestroyed()) toast("라벨을 만들 수 없습니다. 스캔 원문을 확인해 주세요."); });
            } finally { if (renderedPreview != null) renderedPreview.recycle(); }
        });
    }

    private void saveFrontLabel(Uri uri) {
        final String raw = result;
        final int format = labelExportFormat;
        final boolean zebraFormat = UsbPrintJob.selectedPrinter(this).isZebra();
        final FrontLabel cached = raw.equals(cachedFrontRaw) ? cachedFront : null;
        final byte[] cachedPdf = (!zebraFormat && raw.equals(cachedFrontRaw)) ? cachedFrontPdf : null;
        submitWorker(() -> {
            Bitmap image = null;
            try {
                FrontLabel front = cached != null ? cached : new FrontLabel(raw);
                byte[] pdf;
                if (zebraFormat) {
                    pdf = format == 0 ? PrintJobs.zebraFrontLabelPdf(front) : null;
                    if (format != 0) {
                        int outW = Math.round(PrintJobs.ZEBRA_FRONT_WIDTH_MM * 24f);
                        int outH = Math.round(PrintJobs.ZEBRA_FRONT_HEIGHT_MM * 24f);
                        image = PrintJobs.renderZebraFrontLabel(front, outW, outH, 24f * 25.4f);
                    }
                } else {
                    pdf = cachedPdf != null ? cachedPdf : front.pdf();
                    if (format != 0) image = labelPreview(pdf);
                }
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException();
                    if (format == 0) out.write(pdf);
                    else if (!image.compress(format == 1 ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 100, out))
                        throw new IOException();
                }
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast("전면 라벨을 저장했습니다."); });
            } catch (Exception e) {
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast("전면 라벨을 저장하지 못했습니다."); });
            } finally { if (image != null) image.recycle(); }
        });
    }

    private void scan() {
        startActivityForResult(new Intent(this, ScanActivity.class)
            .putExtra("extended39", getPreferences(MODE_PRIVATE).getBoolean("extended39", false))
            .putExtra("matrixOnly", getPreferences(MODE_PRIVATE).getBoolean("matrixOnly", false)), 11);
    }

    @Override public void onRequestPermissionsResult(int id, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(id, permissions, grants);
        if (id == 10 && grants.length > 0) {
            if (grants[0] == PackageManager.PERMISSION_GRANTED) scan();
            else toast("스캔하려면 설정에서 카메라 권한을 허용해 주세요.");
        }
        if (id == REQ_BT_PERMISSION) {
            Runnable action = pendingBtAction;
            pendingBtAction = null;
            updatePrinterStatus();
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) {
                if (action != null) action.run();
            } else {
                toast("블루투스 프린터를 사용하려면 근처 기기(블루투스) 권한을 허용해 주세요.");
            }
        }
    }

    private void refreshPreviewBitmap() {
        String cap = caption();
        String key = rendered + "\0" + generated + "\0" + cap;
        if (previewBitmap == null || previewBitmap.isRecycled() || !key.equals(previewKey)) {
            Bitmap next = draw(symbol, Math.max(symbol.minWidth(), symbol.linear ? 1200 : 768), symbol.linear ? 320 : 768, cap);
            Bitmap old = previewBitmap;
            previewBitmap = next;
            previewKey = key;
            if (previewView != null) previewView.setImageBitmap(next);
            if (old != null && !old.isRecycled()) old.recycle();
        } else if (previewView != null) {
            previewView.setImageBitmap(previewBitmap);
        }
    }

    private void generator() {
        add(body, label("코드 형식", 17, ink, true), 26);
        spinner = new Spinner(this);
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, FORMATS);
        spinner.setAdapter(a); spinner.setSelection(selected); spinner.setMinimumHeight(dp(48)); add(body, spinner, 2);
        add(body, label("내용", 17, ink, true), 12); input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setHint("텍스트, 주소 또는 숫자 입력"); input.setText(draft); input.setMaxLines(5);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(8192)});
        add(body, input, 4);
        add(body, button("코드 생성", true, v -> {
            capture();
            try {
                generate();
                ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(input.getWindowToken(), 0);
                renderTab(false);
            } catch (IllegalArgumentException | WriterException e) {
                input.setError(errorMessage(e));
            }
        }), 14);
        if (!generated.isEmpty()) {
            if (symbol == null) try { symbol = makeSymbol(generated, rendered); } catch (Exception e) { return; }
            add(body, label("생성 결과 · " + FORMATS[rendered], 18, ink, true), 26);
            previewView = new ImageView(this);
            previewView.setAdjustViewBounds(true);
            previewView.setMaxHeight(dp(symbol.linear ? 160 : 300));
            previewView.setContentDescription("생성된 " + FORMATS[rendered]);
            refreshPreviewBitmap();
            add(body, previewView, 12);
            if (is39(rendered)) {
                CheckBox show = new CheckBox(this); show.setText("하단에 텍스트 표시");
                show.setChecked(getPreferences(MODE_PRIVATE).getBoolean("caption39", false));
                show.setOnCheckedChangeListener((v, on) -> {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("caption39", on).apply();
                    refreshPreviewBitmap();
                });
                add(body, show, 8);
            }
            UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);
            String printBtnText = printer.isZebra()
                ? printer.shortName + " 출력 · 라벨 설정"
                : "PT-D600 출력 · 길이 설정";
            add(body, button(printBtnText, true, v -> printGeneratedDialog()), 12);
            add(body, button("이미지 저장", false, v -> exportDialog()), 12);
        }
    }

    private static boolean is39(int index) { return index == 4 || index == FULL_39; }

    private static Symbol makeSymbol(String content, int index) throws WriterException {
        if (index == FULL_39) return Symbol.create(Extended39.encode(content), BarcodeFormat.CODE_39);
        return Symbol.create(content, TYPES[index]);
    }

    private String caption() {
        if (!is39(rendered) || !getPreferences(MODE_PRIVATE).getBoolean("caption39", false)) return "";
        return PrintJobs.visibleCaption(generated);
    }

    private void printGeneratedDialog() {
        final Symbol target = symbol;
        if (target == null) return;
        UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);
        if (printer.isZebra()) {
            printGeneratedZebraDialog(target, printer);
            return;
        }
        LinearLayout panel = new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL); panel.setPadding(dp(24), 0, dp(24), 0);
        int minimum = D600Raster.minLength(target);
        EditText length = dimension(panel, "라벨 길이 (mm)", Math.max(minimum, UsbPrintJob.ptD600LengthMm(this)));
        add(panel, label("24 mm 테이프 · " + minimum + "~999 mm", 14, muted, false), 4);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(FORMATS[rendered] + " 출력 · PT-D600").setView(panel)
            .setNegativeButton("취소", null).setPositiveButton("출력", null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int mm;
            try { mm = Integer.parseInt(length.getText().toString()); }
            catch (NumberFormatException e) { length.setError("길이를 정수 mm로 입력해 주세요."); return; }
            try { D600Raster.validateLength(target, mm); }
            catch (Symbol.InputError e) { length.setError(e.getMessage()); return; }
            final String text = caption();
            UsbPrintJob.savePtD600LengthMm(this, mm);
            dialog.dismiss();
            try {
                UsbPrintJob.start(MainActivity.this, UsbPrintJob.Printer.PT_D600,
                    dpi -> PrintJobs.brotherSymbol(target, mm, text));
            } catch (IOException e) {
                toast(e.getMessage());
            }
        });
    }

    private void printGeneratedZebraDialog(Symbol target, UsbPrintJob.Printer printer) {
        ZebraZpl.LabelSpec current = UsbPrintJob.zt411LabelSpec(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(4), dp(24), 0);
        EditText widthField = dimension(panel, "용지 가로 (mm)", current.widthMm);
        EditText paperHeightField = dimension(panel, "용지 세로 (mm)", current.paperHeightMm);
        EditText leftField = dimension(panel, "인쇄 시작 가로 (mm)", current.leftMm);
        EditText rightField = dimension(panel, "인쇄 끝 가로 (mm)", current.rightMm);
        CheckBox rotateBox = new CheckBox(this);
        rotateBox.setText("90° 시계방향 회전 (세로 출력)");
        rotateBox.setChecked(current.rotate90);
        add(panel, rotateBox, 10);
        add(panel, label("DPI는 " + (printer.bluetooth ? "블루투스" : "USB") + " 연결 시 자동 감지됩니다.", 14, muted, false), 6);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(FORMATS[rendered] + " 출력 · " + printer.shortName)
            .setView(scroll)
            .setNegativeButton("취소", null)
            .setPositiveButton("출력", null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            final ZebraZpl.LabelSpec spec = parseZt411Spec(widthField, paperHeightField, leftField, rightField, rotateBox.isChecked());
            if (spec == null) return;
            final String text = caption();
            UsbPrintJob.saveZt411LabelSpec(this, spec);
            dialog.dismiss();
            Runnable run = () -> {
                try {
                    UsbPrintJob.start(MainActivity.this, printer,
                        dpi -> PrintJobs.zebraSymbol(target, spec, text, dpi));
                } catch (IOException e) {
                    toast(e.getMessage());
                }
            };
            if (printer.bluetooth) withBluetoothPermission(run);
            else run.run();
        });
    }

    private String errorMessage(Exception e) {
        if (e instanceof Symbol.InputError) return e.getMessage();
        if (selected == 2) return "숫자 12자리 또는 검사 숫자가 맞는 13자리를 입력해 주세요.";
        return "이 형식으로 만들 수 없습니다. 문자 종류와 길이를 확인해 주세요.";
    }

    private void generate() throws WriterException {
        Symbol next = makeSymbol(draft, selected);
        if (next.minWidth() > 4096) throw new Symbol.InputError("내용이 너무 깁니다. 길이를 줄여 주세요.");
        symbol = next; generated = draft; rendered = selected;
        exportWidth = Math.max(next.minWidth(), next.linear ? 1200 : 768);
        exportHeight = next.linear ? 360 : 768;
    }

    private static Bitmap draw(Symbol code, int width, int height, String caption) {
        Symbol.Layout layout = code.fit(width, height);
        int band = caption.isEmpty() ? 0 : PrintJobs.captionBand(height);
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565);
        int mw = code.modules.getWidth(), mh = code.modules.getHeight();
        if (code.linear) {
            Canvas canvas = new Canvas(image);
            canvas.drawColor(Color.WHITE);
            Paint ink = new Paint(); ink.setColor(Color.BLACK); ink.setAntiAlias(false);
            int top = layout.top, bottom = top + layout.sy - band;
            for (int x = 0; x < mw; ) {
                if (!code.modules.get(x, 0)) { x++; continue; }
                int start = x++;
                while (x < mw && code.modules.get(x, 0)) x++;
                canvas.drawRect(layout.left + start * layout.sx, top, layout.left + x * layout.sx, bottom, ink);
            }
        } else {
            image.eraseColor(Color.WHITE);
            int sy = layout.sy, sx = layout.sx, left = layout.left;
            int[] strip = new int[width * sy];
            for (int y = 0; y < mh; y++) {
                Arrays.fill(strip, 0, width, Color.WHITE);
                boolean hasBlack = false;
                for (int x = 0; x < mw; ) {
                    if (!code.modules.get(x, y)) { x++; continue; }
                    int start = x++;
                    while (x < mw && code.modules.get(x, y)) x++;
                    Arrays.fill(strip, left + start * sx, left + x * sx, Color.BLACK);
                    hasBlack = true;
                }
                if (hasBlack) {
                    for (int dy = 1; dy < sy; dy++) {
                        System.arraycopy(strip, 0, strip, dy * width, width);
                    }
                    image.setPixels(strip, 0, width, 0, layout.top + y * sy, width, sy);
                }
            }
        }
        if (band > 0) PrintJobs.drawCaption(image, caption, band);
        return image;
    }

    private EditText dimension(LinearLayout panel, String name, int value) {
        add(panel, label(name, 16, ink, true), 12);
        EditText field = new EditText(this); field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setSingleLine(); field.setText(Integer.toString(value)); field.setSelectAllOnFocus(true);
        field.setContentDescription(name); add(panel, field, 0);
        return field;
    }

    private void exportDialog() {
        LinearLayout panel = new LinearLayout(this); panel.setOrientation(1); panel.setPadding(dp(24), dp(8), dp(24), 0);
        Spinner format = new Spinner(this);
        format.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"PNG", "JPG"}));
        format.setSelection(imageFormat); format.setContentDescription("파일 형식"); add(panel, format, 4);
        EditText width = dimension(panel, "가로 (px)", exportWidth);
        EditText height = dimension(panel, "세로 (px)", exportHeight);
        ScrollView scroll = new ScrollView(this); scroll.addView(panel);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("이미지 저장").setView(scroll)
            .setNegativeButton("취소", null).setPositiveButton("저장 위치 선택", null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int w, h;
            try { w = Integer.parseInt(width.getText().toString()); h = Integer.parseInt(height.getText().toString()); }
            catch (NumberFormatException e) { toast("가로와 세로를 픽셀 단위 숫자로 입력해 주세요."); return; }
            try { symbol.fit(w, h); } catch (IllegalArgumentException e) { toast(e.getMessage()); return; }
            exportWidth = w; exportHeight = h; imageFormat = format.getSelectedItemPosition();
            boolean jpg = imageFormat == 1;
            dialog.dismiss();
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(jpg ? "image/jpeg" : "image/png").putExtra(Intent.EXTRA_TITLE, jpg ? "codepocket.jpg" : "codepocket.png"), 12);
        });
    }

    @Override protected void onActivityResult(int req, int status, Intent data) {
        super.onActivityResult(req, status, data); if (status != RESULT_OK || data == null) return;
        if (req == 11) {
            result = data.getStringExtra("value");
            resultType = data.getStringExtra("format");
            cachedFrontRaw = null; cachedFront = null; cachedFrontPdf = null;
            if (!data.getBooleanExtra("historySaved", true)) {
                toast("스캔 기록을 저장하지 못했습니다. 휴대폰 저장 공간을 확인해 주세요.");
            }
            renderTab(false);
        }
        if (req == 13 && data.getData() != null) saveFrontLabel(data.getData());
        if (req == 12 && data.getData() != null) {
            final Uri uri = data.getData();
            final Symbol existing = symbol;
            final String content = generated;
            final int index = rendered;
            final String caption = caption();
            final int w = exportWidth, h = exportHeight;
            final boolean jpg = imageFormat == 1;
            submitWorker(() -> {
                Bitmap image = null;
                try {
                    Symbol target = existing != null ? existing : makeSymbol(content, index);
                    image = draw(target, w, h, caption);
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null || !image.compress(jpg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG, 100, out))
                            throw new IOException();
                    }
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast((jpg ? "JPG" : "PNG") + "를 저장했습니다. (" + w + " × " + h + " px)"); });
                } catch (Exception | OutOfMemoryError e) {
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast("저장하지 못했습니다. 크기나 저장 위치를 확인해 주세요."); });
                } finally { if (image != null) image.recycle(); }
            });
        }
    }

    private void toast(String s) { Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show(); }
}
