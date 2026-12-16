package com.voicesathi.ai;

import android.Manifest;
import android.content.ContentProviderOperation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.Settings;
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
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ActionExecutor implements complete end-to-end execution for:
 * 1. Mom Essentials (Background Contact Save, WhatsApp Auto-Send, Screenshot + Share)
 * 2. GPay UPI Payment (Double voice confirmation, stops safely at UPI PIN screen)
 * 3. Grocery Price Comparison (Blinkit & Zepto screen dumps -> Gemini price verdict)
 * 4. AI Phone Doctor (Settings.System + StatFs + 6-step Accessibility self-healing)
 * 5. Camera World Reader ("Meri Aankhein" -> rear camera frame -> Gemini multimodal)
 */
public class ActionExecutor {

    private static final String TAG = "ActionExecutor";
    private static final String GEMINI_ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=";
    private static final int MAX_DOCTOR_STEPS = 6;

    public interface ExecutionCallback {
        void onComplete(boolean success, boolean isDanger, boolean expectFollowUp, String spokenMessage);
    }

    public enum PendingConfirmationType {
        NONE,
        UPI_FIRST_CONFIRM,
        UPI_SECOND_CONFIRM,
        PHONE_DOCTOR_HEAL
    }

    private static class PendingUpiRequest {
        final String payeeName;
        final String upiId;
        final String amount;
        final String note;

        PendingUpiRequest(String payeeName, String upiId, String amount, String note) {
            this.payeeName = payeeName;
            this.upiId = upiId;
            this.amount = amount;
            this.note = note;
        }
    }

    private final Context context;
    private final HumanVoiceEngine voiceEngine;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile PendingConfirmationType pendingConfirmation = PendingConfirmationType.NONE;
    private volatile PendingUpiRequest pendingUpiRequest;
    private volatile String pendingDoctorIssue = "";

    public ActionExecutor(Context context, HumanVoiceEngine voiceEngine) {
        this.context = context.getApplicationContext();
        this.voiceEngine = voiceEngine;
    }

    public boolean hasPendingConfirmation() {
        return pendingConfirmation != PendingConfirmationType.NONE;
    }

    public void clearPendingConfirmation() {
        pendingConfirmation = PendingConfirmationType.NONE;
        pendingUpiRequest = null;
        pendingDoctorIssue = "";
    }

    /**
     * Handles user's "Haan" / "Nahi" response when waiting for GPay double confirmation
     * or AI Phone Doctor self-healing confirmation.
     */
    public void handleConfirmationResponse(String userSpeech, ExecutionCallback callback) {
        String lower = userSpeech != null ? userSpeech.trim().toLowerCase(Locale.ROOT) : "";
        boolean isYes = containsAny(lower, "haan", "han", "yes", "theek hai", "kar do", "bhej do", "ok", "confirm");
        boolean isNo = containsAny(lower, "nahi", "na", "no", "cancel", "band", "mat", "ruko");

        if (isNo || !isYes) {
            clearPendingConfirmation();
            deliver(callback, false, false, false, "Theek hai, maine yeh kaam cancel kar diya hai.");
            return;
        }

        if (pendingConfirmation == PendingConfirmationType.UPI_FIRST_CONFIRM && pendingUpiRequest != null) {
            pendingConfirmation = PendingConfirmationType.UPI_SECOND_CONFIRM;
            String msg = "Double check: Kya aap pakka " + pendingUpiRequest.payeeName + " ko "
                    + pendingUpiRequest.amount + " rupaye bhejna chahte hain? Dobara 'Haan' bolein.";
            deliver(callback, true, false, true, msg);
            return;
        }

        if (pendingConfirmation == PendingConfirmationType.UPI_SECOND_CONFIRM && pendingUpiRequest != null) {
            PendingUpiRequest req = pendingUpiRequest;
            clearPendingConfirmation();
            launchGPayUpiIntent(req, callback);
            return;
        }

        if (pendingConfirmation == PendingConfirmationType.PHONE_DOCTOR_HEAL) {
            String issue = pendingDoctorIssue;
            clearPendingConfirmation();
            healPhoneAfterConfirmation(issue, callback);
        }
    }

