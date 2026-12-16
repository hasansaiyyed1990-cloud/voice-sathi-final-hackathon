package com.voicesathi.ai;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.telephony.SmsManager;
import android.util.Log;

import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * HybridIntentRouter combines:
 * 1) Offline Local Fast-Path (<300ms, no internet required) for Torch, Volume,
 *    Battery, Time/Date, Direct Contact Call, and Emergency SOS.
 * 2) Cloud Gemini Path (gemini-2.5-flash) for WhatsApp, GPay, Blinkit/Zepto,
 *    Screen reading, Camera reading, and AI Phone Doctor troubleshooting.
 */
public class HybridIntentRouter {

    private static final String TAG = "HybridIntentRouter";
    private static final String GEMINI_ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=";

    public static class RouteResult {
        public final String spokenReply;
        public final boolean isSuccess;
        public final boolean isDangerWarning;
        public final boolean expectFollowUp;

        public RouteResult(String spokenReply, boolean isSuccess, boolean isDangerWarning, boolean expectFollowUp) {
            this.spokenReply = spokenReply;
            this.isSuccess = isSuccess;
            this.isDangerWarning = isDangerWarning;
            this.expectFollowUp = expectFollowUp;
        }
    }

    public interface RouteCallback {
        void onResult(RouteResult result);
    }

    private final Context context;
    private final ActionExecutor actionExecutor;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean isTorchOn = false;
    private Ringtone activeAlarmRingtone;

    public HybridIntentRouter(Context context, HumanVoiceEngine voiceEngine) {
        this.context = context.getApplicationContext();
        this.actionExecutor = new ActionExecutor(this.context, voiceEngine);
    }

    public void route(String userSpeech, RouteCallback callback) {
        if (userSpeech == null || userSpeech.trim().isEmpty()) {
            deliverResult(callback, new RouteResult(
                    "Maaf kijiye, mujhe sunai nahi diya. Kripya phir se boliye.",
                    false, false, true));
            return;
        }

        String normalized = userSpeech.trim().toLowerCase(Locale.ROOT);

        // 0. Pending multi-turn voice confirmations (GPay double confirm / Phone Doctor "Haan")
        if (actionExecutor.hasPendingConfirmation()) {
            actionExecutor.handleConfirmationResponse(userSpeech.trim(), (success, isDanger, expectFollowUp, msg) ->
                    deliverResult(callback, new RouteResult(msg, success, isDanger, expectFollowUp)));
            return;
        }

        // 1. Offline Local Fast-Path (<300ms)
        RouteResult offlineResult = tryOfflineFastPath(normalized, userSpeech.trim());
        if (offlineResult != null) {
            deliverResult(callback, offlineResult);
            return;
        }

        // 2. Specialized ActionExecutor Flows (Mom Essentials, GPay, Blinkit/Zepto, Phone Doctor, Camera)
        if (tryActionExecutorFlow(normalized, userSpeech.trim(), callback)) {
            return;
        }

        // 3. Cloud Gemini Path
        if (!hasInternetConnection()) {
            deliverResult(callback, new RouteResult(
                    "Internet nahi chal raha hai. Kripya Wi-Fi ya mobile data on karein.",
                    false, false, false));
            return;
        }

        executor.execute(() -> queryGeminiBrain(userSpeech.trim(), callback));
    }

    private void deliverResult(RouteCallback callback, RouteResult result) {
        if (callback != null) {
            mainHandler.post(() -> callback.onResult(result));
        }
    }

    // -------------------------------------------------------------------------
    // OFFLINE LOCAL FAST-PATH (<300ms)
    // -------------------------------------------------------------------------

