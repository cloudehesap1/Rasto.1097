"""
ROZA uyandırma kelimesi değerlendirmesi (CI'da çalışır).
Gerçek Vosk Türkçe modeli (telefondakiyle aynı: vosk-model-small-tr-0.3) ile sentetik Türkçe
konuşmaları tanır; serbest tanıyıcının ve kısıtlı dilbilgisi tanıyıcısının ne duyduğunu yazar.
Çıktı: results.json + report.txt
"""
import json, os, sys, subprocess, glob, wave
from vosk import Model, KaldiRecognizer, SetLogLevel
SetLogLevel(-1)
MODEL = sys.argv[1]; AUD = sys.argv[2]; OUT = sys.argv[3]

words_file = next(iter(glob.glob(os.path.join(MODEL, "**", "words.txt"), recursive=True)), None)
vocab = set()
if words_file:
    for line in open(words_file, encoding="utf-8"):
        p = line.split()
        if p: vocab.add(p[0])
CANDS = ["roza","rosa","roze","rose","rozza","ruza","rouza","roza'","rozay","rozaya","rozayı","roz","ro","za","sa","rozet",
         "boza","koza","poza","oza","raza","rıza","riza","ruze","roja","rosaya","ro za","ros","rasto","rasta","resto","rosto"]
present = [w for w in CANDS if " " not in w and w in vocab]
# Sözlük dosyası yoksa: her aday kelimeyi tek başına dilbilgisiyle dene; "Roza" sesinde hiç çıkmayan kelime ya sözlükte yok ya da benzemiyor
# Uygulamadaki (WakeWordEngine.grammarJson) liste ile birebir aynı
grammar = ["roza", "rosa", "rozet", "roze", "rose", "ro za", "ro sa"]
model = Model(MODEL)
rows = []
for wav in sorted(glob.glob(os.path.join(AUD, "*.wav"))):
    name = os.path.basename(wav)[:-4]
    data = open(wav, "rb").read()[44:]
    free = KaldiRecognizer(model, 16000); free.SetWords(True)
    gram = KaldiRecognizer(model, 16000, json.dumps(grammar + ["[unk]"])); gram.SetWords(True)
    ft, gt, gconf = [], [], []
    for i in range(0, len(data), 3200):
        ch = data[i:i+3200]
        if free.AcceptWaveform(ch): ft.append(json.loads(free.Result()).get("text",""))
        if gram.AcceptWaveform(ch):
            r = json.loads(gram.Result()); gt.append(r.get("text","")); gconf += [w["conf"] for w in r.get("result",[]) if w["word"]!="[unk]"]
    ft.append(json.loads(free.FinalResult()).get("text",""))
    r = json.loads(gram.FinalResult()); gt.append(r.get("text","")); gconf += [w["conf"] for w in r.get("result",[]) if w["word"]!="[unk]"]
    rows.append({"id": name, "free": " ".join(t for t in ft if t).strip(), "gram": " ".join(t for t in gt if t).strip(),
                 "gconf": round(sum(gconf)/len(gconf),3) if gconf else 0.0, "confs": [round(c,3) for c in gconf]})
json.dump({"vocab_present": present, "grammar": grammar, "rows": rows}, open(os.path.join(OUT,"results.json"),"w",encoding="utf-8"), ensure_ascii=False, indent=1)
with open(os.path.join(OUT,"report.txt"),"w",encoding="utf-8") as f:
    f.write(f"words.txt: {words_file} ({len(vocab)} kelime)\nSözlükte olan adaylar: {present}\nDilbilgisi: {grammar}\n\n")
    for r in rows: f.write(f"{r['id']:<40} | serbest: {r['free']:<40} | anahtar: {r['gram']} ({r['gconf']})\n")
print(open(os.path.join(OUT,"report.txt"),encoding="utf-8").read())
