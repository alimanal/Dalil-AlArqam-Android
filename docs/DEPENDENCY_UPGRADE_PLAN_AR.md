# خطة ترقية واعتماديات دليل الأرقام

تاريخ إعداد الخطة: 13 ديسمبر 2026

## 1. نقطة الانطلاق المثبتة
- المستودع: `alimanal/Dalil-AlArqam-Android`
- الفرع المرجعي: `fix/backup-export-and-sms-collections`
- الالتزام المرجعي: `8757c90dca078c9d583baf739c8a58dd63508b98`
- وحدة التطبيق: `:app`
- `minSdk=24`, `compileSdk=36 (minor 1)`, `targetSdk=36`.
- Java source/target 11، وCI على JDK 17.
- التطبيق يستخدم Jetpack Compose وMaterial 3 بالفعل؛ حزمة `androidx.compose.material.icons` مستخدمة للأيقونات ولا تعني أن الشاشات تستخدم Material 2.
- اتجاه التصميم المعتمد: RTL، IBM Plex Sans Arabic، `dynamicColor=false`، primary `#0E6B5E`، gold `#C9A227`، background `#F7F9F8`.

## 2. خط الأساس قبل الترقية

| المجموعة | الإصدار الحالي |
|---|---:|
| Android Gradle Plugin | 9.1.1 |
| Gradle Wrapper | 9.3.1 |
| Kotlin / Compose Compiler Plugin | 2.4.21 |
| KSP | 2.3.14 |
| Compose BOM | 2024.09.00 |
| Lifecycle | 2.8.7 |
| Activity Compose | 1.10.1 |
| Navigation Compose | 2.8.9 |
| Room | 2.7.0 |
| AndroidX SQLite KTX | 2.5.0 |
| SQLCipher Android | 4.6.1 |
| WorkManager | 2.10.0 |
| Core KTX | 1.18.0 |
| DataStore Preferences | 1.1.7 |

خط الأساس في CI: التشغيل #1361 ناجح على الالتزام المرجعي؛ 260 اختبار وحدة (صفر فشل، ثلاثة متخطاة)، وسبعة اختبارات Android instrumentation (صفر فشل/تجاهل)، وLint بلا أخطاء مع 49 تحذيراً. اختبارا PIN موسومان `@Ignore` بالفعل، ولا يجوز زيادة الاختبارات المتخطاة أو تعطيل اختبارات أثناء الترقية. اختبار SQLite الاصطناعي لعشرين مليون صف لا يثبت معدل الاستيراد الفعلي أو تصدير قاعدة المستخدم متعددة الجيجابايت.

## 3. مبادئ الترقية
1. لا نرفع كل الاعتماديات في دفعة واحدة.
2. لا نخلط تغيير API المكتبة مع إعادة تصميم الشاشات في الالتزام نفسه.
3. لا نغيّر مخطط قاعدة البيانات أو التشفير أو آلية النسخ الاحتياطي في دفعة أدوات البناء.
4. جميع الإصدارات ثابتة ومحددة؛ لا نستخدم إصدارات ديناميكية أو alpha/preview/RC في الإنتاج.
5. كل دفعة لها فرع/التزام مستقل ونتائج CI موثقة، ويمكن التراجع عنها دون تغيير البيانات.
6. لا نغيّر `minSdk` أو `targetSdk` أو أذونات التطبيق أو سلوكه دون مراجعة منفصلة.
7. لا نزيل `testTag` أو `semantics`، ولا نضعف اختبارات الواجهات أو قواعد الاستيراد والبحث.
8. يظل التطبيق Offline؛ لا نعيد تفعيل Firebase أو HTTP أو أي صلاحية إنترنت محذوفة.

## 4. الدفعة A — سلسلة البناء وCompose BOM
تحتوي هذه الدفعة فقط على:
- AGP 9.4.1
- Kotlin 2.5.0
- KSP 2.3.15
- Gradle 9.9.4
- Compose BOM 2026.06.01 (Compose 1.11.4 / Material 3 1.4.0؛ المجموعة الأحدث المتوافقة مع compileSdk 36)
- تحديث Gradle wrapper scripts وJAR إلى النسخة الرسمية 9.9.4.
- تثبيت SHA-256 لتوزيعة Gradle الثنائية: `b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b`.

