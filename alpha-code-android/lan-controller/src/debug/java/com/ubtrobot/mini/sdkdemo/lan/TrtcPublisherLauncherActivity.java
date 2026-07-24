package com.ubtrobot.mini.sdkdemo.lan;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;

/**
 * ADB-only debug launcher for the non-exported publisher service.
 *
 * <p>The activity is protected by DUMP in the debug manifest and only forwards
 * explicit test extras to {@link TrtcPublisherService}; it does not expose a
 * public production entry point or persist credentials.</p>
 */
public final class TrtcPublisherLauncherActivity extends Activity {
    private static final int CAMERA_PERMISSION_REQUEST = 4102;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (TrtcPublisherService.ACTION_STOP.equals(getIntent().getAction())) {
            TrtcPublisherService.stop(this);
            finish();
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION_REQUEST);
            return;
        }
        startPublisher();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_PERMISSION_REQUEST
                && results.length > 0
                && results[0] == PackageManager.PERMISSION_GRANTED) {
            startPublisher();
        } else {
            finish();
        }
    }

    private void startPublisher() {
        Intent source = getIntent();
        TrtcPublisherService.start(
                this,
                required(source, TrtcPublisherService.EXTRA_RELAY_URL),
                required(source, TrtcPublisherService.EXTRA_RELAY_KEY),
                required(source, TrtcPublisherService.EXTRA_ROBOT_SERIAL),
                valueOrDefault(source, TrtcPublisherService.EXTRA_PUBLISHER_USER_ID, "alpha_robot"));
        finish();
    }

    private String required(Intent intent, String name) {
        String value = intent == null ? null : intent.getStringExtra(name);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    private String valueOrDefault(Intent intent, String name, String fallback) {
        String value = intent == null ? null : intent.getStringExtra(name);
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }
}
