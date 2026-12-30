package com.defha.ibaatha;

import java.util.HashMap;
import java.util.Map;

/** Arabic (default, RTL) + English strings. */
public final class I18n {
    private I18n() {}
    public static boolean arabic = true;

    private static final Map<String, String[]> S = new HashMap<>();
    private static void put(String k, String ar, String en) { S.put(k, new String[]{ar, en}); }

    static {
        put("app_name", "ابعتها", "Ibaatha");
        put("tagline", "نقل ملفات بدون إنترنت — سريع، آمن، ويستكمل", "Offline file transfer — fast, safe, resumable");
        put("send", "إرسال", "Send");
        put("receive", "استقبال", "Receive");
        put("send_sub", "ملفات • صور • فيديو • تطبيقات • جهات", "Files • Photos • Video • Apps • Contacts");
        put("receive_sub", "استقبل من هاتف أو متصفح", "Receive from a phone or browser");
        put("history", "السجل", "History");
        put("settings", "الإعدادات", "Settings");
        put("sent", "مرسَل", "Sent");
        put("received", "مستقبَل", "Received");
        put("incomplete", "غير مكتمل", "Incomplete");
        put("no_history", "لا شيء هنا بعد", "Nothing here yet");
        put("choose_content", "وش تبغى ترسل؟", "What do you want to send?");
        put("tab_files", "ملفات", "Files");
        put("tab_images", "صور", "Images");
        put("tab_videos", "فيديو", "Videos");
        put("tab_audio", "صوت", "Audio");
        put("tab_apps", "تطبيقات", "Apps");
        put("tab_contacts", "جهات", "Contacts");
        put("tab_text", "نص", "Text");
        put("pick_files", "اختيار ملفات", "Pick files");
        put("pick_folder", "اختيار مجلد كامل", "Pick a whole folder");
        put("selected", "المحدد", "Selected");
        put("next_device", "التالي: اختيار الجهاز", "Next: choose device");
        put("clear", "مسح", "Clear");
        put("select_all", "تحديد الكل", "Select all");
        put("search", "بحث…", "Search…");
        put("loading", "جارٍ التحميل…", "Loading…");
        put("need_permission", "نحتاج إذنًا لعرض هذا المحتوى", "Permission needed to show this content");
        put("grant", "منح الإذن", "Grant permission");
        put("text_hint", "اكتب أو الصق نصًا أو رابطًا…", "Type or paste text or a link…");
        put("paste_clipboard", "لصق من الحافظة", "Paste from clipboard");
        put("add_text", "إضافة النص للإرسال", "Add text to send");
        put("choose_device", "اختر الجهاز المستقبِل", "Choose receiving device");
        put("method_nearby", "قريب (نفس الشبكة)", "Nearby (same network)");
        put("method_qr", "رمز QR / رمز يدوي", "QR code / manual code");
        put("method_direct", "Wi-Fi Direct", "Wi-Fi Direct");
        put("method_hotspot", "نقطة اتصال", "Hotspot");
        put("method_bluetooth", "بلوتوث", "Bluetooth");
        put("method_browser", "متصفح (بدون تطبيق)", "Browser (no app)");
        put("searching_devices", "جارٍ البحث عن أجهزة «ابعتها» قريبة… تأكد أن الطرف الثاني فاتح «استقبال» وأنكم على نفس الشبكة.",
                "Searching for nearby Ibaatha devices… Make sure the other side opened Receive and you share a network.");
        put("no_devices", "ما لقينا جهازًا بعد. جرّب رمز QR أو Wi-Fi Direct أو نقطة الاتصال.",
                "No device found yet. Try QR code, Wi-Fi Direct, or hotspot.");
        put("recent_devices", "أجهزة أخيرة", "Recent devices");
        put("scan_qr", "مسح رمز QR بالكاميرا", "Scan QR with camera");
        put("manual_ip", "إدخال يدوي: عنوان IP", "Manual entry: IP address");
        put("pairing_code", "رمز الاقتران (6 أرقام)", "Pairing code (6 digits)");
        put("connect", "اتصال وإرسال", "Connect & send");
        put("paste_link", "لصق رابط/رمز منسوخ", "Paste copied link/code");
        put("receive_ready", "جاهز للاستقبال", "Ready to receive");
        put("receive_hint", "خلّي الطرف الثاني يمسح الرمز أو يختار جهازك من «قريب».",
                "Let the other side scan the code or pick your device from Nearby.");
        put("your_code", "رمز الاقتران", "Pairing code");
        put("your_address", "عنوانك على الشبكة", "Your network address");
        put("stop_receiving", "إيقاف الاستقبال", "Stop receiving");
        put("start_receiving", "بدء الاستقبال", "Start receiving");
        put("waiting_connection", "بانتظار اتصال…", "Waiting for connection…");
        put("hotspot_create", "إنشاء نقطة اتصال خاصة", "Create private hotspot");
        put("hotspot_hint", "إذا ما فيه شبكة مشتركة: أنشئ نقطة اتصال، والطرف الثاني ينضم لها من «نقطة اتصال» عنده أو يمسح الرمز.",
                "No shared network? Create a hotspot; the other side joins from their Hotspot option or scans the code.");
        put("hotspot_join_hint", "امسح رمز نقطة الاتصال من هاتف المستقبِل، أو أدخل اسمها وكلمة سرها:",
                "Scan the hotspot QR from the receiver phone, or enter its name and password:");
        put("ssid", "اسم الشبكة (SSID)", "Network name (SSID)");
        put("password", "كلمة السر", "Password");
        put("join_and_send", "انضمام وإرسال", "Join & send");
        put("browser_receive", "استقبال من متصفح", "Receive from browser");
        put("browser_send", "إرسال لمتصفح", "Send to browser");
        put("browser_hint", "أي هاتف أو آيفون أو كمبيوتر على نفس الشبكة يفتح هذا الرابط أو يمسح الرمز، وينزّل ملفاتك ويرفع لك ملفات — بدون تثبيت التطبيق.",
                "Any phone, iPhone, or computer on the same network opens this link or scans the code to download your files and upload to you — no app install.");
        put("browser_warn", "تنبيه: اتصال المتصفح داخل الشبكة المحلية وغير مشفّر (HTTP). استخدمه على شبكة تثق بها فقط، وأوقفه عند الانتهاء.",
                "Note: browser mode is local-network only and not encrypted (HTTP). Use it on a trusted network and stop it when done.");
        put("copy_link", "نسخ الرابط", "Copy link");
        put("stop_browser", "إيقاف وضع المتصفح", "Stop browser mode");
        put("direct_hint", "ابحث عن هاتف المستقبِل (لازم يكون فاتح «استقبال») ثم اضغط اسمه. قد يطلب النظام تأكيد الاتصال على الهاتفين.",
                "Find the receiver phone (it must have Receive open), then tap its name. Android may ask to confirm on both phones.");
        put("direct_search", "بحث عن أجهزة Wi-Fi Direct", "Search Wi-Fi Direct devices");
        put("bt_hint", "بديل أخير عند غياب الواي فاي — مناسب للملفات الصغيرة، بطيء للكبيرة. المستقبِل لازم يكون فاتح «استقبال».",
                "Last resort without Wi-Fi — fine for small files, slow for large ones. Receiver must have Receive open.");
        put("bt_search", "بحث بلوتوث", "Search Bluetooth");
        put("bt_paired", "أجهزة مقترنة", "Paired devices");
        put("incoming", "طلب إرسال وارد", "Incoming transfer request");
        put("wants_to_send", "يريد إرسال", "wants to send");
        put("files_count", "ملف", "file(s)");
        put("accept", "قبول", "Accept");
        put("reject", "رفض", "Reject");
        put("free_space", "المساحة الحرة", "Free space");
        put("save_to", "يُحفظ في", "Saved to");
        put("transferring", "جارٍ النقل", "Transferring");
        put("pause", "إيقاف مؤقت", "Pause");
        put("resume", "استئناف", "Resume");
        put("cancel", "إلغاء", "Cancel");
        put("paused", "متوقف مؤقتًا", "Paused");
        put("paused_by_peer", "أوقفه الطرف الثاني مؤقتًا", "Paused by the other side");
        put("waiting_approval", "بانتظار قبول المستقبِل…", "Waiting for receiver to accept…");
        put("connecting", "جارٍ الاتصال…", "Connecting…");
        put("reconnecting", "انقطع الاتصال — إعادة محاولة واستكمال من حيث وقف…",
                "Connection lost — retrying and resuming where it stopped…");
        put("done_ok", "تم النقل بنجاح", "Transfer complete");
        put("done_fail", "لم يكتمل النقل", "Transfer did not complete");
        put("encrypted", "مشفّر بين التطبيقين", "Encrypted app-to-app");
        put("not_encrypted", "بدون تشفير (الطرف الثاني لا يدعمه)", "Not encrypted (peer does not support it)");
        put("speed", "السرعة", "Speed");
        put("eta", "المتبقي تقريبًا", "ETA");
        put("open", "فتح", "Open");
        put("share", "مشاركة", "Share");
        put("delete", "حذف", "Delete");
        put("resend", "إعادة إرسال", "Resend");
        put("install", "تثبيت التطبيق", "Install app");
        put("copy_text", "نسخ النص", "Copy text");
        put("import_contacts", "استيراد جهات الاتصال", "Import contacts");
        put("resume_hint", "البيانات المستلمة محفوظة. أعد الاتصال بنفس الجهاز وأرسل نفس الملفات ليستكمل من حيث وقف.",
                "Received bytes are kept. Reconnect to the same device and send the same files to resume where it stopped.");
        put("delete_incomplete_q", "حذف البيانات غير المكتملة نهائيًا؟", "Delete the incomplete data permanently?");
        put("yes_delete", "نعم، احذف", "Yes, delete");
        put("back", "رجوع", "Back");
        put("done", "تم", "Done");
        put("error_title", "صارت مشكلة", "Something went wrong");
        put("copy_details", "نسخ التفاصيل", "Copy details");
        put("copied", "نُسخ", "Copied");
        // errors: what happened + what to do
        put("err_bad_code", "رمز الاقتران غير صحيح. تأكد من الرمز الظاهر على هاتف المستقبِل وحاول ثانية.",
                "Wrong pairing code. Check the code shown on the receiver phone and try again.");
        put("err_rejected", "رفض المستقبِل الطلب. اطلب منه القبول ثم حاول ثانية.",
                "The receiver rejected the request. Ask them to accept, then try again.");
        put("err_no_space", "مساحة المستقبِل ما تكفي لهذه الملفات. حرّر مساحة أو أرسل جزءًا منها.",
                "The receiver does not have enough free space. Free some space or send part of the files.");
        put("err_connect", "تعذّر الاتصال بالجهاز. تأكد أن الطرف الثاني فاتح «استقبال»، وأنكم على نفس الشبكة، أو جرّب Wi-Fi Direct / نقطة الاتصال.",
                "Could not connect. Make sure the other side has Receive open and you share a network, or try Wi-Fi Direct / hotspot.");
        put("err_disconnected", "انقطع الاتصال أثناء النقل. البيانات المستلمة محفوظة، وأعد المحاولة ليستكمل من حيث وقف — لن يبدأ من الصفر.",
                "Connection dropped mid-transfer. Received bytes are kept; retry to resume where it stopped — it will not restart from zero.");
        put("err_verify", "فشل التحقق من سلامة ملف. لم يُعلن نجاحًا ولم يُحفظ كملف نهائي. أعد الإرسال ليستكمل/يُصلح.",
                "A file failed integrity verification. It was not marked successful or saved as final. Send again to resume/repair.");
        put("err_generic", "حدث خطأ غير متوقع. جرّب ثانية، وإذا تكرر انسخ التفاصيل.",
                "An unexpected error happened. Try again; if it repeats, copy the details.");
        put("err_no_wifi", "الواي فاي غير متصل بشبكة. شغّل الواي فاي واتصل بنفس شبكة الطرف الثاني، أو استخدم Wi-Fi Direct / نقطة اتصال / بلوتوث.",
                "Wi-Fi is not connected to a network. Join the same network as the other side, or use Wi-Fi Direct / hotspot / Bluetooth.");
        put("err_permission", "الإذن مرفوض، فما نقدر نكمل بهذه الطريقة. امنح الإذن أو جرّب طريقة اتصال ثانية.",
                "Permission denied, so this method cannot continue. Grant it or try another connection method.");
        put("err_hotspot", "تعذّر إنشاء/الانضمام لنقطة الاتصال. جرّب إطفاء نقطة الاتصال العادية بالهاتف، أو استخدم Wi-Fi Direct.",
                "Could not create/join the hotspot. Try turning off the phone's regular hotspot, or use Wi-Fi Direct.");
        put("err_direct", "تعذّر اتصال Wi-Fi Direct. تأكد أن الواي فاي شغال على الهاتفين وأن المستقبِل فاتح «استقبال»، ثم حاول ثانية.",
                "Wi-Fi Direct connection failed. Make sure Wi-Fi is on for both phones and the receiver has Receive open, then retry.");
        put("err_bt", "تعذّر اتصال البلوتوث. تأكد أنه شغال على الهاتفين وأن المستقبِل فاتح «استقبال».",
                "Bluetooth connection failed. Make sure it is on for both phones and the receiver has Receive open.");
        // settings
        put("language", "اللغة / Language", "Language / اللغة");
        put("theme", "المظهر", "Theme");
        put("theme_system", "حسب النظام", "System");
        put("theme_light", "فاتح", "Light");
        put("theme_dark", "داكن", "Dark");
        put("device_name", "اسم جهازك (يظهر للطرف الثاني)", "Your device name (shown to the other side)");
        put("receive_folder", "مجلد الاستقبال", "Receive folder");
        put("conflict", "عند تعارض اسم ملف موجود", "When a file name already exists");
        put("conflict_keep", "الاحتفاظ بالاثنين (افتراضي)", "Keep both (default)");
        put("conflict_replace", "استبدال الموجود", "Replace existing");
        put("conflict_skip", "تخطي الملف", "Skip the file");
        put("trusted", "أجهزة موثوقة (قبول تلقائي)", "Trusted devices (auto-accept)");
        put("trusted_hint", "مطفأ افتراضيًا. عند تشغيله، الأجهزة التي توافق عليها مرة تُقبل تلقائيًا بعدها بدون رمز. فعّله فقط لأجهزتك أنت.",
                "Off by default. When on, devices you approve once are auto-accepted later without a code. Enable only for your own devices.");
        put("encryption", "تشفير النقل بين التطبيقين", "Encrypt app-to-app transfer");
        put("encryption_hint", "ECDH + AES-GCM. وضع المتصفح غير مشفّر دائمًا ويُحذَّر منه.",
                "ECDH + AES-GCM. Browser mode is never encrypted and warns about it.");
        put("legal", "الإشعارات القانونية", "Legal notices");
        put("about", "عن «ابعتها»", "About Ibaatha");
        put("about_body", "نقل ملفات بدون إنترنت ولا حسابات ولا إعلانات: نفس الشبكة، Wi-Fi Direct، نقطة اتصال خاصة، بلوتوث، ومتصفح لأي جهاز. استكمال حقيقي بعد الانقطاع وتحقق SHA-256 قبل الحفظ النهائي.",
                "Offline file transfer with no accounts or ads: same network, Wi-Fi Direct, private hotspot, Bluetooth, and browser mode for any device. True resume after interruption and SHA-256 verification before final save.");
        put("choose_language", "اختر اللغة", "Choose language");
        put("system_apps", "إظهار تطبيقات النظام", "Show system apps");
        put("install_hint", "قد يطلب أندرويد إذن «تثبيت تطبيقات غير معروفة» لهذا التطبيق أول مرة.",
                "Android may ask for the 'install unknown apps' permission for this app the first time.");
        put("received_text", "نص مستلم", "Received text");
        put("method_label_lan", "نفس الشبكة", "Same network");
        put("method_label_direct", "Wi-Fi Direct", "Wi-Fi Direct");
        put("method_label_hotspot", "نقطة اتصال", "Hotspot");
        put("method_label_bt", "بلوتوث", "Bluetooth");
        put("method_label_browser", "متصفح", "Browser");
        put("already_there", "موجود أصلًا عند المستقبِل — تُخطّي", "Already at receiver — skipped");
        put("skipped_conflict", "تُخطّي لتعارض الاسم", "Skipped (name conflict)");
        put("favorite", "مفضلة", "Favorite");
        put("unfavorite", "إزالة من المفضلة", "Remove favorite");
    }

    public static String t(String key) {
        String[] v = S.get(key);
        if (v == null) return key;
        return arabic ? v[0] : v[1];
    }
}