**قيد التوافق:** Kotlin 2.5.0 يذكر التوافق المختبَر بالكامل مع Gradle حتى 9.8.1، لكنه يسمح باستخدام أحدث إصدار مع احتمال ظهور تحذيرات أو عدم عمل بعض الميزات الجديدة. اخترنا Gradle 9.9.4 لأنه يتضمن إصلاحات أمنية حديثة؛ لذلك لا نعتمد التركيبة لمجرد أرقامها، بل بعد نجاح CI الكامل. إذا فشل التوافق، نفصل تحديث Kotlin/AGP عن تحديث Gradle ونعيد فقط المكوّن المسبب.

لا نحدّث إصدارات Compose الفردية يدوياً؛ BOM هو مصدر تنسيق إصدارات UI/Foundation/Runtime/Material 3، لتجنّب خلط نسخ غير متوافقة.

**بوابة Android API:** BOM 2026.12.00 / Compose 1.13 / Material 3 1.5.0 يتطلب compileSdk 37. Android 17 SDK ما زال Preview ولا توفره قناة SDK المستقرة التي يعتمد عليها CI؛ لذلك لا نربط التطبيق الإنتاجي حالياً بمنصة Preview. نثبت BOM 2026.06.01 (Compose 1.11.4 / Material 3 1.4.0) مع compileSdk 36.1 وtargetSdk 36. عند استقرار Android 17 وتوفر المنصة في قناة CI المستقرة، نحدث compileSdk إلى 37 في دفعة مستقلة، ثم ندرس targetSdk 37 بعد اختبارات تغيير السلوك.

## 5. الدفعة B — AndroidX والواجهة
بعد نجاح A:
- Lifecycle Runtime/Compose/ViewModel إلى 2.10.0، وهو خط التوافق المختار مع compileSdk 36.1.
- Activity Compose إلى 1.13.0.
- Navigation Compose إلى 2.9.8 (البقاء على 2.x؛ لا قفز إلى Navigation 3).
- Core KTX إلى 1.18.0، وDataStore Preferences إلى 1.2.1.
- **سبب التثبيت على هذه الإصدارات:** فشل التجربة الأولى للدفعة B في CI #1367 عند `:app:checkDebugAarMetadata`: أظهرت خمسة AARs متطلبات compileSdk 37 (Navigation Compose 2.10.2، Core/Core KTX 1.19.1، Lifecycle ViewModel Compose وRuntime Compose 2.11.1)، بينما المشروع يبني على API 36.1. لا نتجاوز فحص AAR ولا نرفع المنصة إلى Preview. نثبت مؤقتاً آخر خطوط الإصدارات التي لا تفرض API 37، ثم نعيد CI كاملاً.
- Activity Compose 1.13.0 وDataStore 1.2.1 لم يظهرا ضمن أخطاء AAR metadata في هذا الفشل، لذلك نحتفظ بترقيتهما.
- نراجع APIs المتغيرة مع اختبارات دورة الحياة والتنقل والعودة من الخلفية.
- مراجعة تغييرات APIs ونتائج البناء قبل اعتماد كل مجموعة.
هذه الدفعة لا تغيّر ألوان أو تخطيط الشاشات؛ هدفها تحديث APIs والبنية الداعمة فقط.

## 6. الدفعة C — Room وSQLite وKSP
دفعة منفصلة بسبب حساسية قاعدة البيانات:
- تحديث Room Runtime وKTX وCompiler معاً إلى 2.8.5 (عدم الانتقال إلى Room 3 بسبب `SupportSQLiteDatabase` المستعمل حالياً).
- تحديث AndroidX SQLite KTX إلى 2.7.1؛ وهي أحدث نسخة مستقرة منشورة في صفحة AndroidX وقت إعداد هذه الدفعة، مع إبقاء SQLCipher 4.6.1 دون تغيير.
- سبب اختيار Room 2.8.5: أحدث إصدار مستقر، وإصلاحات النسخة ضمن Room 2.x؛ وRoom 2.8.x يدعم minSdk 23، بينما التطبيق minSdk 24. لا نستخدم Room 3.0.x لأنه مسار رئيسي منفصل ويستلزم تقييماً/ترحيلاً مستقلاً.
- لا نغيّر KSP أو Room schema version (يبقى 22) أو migrations (1→22) أو FTS أو الفهارس أو SQLCipher factory.
- مراجعة KSP incremental processing ومخرجات Room schemas.
- اختبار فتح قواعد البيانات المشفرة، Room/SupportSQLite، قواعد البيانات الخارجية، الاستعلامات، الاستيراد والاستئناف. يجب اعتبار اختبار فتح قاعدة قديمة وترقيتها عبر migrations بند تحقق مستقل؛ اختبار إعادة فتح قاعدة حالية لا يغطي ترقية قاعدة قديمة.
- لا نغيّر أي schema أو query أو index إلا عند وجود علة مثبتة واختبارات تغطيها.
- بوابة CI لهذه الدفعة: فحص `checkDebugAarMetadata`، حل الاعتماديات الفعلي، `lintDebug`، جميع اختبارات الوحدة، SQLCipher instrumentation، وقياس SQLite الاصطناعي 20M. لا تُقبل الدفعة عند أي فشل أو تغيّر غير مفسر في schema.

