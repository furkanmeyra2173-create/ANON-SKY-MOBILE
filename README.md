# ANON SKY Mobile — Full AI Computer Use

Android üzerinde çalışan otonom AI ajanı: ekranı okur, dokunur, uygulama açar/kapatır, dosya yönetir, kod üretir, tarayıcıda test eder, GitHub'a gönderir.

Sürüm: **1.3.0** (versionCode 24) — V3.0 şartnamesi uyumu: monokrom tasarım, yazılı-only yanıt, kalıcı mikrofon oturumu, sohbet arayüzü, açık durum makineleri.

## Mimari

- `core/` — modeller, açık durum makineleri (`TaskPhase`, `MicrophoneState`), güvenlik politikası (onay kuralları, hassas alan engelleri), görev geçmişi, cihaz içi sohbet deposu (`ConversationStore`)
- `ai/` — Gemini / OpenAI / Grok istemcisi, Android Keystore ile şifreli anahtar deposu, GitHub REST istemcisi
- `files/` — birleşik depolama motoru (ortak depolama + kalıcı SAF klasörleri), sürüm yedekleme/geri alma, yerel önizleme sunucusu
- `device/` — TaskEngine (otonom döngü), ScreenReader, UiActions, OrbitOverlay, AccessibilityService, RootEngine, ScreenCaptureService, ScreenshotOcr (ML Kit), ScreenFrameProvider
- `ui/` — ORBIT CORE ana ekranı ve 5 panel: Ayarlar, AI Ayarları, Bağlantılar, Görev Geçmişi, Sistem İzinleri
- `voice/` — çoklu dil konuşma tanıma ve görevden bağımsız kalıcı mikrofon oturumu (`MicrophoneSession`). Sesli yanıt (TTS) yoktur.

## Ana ekran

- Üstte logo ve gerçek servis durumu.
- Tasarım sistemi yalnızca siyah, beyaz ve gridir: zemin `#050505`, paneller `#111111`, kartlar `#191919`, ikincil yüzeyler `#222222`, kenarlıklar `#333333`, birincil metin `#FFFFFF`, ikincil metin `#A0A0A0`, pasif öğeler `#666666`.
- Ortada tek yuvarlak **ORBIT CORE** düğmesi: yüzen ORBIT balonunu açar/kapatır (AKTİF beyaz halka / PASİF gri). Durum servisten ve gerçek katman penceresinden okunur.
- **Sohbet arayüzü:** kullanıcı mesajları sağda, ANON SKY yanıtları solda; çalışan görevin gerçek canlı durumu akan bir yanıt balonunda görünür (`Ekranı inceliyorum…`, `Uyguluyorum: …`), görev bitince nihai yazılı yanıt balona dönüşür. Sohbet cihazda saklanır (en fazla 200 mesaj); Ayarlar → "Sohbeti Temizle" ile silinir.
- Numarlı adım planı, kalıcı görev paneli veya ilerleme listesi gösterilmez; adım ayrıntıları yalnızca Görev Geçmişi ekranındadır.
- Mikrofon düğmesi kalıcı mikrofon oturumunu açar/kapatır ve gerçek durumu gösterir (Kapalı, Başlatılıyor, Dinliyor, Kesildi, Hata).
- Altta 5 menü: Ayarlar, AI Ayarları, Bağlantılar, Görev Geçmişi, Sistem İzinleri.
- Kodlama sekmesi yoktur; kodlama ajanın otonom yeteneğinin parçasıdır.

## Yazılı yanıt, mikrofon oturumu ve durumlar

