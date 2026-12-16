package com.voicesathi.ai;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.PixelFormat;
import android.os.*;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.speech.*;
import android.speech.tts.*;
import android.view.*;
import android.widget.TextView;
import java.util.*;
import java.util.concurrent.*;

final class PaymentGuide {
    static final String GPAY = "com.google.android.apps.nbu.paisa.user";
    enum State { CONTACT, VERIFY, FIRST, SECOND, HANDOFF, PRIVATE, CLOSED }
    private final Context context;
    private final PaymentRequest request;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager windows;
    private final Runnable resume;
    private final ExecutorService lookup = Executors.newSingleThreadExecutor();
    private final Runnable timeout = this::cancel;
    private State state = State.CONTACT;
    private TextToSpeech tts;
    private SpeechRecognizer mic;
    private TextView card;
    private String phone;
    private String utterance;
    private long deadline;
    private GPayPreparation preparation;

    PaymentGuide(Context context, PaymentRequest request, Runnable resume) {
        this.context = context;
        this.request = request;
        this.resume = resume;
        windows = context.getSystemService(WindowManager.class);
    }

    private void arm(int seconds) {
        deadline = SystemClock.elapsedRealtime() + seconds * 1000L;
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, seconds * 1000L);
    }

    void start() {
        arm(20);
        try {
            tts = new TextToSpeech(context, status -> main.post(() -> {
                if (state != State.CONTACT) return;
                if (status != TextToSpeech.SUCCESS) { cancel(); return; }
                tts.setLanguage(new Locale("hi", "IN"));
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    public void onStart(String id) {}
                    public void onDone(String id) { main.post(() -> spoken(id, true)); }
                    public void onError(String id) { main.post(() -> spoken(id, false)); }
                    public void onStop(String id, boolean interrupted) { onError(id); }
                });
                lookup.execute(() -> {
                    String number = findPhone();
                    main.post(() -> showContact(number));
                });
            }));
        } catch (RuntimeException e) { cancel(); }
    }

    private String findPhone() {
        Set<String> matches = new HashSet<>();
        String number = null;
        try (Cursor c = context.getContentResolver().query(Phone.CONTENT_URI,
                new String[]{Phone.CONTACT_ID, Phone.NUMBER},
                Phone.DISPLAY_NAME + " = ? COLLATE NOCASE", new String[]{request.name}, null)) {
            if (c == null) return null;
            while (c.moveToNext()) {
                number = c.getString(1).replaceAll("[ ()-]", "");
                if (!number.matches("(?:\\+91)?[6-9][0-9]{9}")) return null;
                number = number.replaceFirst("^\\+91", "");
                matches.add(c.getLong(0) + ":" + number);
                if (matches.size() > 1) return null;
            }
            return number;
        } catch (RuntimeException e) { return null; }
    }

    private void showContact(String number) {
        if (state != State.CONTACT) return;
        if (number == null || !unlocked()) { cancel(); return; }
        phone = number;
        try {
            card = new TextView(context);
            card.setTextColor(0xffffffff);
            card.setBackgroundColor(0xff102338);
            card.setGravity(Gravity.CENTER);
            card.setPadding(40, 40, 40, 40);
            card.setTextSize(21);
            card.setOnClickListener(v -> cancel());
            windows.addView(card, new WindowManager.LayoutParams(-1, -2,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_SECURE,
                    PixelFormat.TRANSLUCENT));
            ask(State.CONTACT, request.name + " ka number " + phone.replaceAll(".", "$0 ")
                    + "hai, kya yehi sahi hai?");
        } catch (RuntimeException e) { cancel(); }
    }

    private boolean unlocked() {
        return !context.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()
                && context.getSystemService(PowerManager.class).isInteractive();
    }

    private void ask(State next, String message) {
        if (!unlocked() || SystemClock.elapsedRealtime() >= deadline) { cancel(); return; }
        state = next;
        arm(30);
        card.setText(request.name + "\n" + phone + "\n₹" + request.amount + "  •  "
                + request.bank + "\n\n" + message + "\n\nTap to cancel");
        utterance = next.name();
        if (tts.speak(message, TextToSpeech.QUEUE_FLUSH, null, utterance) != TextToSpeech.SUCCESS)
            cancel();
    }

    private void spoken(String id, boolean ok) {
        if (!id.equals(utterance)) return;
        utterance = null;
        if (!ok || !unlocked() || SystemClock.elapsedRealtime() >= deadline) { cancel(); return; }
        if (state == State.HANDOFF) { launch(); return; }
        arm(12);
        try {
            SpeechRecognizer current = SpeechRecognizer.createSpeechRecognizer(context);
            mic = current;
            current.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle b) {}
                public void onBeginningOfSpeech() {}
                public void onRmsChanged(float v) {}
                public void onBufferReceived(byte[] b) {}
                public void onEndOfSpeech() {}
                public void onEvent(int type, Bundle b) {}
                public void onPartialResults(Bundle b) {}
                public void onError(int error) { if (mic == current) cancel(); }
                public void onResults(Bundle b) {
                    if (mic != current) return;
                    ArrayList<String> words = b == null ? null :
                            b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    stopMic();
                    if (words == null || words.isEmpty() || !PaymentRequest.yes(words.get(0))) {
                        cancel();
                        return;
                    }
                    advance();
                }
            });
            current.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1));
        } catch (RuntimeException e) { cancel(); }
    }

    private void advance() {
        String details = request.bank + " bank se ₹" + request.amount;
        switch (state) {
            case CONTACT:
                ask(State.VERIFY, "Kya main " + details + " payment karne ke liye aage badhu?");
                break;
            case VERIFY:
                ask(State.FIRST, "Pehli pushti. " + request.name + " ko " + details + " bhejna hai?");
                break;
            case FIRST:
                ask(State.SECOND, "Aakhri pushti. " + request.name + " ke liye " + details
                        + ". Kya Google Pay kholun?");
                break;
            case SECOND:
                ask(State.HANDOFF, "Google Pay khud unlock karein. PIN kabhi na bolein. "
                        + "Mic band hai. Search box khol kar orb dabayein. "
                        + "Har kadam ke liye orb dabayein. Payment khud karein.");
                break;
            default: cancel();
        }
    }

    private void launch() {
        try {
            Intent intent = context.getPackageManager().getLaunchIntentForPackage(GPAY);
            if (intent == null) { cancel(); return; }
            main.removeCallbacks(timeout);
            removeCard();
            state = State.PRIVATE;
            preparation = new GPayPreparation(request, phone);
            deadline = SystemClock.elapsedRealtime() + 90000;
            main.postDelayed(() -> preparation = null, 90000);
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) { close(); resume.run(); }
    }

    void tap() {
        if (state != State.PRIVATE) { cancel(); return; }
        VoiceAccessibilityService service = VoiceAccessibilityService.getInstance();
        android.view.accessibility.AccessibilityNodeInfo root =
                service == null ? null : service.getRootInActiveWindow();
        if (root != null && unlocked() && GPAY.equals(String.valueOf(root.getPackageName()))
                && preparation != null && SystemClock.elapsedRealtime() < deadline) {
            String prompt = null;
            try { prompt = preparation.next(root); }
            catch (RuntimeException unavailable) { /* Stop on stale or inaccessible UI. */ }
            if (prompt == null) {
                preparation = null;
                prompt = "Screen verify nahi hui. Voice guidance band hai. Google Pay khud check karein.";
            }
            tts.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, "guide");
            return;
        }
        preparation = null;
        if (root == null || !unlocked() || !context.getPackageName().contentEquals(
                String.valueOf(root.getPackageName()))) {
            android.widget.Toast.makeText(context, "Open Voice Sathi, then tap the orb to resume.",
                    android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        close();
        resume.run();
    }

    private void stopMic() {
        SpeechRecognizer old = mic;
        mic = null;
        if (old != null) { old.cancel(); old.destroy(); }
    }

    private void removeCard() {
        if (card != null && card.isAttachedToWindow()) windows.removeViewImmediate(card);
        card = null;
    }

    private void cancel() {
        if (state == State.CLOSED || state == State.PRIVATE) return;
        String reason = phone == null ? "Check Contacts permission and one unique mobile number."
                : "Payment cancelled. No money sent by Voice Sathi.";
        close();
        android.widget.Toast.makeText(context, reason, android.widget.Toast.LENGTH_LONG).show();
        resume.run();
    }

    void close() {
        state = State.CLOSED;
        utterance = null;
        main.removeCallbacksAndMessages(null);
        lookup.shutdownNow();
        stopMic();
        removeCard();
        if (tts != null) { tts.stop(); tts.shutdown(); }
    }
}