    private RouteResult tryOfflineFastPath(String normalized, String rawSpeech) {
        // Emergency SOS
        if (containsAny(normalized, "bachao", "madad karo", "emergency", "sos", "khatra")) {
            return triggerEmergencySos();
        }

        // Stop alarm if ringing
        if (containsAny(normalized, "alarm band", "stop alarm", "band karo alarm")) {
            stopAlarm();
            return new RouteResult("Alarm band kar diya hai. Aap surakshit hain.", true, false, false);
        }

        // Flashlight / Torch
        if (containsAny(normalized, "torch", "flashlight", "flash light", "light jala", "batti jala", "light band", "batti band")) {
            boolean turnOn = !containsAny(normalized, "off", "band", "bujha") && (containsAny(normalized, "on", "jala", "chalu") || !isTorchOn);
            return toggleFlashlight(turnOn);
        }

        // Volume Up / Down
        if (containsAny(normalized, "volume", "awaaz", "awaz", "sound")) {
            if (containsAny(normalized, "badha", "tez", "up", "increase", "zyada", "high")) {
                return adjustVolume(AudioManager.ADJUST_RAISE, "Awaaz badha di hai.");
            } else if (containsAny(normalized, "kam", "dhima", "down", "decrease", "low", "mute")) {
                return adjustVolume(AudioManager.ADJUST_LOWER, "Awaaz kam kar di hai.");
            }
        }

        // Battery Percentage
        if (containsAny(normalized, "battery", "charge", "charging")) {
            return checkBatteryStatus();
        }

        // Current Time / Date
        if (containsAny(normalized, "time", "samay", "baje", "waqt", "date", "tarikh", "tareekh", "aaj kya din")) {
            return getCurrentTimeAndDate(normalized);
        }

        // Direct Phone Call by Contact Name
        if (containsAny(normalized, "call ", "phone ", "kahan call", "ko call", "lagao", "mila")) {
            String contactName = extractContactName(rawSpeech);
            if (contactName != null && !contactName.isEmpty()) {
                return callContactByName(contactName);
            }
        }

        return null;
    }

    private RouteResult toggleFlashlight(boolean enable) {
        try {
            CameraManager cameraManager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (cameraManager == null) {
                return new RouteResult("Torch is phone mein uplabdh nahi hai.", false, false, false);
            }
            for (String cameraId : cameraManager.getCameraIdList()) {
                CameraCharacteristics chars = cameraManager.getCameraCharacteristics(cameraId);
                Boolean hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(hasFlash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraManager.setTorchMode(cameraId, enable);
                    isTorchOn = enable;
                    return new RouteResult(
                            enable ? "Torch chalu kar di hai." : "Torch band kar di hai.",
                            true, false, false);
                }
            }
            return new RouteResult("Back camera flash nahi mila.", false, false, false);
        } catch (Exception e) {
            Log.e(TAG, "Torch error", e);
            return new RouteResult("Torch chalane mein dikkat aayi.", false, false, false);
        }
    }

