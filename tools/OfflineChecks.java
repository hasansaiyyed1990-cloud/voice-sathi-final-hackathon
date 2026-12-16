package com.voicesathi.ai;

public class OfflineChecks {
    public static void main(String[] args) {
        String[][] cases = {
            {"Blinkit kholo", "blinkit"}, {"Zepto khol", "zepto"},
            {"Instamart chalu kar", "instamart"}, {"Open Swiggy", "swiggy"},
            {"WhatsApp khol do", "whatsapp"}, {"GPay kholo", "gpay"},
            {"open Google Pay", "googlepay"}, {"यूट्यूब खोलो", "यूट्यूब"},
            {"chrome chalu karo", "chrome"}, {"settings kholo", "settings"},
            {"कैमरा खोल दो", "कैमरा"}, {"please open Google Maps", "googlemaps"}
        };
        for (String[] pair : cases) assert pair[1].equals(OfflineApps.target(pair[0])) : pair[0];
        for (String s : new String[]{"torch chalu kar","open wi-fi","bluetooth kholo","Blinkit se mangwa do"})
            assert OfflineApps.target(s) == null : s;
        for (String s : new String[]{"kala ho gaya","brightness","kuch dikh nahi raha","कुछ दिख नहीं रहा"})
            assert ActionExecutor.isDisplayIssue(s) : s;
        System.out.println("20 offline routing checks passed");
    }
}
