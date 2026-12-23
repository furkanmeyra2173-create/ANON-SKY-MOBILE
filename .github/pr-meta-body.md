## Özet

Bu PR üç aşamayı içerir:

- **v1.3.0 (`0483fda`):** V3.0 şartnamesi uyumu — monokrom tasarım, yalnızca yazılı yanıt, görevden bağımsız kalıcı mikrofon oturumu, sohbet arayüzü ve açık durum makineleri.
- **v1.2.0 (`9c3716f`):** ORBIT balonu, paylaşılan depolama, tarayıcı önizlemesi ve canlı yazma düzeltmeleri + 5 cihaz kabul testi.
- **v1.1.1 (`c5a01a5`):** ANON SKY'nin modüler "Full Computer Use" ajanına dönüştürüldüğü yeniden yazım.

### v1.3.0 değişiklikleri

- **Monokrom tasarım sistemi:** Yalnızca siyah, beyaz ve gri kullanılır: zemin `#050505`, paneller `#111111`, kartlar `#191919`, ikincil yüzeyler `#222222`, kenarlıklar `#333333`, birincil metin `#FFFFFF`, ikincil metin `#A0A0A0`, pasif öğeler `#666666`. Anlamsal renkler (vurgu, başarı, uyarı, hata) beyaz veya gri tonlarına çözülür. Yeni `SkyAppTheme` siyah pencere zeminini ve sistem çubuklarını uygular.
- **Yalnızca yazılı yanıt:** TTS tamamen kaldırıldı (`VoiceResponseEngine.kt` silindi). Görev durumu ve hataları sohbete yazılı `assistant` mesajı olarak akar; çalışan görev sırasında durum akan balonda canlı görünür, görev bitince nihai yanıt balona dönüşür.
- **Sohbet arayüzü:** Kullanıcı mesajları sağda, ANON SKY yanıtları solda. Numarlı adım planı veya ilerleme paneli yoktur. Sohbet cihazda saklanır (`ConversationStore`, en fazla 200 mesaj, 4000 karakter), uygulama kapatılıp açılınca korunur; Ayarlar → "Sohbeti Temizle" ile silinir. Ana ekran menüsü 5 öğe olarak korunur.
- **Görevden bağımsız mikrofon oturumu:** Yeni `MicrophoneSession` görev motorundan ayrıdır. Kullanıcı mikrofonu kapatmadıkça her komut veya sessizlikten sonra kendiliğinden yeniden dinler (250/150 ms); geçici hatalarda yeniden dener (700/1600 ms). Görevin tamamlanması, hata vermesi veya Durdur mikrofonu kapatmaz. Art arda 4 gerçek hatada `KESİLDİ` durumuna geçer ve "Çalıştır'a basarak yeniden dene" der; izin yok veya kaldırıldıysa `HATA` olur.
- **Açık durum makineleri:** Görev (`IDLE, UNDERSTANDING, PLANNING, EXECUTING, VERIFYING, PAUSED, COMPLETED, FAILED, CANCELLED`) ve mikrofon (`OFF, REQUESTING_PERMISSION, STARTING, LISTENING, INTERRUPTED, ERROR`) ayrı makinelerdir ve birbirini tetiklemez.
- **Yönlendirme:** Görev çalışırken yeni bir komut gelirse görev yönlendirilir ve sohbette "Tamam, yönü değiştiriyorum." yazılır.
- **ORBIT balonu:** Özgün işaret (hilal gövde, eğik yörünge, gezegen, yıldız noktası); aktif durumda beyaz, pasif durumda gri. Menüde tam 4 öğe korunur ve mikrofonun gerçek durumu (AÇIK / KAPALI / KESİLDİ / HATA) etiketle görünür. HUD'da numarlı adım gösterilmez.
- **Ekranlar:** Ayarlar ekranında ses testi yerine "Sohbet ve Mikrofon" bölümü ve "Sohbeti Temizle" vardır; Sistem İzinleri ekranı canlı mikrofon oturumu durumunu gösterir. README 1.3.0'a güncellendi.

## Doğrulama (Android 16 emülatörü, AVD `sky36`)

Derleme: `:app:assembleDebug` ve `:app:assembleDebugAndroidTest` **BUILD SUCCESSFUL**. Son APK: **1.3.0 / versionCode 24**, minSdk 26, targetSdk 36, 14.353.767 bayt (sha256 `b745e819e46ccd257f547ebc44a84346d648a0f99da723881c8c1a4d1a171fb3`).

| Test | Sonuç | Kanıt |
| --- | --- | --- |
| Ana ekran monokrom tasarım | Geçti | Siyah zemin, beyaz/gri öğeler; ekran görüntüsü alındı |
| Metin gönderme, API anahtarı olmadan yazılı yanıt | Geçti | Kullanıcı balonu sağda, ANON SKY balonu solda; yanıt yazılı |
| Sohbetin kalıcılığı | Geçti | Force-stop ve yeniden açılışta sohbet korundu |
| ORBIT CORE ve balon | Geçti | AKTİF beyaz halka; balon görünür; menüde 4 öğe |
| İzinsiz mikrofon | Geçti | Rozet `HATA`; sohbette yazılı uyarı |
| İzinli mikrofon ve otomatik yeniden dinleme | Geçti | "Mikrofon: Açık / Dinliyor", sistem mikrofon göstergesi; 9 sn sessizlikte otomatik yeniden dinleme (logcat'te 24 kez "start listening"); çökme yok |
| Mikrofon açıkken görev hatası | Geçti | API anahtarı yokken görev başarısız oldu; mikrofon AÇIK kaldı |
| Durdur | Geçti | "Çalışan bir görev yok." sistem yazısı; mikrofon AÇIK kaldı |
| AI Ayarları ekranı | Geçti | Monokrom; ekran görüntüsü alındı |

### Doğrulanamayanlar

- Tüm doğrulamalar Android 16 emülatöründe yapıldı; fiziksel cihazda test edilmedi.
- Emülatörde ses girişi yok; gerçek konuşmayla komut tanıma denenmedi.
- LLM API anahtarı yok; gerçek çok adımlı görev ve akışlı AI yanıtı uçtan uca çalıştırılmadı.
- `androidTest` kabul testleri bu sürümde yalnızca derlendi, yeniden koşulmadı.
- Bağlantılar, Görev Geçmişi ve Sistem İzinleri ekranları bu sürümde görüntülenmedi.

## Önceki sürümler (bu PR içinde)

- **v1.2.0 (`9c3716f`):** ORBIT balonu `TYPE_ACCESSIBILITY_OVERLAY` ile eklenir; `WorkspaceStore` ortak depolamayı ve kalıcı SAF klasörlerini birleştirir (`Android/data`, `Android/obb`, `Android/sandbox` reddedilir); önizleme sunucusu IPv4 `127.0.0.1` adresine bağlanır; boş editörde canlı yazma düzeltildi. Emülatörde 5 kabul testi geçti: `StorageAcceptanceTest` (5 test), `FileManagerInteractionAcceptanceTest`, `EditorLiveTypingAcceptanceTest`, `PreviewInBrowserAcceptanceTest`, `LiveSavePreviewChainAcceptanceTest` (Acode ile canlı yazma → kaydetme → paylaşılan `Documents/acode_proje/index.html` → Chrome önizlemesi).
- **v1.1.1 (`c5a01a5`):** Modüler "Full Computer Use" yeniden yazımı: ORBIT CORE ana ekranı ve 5 panel, ML Kit OCR, onay akışı, GitHub eylemleri.
