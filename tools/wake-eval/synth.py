"""Pozitif ve negatif Türkçe cümleleri Microsoft neural (edge-tts) ve eSpeak sesleriyle 16 kHz mono WAV'a çevirir."""
import asyncio, os, subprocess, sys
OUT = sys.argv[1]; os.makedirs(OUT, exist_ok=True)
POS = ["Roza", "Roza.", "Roza?", "Hey Roza", "Roza saat kaç", "Roza müziği aç", "Roza annemi ara", "Roza, hava nasıl", "Roza dinliyor musun", "Rozaa",
       "Roza feneri aç", "Roza, Hakan'a mesaj yaz", "Roza sesi kıs", "Roza bana bir şarkı aç", "Ro-za"]
NEG = ["rozet taktım", "bu rozeti al", "koza", "boza içtim", "rahat ol", "doğru söz", "roman okuyorum", "rota oluştur", "razı oldum",
       "Roma'ya gittim", "rıza gösterdi", "bozuk saat", "rüzgar esiyor", "rezalet bir gün", "orası çok güzel", "yarın görüşürüz",
       "boş zaman", "ne oluyor burada", "kozmetik aldım", "Rosa Parks", "Rasto", "pazar günü geliyorum", "bugün hava çok güzel",
       "toz aldım", "oğlum okula gitti", "sıra sende", "yoza gitti", "bana bir su ver", "roze şarap", "aroma güzel",
       "Rıza abi geldi", "razıyım", "rozetini taktı", "doğrusu bu", "rol yapıyor", "roket fırlattılar", "rock müzik seviyorum",
       "lazım olur", "rahatsız etme", "bozacıya gidelim", "Rosa'yı aradım", "okulda rozet dağıttılar", "bu konuda rızam yok",
       "rozet mi taktın", "Roma çok güzel", "rozalin geldi mi", "yarın sabah erken kalkacağım", "telefonu şarja tak", "akşam ne yiyelim"]
VOICES = [("emel", "tr-TR-EmelNeural"), ("ahmet", "tr-TR-AhmetNeural")]
RATES = [("n", "+0%"), ("h", "+25%"), ("y", "-20%")]
PITCH = {"n": "+0Hz", "h": "+15Hz", "y": "-10Hz"}
def conv(src, dst, extra=""):
    subprocess.run(f'ffmpeg -loglevel error -y -i "{src}" {extra} -ar 16000 -ac 1 -sample_fmt s16 "{dst}"', shell=True, check=True)
async def edge():
    import edge_tts
    for kind, lst in (("pos", POS), ("neg", NEG)):
        for i, t in enumerate(lst):
            for vn, v in VOICES:
                for rn, r in (RATES if kind == "pos" else RATES[:1]):
                    mp3 = f"/tmp/{kind}{i}{vn}{rn}.mp3"
                    try:
                        await edge_tts.Communicate(t, v, rate=r, pitch=PITCH[rn]).save(mp3)
                        base = f"{OUT}/{kind}_{i:02d}_{vn}_{rn}"
                        conv(mp3, base + ".wav", '-af "adelay=400|400,apad=pad_dur=0.6"')
                        if rn == "n":  # kısık ses ve gürültülü ortam (pozitif ve negatif için)
                            conv(mp3, base + "_kisik.wav", '-af "volume=0.12,adelay=400|400,apad=pad_dur=0.6"')
                            subprocess.run(f'ffmpeg -loglevel error -y -i "{base}.wav" -f lavfi -i "anoisesrc=color=pink:amplitude=0.04:sample_rate=16000" -filter_complex "[0][1]amix=inputs=2:duration=first:normalize=0" -ar 16000 -ac 1 -sample_fmt s16 "{base}_gurultu.wav"', shell=True, check=True)
                    except Exception as e:
                        print("edge-tts hata", t, v, e)
asyncio.run(edge())
print(len(os.listdir(OUT)), "dosya")
