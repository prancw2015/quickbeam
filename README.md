# Abu Haiba Sender (`com.quickbeam.share`)

تطبيق أندرويد مجاني وخفيف وبدون إعلانات لنقل الملفات والتطبيقات بسرعة عالية محليًا عبر **Wi-Fi / Hotspot** (بدون سحابة أو سيرفرات خارجية)، بواجهة **فيروزية (Teal)** حديثة وخط **`IBM Plex Sans Arabic`** مع دعم **التحديث الداخلي المباشر من GitHub وإشعارات التحديثات التلقائية**.

## أحدث إصدار: `v1.6.1` (`versionCode 8`)
- [تحميل آخر نسخة APK مباشرة (`QuickBeam-v1.6.1.apk`)](https://github.com/prancw2015/quickbeam/raw/releases/QuickBeam-v1.6.1.apk)
- [صفحة الإصدارات على GitHub](https://github.com/prancw2015/quickbeam/releases/latest)

## أبرز التحديثات في `v1.6.1`
- **إصلاح الإغلاق الفوري عند فتح التطبيق (Crash fix):**
  - عدم ضغط ملفات الخطوط (`.ttf`/`.otf`) داخل حزمة الـ APK (`-0 ttf -0 otf` في `aapt2 link`)، وهو السبب الذي كان يمنع `Resources.getFont()` / ثيم التطبيق من فتح الخطوط ويتسبب في كراش فوري عند التشغيل.
  - إزالة `android:fontFamily` من `AppTheme` والاعتماد على تطبيق الخط الآمن داخل `UiHelper` مع `try/catch (Throwable)` احتياطي لأي جهاز أو واجهة أندرويد.
  - تأجيل ضبط ألوان وأيقونات شريط الحالة والتنقل (`applySystemBars`) إلى ما بعد تثبيت `decorView` لحماية أندرويد 12–16 وواجهات الشركات (`HyperOS` / `Realme UI`).
- **تغيير اسم التطبيق إلى الإنجليزية:** **`Abu Haiba Sender`**.
- **كل مميزات `v1.6.0`:**
  - اللون الفيروزي (Teal) للوضعين الفاتح والداكن + خط `IBM Plex Sans Arabic` بـ 4 أوزان.
  - إشعارات تلقائية عند صدور أي تحديث جديد (`quickbeam_updates` + فحص خلفي كل 12 ساعة عبر `JobScheduler`).
  - رادار بحث نابض (`RadarPulseView`)، بطاقة إرسال رئيسية بتدرج فيروزي، شريط إرسال عائم، منتقي ملفات بشبكة 3 أعمدة للصور والفيديو، تبويب تطبيقات بـ `ViewHolder`، وشريط تنقل Material 3.

## إعادة البناء محليًا
1. ضع ملف `quickbeam-release.jks` وملف `signing.properties` الخاصين بك داخل مجلد المشروع (غير مرفوعين على GitHub لأمان المفتاح).
2. شغّل `./build.sh` (يحتاج OpenJDK 11+ وAndroid SDK `android-35` و`build-tools/35.0.0`).
