package com.voicesathi.ai;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import androidx.core.content.ContextCompat;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.label.ImageLabel;
import com.google.mlkit.vision.label.ImageLabeler;
import com.google.mlkit.vision.label.ImageLabeling;
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Smart Gallery Vision & Hybrid WhatsApp Share module:
 * 1. Multi-slot intent parsing (date, visual/document query, recipient, WhatsApp)
 * 2. MediaStore DATE_TAKEN query + Gallery app launch
 * 3. On-device ML Kit Image Labeling + OCR matching + sensitive document detection
 * 4. Accessible Row/Column floating grid overlay + TTS summary
 * 5. Dual hybrid selection (Voice grid coordinates OR physical touch in Gallery)
 * 6. WhatsApp share + contact selection + confirmation (with privacy warning for IDs) + Send
 */
public class SmartGalleryShareManager {

    private static final String TAG = "SmartGalleryShare";
    private static final int MAX_CANDIDATES = 18;

    public interface GalleryCallback {
        void onResult(boolean success, boolean isDanger, boolean expectFollowUp, String spokenMessage);
    }

    public enum WorkflowState {
        IDLE,
        AWAITING_SELECTION,
        AWAITING_RECIPIENT,
        AWAITING_SEND_CONFIRMATION
    }

    public static class GallerySearchIntent {
        public final long startMs;
        public final long endMs;
        public final String dateLabelHindi;
        public final String visualQuery;
        public final String recipientName;

