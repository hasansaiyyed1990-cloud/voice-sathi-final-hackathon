package com.voicesathi.ai;

import android.content.*;
import android.content.pm.*;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import android.os.SystemClock;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

final class OfflineApps {
    private static final Pattern CUE=Pattern.compile("(?<![\\p{L}\\p{M}0-9])(?:khol(?:o|na|iye)?|open|launch|chalu kar(?:o|na)?|खोल(?:ो|ना|िए)?|चालू कर(?:ो|ना)?|ओपन)(?![\\p{L}\\p{M}0-9])");
    private static final Pattern EXCLUDED=Pattern.compile("torch|flash ?light|wi[ -]?fi|bluetooth|टॉर्च|वाई[ -]?फाई|ब्लूटूथ");
    private static final Pattern FILLER=Pattern.compile("(?<![\\p{L}\\p{M}0-9])(?:please|plz|mera|meri|mere|liye|mujhe|zara|jara|abhi|app|application|ko|karo|do|de|dijiye|करो|प्लीज|मेरा|मेरी|मुझे|जरा|ऐप|को|दो|दीजिए|अभी)(?![\\p{L}\\p{M}0-9])");
    private static final String[][] KNOWN={
        {"Blinkit","blinkit|ब्लिंकिट|ब्लिंकइट","com.grofers.customerapp"},
        {"Zepto","zepto|ज़?ेप्टो","com.zeptonow.app","com.zeptoconsumerapp"},
        {"Swiggy","instamart|swiggy|swiggyinstamart|स्विगी|इंस्टामार्ट|स्विगीइंस्टामार्ट","in.swiggy.android","in.swiggy.android.instamart"},
        {"WhatsApp","whatsapp|व्हाट्सएप|व्हाट्सऐप|वॉट्सऐप|वाट्सएप","com.whatsapp"},
        {"Google Pay","gpay|googlepay|गूगलपे|जीपे","com.google.android.apps.nbu.paisa.user"},
        {"YouTube","youtube|यूट्यूब","com.google.android.youtube"},
        {"Chrome","chrome|googlechrome|क्रोम|गूगलक्रोम","com.android.chrome"}
    };

    private final Context context;
    private final PackageManager pm;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile Map<String,List<String>> index=Collections.emptyMap();
    private volatile boolean closed;

    OfflineApps(Context context) {
        this.context=context;
        pm=context.getPackageManager();
        worker.execute(this::refresh);
    }

    private static String key(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}0-9]","");
    }

    static String target(String command) {
        String s=command.toLowerCase(Locale.ROOT).replaceAll("\\s+"," ").trim();
        if(!CUE.matcher(s).find() || EXCLUDED.matcher(s).find()) return null;
        return key(FILLER.matcher(CUE.matcher(s).replaceAll(" ")).replaceAll(" "));
    }

    private void refresh() {
        Map<String,List<String>> map=new HashMap<>();
        try {
            for(ApplicationInfo info:pm.getInstalledApplications(0)) {
                if(closed) return;
                if(!info.enabled || (info.flags&ApplicationInfo.FLAG_INSTALLED)==0) continue;
                try {
                    String label=key(pm.getApplicationLabel(info).toString());
                    if(!label.isEmpty()) map.computeIfAbsent(label,k->new ArrayList<>()).add(info.packageName);
                } catch(RuntimeException ignored) {}
            }
            index=map;
        } catch(RuntimeException ignored) {}
    }

    boolean handle(String command,ActionExecutor.ExecutionCallback cb) {
        long start=SystemClock.elapsedRealtime();
        String name=target(command);
        if(name==null) return false;
        if(name.isEmpty() || command.matches(".*(?<![\\p{L}\\p{M}0-9])(?:mat|nahi|cancel|don't|मत|नहीं)(?![\\p{L}\\p{M}0-9]).*")) {
            cb.onComplete(false,false,false,"Koi app nahi khola."); return true;
        }
        try {
            if(name.matches("settings?|सेटिंग्स?|सेटिंग")) {
                launch(new Intent(Settings.ACTION_SETTINGS),"Settings",start,cb);
            } else if(name.matches("camera|कैमरा")) {
                launch(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),"Camera",start,cb);
            } else {
                for(String[] app:KNOWN) if(name.matches(app[1])) {
                    for(int i=2;i<app.length;i++) {
                        Intent intent=pm.getLaunchIntentForPackage(app[i]);
                        if(intent!=null) { launch(intent,app[0],start,cb); return true; }
                    }
                    break;
                }
                worker.execute(()->{
                    try {
                        if(!index.containsKey(name)) refresh();
                        List<String> packages=index.get(name);
                        Intent match=null;
                        if(packages!=null) for(String pkg:packages) {
                            Intent intent=pm.getLaunchIntentForPackage(pkg);
                            if(intent==null) continue;
                            if(match!=null) {
                                cb.onComplete(false,false,false,"Is naam ke do apps hain. App khud chuniye."); return;
                            }
                            match=intent;
                        }
                        if(match!=null) {
                            String label=pm.getApplicationLabel(pm.getApplicationInfo(match.getComponent().getPackageName(),0)).toString();
                            launch(match,label,start,cb);
                        } else cb.onComplete(false,false,false,"Is naam ka app nahi mila.");
                    } catch(Exception e) { cb.onComplete(false,false,false,"App nahi khul paaya."); }
                });
            }
        } catch(RuntimeException e) { cb.onComplete(false,false,false,"App nahi khul paaya."); }
        return true;
    }

    private void launch(Intent intent,String label,long start,ActionExecutor.ExecutionCallback cb) {
        if(closed) return;
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Log.d("VoiceSathiLocal","Launch dispatched in "+(SystemClock.elapsedRealtime()-start)+" ms");
        cb.onComplete(true,false,false,label+" khol raha hoon.");
    }

    void shutdown() { closed=true; worker.shutdownNow(); }
}
