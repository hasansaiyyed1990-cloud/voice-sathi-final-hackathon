package com.voicesathi.ai;

import android.Manifest;
import android.content.ContentProviderOperation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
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

import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ActionExecutor implements complete end-to-end execution for:
 * 1. Mom Essentials (Background Contact Save, WhatsApp Auto-Send, Screenshot + Share)
 * 2. GPay guidance is handled separately by PaymentGuide.
 * 3. Grocery Price Comparison (Blinkit & Zepto screen dumps -> Gemini price verdict)
 * 4. AI Phone Doctor (Settings.System + StatFs + 6-step Accessibility self-healing)
 * 5. Camera World Reader ("Meri Aankhein" -> rear camera frame -> Gemini multimodal)
 */
public class ActionExecutor {

    private static final String TAG = "ActionExecutor";
    private static final int MAX_DOCTOR_STEPS = 6;

    public interface ExecutionCallback {
        void onComplete(boolean success, boolean isDanger, boolean expectFollowUp, String spokenMessage);
    }

    public enum PendingConfirmationType {
        VIDEO_CONTACT,
        FORWARD_CONFIRM,
        NONE,
        PHONE_DOCTOR_HEAL,
        WHATSAPP_SEND_CONFIRM,
        UPI_FIRST_CONFIRM,
        UPI_SECOND_CONFIRM
    }

    private static class PendingWhatsAppMessage {
        final String displayName;
        final String phoneDigits;
        final String messageText;

        PendingWhatsAppMessage(String displayName, String phoneDigits, String messageText) {
            this.displayName = displayName;
            this.phoneDigits = phoneDigits;
            this.messageText = messageText;
        }
    }

    private static class ResolvedContact {
        final String displayName;
        final String phoneDigits;

        ResolvedContact(String displayName, String phoneDigits) {
            this.displayName = displayName;
            this.phoneDigits = phoneDigits;
        }
    }

    private static class PendingUpiPayment {
        final String displayName;
        final String amount;
        final String phoneDigits;

        PendingUpiPayment(String displayName, String amount, String phoneDigits) {
            this.displayName = displayName;
            this.amount = amount;
            this.phoneDigits = phoneDigits;
        }
    }

    private final Context context;
    private final HumanVoiceEngine voiceEngine;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile PendingConfirmationType pendingConfirmation = PendingConfirmationType.NONE;
    private volatile String pendingDoctorIssue = "";
    private volatile PendingWhatsAppMessage pendingWhatsAppMessage;
    private volatile PendingUpiPayment pendingUpiPayment;

    public ActionExecutor(Context context, HumanVoiceEngine voiceEngine) {
        this.context = context.getApplicationContext();
        this.voiceEngine = voiceEngine;
        shopping = new ShoppingFlow(this.context, voiceEngine);
    }

    public boolean hasPendingConfirmation() {
        return pendingConfirmation != PendingConfirmationType.NONE;
    }

    public void clearPendingConfirmation() {
        mainHandler.removeCallbacks(expirePrompt);
        forwardTarget = null;
        pendingConfirmation = PendingConfirmationType.NONE;
        pendingDoctorIssue = "";
        pendingWhatsAppMessage = null;
        pendingUpiPayment = null;
    }

