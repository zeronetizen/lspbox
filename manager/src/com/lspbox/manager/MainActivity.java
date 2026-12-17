package com.lspbox.manager;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("LSPBox Manager 0.1.0\n模块列表 / 启用开关 / 作用域 / 检查更新（待实现）");
        tv.setTextSize(18);
        tv.setPadding(48, 48, 48, 48);
        setContentView(tv);
    }
}
