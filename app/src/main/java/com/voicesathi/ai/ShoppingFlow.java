package com.voicesathi.ai;

import android.content.Context;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;
import static com.voicesathi.ai.ShoppingPrices.*;

final class ShoppingFlow {
    private enum State { IDLE, PARSE, SEARCH, SCREEN, CHOOSE, FIND, ADDED, CART, BILL, PAYMENT }
    private final Context context;
    private final HumanVoiceEngine voice;
    private final ShoppingProgressOverlay overlay;
    private final ExecutorService pool=Executors.newFixedThreadPool(4);
    private final Handler main=new Handler(Looper.getMainLooper());
    private final List<Future<?>> work=new ArrayList<>();
    private final Map<Store,Quote> quotes=new EnumMap<>(Store.class);
    private State state=State.IDLE;
    private int generation, completed, index, screenStore;
    private long deadline, started, lastCue, finalAmount, observed;
    // Exclude the user's time choosing a store. Reserve at least 15 seconds for cart verification.
    private static final long LOOKUP_MS=23000, ACTIVE_MS=38000;
    private long lookupStart, cartBudget;
    private Store[] stores;
    private Store selected;
    private ShoppingList list;
    private ActionExecutor.ExecutionCallback callback;

    ShoppingFlow(Context context, HumanVoiceEngine voice) {
        this.context=context;
        this.voice=voice;
        overlay=new ShoppingProgressOverlay(context);
    }
    boolean active() { return state!=State.IDLE; }
    boolean waiting() { return state==State.CHOOSE || state==State.PAYMENT; }

    void reset() {
        generation++;
        main.removeCallbacksAndMessages(null);
        for(Future<?> job:work) job.cancel(true);
        work.clear();
        quotes.clear();
        callback=null;
        state=State.IDLE;
        overlay.hide();
    }
    void shutdown() { reset(); pool.shutdownNow(); }

    private void finish(boolean success,String msg) {
        ActionExecutor.ExecutionCallback cb=callback;
        reset();
        overlay.show(msg);
        overlay.dismissLater();
        if(cb!=null) cb.onComplete(success,false,false,msg);
    }

    private void cue(String text) {
        long now=SystemClock.elapsedRealtime();
        if(now-lastCue>=2400 && !voice.isSpeaking()) {
            lastCue=now;
            voice.speak(text);
        }
    }

    void begin(String raw,ActionExecutor.ExecutionCallback cb) {
        reset();
        callback=cb;
        if(raw==null || raw.length()>2000 || ShoppingList.BLOCK.matcher(raw).find()) {
            finish(false,"कृपया सिर्फ़ सामान और मात्रा बताइए।"); return;
        }
        state=State.PARSE;
        lookupStart=SystemClock.elapsedRealtime();
        deadline=lookupStart+LOOKUP_MS;
        main.postDelayed(()->finish(false,"समय पूरा हुआ। दाम नहीं मिले।"),LOOKUP_MS);
        overlay.show("आपकी सूची तैयार हो रही है…");
        int token=generation;
        work.add(pool.submit(()->{
            ShoppingList parsed=null;
            try {
                if(raw.trim().startsWith("{")) parsed=ShoppingList.json(raw);
                else {
                    try { parsed=ShoppingList.local(raw); } catch(RuntimeException ignored) {}
                    if(parsed==null || parsed.items.stream().anyMatch(i->i.quantity.equals("1pc")
                            || i.name.matches(".*[\\u0900-\\u097f].*"))) {
                        try { parsed=ShoppingPrices.extract(raw); } catch(Exception ignored) {}
                    }
                }
            } catch(Exception ignored) {}
            ShoppingList result=parsed;
            main.post(()->{if(generation==token && state==State.PARSE) search(result);});
        }));
    }

    private void search(ShoppingList parsed) {
        if(parsed==null) { finish(false,"सूची साफ़ नहीं मिली। नाम और मात्रा फिर बोलिए।"); return; }
        list=parsed;
        stores=list.grocery?new Store[]{Store.BLINKIT,Store.ZEPTO,Store.INSTAMART}:new Store[]{Store.AMAZON,Store.FLIPKART};
        state=State.SEARCH;
        completed=0;
        main.removeCallbacksAndMessages(null);
        main.postDelayed(this::fallback,Math.min(15000,Math.max(1,deadline-SystemClock.elapsedRealtime()-8000)));
        main.postDelayed(this::summary,Math.max(1,deadline-SystemClock.elapsedRealtime()));
        int token=generation;
        for(Store store:stores) {
            quotes.put(store,new Quote(list.items.size()));
            work.add(pool.submit(()->{
                Quote result=null;
                try { result=ShoppingPrices.fetch(store,parsed); } catch(Exception ignored) {}
                Quote quote=result;
                main.post(()->{
                    if(token!=generation || state!=State.SEARCH) return;
                    if(quote!=null) quotes.put(store,quote);
                    completed++;
                    if(completed==stores.length) fallback();
                    else progress();
                });
            }));
        }
        progress();
    }

