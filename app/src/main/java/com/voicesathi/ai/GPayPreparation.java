package com.voicesathi.ai;

import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.*;
import java.util.regex.Pattern;

/** One deliberate orb tap per non-authorizing action. Never inspect a keypad or click submit. */
final class GPayPreparation {
    private enum Step { SEARCH, MATCH, PAYEE, AMOUNT, BANK, ACCOUNT, RECEIPT, DONE }
    private Step step = Step.SEARCH;
    private final PaymentRequest request;
    private final String number;

    GPayPreparation(PaymentRequest request, String number) {
        this.request = request;
        this.number = number;
    }

    private static String label(AccessibilityNodeInfo node) {
        CharSequence value = node.getText();
        if (value == null || value.length() == 0) value = node.getContentDescription();
        return value == null ? "" : value.toString().trim().replaceAll("\\s+", " ");
    }

    private static boolean collect(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> nodes, int depth) {
        if (node == null || depth > 25 || nodes.size() >= 250 || node.isPassword()
                || !PaymentGuide.GPAY.contentEquals(String.valueOf(node.getPackageName()))) return false;
        if (!node.isVisibleToUser()) return true;
        if (label(node).matches("(?iu).*\\b(pin|passcode|password|otp|unlock|पिन)\\b.*")) return false;
        nodes.add(node);
        for (int i = 0; i < node.getChildCount(); i++)
            if (!collect(node.getChild(i), nodes, depth + 1)) return false;
        return true;
    }

    private static AccessibilityNodeInfo unique(List<AccessibilityNodeInfo> nodes, String pattern) {
        AccessibilityNodeInfo found = null;
        for (AccessibilityNodeInfo n : nodes) {
            if (!label(n).matches("(?iu)" + pattern)) continue;
            if (found != null) return null;
            found = n;
        }
        return found;
    }

    private static boolean click(AccessibilityNodeInfo n) {
        return n != null && n.isClickable() && n.isEnabled() && !n.isEditable()
                && n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private static boolean fill(List<AccessibilityNodeInfo> nodes, String hint, String value) {
        AccessibilityNodeInfo field = null;
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isEditable()) continue;
            if (field != null || !n.isEnabled() || !String.valueOf(n.getHintText()).matches("(?iu)" + hint)
                    || (!n.isShowingHintText() && !label(n).isEmpty())) return false;
            field = n;
        }
        if (field == null) return false;
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    String next(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        if (step == Step.DONE || !collect(root, nodes, 0)) return null;
        String name = Pattern.quote(request.name);
        String digits = "(?:\\+91[ -]?)?" + number.replaceAll("([0-9])", "$1[ -]?");
        boolean payee = unique(nodes, name) != null && unique(nodes, digits) != null;
        boolean amount = unique(nodes, "₹\\s?" + request.amount + "(?:\\.00)?") != null;
        switch (step) {
            case SEARCH:
                if (!fill(nodes, "search|search people|search by name or number|search by phone number", number))
                    return null;
                step = Step.MATCH;
                return "Naam aur number dekhein. Sahi ho toh orb dabayein.";
            case MATCH:
                if (!click(unique(nodes, name + "[, ]+" + digits))) return null;
                step = Step.PAYEE;
                return "Recipient ki profile check karke Pay ke liye orb dabayein.";
            case PAYEE:
                if (!payee || !click(unique(nodes, "Pay"))) return null;
                step = Step.AMOUNT;
                return "Rakam bharne ke liye orb dabayein.";
            case AMOUNT:
                if (!payee || !fill(nodes, "amount|enter amount|enter payment amount", request.amount))
                    return null;
                step = Step.BANK;
                return "Rakam check karein. Bank selector ke liye orb dabayein.";
            case BANK:
                if (!payee || !amount || !click(unique(nodes, "Select bank account|Change bank account")))
                    return null;
                step = Step.ACCOUNT;
                return request.bank + " ka account chunne ke liye orb dabayein.";
            case ACCOUNT:
                if (unique(nodes, "Select bank account|Choose bank account") == null
                        || !click(unique(nodes, Pattern.quote(request.bank)
                        + "(?: bank)?[ ,]+(?:ending in |[x*•]+ ?)[0-9]{4}"))) return null;
                step = Step.RECEIPT;
                return "Account aur rakam khud check karein. PIN sirf Google Pay mein daalein. "
                        + "Receipt khulne ke baad hi orb dabayein.";
            case RECEIPT:
                step = Step.DONE;
                if (!payee || !amount || unique(nodes, "Payment successful|Payment completed") == null
                        || unique(nodes, "UPI transaction ID[: ]+[0-9]{12}") == null
                        || unique(nodes, Pattern.quote(request.bank)
                        + "(?: bank)?[ ,]+(?:ending in |[x*•]+ ?)[0-9]{4}") == null)
                    return "Receipt verify nahi hui. Google Pay mein status check karein.";
                return "Google Pay ki receipt par " + request.name + " ko ₹" + request.amount
                        + " ka payment successful dikh raha hai.";
            default: return null;
        }
    }
}
