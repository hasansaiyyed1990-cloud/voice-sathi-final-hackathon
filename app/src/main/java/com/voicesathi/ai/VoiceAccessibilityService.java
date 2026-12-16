package com.voicesathi.ai;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Universal UI Navigator Accessibility Service.
 * Extracts active screen UI trees into compact JSON for Gemini, performs safe clicks
 * with a hard destructive-action blocklist, and exposes global navigation actions.
 */
public class VoiceAccessibilityService extends AccessibilityService {

    private static final String TAG = "VoiceAccessibilitySvc";
    private static final int MAX_NODES = 80;
    private static final String[] SAFETY_BLOCKLIST = {
            "delete", "reset", "format", "uninstall"
    };

    public interface GalleryTouchListener {
        void onGalleryItemTouched(Rect bounds, String description);
    }

    private static volatile VoiceAccessibilityService instance;
    private volatile GalleryTouchListener galleryTouchListener;

    public static VoiceAccessibilityService getInstance() {
        return instance;
    }

    public static boolean isRunning() {
        return instance != null;
    }

    public void setGalleryTouchListener(GalleryTouchListener listener) {
        this.galleryTouchListener = listener;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        GalleryTouchListener listener = this.galleryTouchListener;
        if (listener == null || event == null) {
            return;
        }
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_VIEW_CLICKED && type != AccessibilityEvent.TYPE_VIEW_SELECTED) {
            return;
        }
        CharSequence pkg = event.getPackageName();
        if (pkg != null && getPackageName().equals(pkg.toString())) {
            return;
        }
        AccessibilityNodeInfo source = event.getSource();
        if (source != null) {
            Rect bounds = new Rect();
            source.getBoundsInScreen(bounds);
            CharSequence desc = source.getContentDescription();
            CharSequence text = source.getText();
            String label = desc != null ? desc.toString() : (text != null ? text.toString() : "");
            if (bounds.width() >= 100 && bounds.height() >= 100) {
                listener.onGalleryItemTouched(bounds, label);
            }
        }
    }

    @Override
    public void onInterrupt() {
        // No-op
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) {
            instance = null;
        }
    }

    /**
     * Traverses getRootInActiveWindow() and extracts visible texts, content descriptions,
     * clickable status, and switch checked states (is_on) into a compact JSON string.
     */
    public String dumpScreenJson() {
        return captureScreenSnapshot().toString();
    }

    /**
     * Captures a compact JSONObject snapshot of the active screen's UI elements.
     */
    public JSONObject captureScreenSnapshot() {
        JSONObject snapshot = new JSONObject();
        JSONArray elements = new JSONArray();
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                snapshot.put("package", "unknown");
                snapshot.put("elements", elements);
                return snapshot;
            }
            CharSequence pkg = root.getPackageName();
            snapshot.put("package", pkg != null ? pkg.toString() : "unknown");
            collectNodes(root, elements);
            snapshot.put("elements", elements);
        } catch (Exception e) {
            Log.w(TAG, "Error capturing screen snapshot", e);
        }
        return snapshot;
    }

    private void collectNodes(AccessibilityNodeInfo node, JSONArray out) {
        if (node == null || out.length() >= MAX_NODES) {
            return;
        }
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        boolean clickable = node.isClickable();
        boolean editable = node.isEditable();
        boolean checkable = node.isCheckable();

        if ((text != null && text.length() > 0)
                || (desc != null && desc.length() > 0)
                || clickable
                || editable
                || checkable) {
            JSONObject item = new JSONObject();
            try {
                if (text != null && text.length() > 0) {
                    item.put("text", text.toString());
                }
                if (desc != null && desc.length() > 0) {
                    item.put("desc", desc.toString());
                }
                if (clickable) {
                    item.put("clickable", true);
                }
                if (editable) {
                    item.put("editable", true);
                }
                if (checkable) {
                    item.put("is_on", node.isChecked());
                }
                if (item.length() > 0) {
                    out.put(item);
                }
            } catch (JSONException ignored) {
            }
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && out.length() < MAX_NODES; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectNodes(child, out);
            }
        }
    }

    /**
     * Finds matching nodes and clicks the node or its nearest clickable parent.
     * Rejects any target or matched node text/description containing destructive keywords
     * ("Delete", "Factory Reset", "Format", "Uninstall").
     */
    public boolean clickByText(String target) {
        if (target == null || target.trim().isEmpty()) {
            return false;
        }
        if (isBlockedActionText(target)) {
            Log.w(TAG, "Blocked unsafe click target: " + target);
            return false;
        }

        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return false;
            }

            String trimmed = target.trim();
            String needle = trimmed.toLowerCase(Locale.ROOT);

            List<AccessibilityNodeInfo> exactMatches = root.findAccessibilityNodeInfosByText(trimmed);
            if (exactMatches != null) {
                for (AccessibilityNodeInfo node : exactMatches) {
                    if (!isNodeSafeToClick(node)) {
                        continue;
                    }
                    if (performClickUpTree(node)) {
                        return true;
                    }
                }
            }
            return searchAndClick(root, needle);
        } catch (Exception e) {
            Log.w(TAG, "clickByText safe guard caught exception", e);
            return false;
        }
    }

    private boolean isBlockedActionText(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String blocked : SAFETY_BLOCKLIST) {
            if (lower.contains(blocked)) {
                return true;
            }
        }
        return false;
    }

    private boolean isNodeSafeToClick(AccessibilityNodeInfo node) {
        if (node == null) {
            return false;
        }
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        return !(text != null && isBlockedActionText(text.toString()))
                && !(desc != null && isBlockedActionText(desc.toString()));
    }

    private boolean searchAndClick(AccessibilityNodeInfo node, String needle) {
        if (node == null) {
            return false;
        }
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        boolean matches = (text != null && text.toString().toLowerCase(Locale.ROOT).contains(needle))
                || (desc != null && desc.toString().toLowerCase(Locale.ROOT).contains(needle));

        if (matches && isNodeSafeToClick(node)) {
            if (performClickUpTree(node)) {
                return true;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            if (searchAndClick(node.getChild(i), needle)) {
                return true;
            }
        }
        return false;
    }

    private boolean performClickUpTree(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        while (current != null) {
            if (!isNodeSafeToClick(current)) {
                return false;
            }
            if (current.isClickable()) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            current = current.getParent();
        }
        return false;
    }

    /**
     * Types text into the currently focused or first editable field.
     */
    public boolean typeIntoFocusedField(String text) {
        if (text == null) {
            return false;
        }
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return false;
            }
            AccessibilityNodeInfo target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (target == null || !target.isEditable()) {
                target = findFirstEditable(root);
            }
            if (target == null) {
                return false;
            }
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Exception e) {
            Log.w(TAG, "typeIntoFocusedField safe guard caught exception", e);
            return false;
        }
    }

    private AccessibilityNodeInfo findFirstEditable(AccessibilityNodeInfo node) {
        if (node == null) {
            return null;
        }
        if (node.isEditable()) {
            return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = findFirstEditable(node.getChild(i));
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // GLOBAL NAVIGATION & SYSTEM ACTIONS
    // -------------------------------------------------------------------------

    public boolean takeScreenshot() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT);
        }
        return false;
    }

    public boolean goBack() {
        return performGlobalAction(GLOBAL_ACTION_BACK);
    }

    public boolean goHome() {
        return performGlobalAction(GLOBAL_ACTION_HOME);
    }

    public boolean openQuickSettings() {
        return performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
    }

    public boolean scrollForward() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && tryScrollNodeForward(root)) {
            return true;
        }
        return scrollDown();
    }

    private boolean tryScrollNodeForward(AccessibilityNodeInfo node) {
        if (node == null) {
            return false;
        }
        if (node.isScrollable()) {
            return node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (tryScrollNodeForward(node.getChild(i))) {
                return true;
            }
        }
        return false;
    }

    public boolean tapAt(float x, float y) {
        Path tapPath = new Path();
        tapPath.moveTo(x, y);
        GestureDescription.Builder builder = new GestureDescription.Builder();
        builder.addStroke(new GestureDescription.StrokeDescription(tapPath, 0, 80));
        return dispatchGesture(builder.build(), null, null);
    }

    /**
     * Finds visible thumbnail bounds in a Gallery-like grid, sorted top-to-bottom, left-to-right.
     */
    public List<Rect> findVisibleThumbnailBounds() {
        List<Rect> boundsList = new ArrayList<>();
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return boundsList;
            }
            collectThumbnailBounds(root, boundsList);
            boundsList.sort(Comparator.<Rect>comparingInt(r -> r.top / 40).thenComparingInt(r -> r.left));
        } catch (Exception e) {
            Log.w(TAG, "findVisibleThumbnailBounds safe guard caught exception", e);
        }
        return boundsList;
    }

    private void collectThumbnailBounds(AccessibilityNodeInfo node, List<Rect> out) {
        if (node == null || out.size() >= 30) {
            return;
        }
        if (node.isClickable() && node.isVisibleToUser()) {
            Rect rect = new Rect();
            node.getBoundsInScreen(rect);
            if (rect.width() >= 120 && rect.height() >= 120 && rect.width() <= 600 && rect.height() <= 650) {
                out.add(rect);
                return;
            }
        }
        for (int i = 0; i < node.getChildCount() && out.size() < 30; i++) {
            collectThumbnailBounds(node.getChild(i), out);
        }
    }

    public boolean scrollDown() {
        Path swipePath = new Path();
        swipePath.moveTo(540f, 1500f);
        swipePath.lineTo(540f, 500f);
        GestureDescription.Builder builder = new GestureDescription.Builder();
        builder.addStroke(new GestureDescription.StrokeDescription(swipePath, 0, 350));
        return dispatchGesture(builder.build(), null, null);
    }
}