    private void progress() {
        StringBuilder text=new StringBuilder();
        for(Store s:stores) text.append(s.hindi).append("  ");
        overlay.show("🔍 "+completed+"/"+stores.length+"  •  "+list.items.size()+" सामान के दाम और शुल्क\n"+text);
        cue(completed==0?list.items.size()+" सामान के दाम देख रही हूँ।":"डिलीवरी का खर्च जाँच रही हूँ।");
    }

    private void fallback() {
        if(state!=State.SEARCH) return;
        state=State.SCREEN;
        for(Future<?> f:work) f.cancel(true);
        if(!VoiceAccessibilityService.isRunning()) { summary(); return; }
        screenStore=0;
        index=0;
        nextScreen();
    }

    private void nextScreen() {
        while(screenStore<stores.length) {
            Store store=stores[screenStore];
            Quote q=quotes.get(store);
            if(q.unavailable || q.total()>=0 || index>=list.items.size()) { screenStore++; index=0; continue; }
            if(SystemClock.elapsedRealtime()+500>=deadline) break;
            ShoppingList.Item item=list.items.get(index++);
            if(!ShoppingScreen.open(context,store,item)) { screenStore++; index=0; continue; }
            overlay.show("🔍 "+(screenStore+1)+"/"+stores.length+"  "+store.hindi+" • "+index+"/"+list.items.size()
                    +"\n"+item.query()+" का भाव और डिलीवरी");
            cue(store.hindi+" पर देख रही हूँ।");
            started=SystemClock.elapsedRealtime();
            main.postDelayed(()->checkScreen(store),350);
            return;
        }
        summary();
    }

    private void checkScreen(Store store) {
        if(state!=State.SCREEN) return;
        Quote q=quotes.get(store);
        ShoppingScreen screen=ShoppingScreen.read(store);
        try { if(screen!=null) screen.enrich(q,list); } catch(RuntimeException ignored) {}
        long slot=Math.min(2200,Math.max(650,(deadline-started)/Math.max(1,(stores.length-screenStore)*list.items.size()-index+1)));
        if(SystemClock.elapsedRealtime()-started<slot && !q.unavailable && q.total()<0) {
            main.postDelayed(()->checkScreen(store),300);
        } else nextScreen();
    }

    private void summary() {
        if(state!=State.SEARCH && state!=State.SCREEN) return;
        main.removeCallbacksAndMessages(null);
        String[] columns=new String[stores.length];
        StringBuilder msg=new StringBuilder("डिलीवरी सहित अनुमान। ");
        long lowest=Long.MAX_VALUE;
        int priced=0;
        Store cheapest=null;
        for(int i=0;i<stores.length;i++) {
            Store s=stores[i];
            Quote q=quotes.get(s);
            columns[i]=s.hindi+"\n"+q.summary();
            msg.append(s.hindi).append(" ");
            if(q.total()>=0) {
                msg.append(money(q.total())).append(" रुपये। ");
                priced++;
                if(q.total()<lowest) { lowest=q.total(); cheapest=s; }
                else if(q.total()==lowest) cheapest=null;
            } else msg.append(q.unavailable?"स्टॉक नहीं। ":"पूरा दाम नहीं मिला। ");
        }
        if(priced==0) {
            ActionExecutor.ExecutionCallback cb=callback;
            reset();
            overlay.show("कुल खर्च की पुष्टि नहीं हुई",columns);
            overlay.dismissLater();
            cb.onComplete(false,false,false,msg+"कोई सामान नहीं जोड़ा।");
            return;
        }
        if(priced>1 && cheapest!=null) {
            columns[Arrays.asList(stores).indexOf(cheapest)]+="\nसबसे कम";
            msg.append("मिले दामों में ").append(cheapest.hindi).append(" सबसे सस्ता है। ");
        }
        overlay.show("अनुमान • डिलीवरी और शुल्क सहित\nकिस ऐप से मँगवाऊँ?",columns);
        cartBudget=Math.max(1,ACTIVE_MS-(SystemClock.elapsedRealtime()-lookupStart));
        waitFor(State.CHOOSE,msg+"कौन से ऐप से मँगवाऊँ?");
    }

