"""Pozitif ve negatif Türkçe cümleleri Microsoft neural (edge-tts) ve eSpeak sesleriyle 16 kHz mono WAV'a çevirir."""
import asyncio, os, subprocess, sys
OUT = sys.argv[1]; os.makedirs(OUT, exist_ok=True)
POS = ["Roza", "Roza.", "Roza?", "Hey Roza", "Roza saat kaç", "Roza müziği aç", "Roza annemi ara", "Roza, hava nasıl", "Roza dinliyor musun", "Rozaa"]
NEG = ["rozet taktım", "bu rozeti al", "koza", "boza içtim", "rahat ol", "doğru söz", "roman okuyorum", "rota oluştur", "razı oldum",
       "Roma'ya gittim", "rıza gösterdi", "bozuk saat", "rüzgar esiyor", "rezalet bir gün", "orası çok güzel", "yarın görüşürüz",
       "boş zaman", "ne oluyor burada", "kozmetik aldım", "Rosa Parks", "Rasto", "pazar günü geliyorum", "bugün hava çok güzel",
       "toz aldım", "oğlum okula gitti", "sıra sende", "yoza gitti", "bana bir su ver", "roze şarap", "aroma güzel"]
VOICES = [("emel", "tr-TR-EmelNeural"), ("ahmet", "tr-TR-AhmetNeural")]
RATES = [("n", "+0%"), ("h", "+25%"), ("y", "-20%")]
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
                        await edge_tts.Communicate(t, v, rate=r).save(mp3)
                        base = f"{OUT}/{kind}_{i:02d}_{vn}_{rn}"
                        conv(mp3, base + ".wav", '-af "adelay=400|400,apad=pad_dur=0.6"')
                        if kind == "pos" and rn == "n":  # kısık ve uzak ses + arka gürültü
                            conv(mp3, base + "_kisik.wav", '-af "volume=0.12,adelay=400|400,apad=pad_dur=0.6"')
                    except Exception as e:
                        print("edge-tts hata", t, v, e)
asyncio.run(edge())
for kind, lst in (("pos", POS), ("neg", NEG)):
    for i, t in enumerate(lst):
        for vn in (["tr", "tr+f3"] if kind == "pos" else ["tr"]):
            w = f"/tmp/es.wav"
            subprocess.run(["espeak-ng", "-v", vn, "-s", "150", "-w", w, t], check=True)
            conv(w, f"{OUT}/{kind}_{i:02d}_es{vn.replace('+','')}.wav", '-af "adelay=400|400,apad=pad_dur=0.6"')
print(len(os.listdir(OUT)), "dosya")
