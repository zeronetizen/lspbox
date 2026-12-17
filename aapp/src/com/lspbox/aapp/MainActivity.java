package com.lspbox.aapp;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("A app original text");
        tv.setTextSize(24);
        tv.setPadding(64, 64, 64, 64);
        setContentView(tv);
    }
}
