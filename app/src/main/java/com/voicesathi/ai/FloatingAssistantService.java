package com.voicesathi.ai;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Foreground Service with SYSTEM_ALERT_WINDOW & microphone type.
 * Displays a draggable glowing AI orb over all apps, provides haptic + color feedback,
 * and runs a continuous hands-free SpeechRecognizer loop with hi-IN & en-IN fallback.
 */
public class FloatingAssistantService extends Service {

    private static final String TAG = "FloatingAssistantSvc";
    private static final String CHANNEL_ID = "voice_sathi_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final long RESTART_LISTEN_DELAY_MS = 350L;

    public enum OrbState {
        IDLE,       // Passive wake-word listening
        LISTENING,  // Blue + 1 short pulse
        PROCESSING, // Amber/Yellow
        SUCCESS,    // Green + 2 quick pulses
        DANGER      // Red + long pulse (scam/danger warning)
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WindowManager windowManager;
    private View floatingView;
    private View orbOuterGlow;
    private ImageView orbCore;
    private WindowManager.LayoutParams layoutParams;
    private ObjectAnimator pulseAnimator;

    private Vibrator vibrator;
    private HumanVoiceEngine voiceEngine;
    private HybridIntentRouter intentRouter;
    private SpeechRecognizer speechRecognizer;

    private volatile boolean isDestroyed = false;
    private volatile boolean isActiveCommandMode = false;
    private volatile boolean useEnglishFallback = false;
    private volatile boolean isListening = false;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        startForegroundWithMicrophone();

        initVibrator();
        voiceEngine = new HumanVoiceEngine(this);
        intentRouter = new HybridIntentRouter(this, voiceEngine);

        if (Settings.canDrawOverlays(this)) {
            setupFloatingOrb();
        } else {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted; orb overlay skipped");
        }

