package com.lspbox.credmodule;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public class EntryActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView text = new TextView(this);
        text.setText("Credential Module\n\nEnable it in the manager "
                + "module list and scope it to the target app. "
                + "Credential create and get requests are then "
                + "handled in-app with a confirmation dialog.");
        text.setPadding(64, 64, 64, 64);
        setContentView(text);
    }
}