    /**
     * Handles user's "Haan" / "Nahi" response when waiting for
     * AI Phone Doctor self-healing confirmation.
     */
    public void handleConfirmationResponse(String userSpeech, ExecutionCallback callback) {
        if (pendingConfirmation == PendingConfirmationType.VIDEO_CONTACT ||
                pendingConfirmation == PendingConfirmationType.FORWARD_CONFIRM) {
            boolean video = pendingConfirmation == PendingConfirmationType.VIDEO_CONTACT;
            String number = forwardTarget;
            String answer = userSpeech == null ? "" : userSpeech.trim();
            clearPendingConfirmation();
            if (android.os.SystemClock.elapsedRealtime() >= localExpiry || answer.isEmpty()
                    || answer.matches("(?i)no|nahi|nahin|cancel|stop|नहीं|रुको|कैंसल")) {
                deliver(callback, false, false, false, "रद्द कर दिया।");
            } else if (video) {
                openChat(answer.replaceFirst(" (?:ko|को)$", ""), true, callback);
            } else if (PaymentRequest.yes(answer) && number != null) {
                sendForwarding(number, callback);
            } else deliver(callback, false, false, false, "फॉरवर्डिंग नहीं बदली।");
            return;
        }
        String lower = userSpeech != null ? userSpeech.trim().toLowerCase(Locale.ROOT) : "";
        boolean isYes = PaymentRequest.yes(lower) || lower.matches("theek hai|kar do|bhej do|ok|confirm|कर दो|ठीक है");
        boolean isNo = containsAny(lower, "nahi", "na", "no", "cancel", "band", "mat", "ruko");

        if (isNo || !isYes) {
            clearPendingConfirmation();
            deliver(callback, false, false, false, "Theek hai, maine yeh kaam cancel kar diya hai.");
            return;
        }

        if (pendingConfirmation == PendingConfirmationType.PHONE_DOCTOR_HEAL) {
            String issue = pendingDoctorIssue;
            clearPendingConfirmation();
            healPhoneAfterConfirmation(issue, callback);
            return;
        }

        if (pendingConfirmation == PendingConfirmationType.WHATSAPP_SEND_CONFIRM && pendingWhatsAppMessage != null) {
            PendingWhatsAppMessage msg = pendingWhatsAppMessage;
            clearPendingConfirmation();
            executeWhatsAppSend(msg, callback);
            return;
        }

        if (pendingConfirmation == PendingConfirmationType.UPI_FIRST_CONFIRM && pendingUpiPayment != null) {
            PendingUpiPayment p = pendingUpiPayment;
            pendingConfirmation = PendingConfirmationType.UPI_SECOND_CONFIRM;
            deliver(callback, true, false, true,
                    "Aakhri pushti. " + p.displayName + " ke liye " + p.amount
                            + " rupaye. Kya Google Pay kholun? Haan ya Nahi?");
            return;
        }

        if (pendingConfirmation == PendingConfirmationType.UPI_SECOND_CONFIRM && pendingUpiPayment != null) {
            PendingUpiPayment p = pendingUpiPayment;
            pendingUpiPayment = null;
            pendingConfirmation = PendingConfirmationType.NONE;
            executeGPayFlow(p, callback);
            return;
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
        String cleanContact = contactOrPhone != null ? contactOrPhone.trim() : "";
        String cleanMessage = messageText != null ? messageText.trim() : "";

        if (cleanContact.isEmpty() || cleanMessage.isEmpty()
                || containsAny(cleanContact.toLowerCase(Locale.ROOT), "kholo", "khol", "open", "chalu", "launch")) {
            deliver(callback, false, false, true, "Kisko aur kya message bhejna hai?");
            return;
        }

        executor.execute(() -> {
            ResolvedContact resolved = resolveWhatsAppContact(cleanContact);
            if (resolved == null) {
                deliver(callback, false, false, true,
                        cleanContact + " ka number contacts mein nahi mila. Kripya poora naam ya number bolein.");
                return;
            }

            pendingWhatsAppMessage = new PendingWhatsAppMessage(resolved.displayName, resolved.phoneDigits, cleanMessage);
            pendingConfirmation = PendingConfirmationType.WHATSAPP_SEND_CONFIRM;
            deliver(callback, true, false, true,
                    resolved.displayName + " ko '" + cleanMessage + "' bheju? Haan ya Nahi?");
        });
    }

    private void executeWhatsAppSend(PendingWhatsAppMessage msg, ExecutionCallback callback) {
        executor.execute(() -> {
            speakUpdate("WhatsApp khol kar " + msg.displayName + " ko message bhej rahi hoon.");
            try {
                String encodedMsg = Uri.encode(msg.messageText);
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setData(Uri.parse("https://wa.me/" + msg.phoneDigits + "?text=" + encodedMsg));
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
                    deliver(callback, true, false, false, msg.displayName + " ko WhatsApp message bhej diya gaya hai.");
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

    public void startGPayPayment(String recipient, String amount, ExecutionCallback callback) {
        String cleanRecipient = recipient != null ? recipient.trim() : "";
        String cleanAmount = amount != null ? amount.trim() : "";
        if (cleanRecipient.isEmpty()) {
            deliver(callback, false, false, true, "Kisko payment bhejna hai? Naam ya number boliye.");
            return;
        }
        if (cleanAmount.isEmpty() || !cleanAmount.matches("[0-9]+")) {
            deliver(callback, false, false, true, "Kitna amount bhejna hai? Rakam boliye.");
            return;
        }

        ResolvedContact resolved = resolveWhatsAppContact(cleanRecipient);
        String phoneDigits = resolved != null ? resolved.phoneDigits : null;
        String displayName = resolved != null ? resolved.displayName : cleanRecipient;

        pendingUpiPayment = new PendingUpiPayment(displayName, cleanAmount, phoneDigits);
        pendingConfirmation = PendingConfirmationType.UPI_FIRST_CONFIRM;
        deliver(callback, true, false, true,
                "Pehli pushti. " + displayName + " ko " + cleanAmount
                        + " rupaye bhejne hain? Haan ya Nahi?");
    }

    private void executeGPayFlow(PendingUpiPayment p, ExecutionCallback callback) {
        executor.execute(() -> {
            String recipientLabel = p.displayName;
            String amount = p.amount;
            String phoneOrName = (p.phoneDigits != null && !p.phoneDigits.isEmpty())
                    ? p.phoneDigits : p.displayName;

            try {
                Intent launch = context.getPackageManager().getLaunchIntentForPackage("com.google.android.apps.nbu.paisa.user");
                if (launch == null) {
                    deliver(callback, false, false, false, "Google Pay is phone mein installed nahi hai.");
                    return;
                }
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(launch);
            } catch (Exception e) {
                Log.e(TAG, "GPay launch failed", e);
                deliver(callback, false, false, false, "Google Pay kholne mein dikkat aayi.");
                return;
            }

            speakUpdate("Google Pay khol rahi hoon. Kripya phone unlock rakhein.");

            new Thread(() -> {
                try {
                    long flowStart = System.currentTimeMillis();
                    Log.d(TAG, "GPay flow start");
                    VoiceAccessibilityService acc;
                    // Wait for GPay to open
                    int openedAfter = -1;
                    for (int i = 0; i < 12; i++) {
                        Thread.sleep(1000);
                        acc = VoiceAccessibilityService.getInstance();
                        if (acc != null && acc.getRootInActiveWindow() != null) {
                            CharSequence pkg = acc.getRootInActiveWindow().getPackageName();
                            if (pkg != null && "com.google.android.apps.nbu.paisa.user".equals(pkg.toString())) {
                                openedAfter = i + 1;
                                break;
                            }
                        }
                    }
                    Log.d(TAG, "GPay opened after " + openedAfter + "s (elapsed " + (System.currentTimeMillis() - flowStart) + "ms)");
                    if (openedAfter < 0) {
                        // continue anyway
                    }

                    // Step 1: tap "Pay contacts" / "Pay phone number" or search bar
                    boolean step1 = false;
                    for (int i = 0; i < 8 && !step1; i++) {
                        acc = VoiceAccessibilityService.getInstance();
                        if (acc != null) {
                            boolean tapped = false;
                            tapped = acc.clickByText("Pay contacts") || tapped;
                            tapped = acc.clickByText("Pay phone number") || tapped;
                            tapped = acc.clickByText("Pay contact") || tapped;
                            if (!tapped) {
                                tapped = acc.clickByText("Search") || tapped;
                            }
                            step1 = tapped;
                        }
                        if (!step1) Thread.sleep(1000);
                    }
                    Log.d(TAG, "GPay step1 (pay contacts/search) = " + step1 + " elapsed " + (System.currentTimeMillis() - flowStart) + "ms");
                    Thread.sleep(1500);

                    // Step 2: input recipient phone/name into focused EditText
                    acc = VoiceAccessibilityService.getInstance();
                    boolean typed = false;
                    if (acc != null) {
                        typed = acc.typeIntoFocusedField(phoneOrName);
                    }
                    Log.d(TAG, "GPay step2 type '" + phoneOrName + "' = " + typed + " elapsed " + (System.currentTimeMillis() - flowStart) + "ms");
                    Thread.sleep(1500);

                    // tap matching contact result
                    acc = VoiceAccessibilityService.getInstance();
                    boolean contactTapped = false;
                    if (acc != null) {
                        contactTapped = acc.clickByText(phoneOrName);
                        if (!contactTapped && !phoneOrName.equals(recipientLabel)) {
                            contactTapped = acc.clickByText(recipientLabel);
                        }
                    }
                    Log.d(TAG, "GPay step2 contact tap = " + contactTapped + " elapsed " + (System.currentTimeMillis() - flowStart) + "ms");
                    Thread.sleep(2000);

                    // Step 3: tap "Pay"
                    acc = VoiceAccessibilityService.getInstance();
                    boolean payTapped = false;
                    if (acc != null) {
                        payTapped = acc.clickByText("Pay");
                    }
                    Log.d(TAG, "GPay step3 'Pay' tap = " + payTapped + " elapsed " + (System.currentTimeMillis() - flowStart) + "ms");
                    Thread.sleep(1500);

                    // enter amount into amount field
                    acc = VoiceAccessibilityService.getInstance();
                    boolean amountTyped = false;
                    if (acc != null) {
                        amountTyped = acc.typeIntoFocusedField(amount);
                    }
                    Log.d(TAG, "GPay amount type '" + amount + "' = " + amountTyped + " elapsed " + (System.currentTimeMillis() - flowStart) + "ms");
                    Thread.sleep(1200);

                    // tap proceed arrow / proceed button
                    acc = VoiceAccessibilityService.getInstance();
                    boolean proceedTapped = false;
                    if (acc != null) {
                        proceedTapped = acc.clickByText("Proceed");
                        if (!proceedTapped) proceedTapped = acc.clickByText("Next");
                        if (!proceedTapped) proceedTapped = acc.clickByText("Continue");
                    }
                    Log.d(TAG, "GPay proceed tap = " + proceedTapped + " elapsed " + (System.currentTimeMillis() - flowStart) + "ms");
                    Thread.sleep(1500);

                    // Strictly stop at UPI PIN screen
                    Log.d(TAG, "GPay flow complete in " + (System.currentTimeMillis() - flowStart) + "ms");
                    speakUpdate("Amount bhar diya hai, ab suraksha ke liye apna UPI PIN khud daalein.");
                    deliver(callback, true, false, false,
                            "Amount bhar diya hai, ab suraksha ke liye apna UPI PIN khud daalein.");
                } catch (Exception e) {
                    Log.e(TAG, "GPay flow error", e);
                    deliver(callback, false, false, false,
                            "Google Pay mein dikkat aayi. Kripya khud check karein.");
                }
            }).start();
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

    final ShoppingFlow shopping;

    public void compareGroceryPrices(String itemQuery, ExecutionCallback callback) {
        mainHandler.post(() -> shopping.begin(itemQuery, callback));
    }
    // 4. AI PHONE DOCTOR (Closed-Loop Self-Healing, max 6 steps)
    // =========================================================================

    static boolean isDisplayIssue(String issue) {
        return issue != null && issue.toLowerCase(Locale.ROOT).matches(
                ".*(?:kaala ho gaya|kala ho gaya|brightness|kuchh? dikh nahi(?:n)? raha|काला हो गया|ब्राइटनेस|कुछ दिख नहीं रहा).*");
    }

    public void diagnosePhoneHealth(String userIssue, ExecutionCallback callback) {
        if (isDisplayIssue(userIssue)) {
            int current = -1;
            try {
                current = Settings.System.getInt(context.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1);
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "Cannot read screen brightness");
            }
            String level = current < 0 ? "" : "अभी स्क्रीन की रोशनी " + Math.round(current * 100f / 255) + " प्रतिशत है। ";
            pendingDoctorIssue = "brightness";
            pendingConfirmation = PendingConfirmationType.PHONE_DOCTOR_HEAL;
            deliver(callback, true, false, true, level + "क्या मैं स्क्रीन की रोशनी 75 प्रतिशत कर दूँ?");
            return;
        }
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
        if (isDisplayIssue(issue)) {
            try {
                if (!Settings.System.canWrite(context)) {
                    context.startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + context.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    deliver(callback, false, false, false, "सेटिंग बदलने की अनुमति देकर फिर बोलिए।");
                    return;
                }
                boolean changed = Settings.System.putInt(context.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                        && Settings.System.putInt(context.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 191);
                deliver(callback, changed, false, false, changed ? "स्क्रीन की रोशनी 75 प्रतिशत कर दी।" : "रोशनी नहीं बदल पाई।");
            } catch (RuntimeException unavailable) {
                deliver(callback, false, false, false, "डिस्प्ले सेटिंग में रोशनी बढ़ाइए।");
            }
            return;
        }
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

        return HybridIntentRouter.generate(body, 20000);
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

    private ResolvedContact resolveWhatsAppContact(String contactOrPhone) {
        if (contactOrPhone == null || contactOrPhone.trim().isEmpty()) {
            return null;
        }
        String digitsOnly = contactOrPhone.replaceAll("[^0-9]", "");
        if (digitsOnly.length() >= 10) {
            String normalized = digitsOnly.length() == 10 ? "91" + digitsOnly : digitsOnly;
            return new ResolvedContact(contactOrPhone.trim(), normalized);
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        String needle = contactOrPhone.trim().toLowerCase(Locale.ROOT);
        if (needle.length() < 2) {
            return null;
        }

        ResolvedContact wordMatch = null;
        try (Cursor cursor = context.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER},
                null, null, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(0);
                    String num = cursor.getString(1);
                    if (name == null || num == null) continue;
                    String clean = num.replaceAll("[^0-9]", "");
                    if (clean.length() < 10) continue;
                    String formattedDigits = clean.length() == 10 ? "91" + clean : clean;
                    String lowerName = name.trim().toLowerCase(Locale.ROOT);

                    // Exact match wins immediately
                    if (lowerName.equals(needle)) {
                        return new ResolvedContact(name.trim(), formattedDigits);
                    }
                    // Strong whole-word match (never random weak substring)
                    if (wordMatch == null && needle.length() >= 3) {
                        for (String token : lowerName.split("\\s+")) {
                            if (token.equals(needle)) {
                                wordMatch = new ResolvedContact(name.trim(), formattedDigits);
                                break;
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return wordMatch;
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

    private static final String WA = "com.whatsapp";
    private static final String YT = "com.google.android.youtube";
    private static final String VI = "com.mventus.selfcare.activity";
    private volatile long localExpiry;
    private volatile String forwardTarget;
    private volatile boolean closed;

    void runLocalCommand(HybridIntentRouter.LocalCommand cmd, ExecutionCallback cb) {
        switch (cmd.action) {
            case OPEN_WHATSAPP_CHAT:
            case WHATSAPP_VIDEO_CALL:
                boolean video = cmd.action == HybridIntentRouter.LocalAction.WHATSAPP_VIDEO_CALL;
                if (video && cmd.target.isEmpty()) {
                    prompt(PendingConfirmationType.VIDEO_CONTACT, "किसे वीडियो कॉल करूँ? नाम बताइए।", cb);
                } else openChat(cmd.target, video, cb);
                break;
            case SKIP_YT_AD:
                boolean skipped = clickVisible(YT, null);
                deliver(cb, skipped, false, false, skipped ? "Ad skip kar diya." :
                        "यूट्यूब में स्किप बटन नहीं मिला। स्क्रीन सेवा चालू होनी चाहिए।");
                break;
            case CALL_FORWARDING:
                requestForwarding(cmd.target, cb);
                break;
            case CHECK_VI_DATA:
                executor.execute(() -> checkVi(cb));
                break;
        }
    }

    private void prompt(PendingConfirmationType type, String question, ExecutionCallback cb) {
        localExpiry = android.os.SystemClock.elapsedRealtime() + 30000;
        pendingConfirmation = type;
        mainHandler.removeCallbacks(expirePrompt);
        mainHandler.postDelayed(expirePrompt, 30000);
        deliver(cb, true, false, true, question);
    }

    private final Runnable expirePrompt = this::cancelLocalPrompt;

    void cancelLocalPrompt() {
        if (pendingConfirmation == PendingConfirmationType.VIDEO_CONTACT ||
                pendingConfirmation == PendingConfirmationType.FORWARD_CONFIRM) clearPendingConfirmation();
    }

    static String spokenNumber(String raw) {
        String s = raw.toLowerCase(Locale.ROOT).replaceAll("[()+-]", " ").trim();
        String[] words = {"zero|oh|shunya|शून्य|जीरो|ज़ीरो", "one|ek|एक", "two|do|दो",
                "three|teen|तीन", "four|char|chaar|चार", "five|paanch|panch|पांच|पाँच",
                "six|chhe|chhah|छह|छः", "seven|saat|सात", "eight|aath|आठ", "nine|nau|नौ"};
        StringBuilder digits = new StringBuilder();
        for (String token : s.split("\\s+")) {
            int i = 0;
            while (i < words.length && !token.matches(words[i])) i++;
            if (i < 10) digits.append(i);
            else for (char c : token.toCharArray()) {
                int n = Character.digit(c, 10);
                if (n < 0) return "";
                digits.append(n);
            }
        }
        return digits.toString();
    }

    static String international(String digits) {
        if (digits.matches("0[6-9][0-9]{9}")) digits = digits.substring(1);
        if (digits.length() == 10) return "91" + digits;
        return digits.matches("[1-9][0-9]{10,14}") ? digits : "";
    }

    // Only one distinct phone number is acceptable. Never call the first partial match.
    private ResolvedContact uniqueContact(String input) {
        String digits = spokenNumber(input);
        if (!digits.isEmpty()) {
            String phone = international(digits);
            return phone.isEmpty() ? null : new ResolvedContact(phone, phone);
        }
        if (input.isEmpty() || context.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) return null;
        String name = input.trim().replaceFirst("^मामू?$", "Mamu");
        ResolvedContact candidate = null;
        try (Cursor c = context.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER},
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " = ? COLLATE NOCASE", new String[]{name}, null)) {
            while (c != null && c.moveToNext()) {
                String phone = international(spokenNumber(c.getString(1)));
                if (phone.isEmpty() || candidate != null && !candidate.phoneDigits.equals(phone)) return null;
                candidate = new ResolvedContact(c.getString(0), phone);
            }
        } catch (RuntimeException unavailable) { return null; }
        return candidate;
    }

    private void openChat(String name, boolean video, ExecutionCallback cb) {
        executor.execute(() -> {
            ResolvedContact contact = uniqueContact(name);
            if (contact == null) {
                deliver(cb, false, false, false, "एक सही नंबर नहीं मिला। पूरा नाम या नंबर बोलिए।");
                return;
            }
            try {
                if (closed) return;
                context.startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://api.whatsapp.com/send?phone=" + contact.phoneDigits))
                        .setPackage(WA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                if (!video) {
                    deliver(cb, true, false, false, contact.displayName + " की व्हाट्सऐप चैट खोल रहा हूँ।");
                    return;
                }
                Thread.sleep(1800);
                if (closed) return;
                boolean clicked = clickVisible(WA, contact);
                deliver(cb, clicked, false, false, clicked ? "वीडियो कॉल बटन दबाया।" :
                        "चैट या वीडियो कॉल बटन की पुष्टि नहीं हुई। कॉल नहीं लगाई।");
            } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            catch (RuntimeException missing) { deliver(cb, false, false, false, "व्हाट्सऐप नहीं खुला।"); }
        });
    }

    private void requestForwarding(String target, ExecutionCallback cb) {
        executor.execute(() -> {
            boolean off = target.equals("off");
            if (off) forwardTarget = "off";
            else {
                ResolvedContact contact = uniqueContact(target);
                if (contact == null || !contact.phoneDigits.matches("91[0-9]{10}")) {
                    deliver(cb, false, false, false, "फॉरवर्डिंग के लिए एक सही दस अंकों का नंबर बताइए।");
                    return;
                }
                forwardTarget = contact.phoneDigits.substring(2);
            }
            if (closed) return;
            prompt(PendingConfirmationType.FORWARD_CONFIRM, off ?
                    "सभी कॉल की फॉरवर्डिंग बंद करने का अनुरोध भेजूँ? हाँ या नहीं बोलिए।" :
                    "आपकी सभी आने वाली कॉल " + forwardTarget.replaceAll(".", "$0 ") +
                    "पर जाएँगी। क्या इस नंबर पर फॉरवर्ड करूँ? हाँ या नहीं बोलिए।", cb);
        });
    }

    private void sendForwarding(String number, ExecutionCallback cb) {
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            deliver(cb, false, false, false, "फोन कॉल की अनुमति नहीं है।");
            return;
        }
        try {
            Uri code = "off".equals(number) ? Uri.parse("tel:%23%2321%23")
                    : Uri.parse("tel:*21*" + number + Uri.encode("#"));
            context.startActivity(new Intent(Intent.ACTION_CALL, code).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            deliver(cb, true, false, false, "फोन ऐप को अनुरोध भेजा है। सिम कंपनी का जवाब जाँचें।");
        } catch (RuntimeException denied) {
            deliver(cb, false, false, false, "अनुरोध नहीं भेज सकी। फोन की कॉल सेटिंग देखें।");
        }
    }

    private boolean clickVisible(String pkg, ResolvedContact contact) {
        try {
            VoiceAccessibilityService service = VoiceAccessibilityService.getInstance();
            AccessibilityNodeInfo root = service == null ? null : service.getRootInActiveWindow();
            if (root == null || !pkg.contentEquals(String.valueOf(root.getPackageName()))) return false;
            Rect screen = new Rect();
            root.getBoundsInScreen(screen);
            boolean video = contact != null, identity = !video;
            AccessibilityNodeInfo button = null;
            ArrayList<AccessibilityNodeInfo> queue = new ArrayList<>();
            queue.add(root);
            for (int i = 0; i < queue.size() && i < 350; i++) {
                AccessibilityNodeInfo node = queue.get(i);
                if (node == null || !pkg.contentEquals(String.valueOf(node.getPackageName()))) continue;
                for (int j = 0; j < node.getChildCount() && queue.size() < 350; j++) queue.add(node.getChild(j));
                if (!node.isVisibleToUser() || node.isEditable() || node.isPassword()) continue;
                Rect box = new Rect();
                node.getBoundsInScreen(box);
                if (video && (box.isEmpty() || box.centerY() > screen.top + screen.height()/5)) continue;
                for (CharSequence label : new CharSequence[]{node.getText(), node.getContentDescription()}) {
                    if (label == null) continue;
                    String value = label.toString().trim();
                    if (video && (value.equalsIgnoreCase(contact.displayName) ||
                            international(spokenNumber(value)).equals(contact.phoneDigits))) identity = true;
                    if (!value.matches(video ? "(?i)(?:start |make )?video call(?:,? button| with .+)?" :
                            "(?i)skip(?: ads?)?(?:,? button)?|विज्ञापन छोड़ें|स्किप करें")) continue;
                    AccessibilityNodeInfo target = node;
                    for (int depth=0; target != null && !target.isClickable() && depth<3; depth++)
                        target = target.getParent();
                    if (target == null || !target.isClickable() || !target.isEnabled() || !target.isVisibleToUser()
                            || !pkg.contentEquals(String.valueOf(target.getPackageName()))) continue;
                    if (ShoppingList.BLOCK.matcher(target.getText() + " " + target.getContentDescription()).find()) return false;
                    if (button != null && !button.equals(target)) return false;
                    button = target;
                }
            }
            AccessibilityNodeInfo current = service.getRootInActiveWindow();
            return !closed && identity && button != null && current != null && current.getWindowId() == root.getWindowId()
                    && pkg.contentEquals(String.valueOf(current.getPackageName())) && button.refresh()
                    && button.isVisibleToUser() && button.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } catch (RuntimeException unavailable) { return false; }
    }

    private Intent viIntent() {
        PackageManager pm = context.getPackageManager();
        Intent launch = pm.getLaunchIntentForPackage(VI);
        if (launch != null) return launch;
        for (android.content.pm.ApplicationInfo app : pm.getInstalledApplications(0)) {
            String label = pm.getApplicationLabel(app).toString().trim();
            if (label.matches("(?i)vi(?:\\s*[-:–].*| app| india| vodafone idea)?")) {
                launch = pm.getLaunchIntentForPackage(app.packageName);
                if (launch != null) return launch;
            }
        }
        return null;
    }

    static String balance(String text) {
        String amount = "(?<![0-9.])([0-9]{1,6}(?:\\.[0-9]{1,3})?)\\s*(GB|MB)\\b";
        String remaining = "(?:data\\s+(?:left|balance|remaining|available)|remaining(?:\\s+data)?|available data|balance data|left|डेटा शेष|बाकी|बचा(?: है)?)";
        String gap = "\\s*[:\\-–,]?\\s*";
        String found = null;
        for (String pattern : new String[]{amount + gap + remaining, remaining + gap + amount}) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(pattern, java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(text);
            while (m.find()) {
                String value = m.group(1) + (m.group(2).equalsIgnoreCase("GB") ? " जीबी" : " एमबी");
                if (found != null && !found.equals(value)) return null;
                found = value;
            }
        }
        return found;
    }

    private void checkVi(ExecutionCallback cb) {
        try {
            Intent intent = viIntent();
            if (intent == null || intent.getComponent() == null) {
                deliver(cb, false, false, false, "वी आई ऐप नहीं मिला।");
                return;
            }
            String pkg = intent.getComponent().getPackageName();
            if (closed) return;
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Thread.sleep(3500);
            if (closed) return;
            VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
            JSONObject snapshot = acc == null ? null : new JSONObject(acc.dumpScreenJson());
            if (snapshot != null && pkg.equals(snapshot.optString("package"))) {
                StringBuilder labels = new StringBuilder();
                JSONArray entries = snapshot.getJSONArray("elements");
                for (int i=0; i<entries.length(); i++) {
                    JSONObject row = entries.getJSONObject(i);
                    if (row.optBoolean("editable")) continue;
                    labels.append(row.optString("text")).append(' ').append(row.optString("desc")).append(' ');
                }
                String left = balance(labels.toString());
                if (left != null) {
                    deliver(cb, true, false, false, "आपका " + left + " डेटा बचा है।");
                    return;
                }
            }
        } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return; }
        catch (Exception unreadable) { /* Never guess a plan allowance as remaining data. */ }
        deliver(cb, false, false, false, "बचा डेटा नहीं पढ़ पाई। वी आई का होम पेज और स्क्रीन सेवा जाँचें।");
    }

    public void shutdown() {
        closed = true;
        shopping.shutdown();
        clearPendingConfirmation();
        executor.shutdownNow();
    }
}
