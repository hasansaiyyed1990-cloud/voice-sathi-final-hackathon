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
 * 2) Cloud Gemini Path (gemini-2.5-flash) for WhatsApp, Blinkit/Zepto,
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
    private final OfflineApps offlineApps;
    private final SmartGalleryShareManager galleryShareManager;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean isTorchOn = false;
    private Ringtone activeAlarmRingtone;

    public HybridIntentRouter(Context context, HumanVoiceEngine voiceEngine) {
        this.context = context.getApplicationContext();
        this.actionExecutor = new ActionExecutor(this.context, voiceEngine);
        this.offlineApps = new OfflineApps(this.context);
        this.galleryShareManager = new SmartGalleryShareManager(this.context, voiceEngine);
    }

    boolean shoppingActive() { return actionExecutor.shopping.active(); }
    boolean shoppingWaiting() { return actionExecutor.shopping.waiting(); }
    void cancelShopping() { actionExecutor.shopping.reset(); }

    enum LocalAction { OPEN_WHATSAPP_CHAT, WHATSAPP_VIDEO_CALL, SKIP_YT_AD, CALL_FORWARDING, CHECK_VI_DATA }
    static final class LocalCommand {
        final LocalAction action;
        final String target;
        LocalCommand(LocalAction action, String target) {
            this.action = action;
            this.target = target;
        }
    }

    static LocalCommand parseLocalCommand(String raw) {
        String s = raw.toLowerCase(Locale.ROOT).replaceAll("[।.!?]+$", "")
                .replaceAll("whats ?app|व्हाट्सएप|व्हाट्सऐप|वॉट्सऐप|वाट्सएप", "whatsapp")
                .replace("वीडियो कॉल", "video call").replace("चैट", "chat")
                .replaceAll("कॉल फॉरवर्डिंग|कॉल फॉरवर्ड|call forward(?:ing)?", "call forwarding")
                .replaceAll("यूट्यूब|you tube", "youtube").replaceAll("एड|ऐड|विज्ञापन", "ad")
                .replace("स्किप", "skip").replaceAll("खोलो|खोल|ओपन", "open")
                .replaceAll("\\s+", " ").trim().replaceFirst("^please ", "");
        if (s.matches("(?:youtube(?: par| पर)? )?(?:ads? (?:skip|hata|हटा|हटाओ)|skip ads?)(?: kar| karo| kar do| कर| करो| कर दो| do| दो)?"))
            return new LocalCommand(LocalAction.SKIP_YT_AD, "");
        if (s.matches("(?:(?:vi|वीआई|वी आई|वोडाफोन)(?: app| ऐप)?(?: me| mein| में| par| पर)? )?(?:mera |मेरा )?(?:data|डेटा) (?:check(?: kar| karo| kar do)?|चेक(?: कर| करो| कर दो)?|kitna bacha(?: hai)?|कितना बचा(?: है)?)"))
            return new LocalCommand(LocalAction.CHECK_VI_DATA, "");
        if (s.contains("call forwarding")) {
            if (s.matches("call forwarding (?:band|off|बंद|ऑफ)(?: kar| karo| kar do| कर| करो| कर दो)?"))
                return new LocalCommand(LocalAction.CALL_FORWARDING, "off");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "^(.+?) (?:par|pe|पर|पे) call forwarding(?: on)?(?: kar| karo| kar do| कर| करो| कर दो)$").matcher(s);
            String target = m.matches() ? m.group(1).trim() : "";
            return new LocalCommand(LocalAction.CALL_FORWARDING, target.equals("off") ? "" : target);
        }
        if (!s.contains("whatsapp")) return null;
        if (s.contains("video call")) {
            String name = s.replaceFirst("^(?:whatsapp(?: par| pe| पर| पे)? )?", "")
                    .replaceFirst("(?: (?:ko|को))?(?: whatsapp(?: par| pe| पर| पे)?)? ?video call(?: kar| karo| kar do| laga| lagao| laga do| कर| करो| कर दो| लगा| लगाओ| लगा दो)?$", "")
                    .trim();
            if (name.contains("video call")) name = "";
            return new LocalCommand(LocalAction.WHATSAPP_VIDEO_CALL, name);
        }
        if (s.matches("open .+ chat on whatsapp"))
            return new LocalCommand(LocalAction.OPEN_WHATSAPP_CHAT, s.substring(5, s.indexOf(" chat on whatsapp")));
        if (s.matches(".+ (?:ka|ki|का|की) whatsapp chat (?:khol|kholo|open)(?: do| दो)?"))
            return new LocalCommand(LocalAction.OPEN_WHATSAPP_CHAT, s.split(" (?:ka|ki|का|की) whatsapp chat ")[0]);
        return null;
    }

    public void route(String userSpeech, RouteCallback callback) {
        if (userSpeech == null || userSpeech.trim().isEmpty()) {
            deliverResult(callback, new RouteResult(
                    "Maaf kijiye, mujhe sunai nahi diya. Kripya phir se boliye.",
                    false, false, true));
            return;
        }

        String normalized = userSpeech.trim().toLowerCase(Locale.ROOT);

        ActionExecutor.ExecutionCallback shoppingResult = (ok, danger, follow, speech) ->
                deliverResult(callback, new RouteResult(speech, ok, danger, follow));
        if (shoppingActive()) {
            actionExecutor.shopping.reply(userSpeech, shoppingResult);
            return;
        }
        if (ShoppingList.BLOCK.matcher(normalized).find()) {
            actionExecutor.cancelLocalPrompt();
            deliverResult(callback, new RouteResult("यह काम सुरक्षा के लिए रोका गया।", false, true, false));
            return;
        }

        // 0. Pending multi-turn voice confirmations (Gallery Share / Phone Doctor)
        if (galleryShareManager.isActiveWorkflow()) {
            galleryShareManager.handleActiveWorkflowSpeech(userSpeech.trim(), (success, isDanger, expectFollowUp, msg) ->
                    deliverResult(callback, new RouteResult(msg, success, isDanger, expectFollowUp)));
            return;
        }

        if (actionExecutor.hasPendingConfirmation()) {
            actionExecutor.handleConfirmationResponse(userSpeech.trim(), (success, isDanger, expectFollowUp, msg) ->
                    deliverResult(callback, new RouteResult(msg, success, isDanger, expectFollowUp)));
            return;
        }

        LocalCommand local = parseLocalCommand(userSpeech);
        if (local != null) {
            actionExecutor.runLocalCommand(local, shoppingResult);
            return;
        }
        if (ActionExecutor.isDisplayIssue(normalized)) {
            actionExecutor.diagnosePhoneHealth(userSpeech, shoppingResult);
            return;
        }
        if (!containsAny(normalized, "bachao", "madad karo", "emergency", "sos", "khatra")
                && offlineApps.handle(normalized, shoppingResult)) return;

        if (ShoppingList.COMMAND.matcher(normalized).find()
                && !normalized.matches("(?iu).*(whatsapp|व्हाट्सएप|message|भेजो|bhejo|gpay|upi|payment).*")
                && !normalized.matches("(?iu).*(open|kholo|खोलो|खोल दो).*")) {
            actionExecutor.compareGroceryPrices(userSpeech, shoppingResult);
            return;
        }

        // 1. Offline Local Fast-Path (<300ms)
        RouteResult offlineResult = tryOfflineFastPath(normalized, userSpeech.trim());
        if (offlineResult != null) {
            deliverResult(callback, offlineResult);
            return;
        }

        // 2. Specialized ActionExecutor Flows (Mom Essentials, Blinkit/Zepto, Phone Doctor, Camera)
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
        if (containsAny(normalized, "torch", "flashlight", "flash light", "light jala", "batti jala", "light band", "batti band", "टॉर्च")) {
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
        if (nameQuery == null || nameQuery.trim().length() < 2) {
            return null;
        }
        String lowerQuery = nameQuery.trim().toLowerCase(Locale.ROOT);
        Uri uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI;
        String[] projection = {
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
        };
        String wordMatchNumber = null;
        try (Cursor cursor = context.getContentResolver().query(uri, projection, null, null, null)) {
            if (cursor == null) {
                return null;
            }
            while (cursor.moveToNext()) {
                String displayName = cursor.getString(0);
                String number = cursor.getString(1);
                if (displayName == null || number == null) {
                    continue;
                }
                String lowerName = displayName.trim().toLowerCase(Locale.ROOT);
                if (lowerName.equals(lowerQuery)) {
                    return number.trim();
                }
                if (wordMatchNumber == null && lowerQuery.length() >= 3) {
                    for (String token : lowerName.split("\\s+")) {
                        if (token.equals(lowerQuery)) {
                            wordMatchNumber = number.trim();
                            break;
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Contact query failed", e);
        }
        return wordMatchNumber;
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
        if (apiKey == null || apiKey.trim().isEmpty() || apiKey.trim().equals("PASTE_YOUR_AIzaSy_KEY_HERE")) {
            deliverResult(callback, new RouteResult(
                    "Gemini API key set nahi hai. Kripya local.properties mein GEMINI_API_KEY daalein.",
                    false, false, false));
            return;
        }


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
                    + "{\"reply_hindi\": string, \"action\": \"NONE|OPEN_APP|CLICK_TEXT|TYPE_TEXT|SCROLL_FORWARD|SCROLL_DOWN|BACK|HOME|SCREENSHOT|QUICK_SETTINGS|SAVE_CONTACT|WHATSAPP_MSG|SHARE_SCREENSHOT|COMPARE_GROCERY|PHONE_DOCTOR_FIX|READ_CAMERA\", "
                    + "\"target\": string or shopping object, \"is_danger\": boolean, \"expect_reply\": boolean}. "
                    + "For SAVE_CONTACT use target 'Name|Phone'; for WHATSAPP_MSG use 'NameOrPhone|Message'. "
                    + "CRITICAL: If the user only asks to open/launch an app (e.g., 'WhatsApp kholo', 'open WhatsApp', 'YouTube kholo', 'GPay kholo'), "
                    + "ALWAYS use action='OPEN_APP' with the Android package name (com.whatsapp, com.google.android.youtube, com.google.android.apps.nbu.paisa.user, com.grofers.customerapp, com.zeptoconsumerapp) and NEVER WHATSAPP_MSG. "
                    + "Only use WHATSAPP_MSG when BOTH a clear recipient name AND message content are explicitly provided. " + ShoppingList.SCHEMA;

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

            parseAndExecuteGeminiResponse(generate(requestBody, 22000), userSpeech, callback);
        } catch (ApiFailure e) {
            String message = e.status == 429 ? "अभी उपयोग की सीमा पूरी हो गई है। थोड़ी देर बाद कोशिश करें।"
                    : e.status == 403 || e.status == 401 ? "एआई की अनुमति जाँचें।"
                    : "एआई अनुरोध पूरा नहीं हुआ। कोड " + e.status;
            deliverResult(callback, new RouteResult(message, false, false, false));
        } catch (Exception e) {
            Log.e("VoiceSathiAPI", "Gemini connection: " + e.getClass().getSimpleName());
            deliverResult(callback, new RouteResult("कनेक्शन जाँचें। ऐप खोलने के लिए आप ऑफलाइन भी बोल सकते हैं।", false, false, false));
        }
    }
    public static JSONObject parseCleanJson(String rawText) {
        if (rawText == null) {
            return null;
        }
        try {
            String cleaned = rawText
                    .replaceAll("(?i)```json", "")
                    .replace("```", "")
                    .trim();
            int firstBrace = cleaned.indexOf('{');
            int lastBrace = cleaned.lastIndexOf('}');
            if (firstBrace >= 0 && lastBrace > firstBrace) {
                cleaned = cleaned.substring(firstBrace, lastBrace + 1);
            }
            return new JSONObject(cleaned);
        } catch (Exception e) {
            return null;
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
            JSONObject decision = parseCleanJson(jsonText);
            if (decision == null) {
                deliverResult(callback, new RouteResult("Jawaab samajhne mein dikkat aayi. Kripya phir se bolein.", false, false, false));
                return;
            }

            String reply = decision.optString("reply_hindi", "Ji, main madad karne ke liye taiyaar hoon.");
            String action = decision.optString("action", "NONE");
            String target = decision.optString("target", "");
            boolean isDanger = decision.optBoolean("is_danger", false);
            boolean expectReply = decision.optBoolean("expect_reply", false);

            if (isDanger || ShoppingList.BLOCK.matcher(target).find()) {
                deliverResult(callback, new RouteResult("सुरक्षा के लिए रुक गई।", false, true, false));
                return;
            }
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
                execCallback.onComplete(false, false, false, "Payment ke liye naam, rakam aur bank ek saath boliye.");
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

    private static volatile boolean useLite;

    static String generate(JSONObject body, int timeout) throws Exception {
        String key = BuildConfig.GEMINI_API_KEY.trim();
        if (key.isEmpty() || key.equals("PASTE_YOUR_AIzaSy_KEY_HERE")) throw new java.io.IOException("Key missing");
        for (int attempt = 0; attempt < 2; attempt++) {
            boolean lite = useLite || attempt > 0;
            String endpoint = lite ? GEMINI_ENDPOINT.replace("gemini-2.5-flash", "gemini-2.5-flash-lite") : GEMINI_ENDPOINT;
            HttpURLConnection conn = (HttpURLConnection) new URL(endpoint + Uri.encode(key)).openConnection();
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setConnectTimeout(Math.min(8000, timeout));
                conn.setReadTimeout(timeout);
                conn.setDoOutput(true);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int status = conn.getResponseCode();
                String response = readStream(status == 200 ? conn.getInputStream() : conn.getErrorStream());
                if (status == 200) return response;
                String safe = response.replace(key, "[redacted]").replace(Uri.encode(key), "[redacted]");
                for (int i = 0; i < Math.max(1, safe.length()); i += 1000)
                    Log.e("VoiceSathiAPI", "HTTP " + status + " " + safe.substring(i, Math.min(i + 1000, safe.length())));
                if (status == 404 && !lite && response.contains("gemini-2.5-flash")) {
                    useLite = true;
                    continue;
                }
                throw new ApiFailure(status);
            } finally { conn.disconnect(); }
        }
        throw new ApiFailure(404);
    }

    private static final class ApiFailure extends java.io.IOException {
        final int status;
        ApiFailure(int code) { status = code; }
    }

    private static String readStream(InputStream stream) throws Exception {
        if (stream == null) return "";
        StringBuilder text = new StringBuilder();
        try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) text.append(buffer, 0, count);
        }
        return text.toString();
    }

    private String[] parseGPayPaymentCommand(String rawSpeech) {
        if (rawSpeech == null) {
            return null;
        }
        String s = rawSpeech.trim();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?iu)(?:gpay|google\s*pay|upi)\\s+se\\s+(.+?)\\s+ko\\s+(\\d+)\\s*(?:rupaye|rs\\.?|rupay)?\\s*bhej").matcher(s);
        if (m.find()) {
            return new String[]{m.group(1).trim(), m.group(2).trim()};
        }
        m = java.util.regex.Pattern.compile(
                "(?iu)(.+?)\\s+ko\\s+(\\d+)\\s*(?:rupaye|rs\\.?|rupay)?\\s*bhej").matcher(s);
        if (m.find() && containsAny(s.toLowerCase(Locale.ROOT), "gpay", "google pay", "upi")) {
            return new String[]{m.group(1).trim(), m.group(2).trim()};
        }
        return null;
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



        if (containsAny(normalized, "gallery", "photo", "pic", "tasveer", "aadhaar", "aadhar", "diwali")
                && !containsAny(normalized, "meri aankhein", "camera")) {
            galleryShareManager.handleGalleryRequest(rawSpeech, (success, isDanger, expectFollowUp, msg) ->
                    deliverResult(callback, new RouteResult(msg, success, isDanger, expectFollowUp)));
            return true;
        }

        if (containsAny(normalized, "meri aankhein", "camera", "dawai", "medicine", "note padh", "bill padh", "yeh kya hai")) {
            actionExecutor.readWorldWithCamera(rawSpeech, execCallback);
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
            String[] parsed = parseGPayPaymentCommand(rawSpeech);
            if (parsed != null) {
                actionExecutor.startGPayPayment(parsed[0], parsed[1], execCallback);
                return true;
            }
            execCallback.onComplete(false, false, false,
                    "Payment ke liye naam aur rakam boliye, jaise 'gpay se Rahul ko 500 bhej'.");
            return true;
        }

        // SpeechRecognizer hi-IN returns Devanagari, so normalize keywords first,
        // otherwise "मम्मी को व्हाट्सएप पर हाय भेजो" never matches and falls to Gemini.
        String waSpeech = normalized
                .replaceAll("व्हाट्सएप|व्हाट्सऐप|वॉट्सऐप|वाट्सएप", "whatsapp")
                .replaceAll("मैसेज|मेसेज", "message")
                .replaceAll("भेजो|भेज", "bhej")
                .replaceAll("लिखो", "likho").replaceAll("बोलो", "bolo")
                .replaceAll("मम्मी", "mummy").replaceAll("माँ|मां", "maa")
                .replaceAll("(?<![\\p{L}\\p{M}0-9])(?:को|पर|पे|में)(?![\\p{L}\\p{M}0-9])", " ");
        if (containsAny(waSpeech, "whatsapp") && containsAny(waSpeech, "message", "msg", "bhej", "bhejo", "likho", "bolo")) {
            String cleaned = waSpeech.replaceAll("(?i)\\b(whatsapp|par|per|pe|mein|me|ko|message|msg|bhejo|bhej|do|likho|bolo|ki)\\b", " ")
                    .replaceAll("\\s+", " ").trim();
            String[] parts = cleaned.split("\\s+", 2);
            String contact = parts.length > 0 ? parts[0].trim() : "";
            String msg = parts.length > 1 ? parts[1].trim() : "";
            if (contact.isEmpty() || msg.isEmpty()) {
                execCallback.onComplete(false, false, true, "Kisko aur kya message bhejna hai?");
                return true;
            }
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
        offlineApps.shutdown();
        stopAlarm();
        galleryShareManager.shutdown();
        actionExecutor.shutdown();
        executor.shutdownNow();
    }
}
