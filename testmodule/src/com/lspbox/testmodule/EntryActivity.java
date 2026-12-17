package com.lspbox.testmodule;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public class EntryActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("LSPBox module. Manage it in LSPBox Manager.");
        tv.setPadding(64, 64, 64, 64);
        setContentView(tv);
    }
}
