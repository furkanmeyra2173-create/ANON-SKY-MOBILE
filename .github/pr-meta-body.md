## Özet
Bu PR iki aşamayı içerir:
- **v1.1.1 (`c5a01a5`):** ANON SKY'yi modüler "Full Computer Use" ajanına dönüştüren yeniden yazım (ORBIT CORE ana ekranı ve 5 panel, ML Kit OCR, onay akışı, GitHub eylemleri, APK 62,9 MB → 13,5 MB).
- **v1.2.0 (`9c3716f`):** ORBIT balonu, paylaşılan depolama, tarayıcı önizlemesi ve canlı yazma düzeltmeleri + cihaz kabul testleri.

### v1.2.0 düzeltmeleri
- **ORBIT CORE balonu:** Balon artık erişilebilirlik servisinin kendi `WindowManager`'ı ile `createWindowContext(TYPE_ACCESSIBILITY_OVERLAY)` bağlamında eklenir. Launcher, Chrome ve WhatsApp gibi uygulamaların üzerinde görünür; parmakla sürüklenir, bırakılınca en yakın kenara yaslanır; konum ve saydamlık kaydedilir. Menüde tam 4 seçenek vardır: Saydamlık Ayarı, Mikrofon Aç/Kapat, Durdur, Çalıştır. `TYPE_APPLICATION_OVERLAY` yalnızca yedek yoldur; servis kapanınca balon kaldırılır.
- **Paylaşılan depolama:** `WorkspaceStore` tek motorda ortak depolama klasörlerini (Documents, Download, Pictures, Movies, Music, DCIM) ve kalıcı SAF klasörlerini birleştirir. `Android/data`, `Android/obb` ve `Android/sandbox` güvenlik gereği reddedilir.
- **Önizleme sunucusu:** `LocalPreviewServer` açıkça IPv4 `127.0.0.1` adresine bağlanır; önceden `::1` çözümü yüzünden tarayıcı `ECONNREFUSED` alıyordu.
- **Canlı yazma:** Ace'in boş editöründe gizli alan `\n` tuttuğunda bu boş kabul edilir; `TYPE_ARTIFACT` boş dosyada da çalışır.
- **Arayüz:** Sistem İzinleri ekranı gerçek katman ve erişilebilirlik durumunu gösterir, eksikse ilgili ayara yönlendirir; Bağlantılar ekranı klasör ekleme ve durum gösterimini iyileştirir.
- **Testler:** `app/src/androidTest/` altında 5 cihaz kabul testi eklendi.

## Doğrulama (Android 16 emülatörü)
Son APK: **1.2.0 / versionCode 23**, minSdk 26, targetSdk 36, 13,6 MB. Cihazdaki kurulum ile derlenen APK aynı (sha256 `ee60c93c…`).

| Test | Sonuç | Kanıt |
| --- | --- | --- |
| ORBIT balonu: görünüm, 4 seçenekli menü, sürükleme/kenara yaslanma, saydamlık, WhatsApp üzerinde görünme, servis kapanınca kalkma | Geçti | Katman `ACCESSIBILITY_OVERLAY`; menü 4 öğe; saydamlık 88→35→98; konum x=0, y=797; ekran görüntüleri |
| `StorageAcceptanceTest` | OK (5 test) | Paylaşılan klasörler, CRUD, kopyala/taşı/yeniden adlandır, korumalı klasör reddi, SAF Documents ağacı, HTTP önizleme |
| `FileManagerInteractionAcceptanceTest` | OK (1 test) | DocumentsUI ve Material Files ile `Documents/acode_proje` görüldü |
| `EditorLiveTypingAcceptanceTest` | OK (1 test) | Acode'a 431 karakter, 48 adım, ~7,9 sn (log temizliğinden önceki derleme) |
| `PreviewInBrowserAcceptanceTest` | OK (1 test) | Kayıtlı HTML, `127.0.0.1` önizlemesiyle Chrome'da açıldı |
| `LiveSavePreviewChainAcceptanceTest` | OK (1 test, 23,87 sn) | Canlı yazma 494 karakter / 50 adım → Acode'un kendi "Save file" düğmesi → paylaşılan `Documents/acode_proje/index.html` 504 bayt, içerik birebir → Chrome'da "Merhaba ANON SKY" ve "JavaScript çalışıyor: 5" render edildi |

### Zincir testi ayrıntısı (`LiveSavePreviewChainAcceptanceTest`)
- Acode 1.13.10'da `Documents/acode_proje` SAF ile eklenip açıldı; boş `index.html` Acode'un "New file" akışıyla oluşturuldu.
- Kayıttan önce dosya diskte 0 bayttı. Test, Acode'un "Save file" düğmesine dokundu; dosya 504 bayt oldu ve içerik yazılan HTML ile birebir eşleşti.
- Acode'un özel klasöründeki eski kopya (438 bayt) değişmedi; dosya paylaşılan klasöre kaydedildi.
- `OPEN_PREVIEW` ile `http://127.0.0.1:<port>/<token>/index.html` Chrome'da açıldı.

### Sınırlamalar
- Tüm doğrulamalar Android 16 emülatöründe yapıldı; fiziksel cihazda test edilmedi.
- LLM API anahtarı olmadan uçtan uca otonom görev çalıştırılmadı; canlı yazma yalnızca HTML/CSS/JS ile denendi.
