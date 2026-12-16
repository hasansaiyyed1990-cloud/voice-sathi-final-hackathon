package com.voicesathi.ai;

import android.content.*;
import android.net.Uri;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.*;
import java.util.regex.*;
import static com.voicesathi.ai.ShoppingPrices.*;

final class ShoppingScreen {
    private static final String PRICE="₹\\s*([0-9]+(?:,[0-9]{2,3})*(?:\\.[0-9]{1,2})?)";
    private static final Pattern MONEY=Pattern.compile(PRICE);
    private static final Pattern OUT=Pattern.compile("(?iu)out of stock|sold out|unavailable|notify me|उपलब्ध नहीं");
    private static final Pattern ADD=Pattern.compile("(?iu)add|add to cart|add to basket|जोड़ें|कार्ट में जोड़ें");
    private static final Pattern CART=Pattern.compile("(?iu)(?:view |go to |open )?(?:cart|basket|bag)(?:[ ,•]+\\d+ items?)?|कार्ट देखें");
    private final List<AccessibilityNodeInfo> nodes=new ArrayList<>();
    private final List<String> labels=new ArrayList<>();
    private final Map<AccessibilityNodeInfo,String> rows=new HashMap<>();
    private final Store store;
    private int visited;

    static boolean open(Context context,Store store,ShoppingList.Item item) {
        try {
            String query=item.quantity.equals("1pc")?item.name:item.query();
            Intent intent=new Intent(Intent.ACTION_VIEW,Uri.parse(store.url+Uri.encode(query)))
                    .setPackage(store.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch(RuntimeException missing) { return false; }
    }

    private ShoppingScreen(Store store) { this.store=store; }
    static ShoppingScreen read(Store store) {
        VoiceAccessibilityService service=VoiceAccessibilityService.getInstance();
        if(service==null) return null;
        ShoppingScreen screen=new ShoppingScreen(store);
        try {
            screen.scan(service.getRootInActiveWindow(),0);
            return screen;
        } catch(RuntimeException hidden) { return null; }
    }

    // Package-scoped visible accessibility dump. Keep the node references for this frame only.
    private String scan(AccessibilityNodeInfo node,int depth) {
        if(node==null || ++visited>450 || depth>32 || node.isPassword()
                || !store.pkg.equals(String.valueOf(node.getPackageName()))) throw new IllegalStateException();
        if(!node.isVisibleToUser()) return "";
        StringBuilder text=new StringBuilder();
        if(!node.isEditable()) {
            String label=label(node);
            if(!label.isEmpty()) { labels.add(label); nodes.add(node); text.append(label); }
        }
        for(int i=0;i<node.getChildCount();i++) {
            String child=scan(node.getChild(i),depth+1);
            if(text.length()<=300 && !child.isEmpty()) text.append(' ').append(child);
        }
        String row=text.toString().trim();
        rows.put(node,row);
        return row;
    }

    private static String label(AccessibilityNodeInfo node) {
        CharSequence value=node.getText();
        if(value==null || value.length()==0) value=node.getContentDescription();
        return value==null?"":value.toString().replaceAll("\\s+"," ").trim();
    }

    private String row(AccessibilityNodeInfo parent) {
        return rows.getOrDefault(parent,"");
    }

    private static long price(String row) {
        Matcher m=MONEY.matcher(row);
        if(!m.find()) return -1;
        long value=paise(m.group(1).replace(",",""));
        return m.find() ? -1 : value;
    }

    static final class Product {
        AccessibilityNodeInfo button;
        long price;
    }

    Product product(ShoppingList.Item item) {
        Product match=null;
        for(int i=0;i<nodes.size();i++) {
            if(!ADD.matcher(labels.get(i)).matches()) continue;
            AccessibilityNodeInfo button=nodes.get(i);
            AccessibilityNodeInfo parent=button;
            for(int depth=0;depth<4 && parent!=null;depth++) {
                parent=parent.getParent();
                if(parent==null) break;
                String text=row(parent);
                if(text.length()>300 || ShoppingList.BLOCK.matcher(text).find() || OUT.matcher(text).find()) break;
                if(!item.matches(text) || price(text)<=0) continue;
                if(match!=null) return null;
                match=new Product();
                match.button=button;
                match.price=price(text);
                break;
            }
        }
        return match;
    }

    private boolean tap(AccessibilityNodeInfo node, Pattern allowed) {
        VoiceAccessibilityService acc=VoiceAccessibilityService.getInstance();
        AccessibilityNodeInfo root=acc==null?null:acc.getRootInActiveWindow();
        if(root==null || !store.pkg.equals(String.valueOf(root.getPackageName()))
                || !store.pkg.equals(String.valueOf(node.getPackageName()))
                || node.getWindowId()!=root.getWindowId() || !node.refresh() || !node.isEnabled()
                || !node.isVisibleToUser() || node.isEditable()
                || !allowed.matcher(label(node)).matches()) return false;
        String all=label(node)+" "+node.getContentDescription();
        if(ShoppingList.BLOCK.matcher(all).find() || all.matches("(?iu).*(pay|order|buy|checkout|subscribe|remove|भुगतान).*")) return false;
        // Blinkit/Zepto (React Native): the "ADD" text node is usually NOT
        // clickable; its parent container is. Climb up to 4 levels, then
        // fall back to a gesture tap on the label centre.
        AccessibilityNodeInfo target=node;
        for(int depth=0;depth<4 && target!=null && !target.isClickable();depth++)
            target=target.getParent();
        if(target!=null && target.isClickable() && target.isEnabled() && target.isVisibleToUser()
                && store.pkg.equals(String.valueOf(target.getPackageName()))
                && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        android.graphics.Rect box=new android.graphics.Rect();
        node.getBoundsInScreen(box);
        return !box.isEmpty() && acc.tapAt(box.centerX(),box.centerY());
    }

    boolean add(Product p) { return tap(p.button,ADD); }
    boolean viewCart() {
        AccessibilityNodeInfo found=null;
        for(int i=0;i<labels.size();i++) if(CART.matcher(labels.get(i)).matches()) {
            if(found!=null) return false;
            found=nodes.get(i);
        }
        return found!=null && tap(found,CART);
    }

    boolean added(ShoppingList.Item item) {
        for(int i=0;i<labels.size();i++) {
            if(!labels.get(i).matches("(?iu)1|quantity[: ]+1|added to cart|added to basket")) continue;
            AccessibilityNodeInfo parent=nodes.get(i).getParent();
            for(int j=0;j<3 && parent!=null;j++,parent=parent.getParent()) {
                String text=row(parent);
                if(text.length()<300 && item.matches(text) && price(text)>0
                        && !OUT.matcher(text).find() && text.matches("(?iu).*(added to|quantity|decrease|minus|−|\\+).*")) return true;
            }
        }
        return false;
    }

    private long amount(String key) {
        long found=-1;
        for(int i=0;i<labels.size();i++) {
            String s=labels.get(i);
            String prefix="(?iu)(?:"+key+")\\s*:?\\s*";
            if(s.matches(prefix) && i+1<labels.size()) s+=" "+labels.get(i+1);
            if(!s.matches(prefix+"(?:"+PRICE+"|free|मुफ़्त)")) continue;
            long value=s.contains("₹")?price(s):0;
            if(found!=-1 && value!=found) return -1;
            found=value;
        }
        return found;
    }

    void enrich(Quote q,ShoppingList list) {
        for(int i=0;i<q.prices.length;i++) {
            ShoppingList.Item item=list.items.get(i);
            for(String text:labels) if(item.matches(text) && OUT.matcher(text).find()) q.unavailable=true;
            Product p=product(item);
            if(p!=null) q.prices[i]=p.price;
        }
        long delivery=amount("delivery(?: charge| charges| fee)?|डिलीवरी शुल्क");
        long handling=amount("handling (?:fee|charges?)|हैंडलिंग शुल्क");
        if(delivery>=0) { q.delivery=delivery; q.threshold=-1; }
        if(handling>=0) q.handling=handling;
        for(String s:labels) if(s.matches("(?iu)free delivery (?:on orders )?(?:from|of|at least) "+PRICE+"(?: and above| or more)?"))
            q.threshold=price(s);
    }

    long bill(ShoppingList list) {
        if(labels.stream().anyMatch(s->OUT.matcher(s).find())) return -1;
        if(labels.stream().noneMatch(s->s.matches("(?iu)(?:cart|basket|bag|order summary|bill details|your cart|कार्ट|बिल विवरण)(?: \\(.*\\))?"))) return -1;
        if(labels.stream().noneMatch(s->s.matches("(?iu)(?:.*\\()?" + list.items.size()+" (?:items?|products?|वस्तुएँ)\\)?"))) return -1;
        Set<Integer> matched=new HashSet<>();
        for(ShoppingList.Item item:list.items) {
            boolean found=false;
            for(int i=0;i<labels.size();i++) {
                if(matched.contains(i)) continue;
                if(item.matches(labels.get(i)) || (i+1<labels.size()
                        && labels.get(i+1).matches("(?iu)\\d+(?:\\.\\d+)? *(kg|ml|l|g|pcs?)")
                        && item.matches(labels.get(i)+" "+labels.get(i+1)))) {
                    matched.add(i);
                    found=true;
                    break;
                }
            }
            if(!found) return -1;
        }
        return amount("grand total|total payable|amount payable|total amount payable|to pay|total to pay|कुल देय|देय राशि");
    }
}
