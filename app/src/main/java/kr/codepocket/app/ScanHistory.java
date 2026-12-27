package kr.codepocket.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

final class ScanHistory extends SQLiteOpenHelper {
    private static final int DELETE_BATCH = 500;

    static final class Record {
        final long id;
        final String format;
        final String value;

        Record(long id, String format, String value) {
            this.id = id;
            this.format = format;
            this.value = value;
        }
    }

    ScanHistory(Context context) {
        super(context, "scan-history.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE scans (_id INTEGER PRIMARY KEY, scanned_at INTEGER NOT NULL, format TEXT NOT NULL, value TEXT NOT NULL, image BLOB)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unknown scan history schema");
    }

    void record(long time, String format, String value, byte[] image) {
        ContentValues row = new ContentValues();
        row.put("scanned_at", time);
        row.put("format", format);
        row.put("value", value);
        row.put("image", image);
        getWritableDatabase().insertOrThrow("scans", null, row);
    }

    void deleteSelected(java.util.Set<Long> ids) {
        if (ids.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        long[] all = new long[ids.size()];
        int idx = 0;
        for (long id : ids) all[idx++] = id;
        db.beginTransaction();
        try {
            for (int start = 0; start < all.length; start += DELETE_BATCH) {
                int count = Math.min(DELETE_BATCH, all.length - start);
                StringBuilder where = new StringBuilder("_id IN (");
                String[] args = new String[count];
                for (int i = 0; i < count; i++) {
                    if (i > 0) where.append(',');
                    where.append('?');
                    args[i] = Long.toString(all[start + i]);
                }
                where.append(')');
                db.delete("scans", where.toString(), args);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    Cursor newestFirst() {
        return getReadableDatabase().rawQuery("SELECT _id, scanned_at, format, value FROM scans ORDER BY _id DESC", null);
    }

    byte[] loadImage(long id) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT image FROM scans WHERE _id=?", new String[]{Long.toString(id)})) {
            return c.moveToFirst() ? c.getBlob(0) : null;
        }
    }

    List<Record> loadSelected(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) return Collections.emptyList();
        SQLiteDatabase db = getReadableDatabase();
        long[] all = new long[ids.size()];
        int idx = 0;
        for (long id : ids) all[idx++] = id;
        List<Record> records = new ArrayList<>(all.length);
        for (int start = 0; start < all.length; start += DELETE_BATCH) {
            int count = Math.min(DELETE_BATCH, all.length - start);
            StringBuilder where = new StringBuilder("_id IN (");
            String[] args = new String[count];
            for (int i = 0; i < count; i++) {
                if (i > 0) where.append(',');
                where.append('?');
                args[i] = Long.toString(all[start + i]);
            }
            where.append(')');
            try (Cursor c = db.rawQuery("SELECT _id, format, value FROM scans WHERE " + where + " ORDER BY _id DESC", args)) {
                while (c.moveToNext()) {
                    records.add(new Record(c.getLong(0), c.getString(1), c.getString(2)));
                }
            }
        }
        records.sort((a, b) -> Long.compare(b.id, a.id));
        return records;
    }
}
