package kr.codepocket.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.text.DateFormat;
import java.util.Date;

public class HistoryActivity extends Activity {
    private final java.util.Set<Long> selected=new java.util.HashSet<>();
    private Button delete;
    private ScanHistory history;
    private CursorAdapter adapter;
    private final DateFormat clock = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);
    private int dp(int value){ return Math.round(getResources().getDisplayMetrics().density * value); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16),dp(12),dp(16),0);
        root.setBackgroundColor(0xfffafaf4);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("스캔 기록"); title.setTextSize(25); title.setTextColor(0xff183d34);
        bar.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        if(state!=null && state.getLongArray("selection")!=null)
            for(long id:state.getLongArray("selection"))selected.add(id);
        delete=new Button(this); delete.setOnClickListener(v->confirmDelete()); updateDelete(); bar.addView(delete);
        Button close = new Button(this);
        close.setText("닫기"); close.setOnClickListener(v->finish()); bar.addView(close);
        root.addView(bar);
        ListView list = new ListView(this);
        TextView empty = new TextView(this);
        empty.setPadding(0,dp(24),0,0); empty.setText("아직 스캔한 바코드가 없습니다.");
        root.addView(empty); root.addView(list); list.setEmptyView(empty); setContentView(root);
        history = new ScanHistory(this);
        try {
            adapter = new CursorAdapter(this,history.newestFirst(),0) {
                @Override public View newView(Context c, Cursor cursor, ViewGroup parent){return new Entry(false);}
                @Override public void bindView(View v, Context c, Cursor cursor){((Entry)v).bind(cursor);}
            };
            list.setAdapter(adapter);
            list.setOnItemClickListener((p,v,pos,id)->{
                Cursor row=(Cursor)adapter.getItem(pos);
                Entry detail = new Entry(true); detail.bind(row);
                ScrollView scroll=new ScrollView(this); scroll.addView(detail);
                AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("스캔 상세").setView(scroll).setPositiveButton("닫기",null);
                QrLink link=QrLink.from(row.getString(2),row.getString(3));
                if(link!=null)dialog.setNeutralButton(link.label,(d,w)->link.open(this));
                dialog.show();
            });
        } catch(android.database.SQLException e){empty.setText("기록을 불러오지 못했습니다.");}
    }

    private void updateDelete(){
        delete.setEnabled(!selected.isEmpty());
        delete.setText(selected.isEmpty()?"선택 삭제":"삭제 ("+selected.size()+")");
    }

    private void confirmDelete(){
        new AlertDialog.Builder(this).setTitle("선택한 기록 "+selected.size()+"개를 삭제할까요?")
            .setNegativeButton("취소",null).setPositiveButton("삭제",(dialog,which)->{
                try{
                    history.deleteSelected(selected);
                    selected.clear(); updateDelete();
                    adapter.changeCursor(history.newestFirst());
                }catch(android.database.SQLException e){Toast.makeText(this,"기록을 삭제하지 못했습니다.",Toast.LENGTH_LONG).show();}
            }).show();
    }

    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);
        long[] ids=new long[selected.size()]; int i=0;
        for(long id:selected)ids[i++]=id;
        state.putLongArray("selection",ids);
    }

    private final class Entry extends LinearLayout {
        CheckBox check;
        final ImageView picture;
        final TextView format,time,value;
        Entry(boolean detail) {
            super(HistoryActivity.this);
            setOrientation(detail?VERTICAL:HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(6),dp(12),dp(6),dp(12));
            if(!detail){
                check=new CheckBox(getContext()); check.setFocusable(false); addView(check);
            }
            picture=new ImageView(getContext()); picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            picture.setContentDescription("스캔한 바코드");
            addView(picture,new LayoutParams(detail?-1:dp(88),dp(detail?208:84)));
            LinearLayout info=new LinearLayout(getContext()); info.setOrientation(VERTICAL);
            info.setPadding(dp(10),0,dp(6),0);
            addView(info,detail?new LayoutParams(-1,-2):new LayoutParams(0,-2,1));
            format=new TextView(getContext()); format.setTextColor(0xff183d34); format.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
            time=new TextView(getContext()); time.setTextSize(12);
            value=new TextView(getContext()); value.setTextSize(16); value.setTextColor(0xff183d34);
            if(detail)value.setTextIsSelectable(true);
            else {value.setMaxLines(2); value.setEllipsize(TextUtils.TruncateAt.END);}
            info.addView(format); info.addView(time); info.addView(value);
        }

        void bind(Cursor row) {
            String type=row.getString(2).replace('_',' ');
            if(check!=null){
                long id=row.getLong(0);
                check.setOnCheckedChangeListener(null);
                check.setChecked(selected.contains(id));
                check.setContentDescription(type+" 기록 선택");
                check.setOnCheckedChangeListener((v,on)->{
                    if(on)selected.add(id); else selected.remove(id);
                    updateDelete();
                });
            }
            format.setText(type);
            time.setText(clock.format(new Date(row.getLong(1))));
            value.setText(row.getString(3).replace((char)29,'␝').replace((char)30,'␞').replace((char)4,'␄'));
            byte[] bytes=row.getBlob(4);
            Bitmap bitmap=bytes==null?null:BitmapFactory.decodeByteArray(bytes,0,bytes.length);
            picture.setImageBitmap(bitmap);
            picture.setVisibility(bitmap==null?GONE:VISIBLE);
        }
    }
    @Override protected void onDestroy(){
        if(adapter!=null)adapter.changeCursor(null);
        if(history!=null)history.close();
        super.onDestroy();
    }
}