## 7. الدفعة D — SQLCipher والنسخ الاحتياطي
تُقسّم هذه المرحلة إلى D1 وD2 حتى لا تختلط تغييرات التشفير مع دورة حياة WorkManager:
### D1 — SQLCipher
- تحديث `net.zetetic:sqlcipher-android` من 4.6.1 إلى 4.21.0، وهو أحدث إصدار مستقر من خط 4.x في 13 ديسمبر 2026.
- مستودع SQLCipher الرسمي يعلن دعم Android API 23+، ويضبط إصدار 4.21.0 على compileSdk 36 وtargetSdk 36، ويوثق دعم Room 2 عبر `SupportOpenHelperFactory`؛ وهذا يتوافق مع minSdk 24 وcompileSdk 36.1 واستخدام التطبيق الحالي. الإصدار نفسه يعتمد في دليل الدمج على AndroidX SQLite 2.7.0؛ يبقى التطبيق على 2.7.1 الذي اجتاز اختبارات Phase C، لكن يجب مراقبة أي تعارضات فعلية في CI.
- إصدار SQLCipher 4.21.0 يتضمن إصلاحات صيانة مهمة منها منع حالة فساد نادرة عند التراجع عن تعديل مخطط، وتحسين التعامل مع `cipher_migrate` وقفل الهجرة عندما تكون قاعدة البيانات للقراءة فقط.
- لا نعتمد SQLCipher 5.0.0-rc: هو pre-release مع تغييرات كبرى في التشفير الافتراضي (AEAD/AES-256-GCM) وحجم الصفحة، وموسوم بتغييرات غير متوافقة افتراضياً مع SQLCipher 4.
- لا نغير passphrase derivation، إعدادات cipher، تنسيق الملفات، SQLCipher factory، أو أي مسار backup/restore في D1.
- بوابة CI: lint/build/unit tests وSQLCipher instrumentation واختبار قواعد SQLite 20M. يجب مراجعة سجلات SQLCipher عند فتح وإغلاق قواعد البيانات، وعدم الاكتفاء برسالة نجاح Gradle. أُضيف اختبار `RoomSqlCipherMigrationTests` الذي ينشئ قاعدة Room مشفرة كاملة، يرجع شكل `sms_archives` إلى schema 21، ثم يثبت نجاح `MIGRATION_21_22` وحفظ هوية الأرشيف وإعادة إنشاء الفهرس. ويتطلب workflow الآن تشغيله مع مجموعات SQLCipher والبحث والنسخ، بحد أدنى 8 اختبارات غير متخطاة.
- اختبارات المحاكي الحالية تغطي إنشاء Room مشفرة وإعادة فتحها، وفحص قواعد خارجية مشفرة، واستعلام البحث، وسلامة streaming backup. اختبار توافق ملف بيانات قديم منشأ على SQLCipher 4.6.1 مع 4.21.0 أصبح خارج بوابة القبول بقرار صريح من مالك المشروع؛ فقد قبل احتمال عدم فتح القاعدة الداخلية القديمة وإعادة استيراد الأرقام بعد الترقية. لا نضيف fixture قديم ولا نؤخر D2 بسببه. يجب التنبيه إلى أن البيانات الأخرى الموجودة في ملف القاعدة المشفرة نفسه، بما فيها أرشيفات SMS إن كانت ضمنه، قد تتأثر أيضاً.
### D2 — WorkManager (التزام مستقل)
- تحديث WorkManager إلى 2.12.0 المستقر (23 سبتمبر 2026). يتطلب minSdk 24، وهو مطابق لحد التطبيق الحالي. نقل اعتماد Kotlin من `work-runtime-ktx` إلى `work-runtime` لأن امتدادات KTX مدمجة في artifact الأساسي منذ WorkManager 2.9.0؛ لا يتطلب ذلك تعديلات على استدعاءات CoroutineWorker الحالية.
- لا نستخدم APIs التحليل التجريبية في 2.12.0 ضمن هذه الدفعة.
- مراجعة واختبار توقف Worker، `onStopped`, إعادة المحاولة، الاستئناف، قيود التخزين والمساحة، واستمرار النسخ الاحتياطي بعد إعادة تشغيل التطبيق.
- اختبار جدولة/إلغاء أعمال الاستيراد والنسخ دون فقد نقطة الاستئناف أو إفساد سجل التشخيص.
- نجاح محاكي CI لا يغني عن اختبار قاعدة مستخدم فعلية متعددة الجيجابايت على Galaxy S24 Ultra.

