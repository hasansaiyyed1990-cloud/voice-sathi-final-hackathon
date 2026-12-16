package com.voicesathi.ai;

import android.content.Context;
import android.content.res.Configuration;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;

import org.json.JSONException;
import org.json.JSONObject;

public final class DeviceStateCollector {
    private DeviceStateCollector() {}

    private interface Reading {
        Object read() throws Exception;
    }

    private static void collect(JSONObject result, String key, Reading reading) {
        try {
            result.put(key, reading.read());
        } catch (Exception unavailable) {
            try {
                result.put(key, JSONObject.NULL);
            } catch (JSONException impossible) {
                // All keys are non-null constants and JSONObject.NULL is valid.
            }
        }
    }

    private static int percent(int value, int max) {
        if (max <= 0) throw new IllegalArgumentException("Invalid range");
        return Math.max(0, Math.min(100, Math.round(100f * value / max)));
    }

    private static int volume(Context context, int stream) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        return percent(audio.getStreamVolume(stream), audio.getStreamMaxVolume(stream));
    }

    public static JSONObject collectDeviceSnapshot(Context context) {
        JSONObject result = new JSONObject();
        collect(result, "brightness_percent", () -> percent(Settings.System.getInt(
                context.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS), 255));
        collect(result, "is_dark_mode", () ->
                (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES);
        collect(result, "media_volume_percent", () -> volume(context, AudioManager.STREAM_MUSIC));
        collect(result, "ring_volume_percent", () -> volume(context, AudioManager.STREAM_RING));

        NetworkCapabilities capabilities = null;
        try {
            ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
            capabilities = manager.getNetworkCapabilities(manager.getActiveNetwork());
        } catch (RuntimeException unavailable) {
            // Use offline defaults when network state is inaccessible.
        }
        final NetworkCapabilities network = capabilities;
        collect(result, "is_internet_connected", () -> network != null
                && network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
        collect(result, "connection_type", () -> {
            if (network != null && network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                return "WIFI";
            if (network != null && network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
                return "MOBILE_DATA";
            return "NONE";
        });
        collect(result, "free_storage_mb", () ->
                new StatFs(Environment.getDataDirectory().getAbsolutePath())
                        .getAvailableBytes() / (1024L * 1024L));
        collect(result, "battery_percent", () -> {
            int value = context.getSystemService(BatteryManager.class)
                    .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            return value >= 0 && value <= 100 ? value : JSONObject.NULL;
        });
        return result;
    }
}