    private void waitFor(State next,String question) {
        state=next;
        main.removeCallbacksAndMessages(null);
        deadline=SystemClock.elapsedRealtime()+40000;
        main.postDelayed(this::reset,40000);
        callback.onComplete(true,false,true,question);
    }

    void reply(String raw,ActionExecutor.ExecutionCallback cb) {
        callback=cb;
        if(!waiting() || SystemClock.elapsedRealtime()>=deadline || ShoppingList.BLOCK.matcher(raw).find()) {
            finish(false,"समय पूरा हुआ या अनुरोध रद्द है।"); return;
        }
        if(state==State.PAYMENT) {
            boolean cod=raw.trim().matches("(?iu)(?:cash on delivery|cod|cash|कैश ऑन डिलीवरी|कैश|नकद)(?: कर दो| kar do)?");
            boolean gpay=raw.trim().matches("(?iu)(?:gpay|google pay|g pay|गूगल पे|जी पे)(?: se| से)?(?: कर दो| kar do)?");
            if(!cod && !gpay) { finish(false,"रुक गई। ऑर्डर नहीं किया।"); return; }
            ShoppingScreen current=ShoppingScreen.read(selected);
            if(current==null || current.bill(list)!=finalAmount) { stopCart(); return; }
            finish(true,(cod?"कैश ऑन डिलीवरी":"गूगल पे")+" चुना है। ऐप में यह विकल्प खुद चुनें। अभी ऑर्डर या भुगतान नहीं हुआ।");
            return;
        }
        selected=null;
        for(Store s:stores) if(s.chosen(raw) && quotes.get(s).total()>0) selected=s;
        if(selected==null || !VoiceAccessibilityService.isRunning()) {
            finish(false,selected==null?"ऐप की पुष्टि नहीं हुई। ऑर्डर रोक दिया।":"पहले वॉइस साथी की स्क्रीन सेवा चालू करें।"); return;
        }
        main.removeCallbacksAndMessages(null);
        deadline=SystemClock.elapsedRealtime()+cartBudget;
        main.postDelayed(this::stopCart,cartBudget);
        index=0;
        find();
    }

    private void find() {
        ShoppingList.Item item=list.items.get(index);
        overlay.show(selected.hindi+" • "+(index+1)+"/"+list.items.size()+"\n"+item.query()+" जाँच रही हूँ");
        cue(item.query()+" देख रही हूँ।");
        if(!ShoppingScreen.open(context,selected,item)) { stopCart(); return; }
        change(State.FIND);
    }
    private void change(State next) {
        state=next;
        started=SystemClock.elapsedRealtime();
        main.postDelayed(this::poll,450);
    }
    private void stopCart() {
        finish(false,"कार्ट की पुष्टि नहीं हुई। कुछ सामान जुड़ा हो सकता है। कृपया कार्ट देखें। ऑर्डर नहीं हुआ।");
    }

    private void poll() {
        if(!active() || waiting()) return;
        long now=SystemClock.elapsedRealtime();
        if(now>=deadline || now-started>5000) { stopCart(); return; }
        try {
            ShoppingScreen screen=ShoppingScreen.read(selected);
            ShoppingList.Item item=list.items.get(index);
            if(screen!=null) switch(state) {
                case FIND:
                    ShoppingScreen.Product p=screen.product(item);
                    if(p==null) break;
                    if(p.price!=quotes.get(selected).prices[index] || !screen.add(p)) { stopCart(); return; }
                    change(State.ADDED);
                    return;
                case ADDED:
                    if(!screen.added(item)) break;
                    if(index+1<list.items.size()) { index++; find(); }
                    else { change(State.CART); }
                    return;
                case CART:
                    if(!screen.viewCart()) break;
                    overlay.show("कार्ट का अंतिम बिल जाँच रही हूँ…");
                    observed=-1;
                    change(State.BILL);
                    return;
                case BILL:
                    long amount=screen.bill(list);
                    if(amount<=0 || observed!=amount) { observed=amount; break; }
                    finalAmount=amount;
                    String total="₹"+money(amount);
                    String diff=amount!=quotes.get(selected).total()?"अनुमान से अलग। ":"";
                    overlay.show(selected.hindi+" • "+diff+"अंतिम बिल "+total+"\nकैश ऑन डिलीवरी या गूगल पे?");
                    waitFor(State.PAYMENT,diff+"फ़ाइनल बिल "+total+" है। कैश ऑन डिलीवरी करूँ या गूगल पे से पेमेंट करूँ?");
                    return;
                default: return;
            }
            main.postDelayed(this::poll,350);
        } catch(RuntimeException e) { stopCart(); }
    }
}
