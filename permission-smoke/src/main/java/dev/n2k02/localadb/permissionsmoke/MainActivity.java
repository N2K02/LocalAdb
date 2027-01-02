package dev.n2k02.localadb.permissionsmoke;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import rikka.shizuku.Shizuku;

/** Emulator-only client that requests/checks permission; never executes a shell/API command. */
public final class MainActivity extends Activity {
    private TextView binder;
    private TextView permission;
    private TextView decision;
    private int requestCode = 1700;
    private final Shizuku.OnBinderReceivedListener received = () -> runOnUiThread(this::refresh);
    private final Shizuku.OnBinderDeadListener dead = () -> runOnUiThread(this::refresh);
    private final Shizuku.OnRequestPermissionResultListener result =
            (code, grantResult) -> runOnUiThread(() -> {
                decision.setText(grantResult == PackageManager.PERMISSION_GRANTED
                        ? "Fixture permission callback allowed" : "Fixture permission callback denied");
                refresh();
            });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(24, 48, 24, 24);
        binder = new TextView(this);
        permission = new TextView(this);
        decision = new TextView(this);
        decision.setText("Fixture has not requested permission");
        Button request = new Button(this);
        request.setText("Request Shizuku access");
        request.setAllCaps(false);
        request.setOnClickListener(view -> {
            if (Shizuku.pingBinder()) {
                decision.setText("Fixture permission request pending");
                try { Shizuku.requestPermission(++requestCode); }
                catch (RuntimeException ex) { permission.setText("Fixture request unavailable"); }
            }
        });
        Button refresh = new Button(this);
        refresh.setText("Refresh fixture status");
        refresh.setAllCaps(false);
        refresh.setOnClickListener(view -> refresh());
        layout.addView(binder);
        layout.addView(permission);
        layout.addView(decision);
        layout.addView(request);
        layout.addView(refresh);
        setContentView(layout);
        Shizuku.addBinderReceivedListenerSticky(received);
        Shizuku.addBinderDeadListener(dead);
        Shizuku.addRequestPermissionResultListener(result);
        refresh();
    }

    private void refresh() {
        if (!Shizuku.pingBinder()) {
            binder.setText("Fixture Binder offline");
            permission.setText("Fixture permission unavailable");
            return;
        }
        binder.setText("Fixture Binder ready");
        try {
            permission.setText(Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                    ? "Fixture permission granted" : "Fixture permission not granted");
        } catch (RuntimeException ex) {
            permission.setText("Fixture permission unavailable");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override protected void onDestroy() {
        Shizuku.removeBinderReceivedListener(received);
        Shizuku.removeBinderDeadListener(dead);
        Shizuku.removeRequestPermissionResultListener(result);
        super.onDestroy();
    }
}
