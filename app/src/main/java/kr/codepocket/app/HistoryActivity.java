package kr.codepocket.app;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import com.google.zxing.WriterException;
import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class HistoryActivity extends ThemedActivity {
    private static final int REQ_BT_PERMISSION = 14;
    private final Set<Long> selected = new HashSet<>();
    private final Set<Long> missingImages = Collections.synchronizedSet(new HashSet<>());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final LruCache<Long, Bitmap> thumbnailCache = new LruCache<Long, Bitmap>(
        Math.max(1024, Math.min(8 * 1024, (int) (Runtime.getRuntime().maxMemory() / 1024 / 8)))) {
        @Override protected int sizeOf(Long key, Bitmap value) { return Math.max(1, value.getByteCount() / 1024); }
    };
    private Button printButton, delete, refreshPrinterButton;
    private TextView empty, printerStatus;
    private ScanHistory history;
    private CursorAdapter adapter;
    private AlertDialog activeDialog;
    private Runnable pendingBtAction;
    private volatile boolean destroyed;
    private boolean deleting;
    private int thumbTargetPx;
    private final DateFormat clock = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);
    private final Date dateBuf = new Date();

    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private Button actionButton(String text, boolean primary, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(15);
        b.setTextColor(primary ? paper : ink);
        b.setBackground(shape(primary ? ink : secondaryButton, 14));
        b.setMinHeight(dp(46));
        b.setOnClickListener(click);
        return b;
    }

    private void add(LinearLayout parent, View view, int topGapDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(topGapDp);
        parent.addView(view, lp);
    }

    private EditText dimension(LinearLayout panel, String name, int value) {
        add(panel, label(name, 16, ink, true), 12);
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setSingleLine();
        field.setText(Integer.toString(value));
        field.setSelectAllOnFocus(true);
        field.setContentDescription(name);
        add(panel, field, 0);
        return field;
    }

    private void toast(String message) {
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        thumbTargetPx = Math.max(dp(88), dp(84));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), 0);
        root.setBackgroundColor(paper);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("스캔 기록"); title.setTextSize(25); title.setTextColor(ink);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button close = new Button(this);
        close.setText("닫기"); close.setOnClickListener(v -> finish());
        bar.addView(close);
        root.addView(bar);

        if (state != null && state.getLongArray("selection") != null)
            for (long id : state.getLongArray("selection")) selected.add(id);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        printButton = actionButton("선택 출력", true, v -> printSelected());
        actions.addView(printButton, new LinearLayout.LayoutParams(0, -2, 1));
        delete = actionButton("선택 삭제", false, v -> confirmDelete());
        LinearLayout.LayoutParams deleteLp = new LinearLayout.LayoutParams(0, -2, 1);
        deleteLp.leftMargin = dp(8);
        actions.addView(delete, deleteLp);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = dp(8);
        actionsLp.bottomMargin = dp(4);
        root.addView(actions, actionsLp);
        updateSelectionButtons();

        FrameLayout content = new FrameLayout(this);
        ListView list = new ListView(this);
        empty = new TextView(this);
        empty.setPadding(0, dp(24), 0, 0);
        empty.setText("기록을 불러오는 중...");
        empty.setTextColor(muted);
        content.addView(list, new FrameLayout.LayoutParams(-1, -1));
        content.addView(empty, new FrameLayout.LayoutParams(-1, -2));
        list.setEmptyView(empty);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout printerRow = new LinearLayout(this);
        printerRow.setGravity(Gravity.CENTER_VERTICAL);
        printerRow.setPadding(dp(4), dp(6), dp(4), dp(6));
        printerStatus = label("", 15, ink, false);
        printerStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        printerRow.addView(printerStatus, new LinearLayout.LayoutParams(0, -2, 1));
        refreshPrinterButton = actionButton("갱신", false, v -> {
            if (UsbPrintJob.selectedPrinter(this).bluetooth && !UsbPrintJob.hasBluetoothPermission(this)) {
                withBluetoothPermission(this::updatePrinterStatus);
            } else {
                updatePrinterStatus();
            }
        });
        printerRow.addView(refreshPrinterButton);
        updatePrinterStatus();
        root.addView(printerRow, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
        history = new ScanHistory(getApplicationContext());
        adapter = new CursorAdapter(this, null, 0) {
            @Override public View newView(Context c, Cursor cursor, ViewGroup parent) { return new Entry(false); }
            @Override public void bindView(View v, Context c, Cursor cursor) { ((Entry) v).bind(cursor); }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            Cursor row = (Cursor) adapter.getItem(pos);
            if (row == null) return;
            openDetailDialog(row);
        });
        loadHistory();
    }

    @Override protected void onResume() {
        super.onResume();
        updatePrinterStatus();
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

    @Override public void onRequestPermissionsResult(int id, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(id, permissions, grants);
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

    private void updatePrinterStatus() {
        UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);
        if (printerStatus != null) printerStatus.setText(UsbPrintJob.connectionStatus(this, printer));
        if (refreshPrinterButton != null) refreshPrinterButton.setContentDescription(printer.shortName + " 연결 상태 갱신");
    }

    private void openDetailDialog(Cursor row) {
        final long rowId = row.getLong(0);
        final String rawFormat = row.getString(2);
        final String rawValue = row.getString(3);
        final ScanHistory.Record record = new ScanHistory.Record(rowId, rawFormat, rawValue);
        final FrontLabel front = PrintJobs.tryFrontLabel(rawValue);
        final UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(12), dp(4), dp(12), dp(8));
        Entry detail = new Entry(true);
        detail.bind(row);
        container.addView(detail);

        if (front != null) {
            add(container, actionButton("전면 라벨 출력 · " + printer.shortName, true, v -> {
                if (activeDialog != null && activeDialog.isShowing()) activeDialog.dismiss();
                printFrontLabels(Collections.singletonList(front));
            }), 8);
        }
        add(container, actionButton("바코드 출력 · " + printer.shortName, front == null, v -> {
            if (activeDialog != null && activeDialog.isShowing()) activeDialog.dismiss();
            printRecordsAsBarcodes(Collections.singletonList(record));
        }), 8);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(container);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
            .setTitle("스캔 상세")
            .setView(scroll)
            .setPositiveButton("닫기", null);
        QrLink link = QrLink.from(rawFormat, rawValue);
        if (link != null) dialog.setNeutralButton(link.label, (d, w) -> link.open(this));
        showDialog(dialog.create());
    }

    private void showDialog(AlertDialog dialog) {
        if (activeDialog != null && activeDialog.isShowing()) activeDialog.dismiss();
        activeDialog = dialog;
        dialog.show();
    }

    private void loadHistory() {
        try {
            io.execute(() -> {
                if (destroyed) return;
                Cursor cursor;
                try {
                    cursor = history.newestFirst();
                    // Force window fill on background thread so UI thread avoids disk I/O on first getCount().
                    cursor.getCount();
                } catch (android.database.SQLException e) {
                    runOnUiThread(() -> {
                        if (!destroyed) empty.setText("기록을 불러오지 못했습니다.");
                    });
                    return;
                }
                runOnUiThread(() -> {
                    if (destroyed) { cursor.close(); return; }
                    empty.setText("아직 스캔한 바코드가 없습니다.");
                    adapter.changeCursor(cursor);
                });
            });
        } catch (RejectedExecutionException ignored) {}
    }

    private void updateSelectionButtons() {
        boolean hasSelection = !deleting && !selected.isEmpty();
        printButton.setEnabled(hasSelection);
        printButton.setAlpha(hasSelection ? 1f : 0.45f);
        printButton.setText(selected.isEmpty() ? "선택 출력" : "출력 (" + selected.size() + ")");
        delete.setEnabled(hasSelection);
        delete.setAlpha(hasSelection ? 1f : 0.45f);
        delete.setText(selected.isEmpty() ? "선택 삭제" : "삭제 (" + selected.size() + ")");
    }

    private void printSelected() {
        if (deleting || selected.isEmpty()) return;
        final Set<Long> targets = new HashSet<>(selected);
        try {
            io.execute(() -> {
                if (destroyed) return;
                List<ScanHistory.Record> records;
                try {
                    records = history.loadSelected(targets);
                } catch (android.database.SQLException e) {
                    runOnUiThread(() -> { if (!destroyed) toast("선택한 기록을 불러오지 못했습니다."); });
                    return;
                }
                runOnUiThread(() -> {
                    if (destroyed || isFinishing() || isDestroyed()) return;
                    if (records.isEmpty()) {
                        toast("선택한 기록을 찾을 수 없습니다.");
                        return;
                    }
                    List<FrontLabel> fronts = new ArrayList<>(records.size());
                    boolean allFront = true;
                    for (ScanHistory.Record record : records) {
                        FrontLabel front = PrintJobs.tryFrontLabel(record.value);
                        if (front == null) { allFront = false; break; }
                        fronts.add(front);
                    }
                    if (allFront) {
                        UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);
                        String[] options = {
                            "전면 라벨로 출력 (" + fronts.size() + "장)",
                            "바코드 그대로 출력 (" + records.size() + "장)"
                        };
                        showDialog(new AlertDialog.Builder(this)
                            .setTitle("출력 방식 선택 · " + printer.shortName)
                            .setItems(options, (d, which) -> {
                                if (which == 0) printFrontLabels(fronts);
                                else printRecordsAsBarcodes(records);
                            })
                            .setNegativeButton("취소", null).create());
                    } else {
                        printRecordsAsBarcodes(records);
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {}
    }

    private void printFrontLabels(List<FrontLabel> fronts) {
        if (fronts.isEmpty()) return;
        final UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);
        final Context appContext = getApplicationContext();
        Runnable run = () -> {
            try {
                if (printer.isZebra()) {
                    final ZebraZpl.LabelSpec spec = UsbPrintJob.zt411LabelSpec(this);
                    UsbPrintJob.startBatch(this, printer, dpi -> {
                        List<byte[]> jobs = new ArrayList<>(fronts.size());
                        for (FrontLabel front : fronts) {
                            jobs.add(PrintJobs.zebraFrontLabel(appContext, front, spec, dpi));
                        }
                        return jobs;
                    });
                } else {
                    UsbPrintJob.startBatch(this, printer, dpi -> {
                        List<byte[]> jobs = new ArrayList<>(fronts.size());
                        for (FrontLabel front : fronts) {
                            jobs.add(PrintJobs.brotherFrontLabel(appContext, front));
                        }
                        return jobs;
                    });
                }
            } catch (IOException e) {
                toast(e.getMessage());
            }
        };
        if (printer.bluetooth) withBluetoothPermission(run);
        else run.run();
    }

    private static boolean isCode39Format(String format) {
        return "CODE_39".equals(format) || Extended39.SCAN_FORMAT.equals(format);
    }

    private void printRecordsAsBarcodes(List<ScanHistory.Record> records) {
        if (records.isEmpty()) return;
        final List<Symbol> symbols = new ArrayList<>(records.size());
        boolean hasCode39 = false;
        for (ScanHistory.Record record : records) {
            try {
                Symbol s = Symbol.fromScan(record.format, record.value);
                if (s.minWidth() > 4096) throw new Symbol.InputError("내용이 너무 길어 출력할 수 없습니다.");
                symbols.add(s);
                if (isCode39Format(record.format)) hasCode39 = true;
            } catch (IllegalArgumentException | WriterException e) {
                String msg = (e instanceof Symbol.InputError) ? e.getMessage()
                    : "선택한 바코드(" + record.format.replace('_', ' ') + ")를 다시 생성할 수 없습니다.";
                toast(msg);
                return;
            }
        }
        UsbPrintJob.Printer printer = UsbPrintJob.selectedPrinter(this);
        if (printer.isZebra()) {
            printBarcodesZebraDialog(records, symbols, hasCode39, printer);
        } else {
            printBarcodesBrotherDialog(records, symbols, hasCode39);
        }
    }

    private void printBarcodesBrotherDialog(List<ScanHistory.Record> records, List<Symbol> symbols, boolean hasCode39) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(4), dp(24), 0);
        int minimum = 30;
        for (Symbol s : symbols) minimum = Math.max(minimum, D600Raster.minLength(s));
        EditText length = dimension(panel, "라벨 길이 (mm)", Math.max(minimum, UsbPrintJob.ptD600LengthMm(this)));
        add(panel, label("24 mm 테이프 · " + minimum + "~999 mm (" + records.size() + "장)", 14, muted, false), 4);
        final CheckBox captionCheck;
        if (hasCode39) {
            captionCheck = new CheckBox(this);
            captionCheck.setText("Code 39 하단에 텍스트 표시");
            captionCheck.setChecked(getSharedPreferences("MainActivity", MODE_PRIVATE).getBoolean("caption39", false));
            add(panel, captionCheck, 8);
        } else {
            captionCheck = null;
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("PT-D600 출력 · " + records.size() + "장")
            .setView(panel)
            .setNegativeButton("취소", null)
            .setPositiveButton("출력", null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int mm;
            try { mm = Integer.parseInt(length.getText().toString().trim()); }
            catch (NumberFormatException e) { length.setError("길이를 정수 mm로 입력해 주세요."); return; }
            for (Symbol s : symbols) {
                try { D600Raster.validateLength(s, mm); }
                catch (Symbol.InputError e) { length.setError(e.getMessage()); return; }
            }
            final boolean showCaption = captionCheck != null && captionCheck.isChecked();
            UsbPrintJob.savePtD600LengthMm(this, mm);
            dialog.dismiss();
            try {
                UsbPrintJob.startBatch(this, UsbPrintJob.Printer.PT_D600, dpi -> {
                    List<byte[]> jobs = new ArrayList<>(symbols.size());
                    for (int i = 0; i < symbols.size(); i++) {
                        String cap = (showCaption && isCode39Format(records.get(i).format))
                            ? PrintJobs.visibleCaption(records.get(i).value) : "";
                        jobs.add(PrintJobs.brotherSymbol(symbols.get(i), mm, cap));
                    }
                    return jobs;
                });
            } catch (IOException e) {
                toast(e.getMessage());
            }
        });
    }

    private void printBarcodesZebraDialog(List<ScanHistory.Record> records, List<Symbol> symbols,
                                          boolean hasCode39, UsbPrintJob.Printer printer) {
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
        final CheckBox captionCheck;
        if (hasCode39) {
            captionCheck = new CheckBox(this);
            captionCheck.setText("Code 39 하단에 텍스트 표시");
            captionCheck.setChecked(getSharedPreferences("MainActivity", MODE_PRIVATE).getBoolean("caption39", false));
            add(panel, captionCheck, 8);
        } else {
            captionCheck = null;
        }
        add(panel, label("DPI는 " + (printer.bluetooth ? "블루투스" : "USB") + " 연결 시 자동 감지됩니다. (" + records.size() + "장)", 14, muted, false), 8);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(printer.shortName + " 출력 · " + records.size() + "장")
            .setView(scroll)
            .setNegativeButton("취소", null)
            .setPositiveButton("출력", null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int w, ph, left, right;
            try { w = Integer.parseInt(widthField.getText().toString().trim()); }
            catch (NumberFormatException e) { widthField.setError("정수 mm로 입력해 주세요."); return; }
            try { ph = Integer.parseInt(paperHeightField.getText().toString().trim()); }
            catch (NumberFormatException e) { paperHeightField.setError("정수 mm로 입력해 주세요."); return; }
            try { left = Integer.parseInt(leftField.getText().toString().trim()); }
            catch (NumberFormatException e) { leftField.setError("정수 mm로 입력해 주세요."); return; }
            try { right = Integer.parseInt(rightField.getText().toString().trim()); }
            catch (NumberFormatException e) { rightField.setError("정수 mm로 입력해 주세요."); return; }
            final ZebraZpl.LabelSpec spec;
            try { spec = new ZebraZpl.LabelSpec(w, ph, left, right, rotateBox.isChecked()); }
            catch (Symbol.InputError e) { toast(e.getMessage()); return; }
            final boolean showCaption = captionCheck != null && captionCheck.isChecked();
            UsbPrintJob.saveZt411LabelSpec(this, spec);
            dialog.dismiss();
            Runnable run = () -> {
                try {
                    UsbPrintJob.startBatch(this, printer, dpi -> {
                        List<byte[]> jobs = new ArrayList<>(symbols.size());
                        for (int i = 0; i < symbols.size(); i++) {
                            String cap = (showCaption && isCode39Format(records.get(i).format))
                                ? PrintJobs.visibleCaption(records.get(i).value) : "";
                            jobs.add(PrintJobs.zebraSymbol(symbols.get(i), spec, cap, dpi));
                        }
                        return jobs;
                    });
                } catch (IOException e) {
                    toast(e.getMessage());
                }
            };
            if (printer.bluetooth) withBluetoothPermission(run);
            else run.run();
        });
    }

    private void confirmDelete() {
        if (deleting || selected.isEmpty()) return;
        showDialog(new AlertDialog.Builder(this).setTitle("선택한 기록 " + selected.size() + "개를 삭제할까요?")
            .setNegativeButton("취소", null).setPositiveButton("삭제", (dialog, which) -> {
                final Set<Long> targets = new HashSet<>(selected);
                deleting = true;
                updateSelectionButtons();
                try {
                    io.execute(() -> {
                        if (destroyed) return;
                        Cursor refreshed;
                        try {
                            history.deleteSelected(targets);
                            refreshed = history.newestFirst();
                            refreshed.getCount();
                        } catch (android.database.SQLException e) {
                            runOnUiThread(() -> {
                                deleting = false;
                                if (!destroyed) {
                                    updateSelectionButtons();
                                    toast("기록을 삭제하지 못했습니다.");
                                }
                            });
                            return;
                        }
                        runOnUiThread(() -> {
                            deleting = false;
                            if (destroyed) { refreshed.close(); return; }
                            for (long id : targets) { thumbnailCache.remove(id); missingImages.remove(id); }
                            selected.removeAll(targets);
                            updateSelectionButtons();
                            adapter.changeCursor(refreshed);
                        });
                    });
                } catch (RejectedExecutionException e) {
                    deleting = false;
                }
            }).create());
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        long[] ids = new long[selected.size()]; int i = 0;
        for (long id : selected) ids[i++] = id;
        state.putLongArray("selection", ids);
    }

    private static Bitmap decodeImage(byte[] bytes, int targetPx) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        if (targetPx > 0) {
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            int maxDim = Math.max(opts.outWidth, opts.outHeight);
            int sample = 1;
            while (maxDim / (sample * 2) >= targetPx) sample *= 2;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    private final class Entry extends LinearLayout {
        final boolean detail;
        CheckBox check;
        final ImageView picture;
        final TextView format, time, value;
        volatile long boundId = -1;

        Entry(boolean detail) {
            super(HistoryActivity.this);
            this.detail = detail;
            setOrientation(detail ? VERTICAL : HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(6), dp(12), dp(6), dp(12));
            if (!detail) {
                check = new CheckBox(getContext()); check.setFocusable(false); addView(check);
            }
            picture = new ImageView(getContext()); picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            picture.setContentDescription("스캔한 바코드");
            addView(picture, new LayoutParams(detail ? -1 : dp(88), dp(detail ? 208 : 84)));
            LinearLayout info = new LinearLayout(getContext()); info.setOrientation(VERTICAL);
            info.setPadding(dp(10), 0, dp(6), 0);
            addView(info, detail ? new LayoutParams(-1, -2) : new LayoutParams(0, -2, 1));
            format = new TextView(getContext()); format.setTextColor(ink); format.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            time = new TextView(getContext()); time.setTextSize(12);
            value = new TextView(getContext()); value.setTextSize(16); value.setTextColor(ink);
            if (detail) value.setTextIsSelectable(true);
            else { value.setMaxLines(2); value.setEllipsize(TextUtils.TruncateAt.END); }
            info.addView(format); info.addView(time); info.addView(value);
        }

        void bind(Cursor row) {
            final long id = row.getLong(0);
            boundId = id;
            String type = row.getString(2).replace('_', ' ');
            if (check != null) {
                check.setOnCheckedChangeListener(null);
                check.setChecked(selected.contains(id));
                check.setContentDescription(type + " 기록 선택");
                check.setOnCheckedChangeListener((v, on) -> {
                    if (on) selected.add(id); else selected.remove(id);
                    updateSelectionButtons();
                });
            }
            format.setText(type);
            dateBuf.setTime(row.getLong(1));
            time.setText(clock.format(dateBuf));
            value.setText(row.getString(3).replace((char) 29, '␝').replace((char) 30, '␞').replace((char) 4, '␄'));
            if (missingImages.contains(id)) {
                picture.setImageBitmap(null);
                picture.setVisibility(GONE);
                return;
            }
            if (!detail) {
                Bitmap cached = thumbnailCache.get(id);
                if (cached != null) {
                    picture.setImageBitmap(cached);
                    picture.setVisibility(VISIBLE);
                    return;
                }
            }
            picture.setImageBitmap(null);
            picture.setVisibility(detail ? GONE : INVISIBLE);
            try {
                io.execute(() -> {
                    // Skip scrolled-past rows before touching SQLite or decoding JPEG.
                    if (destroyed || boundId != id) return;
                    Bitmap bitmap = detail ? null : thumbnailCache.get(id);
                    if (bitmap == null && !missingImages.contains(id)) {
                        try {
                            byte[] bytes = history.loadImage(id);
                            bitmap = bytes == null ? null : decodeImage(bytes, detail ? 0 : thumbTargetPx);
                        } catch (RuntimeException e) { return; }
                        if (bitmap != null) {
                            if (!detail) thumbnailCache.put(id, bitmap);
                        } else {
                            missingImages.add(id);
                        }
                    }
                    final Bitmap loaded = bitmap;
                    runOnUiThread(() -> {
                        if (destroyed || isFinishing() || isDestroyed() || boundId != id) return;
                        picture.setImageBitmap(loaded);
                        picture.setVisibility(loaded == null ? GONE : VISIBLE);
                    });
                });
            } catch (RejectedExecutionException ignored) {}
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        if (activeDialog != null && activeDialog.isShowing()) activeDialog.dismiss();
        activeDialog = null;
        thumbnailCache.evictAll();
        if (adapter != null) adapter.changeCursor(null);
        final ScanHistory db = history;
        history = null;
        if (db != null) {
            try { io.execute(db::close); }
            catch (RejectedExecutionException e) { db.close(); }
        }
        io.shutdown();
        super.onDestroy();
    }
}