- **Yalnızca yazılı yanıt:** Uygulama TTS kullanmaz, yanıtları sesli okumaz. Durum ve hatalar sohbete yazı olarak düşer.
- **Kalıcı mikrofon oturumu:** `MicrophoneSession` görev motorundan ayrıdır. Kullanıcı mikrofonu açınca oturum sürekli dinler: her komuttan veya sessizlik zaman aşımından sonra kendiliğinden yeniden dinlemeye başlar. Görevin tamamlanması, hata vermesi, duraklatılması veya Durdur'a basılması mikrofonu kapatmaz. Oturum yalnızca kullanıcı kapatınca, izin kaldırılınca (Hata) ya da art arda 4 gerçek hatada (Kesildi; Çalıştır ile yeniden denenir) durur.
- Görev çalışırken yeni bir komut gelirse yok sayılmaz: mevcut görev yeni komutla yönlendirilir ve sohbette "Tamam, yönü değiştiriyorum." denir. Onay beklenirken "onayla"/"reddet", çalışırken "dur"/"duraklat"/"devam et" sözcükleri yönetim komutlarıdır.
- **Açık durumlar:** Görev: `IDLE, UNDERSTANDING, PLANNING, EXECUTING, VERIFYING, PAUSED, COMPLETED, FAILED, CANCELLED`. Mikrofon: `OFF, REQUESTING_PERMISSION, STARTING, LISTENING, INTERRUPTED, ERROR`. İki makine birbirini tetiklemez.

## ORBIT yüzen düğme

- Erişilebilirlik servisinin kendi `WindowManager`'ı ile `TYPE_ACCESSIBILITY_OVERLAY` katmanı olarak eklenir; diğer uygulamaların (ör. WhatsApp) üzerinde görünür ve uygulama arka plandayken servis çalışmaya devam eder.
- Üretici bu katman türünü engellerse ve "Diğer uygulamaların üzerinde göster" izni verilmişse `TYPE_APPLICATION_OVERLAY` denenir. Eklenemezse ana ekran AKTİF göstermez; gerçek hata nedenini gösterip Sistem İzinleri ekranına yönlendirir.
- Parmakla serbestçe taşınır, bırakılınca en yakın ekran kenarına tutunur; konum ve saydamlık kaydedilir. Servis kapatılınca `onUnbind`/`onDestroy` düğmeyi kaldırır.
- Menüsünde yalnızca dört seçenek vardır: Saydamlık Ayarı, Mikrofon Aç/Kapat, Durdur, Çalıştır.

Görev sırasında üstte HUD görünür: doğal durum metni, SES/DUR; yüksek etkili adımlarda ONAYLA/REDDET. Numarlı adım gösterilmez.
- Balon simgesi düz harf değil, özgün ANON SKY işaretidir: eğik yörünge, hilal gövde, yörüngedeki gezegen ve yıldız noktası. Aktif durumda beyaz, pasif durumda gri çizilir; menüde mikrofının gerçek durumu (AÇIK / KAPALI / KESİLDİ / HATA) küçük etiketle görünür.

## Depolama erişimi

- **Ortak depolama:** Android 11+ (API 30+) için `MANAGE_EXTERNAL_STORAGE` ("Kullanılabilir tüm dosyalar") özel uygulama erişimi kullanılır. Documents, Download, Pictures, Movies, Music, DCIM ve diğer ortak klasörlerde dosya oluşturma, okuma, düzenleme, kopyalama, taşıma, yeniden adlandırma, ZIP çıkarma ve silme yapılır. Android 10 ve altında `READ/WRITE_EXTERNAL_STORAGE` (+ `requestLegacyExternalStorage`) kullanılır.
- **Kalıcı SAF klasörleri:** Kullanıcı Bağlantılar ekranından birden fazla klasör ekleyebilir; `takePersistableUriPermission` ile erişim cihaz yeniden başlasa da kalır. Her klasör bir kök takma adıyla adreslenir (ör. `Proje/src/main.kt`).
- Yollar ortak depolama köküne göredir (ör. `Documents/proje/index.html`, `Download/rapor.txt`); `/storage/emulated/0/...` biçimi otomatik normalize edilir.
- `Android/data`, `Android/obb` ve `Android/sandbox` korumalı uygulama verileridir; motor bu yolları reddeder.
- Dosya yöneticileri (Google Files, Mi Dosya Yöneticisi, Solid Explorer, CX File Explorer, Total Commander, X-plore ve diğer uyumlu uygulamalar) sabit kodlanmaz; `OPEN_APP` + erişilebilirlik ile ekrandaki etiketler üzerinden genel olarak kullanılır. ZArchiver gerekmez.
- Not: Google Play, `MANAGE_EXTERNAL_STORAGE` iznini yalnızca belirli uygulama türlerine izin verir. Doğrudan kurulan APK'da izni kullanıcı sistem ayarından verir.