        public GallerySearchIntent(long startMs, long endMs, String dateLabelHindi,
                                   String visualQuery, String recipientName) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.dateLabelHindi = dateLabelHindi;
            this.visualQuery = visualQuery;
            this.recipientName = recipientName;
        }
    }

    private static class MatchedPhoto {
        final Uri uri;
        final boolean isSensitiveDocument;

        MatchedPhoto(Uri uri, boolean isSensitiveDocument) {
            this.uri = uri;
            this.isSensitiveDocument = isSensitiveDocument;
        }
    }

    private static class GridSlot {
        final int index; // 1-based
        final int row;
        final int col;
        final Rect bounds;
        final MatchedPhoto photo;

        GridSlot(int index, int row, int col, Rect bounds, MatchedPhoto photo) {
            this.index = index;
            this.row = row;
            this.col = col;
            this.bounds = bounds;
            this.photo = photo;
        }
    }

    private final Context context;
    private final HumanVoiceEngine voiceEngine;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile WorkflowState state = WorkflowState.IDLE;
    private final List<GridSlot> activeSlots = new ArrayList<>();
    private volatile GridSlot selectedSlot;
    private volatile String pendingRecipient = "";
    private WindowManager windowManager;
    private View gridOverlayView;

    public SmartGalleryShareManager(Context context, HumanVoiceEngine voiceEngine) {
        this.context = context.getApplicationContext();
        this.voiceEngine = voiceEngine;
    }

    public boolean isActiveWorkflow() {
        return state != WorkflowState.IDLE;
    }

    public void cancelWorkflow(GalleryCallback callback) {
        removeGridOverlay();
        unregisterTouchListener();
        state = WorkflowState.IDLE;
        activeSlots.clear();
        selectedSlot = null;
        pendingRecipient = "";
        if (callback != null) {
            deliver(callback, false, false, false, "Theek hai, photo nahi bheji gayi. Maine cancel kar diya hai.");
        }
    }

    // =========================================================================
    // 1. MULTI-SLOT INTENT PARSING & WORKFLOW ENTRY
    // =========================================================================

    public void handleGalleryRequest(String rawSpeech, GalleryCallback callback) {
        if (!hasMediaReadPermission()) {
            deliver(callback, false, false, false,
                    "Gallery ki photos dekhne ki permission nahi hai. Kripya app mein permission allow karein.");
            return;
        }

        GallerySearchIntent parsed = parseGalleryIntent(rawSpeech);
        pendingRecipient = parsed.recipientName;

        executor.execute(() -> {
            speakUpdate(parsed.dateLabelHindi + " ki photos dhoondh rahi hoon.");

            // 2. Date-filtered MediaStore query
            List<Uri> candidates = queryMediaStoreByDate(parsed.startMs, parsed.endMs);
            if (candidates.isEmpty() && parsed.startMs > 0) {
                // Fallback to recent images if exact date had 0 matches
                candidates = queryMediaStoreByDate(0, 0);
            }
            if (candidates.isEmpty()) {
                deliver(callback, false, false, false, "Gallery mein koi photo nahi mili.");
                return;
            }

            // 3. On-device ML Kit Image Labeling + OCR matching
            List<MatchedPhoto> matched = matchImagesWithMlKit(candidates, parsed.visualQuery);
            if (matched.isEmpty()) {
                // Fall back to top 3 candidates from that date so user can still pick
                for (int i = 0; i < Math.min(3, candidates.size()); i++) {
                    matched.add(new MatchedPhoto(candidates.get(i), false));
                }
            }

            // Open device Gallery app so user can also see/touch thumbnails
            openDeviceGalleryApp();
            try {
                Thread.sleep(1800);
            } catch (InterruptedException ignored) {
            }

            // 4. Map to accessible Row/Col grid & render overlay
            buildGridSlotsAndShowOverlay(matched);
            registerTouchListener(callback);
            state = WorkflowState.AWAITING_SELECTION;

            String summary = buildAudioSummary(parsed, activeSlots);
            deliver(callback, true, false, true, summary);
        });
    }

    public void handleActiveWorkflowSpeech(String userSpeech, GalleryCallback callback) {
        String lower = userSpeech != null ? userSpeech.trim().toLowerCase(Locale.ROOT) : "";

        // Clean cancellation at any stage
        if (containsAny(lower, "nahi", "cancel", "mat bhejo", "band karo", "ruko", "chhodo")) {
            cancelWorkflow(callback);
            return;
        }

        if (state == WorkflowState.AWAITING_SELECTION) {
            GridSlot chosen = parseVoiceGridSelection(lower);
            if (chosen == null) {
                deliver(callback, false, false, true,
                        "Samajh nahi aaya kaunsi photo chunni hai. Row aur number bolein, jaise 'Row 2 ki 1st pic', ya photo par touch karein.");
                return;
            }

            // Tap thumbnail coordinate via AccessibilityService
            VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
            if (acc != null && chosen.bounds != null) {
                acc.tapAt(chosen.bounds.centerX(), chosen.bounds.centerY());
            }

            onPhotoSelected(chosen, extractRecipient(userSpeech), callback);
            return;
        }

        if (state == WorkflowState.AWAITING_RECIPIENT) {
            String recipient = extractRecipient(userSpeech);
            if (recipient.isEmpty()) {
                recipient = userSpeech.replaceAll("(?i)\\b(whatsapp|par|ko|bhej|do|send|karo|kar)\\b", " ")
                        .replaceAll("\\s+", " ").trim();
            }
            if (recipient.isEmpty()) {
                deliver(callback, false, false, true, "Kripya bataiye WhatsApp par kisko bhejna hai?");
                return;
            }
            pendingRecipient = recipient;
            launchWhatsAppShareAndAskConfirmation(selectedSlot, pendingRecipient, callback);
            return;
        }

        if (state == WorkflowState.AWAITING_SEND_CONFIRMATION) {
            boolean isYes = containsAny(lower, "haan", "han", "yes", "bhej do", "send", "theek hai", "kar do", "ok");
            if (!isYes) {
                cancelWorkflow(callback);
                return;
            }
            executeFinalWhatsAppSend(callback);
        }
    }

    // =========================================================================
    // 2. INTENT PARSER (Date + Visual Query + Recipient)
    // =========================================================================

    public GallerySearchIntent parseGalleryIntent(String rawSpeech) {
        String text = rawSpeech != null ? rawSpeech : "";
        String lower = text.toLowerCase(Locale.ROOT);

        long startMs = 0;
        long endMs = 0;
        String dateLabel = "Aaj";

        Calendar cal = Calendar.getInstance();
        if (lower.contains("aaj") || lower.contains("today")) {
            startMs = startOfDay(cal);
            endMs = endOfDay(cal);
            dateLabel = "Aaj";
        } else if (lower.contains("kal") || lower.contains("yesterday")) {
            cal.add(Calendar.DAY_OF_YEAR, -1);
            startMs = startOfDay(cal);
            endMs = endOfDay(cal);
            dateLabel = "Kal";
        } else {
            // Match "23 November 2026" or "23 Nov"
            Matcher m = Pattern.compile("(\\d{1,2})\\s+(jan|january|feb|february|mar|march|apr|april|may|jun|june|jul|july|aug|august|sep|sept|september|oct|october|nov|november|dec|december)(?:\\s+(\\d{4}))?",
                    Pattern.CASE_INSENSITIVE).matcher(text);
            if (m.find()) {
                int day = Integer.parseInt(m.group(1));
                int month = parseMonthIndex(m.group(2));
                int year = m.group(3) != null ? Integer.parseInt(m.group(3)) : cal.get(Calendar.YEAR);
                cal.set(year, month, day);
                startMs = startOfDay(cal);
                endMs = endOfDay(cal);
                dateLabel = new SimpleDateFormat("dd MMMM yyyy", new Locale("en", "IN")).format(cal.getTime());
            } else {
                // Match numeric "23/11/2026" or "23-11-2026"
                Matcher num = Pattern.compile("(\\d{1,2})[/-](\\d{1,2})(?:[/-](\\d{2,4}))?").matcher(text);
                if (num.find()) {
                    int day = Integer.parseInt(num.group(1));
                    int month = Math.max(0, Math.min(11, Integer.parseInt(num.group(2)) - 1));
                    int year = num.group(3) != null ? Integer.parseInt(num.group(3)) : cal.get(Calendar.YEAR);
                    if (year < 100) year += 2000;
                    cal.set(year, month, day);
                    startMs = startOfDay(cal);
                    endMs = endOfDay(cal);
                    dateLabel = new SimpleDateFormat("dd MMMM yyyy", new Locale("en", "IN")).format(cal.getTime());
                } else {
                    dateLabel = "Haal hi";
                }
            }
        }

        String recipient = extractRecipient(text);

        // Extract visual query (e.g., "diwali", "aadhaar", "bill", etc.)
        String visualQuery = lower
                .replaceAll("\\d{1,2}\\s+(jan|january|feb|february|mar|march|apr|april|may|jun|june|jul|july|aug|august|sep|sept|september|oct|october|nov|november|dec|december)(\\s+\\d{4})?", " ")
                .replaceAll("\\d{1,2}[/-]\\d{1,2}([/-]\\d{2,4})?", " ")
                .replaceAll("\\b(aaj|kal|today|yesterday|ki|ke|ka|gallery|se|mein|photo|photos|pic|pics|picture|image|send|bhej|bhejo|kar|karo|do|whatsapp|par|ko|dhoondho|nikalo|dikhao)\\b", " ");
        if (!recipient.isEmpty()) {
            visualQuery = visualQuery.replace(recipient.toLowerCase(Locale.ROOT), " ");
        }
        visualQuery = visualQuery.replaceAll("\\s+", " ").trim();

        return new GallerySearchIntent(startMs, endMs, dateLabel, visualQuery, recipient);
    }

    private String extractRecipient(String text) {
        if (text == null) return "";
        Matcher m1 = Pattern.compile("(?i)(?:to|ko)\\s+([A-Za-z]+)").matcher(text);
        if (m1.find()) {
            String candidate = m1.group(1).trim();
            if (!containsAny(candidate.toLowerCase(Locale.ROOT), "whatsapp", "gallery", "send", "bhej")) {
                return capitalize(candidate);
            }
        }
        Matcher m2 = Pattern.compile("(?i)([A-Za-z]+)\\s+ko\\b").matcher(text);
        if (m2.find()) {
            String candidate = m2.group(1).trim();
            if (!containsAny(candidate.toLowerCase(Locale.ROOT), "whatsapp", "gallery", "usko", "isko", "photo")) {
                return capitalize(candidate);
            }
        }
        return "";
    }

    // =========================================================================
    // 3. MEDIASTORE QUERY & ML KIT VISUAL / OCR MATCHING
    // =========================================================================

    private List<Uri> queryMediaStoreByDate(long startMs, long endMs) {
        List<Uri> uris = new ArrayList<>();
        String[] projection = {
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED
        };

        String selection = null;
        String[] selectionArgs = null;
        if (startMs > 0 && endMs > startMs) {
            long startSec = startMs / 1000L;
            long endSec = endMs / 1000L;
            selection = "(" + MediaStore.Images.Media.DATE_TAKEN + " >= ? AND "
                    + MediaStore.Images.Media.DATE_TAKEN + " <= ?) OR ("
                    + MediaStore.Images.Media.DATE_ADDED + " >= ? AND "
                    + MediaStore.Images.Media.DATE_ADDED + " <= ?)";
            selectionArgs = new String[]{
                    String.valueOf(startMs), String.valueOf(endMs),
                    String.valueOf(startSec), String.valueOf(endSec)
            };
        }

        String sortOrder = MediaStore.Images.Media.DATE_ADDED + " DESC";
        try (Cursor cursor = context.getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection, selection, selectionArgs, sortOrder)) {
            if (cursor != null) {
                int idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
                while (cursor.moveToNext() && uris.size() < MAX_CANDIDATES) {
                    long id = cursor.getLong(idCol);
                    uris.add(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id));
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "MediaStore query failed", e);
        }
        return uris;
    }

    private List<MatchedPhoto> matchImagesWithMlKit(List<Uri> candidates, String visualQuery) {
        List<MatchedPhoto> matched = new ArrayList<>();
        List<String> queryTerms = expandQuerySynonyms(visualQuery);

        ImageLabeler labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS);
        TextRecognizer recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);

        try {
            for (Uri uri : candidates) {
                if (matched.size() >= 6) {
                    break;
                }
                try {
                    InputImage image = InputImage.fromFilePath(context, uri);
                    List<ImageLabel> labels = Tasks.await(labeler.process(image), 4, TimeUnit.SECONDS);
                    Text ocrResult = Tasks.await(recognizer.process(image), 4, TimeUnit.SECONDS);

                    StringBuilder combined = new StringBuilder();
                    if (labels != null) {
                        for (ImageLabel label : labels) {
                            if (label.getConfidence() >= 0.55f) {
                                combined.append(label.getText().toLowerCase(Locale.ROOT)).append(" ");
                            }
                        }
                    }
                    String ocrText = ocrResult != null ? ocrResult.getText().toLowerCase(Locale.ROOT) : "";
                    combined.append(ocrText);
                    String corpus = combined.toString();

                    boolean isSensitive = containsAny(ocrText,
                            "aadhaar", "uidai", "government of india", "unique identification",
                            "permanent account", "income tax", "passport", "driving licence",
                            "voter", "ifsc", "account no", "bank");

                    if (queryTerms.isEmpty()) {
                        matched.add(new MatchedPhoto(uri, isSensitive));
                    } else {
                        for (String term : queryTerms) {
                            if (corpus.contains(term)) {
                                matched.add(new MatchedPhoto(uri, isSensitive));
                                break;
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "ML Kit scan skipped for " + uri, e);
                }
            }
        } finally {
            labeler.close();
            recognizer.close();
        }
        return matched;
    }

    private List<String> expandQuerySynonyms(String visualQuery) {
        if (visualQuery == null || visualQuery.trim().isEmpty()) {
            return new ArrayList<>();
        }
        String lower = visualQuery.toLowerCase(Locale.ROOT);
        List<String> terms = new ArrayList<>(Arrays.asList(lower.split("\\s+")));

        if (containsAny(lower, "diwali", "deepavali", "diya", "festival")) {
            terms.addAll(Arrays.asList("light", "lamp", "candle", "flame", "fireworks",
                    "sparkler", "celebration", "night", "festival", "diya", "rangoli", "lantern", "event"));
        } else if (containsAny(lower, "aadhaar", "aadhar", "adhaar", "id", "card")) {
            terms.addAll(Arrays.asList("aadhaar", "uidai", "government", "india", "dob", "male", "female", "card"));
        } else if (containsAny(lower, "bill", "receipt", "invoice")) {
            terms.addAll(Arrays.asList("total", "amount", "gst", "invoice", "bill", "receipt", "rs", "inr", "tax"));
        } else if (containsAny(lower, "pan")) {
            terms.addAll(Arrays.asList("income", "tax", "permanent", "account", "pan"));
        }
        return terms;
    }

    // =========================================================================
    // 4. ACCESSIBLE GRID OVERLAY & AUDIO SUMMARY
    // =========================================================================

    private void openDeviceGalleryApp() {
        try {
            Intent galleryIntent = new Intent(Intent.ACTION_MAIN);
            galleryIntent.addCategory(Intent.CATEGORY_APP_GALLERY);
            galleryIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (galleryIntent.resolveActivity(context.getPackageManager()) != null) {
                context.startActivity(galleryIntent);
                return;
            }
            Intent fallback = new Intent(Intent.ACTION_VIEW);
            fallback.setType("image/*");
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(fallback);
        } catch (Exception e) {
            Log.w(TAG, "Unable to launch Gallery app", e);
        }
    }

    private void buildGridSlotsAndShowOverlay(List<MatchedPhoto> matched) {
        activeSlots.clear();
        VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
        List<Rect> screenThumbnails = acc != null ? acc.findVisibleThumbnailBounds() : new ArrayList<>();

        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int cols = 3;
        int cellSize = dm.widthPixels / cols;
        int topOffset = (int) (dm.heightPixels * 0.22f);

        for (int i = 0; i < matched.size(); i++) {
            Rect bounds;
            if (i < screenThumbnails.size()) {
                bounds = screenThumbnails.get(i);
            } else {
                int r = i / cols;
                int c = i % cols;
                int left = c * cellSize + 12;
                int top = topOffset + r * cellSize + 12;
                bounds = new Rect(left, top, left + cellSize - 24, top + cellSize - 24);
            }
            int row = (i / cols) + 1;
            int col = (i % cols) + 1;
            activeSlots.add(new GridSlot(i + 1, row, col, bounds, matched.get(i)));
        }

        showGridOverlay(new ArrayList<>(activeSlots));
    }

    private void showGridOverlay(List<GridSlot> slots) {
        if (!Settings.canDrawOverlays(context)) {
            return;
        }
        mainHandler.post(() -> {
            removeGridOverlayInternal();
            try {
                windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
                if (windowManager == null) return;

                gridOverlayView = new GridOverlayView(context, slots);
                int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE;

                WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                params.gravity = Gravity.TOP | Gravity.START;
                windowManager.addView(gridOverlayView, params);
            } catch (Exception e) {
                Log.w(TAG, "Failed to show grid overlay", e);
            }
        });
    }

    private void removeGridOverlay() {
        mainHandler.post(this::removeGridOverlayInternal);
    }

    private void removeGridOverlayInternal() {
        if (gridOverlayView != null && windowManager != null) {
            try {
                windowManager.removeView(gridOverlayView);
            } catch (Exception ignored) {
            }
            gridOverlayView = null;
        }
    }

    private String buildAudioSummary(GallerySearchIntent intent, List<GridSlot> slots) {
        String label = intent.visualQuery.isEmpty() ? "" : (intent.visualQuery + " ");
        StringBuilder sb = new StringBuilder();
        sb.append(intent.dateLabelHindi).append(" ki ").append(slots.size()).append(" ")
                .append(label).append("photos mili hain: ");
        for (int i = 0; i < slots.size(); i++) {
            GridSlot s = slots.get(i);
            sb.append("Row ").append(s.row).append(" ki ").append(ordinal(s.col)).append(" pic");
            if (i < slots.size() - 2) {
                sb.append(", ");
            } else if (i == slots.size() - 2) {
                sb.append(" aur ");
            }
        }
        sb.append(". Kaunsi select karun? Aap bol kar ya photo par touch karke chun sakte hain.");
        return sb.toString();
    }

    // =========================================================================
    // 5. DUAL HYBRID SELECTION (VOICE OR TOUCH) + WHATSAPP SEND
    // =========================================================================

    private GridSlot parseVoiceGridSelection(String lower) {
        // Check explicit "row X ... col Y" or "Xth row ki Yth pic"
        Matcher rc = Pattern.compile("(?:row\\s*(\\d+)|(\\d+)(?:st|nd|rd|th)?\\s*row).*?(?:col(?:umn)?\\s*(\\d+)|(\\d+)(?:st|nd|rd|th)?\\s*(?:pic|photo|number|wali)?)").matcher(lower);
        if (rc.find()) {
            int row = Integer.parseInt(rc.group(1) != null ? rc.group(1) : rc.group(2));
            String colStr = rc.group(3) != null ? rc.group(3) : rc.group(4);
            if (colStr != null) {
                int col = Integer.parseInt(colStr);
                for (GridSlot s : activeSlots) {
                    if (s.row == row && s.col == col) return s;
                }
            }
        }

        // Ordinal / index fallback ("pehli", "doosri", "teesri", "first", "second", "1", "2")
        int idx = -1;
        if (containsAny(lower, "pehli", "first", "1st", "one", "ek")) idx = 1;
        else if (containsAny(lower, "doosri", "dusri", "second", "2nd", "two", "do")) idx = 2;
        else if (containsAny(lower, "teesri", "tisri", "third", "3rd", "three", "teen")) idx = 3;
        else if (containsAny(lower, "chauthi", "fourth", "4th", "four", "chaar")) idx = 4;
        else {
            Matcher num = Pattern.compile("\\b(\\d+)\\b").matcher(lower);
            if (num.find()) {
                idx = Integer.parseInt(num.group(1));
            }
        }

        if (idx >= 1 && idx <= activeSlots.size()) {
            return activeSlots.get(idx - 1);
        }
        return null;
    }

    private void registerTouchListener(GalleryCallback callback) {
        VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
        if (acc == null) return;

        acc.setGalleryTouchListener((touchedBounds, desc) -> {
            if (state != WorkflowState.AWAITING_SELECTION || activeSlots.isEmpty()) {
                return;
            }
            GridSlot matched = findClosestSlot(touchedBounds);
            if (matched != null) {
                onPhotoSelected(matched, "", callback);
            }
        });
    }

    private void unregisterTouchListener() {
        VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
        if (acc != null) {
            acc.setGalleryTouchListener(null);
        }
    }

    private GridSlot findClosestSlot(Rect touched) {
        GridSlot best = activeSlots.get(0);
        double bestDist = Double.MAX_VALUE;
        for (GridSlot slot : activeSlots) {
            double dx = slot.bounds.centerX() - touched.centerX();
            double dy = slot.bounds.centerY() - touched.centerY();
            double dist = Math.hypot(dx, dy);
            if (dist < bestDist) {
                bestDist = dist;
                best = slot;
            }
        }
        return best;
    }

    private void onPhotoSelected(GridSlot slot, String newRecipient, GalleryCallback callback) {
        removeGridOverlay();
        unregisterTouchListener();
        selectedSlot = slot;
        if (newRecipient != null && !newRecipient.isEmpty()) {
            pendingRecipient = newRecipient;
        }

        if (pendingRecipient == null || pendingRecipient.isEmpty()) {
            state = WorkflowState.AWAITING_RECIPIENT;
            deliver(callback, true, false, true,
                    "Row " + slot.row + " ki " + ordinal(slot.col) + " photo select kar li hai. WhatsApp par kisko bhejna hai?");
            return;
        }

        launchWhatsAppShareAndAskConfirmation(slot, pendingRecipient, callback);
    }

    private void launchWhatsAppShareAndAskConfirmation(GridSlot slot, String recipient, GalleryCallback callback) {
        if (slot == null || slot.photo == null) {
            cancelWorkflow(callback);
            return;
        }
        executor.execute(() -> {
            try {
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType("image/*");
                share.putExtra(Intent.EXTRA_STREAM, slot.photo.uri);
                share.setPackage("com.whatsapp");
                share.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                context.startActivity(share);

                Thread.sleep(1800);
                VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
                if (acc != null && recipient != null && !recipient.isEmpty()) {
                    acc.clickByText("Search");
                    Thread.sleep(600);
                    acc.typeIntoFocusedField(recipient);
                    Thread.sleep(900);
                    acc.clickByText(recipient);
                    Thread.sleep(700);
                }

                state = WorkflowState.AWAITING_SEND_CONFIRMATION;
                if (slot.photo.isSensitiveDocument) {
                    deliver(callback, true, true, true,
                            "Savdhaan! Yeh ek zaroori ID ya document lag raha hai. Kya aap sach mein ise WhatsApp par "
                                    + recipient + " ko bhejna chahte hain? 'Haan' ya 'Nahi' bolein.");
                } else {
                    deliver(callback, true, false, true,
                            "WhatsApp par " + recipient + " ko select kar liya hai. Kya main photo send kar doon? 'Haan' ya 'Nahi' bolein.");
                }
            } catch (Exception e) {
                Log.e(TAG, "WhatsApp share launch failed", e);
                cancelWorkflow(null);
                deliver(callback, false, false, false, "WhatsApp par photo share karne mein dikkat aayi.");
            }
        });
    }

    private void executeFinalWhatsAppSend(GalleryCallback callback) {
        executor.execute(() -> {
            VoiceAccessibilityService acc = VoiceAccessibilityService.getInstance();
            boolean sent = false;
            if (acc != null) {
                sent = acc.clickByText("Send");
                if (!sent) {
                    try {
                        Thread.sleep(700);
                    } catch (InterruptedException ignored) {
                    }
                    sent = acc.clickByText("Send");
                }
            }
            String recipient = pendingRecipient;
            state = WorkflowState.IDLE;
            activeSlots.clear();
            selectedSlot = null;
            pendingRecipient = "";

            if (sent) {
                deliver(callback, true, false, false,
                        "Photo " + recipient + " ko WhatsApp par bhej di gayi hai.");
            } else {
                deliver(callback, true, false, false,
                        "WhatsApp par photo taiyaar hai, kripya neeche Send button daba dein.");
            }
        });
    }

    // =========================================================================
    // OVERLAY VIEW & HELPERS
    // =========================================================================

    private static class GridOverlayView extends View {
        private final List<GridSlot> slots;
        private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        GridOverlayView(Context context, List<GridSlot> slots) {
            super(context);
            this.slots = slots;
            boxPaint.setStyle(Paint.Style.STROKE);
            boxPaint.setStrokeWidth(6f);
            boxPaint.setColor(Color.parseColor("#2563EB"));

            badgeBgPaint.setStyle(Paint.Style.FILL);
            badgeBgPaint.setColor(Color.parseColor("#DD1E293B"));

            textPaint.setColor(Color.WHITE);
            textPaint.setTextSize(34f);
            textPaint.setFakeBoldText(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            for (GridSlot slot : slots) {
                RectF rect = new RectF(slot.bounds);
                canvas.drawRoundRect(rect, 18f, 18f, boxPaint);
                String label = "#" + slot.index + " R" + slot.row + "C" + slot.col;
                float badgeW = textPaint.measureText(label) + 24f;
                RectF badge = new RectF(rect.left + 8f, rect.top + 8f, rect.left + 8f + badgeW, rect.top + 58f);
                canvas.drawRoundRect(badge, 12f, 12f, badgeBgPaint);
                canvas.drawText(label, badge.left + 12f, badge.bottom - 14f, textPaint);
            }
        }
    }

    private boolean hasMediaReadPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private long startOfDay(Calendar cal) {
        Calendar c = (Calendar) cal.clone();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private long endOfDay(Calendar cal) {
        Calendar c = (Calendar) cal.clone();
        c.set(Calendar.HOUR_OF_DAY, 23);
        c.set(Calendar.MINUTE, 59);
        c.set(Calendar.SECOND, 59);
        c.set(Calendar.MILLISECOND, 999);
        return c.getTimeInMillis();
    }

    private int parseMonthIndex(String monthStr) {
        if (monthStr == null) return 0;
        String m = monthStr.toLowerCase(Locale.ROOT);
        Map<String, Integer> map = new HashMap<>();
        map.put("jan", 0); map.put("january", 0);
        map.put("feb", 1); map.put("february", 1);
        map.put("mar", 2); map.put("march", 2);
        map.put("apr", 3); map.put("april", 3);
        map.put("may", 4);
        map.put("jun", 5); map.put("june", 5);
        map.put("jul", 6); map.put("july", 6);
        map.put("aug", 7); map.put("august", 7);
        map.put("sep", 8); map.put("sept", 8); map.put("september", 8);
        map.put("oct", 9); map.put("october", 9);
        map.put("nov", 10); map.put("november", 10);
        map.put("dec", 11); map.put("december", 11);
        Integer idx = map.get(m);
        return idx != null ? idx : 0;
    }

    private String ordinal(int n) {
        switch (n) {
            case 1: return "1st";
            case 2: return "2nd";
            case 3: return "3rd";
            default: return n + "th";
        }
    }

    private String capitalize(String s) {
        if (s == null || s.isEmpty()) return "";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private void speakUpdate(String text) {
        if (voiceEngine != null && text != null) {
            mainHandler.post(() -> voiceEngine.speak(text));
        }
    }

    private void deliver(GalleryCallback callback, boolean success, boolean isDanger, boolean expectFollowUp, String msg) {
        if (callback != null) {
            mainHandler.post(() -> callback.onResult(success, isDanger, expectFollowUp, msg));
        }
    }

    private boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    public void shutdown() {
        cancelWorkflow(null);
        executor.shutdownNow();
    }
}
