package com.voicesathi.ai;

import org.json.*;
import java.util.*;
import java.util.regex.*;
import java.math.BigDecimal;

final class ShoppingList {
    static final String SCHEMA = "For shopping use COMPARE_GROCERY with target as an object "
            + "{\"category\":\"QUICK_COMMERCE\",\"items\":[{\"name\":\"Amul milk\",\"quantity\":\"500ml\"},"
            + "{\"name\":\"tomato\",\"quantity\":\"1kg\"},{\"name\":\"potato\",\"quantity\":\"1kg\"},"
            + "{\"name\":\"soyabean\",\"quantity\":\"1kg\"}]}. This example means aadha liter Amul doodh, "
            + "1 kg tamatar, 1 kg aloo, 1 kg soyabean mangwana hai. Extract only requested products, "
            + "preserve brands and variants, English search names, one object per product. Normalize aadha=half, "
            + "paav=250g, dedh=1.5, canonical quantities in g, kg, ml, l or pc, default 1pc. "
            + "Use QUICK_COMMERCE for groceries or ECOMMERCE for other retail. Never substitute items.";
    static final Pattern BLOCK = Pattern.compile("(?iu)delete|reset|format|uninstall|डिलीट|रीसेट|फॉर्मेट|अनइंस्टॉल");
    static final Pattern COMMAND = Pattern.compile("(?iu)blinkit|zepto|instamart|amazon|flipkart|ब्लिंकिट|जेप्टो|ज़ेप्टो|इंस्टामार्ट|अमेज़?न|फ्लिपकार्ट|mangwa|manga(?:o|na)|mangao|मंग[ाव]|खरीद|kharid|compare|sasta|daam|bhav|कीमत|दाम|order karo|shopping list|किराने");
    private static final String[][] ALIASES = {
        {"amul","अमूल"}, {"milk","दूध","doodh","dudh"}, {"tomato","tomatoes","टमाटर","tamatar"},
        {"potato","potatoes","आलू","aloo","alu"}, {"soyabean","soybean","सोयाबीन","सोयाबिन"},
        {"rice","चावल","chawal"}, {"flour","आटा","atta"}, {"sugar","चीनी","chini"},
        {"onion","प्याज","प्याज़","pyaz"}, {"oil","तेल","tel"}, {"salt","नमक","namak"},
        {"curd","दही","dahi"}, {"eggs","अंडे"}, {"bread","ब्रेड"}, {"dal","दाल"}
    };
    static final class Item {
        final String name, quantity;
        Item(String name, String quantity) {
            this.name = normalize(name);
            this.quantity = quantity;
            if (!this.name.matches("[\\p{L}\\p{M}0-9][\\p{L}\\p{M}0-9 .&'/-]{0,69}")
                    || BLOCK.matcher(name).find() || !quantity.matches("[1-9][0-9]{0,4}(kg|g|ml|l|pc)"))
                throw new IllegalArgumentException();
        }
        String query() { return name + " " + quantity; }
        boolean matches(String row) {
            String s = " " + normalize(row).replaceAll("[^\\p{L}\\p{M}0-9.]+"," ") + " ";
            for (String word : name.split(" ")) if (!s.contains(" " + word + " ")) return false;
            for (String variant : new String[]{"oil","chunks","sauce","ketchup","powder","chips","juice","shake","paste","cover","case","protector"})
                if (s.contains(" "+variant+" ") && !(" "+name+" ").contains(" "+variant+" ")) return false;
            if (s.matches(".* (?:combo|multipack|bundle|pack of [2-9]|[2-9] x) .*")) return false;
            Matcher units = Pattern.compile("(?<![0-9.])([0-9]+(?:\\.[0-9]+)?) *(kg|ml|g|l|pcs?)(?![a-z])").matcher(s);
            if (!units.find()) return quantity.equals("1pc");
            return quantity.equals(unit(units.group(1), units.group(2))) && !units.find();
        }
    }

    final List<Item> items = new ArrayList<>();
    boolean grocery;
    private void add(Item item) {
        if (items.size() >= 10) throw new IllegalArgumentException();
        for (Item previous : items) if (previous.name.equals(item.name)) throw new IllegalArgumentException();
        items.add(item);
    }