## Ajan eylemleri

- UI: OPEN_APP, CLOSE_APP, TAP, LONG_PRESS, DOUBLE_TAP, DRAG, SWIPE, SCROLL, TYPE_TEXT, TYPE_ARTIFACT, CLEAR_TEXT, COPY_TEXT, PASTE_TEXT, BACK, HOME, RECENTS, OPEN_URL, OPEN_SETTINGS, RUN_COMMAND, WAIT, INSPECT_SCREEN
- Dosya: LIST_FILES, READ_FILE, WRITE_FILE, RESTORE_FILE, CREATE_FOLDER, RENAME_PATH, DELETE_PATH, COPY_PATH, MOVE_PATH, EXTRACT_ZIP, OPEN_PREVIEW
- GitHub: GITHUB_REPOS, GITHUB_READ, GITHUB_PUSH, GITHUB_BRANCH, GITHUB_PR, GITHUB_ACTIONS

## Çalışma döngüsü ve canlı mod

Her görev **GÖZLE → ANLA → PLANLA → UYGULA → DOĞRULA** döngüsüyle ilerler: erişilebilirlik ağacı (isteğe bağlı ekran karesi + OCR) okunur, AI tek bir eylem seçer, eylem gerçek servislerle uygulanır, ekran yeniden okunarak sonuç doğrulanır.

- **Arka plan modu (varsayılan):** `WRITE_FILE`, `READ_FILE`, `OPEN_PREVIEW` ile dosyalar doğrudan depolamaya yazılır ve tarayıcıda test edilir.
- **Canlı mod:** Görev "canlı", "ekranda", "görünür", "editörü aç", "izle" gibi ifadeler içeriyorsa açılır. Ajan gerçek uygulamalarla çalışır: kod editörünü açmak için `OPEN_APP`, dosyayı açmak için `TAP`/`TYPE_TEXT`, kodu ekranda parça parça yazmak için `TYPE_ARTIFACT` (hazır kodu odaklı editör alanına 35 ms aralıklarla, büyüyen parçalar hâlinde yazar), editörün kendi kaydet düğmesi, ardından `READ_FILE` ile doğrulama, web projeleri için `OPEN_PREVIEW` ile tarayıcıda çalıştırma ve hatayı düzeltip yeniden deneme.
- Canlı modda `WRITE_FILE`, `CREATE_FOLDER` ve `RUN_COMMAND` motor tarafından engellenir; böylece iş görünür uygulama akışından kaçamaz. Python/Kotlin/C++ gibi diller için cihazda terminal/IDE/derleyici uygulaması varsa görünür şekilde çalıştırılır; yoksa kod kaydedilir ve çalıştırılamadığı açıkça söylenir.

## Gerçek sınırlar

- Root yoksa: force-stop, kabuk komutları, key event enjeksiyonu ve sistem dosyaları erişilemez. `CLOSE_APP` son uygulamalar kartını kaydırmayı dener; `RUN_COMMAND` açıkça "root yok" hatası verir.
- Canlı modda kod editörü, tarayıcı ve (gerekirse) terminal uygulamasının cihazda kurulu olması gerekir. Editör uygulaması `ACTION_SET_TEXT` desteklemiyorsa yazma başarısız olur ve ajan bunu raporlar.
- Cihazda derleyici yoksa (Termux vb. kurulu değilse) Kotlin/C++ projeleri telefonda derlenemez; kaynak kod editörde yazılır, kaydedilir, GitHub'a gönderilebilir.
- Ekran görüntüsü analizi isteğe bağlıdır ve kullanıcı izni ister. OCR cihaz içinde çalışır (ML Kit'in Play Hizmetleri ince istemcisi; model APK'ya gömülü değildir, Play Hizmetleri yoksa OCR atlanır). Gemini/OpenAI görsel kareyi de görür, Grok yalnızca OCR metnini kullanır.
- Şifre alanları okunmaz/yazılmaz. Ödeme, gönderme, silme, GitHub yazma ve root komutları kullanıcı onayı ister.
- API anahtarları ve GitHub token'ı Android Keystore ile şifrelenir; kaynak koda yazılmaz.

## Derleme

```bash
./gradlew :app:assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`
