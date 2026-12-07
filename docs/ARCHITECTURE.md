# ROZA 2.0 — Teknik Rapor

## 1. Katmanlar

| Katman | Paket / dosya | Görev |
|---|---|---|
| Ses girişi | `audio/AudioCapture`, `audio/WakeWordEngine`, `wake/WakeMatcher` | 16 kHz PCM, enerji VAD, Vosk serbest + gramer tanıyıcı; gramer isabeti yalnızca serbest tanıyıcı da "ras to / rast o" gibi bir varyant duyduysa kabul edilir (yanlış uyanmayı azaltır). |
| Konuşma tanıma | `audio/AndroidSpeechToText`, `audio/OfflineSpeechToText` | İnternet varsa Android tanıyıcı, yoksa Vosk. |
| Servis | `service/RastoVoiceService`, `service/AssistantController`, `service/Receivers` | `foregroundServiceType=microphone`; kutucuk / trampolin ekrandan başlatma (Android 14 kuralı); açılışta isteğe bağlı "ROZA hazır" bildirimi. |
| Ajan | `ai/AgentEngine` | Bekleyen netleştirme sorusu (ör. "Saat kaçta?"), onay, WhatsApp taslağı, rutin, yerel niyet motoru, isteğe bağlı LLM planlayıcı; araç çıktısını sonraki araca aktarma (`__previous_result__`). |
| Niyet | `ai/local/LocalIntentEngine` | Türkçe kural tabanlı ayrıştırıcı; çok cümleli komutları böler. |
| Araçlar | `tools/*` (45 araç) | `ToolRegistry` parametre tiplerini doğrular; LLM çıktısı asla komut satırında çalıştırılmaz. |
| Yapay zekâ | `ai/llm/*`, `ai/ondevice/OnDeviceAi` | Bulut (kullanıcının anahtarı) veya telefonda Qwen 2.5 (MediaPipe LLM Inference, Apache-2.0). |
| Hafıza | Room: mesajlar, komut geçmişi, hafıza (kategori `görev` = yapılacaklar), not, hatırlatıcı, rutin; `ConversationContext` kısa süreli bağlam | Üç katman: kısa süreli (son konuşma, son kişi/şarkı/taslak), uzun süreli (hafıza), görevler. |
| Arayüz | `ui/screens/*`, `ui/components/JarvisCore` | JARVIS HUD çekirdeği (durum başına animasyon), 5 sekme: Ana, Hafıza, Yetenekler, Rutinler, Ayarlar; kurulum sihirbazı. |

## 1b. Cihaz operatörü (ROZA Ultimate)

| Modül | Dosya | Ne yapar | Doğrulama |
|---|---|---|---|
| DeviceControl (karar + yürütme) | `ai/AgentEngine`, `tools/ToolRegistry` | Kurallar → emin değilse Gemma 4 JSON plan (çok adım) → kayıt defteri doğrulaması → onay → yürütme. Bir adım başarısız olursa bağımsız adımlar sürer. | Her araç gerçek sonuç döndürür |
| MediaControl | `tools/DeviceOperatorTools.MediaFindTool`, `MediaLibrary` | MediaStore: son foto/video/ekran görüntüsü, şarkı (ad/sanatçı/albüm), ses kaydı, PDF; tarih ve kaynak (kamera, WhatsApp, Telegram, indirilenler) filtresi; göster/bilgi | Sonuç yoksa "bulamadım" |
| MessagingIntegration | `ShareFileTool`, `access/MessengerSender` | WhatsApp: `ACTION_SEND` + `jid` ile doğrudan kişiye, erişilebilirlikle gönder ve ekran kapanışıyla doğrula. Telegram: paylaşım penceresinde kişiyi seç + gönder. Her gönderim onaylı. | Doğrulanamazsa açıkça söylenir |
| CameraControl | `camera/CameraCaptureActivity`, `CameraBridge`, `CameraTool` | CameraX; geri sayım (ekranda + sesli), ön/arka, fotoğraf/video, `DCIM/ROZA`ya kayıt; kilit ekranı üstünde açılır | Dosya boyutu > 0 kontrolü |
| MultiStep | `LocalIntentEngine` + `DeviceIntents` + Gemma planı | "son fotoğrafı bul ve Angelica'ya gönder, ardından müzik aç" → 3 adım | Onay gereken adımda durur, kalanı saklar |

## 2. Aşamalar