## 8. الدفعة E — بقية المكتبات (مقسمة إلى التزامات مستقلة)
- **E1 — libphonenumber 9.0.45:** اجتازت CI #1389 (المحاولة الثانية بعد فشل حل عابر لإضافة Kotlin Compose في المحاولة الأولى) على الالتزام `dd48e44073df8fa530c53ad837fa4474eaa0ddb5`. اختبارات الوحدة 261 (0 فشل، 3 متخطاة مسبقاً)، ومنها 7 اختبارات PhoneNormalizerInternationalTests واختبار Yemen mobile allocation الجديد، و8 اختبارات YemenOperatorDetectorTests؛ Android instrumentation 9 (0 فشل/تجاهل). SQLite 20M=59ms، 933,740,544 بايت، فهرس `idx_contacts_phone_native`. Lint: 0 أخطاء و51 تحذيراً. APK=32,749,110 بايت، SHA-256 `2db7c25555fbdb04195b12de2456e67ae1283d3d42cbb3b757cfe2f00b7dcfde`. لا تغيير في قواعد المشغل اليمنية أو منطق التطبيع سوى اختبارات الحماية؛ تحديث المكتبة وحده.
- **E2 — kotlinx.serialization 1.13.0:** runtime فقط؛ يبقى compiler plugin على Kotlin 2.5.0. اجتازت CI #1390 على الالتزام `2c90dd27a03897fcbc3b9d5141014f0b35293690`: 267 اختبار وحدة (0 فشل، 3 متخطاة)، وجميع fixtures التوافق الستة ناجحة، بما فيها V1 manifest/payload وSMS archive القديم، وSMS collectionName الحالي، وcompact directory وexternal SQLite chunk. مجموعة DaleelIntegrationRobolectricTests: 22 اختباراً، 0 فشل/تخطي، بما فيها encrypted backup roundtrip وstreaming backup cancellation؛ Android instrumentation=9 (0 فشل/تجاهل). SQLite 20M=46ms، 933,740,544 بايت، `idx_contacts_phone_native`. Lint: 0 أخطاء و50 تحذيراً. APK=32,781,878 بايت، SHA-256 `1baadb689bff15d2173c3779886477acd90dd0c1c5b649bb2b430c8b95710827`. لا تغيير في BackupEngine أو التنسيق أو التشفير أو DTO production.
- **E3 — Robolectric 4.18.1:** تحديث منفصل عن AndroidX Test. الإصدار يدعم Android API 24–37، ومتوافق مع minSdk 24؛ Android 15 (API 35) يعمل على JDK 17. يجب تجهيز SDK jar المطابق لإصدار Robolectric `15-robolectric-14663667-2-i7`؛ لا يجوز إعادة استخدام `13954326-i7` الخاص بـ4.16.1. يحافظ CI على التحميل المسبق ومسار الاعتماد المحلي لتكون الاختبارات قابلة للتكرار دون تنزيل أثناء التنفيذ. تُشغّل مجموعة Robolectric كاملة (بما فيها backup, import, search, Arabic normalization, UI) ثم instrumentation و20M scale.
- **E4 — AndroidX Test Core 1.7.0 وRunner 1.7.0:** ترقية `core` من 1.6.1 و`runner` من 1.6.2 إلى 1.7.0 معاً في version catalog فقط، مع إبقاء نطاقات الاعتماد (`testImplementation` و`androidTestImplementation`) كما هي. وفق صفحة AndroidX الرسمية المحدّثة 9 نوفمبر 2026، 1.7.0 هو المستقر لكليهما و1.8.0-alpha04 ما زال Alpha؛ لا نستخدم Alpha في دفعة التوافق هذه. يُعاد تشغيل اختبارات الوحدة وAndroidJUnitRunner الكامل (كل مجموعات SQLCipher/Room/Backup)، مع compileDebugAndroidTestKotlin وLint وAPK و20M benchmark. لا تعديل على الاختبارات أو مصادر التطبيق.
- **E5 — kotlinx.coroutines 1.11.0:** تمت ترقية وحدات `core` و`android` و`test` من 1.10.2 إلى 1.11.0 مع إبقاء Kotlin 2.5.0 وWorkManager 2.12.0. اجتازت الترقية CI #1402، بما في ذلك إثبات الإصدارات المحلولة: `debugRuntimeClasspath` أظهر core/android 1.11.0 وKotlin stdlib 2.5.0، وتقرير `:app:dependencies` أكد `kotlinx-coroutines-test` 1.11.0 (مع وسم Gradle `(*)` للتكرار). نقاط التحقق شملت بناء compiler Kotlin 2.5.0، اختبارات cancellation/backup/import الحالية، وAndroid instrumentation؛ اجتازت جميعها. فحص مصادر التطبيق قبل التحديث كشف استخدام `CoroutineWorker` في عمال الاستيراد والفهرسة وأرشفة SMS والنسخ الاحتياطي، و`StateFlow`/`stateIn` في ViewModels. لم يُعثر على استدعاءات لـAPIs من `kotlinx.coroutines.test` في ملفات الاختبار الـ38، ولم نضف APIs جديدة أو نعدّل أي Worker أو منطق تدفق أو مصدر Kotlin.
- **E3 — Robolectric 4.18.1:** اجتازت CI #1392 على الالتزام `39954f04cf8e59559730afe9adc7570625317642` بعد إصلاح عدم تطابق Android 15 runtime (المحاولة #1391 تعثرت لأن CI كان يحمّل `13954326-i7` بينما 4.18.1 طلب `14663667-2-i7`). نجح إعداد/تحميل الملف المطابق، ثم اجتازت مجموعة الوحدة 267 اختباراً (0 فشل، 0 أخطاء، 3 متخطاة: اختبارا تصدير UI معلّمان بالتخطي سابقاً، واختبار scale لأنه يُشغّل مستقلاً). جميع اختبارات Robolectric الفعلية في المجموعة الأساسية نفّذت دون أخطاء. Android instrumentation=9 (0 فشل، 0 ignored) عبر SqlCipherImportBenchmarkTest وSqliteSourceSearchEngineCipherTests وBackupStreamingSafetyTests وRoomSqlCipherMigrationTests. اختبار SQLite المنفصل لـ20,000,000 صف نجح: المصدر 933,740,544 بايت، `idx_contacts_phone_native`، lookup=56ms. Lint=0 أخطاء/49 تحذيراً. APK=32,781,878 بايت، SHA-256 `1baadb689bff15d2173c3779886477acd90dd0c1c5b649bb2b430c8b95710827` (نفس بصمة #1390 لأن التغيير متعلق بالاختبارات فقط). لا تغيير في منطق التطبيق أو تخزين البيانات.
- JXL يبقى كما هو حتى يثبت بديل يدعم XLS الحالي دون فقد بيانات. لا نحدّث مكتبة موجودة في version catalog لكنها غير مستخدمة في التطبيق لمجرد أن Lint يقترح إصداراً أحدث. المكتبات المعلقة/غير المستخدمة تبقى معلقة ما لم توجد حاجة وظيفية موثقة.

