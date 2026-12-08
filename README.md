# ROZA 2.0 — Android Kişisel Yapay Zekâ Asistanı

> Telefonunu yönet. Bilgiye ulaş. Sadece ROZA'ya seslen.

**APK indir (her zaman en son sürüm):** https://github.com/cloudehesap1/Rasto.1097/releases/latest/download/ROZA.apk

Her `main` push'unda GitHub Actions APK'yı derler, birim testlerini çalıştırır ve yeni bir Release yayınlar. APK'lar sabit bir anahtarla imzalanır; yeni sürüm eskisinin üzerine güncelleme olarak kurulur. Kaynak kodda **hiçbir API anahtarı yoktur**; kullanıcı kendi anahtarını girerse Android Keystore ile şifrelenip yalnızca telefonda saklanır.

## Neler yapar

| Alan | Örnek komutlar | İnternet |
|---|---|---|
| Uyandırma | "Roza" (ekran kapalıyken de, ön plan mikrofon servisi) | Hayır |
| JARVIS diyaloğu | "Bir de yarın için alarm kur" → "Saat kaçta?" → "Sabah sekizde" | Hayır |
| Telefon kontrolü | feneri aç, sesi yüzde 30 yap, parlaklığı artır, önceki uygulamaya dön, ekran görüntüsü al | Hayır |
| Arama / SMS | annemi ara, Ahmet'e SMS at (her zaman onay ister) | Hayır |
| WhatsApp | son mesajımı oku (okunmuş olsa bile), Ayşe'ye cevap yaz (taslak + onay) | Hayır |
| Bildirimler | bildirimlerimi oku / özetle / temizle (onaylı) | Hayır |
| Gündem | bugün neler var, sıradaki alarm ne zaman, yarın 3'te toplantı ekle | Hayır |
| Hafıza ve görevler | bunu hatırla, neyi hatırlıyorsun, süt almayı yapılacaklara ekle | Hayır |
| Rutinler | işe gidiyorum, iyi geceler, günaydın (düzenlenebilir, kapatılabilir) | Kısmen |
| Müzik | Tarkan Kuzu Kuzu aç (seçtiğin YouTube uygulamasında, anahtarsız) | Evet |
| Araştırma | X nedir, günün haberleri, hava, döviz, bu sayfayı özetle, çeviri | Evet |
| Yapay zekâ | Telefonda çalışan Gemma 4 E2B (ücretsiz, anahtarsız, internetsiz; bir kez indirilir) | İndirmek için |

## Mimari (özet)

```
Mikrofon (16 kHz) → Enerji VAD → Vosk TR → WakeMatcher("roza") → STT
   → AgentEngine: bekleyen soru/onay/taslak → rutin → LocalIntentEngine (kural) → [Gemma 4 E2B: anlamadığı cümleler]
   → ToolRegistry (tip doğrulama) → Onay gereken araçlar → Çalıştırma → Doğrulama → TTS
```

Ayrıntılı teknik rapor, aşamalar ve test edilemeyen özellikler: **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)**.

## Güvenlik ilkeleri
- Bulut yapay zekâ ve API anahtarı yoktur; tek yapay zekâ telefonda çalışan Gemma 4 E2B'dir.
- Mesaj, SMS, arama ve bildirim temizleme her zaman kullanıcı onayıyla yapılır.
- Gizli mikrofon kullanımı yoktur: dinleme sırasında kalıcı bildirim ve Android mikrofon göstergesi görünür.
- Android'in izin vermediği işlemlerde sahte "yaptım" cevabı verilmez; açılış gerçekten doğrulanır, olmadıysa nedeni söylenir.
