package com.voicesathi.ai;

import static com.voicesathi.ai.ShoppingPrices.*;

/** Run with java -ea after assembleDebug, using the debug classes and android.jar. */
public class ShoppingChecks {
    public static void main(String[] args) {
        for (String phrase : new String[] {
                "aadha liter Amul doodh, 1 kg tamatar, 1 kg aloo, 1 kg soyabean mangwana hai",
                "आधा लीटर अमूल दूध एक किलो टमाटर एक किलो आलू एक किलो सोयाबीन मंगवाना है",
                "aadha litre amul doodh aur 1 kg tamatar aur 1kg aloo aur 1kg soybean mangao"}) {
            ShoppingList list = ShoppingList.local(phrase);
            assert list.grocery && list.items.size() == 4;
            String[] expected={"amul milk 500ml","tomato 1kg","potato 1kg","soyabean 1kg"};
            for (int i=0;i<4;i++) assert list.items.get(i).query().equals(expected[i]) : list.items.get(i).query();
            ShoppingList.Item milk=list.items.get(0);
            assert milk.matches("Amul milk 500 ml ₹32 ADD");
            assert !milk.matches("Amul milk 1500 ml ₹32 ADD");
            assert !milk.matches("Amul milk 500 ml + 200 ml ₹32 ADD");
            assert !milk.matches("Milk 500 ml ₹32 ADD");
            assert !list.items.get(3).matches("Soyabean oil 1kg ₹95 ADD");
            assert !list.items.get(1).matches("Tomato ketchup 1kg ₹99 ADD");
        }
        assert !ShoppingList.local("Amazon par laptop compare karo").grocery;
        assert Store.BLINKIT.chosen("Blinkit se mangwa do");
        assert Store.BLINKIT.chosen("ब्लिंकिट से मंगवा दो");
        assert !Store.BLINKIT.chosen("Blinkit nahi");
        assert !Store.BLINKIT.chosen("Blinkit or zepto");
        for (String s : new String[]{"Delete","Reset","FORMAT","uninstall"}) assert ShoppingList.BLOCK.matcher(s).find();
        Quote q=new Quote(2);
        q.prices[0]=paise("90.25");
        assert q.total()==-1;
        q.prices[1]=paise("109.75");
        assert q.total()==-1;
        q.delivery=paise("25");
        q.handling=paise("4.50");
        assert q.total()==22950;
        q.threshold=paise("200");
        assert q.total()==20450;
        q.unavailable=true;
        assert q.total()==-1;
        System.out.println("Shopping checks passed");
    }
}
