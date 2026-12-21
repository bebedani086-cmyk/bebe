"""Builds the app's Spanish level data. Needs: pip install wordfreq simplemma

words.tsv   word<TAB>level   Level is ESTIMATED from how common the word's base form is.
chunks.tsv  phrase<TAB>level Every form of the phrases in chunks.txt.
"""
import itertools, pathlib, re
from collections import defaultdict
import simplemma, wordfreq

HERE = pathlib.Path(__file__).parent
OUT = HERE.parent / "app/src/main/assets/lang"
LEVELS = ["A1", "A2", "B1", "B2", "C1", "C2"]
BANDS = [500, 1000, 2000, 4000, 8000, 16000]  # base words known by the end of each level

# simplemma picks another reading, or none, for these very common forms
FIX = {w: l for l, ws in {
    "ser": "soy eres es somos sois son era eras éramos eran fui fuiste fue fuimos fueron sea seas seamos sean sería serían será serán siendo sido",
    "ir": "voy vas va vamos vais van iba ibas íbamos iban vaya vayas vayamos vayan yendo iré irás irá iremos irán iría irían",
    "dar": "doy das da damos dais dan di diste dio dimos dieron daba dabas daban dé den dando dado dará darán daría darían",
    "tener": "tengo tienes tiene tenemos tenéis tienen tuve tuviste tuvo tuvimos tuvieron tenía tenías teníamos tenían tenga tengas tengamos tengan tendré tendrás tendrá tendremos tendrán tendría tendrían teniendo tenido",
    "hacer": "hago haces hace hacemos hacéis hacen hice hiciste hizo hicimos hicieron hacía hacían haga hagas hagamos hagan haré harás hará haremos harán haría harían haciendo hecho",
    "poner": "pongo pones pone ponemos ponen puse pusiste puso pusimos pusieron ponía ponían ponga pongas pongan pondré pondrá pondrán pondría poniendo puesto",
    "estar": "estoy estás está estamos estáis están estuve estuviste estuvo estuvimos estuvieron estaba estabas estábamos estaban esté estés estemos estén estaré estarás estará estarán estaría estarían estando estado",
    "sacar": "saco sacas saca sacamos sacan saqué sacó sacaron sacaba saque saquen sacando sacado",
}.items() for w in ws.split() + [l]}

def lemma(w):
    return FIX.get(w) or simplemma.lemmatize(w, lang="es").lower()

forms, total = defaultdict(set), defaultdict(float)
for w in wordfreq.top_n_list("es", 90000):
    if not re.fullmatch(r"[a-záéíóúüñ]+", w) or (len(w) < 3 and w not in FIX):
        continue
    if w not in FIX and not simplemma.is_known(w, lang="es"):
        continue
    forms[lemma(w)].add(w)
    total[lemma(w)] += wordfreq.word_frequency(w, "es")

# Everyday words are never rated harder than the hand-made list says.
everyday = {}
for line in (HERE / "everyday.txt").read_text(encoding="utf-8").splitlines():
    if line and line[0] != "#":
        level, words = line.split(":")
        for w in words.split():
            for key in (w, lemma(w)):
                everyday[key] = min(everyday.get(key, 9), LEVELS.index(level) + 1)

OUT.mkdir(parents=True, exist_ok=True)
rows = []
for rank, l in enumerate(sorted(total, key=total.get, reverse=True), 1):
    lvl = next((i for i, b in enumerate(BANDS, 1) if rank <= b), None)
    lvl = min(lvl or 9, everyday.get(l, 9))
    if lvl == 9:
        continue
    rows += [(w, lvl) for w in forms[l]]
(OUT / "words.tsv").write_text("".join(f"{w}\t{n}\n" for w, n in sorted(rows)), encoding="utf-8")

chunks = {}
for line in (HERE / "chunks.txt").read_text(encoding="utf-8").splitlines():
    if not line or line[0] == "#":
        continue
    level, phrase = line.split(" ", 1)
    options = []
    for part in phrase.split():
        if part[0] == "~":
            options.append(sorted(forms.get(part[1:], set()) | {part[1:]}))
        else:
            options.append(part.split("|"))
    for combo in itertools.product(*options):
        chunks.setdefault(" ".join(combo), LEVELS.index(level) + 1)
(OUT / "chunks.tsv").write_text("".join(f"{c}\t{n}\n" for c, n in sorted(chunks.items())), encoding="utf-8")
print(len(rows), "word forms,", len(chunks), "phrase forms")
