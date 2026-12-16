package com.voicesathi.ai;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class PaymentRequest {
    final String name, amount, bank;
    private static final Pattern COMMAND = Pattern.compile(
        "^([\\p{L}\\p{M} ]{1,50}?) (?:ko|को) ₹? ?([1-9][0-9]{0,5}|ten|दस) ?"
        + "(?:rs\\.?|rupees?|rupaye|rupay|रुपये|रुपए|रुपया) (?:bhejo|bhej do|भेजो|भेज दो) "
        + "([\\p{L}\\p{M} ]{2,40}) (?:bank|बैंक) (?:se|से)[.!?]?$", Pattern.CASE_INSENSITIVE);

    private PaymentRequest(String name, String amount, String bank) {
        this.name = name;
        this.amount = amount;
        this.bank = bank;
    }

    static PaymentRequest parse(String raw) {
        String text = raw.trim().replaceAll("\\s+", " ");
        if (text.matches("(?iu).*(?:\\b(?:cancel|no|nahi|nahin|mat|stop|ruko|नहीं|मत|रुको|कैंसल)\\b).*")) return null;
        Matcher m = COMMAND.matcher(text);
        if (!m.matches()) return null;
        String bank = m.group(3).replaceAll("(?iu)^(?:n k g s b|एन ?के ?जी ?एस ?बी)$", "NKGSB");
        String name = m.group(1).replaceFirst("^मामू?$", "Mamu");
        return new PaymentRequest(name, m.group(2).matches("[0-9]+") ? m.group(2) : "10", bank);
    }

    static boolean yes(String text) {
        return text != null && text.trim().matches("(?i)(?:haan|han|yes|हाँ|हां)");
    }
}