    static String normalize(String s) {
        s = s.toLowerCase(Locale.ROOT);
        for (int i=0;i<10;i++) s=s.replace((char)('०'+i),(char)('0'+i));
        for (String[] aliases : ALIASES)
            for (int i=1;i<aliases.length;i++)
                s=s.replaceAll("(?<![\\p{L}\\p{M}0-9])"+aliases[i]+"(?![\\p{L}\\p{M}0-9])",aliases[0]);
        return s.replaceAll("(?<![\\p{L}\\p{M}0-9])(aadha|adha|आधा|आधी)(?![\\p{L}\\p{M}0-9])","0.5")
                .replaceAll("(?<![\\p{L}\\p{M}0-9])(dedh|डेढ़)(?![\\p{L}\\p{M}0-9])","1.5")
                .replaceAll("(?<![\\p{L}\\p{M}0-9])(ek|एक|one)(?![\\p{L}\\p{M}0-9])","1")
                .replaceAll("(?<![\\p{L}\\p{M}0-9])(do|दो|two) (?=kilo|kg|किलो|लीटर|lit)","2 ")
                .replaceAll("(?<![\\p{L}\\p{M}0-9])(paav|पाव)(?![\\p{L}\\p{M}0-9])","250g")
                .replaceAll("(kilograms?|kilos?|किलोग्राम|किलो|केजी)(?![\\p{L}\\p{M}0-9])","kg")
                .replaceAll("(millilitres?|milliliters?|एमएल)(?![\\p{L}\\p{M}0-9])","ml")
                .replaceAll("(litres?|liters?|लीटर|लिटर|ltr)(?![\\p{L}\\p{M}0-9])","l")
                .replaceAll("(grams?|ग्राम|gm)(?![\\p{L}\\p{M}0-9])","g")
                .replaceAll("\\s+"," ").trim();
    }

    static String unit(String value,String u) {
        BigDecimal n=new BigDecimal(value);
        boolean liquid=u.equals("l") || u.equals("ml");
        if (u.startsWith("pc")) return n.intValueExact()+"pc";
        if (u.equals("kg") || u.equals("l")) n=n.movePointRight(3);
        int base=n.intValueExact();
        return base%1000==0 ? base/1000+(liquid?"l":"kg") : base+(liquid?"ml":"g");
    }

    static ShoppingList json(String input) throws JSONException {
        JSONObject o=new JSONObject(input);
        ShoppingList list=new ShoppingList();
        String category=o.getString("category");
        if (!category.matches("QUICK_COMMERCE|ECOMMERCE")) throw new JSONException("category");
        list.grocery=category.equals("QUICK_COMMERCE");
        JSONArray array=o.getJSONArray("items");
        if (array.length()==0) throw new JSONException("items");
        for(int i=0;i<array.length();i++) {
            JSONObject item=array.getJSONObject(i);
            Matcher m=Pattern.compile("([0-9]+(?:\\.[0-9]+)?) *(kg|g|l|ml|pcs?)").matcher(item.getString("quantity").toLowerCase(Locale.ROOT));
            if(!m.matches()) throw new JSONException("quantity");
            list.add(new Item(item.getString("name"),unit(m.group(1),m.group(2))));
        }
        return list;
    }

    static ShoppingList local(String raw) {
        ShoppingList list=new ShoppingList();
        String s=normalize(raw).replaceAll("(?<![\\p{L}\\p{M}0-9])(?:mangwa(?:na|o)?|mangao|mangana|मंगवाना|मंगाना|मंगाओ|खरीदना|kharidna|hai|है|हैं|compare|daam|bhav|sasta|kahan|batao|karo|check|ka|ke|par|se|blinkit|zepto|instamart|amazon|flipkart|do|order|दाम|बताओ|करो|का|के)(?![\\p{L}\\p{M}0-9])"," ")
                .replaceAll("\\s+"," ").trim();
        String q="\\d+(?:\\.\\d+)? *(?:kg|g|ml|l|pcs?)\\b";
        s=s.replaceAll(" +(?:और|aur|and) +",",").replaceAll("(?<=\\p{L}) +(?="+q+")",",");
        Pattern p=Pattern.compile("^(\\d+(?:\\.\\d+)?) *(kg|g|ml|l|pcs?) +(.+)$");
        for(String chunk:s.split(" *, *| और | aur | and |[।;]")) {
            if(chunk.trim().isEmpty()) continue;
            Matcher m=p.matcher(chunk.trim());
            String name=m.matches()?m.group(3).trim():chunk.trim();
            if(name.matches(".*\\d.*") || name.split(" ").length>5) throw new IllegalArgumentException();
            list.add(new Item(name,m.matches()?unit(m.group(1),m.group(2)):"1pc"));
        }
        if(list.items.isEmpty()) throw new IllegalArgumentException();
        list.grocery=!s.matches(".*\\b(phone|mobile|tv|earbuds|headphones?|shoes|laptop|charger|shirt|watch|jeans|camera|fan|keyboard|mouse|tablet|फो़?न|मोबाइल|जूते|लैपटॉप)\\b.*")
                && !raw.toLowerCase(Locale.ROOT).matches(".*(amazon|flipkart|अमेज़?न|फ्लिपकार्ट).*");
        return list;
    }
}
