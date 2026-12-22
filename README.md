# ANON SKY Mobile — Full AI Computer Use

Android üzerinde çalışan otonom AI ajanı: ekranı okur, dokunur, uygulama açar/kapatır, dosya yönetir, kod üretir, tarayıcıda test eder, GitHub'a gönderir.

Sürüm: **1.1.1** (versionCode 22)

## Mimari

- `core/` — modeller, güvenlik politikası (onay kuralları, hassas alan engelleri), görev geçmişi
- `ai/` — Gemini / OpenAI / Grok istemcisi, Android Keystore ile şifreli anahtar deposu, GitHub REST istemcisi
- `files/` — kullanıcı klasörü (SAF) dosya motoru, sürüm yedekleme/geri alma, yerel önizleme sunucusu
- `device/` — TaskEngine (otonom döngü), ScreenReader, UiActions, OrbitOverlay, AccessibilityService, RootEngine, ScreenCaptureService, ScreenshotOcr (ML Kit), ScreenFrameProvider
- `ui/` — ORBIT CORE ana ekranı ve 5 panel: Ayarlar, AI Ayarları, Bağlantılar, Görev Geçmişi, Sistem İzinleri
- `voice/` — çoklu dil konuşma tanıma ve TTS yanıt

## Ana ekran

- Üstte logo ve gerçek servis durumu.
- Ortada tek yuvarlak **ORBIT CORE** düğmesi: yüzen ORBIT balonunu açar/kapatır (AKTİF mavi / PASİF gri). Durum servisten okunur.
- Altta 5 menü: Ayarlar, AI Ayarları, Bağlantılar, Görev Geçmişi, Sistem İzinleri.
- Kodlama sekmesi yoktur; kodlama ajanın otonom yeteneğinin parçasıdır.

## ORBIT yüzen düğme

Sürüklenebilir, kenara yaslanır, saydamlığı kaydedilir. Menüsünde yalnızca dört seçenek vardır:
Saydamlık Ayarı, Mikrofon Aç/Kapat, Durdur, Çalıştır.

Görev sırasında üstte HUD görünür: adım, eylem, SES/DUR; yüksek etkili adımlarda ONAYLA/REDDET.

## Ajan eylemleri

- UI: OPEN_APP, CLOSE_APP, TAP, LONG_PRESS, DOUBLE_TAP, DRAG, SWIPE, SCROLL, TYPE_TEXT, CLEAR_TEXT, COPY_TEXT, PASTE_TEXT, BACK, HOME, RECENTS, OPEN_URL, OPEN_SETTINGS, RUN_COMMAND, WAIT, INSPECT_SCREEN
- Dosya: LIST_FILES, READ_FILE, WRITE_FILE, RESTORE_FILE, CREATE_FOLDER, RENAME_PATH, DELETE_PATH, COPY_PATH, MOVE_PATH, EXTRACT_ZIP, OPEN_PREVIEW
- GitHub: GITHUB_REPOS, GITHUB_READ, GITHUB_PUSH, GITHUB_BRANCH, GITHUB_PR, GITHUB_ACTIONS

## Gerçek sınırlar

- Root yoksa: force-stop, kabuk komutları, key event enjeksiyonu ve sistem dosyaları erişilemez. `CLOSE_APP` son uygulamalar kartını kaydırmayı dener; `RUN_COMMAND` açıkça "root yok" hatası verir.
- Cihazda derleyici yoksa (Termux vb. kurulu değilse) Kotlin/C++ projeleri telefonda derlenemez; kaynak kod üretilir, kaydedilir, GitHub'a gönderilebilir.
- Ekran görüntüsü analizi isteğe bağlıdır ve kullanıcı izni ister. OCR cihaz içinde çalışır (ML Kit'in Play Hizmetleri ince istemcisi; model APK'ya gömülü değildir, Play Hizmetleri yoksa OCR atlanır). Gemini/OpenAI görsel kareyi de görür, Grok yalnızca OCR metnini kullanır.
- Şifre alanları okunmaz/yazılmaz. Ödeme, gönderme, silme, GitHub yazma ve root komutları kullanıcı onayı ister.
- API anahtarları ve GitHub token'ı Android Keystore ile şifrelenir; kaynak koda yazılmaz.

## Derleme

```bash
./gradlew :app:assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`
