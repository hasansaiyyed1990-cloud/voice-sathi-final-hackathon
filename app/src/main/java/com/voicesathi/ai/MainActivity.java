package com.voicesathi.ai;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal 1-screen setup activity.
 * Checks and requests RECORD_AUDIO, SYSTEM_ALERT_WINDOW, WRITE_SETTINGS,
 * READ_CONTACTS, WRITE_CONTACTS, CALL_PHONE, CAMERA (plus SOS/notification permissions),
 * guides the user to enable VoiceAccessibilityService, starts FloatingAssistantService,
 * and minimizes itself so the user never needs to open the app again.
 */
public class MainActivity extends AppCompatActivity {

    private TextView tvStatus;
    private Button btnSetupAll;
    private Button btnAccessibility;
    private boolean autoStartAttempted = false;

    private final ActivityResultLauncher<String[]> runtimePermissionsLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                checkSpecialPermissionsAndProceed();
            });

    private final ActivityResultLauncher<Intent> overlaySettingsLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                checkSpecialPermissionsAndProceed();
            });

    private final ActivityResultLauncher<Intent> writeSettingsLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                checkSpecialPermissionsAndProceed();
            });

    private final ActivityResultLauncher<Intent> accessibilityLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                updateUiStatus();
                tryStartServiceAndMinimize();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvStatus = findViewById(R.id.tv_status);
        btnSetupAll = findViewById(R.id.btn_setup_all);
        btnAccessibility = findViewById(R.id.btn_accessibility);

        btnSetupAll.setOnClickListener(v -> beginPermissionFlow());
        btnAccessibility.setOnClickListener(v -> openAccessibilitySettings());

        updateUiStatus();
        if (hasAllRequiredPermissions() && VoiceAccessibilityService.isRunning()) {
            tryStartServiceAndMinimize();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateUiStatus();
    }

    private void beginPermissionFlow() {
        List<String> missing = getMissingRuntimePermissions();
        if (!missing.isEmpty()) {
            runtimePermissionsLauncher.launch(missing.toArray(new String[0]));
        } else {
            checkSpecialPermissionsAndProceed();
        }
    }

    private List<String> getMissingRuntimePermissions() {
        List<String> required = new ArrayList<>();
        required.add(Manifest.permission.RECORD_AUDIO);
        required.add(Manifest.permission.READ_CONTACTS);
        required.add(Manifest.permission.WRITE_CONTACTS);
        required.add(Manifest.permission.CALL_PHONE);
        required.add(Manifest.permission.CAMERA);
        required.add(Manifest.permission.ACCESS_FINE_LOCATION);
        required.add(Manifest.permission.SEND_SMS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            required.add(Manifest.permission.POST_NOTIFICATIONS);
            required.add(Manifest.permission.READ_MEDIA_IMAGES);
        } else {
            required.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }

        List<String> missing = new ArrayList<>();
        for (String perm : required) {
            if (ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED) {
                missing.add(perm);
            }
        }
        return missing;
    }

    private void checkSpecialPermissionsAndProceed() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Kripya 'Display over other apps' allow karein", Toast.LENGTH_LONG).show();
            Intent intent = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            overlaySettingsLauncher.launch(intent);
            return;
        }

        if (!Settings.System.canWrite(this)) {
            Toast.makeText(this, "Kripya 'Modify system settings' allow karein", Toast.LENGTH_LONG).show();
            Intent intent = new Intent(
                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            writeSettingsLauncher.launch(intent);
            return;
        }

        updateUiStatus();
        if (!VoiceAccessibilityService.isRunning()) {
            Toast.makeText(this, "Ab 'Voice Sathi Screen Assistant' ko ON karein", Toast.LENGTH_LONG).show();
            openAccessibilitySettings();
            return;
        }

        tryStartServiceAndMinimize();
    }

    private void openAccessibilitySettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            accessibilityLauncher.launch(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Accessibility settings nahi khul sakin", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean hasAllRequiredPermissions() {
        boolean audioGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        return audioGranted
                && getMissingRuntimePermissions().isEmpty()
                && Settings.canDrawOverlays(this)
                && Settings.System.canWrite(this);
    }

    private void updateUiStatus() {
        boolean runtimeOk = getMissingRuntimePermissions().isEmpty();
        boolean overlayOk = Settings.canDrawOverlays(this);
        boolean writeOk = Settings.System.canWrite(this);
        boolean accOk = VoiceAccessibilityService.isRunning();

        String status = "Permissions Status:\n"
                + "• Mic, Contacts, Call, Camera: " + (runtimeOk ? "OK" : "Pending") + "\n"
                + "• Floating Orb Overlay: " + (overlayOk ? "OK" : "Pending") + "\n"
                + "• System Settings: " + (writeOk ? "OK" : "Pending") + "\n"
                + "• Screen Reader Service: " + (accOk ? "ON" : "OFF");
        tvStatus.setText(status);
    }

    private void tryStartServiceAndMinimize() {
        if (autoStartAttempted) {
            return;
        }
        boolean canStartMinimal = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
                && Settings.canDrawOverlays(this);

        if (!canStartMinimal) {
            return;
        }

        autoStartAttempted = true;
        Intent serviceIntent = new Intent(this, FloatingAssistantService.class);
        ContextCompat.startForegroundService(this, serviceIntent);
        Toast.makeText(this, "Voice Sathi AI shuru ho gaya hai!", Toast.LENGTH_SHORT).show();
        moveTaskToBack(true);
    }
}
