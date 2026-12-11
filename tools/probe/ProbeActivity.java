package com.vincenthzr.locationspoofer.probe;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Keeps short interactive captures in the foreground; long background tests opt out. */
public class ProbeActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setText("LocationSpoofer 测试探针\n\n正在采集系统接口结果，完成后自动关闭。");
        text.setTextSize(20); text.setPadding(48, 96, 48, 48); setContentView(text);
    }
}
