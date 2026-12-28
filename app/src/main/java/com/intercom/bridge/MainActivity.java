package com.intercom.bridge;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.telephony.SmsManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import androidx.core.app.ActivityCompat;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

public class BridgeService extends Service {
    private boolean isRunning = false;
    private static final String CHANNEL_ID = "IntercomBridgeChannel";

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("بوابة توزيع الرصيد نشطة")
                .setContentText("جاري الاتصال بالسيرفر...")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .build();
        startForeground(1, notification);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!isRunning) {
            isRunning = true;
            Executors.newSingleThreadExecutor().execute(this::pollLoop);
        }
        return START_STICKY;
    }

    private void pollLoop() {
        boolean firstSuccess = false;
        while (isRunning) {
            try {
                SharedPreferences prefs = getSharedPreferences("BridgePrefs", MODE_PRIVATE);
                String serverUrl = prefs.getString("serverUrl", "").trim();
                if (serverUrl.endsWith("/")) {
                    serverUrl = serverUrl.substring(0, serverUrl.length() - 1);
                }
                String apiKey = prefs.getString("apiKey", "INTERCOM_SYNC_2026").trim();
                int simSyriatel = prefs.getInt("simSyriatel", 0);
                int simMtn = prefs.getInt("simMtn", 1);

                if (serverUrl.isEmpty()) {
                    updateNotification("خطأ: رابط السيرفر فارغ!");
                } else {
                    String response = httpGet(serverUrl + "/api/bridge/tasks?key=" + apiKey);
                    if (response != null) {
                        if (!firstSuccess) {
                            updateNotification("متصل بالسيرفر بنجاح - بانتظار الطلبات");
                            firstSuccess = true;
                        }
                        JSONObject json = new JSONObject(response);

                        // 1. معالجة طابور الرسائل (OTP وتأكيدات)
                        JSONArray smsTasks = json.optJSONArray("smsTasks");
                        if (smsTasks != null) {
                            for (int i = 0; i < smsTasks.length(); i++) {
                                JSONObject sms = smsTasks.getJSONObject(i);
                                long smsId = sms.getLong("id");
                                String phone = sms.getString("phone");
                                String msg = sms.getString("message");

                                sendSms(phone, msg, simSyriatel);
                                httpPost(serverUrl + "/api/bridge/confirm-sms", "{\"key\":\"" + apiKey + "\",\"smsId\":" + smsId + "}");
                            }
                        }

                        // 2. معالجة طابور تحويل الرصيد (USSD)
                        JSONArray ussdTasks = json.optJSONArray("ussdTasks");
                        if (ussdTasks != null) {
                            for (int i = 0; i < ussdTasks.length(); i++) {
                                JSONObject tx = ussdTasks.getJSONObject(i);
                                long txId = tx.getLong("id");
                                String network = tx.optString("network", "Syriatel");
                                String ussdCode = tx.getString("ussdCode");
                                if (!ussdCode.startsWith("")) ussdCode = "" + ussdCode;

                                int slotIndex = network.equalsIgnoreCase("MTN") ? simMtn : simSyriatel;
                                executeUssd(serverUrl, apiKey, txId, ussdCode, slotIndex);
                                Thread.sleep(6000);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                updateNotification("خطأ: " + e.getMessage());
            }
            try {
                Thread.sleep(4000);
            } catch (InterruptedException ignored) {
            }
        }
    }

    private void sendSms(String phone, String message, int slotIndex) {
        try {
            SmsManager smsManager;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                smsManager = getSystemService(SmsManager.class);
            } else {
                smsManager = SmsManager.getDefault();
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                SubscriptionManager sm = (SubscriptionManager) getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
                if (sm != null && ActivityCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                    List<SubscriptionInfo> list = sm.getActiveSubscriptionInfoList();
                    if (list != null && !list.isEmpty()) {
                        int subId = list.get(0).getSubscriptionId();
                        for (SubscriptionInfo info : list) {
                            if (info.getSimSlotIndex() == slotIndex) {
                                subId = info.getSubscriptionId();
                                break;
                            }
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            smsManager = smsManager.createForSubscriptionId(subId);
                        } else {
                            smsManager = SmsManager.getSmsManagerForSubscriptionId(subId);
                        }
                    }
                }
            }

            ArrayList<String> parts = smsManager.divideMessage(message);
            smsManager.sendMultipartTextMessage(phone, null, parts, null, null);
            updateNotification("تم إرسال SMS بنجاح إلى: " + phone);
        } catch (Exception e) {
            updateNotification("فشل إرسال SMS: " + e.getMessage());
        }
    }

    private void updateNotification(String text) {
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("بوابة توزيع الرصيد نشطة")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .build();
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(1, notification);
    }

    private void executeUssd(String serverUrl, String apiKey, long txId, String ussdCode, int slotIndex) {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return;

        TelephonyManager tm = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            SubscriptionManager sm = (SubscriptionManager) getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            if (sm != null && ActivityCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                List<SubscriptionInfo> list = sm.getActiveSubscriptionInfoList();
                if (list != null) {
                    for (SubscriptionInfo info : list) {
                        if (info.getSimSlotIndex() == slotIndex) {
                            tm = tm.createForSubscriptionId(info.getSubscriptionId());
                            break;
                        }
                    }
                }
            }
        }

        final TelephonyManager finalTm = tm;
        new Handler(Looper.getMainLooper()).post(() -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                finalTm.sendUssdRequest(ussdCode, new TelephonyManager.UssdResponseCallback() {
                    @Override
                    public void onReceiveUssdResponse(TelephonyManager telephonyManager, String request, CharSequence response) {
                        String reply = response != null ? response.toString() : "تم التنفيذ";
                        boolean failed = reply.contains("غير كاف") || reply.contains("خطأ") || reply.contains("فشل") || reply.contains("فشلت");
                        String status = failed ? "rejected" : "completed";
                        Executors.newSingleThreadExecutor().execute(() ->
                                httpPost(serverUrl + "/api/bridge/confirm-tx",
                                        "{\"key\":\"" + apiKey + "\",\"txId\":" + txId + ",\"status\":\"" + status + "\",\"note\":\"" + reply.replace("\"", "'") + "\"}")
                        );
                    }

                    @Override
                    public void onReceiveUssdResponseFailed(TelephonyManager telephonyManager, String request, int failureCode) {
                        Executors.newSingleThreadExecutor().execute(() ->
                                                                    httpPost(serverUrl + "/api/bridge/confirm-tx",
"{"key":"" + apiKey + "","txId":" + txId + ","status":"rejected","note":"فشل تنفيذ كود USSD (" + failureCode + ")"}")
);
}
}, new Handler(Looper.getMainLooper()));
}
});
}
private String httpGet(String urlStr) {
try {
HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
conn.setRequestMethod("GET");
conn.setConnectTimeout(30000);
conn.setReadTimeout(30000);
BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream()));
StringBuilder sb = new StringBuilder();
String line;
while ((line = in.readLine()) != null) sb.append(line);
in.close();
return sb.toString();
} catch (Exception e) {
updateNotification("تعذر الاتصال: " + e.getMessage());
return null;
}
}
private void httpPost(String urlStr, String jsonBody) {
try {
HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
conn.setRequestMethod("POST");
conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
conn.setConnectTimeout(30000);
conn.setReadTimeout(30000);
conn.setDoOutput(true);
try (OutputStream os = conn.getOutputStream()) {
os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
}
conn.getResponseCode();
} catch (Exception ignored) {
}
}
private void createNotificationChannel() {
if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Intercom Bridge Service", NotificationManager.IMPORTANCE_LOW);
NotificationManager manager = getSystemService(NotificationManager.class);
if (manager != null) manager.createNotificationChannel(channel);
}
}
@Override
public void onDestroy() {
isRunning = false;
super.onDestroy();
}
@Override
public IBinder onBind(Intent intent) {
return null;
}
}
