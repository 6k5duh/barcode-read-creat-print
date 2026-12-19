package kr.codepocket.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

final class ScanHistory extends SQLiteOpenHelper {
    ScanHistory(Context context) { super(context, "scan-history.db", null, 1); }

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

    void deleteSelected(java.util.Set<Long> ids){
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try{
            for(long id:ids)db.delete("scans","_id=?",new String[]{Long.toString(id)});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    Cursor newestFirst() {
        return getReadableDatabase().rawQuery("SELECT _id, scanned_at, format, value FROM scans ORDER BY _id DESC", null);
    }

    byte[] loadImage(long id) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT image FROM scans WHERE _id=?", new String[]{Long.toString(id)})) {
            return c.moveToFirst() ? c.getBlob(0) : null;
        }
    }
}
