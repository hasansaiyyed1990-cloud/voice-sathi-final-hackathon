package com.voicesathi.ai;

import static com.voicesathi.ai.HybridIntentRouter.LocalAction.*;

public class VoiceActionChecks {
    static void check(String speech, HybridIntentRouter.LocalAction action, String target) {
        HybridIntentRouter.LocalCommand c = HybridIntentRouter.parseLocalCommand(speech);
        assert c != null && c.action == action && c.target.equals(target) : speech;
    }

    public static void main(String[] args) {
        check("Mamu ka whatsapp chat khol", OPEN_WHATSAPP_CHAT, "mamu");
        check("open Ali Khan chat on whatsapp", OPEN_WHATSAPP_CHAT, "ali khan");
        check("मामू की व्हाट्सएप चैट खोलो", OPEN_WHATSAPP_CHAT, "मामू");
        check("Mamu ko whatsapp video call kar", WHATSAPP_VIDEO_CALL, "mamu");
        check("whatsapp par video call laga", WHATSAPP_VIDEO_CALL, "");
        check("मामू को व्हाट्सएप वीडियो कॉल करो", WHATSAPP_VIDEO_CALL, "मामू");
        for (String s : new String[]{"ad skip kar","skip ad","youtube ad hata","यूट्यूब ऐड हटा"})
            check(s,SKIP_YT_AD,"");
        check("Mamu par call forwarding kar", CALL_FORWARDING,"mamu");
        check("9876543210 par call forwarding kar", CALL_FORWARDING,"9876543210");
        check("call forwarding band kar",CALL_FORWARDING,"off");
        check("call forwarding off kar",CALL_FORWARDING,"off");
        check("vi app me data check kar",CHECK_VI_DATA,"");
        check("mera data kitna bacha hai",CHECK_VI_DATA,"");
        check("मेरा डेटा कितना बचा है",CHECK_VI_DATA,"");
        assert HybridIntentRouter.parseLocalCommand("open WhatsApp")==null;
        assert HybridIntentRouter.parseLocalCommand("Mamu ko whatsapp message bhejo")==null;
        assert ActionExecutor.spokenNumber("nine eight seven six five four three two one zero").equals("9876543210");
        assert ActionExecutor.spokenNumber("नौ आठ सात छह पांच चार तीन दो एक शून्य").equals("9876543210");
        assert ActionExecutor.spokenNumber("९८७६५ ४३२१०").equals("9876543210");
        assert ActionExecutor.spokenNumber("*21*9876543210#").isEmpty();
        assert ActionExecutor.international("9876543210").equals("919876543210");
        assert ActionExecutor.international("919876543210").equals("919876543210");
        assert "1.25 जीबी".equals(ActionExecutor.balance("2 GB/day plan. 1.25 GB left"));
        assert "512 एमबी".equals(ActionExecutor.balance("Data balance: 512MB"));
        assert ActionExecutor.balance("2 GB/day plan. 512 MB used")==null;
        assert ActionExecutor.balance("2 GB left and 1 GB left")==null;
        System.out.println("29 voice action checks passed");
    }
}