## 9. الدفعة F — إعادة صقل التصميم
بعد استقرار الاعتماديات:
- توحيد الثيم مع لوحة `#0E6B5E / #C9A227 / #F7F9F8` ووضع داكن متناغم.
- توحيد أشكال البطاقات (16dp)، التباعد (12/16dp)، الحدود والارتفاعات، عناوين الأقسام وأحجام عناصر اللمس.
- الحفاظ على IBM Plex Sans Arabic والأرقام/المعرفات التقنية بخط monospace.
- مراجعة كل شاشة على حدة: Dashboard، البحث بالاسم، البحث بالرقم، SMS archive، SMS association، import، إدارة قواعد البيانات، backup/security.
- إزالة قص النصوص والتمدد، وإتاحة تمرير الشاشة عند ظهور لوحة المفاتيح.
- اختبار RTL، تكبير الخط، الشاشات الصغيرة والكبيرة، الوضع الداكن، IME، edge-to-edge، TalkBack والتباين.
- عدم استخدام dynamic color؛ هوية الألوان تبقى ثابتة.

## 10. الدفعة G — تحديث GitHub Actions
بعد ثبات بناء التطبيق، حدّث Actions في جميع workflows دفعة منفصلة إلى إصدارات Node 24 المستقرة المدعومة، مع اختبار تنزيل/رفع artifacts وGradle cache وAndroid SDK setup. لا نخلط تحديث CI runners مع تغييرات مكتبات Android.

