package kr.codepocket.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.view.View;

abstract class ThemedActivity extends Activity {
    private static final int SYSTEM=0, LIGHT=1, DARK=2;
    private static final String[] MODES={"시스템 설정 따르기","일반 모드","다크 모드"};
    int ink, paper, secondaryButton, muted;

    private SharedPreferences appearance(){return getSharedPreferences("appearance", MODE_PRIVATE);}
    private int mode(){return appearance().getInt("mode", SYSTEM);}

    static boolean usesDarkTheme(int mode,int uiMode){
        if(mode==DARK)return true;
        if(mode==LIGHT)return false;
        return (uiMode & Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
    }

    @Override protected void onCreate(Bundle state){
        boolean dark=usesDarkTheme(mode(),getResources().getConfiguration().uiMode);
        setTheme(dark?android.R.style.Theme_Material_NoActionBar:android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        ink=dark?0xffe4f1e9:0xff183d34;
        paper=dark?0xff12221d:0xfffafaf4;
        secondaryButton=dark?0xff314c3f:0xffd9ed9e;
        muted=dark?0xffb5c9bd:0xff51655d;
        getWindow().setStatusBarColor(paper);
        getWindow().setNavigationBarColor(dark?paper:ink);
        View decor=getWindow().getDecorView();
        if(Build.VERSION.SDK_INT>=29)decor.setForceDarkAllowed(false);
        decor.setSystemUiVisibility(dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    }

    void chooseTheme(){
        int current=mode();
        new AlertDialog.Builder(this).setTitle("화면 모드").setSingleChoiceItems(MODES,current,(dialog,choice)->{
            dialog.dismiss();
            if(choice!=current){
                appearance().edit().putInt("mode",choice).apply();
                recreate();
            }
        }).setNegativeButton("취소",null).show();
    }
}
