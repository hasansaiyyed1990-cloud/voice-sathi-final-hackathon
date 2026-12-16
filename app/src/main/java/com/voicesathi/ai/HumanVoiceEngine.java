package com.voicesathi.ai;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Natural human-like Hindi TextToSpeech engine.
 * Selects the highest-quality neural/network Hindi voice available on the device,
 * configures warm family-like pitch (1.05f) and speech rate (0.95f),
 * and notifies listeners via onSpeechDone for seamless mic re-activation.
 */
public class HumanVoiceEngine {

    private static final String TAG = "HumanVoiceEngine";
    private static final float WARM_PITCH = 1.05f;
    private static final float WARM_SPEECH_RATE = 0.95f;

    public interface SpeechDoneCallback {
        void onSpeechDone();
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private volatile boolean isInitialized = false;
    private volatile boolean isSpeaking = false;
    private volatile SpeechDoneCallback pendingCallback;
    private volatile String pendingUtteranceId;

    public HumanVoiceEngine(Context context) {
        if (context == null) {
            return;
        }
        Context appContext = context.getApplicationContext();
        try {
            tts = new TextToSpeech(appContext, status -> {
                if (status == TextToSpeech.SUCCESS) {
                    configureBestHindiVoice();
                    isInitialized = true;
                } else {
                    Log.e(TAG, "TextToSpeech initialization failed with status: " + status);
                }
            });

            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {
                    if (!utteranceId.equals(pendingUtteranceId)) return;
                    isSpeaking = true;
                }

                @Override
                public void onDone(String utteranceId) {
                    if (!utteranceId.equals(pendingUtteranceId)) return;
                    isSpeaking = false;
                    notifySpeechDone(utteranceId);
                }

                @Override
                public void onError(String utteranceId) {
                    if (!utteranceId.equals(pendingUtteranceId)) return;
                    isSpeaking = false;
                    notifySpeechDone(utteranceId);
                }

                @Override
                public void onError(String utteranceId, int errorCode) {
                    if (!utteranceId.equals(pendingUtteranceId)) return;
                    isSpeaking = false;
                    notifySpeechDone(utteranceId);
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Failed to create TextToSpeech", e);
        }
    }

    private void configureBestHindiVoice() {
        if (tts == null) {
            return;
        }
        try {
            Locale hindiLocale = new Locale("hi", "IN");
            int langResult = tts.setLanguage(hindiLocale);
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(new Locale("en", "IN"));
            }

            tts.setPitch(WARM_PITCH);
            tts.setSpeechRate(WARM_SPEECH_RATE);

            Voice bestVoice = selectBestHindiVoice();
            if (bestVoice != null) {
                tts.setVoice(bestVoice);
                Log.i(TAG, "Selected Hindi voice: " + bestVoice.getName() + " (quality=" + bestVoice.getQuality() + ")");
            }
        } catch (Exception e) {
            Log.w(TAG, "Error configuring Hindi voice, using defaults", e);
        }
    }

    private Voice selectBestHindiVoice() {
        if (tts == null) {
            return null;
        }
        Set<Voice> voices;
        try {
            voices = tts.getVoices();
        } catch (Exception e) {
            return null;
        }
        if (voices == null || voices.isEmpty()) {
            return null;
        }

        Voice bestVoice = null;
        int bestScore = Integer.MIN_VALUE;

        for (Voice voice : voices) {
            if (voice == null || voice.getLocale() == null) {
                continue;
            }
            Locale loc = voice.getLocale();
            if (!"hi".equalsIgnoreCase(loc.getLanguage())) {
                continue;
            }

            int score = 0;
            if ("IN".equalsIgnoreCase(loc.getCountry())) {
                score += 40;
            }
            if (voice.getQuality() >= Voice.QUALITY_VERY_HIGH) {
                score += 50;
            } else if (voice.getQuality() >= Voice.QUALITY_HIGH) {
                score += 35;
            } else if (voice.getQuality() >= Voice.QUALITY_NORMAL) {
                score += 15;
            }

            if (voice.isNetworkConnectionRequired()) {
                score += 20;
            }

            String name = voice.getName() != null ? voice.getName().toLowerCase(Locale.ROOT) : "";
            if (name.contains("neural") || name.contains("wavenet") || name.contains("network")) {
                score += 30;
            }
            // Prefer warm natural Hindi voices when named
            if (name.contains("hi-in-x-hia") || name.contains("hi-in-x-hid") || name.contains("female")) {
                score += 10;
            }

            if (score > bestScore) {
                bestScore = score;
                bestVoice = voice;
            }
        }
        return bestVoice;
    }

    public void speak(String text) {
        speak(text, null);
    }

    public void speak(String text, SpeechDoneCallback onSpeechDone) {
        if (text == null || text.trim().isEmpty()) {
            if (onSpeechDone != null) {
                mainHandler.post(onSpeechDone::onSpeechDone);
            }
            return;
        }

        if (!isInitialized || tts == null) {
            Log.w(TAG, "TTS not ready yet; skipping speech: " + text);
            if (onSpeechDone != null) {
                mainHandler.post(onSpeechDone::onSpeechDone);
            }
            return;
        }

        try {
            String utteranceId = UUID.randomUUID().toString();
            pendingUtteranceId = utteranceId;
            pendingCallback = onSpeechDone;

            Bundle params = new Bundle();
            params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId);

            isSpeaking = true;
            int result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId);
            if (result == TextToSpeech.ERROR) {
                isSpeaking = false;
                notifySpeechDone(utteranceId);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error during TTS speak", e);
            isSpeaking = false;
            if (onSpeechDone != null) {
                mainHandler.post(onSpeechDone::onSpeechDone);
            }
        }
    }

    private void notifySpeechDone(String utteranceId) {
        if (pendingCallback != null && (pendingUtteranceId == null || pendingUtteranceId.equals(utteranceId))) {
            SpeechDoneCallback callback = pendingCallback;
            pendingCallback = null;
            pendingUtteranceId = null;
            mainHandler.post(callback::onSpeechDone);
        }
    }

    public void stop() {
        try {
            pendingCallback = null;
            pendingUtteranceId = null;
            isSpeaking = false;
            if (tts != null) {
                tts.stop();
            }
        } catch (Exception ignored) {
        }
    }

    public boolean isSpeaking() {
        return isSpeaking;
    }

    public void shutdown() {
        try {
            stop();
            if (tts != null) {
                tts.shutdown();
                tts = null;
            }
            isInitialized = false;
        } catch (Exception e) {
            Log.e(TAG, "Error shutting down TTS", e);
        }
    }
}