## 11. بوابات القبول
لا تنتقل أي دفعة إلى التالية قبل:
- نجاح `lintDebug` و`assembleDebug` و`testDebugUnitTest` و`compileDebugAndroidTestKotlin`.
- عدم وجود اختبارات جديدة متخطاة أو معطلة.
- نجاح اختبارات SQLCipher instrumentation واختبارات النسخ والاستعادة.
- تشغيل benchmark SQLite الكبير وتسجيل أرقامه ومقارنته بخط الأساس.
- فحص Dependency Insight و`runtimeClasspath` لرصد الإصدارات المحلولة والتعارضات والاستبعادات.
- توثيق اختلاف حجم APK، وقت البناء، تحذيرات Lint ومخرجات Room schema.
- اختبار جهاز فعلي بعد التحديثات التي تمس لوحة المفاتيح أو قواعد البيانات أو التشفير أو النسخ الاحتياطي.

## 12. خارج النطاق حالياً
- تغيير منطق البحث أو مصادر البيانات.
- تغيير تنسيق قواعد البيانات أو بنية SQLCipher.
- ترحيل Navigation إلى إصدار رئيسي جديد.
- تغيير الأذونات أو targetSdk.
- إزالة اختبارات متخطاة أو تعديلها لتجاوز الفشل.
- الدمج إلى main.

