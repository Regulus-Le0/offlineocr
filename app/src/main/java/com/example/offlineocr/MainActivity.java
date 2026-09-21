package com.example.offlineocr;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {

    private TextView statusText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(50, 80, 50, 50);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView title = new TextView(this);
        title.setText("local serch");
        title.setTextSize(26);
        title.setTextColor(Color.BLACK);

        layout.addView(title);

        statusText = new TextView(this);
        statusText.setTextSize(16);
        statusText.setPadding(0, 50, 0, 50);

        layout.addView(statusText);

        Button accessibilityButton = new Button(this);
        accessibilityButton.setText("① 开启无障碍服务");

        accessibilityButton.setOnClickListener(v -> {

            Intent intent =
                    new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);

            startActivity(intent);
        });

        layout.addView(accessibilityButton);

        Button overlayButton = new Button(this);
        overlayButton.setText("② 启动悬浮球");

        overlayButton.setOnClickListener(v -> {

            if (!Settings.canDrawOverlays(this)) {

                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())
                );

                startActivity(intent);

            } else {

                Intent intent =
                        new Intent(this, FloatingService.class);

                startService(intent);
            }
        });

        layout.addView(overlayButton);

        Button refreshButton = new Button(this);
        refreshButton.setText("刷新状态");

        refreshButton.setOnClickListener(v -> updateStatus());

        layout.addView(refreshButton);

        setContentView(layout);

        updateStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();

        updateStatus();
    }

    private void updateStatus() {

        boolean overlay =
                Settings.canDrawOverlays(this);

        boolean accessibility =
                isAccessibilityServiceEnabled();

        String text =
                "悬浮窗权限："
                        + (overlay ? "已开启" : "未开启")
                        + "\n\n"
                        + "无障碍服务："
                        + (accessibility ? "已开启" : "未开启");

        statusText.setText(text);
    }

    private boolean isAccessibilityServiceEnabled() {

        String enabledServices =
                Settings.Secure.getString(
                        getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                );

        if (enabledServices == null) {
            return false;
        }

        String expected =
                getPackageName()
                        + "/"
                        + QuestionAccessibilityService.class.getName();

        return enabledServices.contains(expected);
    }
}