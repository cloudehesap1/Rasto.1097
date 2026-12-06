# RASTO — Android Kişisel Yapay Zekâ Asistanı

> Telefonunu yönet. Bilgiye ulaş. Sadece RASTO'ya seslen.

**APK indir (her zaman en son sürüm):** https://github.com/cloudehesap1/Rasto.1097/releases/latest/download/RASTO.apk

Her `main` push'unda GitHub Actions APK'yı derler, birim testlerini çalıştırır ve yeni bir Release yayınlar. APK'lar sabit bir anahtarla imzalanır, yeni sürüm eskisinin üzerine güncelleme olarak kurulur.

## Teknik mimari (özet)

```
Mikrofon (AudioRecord 16 kHz) → Enerji VAD → Vosk TR (cihazda) → WakeMatcher("rasto")
      → STT (Android SpeechRecognizer | Vosk çevrimdışı) → Bağlam → Niyet (yerel motor | LLM)
      → Görev planı → Araç seçimi + parametre doğrulama → Onay/izin → Çalıştırma → Sonuç → TTS
```

| Katman | Seçim | Neden |
|---|---|---|
| Wake word | **Vosk** + `vosk-model-small-tr-0.3` (Apache-2.0) | Türkçe model hazır, tamamen cihazda, ticari kullanıma açık. Porcupine "RASTO" için Türkçe özel model ve erişim anahtarı ister; sherpa-onnx KWS'nin hazır Türkçe modeli yok. |
| Pil | Enerji tabanlı VAD | Sessizlikte tanıyıcı hiç çalışmaz; yalnızca konuşma olduğunda devreye girer. |
| Arka plan | `foregroundServiceType="microphone"` + süreli `PARTIAL_WAKE_LOCK` | Android 14+ kuralları: yalnızca uygulama görünürken başlatılır (kutucuk → trampolin ekran). |
| Hızlı ayar | `TileService` | Kutucuk gerçek servis durumunu gösterir; servis ölürse kapalı görünür. |
| Komut tanıma | Android `SpeechRecognizer` (tr-TR), yoksa Vosk | İnternet yokken temel komutlar çevrimdışı çalışır. |
| Niyet | `LocalIntentEngine` (kural + parametre çıkarımı) + isteğe bağlı LLM (Gemini/OpenAI/Groq/OpenRouter/DeepSeek/Claude/özel) | Basit komutlar anında ve çevrimdışı; serbest konuşma ve çok adımlı karmaşık istekler LLM ile. |
| Araçlar | `Tool` arayüzü + `ToolRegistry` tip doğrulama | 36 araç; yapay zekâ çıktısı asla shell komutu olarak çalıştırılmaz. |
| Veri | Room (mesaj, komut geçmişi, hafıza, not, hatırlatıcı, rutin) + DataStore + Keystore şifreli anahtarlar | |
| Arayüz | Jetpack Compose, koyu tema, elektrik mavisi | |

Modül yapısı: derleme riskini azaltmak için tek `app` modülü, paketlerle ayrılmış (`audio`, `wake`, `ai`, `tools`, `data`, `service`, `whatsapp`, `ui`). DI: elle yazılmış `AppContainer`.

## Durum
Ayrıntılı, dürüst durum listesi uygulamadaki **Ayarlar → Hakkında → Bilinen sınırlar** bölümündedir.