    private RouteResult adjustVolume(int direction, String reply) {
        try {
            AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audioManager == null) {
                return new RouteResult("Audio control uplabdh nahi hai.", false, false, false);
            }
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI);
            audioManager.adjustStreamVolume(AudioManager.STREAM_RING, direction, 0);
            return new RouteResult(reply, true, false, false);
        } catch (Exception e) {
            Log.e(TAG, "Volume error", e);
            return new RouteResult("Awaaz badalne mein dikkat aayi.", false, false, false);
        }
    }

    private RouteResult checkBatteryStatus() {
        try {
            BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
            if (bm == null) {
                return new RouteResult("Battery ki jaankari nahi mil saki.", false, false, false);
            }
            int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            boolean charging = bm.isCharging();
            String msg = "Phone ki battery " + pct + " pratishat hai"
                    + (charging ? " aur abhi charge ho rahi hai." : ".");
            if (pct <= 15 && !charging) {
                msg += " Kripya charger laga lein.";
            }
            return new RouteResult(msg, true, false, false);
        } catch (Exception e) {
            return new RouteResult("Battery check karne mein dikkat aayi.", false, false, false);
        }
    }

    private RouteResult getCurrentTimeAndDate(String normalized) {
        try {
            Date now = new Date();
            Locale india = new Locale("en", "IN");
            String timeStr = new SimpleDateFormat("hh:mm a", india).format(now);
            String dateStr = new SimpleDateFormat("EEEE, dd MMMM yyyy", india).format(now);
            if (containsAny(normalized, "date", "tarikh", "tareekh", "din")) {
                return new RouteResult("Aaj " + dateStr + " hai, aur samay " + timeStr + " ho raha hai.", true, false, false);
            }
            return new RouteResult("Abhi " + timeStr + " baje hain.", true, false, false);
        } catch (Exception e) {
            return new RouteResult("Samay batane mein dikkat aayi.", false, false, false);
        }
    }

    private String extractContactName(String rawSpeech) {
        String cleaned = rawSpeech
                .replaceAll("(?i)\\b(sathi|saathi|bhai|ko|call|karo|lagao|phone|mila|milao|please|kar|do)\\b", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return cleaned.length() >= 2 ? cleaned : null;
    }

    private RouteResult callContactByName(String contactName) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return new RouteResult("Contacts padhne ki permission nahi hai. Kripya permission dein.", false, false, false);
        }

        String phoneNumber = findPhoneNumberByName(contactName);
        if (phoneNumber == null) {
            return new RouteResult(contactName + " ka number contacts mein nahi mila. Kripya poora naam bolein.", false, false, true);
        }

        try {
            boolean canDirectCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
            Intent intent = new Intent(canDirectCall ? Intent.ACTION_CALL : Intent.ACTION_DIAL);
            intent.setData(Uri.parse("tel:" + Uri.encode(phoneNumber)));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return new RouteResult(contactName + " ko call laga rahi hoon.", true, false, false);
        } catch (Exception e) {
            Log.e(TAG, "Call failed", e);
            return new RouteResult("Call lagane mein dikkat aayi.", false, false, false);
        }
    }

    private String findPhoneNumberByName(String nameQuery) {
        String lowerQuery = nameQuery.toLowerCase(Locale.ROOT);
        Uri uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI;
        String[] projection = {
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
        };
        try (Cursor cursor = context.getContentResolver().query(uri, projection, null, null, null)) {
            if (cursor == null) {
                return null;
            }
            while (cursor.moveToNext()) {
                String displayName = cursor.getString(0);
                String number = cursor.getString(1);
                if (displayName != null && number != null
                        && displayName.toLowerCase(Locale.ROOT).contains(lowerQuery)) {
                    return number.trim();
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Contact query failed", e);
        }
        return null;
    }

    private RouteResult triggerEmergencySos() {
        // 1. Trigger loud alarm
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0);
            }
            Uri alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (alarmUri == null) {
                alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            }
            if (alarmUri != null) {
                activeAlarmRingtone = RingtoneManager.getRingtone(context, alarmUri);
                if (activeAlarmRingtone != null) {
                    activeAlarmRingtone.play();
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "SOS alarm failed", e);
        }

        // 2. Build GPS location message
        String locationLink = getLastKnownLocationLink();
        String sosMessage = "EMERGENCY SOS! Mujhe turant madad chahiye. Meri location: " + locationLink;

        // 3. Send SMS to first emergency/ICE contact if permission granted
        boolean smsSent = false;
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            String emergencyNumber = findEmergencyContactNumber();
            if (emergencyNumber != null) {
                try {
                    SmsManager smsManager = context.getSystemService(SmsManager.class);
                    if (smsManager != null) {
                        smsManager.sendTextMessage(emergencyNumber, null, sosMessage, null, null);
                        smsSent = true;
                    }
                } catch (Exception e) {
                    Log.e(TAG, "SOS SMS failed", e);
                }
            }
        }

        // 4. Launch WhatsApp share fallback with GPS location
        try {
            Intent waIntent = new Intent(Intent.ACTION_VIEW);
            waIntent.setData(Uri.parse("https://wa.me/?text=" + Uri.encode(sosMessage)));
            waIntent.setPackage("com.whatsapp");
            waIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(waIntent);
        } catch (Exception ignored) {
            // WhatsApp not installed or unavailable
        }

        String reply = smsSent
                ? "Emergency SOS chalu! Alarm baja diya hai aur aapki GPS location SMS aur WhatsApp par bhej di hai."
                : "Emergency SOS chalu! Tez alarm baja diya hai aur aapki GPS location WhatsApp par khol di hai.";
        return new RouteResult(reply, false, true, false);
    }

    public void stopAlarm() {
        try {
            if (activeAlarmRingtone != null && activeAlarmRingtone.isPlaying()) {
                activeAlarmRingtone.stop();
            }
        } catch (Exception ignored) {
        }
    }

    private String getLastKnownLocationLink() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return "Location permission unavailable";
        }
        try {
            LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) {
                return "Location unavailable";
            }
            Location loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (loc == null) {
                loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
            }
            if (loc != null) {
                return "https://maps.google.com/?q=" + loc.getLatitude() + "," + loc.getLongitude();
            }
        } catch (Exception ignored) {
        }
        return "Location unavailable";
    }

    private String findEmergencyContactNumber() {
        String[] keywords = {"ice", "emergency", "maa", "papa", "bhai", "home"};
        for (String kw : keywords) {
            String num = findPhoneNumberByName(kw);
            if (num != null) {
                return num;
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // CLOUD GEMINI PATH (gemini-2.5-flash)
    // -------------------------------------------------------------------------

    private void queryGeminiBrain(String userSpeech, RouteCallback callback) {
        String apiKey = BuildConfig.GEMINI_API_KEY;
        if (apiKey == null || apiKey.trim().isEmpty()) {
            deliverResult(callback, new RouteResult(
                    "Gemini API key set nahi hai. Kripya local.properties mein GEMINI_API_KEY daalein.",
                    false, false, false));
            return;
        }

        HttpURLConnection conn = null;
        try {
            JSONObject screenSnapshot = new JSONObject();
            VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
            if (acc != null) {
                screenSnapshot = acc.captureScreenSnapshot();
            }

            JSONObject deviceState = collectDeviceState();
            String systemPrompt =
                    "You are Voice Sathi AI, a warm, street-smart, caring Indian family member helping illiterate, blind, and elderly users. "
                    + "Speak in simple, natural everyday Hindi with ZERO technical English jargon (never say JSON, API, accessibility, UI, permissions, settings dump, or error code). "
                    + "Detect scam/fraud risks (e.g., suspicious UPI PIN requests, fake KYC/lottery links, unknown collect requests) and set is_danger=true. "
                    + "Return ONLY valid JSON with keys: "
                    + "{\"reply_hindi\": string, \"action\": \"NONE|OPEN_APP|CLICK_TEXT|TYPE_TEXT|SCROLL_FORWARD|SCROLL_DOWN|BACK|HOME|SCREENSHOT|QUICK_SETTINGS|SAVE_CONTACT|WHATSAPP_MSG|SHARE_SCREENSHOT|GPAY_PAY|COMPARE_GROCERY|PHONE_DOCTOR_FIX|READ_CAMERA\", "
                    + "\"target\": string, \"is_danger\": boolean, \"expect_reply\": boolean}. "
                    + "For SAVE_CONTACT use target 'Name|Phone'; for WHATSAPP_MSG use 'NameOrPhone|Message'; for GPAY_PAY use 'Payee|Amount'.";

            String userPayload = "User speech: " + userSpeech
                    + "\nLive device state: " + deviceState.toString()
                    + "\nCurrent screen UI: " + screenSnapshot.toString();

            JSONObject requestBody = new JSONObject();
            JSONArray contents = new JSONArray();
            JSONObject userMsg = new JSONObject();
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text", systemPrompt + "\n\n" + userPayload));
            userMsg.put("role", "user");
            userMsg.put("parts", parts);
            contents.put(userMsg);
            requestBody.put("contents", contents);

            JSONObject genConfig = new JSONObject();
            genConfig.put("responseMimeType", "application/json");
            genConfig.put("temperature", 0.3);
            requestBody.put("generationConfig", genConfig);

            URL url = new URL(GEMINI_ENDPOINT + apiKey.trim());
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setDoOutput(true);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(requestBody.toString().getBytes(StandardCharsets.UTF_8));
            }

            int status = conn.getResponseCode();
            InputStream stream = status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream();
            String responseText = readStream(stream);

            if (status < 200 || status >= 300) {
                Log.e(TAG, "Gemini HTTP " + status + ": " + responseText);
                deliverResult(callback, new RouteResult(
                        "Abhi server se jawaab nahi mil pa raha hai. Thodi der baad koshish karein.",
                        false, false, false));
                return;
            }

            parseAndExecuteGeminiResponse(responseText, userSpeech, callback);
        } catch (Exception e) {
            Log.e(TAG, "Gemini request failed", e);
            deliverResult(callback, new RouteResult(
                    "Kaam karne mein kuch samasya aayi. Kripya dobara bolein.",
                    false, false, false));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private void parseAndExecuteGeminiResponse(String rawApiResponse, String userSpeech, RouteCallback callback) {
        try {
            JSONObject root = new JSONObject(rawApiResponse);
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                deliverResult(callback, new RouteResult("Mujhe samajh nahi aaya, kripya phir se bolein.", false, false, true));
                return;
            }
            JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            if (parts == null || parts.length() == 0) {
                deliverResult(callback, new RouteResult("Mujhe samajh nahi aaya, kripya phir se bolein.", false, false, true));
                return;
            }

            String jsonText = parts.getJSONObject(0).optString("text", "{}");
            JSONObject decision = new JSONObject(jsonText);

            String reply = decision.optString("reply_hindi", "Ji, main madad karne ke liye taiyaar hoon.");
            String action = decision.optString("action", "NONE");
            String target = decision.optString("target", "");
            boolean isDanger = decision.optBoolean("is_danger", false);
            boolean expectReply = decision.optBoolean("expect_reply", false);

            if (dispatchGeminiActionToExecutor(action, target, userSpeech, callback)) {
                return;
            }

            executeAccessibilityOrAppAction(action, target);
            deliverResult(callback, new RouteResult(reply, !isDanger, isDanger, expectReply));
        } catch (Exception e) {
            Log.e(TAG, "Failed to parse Gemini JSON", e);
            deliverResult(callback, new RouteResult("Jawaab samajhne mein dikkat aayi. Kripya phir se bolein.", false, false, false));
        }
    }

    private boolean dispatchGeminiActionToExecutor(String action, String target, String userSpeech, RouteCallback callback) {
        if (action == null) {
            return false;
        }
        ActionExecutor.ExecutionCallback execCallback = (success, isDanger, expectFollowUp, msg) ->
                deliverResult(callback, new RouteResult(msg, success, isDanger, expectFollowUp));

        switch (action.toUpperCase(Locale.ROOT)) {
            case "SAVE_CONTACT":
                actionExecutor.saveContactFromTarget(target, execCallback);
                return true;
            case "WHATSAPP_MSG": {
                String[] parts = target != null ? target.split("\\|", 2) : new String[0];
                String contact = parts.length > 0 ? parts[0].trim() : "";
                String msg = parts.length > 1 ? parts[1].trim() : "Namaste";
                actionExecutor.sendWhatsAppMessage(contact, msg, execCallback);
                return true;
            }
            case "SHARE_SCREENSHOT":
                actionExecutor.takeScreenshotAndShareToWhatsApp(execCallback);
                return true;
            case "GPAY_PAY": {
                String[] parts = target != null ? target.split("\\|", 2) : new String[0];
                String payee = parts.length > 0 ? parts[0].trim() : "";
                String amt = parts.length > 1 ? parts[1].replaceAll("[^0-9.]", "") : "";
                actionExecutor.requestGPayPayment(payee, "", amt, "Voice Sathi Payment", execCallback);
                return true;
            }
            case "COMPARE_GROCERY":
                actionExecutor.compareGroceryPrices(target, execCallback);
                return true;
            case "PHONE_DOCTOR_FIX":
                actionExecutor.diagnosePhoneHealth(target != null && !target.isEmpty() ? target : userSpeech, execCallback);
                return true;
            case "READ_CAMERA":
                actionExecutor.readWorldWithCamera(target != null && !target.isEmpty() ? target : userSpeech, execCallback);
                return true;
            default:
                return false;
        }
    }

    private void executeAccessibilityOrAppAction(String action, String target) {
        if (action == null) {
            return;
        }
        VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
        switch (action.toUpperCase(Locale.ROOT)) {
            case "OPEN_APP":
                if (target != null && !target.isEmpty()) {
                    Intent launch = context.getPackageManager().getLaunchIntentForPackage(target);
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(launch);
                    }
                }
                break;
            case "CLICK_TEXT":
                if (acc != null && target != null) {
                    acc.clickByText(target);
                }
                break;
            case "TYPE_TEXT":
                if (acc != null && target != null) {
                    acc.typeIntoFocusedField(target);
                }
                break;
            case "SCROLL_FORWARD":
                if (acc != null) {
                    acc.scrollForward();
                }
                break;
            case "SCROLL_DOWN":
                if (acc != null) {
                    acc.scrollDown();
                }
                break;
            case "BACK":
                if (acc != null) {
                    acc.goBack();
                }
                break;
            case "HOME":
                if (acc != null) {
                    acc.goHome();
                }
                break;
            case "SCREENSHOT":
                if (acc != null) {
                    acc.takeScreenshot();
                }
                break;
            case "QUICK_SETTINGS":
                if (acc != null) {
                    acc.openQuickSettings();
                }
                break;
            default:
                break;
        }
    }

    private JSONObject collectDeviceState() {
        JSONObject state = new JSONObject();
        try {
            BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                state.put("battery_pct", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY));
                state.put("is_charging", bm.isCharging());
            }
            state.put("time", new SimpleDateFormat("hh:mm a", Locale.US).format(new Date()));
            state.put("accessibility_enabled", VoiceAccessibilityService.isRunning());
        } catch (Exception ignored) {
        }
        return state;
    }

    private boolean hasInternetConnection() {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return false;
        }
    }

    private String readStream(InputStream stream) throws Exception {
        if (stream == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    private boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) {
                return true;
            }
        }
        return false;
    }

    private boolean tryActionExecutorFlow(String normalized, String rawSpeech, RouteCallback callback) {
        ActionExecutor.ExecutionCallback execCallback = (success, isDanger, expectFollowUp, msg) ->
                deliverResult(callback, new RouteResult(msg, success, isDanger, expectFollowUp));

        if (containsAny(normalized, "meri aankhein", "camera", "dawai", "medicine", "note padh", "bill padh", "yeh kya hai")) {
            actionExecutor.readWorldWithCamera(rawSpeech, execCallback);
            return true;
        }

        if (containsAny(normalized, "blinkit", "zepto", "sasta", "compare", "daam", "bhav")) {
            String item = rawSpeech.replaceAll("(?i)\\b(blinkit|zepto|par|mein|ka|ke|daam|bhav|compare|sasta|kahan|hai|batao|check|karo)\\b", " ")
                    .replaceAll("\\s+", " ").trim();
            actionExecutor.compareGroceryPrices(item, execCallback);
            return true;
        }

        if (containsAny(normalized, "screenshot")) {
            actionExecutor.takeScreenshotAndShareToWhatsApp(execCallback);
            return true;
        }

        if (containsAny(normalized, "phone doctor", "theek karo", "slow", "hang", "dark mode", "brightness", "storage", "permission")) {
            actionExecutor.diagnosePhoneHealth(rawSpeech, execCallback);
            return true;
        }

        if (containsAny(normalized, "gpay", "google pay", "upi", "paise bhej", "rupaye bhej")) {
            String amount = rawSpeech.replaceAll("[^0-9]", "");
            String payee = rawSpeech.replaceAll("(?i)\\b(gpay|google pay|upi|se|ko|paise|rupaye|bhej|bhejo|do|pay|karo|[0-9]+)\\b", " ")
                    .replaceAll("\\s+", " ").trim();
            actionExecutor.requestGPayPayment(payee, "", amount, "Voice Sathi Payment", execCallback);
            return true;
        }

        if (containsAny(normalized, "whatsapp")) {
            String cleaned = rawSpeech.replaceAll("(?i)\\b(whatsapp|par|mein|ko|message|bhejo|bhej|do|likho)\\b", " ")
                    .replaceAll("\\s+", " ").trim();
            String[] parts = cleaned.split("\\s+", 2);
            String contact = parts.length > 0 ? parts[0] : "";
            String msg = parts.length > 1 ? parts[1] : "Namaste";
            actionExecutor.sendWhatsAppMessage(contact, msg, execCallback);
            return true;
        }

        if (containsAny(normalized, "contact save", "number save", "save contact")) {
            String digits = rawSpeech.replaceAll("[^0-9+]", "");
            String name = rawSpeech.replaceAll("(?i)\\b(contact|number|save|karo|naam|se|[0-9+]+)\\b", " ")
                    .replaceAll("\\s+", " ").trim();
            actionExecutor.saveContactInBackground(name, digits, execCallback);
            return true;
        }

        return false;
    }

    public void shutdown() {
        stopAlarm();
        actionExecutor.shutdown();
        executor.shutdownNow();
    }
}