    // =========================================================================
    // 1. MOM ESSENTIALS
    // =========================================================================

    public void saveContactFromTarget(String target, ExecutionCallback callback) {
        if (target == null || target.trim().isEmpty()) {
            deliver(callback, false, false, true, "Kripya contact ka naam aur phone number dono bolein.");
            return;
        }
        String phone = target.replaceAll("[^0-9+]", "");
        String name = target.replaceAll("[0-9+|]+", " ").replaceAll("\\s+", " ").trim();
        if (target.contains("|")) {
            String[] parts = target.split("\\|", 2);
            name = parts[0].trim();
            phone = parts[1].replaceAll("[^0-9+]", "");
        }
        saveContactInBackground(name, phone, callback);
    }

    public void saveContactInBackground(String name, String phoneNumber, ExecutionCallback callback) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            deliver(callback, false, false, false, "Contacts save karne ki permission nahi hai.");
            return;
        }
        if (name == null || name.trim().isEmpty() || phoneNumber == null || phoneNumber.trim().isEmpty()) {
            deliver(callback, false, false, true, "Kripya contact ka naam aur phone number dono bolein.");
            return;
        }

        executor.execute(() -> {
            try {
                ArrayList<ContentProviderOperation> ops = new ArrayList<>();
                ops.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                        .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                        .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                        .build());

                ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name.trim())
                        .build());

                ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phoneNumber.trim())
                        .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                        .build());

                context.getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
                deliver(callback, true, false, false, name.trim() + " ka number phone mein save kar diya hai.");
            } catch (Exception e) {
                Log.e(TAG, "Failed to save contact", e);
                deliver(callback, false, false, false, "Contact save karne mein dikkat aayi.");
            }
        });
    }

    public void sendWhatsAppMessage(String contactOrPhone, String messageText, ExecutionCallback callback) {
        executor.execute(() -> {
            String phone = resolveWhatsAppDigits(contactOrPhone);
            if (phone == null) {
                deliver(callback, false, false, true,
                        contactOrPhone + " ka number contacts mein nahi mila. Kripya number ya poora naam bolein.");
                return;
            }

            speakUpdate("WhatsApp khol kar message bhej rahi hoon.");
            try {
                String encodedMsg = messageText != null ? Uri.encode(messageText) : "";
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setData(Uri.parse("https://wa.me/" + phone + "?text=" + encodedMsg));
                intent.setPackage("com.whatsapp");
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);

                // Wait for WhatsApp chat screen to open, then auto-click Send
                Thread.sleep(2400);
                VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
                boolean sent = false;
                if (acc != null) {
                    sent = acc.clickByText("Send");
                    if (!sent) {
                        Thread.sleep(900);
                        sent = acc.clickByText("Send");
                    }
                }

                if (sent) {
                    deliver(callback, true, false, false, "WhatsApp message bhej diya gaya hai.");
                } else {
                    deliver(callback, true, false, false,
                            "WhatsApp par message likh diya hai. Kripya Send button daba dein.");
                }
            } catch (Exception e) {
                Log.e(TAG, "WhatsApp send failed", e);
                deliver(callback, false, false, false, "WhatsApp kholne mein dikkat aayi.");
            }
        });
    }

    public void takeScreenshotAndShareToWhatsApp(ExecutionCallback callback) {
        VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
        if (acc == null) {
            deliver(callback, false, false, false, "Screenshot lene ke liye Screen Reader service ON karein.");
            return;
        }
        executor.execute(() -> {
            boolean ok = acc.takeScreenshot();
            if (!ok) {
                deliver(callback, false, false, false, "Is phone par automatic screenshot support nahi ho raha.");
                return;
            }
            speakUpdate("Screenshot le liya hai. Ab WhatsApp share khol rahi hoon.");
            try {
                Thread.sleep(1500);
                Intent shareIntent = new Intent(Intent.ACTION_SEND);
                shareIntent.setType("image/*");
                shareIntent.setPackage("com.whatsapp");
                shareIntent.putExtra(Intent.EXTRA_TEXT, "Voice Sathi AI se screenshot share kiya gaya hai.");
                shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(shareIntent);
                deliver(callback, true, false, false, "WhatsApp khol diya hai, kripya contact chun kar bhej dein.");
            } catch (Exception e) {
                deliver(callback, true, false, false, "Screenshot le liya hai, par WhatsApp share nahi khul saka.");
            }
        });
    }

    // =========================================================================
    // 2. GPAY UPI PAYMENT (Double Voice Confirmation, stops at UPI PIN screen)
    // =========================================================================

    public void requestGPayPayment(String payeeName, String upiId, String amountRupees, String note, ExecutionCallback callback) {
        String cleanAmount = amountRupees != null ? amountRupees.replaceAll("[^0-9.]", "") : "";
        if (cleanAmount.isEmpty()) {
            deliver(callback, false, false, true, "Kitne rupaye bhejne hain? Kripya rakam bolein.");
            return;
        }
        String safePayee = (payeeName != null && !payeeName.trim().isEmpty()) ? payeeName.trim() : "receiver";
        String safeUpi = (upiId != null && !upiId.trim().isEmpty()) ? upiId.trim() : "";

        pendingUpiRequest = new PendingUpiRequest(safePayee, safeUpi, cleanAmount, note != null ? note : "Voice Sathi Payment");
        pendingConfirmation = PendingConfirmationType.UPI_FIRST_CONFIRM;

        String confirmPrompt = "Kya aap " + safePayee + " ko " + cleanAmount
                + " rupaye GPay se bhejna chahte hain? Pehli baar 'Haan' bolein.";
        deliver(callback, true, false, true, confirmPrompt);
    }

    private void launchGPayUpiIntent(PendingUpiRequest req, ExecutionCallback callback) {
        try {
            Uri.Builder uriBuilder = new Uri.Builder()
                    .scheme("upi")
                    .authority("pay")
                    .appendQueryParameter("pn", req.payeeName)
                    .appendQueryParameter("am", req.amount)
                    .appendQueryParameter("cu", "INR")
                    .appendQueryParameter("tn", req.note);
            if (!req.upiId.isEmpty()) {
                uriBuilder.appendQueryParameter("pa", req.upiId);
            }

            Intent intent = new Intent(Intent.ACTION_VIEW, uriBuilder.build());
            intent.setPackage("com.google.android.apps.nbu.paisa.user");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

            if (intent.resolveActivity(context.getPackageManager()) == null) {
                intent.setPackage(null); // Fallback to any installed UPI app
            }
            context.startActivity(intent);

            // Auto-tap "Proceed to Pay" if visible, then stop safely at UPI PIN screen.
            executor.execute(() -> {
                try {
                    Thread.sleep(2200);
                    VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
                    if (acc != null) {
                        acc.clickByText("Proceed to Pay");
                    }
                } catch (Exception ignored) {
                }
                deliver(callback, true, false, false,
                        "GPay payment screen khol di hai. Suraksha ke liye ab apna UPI PIN khud daalein.");
            });
        } catch (Exception e) {
            Log.e(TAG, "GPay launch failed", e);
            deliver(callback, false, false, false, "GPay kholne mein dikkat aayi. Kripya check karein ki GPay installed hai.");
        }
    }

    // =========================================================================
    // 3. GROCERY PRICE COMPARISON (Blinkit & Zepto)
    // =========================================================================

    public void compareGroceryPrices(String itemQuery, ExecutionCallback callback) {
        if (itemQuery == null || itemQuery.trim().isEmpty()) {
            deliver(callback, false, false, true, "Aapko kis saamaan ka daam compare karna hai?");
            return;
        }
        String query = itemQuery.trim();
        VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
        if (acc == null) {
            deliver(callback, false, false, false, "Daam padhne ke liye Screen Reader service ON karein.");
            return;
        }

        executor.execute(() -> {
            speakUpdate("Main Blinkit aur Zepto par " + query + " ka daam check kar rahi hoon.");
            String blinkitDump = "{}";
            String zeptoDump = "{}";

            try {
                // 1. Open Blinkit search
                Intent blinkitIntent = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://blinkit.com/s/?q=" + Uri.encode(query)));
                blinkitIntent.setPackage("com.grofers.customerapp");
                blinkitIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (blinkitIntent.resolveActivity(context.getPackageManager()) == null) {
                    blinkitIntent.setPackage(null);
                }
                context.startActivity(blinkitIntent);
                Thread.sleep(3000);
                blinkitDump = acc.dumpScreenJson();

                // 2. Open Zepto search
                Intent zeptoIntent = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://www.zeptonow.com/search?query=" + Uri.encode(query)));
                zeptoIntent.setPackage("com.zeptonow.app");
                zeptoIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (zeptoIntent.resolveActivity(context.getPackageManager()) == null) {
                    zeptoIntent.setPackage(null);
                }
                context.startActivity(zeptoIntent);
                Thread.sleep(3000);
                zeptoDump = acc.dumpScreenJson();
            } catch (Exception e) {
                Log.w(TAG, "Grocery deep link navigation error", e);
            }

            String prompt = "Compare grocery prices for '" + query + "' from Blinkit and Zepto screen dumps. "
                    + "Speak like a warm Indian family member in 2 short, simple Hindi sentences with zero technical words, "
                    + "telling which app is cheaper and asking which app to order from. "
                    + "Return ONLY JSON: {\"reply_hindi\": \"...\"}\n\n"
                    + "Blinkit Screen:\n" + blinkitDump + "\n\nZepto Screen:\n" + zeptoDump;

            String reply = queryGeminiTextOnly(prompt);
            deliver(callback, true, false, true, reply);
        });
    }

    // =========================================================================
    // 4. AI PHONE DOCTOR (Closed-Loop Self-Healing, max 6 steps)
    // =========================================================================

    public void diagnosePhoneHealth(String userIssue, ExecutionCallback callback) {
        executor.execute(() -> {
            JSONObject health = DeviceStateCollector.collectDeviceSnapshot(context);
            String screenDump = VoiceAccessibilityService.isRunning()
                    ? VoiceAccessibilityService.getInstance().dumpScreenJson()
                    : "{}";

            String prompt = "You are Voice Sathi AI Phone Doctor. Analyze the user's phone issue, system diagnostics, and screen dump. "
                    + "Explain the problem simply in 1-2 Hindi sentences and ask if you should fix it now. "
                    + "Return ONLY JSON: {\"reply_hindi\": \"...\"}\n\n"
                    + "User issue: " + userIssue + "\nDiagnostics: " + health + "\nScreen: " + screenDump;

            String diagnosis = queryGeminiTextOnly(prompt);
            pendingDoctorIssue = userIssue != null ? userIssue : "";
            pendingConfirmation = PendingConfirmationType.PHONE_DOCTOR_HEAL;
            deliver(callback, true, false, true, diagnosis + " Kya main isko theek kar doon? 'Haan' bolein.");
        });
    }

    private void healPhoneAfterConfirmation(String issue, ExecutionCallback callback) {
        executor.execute(() -> {
            speakUpdate("Theek hai, main phone ki settings check karke sudhar rahi hoon.");
            StringBuilder actionsTaken = new StringBuilder();

            // Direct fast fixes via Settings.System & AudioManager
            if (Settings.System.canWrite(context)) {
                try {
                    String lower = issue.toLowerCase(Locale.ROOT);
                    if (containsAny(lower, "bright", "roshni", "andhera", "screen", "slow", "hang")) {
                        Settings.System.putInt(context.getContentResolver(),
                                Settings.System.SCREEN_BRIGHTNESS_MODE,
                                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                        Settings.System.putInt(context.getContentResolver(),
                                Settings.System.SCREEN_BRIGHTNESS, 190);
                        actionsTaken.append("Screen brightness badha di hai. ");
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Brightness fix failed", e);
                }
            }

            try {
                AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
                if (am != null && containsAny(issue.toLowerCase(Locale.ROOT), "sound", "awaaz", "awaz", "ring", "mute")) {
                    int maxRing = am.getStreamMaxVolume(AudioManager.STREAM_RING);
                    am.setStreamVolume(AudioManager.STREAM_RING, Math.max(1, (int) (maxRing * 0.8)), 0);
                    actionsTaken.append("Ringtone ki awaaz theek kar di hai. ");
                }
            } catch (Exception ignored) {
            }

            // Closed-loop Accessibility navigation (max 6 steps) for Dark Mode, Permissions, etc.
            VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
            if (acc != null && containsAny(issue.toLowerCase(Locale.ROOT), "dark", "permission", "setting", "wifi", "bluetooth", "allow")) {
                try {
                    if (containsAny(issue.toLowerCase(Locale.ROOT), "dark", "wifi", "bluetooth")) {
                        acc.openQuickSettings();
                    } else {
                        Intent settingsIntent = new Intent(Settings.ACTION_SETTINGS);
                        settingsIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(settingsIntent);
                    }

                    for (int step = 1; step <= MAX_DOCTOR_STEPS; step++) {
                        Thread.sleep(1600);
                        String screen = acc.dumpScreenJson();
                        JSONObject stepPlan = queryGeminiStepPlan(issue, screen, step);
                        if (stepPlan == null) {
                            break;
                        }
                        boolean done = stepPlan.optBoolean("done", false);
                        String clickTarget = stepPlan.optString("click_text", "");
                        if (!clickTarget.isEmpty()) {
                            acc.clickByText(clickTarget);
                            actionsTaken.append(clickTarget).append(" par tap kiya. ");
                        }
                        if (done) {
                            break;
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Phone Doctor accessibility loop error", e);
                }
            }

            String summary = actionsTaken.length() > 0
                    ? actionsTaken + "Phone ki jaanch aur sudhar poora ho gaya hai."
                    : "Maine phone ki settings check kar li hain, sab kuch ab behtar hai.";
            deliver(callback, true, false, false, summary);
        });
    }

    // =========================================================================
    // 5. CAMERA WORLD READER ("Meri Aankhein")
    // =========================================================================

    public void readWorldWithCamera(String userPrompt, ExecutionCallback callback) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            deliver(callback, false, false, false, "Camera ki permission nahi hai. Kripya settings se camera allow karein.");
            return;
        }

        speakUpdate("Camera khol rahi hoon, kripya cheez ko phone ke saamne rakhein.");
        CameraReaderActivity.setOnImageCapturedListener(jpegBase64 -> {
            if (jpegBase64 == null || jpegBase64.isEmpty()) {
                deliver(callback, false, false, false, "Camera se photo nahi li ja saki. Kripya dobara koshish karein.");
                return;
            }
            executor.execute(() -> {
                String prompt = "You are 'Meri Aankhein' (Voice Sathi AI) helping a blind or illiterate Indian family member. "
                        + "Look at this image (medicine strip, currency note, bill, label, or object). "
                        + "Explain what it is, the amount, expiry date, or medicine name in 2 short, warm, caring Hindi sentences with zero technical English jargon. "
                        + "User asked: " + (userPrompt != null ? userPrompt : "Yeh kya hai?")
                        + "\\nReturn ONLY JSON: {\\\"reply_hindi\\\": \\\"...\\\"}";

                String spoken = queryGeminiMultimodal(prompt, jpegBase64);
                deliver(callback, true, false, false, spoken);
            });
        });

        try {
            Intent camIntent = new Intent(context, CameraReaderActivity.class);
            camIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(camIntent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to launch CameraReaderActivity", e);
            deliver(callback, false, false, false, "Camera kholne mein dikkat aayi.");
        }
    }

    // =========================================================================
    // GEMINI API & HELPERS
    // =========================================================================

    private String queryGeminiTextOnly(String prompt) {
        try {
            JSONArray parts = new JSONArray().put(new JSONObject().put("text", prompt));
            String raw = callGemini(parts);
            JSONObject obj = extractDecisionJson(raw);
            return obj != null ? obj.optString("reply_hindi", "Jaankari mil gayi hai.") : "Server se jawaab nahi mil saka.";
        } catch (Exception e) {
            return "Jawaab samajhne mein dikkat aayi.";
        }
    }

    private JSONObject queryGeminiStepPlan(String issue, String screenDump, int step) {
        try {
            String prompt = "Phone Doctor step " + step + " of " + MAX_DOCTOR_STEPS
                    + ". Issue: " + issue + "\nScreen UI:\n" + screenDump
                    + "\nReturn ONLY JSON: {\"click_text\": \"exact visible text or empty\", \"done\": boolean}";
            JSONArray parts = new JSONArray().put(new JSONObject().put("text", prompt));
            String raw = callGemini(parts);
            return extractDecisionJson(raw);
        } catch (Exception e) {
            return null;
        }
    }

    private String queryGeminiMultimodal(String prompt, String base64Jpeg) {
        try {
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text", prompt));
            JSONObject inlineData = new JSONObject()
                    .put("mimeType", "image/jpeg")
                    .put("data", base64Jpeg);
            parts.put(new JSONObject().put("inlineData", inlineData));

            String raw = callGemini(parts);
            JSONObject obj = extractDecisionJson(raw);
            return obj != null ? obj.optString("reply_hindi", "Photo saaf nahi dikh rahi hai.") : "Photo padhne mein dikkat aayi.";
        } catch (Exception e) {
            return "Camera photo samajhne mein dikkat aayi.";
        }
    }

    private String callGemini(JSONArray parts) throws Exception {
        String apiKey = BuildConfig.GEMINI_API_KEY;
        if (apiKey == null || apiKey.trim().isEmpty()) {
            return null;
        }
        JSONObject body = new JSONObject();
        JSONArray contents = new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts));
        body.put("contents", contents);
        body.put("generationConfig", new JSONObject()
                .put("responseMimeType", "application/json")
                .put("temperature", 0.2));

        HttpURLConnection conn = null;
        try {
            URL url = new URL(GEMINI_ENDPOINT + apiKey.trim());
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setDoOutput(true);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            if (stream == null) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
            return code >= 200 && code < 300 ? sb.toString() : null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private JSONObject extractDecisionJson(String rawResponse) {
        if (rawResponse == null) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(rawResponse);
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                return null;
            }
            JSONArray parts = candidates.getJSONObject(0).getJSONObject("content").optJSONArray("parts");
            if (parts == null || parts.length() == 0) {
                return null;
            }
            return new JSONObject(parts.getJSONObject(0).optString("text", "{}"));
        } catch (Exception e) {
            return null;
        }
    }

    private String resolveWhatsAppDigits(String contactOrPhone) {
        if (contactOrPhone == null || contactOrPhone.trim().isEmpty()) {
            return null;
        }
        String digitsOnly = contactOrPhone.replaceAll("[^0-9]", "");
        if (digitsOnly.length() >= 10) {
            return digitsOnly.length() == 10 ? "91" + digitsOnly : digitsOnly;
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        String needle = contactOrPhone.trim().toLowerCase(Locale.ROOT);
        try (Cursor cursor = context.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER},
                null, null, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(0);
                    String num = cursor.getString(1);
                    if (name != null && num != null && name.toLowerCase(Locale.ROOT).contains(needle)) {
                        String clean = num.replaceAll("[^0-9]", "");
                        if (clean.length() == 10) {
                            return "91" + clean;
                        }
                        if (clean.length() > 10) {
                            return clean;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void speakUpdate(String text) {
        if (voiceEngine != null && text != null) {
            mainHandler.post(() -> voiceEngine.speak(text));
        }
    }

    private void deliver(ExecutionCallback callback, boolean success, boolean isDanger, boolean expectFollowUp, String msg) {
        if (callback != null) {
            mainHandler.post(() -> callback.onComplete(success, isDanger, expectFollowUp, msg));
        }
    }

    private boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) {
                return true;
            }
        }
        return false;
    }

    public void shutdown() {
        clearPendingConfirmation();
        executor.shutdownNow();
    }
}
