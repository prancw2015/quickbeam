# QuickBeam — نقل سريع (`com.quickbeam.share`)

تطبيق أندرويد مجاني وخفيف وبدون إعلانات لنقل الملفات بسرعة عالية محليًا عبر **Wi-Fi / Hotspot** (بدون سحابة أو سيرفرات خارجية)، مع دعم **التحديث الداخلي المباشر من GitHub**.

## أحدث إصدار: `v1.4.0` (`versionCode 5`)
- [تحميل آخر نسخة APK مباشرة (`QuickBeam-v1.4.0.apk`)](https://github.com/prancw2015/quickbeam/raw/releases/QuickBeam-v1.4.0.apk)
- [صفحة الإصدارات على GitHub](https://github.com/prancw2015/quickbeam/releases/latest)

## أبرز المميزات
- **تحديث داخلي أونلاين (جديد في `v1.4.0`):**
  - زر **«فحص التحديثات أونلاين»** داخل التطبيق (في الهيدر وفي تبويب الإرسال).
  - يفحص `releases/version.json` عبر CDN (مع fallback لـ GitHub Releases API)، وينزّل التحديث داخل التطبيق مع شريط تقدم، ويتحقق من `SHA-256`، ثم يفتح مثبّت أندرويد مباشرةً.
- **إرسال التطبيق نفسه (`APK`):**
  - تحميل مباشر عبر باركود QR (`GET /app.apk`) بدون إنترنت.
  - مشاركة عبر تطبيقات النظام (`Bluetooth` / `WhatsApp` / `Telegram` / `Quick Share`) باستخدام `SelfApkProvider`.
  - إضافة التطبيق لقائمة الإرسال أو حفظ نسخة APK داخل `Downloads/QuickBeam/`.
- **إقران صريح قبل الإرسال:** باركود `QR Code` حقيقي (`ZXing Core 3.4.1`) + باسورد مخصّص (4–12 حرف/رقم) مع خيار تثبيته دائمًا + فحص اتصال `Ping`.
- **سرعة عالية + سلامة البيانات:** نقل TCP مباشر مع ذاكرة مؤقتة `256 KB` وتأكيد `SHA-256`.
- **مشاركة عبر المتصفح (`Web Share`):** تحميل ورفع ملفات مع أي iPhone أو PC أو Android بدون تثبيت تطبيق.

## إعادة البناء محليًا
1. ضع ملف `quickbeam-release.jks` وملف `signing.properties` الخاصين بك داخل مجلد المشروع (غير مرفوعين على GitHub لأمان المفتاح).
2. شغّل `./build.sh` (يحتاج OpenJDK 11+ وAndroid SDK `android-35` و`build-tools/35.0.0`).