## سجل التنفيذ حتى 14 ديسمبر 2026
- الدفعة A (سلسلة البناء وCompose BOM): اجتازت CI #1366 على الالتزام `73b0e30ffe2c86887f397f1d260f1b096e71bd41`.
- الدفعة B (AndroidX والواجهة): اجتازت CI #1368 على الالتزام `115d82009bfb895caacbe494eb200816ab77c9e8`. فشلت المحاولة الأولى #1367 بسبب AARs تطلب compileSdk 37؛ ثُبتت الإصدارات المتوافقة مع API 36.1 وأعيد الاختبار بنجاح.
- نتائج #1368: 260 اختبار وحدة (0 فشل، 3 skipped في تشغيل الوحدة الاعتيادي)، و3 اختبارات SQLCipher instrumentation (0 فشل/تجاهل)، واختبار SQLite اصطناعي مستقل 20,000,000 صف، حجم ملف 933,740,544 بايت، lookup=46ms باستخدام `idx_contacts_phone_native`. Lint: صفر أخطاء و58 تحذيراً. APK: 46,636,319 بايت، SHA-256 `55dd48b11d7e1de929aa1de1e3194b87395892367a9b3da5a1147512d0ac7549`.
- الدفعة C: Room 2.8.5 وSQLite KTX 2.7.1 اجتازتا البناء وCI #1371. نتائج الوحدة: 260 اختبارًا (0 فشل، 3 skipped)، و20M benchmark مستقل=48ms، وLint بلا أخطاء مع 54 تحذيرًا. لكن سجل AndroidJUnitRunner في #1371 أثبت تنفيذ 3 اختبارات من `SqlCipherImportBenchmarkTest` فقط؛ لم يثبت تشغيل `SqliteSourceSearchEngineCipherTests` أو `BackupStreamingSafetyTests` بسبب تحديد أصناف Gradle المتعدد. لذلك لا نعد تغطية instrumentation مكتملة بعد. يجري تصحيح workflow لتشغيل `connectedDebugAndroidTest` كاملًا والتحقق الآلي من ظهور الأصناف الثلاثة وملخص الاختبارات، قبل اعتماد دفعة SQLCipher. APK #1371=46,652,703 بايت، SHA-256 `e054449cb95e1cf8cae14633f355b693a66ebad6925e817ea29e23bd7119f644`. لا تغييرات Kotlin أو schema.
- إصلاح إخفاء كلمة مرور مفتاح التوقيع المؤقت: commit `59d738f62aac1d88c957f594a7e93a1c32d29ebc`؛ اجتاز CI #1369، وأصبحت القيم الحساسة محجوبة في السجل.
- الدفعة D1: ترقية SQLCipher إلى 4.21.0 اجتازت CI #1380 على الالتزام `7b7e90e46d589876473721512a881cdd539b90d3`. نتائج الاختبارات: 260 اختبار وحدة (0 فشل، 3 skipped)، و9 اختبارات Android instrumentation من أربع مجموعات مطلوبة (0 فشل، 0 ignored)، بما فيها اختبار ترحيل Room المشفر 21→22 واختبارات سلامة النسخ والبحث عن المصدر الخارجي. اختبار SQLite مستقل لـ20,000,000 صف: حجم المصدر 933,740,544 بايت، lookup=72ms باستخدام `idx_contacts_phone_native`. Lint: صفر أخطاء و53 تحذيراً. APK #1380=32,732,943 بايت، SHA-256 `be52a53f38ed4012ea145c83e01cb29fcbc156e8972cf08e8e15fe571728e933`. وبقرار مالك المشروع الصريح، أُغلقت D1 دون اختبار فتح ملف SQLCipher 4.6.1 قديم؛ قبول فقدان إمكانية فتح القاعدة الداخلية القديمة وإعادة استيراد الأرقام بدلاً من اختبار التوافق. يبدأ D2 على هذا الأساس، مع الإبقاء على اختبارات القاعدة الجديدة والترحيلات الحالية.
- الدفعة D2: تحديث WorkManager من 2.10.0 إلى 2.12.0 وتحويل الاعتماد من `work-runtime-ktx` إلى `work-runtime`؛ اجتاز CI #1388 على الالتزام `364b8c138bbae0a33551acd7b1a6d6246023341e`. نتائج الاختبارات: 260 اختبار وحدة (0 فشل، 3 متخطاة: اختبار scale يُنفذ منفصلاً وقد نجح، واختباران UI معلّمان بالتخطي مسبقاً)، و9 اختبارات Android instrumentation (0 فشل، 0 تجاهل) عبر مجموعات BackupStreamingSafetyTests وRoomSqlCipherMigrationTests وSqlCipherImportBenchmarkTest وSqliteSourceSearchEngineCipherTests. SQLite 20M: 933,740,544 بايت وlookup=57ms على `idx_contacts_phone_native`. Lint: 0 أخطاء و52 تحذيراً. APK=32,764,994 بايت، SHA-256 `3c73fa333d40fe42b1bdcc1c4308fbbc6ef9cae110dd507f3f04700efe2a39b9`. التغيير لم يعدّل أي Worker أو تدفق نسخ/استيراد. CI يثبت البناء واجتياز الاختبارات الحالية؛ لكنه لا يحاكي بالكامل توقّف Worker وإعادة جدولته بعد قتل العملية على جهاز فعلي، لذلك تبقى هذه تجربة جهاز قبل اعتماد إنتاجي لنسخة بيانات ضخمة.
- الدفعة E2: تحديث runtime لـkotlinx.serialization إلى 1.13.0 مع إبقاء Kotlin serialization plugin على 2.5.0؛ اجتازت CI #1390 على الالتزام `2c90dd27a03897fcbc3b9d5141014f0b35293690`. اختبارات الوحدة=267 (0 فشل، 3 متخطاة)، وfixtures التوافق الستة=6/6 ناجحة. مجموعة DaleelIntegrationRobolectricTests=22 اختباراً (0 فشل/تخطي)، وتأكيد encrypted backup roundtrip وstreaming cancellation؛ Android instrumentation=9 (0 فشل/تجاهل). SQLite 20M lookup=46ms، 933,740,544 بايت. Lint=0 أخطاء/50 تحذيراً. APK=32,781,878 بايت، SHA-256 `1baadb689bff15d2173c3779886477acd90dd0c1c5b649bb2b430c8b95710827`. لا تغييرات production على BackupEngine أو صيغة النسخ أو التشفير.
- الدفعة E1: تحديث libphonenumber إلى 9.0.45 على الالتزام `dd48e44073df8fa530c53ad837fa4474eaa0ddb5`؛ CI #1389 نجح بالمحاولة الثانية. اختبارات الوحدة=261 (0 فشل، 3 متخطاة)، Android instrumentation=9 (0 فشل/تجاهل)، وتطبيع جميع بادئات المحمول اليمنية بالصيغ المحلية و+967 و00 اجتاز. SQLite 20M lookup=59ms، 933,740,544 بايت، Lint=0 أخطاء/51 تحذيراً. APK=32,749,110 بايت، SHA-256 `2db7c25555fbdb04195b12de2456e67ae1283d3d42cbb3b757cfe2f00b7dcfde`.
- تعثرت المحاولة الأولى للدفعة E3 في CI #1391 (الالتزام `8268dc3e80fe1a2f5fe166d42f454b6d27944970`) بسبب اختلاف ملف Android 15 المحمّل مسبقاً عن إحداثيات Robolectric 4.18.1: كان CI يوفّر `15-robolectric-13954326-i7`، بينما طلب الإصدار الجديد `15-robolectric-14663667-2-i7`. فشل تحميل sandbox قبل تنفيذ جسم اختبارات Robolectric؛ لا يوجد دليل على عطل في منطق التطبيق. صُحّح مسار ملف JAR ومفتاح cache في commit إصلاحي منفصل، وستُعاد جميع بوابات الاختبار دون تعطيل أي اختبار.
- الدفعة E4 — AndroidX Test Core وRunner 1.7.0: اجتازت CI #1394 على الالتزام `670cccfe0f66a07ad1e102459b1355b4c593ba55`. تمت ترقية Core من 1.6.1 وRunner من 1.6.2 إلى 1.7.0 في Version Catalog فقط. اختبارات الوحدة=267 (0 فشل، 0 أخطاء، 3 skipped)، وفحص JUnit المباشر حددها: `ownerExportRejectsWrongPinBeforeLaunchingDocumentPicker` و`ownerExportRequiresPinAndRecoveryKeyBeforeVerification` (تخطيان سابقان في Phase D)، و`twentyMillionSyntheticRowsAreQueriedThroughTheOriginalNativeIndex` (تشغّل في مهمة scale مستقلة ونجحت). Android instrumentation=9 (0 فشل، 0 ignored) عبر المجموعات الأربع المطلوبة. SQLite 20M lookup=64ms، source=933,740,544 بايت، `idx_contacts_phone_native`. Lint=0 أخطاء/47 تحذيراً. APK=32,781,878 بايت، SHA-256 `1baadb689bff15d2173c3779886477acd90dd0c1c5b649bb2b430c8b95710827`؛ فحصت ملف APK المستخرج من artifact وتطابقت البصمة. لا تغييرات في مصادر التطبيق أو الاختبارات.
- الدفعة E5 — kotlinx.coroutines 1.11.0: اجتازت CI #1402 على الالتزام `077193039d869ab02c5d5972fb64a922f672396f`. تحديث Core/Android/Test إلى 1.11.0؛ تحققت بوابة CI من core/android 1.11.0 وKotlin stdlib 2.5.0، وأكد تقرير الاعتماد الكامل اختيار `kotlinx-coroutines-test:1.11.0` مع وسم Gradle `(*)` للتكرار. اختبارات الوحدة=267 (0 فشل، 0 أخطاء، 3 متخطاة فقط: `ownerExportRejectsWrongPinBeforeLaunchingDocumentPicker` و`ownerExportRequiresPinAndRecoveryKeyBeforeVerification`، وهما متخطيتان مسبقاً، واختبار scale الافتراضي الذي شُغّل منفصلاً ونجح). Android instrumentation=9 (0 فشل، 0 ignored) عبر SqlCipherImportBenchmarkTest وSqliteSourceSearchEngineCipherTests وBackupStreamingSafetyTests وRoomSqlCipherMigrationTests. SQLite 20M lookup=46ms، source=933,740,544 بايت، الفهرس الأصلي `idx_contacts_phone_native`. Lint=0 أخطاء/44 تحذيراً. APK=32,814,642 بايت، SHA-256 `c851147eefeca5285a58bcac8ea2dc6c73cc26a3a346b44ab04f8ef547965a89`. فُحصت JUnit XML (38 تقريراً) وAPK المستخرج مباشرة. لا تغييرات في أي مصدر Kotlin أو Worker أو مخطط/بيانات قاعدة البيانات أو صيغة النسخ الاحتياطي؛ التغييرات في Version Catalog وCI والتوثيق فقط.
- لا دمج إلى `main` قبل نجاح CI للدفعات الجديدة ومراجعة مخرجاتها. لا يشترط اختبار فتح ملف SQLCipher 4.6.1 القديم بعد قبول المخاطرة صراحةً؛ يظل اختبار الجهاز الفعلي مناسباً قبل اعتماد إصدار إنتاجي يمس التشفير أو التخزين.
