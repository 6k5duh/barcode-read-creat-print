package kr.codepocket.app;

import android.app.AlertDialog;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.text.DateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class HistoryActivity extends ThemedActivity {
    private final Set<Long> selected = new HashSet<>();
    private final Set<Long> missingImages = Collections.synchronizedSet(new HashSet<>());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final LruCache<Long, Bitmap> thumbnailCache = new LruCache<Long, Bitmap>(
        Math.max(1024, Math.min(8 * 1024, (int) (Runtime.getRuntime().maxMemory() / 1024 / 8)))) {
        @Override protected int sizeOf(Long key, Bitmap value) { return Math.max(1, value.getByteCount() / 1024); }
    };
    private Button delete;
    private TextView empty;
    private ScanHistory history;
    private CursorAdapter adapter;
    private AlertDialog activeDialog;
    private volatile boolean destroyed;
    private boolean deleting;
    private int thumbTargetPx;
    private final DateFormat clock = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);
    private final Date dateBuf = new Date();
    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }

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
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (state != null && state.getLongArray("selection") != null)
            for (long id : state.getLongArray("selection")) selected.add(id);
        delete = new Button(this); delete.setOnClickListener(v -> confirmDelete()); updateDelete(); bar.addView(delete);
        Button close = new Button(this);
        close.setText("닫기"); close.setOnClickListener(v -> finish()); bar.addView(close);
        root.addView(bar);
        ListView list = new ListView(this);
        empty = new TextView(this);
        empty.setPadding(0, dp(24), 0, 0); empty.setText("기록을 불러오는 중...");
        root.addView(empty); root.addView(list); list.setEmptyView(empty); setContentView(root);
        history = new ScanHistory(getApplicationContext());
        adapter = new CursorAdapter(this, null, 0) {
            @Override public View newView(Context c, Cursor cursor, ViewGroup parent) { return new Entry(false); }
            @Override public void bindView(View v, Context c, Cursor cursor) { ((Entry) v).bind(cursor); }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            Cursor row = (Cursor) adapter.getItem(pos);
            if (row == null) return;
            Entry detail = new Entry(true); detail.bind(row);
            ScrollView scroll = new ScrollView(this); scroll.addView(detail);
            AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("스캔 상세").setView(scroll).setPositiveButton("닫기", null);
            QrLink link = QrLink.from(row.getString(2), row.getString(3));
            if (link != null) dialog.setNeutralButton(link.label, (d, w) -> link.open(this));
            showDialog(dialog.create());
        });
        loadHistory();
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

    private void updateDelete() {
        delete.setEnabled(!deleting && !selected.isEmpty());
        delete.setText(selected.isEmpty() ? "선택 삭제" : "삭제 (" + selected.size() + ")");
    }

    private void confirmDelete() {
        if (deleting || selected.isEmpty()) return;
        showDialog(new AlertDialog.Builder(this).setTitle("선택한 기록 " + selected.size() + "개를 삭제할까요?")
            .setNegativeButton("취소", null).setPositiveButton("삭제", (dialog, which) -> {
                final Set<Long> targets = new HashSet<>(selected);
                deleting = true;
                updateDelete();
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
                                    updateDelete();
                                    Toast.makeText(getApplicationContext(), "기록을 삭제하지 못했습니다.", Toast.LENGTH_LONG).show();
                                }
                            });
                            return;
                        }
                        runOnUiThread(() -> {
                            deleting = false;
                            if (destroyed) { refreshed.close(); return; }
                            for (long id : targets) { thumbnailCache.remove(id); missingImages.remove(id); }
                            selected.removeAll(targets);
                            updateDelete();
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
                    updateDelete();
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