| Faz | İçerik | Durum |
|---|---|---|
| 1–3 | Mevcut sistemin analizi, wake word, servis, araçlar | Önceki sürümlerde tamam |
| 4 | Ajan: netleştirme soruları (saat), taslak akışı, araç zincirleme | Tamam (v1.0.26) |
| 5 | Telefon kontrolü: SMS, takvim, bildirim oku/özetle/temizle, ekran gezinme, gündem | Tamam (v1.0.26) |
| 6 | Hafıza: hatırlama soruları, yapılacaklar, son şarkı | Tamam (v1.0.26) |
| 7 | Rutinler: varsayılan 3 rutin, aç/kapat | Tamam (v1.0.26) |
| 8 | JARVIS arayüzü, Yetenekler, kurulum sihirbazı | Tamam (v1.0.27) |
| 9–10 | Testler, belgeler, son APK | Tamam |

## 3. Testler

- `LogicTest` (JVM, CI'da her derlemede): niyet ayrıştırma (alarm "yarın", takvim saat düzeltmesi, todo, gündem, SMS, bildirim, önceki uygulama, hafıza, son şarkı, YouTube çift açma, WhatsApp taslak, çeviri zinciri, şarkı/ses çakışması…), WakeMatcher, TimeParser, WebSnippets.
- `YouTubeLiveTest`, `WebLiveTest`: CI'da gerçek internetle anahtarsız arama.

## 4. Gerçek cihazda test EDİLEMEYEN / doğrulanmamış özellikler

Geliştirme ortamında Android cihaz yok; aşağıdakiler derleniyor ve mantık testleri geçiyor ama telefonda denenmedi:

1. **Yeni JARVIS arayüzü** – animasyonların düşük donanımda akıcılığı.
2. **SMS gönderme** – Xiaomi'de SEND_SMS izni "Güvenlik" uygulamasınca ayrıca engellenebilir; izin yoksa mesaj uygulaması açılır.
3. **Takvime etkinlik ekleme** – yazılabilir takvim hesabı yoksa takvim uygulaması açılır.
4. **Bildirim özetleme / temizleme** – bildirim erişimi açık olmalı.
5. **Önceki uygulamaya dönme** – "son uygulamalar" tuşuna iki kez basma yöntemi; HyperOS'ta davranış farklı olabilir.
6. **Telefondaki Qwen modeli** – MediaPipe ile hız ve Türkçe kalitesi cihazda ölçülmedi.
7. **Uyandırma kelimesinin son ayarı** – yanlış uyanma azaltıldı; kaçırma oranı cihazda ölçülmeli.
8. **Açılışta "ROZA hazır" bildirimi** – Android 14, mikrofon servisinin açılışta kendiliğinden başlamasına izin vermez; bu yüzden dokunmak gerekir.

10. **Cihaz operatörü** – galeri/müzik bulma, WhatsApp `jid` ile dosya gönderme, Telegram kişi seçimi, CameraX geri sayımlı çekim, sesli video kaydı (kayıt sırasında uyandırma duraklar), Gemma çok adımlı plan: hiçbiri gerçek cihazda denenmedi.
9. **Bluetooth kulaklık mikrofonu** (`audio/HeadsetMic`) – yalnızca komut dinlenirken SCO/LE Audio açılır, sonra kapanır; kulaklık modeline göre davranış değişebilir.

## 5. Android'in izin vermediği şeyler (dürüst sınırlar)

- Klasik Bluetooth kulaklıkta yüksek kaliteli müzik (A2DP) ile kulaklık mikrofonu (HFP) aynı anda çalışamaz. Bu yüzden "Roza" kelimesi telefonun mikrofonundan duyulur; komut ise kulaklık mikrofonundan dinlenir (müzik o birkaç saniye durur, sonra normal kalitede devam eder). Kulaklık tuşuna uzun basmak da ROZA'yı başlatır (asistan olarak seçildiyse).

- Ekran kilitliyken başka uygulama açmak: kilit ekranında açılır, kilidi kullanıcı açar.
- Sistem düzeyinde "Hey Google" tarzı donanım uyandırması yalnızca üretici uygulamalarına açıktır.
- WhatsApp'a mesaj göndermek: bildirimden yanıt veya sohbet ekranı; tamamen arka planda gönderim yok.
- Xiaomi'de "arka planda açılır pencere" ve "otomatik başlatma" izinleri yalnızca kullanıcı tarafından açılabilir.


## Uyandırma kelimesi: ROZA

- **Algılama:** `audio/WakeWordEngine` (Vosk `vosk-model-small-tr-0.3`, tamamen cihazda) + karar `wake/WakeMatcher`.
- **Ölçüm:** "roza" model sözlüğünde yok. Model "Roza"yı çoğunlukla "rosa" ya da "rozet", bazen "rıza" / "lozan" / "rol" diye yazıyor.
  `tools/wake-eval` (CI iş akışı "Wake word değerlendirmesi") gerçek modeli Microsoft neural Türkçe seslerle (Emel, Ahmet;
  hız / perde, kısık, gürültülü) çalıştırır. Ölçülen çıktılar `app/src/test/resources/wake_eval_vosk.tsv`, test `WakeEvalTest`.
- **Yanlış tetiklemeye karşı kurallar:** kelime cümle başında olmalı (önünde en fazla "hey", "tamam"); gerçek kelimeler
  ("rıza", "razı", "lozan", "rol") yalnızca tek başına ya da ardından açık bir komut gelince sayılır; ekli biçimler
  ("rosa'yı", "rozeti") ve "rozet taktım" gibi kalıplar uyandırmaz; cevabında "Roza" geçen konuşmalarda söz kesme dinlemesi kapalıdır.
- **Ölçülen sonuç (sentetik sesler):** algılama 142/150 (%95); 52 gündelik cümlenin 270 kaydının hiçbiri uyandırmadı; sese çok yakın
  ad içeren cümlelerde ("Rosa Parks", "Rosa'yı aradım", "Rozalin geldi mi", "roze şarap") 14 yanlış tetikleme.
- **Gerçek cihaz:** kullanıcının sesiyle henüz ölçülmedi. "Ayarlar > Sesimi öğret" kullanıcının sesindeki biçimleri ekler.

## Universal App Control (herhangi bir uygulamayı kullanma)

Uygulamaya özel sabit adım/koordinat yoktur; her ekran yeniden okunur ve anlamına göre karar verilir.

| Bileşen | Dosya | Görev |
|---|---|---|
| AppDiscoveryEngine | `control/UniversalAppControlEngine.kt` | Doğal dildeki uygulama adını yüklü pakete çevirir (bilinen paketler + cihazdaki etiketler) |
| AppScreenAnalyzer | `access/AppScreen.kt` | Erişilebilirlik ağacı → `ScreenSnapshot` (düğme, yazı kutusu, liste, sekme, etiket, seçili, şifre alanı) |
| AccessibilityActionEngine / UniversalInteractionEngine | `access/AppScreen.kt` | Tıkla (olmazsa dokunma hareketi), yaz, klavyeden ara, kaydır (olmazsa kaydırma hareketi), geri |
| AppTaskPlanner | `control/HeuristicPlanner.kt` + Gemma (`llmNext`) | Kurallar: arama kutusu/düğmesi → yaz → gönder → en iyi sonuç → sezon → bölüm → oynat; kavramlar ("en popüler", "son dinlediğim") ekrandaki bölüm adına eşlenir. Kurallar takılınca Gemma 4 E2B ekran listesinden tek adım seçer (doğrulanır) |
| AppTaskExecutor | `UniversalAppControlEngine.loop` | En fazla 24 adım; her adımdan sonra ekran değişimini bekler |
| AppStateVerifier | `UniversalAppControlEngine.kt` | Ekran imzası değişimi; oynatmada MediaSession (bildirim erişimi) ya da "Duraklat" düğmesi |
| AppErrorRecoveryEngine | `loop` | Etkisiz tıklamada dokunma hareketi, etkisiz öğeyi kara listeye alma, geri dönme, uygulamadan düşünce yeniden açma, dürüst rapor |
| AppCapabilityRegistry / AppInteractionHistory | `AppMemory` | Uygulama başına (yerel) arama için dokunulan etiket, başarı/başarısızlık, sürüm, erişilebilirlik engeli |
| GoalParser | `control/GoalParser.kt` | "Netflix'te X'in 3. sezon 5. bölümünü aç" → uygulama, tür, sorgu, sezon, bölüm, adres |
| RiskPolicy | `control/UiModel.kt` | Satın al, öde, gönder, sil, abone ol, onayla… ve bankacılık uygulamalarında durur, onay ister |

Güvenlik: giriş/şifre ekranında durur (bilgi girmez); DRM/CAPTCHA aşılmaz; hassas düğmeler onaysız basılmaz; ekran okunamıyorsa söylenir.

Test durumu (gerçek cihazda): henüz hiçbir uygulamada denenmedi. Sahte ekranlarla birim testleri: `AppControlTest`.
Yapılmadı: MediaProjection ile ekran görüntüsü analizi (VisualScreenUnderstandingEngine) — erişilebilirlik ağacı boş dönen uygulamalarda gerekir.
