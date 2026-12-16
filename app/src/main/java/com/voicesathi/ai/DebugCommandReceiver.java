package com.voicesathi.ai;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileReader;

public class DebugCommandReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String cmd = null;
        if (intent != null) cmd = intent.getStringExtra("command");
        if (cmd == null || cmd.trim().isEmpty()) {
            // read from file fallback
            try (BufferedReader r = new BufferedReader(new FileReader("/data/local/tmp/voice_cmd.txt"))) {
                cmd = r.readLine();
            } catch (Exception e) {
                Log.w("DebugCommandReceiver", "file read fail", e);
            }
        }
        if (cmd == null || cmd.trim().isEmpty()) return;
        FloatingAssistantService.debugRoute(context.getApplicationContext(), cmd.trim());
    }
}