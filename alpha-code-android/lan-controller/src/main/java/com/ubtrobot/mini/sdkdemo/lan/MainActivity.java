package com.ubtrobot.mini.sdkdemo.lan;

import android.app.Activity;
import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final int CAMERA_PERMISSION_REQUEST = 4101;
    private TextView pinView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        RobotLanService.start(this, RobotLanService.ACTION_START);
        requestCameraPermissionIfNeeded();

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        int padding = dp(24);
        layout.setPadding(padding, padding, padding, padding);

        TextView title = text("Alpha Mini LAN Control", 24);
        pinView = text("", 32);
        TextView address = text("Mở trên máy tính:\nhttp://" + localIp() + ":8080/", 18);
        TextView warning = text(
                "Chỉ dùng trong mạng Wi-Fi tin cậy. Giữ robot ở sàn trống và luôn sẵn sàng ngắt nguồn.",
                16);
        Button rotate = new Button(this);
        rotate.setText("Đổi PIN và đăng xuất mọi phiên");
        rotate.setOnClickListener(view -> {
            String pin = PinStore.get(this).rotate();
            showPin(pin);
            RobotLanService.start(this, RobotLanService.ACTION_PIN_ROTATED);
        });

        layout.addView(title, matchWrap());
        layout.addView(pinView, matchWrap());
        layout.addView(address, matchWrap());
        layout.addView(warning, matchWrap());
        layout.addView(rotate, matchWrap());
        setContentView(layout);
        showPin(PinStore.get(this).getOrCreate());
    }

    private void requestCameraPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION_REQUEST);
        }
    }

    private void showPin(String pin) {
        pinView.setText("PIN: " + pin);
    }

    private TextView text(String value, int sizeSp) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setGravity(Gravity.CENTER);
        view.setPadding(0, dp(12), 0, dp(12));
        return view;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    @SuppressWarnings("deprecation")
    private String localIp() {
        WifiManager wifi = (WifiManager) getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        if (wifi == null || wifi.getConnectionInfo() == null) {
            return "<robot-ip>";
        }
        return Formatter.formatIpAddress(wifi.getConnectionInfo().getIpAddress());
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