        mainHandler.postDelayed(this::startListeningLoop, 500L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (floatingView == null && Settings.canDrawOverlays(this)) {
            setupFloatingOrb();
        }
        return START_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForegroundWithMicrophone() {
        Intent openAppIntent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, 0, openAppIntent, PendingIntent.FLAG_IMMUTABLE);

        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(getString(R.string.notification_text))
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();

        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            Log.w(TAG, "startForeground with microphone type failed, falling back", e);
            try {
                startForeground(NOTIFICATION_ID, notification);
            } catch (Exception ignored) {
            }
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private void initVibrator() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vibrator = vm != null ? vm.getDefaultVibrator() : null;
            } else {
                vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            }
        } catch (Exception e) {
            Log.w(TAG, "Vibrator init failed", e);
        }
    }

    // -------------------------------------------------------------------------
    // FLOATING ORB OVERLAY & DRAG/TAP HANDLING
    // -------------------------------------------------------------------------

    private void setupFloatingOrb() {
        try {
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (windowManager == null) {
                return;
            }

            floatingView = LayoutInflater.from(this).inflate(R.layout.layout_floating_orb, null);
            orbOuterGlow = floatingView.findViewById(R.id.orb_outer_glow);
            orbCore = floatingView.findViewById(R.id.orb_core);

            int overlayType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            layoutParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);

            layoutParams.gravity = Gravity.TOP | Gravity.START;
            layoutParams.x = 40;
            layoutParams.y = 320;

            floatingView.setOnTouchListener(new OrbTouchListener());
            windowManager.addView(floatingView, layoutParams);
            updateOrbState(OrbState.IDLE, false);
        } catch (Exception e) {
            Log.e(TAG, "Failed to attach floating orb", e);
        }
    }

    private class OrbTouchListener implements View.OnTouchListener {
        private int initialX;
        private int initialY;
        private float initialTouchX;
        private float initialTouchY;
        private long touchDownTime;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            if (layoutParams == null || windowManager == null) {
                return false;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    initialX = layoutParams.x;
                    initialY = layoutParams.y;
                    initialTouchX = event.getRawX();
                    initialTouchY = event.getRawY();
                    touchDownTime = System.currentTimeMillis();
                    return true;

                case MotionEvent.ACTION_MOVE:
                    layoutParams.x = initialX + (int) (event.getRawX() - initialTouchX);
                    layoutParams.y = initialY + (int) (event.getRawY() - initialTouchY);
                    try {
                        windowManager.updateViewLayout(floatingView, layoutParams);
                    } catch (Exception ignored) {
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                    float dx = Math.abs(event.getRawX() - initialTouchX);
                    float dy = Math.abs(event.getRawY() - initialTouchY);
                    long duration = System.currentTimeMillis() - touchDownTime;
                    if (dx < 15 && dy < 15 && duration < 300) {
                        onOrbTapped();
                    }
                    return true;
            }
            return false;
        }
    }

    private PaymentGuide payment;
    private boolean commandBusy;
    private int turn;
    private volatile boolean isSpeaking = false;
    private Runnable ttsWatchdogRunnable;

    private void cancelShoppingTurn() {
        turn++;
        commandBusy = false;
        isSpeaking = false;
        cancelTtsWatchdog();
        isActiveCommandMode = false;
        intentRouter.cancelShopping();
        if (voiceEngine != null) {
            voiceEngine.stop();
        }
        destroyRecognizer();
        updateOrbState(OrbState.IDLE, false);
        scheduleRestartListening(750);
    }

    private void onOrbTapped() {
        if (intentRouter != null && intentRouter.shoppingActive()) {
            cancelShoppingTurn();
            return;
        }
        if (payment != null) {
            payment.tap();
            return;
        }

        // Force-reset TTS, flags, and SpeechRecognizer on orb tap
        turn++;
        commandBusy = false;
        isSpeaking = false;
        cancelTtsWatchdog();
        mainHandler.removeCallbacks(restartRunnable);

        if (voiceEngine != null) {
            voiceEngine.stop();
        }
        if (intentRouter != null) {
            intentRouter.stopAlarm();
        }

        isActiveCommandMode = true;
        updateOrbState(OrbState.LISTENING, true);

        new Handler(Looper.getMainLooper()).post(() -> {
            if (isDestroyed) {
                return;
            }
            destroyRecognizer();
            isListening = false;
            startListeningLoop();
        });
    }

    private void cancelTtsWatchdog() {
        if (ttsWatchdogRunnable != null) {
            mainHandler.removeCallbacks(ttsWatchdogRunnable);
            ttsWatchdogRunnable = null;
        }
    }

    private void speakWithWatchdog(String text, HumanVoiceEngine.SpeechDoneCallback onDone) {
        mainHandler.removeCallbacks(restartRunnable);
        destroyRecognizer();
        cancelTtsWatchdog();

        isSpeaking = true;
        final int expectedTurn = turn;
        final boolean[] completed = {false};

        ttsWatchdogRunnable = () -> {
            if (completed[0] || isDestroyed || expectedTurn != turn) {
                return;
            }
            completed[0] = true;
            Log.w(TAG, "TTS 6s safety watchdog triggered; resetting mic state");
            isSpeaking = false;
            commandBusy = false;
            if (onDone != null) {
                onDone.onSpeechDone();
            } else {
                isActiveCommandMode = false;
                updateOrbState(OrbState.IDLE, false);
                scheduleRestartListening(350L);
            }
        };
        mainHandler.postDelayed(ttsWatchdogRunnable, 6000L);

        if (voiceEngine == null) {
            cancelTtsWatchdog();
            isSpeaking = false;
            if (onDone != null) {
                onDone.onSpeechDone();
            }
            return;
        }

        voiceEngine.speak(text, () -> {
            if (completed[0]) {
                return;
            }
            completed[0] = true;
            cancelTtsWatchdog();
            isSpeaking = false;
            if (onDone != null) {
                onDone.onSpeechDone();
            }
        });
    }

    private void updateOrbState(OrbState state, boolean vibrate) {
        mainHandler.post(() -> {
            int coreColor;
            int glowColor;
            switch (state) {
                case LISTENING:
                    coreColor = ContextCompat.getColor(this, R.color.orb_listening);
                    glowColor = 0x552563EB;
                    startGlowPulse(1.18f, 650);
                    if (vibrate) vibratePattern(new long[]{0, 60});
                    break;
                case PROCESSING:
                    coreColor = ContextCompat.getColor(this, R.color.orb_processing);
                    glowColor = 0x55F59E0B;
                    startGlowPulse(1.12f, 450);
                    break;
                case SUCCESS:
                    coreColor = ContextCompat.getColor(this, R.color.orb_success);
                    glowColor = 0x5510B981;
                    stopGlowPulse();
                    if (vibrate) vibratePattern(new long[]{0, 50, 70, 50});
                    break;
                case DANGER:
                    coreColor = ContextCompat.getColor(this, R.color.orb_danger);
                    glowColor = 0x77EF4444;
                    startGlowPulse(1.25f, 300);
                    if (vibrate) vibratePattern(new long[]{0, 450});
                    break;
                case IDLE:
                default:
                    coreColor = ContextCompat.getColor(this, R.color.orb_idle);
                    glowColor = 0x332563EB;
                    stopGlowPulse();
                    break;
            }

            if (orbCore != null && orbCore.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) orbCore.getBackground().mutate()).setColor(coreColor);
            }
            if (orbOuterGlow != null && orbOuterGlow.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) orbOuterGlow.getBackground().mutate()).setColor(glowColor);
            }
        });
    }

    private void startGlowPulse(float scale, long durationMs) {
        if (orbOuterGlow == null) {
            return;
        }
        stopGlowPulse();
        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
                orbOuterGlow,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, scale),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, scale));
        pulseAnimator.setDuration(durationMs);
        pulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnimator.setRepeatMode(ValueAnimator.REVERSE);
        pulseAnimator.start();
    }

    private void stopGlowPulse() {
        if (pulseAnimator != null) {
            pulseAnimator.cancel();
            pulseAnimator = null;
        }
        if (orbOuterGlow != null) {
            orbOuterGlow.setScaleX(1.0f);
            orbOuterGlow.setScaleY(1.0f);
        }
    }

    private void vibratePattern(long[] timings) {
        if (vibrator == null || !vibrator.hasVibrator()) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(timings, -1));
            } else {
                vibrator.vibrate(timings, -1);
            }
        } catch (Exception ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // CONTINUOUS SPEECH RECOGNIZER LOOP (hi-IN + en-IN fallback)
    // -------------------------------------------------------------------------

    private void startListeningLoop() {
        if (isDestroyed || payment != null || commandBusy) {
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "RECORD_AUDIO not granted");
            return;
        }
        if (isSpeaking) {
            return;
        }

        mainHandler.post(() -> {
            if (isDestroyed || isListening || payment != null || commandBusy || voiceEngine.isSpeaking()) {
                return;
            }
            try {
                if (speechRecognizer == null) {
                    if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                        Log.e(TAG, "SpeechRecognizer unavailable on this device");
                        return;
                    }
                    speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
                    speechRecognizer.setRecognitionListener(new AssistantRecognitionListener(speechRecognizer));
                }

                Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                String lang = useEnglishFallback ? "en-IN" : "hi-IN";
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
                intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false); // true + no offline hi-IN pack = ERROR_NETWORK loop
                intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);

                isListening = true;
                if (isActiveCommandMode) {
                    updateOrbState(OrbState.LISTENING, false);
                }
                speechRecognizer.startListening(intent);
            } catch (Exception e) {
                isListening = false;
                Log.e(TAG, "Failed to start SpeechRecognizer", e);
                scheduleRestartListening(1000L);
            }
        });
    }

    private void restartListeningImmediate() {
        mainHandler.post(() -> {
            destroyRecognizer();
            isListening = false;
            startListeningLoop();
        });
    }

    private void scheduleRestartListening(long delayMs) {
        if (isDestroyed) {
            return;
        }
        mainHandler.removeCallbacks(restartRunnable);
        mainHandler.postDelayed(restartRunnable, delayMs);
    }

    private final Runnable restartRunnable = this::startListeningLoop;

    private void destroyRecognizer() {
        try {
            if (speechRecognizer != null) {
                SpeechRecognizer old = speechRecognizer;
                speechRecognizer = null;
                old.cancel();
                old.destroy();
            }
        } catch (Exception ignored) {
        }
        isListening = false;
    }

    private class AssistantRecognitionListener implements RecognitionListener {
        private final SpeechRecognizer source;
        AssistantRecognitionListener(SpeechRecognizer source) { this.source = source; }
        @Override
        public void onReadyForSpeech(Bundle params) {
        }

        @Override
        public void onBeginningOfSpeech() {
        }

        @Override
        public void onRmsChanged(float rmsdB) {
        }

        @Override
        public void onBufferReceived(byte[] buffer) {
        }

        @Override
        public void onEndOfSpeech() {
            if (source != speechRecognizer) return;
            isListening = false;
        }

        @Override
        public void onError(int error) {
            if (source != speechRecognizer || commandBusy || payment != null) return;
            if (intentRouter.shoppingWaiting()) {
                cancelShoppingTurn();
                return;
            }
            isListening = false;
            if (isDestroyed) {
                return;
            }
            // Toggle hi-IN <-> en-IN fallback on recognition/language errors
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                useEnglishFallback = !useEnglishFallback;
            } else if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT
                    || error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                    || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                    || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                destroyRecognizer();
                scheduleRestartListening(3000L); // back off, do not hammer every 500ms
                return;
            }

            if (isActiveCommandMode && error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                isActiveCommandMode = false;
                updateOrbState(OrbState.IDLE, false);
            }
            scheduleRestartListening(500L);
        }

        @Override
        public void onResults(Bundle results) {
            if (source != speechRecognizer || commandBusy || payment != null || voiceEngine.isSpeaking()) return;
            isListening = false;
            ArrayList<String> matches = results != null
                    ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    : null;

            if (matches == null || matches.isEmpty()) {
                if (intentRouter.shoppingWaiting()) {
                    cancelShoppingTurn();
                    return;
                }
                scheduleRestartListening(RESTART_LISTEN_DELAY_MS);
                return;
            }

            String bestTranscript = matches.get(0);
            handleRecognizedSpeech(bestTranscript);
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
        }

        @Override
        public void onEvent(int eventType, Bundle params) {
        }
    }

    private void handleRecognizedSpeech(String transcript) {
        if (transcript == null || transcript.trim().isEmpty()) {
            scheduleRestartListening(RESTART_LISTEN_DELAY_MS);
            return;
        }

        String lower = transcript.trim().toLowerCase(Locale.ROOT);

        if (!isActiveCommandMode) {
            // Passive wake-word mode
            if (containsWakeWord(lower)) {
                String stripped = stripWakeWord(transcript);
                if (stripped.length() >= 3) {
                    // User said wake word + command together (e.g. "Sathi battery kitni hai")
                    processUserCommand(stripped);
                } else {
                    // Wake word only -> greet and enter active command mode
                    isActiveCommandMode = true;
                    updateOrbState(OrbState.LISTENING, true);
                    speakWithWatchdog("Haan ji, boliye?", () -> {
                        if (!isDestroyed) {
                            scheduleRestartListening(350L);
                        }
                    });
                }
            } else {
                scheduleRestartListening(RESTART_LISTEN_DELAY_MS);
            }
            return;
        }

        // Active command mode
        isActiveCommandMode = false;
        processUserCommand(transcript);
    }

    private void processUserCommand(String commandText) {
        if (payment != null) return;
        PaymentRequest request = intentRouter.shoppingActive() ? null : PaymentRequest.parse(commandText);
        if (request != null) {
            payment = new PaymentGuide(this, request, () -> {
                payment = null;
                updateOrbState(OrbState.IDLE, false);
                scheduleRestartListening(750);
            });
            isActiveCommandMode = false;
            mainHandler.removeCallbacks(restartRunnable);
            destroyRecognizer();
            voiceEngine.stop();
            payment.start();
            return;
        }
        int currentTurn = ++turn;
        commandBusy = true;
        mainHandler.removeCallbacks(restartRunnable);
        destroyRecognizer();
        updateOrbState(OrbState.PROCESSING, false);

        intentRouter.route(commandText, result -> {
            if (isDestroyed || payment != null || currentTurn != turn) {
                return;
            }
            if (result.isDangerWarning) {
                updateOrbState(OrbState.DANGER, true);
            } else if (result.isSuccess) {
                updateOrbState(OrbState.SUCCESS, true);
            } else {
                updateOrbState(OrbState.IDLE, false);
            }

            speakWithWatchdog(result.spokenReply, () -> {
                if (isDestroyed || currentTurn != turn) {
                    return;
                }
                commandBusy = false;
                if (intentRouter.shoppingWaiting()) {
                    mainHandler.postDelayed(() -> {
                        if (currentTurn == turn && intentRouter.shoppingWaiting()) cancelShoppingTurn();
                    }, 14000);
                }
                if (result.expectFollowUp) {
                    isActiveCommandMode = true;
                    updateOrbState(OrbState.LISTENING, true);
                } else {
                    isActiveCommandMode = false;
                    updateOrbState(OrbState.IDLE, false);
                }
                scheduleRestartListening(350L);
            });
        });
    }

    private boolean containsWakeWord(String lowerText) {
        return lowerText.contains("sathi")
                || lowerText.contains("saathi")
                || lowerText.contains("bhai")
                || lowerText.contains("साथी")
                || lowerText.contains("भाई");
    }

    private String stripWakeWord(String rawText) {
        return rawText
                .replaceAll("(?i)\\b(sathi|saathi|bhai)\\b", " ")
                .replace("साथी", " ")
                .replace("भाई", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    @Override
    public void onDestroy() {
        if (payment != null) payment.close();
        isDestroyed = true;
        mainHandler.removeCallbacksAndMessages(null);
        stopGlowPulse();
        destroyRecognizer();

        if (voiceEngine != null) {
            voiceEngine.shutdown();
        }
        if (intentRouter != null) {
            intentRouter.shutdown();
        }
        if (floatingView != null && windowManager != null) {
            try {
                windowManager.removeView(floatingView);
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }
}
