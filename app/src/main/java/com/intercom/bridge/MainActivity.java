package com.intercom.bridge;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

public class MainActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(40, 60, 40, 40);

        TextView title = new TextView(this);
        title.setText("بوابة توزيع الرصيد الآلية (Intercom Bridge)");
        title.setTextSize(18);
        layout.addView(title);

        EditText urlInput = new EditText(this);
        urlInput.setHint("رابط السيرفر (مثال: https://onrender.com)");
        layout.addView(urlInput);

        EditText keyInput = new EditText(this);
        keyInput.setText("INTERCOM_SYNC_2026");
        keyInput.setHint("مفتاح الربط");
        layout.addView(keyInput);

        EditText syriatelSimInput = new EditText(this);
        syriatelSimInput.setText("0");
        syriatelSimInput.setHint("رقم منفذ شريحة سيرياتيل (0 للأولى أو 1 للثانية)");
        layout.addView(syriatelSimInput);

        EditText mtnSimInput = new EditText(this);
        mtnSimInput.setText("1");
        mtnSimInput.setHint("رقم منفذ شريحة MTN (0 للأولى أو 1 للثانية)");
        layout.addView(mtnSimInput);

        SharedPreferences prefs = getSharedPreferences("BridgePrefs", MODE_PRIVATE);
        urlInput.setText(prefs.getString("serverUrl", ""));
        keyInput.setText(prefs.getString("apiKey", "INTERCOM_SYNC_2026"));
        syriatelSimInput.setText(String.valueOf(prefs.getInt("simSyriatel", 0)));
        mtnSimInput.setText(String.valueOf(prefs.getInt("simMtn", 1)));

        Button btnStart = new Button(this);
        btnStart.setText("حفظ وتشغيل الخدمة الآلية");
        layout.addView(btnStart);

        Button btnStop = new Button(this);
        btnStop.setText("إيقاف الخدمة");
        layout.addView(btnStop);

        setContentView(layout);

        ActivityCompat.requestPermissions(this, new String[]{
                Manifest.permission.CALL_PHONE,
                Manifest.permission.SEND_SMS,
                Manifest.permission.READ_PHONE_STATE
        }, 101);

        btnStart.setOnClickListener(v -> {
            String url = urlInput.getText().toString().trim();
            if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
            if (url.isEmpty()) {
                Toast.makeText(this, "أدخل رابط السيرفر أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            prefs.edit()
                    .putString("serverUrl", url)
                    .putString("apiKey", keyInput.getText().toString().trim())
                    .putInt("simSyriatel", Integer.parseInt(syriatelSimInput.getText().toString().trim()))
                    .putInt("simMtn", Integer.parseInt(mtnSimInput.getText().toString().trim()))
                    .apply();

            Intent serviceIntent = new Intent(this, BridgeService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent);
            } else {
                startService(serviceIntent);
            }
            Toast.makeText(this, "تم تشغيل الجسر في الخلفية", Toast.LENGTH_SHORT).show();
        });

        btnStop.setOnClickListener(v -> {
            stopService(new Intent(this, BridgeService.class));
            Toast.makeText(this, "تم إيقاف الجسر", Toast.LENGTH_SHORT).show();
        });
    }
}
