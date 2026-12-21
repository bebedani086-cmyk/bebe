"""Builds the app's offline dictionary. Needs: pip install wordfreq, and a copy of
https://github.com/doozan/spanish_data (Wiktionary CC BY-SA, Tatoeba CC BY 2.0 FR).

    python3 tools/build_dictionary.py path/to/spanish_data

Files are sorted by the bytes of their first column, so the app can search them without loading them all.
chunks.tsv   phrase as heard, level, phrase number, "i" if an infinitive must follow
phrases.tsv  phrase number: name, F fixed / V its verb changes, meaning, explanation, example, translation
forms.tsv    word as heard: dictionary entries, likeliest first, each with "@" and an example number if there is one
dict.tsv     entry: word, part of speech, meaning
examples.tsv example number: sentence, translation
"""
import csv, itertools, pathlib, re, sys
from collections import Counter, defaultdict
import wordfreq

HERE = pathlib.Path(__file__).parent
OUT = HERE.parent / "app/src/main/assets/lang"
SRC = pathlib.Path(sys.argv[1])
LEVELS = ["A1", "A2", "B1", "B2", "C1", "C2"]
POS = {"n": "noun", "v": "verb", "adj": "adjective", "adv": "adverb", "prep": "preposition", "pron": "pronoun", "conj": "conjunction",
       "art": "article", "interj": "exclamation", "num": "number", "determiner": "determiner", "contraction": "contraction", "phrase": "phrase", "particle": "particle"}
WORD = re.compile(r"[a-záéíóúüñ]+")
# Never used as examples: this is a learning app that children may use too.
UNFIT = re.compile(r"\b(sex\w*|porn\w*|puta\w*|puto\w*|mierda|joder|jod\w+|cog\w+|follar\w*|foll\w+|coño|polla|verga|pene|vagina|teta\w*|culo\w*|desnud\w+|viol[aóe]\w*|suicid\w+|mat[aeóé]\w*|asesin\w+|droga\w*|cocaína|heroína|nazi\w*|hitler|judí\w+|negr[oa]s|maric\w+|gay\w*|lesbian\w*|prostitut\w+|muert[oa]s?|murió|cadáver\w*|ahorc\w+|bomba\w*|pistola\w*|borrach\w+|idiota\w*|estúpid\w+|imbécil\w*|gord[oa]s?|condón\w*|preservativo\w*|aborto|israel\w*|palestin\w*|terroris\w+|dios|musulm\w+|islam\w*|embaraz\w+|odi\w+|tont[oa]s?|muerte\w*|sangr\w+|guerra\w*|hate\w*|stupid|fool\w*|death|virgen|amante\w*|erótic\w*|orgasm\w*|excit\w+|cama con|kill\w*|fuck\w*|shit|sex\w*|rape\w*|naked|bitch\w*|drunk|dead|died|murder\w*)\b", re.I)

# ── Sentences ──
sentences, by_word, by_form = [], defaultdict(list), defaultdict(list)
readings = defaultdict(Counter)
with open(SRC / "sentences.tsv", encoding="utf-8") as f:
    for line in f:
        en, es, _, en_ok, es_ok, tags = (line.rstrip("\n").split("\t") + [""] * 6)[:6]
        n = len(es.split())
        for group in tags.split(" :"):
            pos, _, ws = group.lstrip(":").partition(",")
            pos = pos.replace("phrase-", "").replace("part-verb", "v").replace("part-adj", "adj")
            for w in ws.split(","):
                form, _, lem = w.partition("|")
                readings[form.lower()][(lem or form, pos)] += 1
        if not (2 <= n <= 13) or UNFIT.search(es) or UNFIT.search(en) or "[" in tags[:0]:
            continue
        # Lower is better: checked by native speakers, a comfortable length, no names.
        cost = abs(n - 7) + (0 if es_ok.strip() in "56" else 6) + (0 if en_ok.strip() in "56" else 3)
        cost += 4 * bool(re.search(r"\b(Tom|Mary|Mar[ií]a|John|Boston|Ken|Bob|Jim)\b", es)) + (0 if n >= 4 else 3)
        i = len(sentences)
        sentences.append((cost, es, en))
        for group in tags.split(" :"):
            pos, _, ws = group.lstrip(":").partition(",")
            pos = pos.replace("phrase-", "").replace("part-verb", "v").replace("part-adj", "adj")
            for w in ws.split(","):
                form, _, lem = w.partition("|")
                # A word inside an idiom is a poor example of the word itself.
                hidden = 3 * group.lstrip(":").startswith("phrase-")
                by_word[(lem or form, pos)].append((hidden, i))
                by_form[(form.lower(), lem or form, pos)].append((hidden, i))

def clean(s):
    return re.sub(r"\s+", " ", s.replace("\t", " ")).strip()

# ── Phrases ──
verb_forms = defaultdict(set)
all_forms = defaultdict(list)
common = set(w for w in wordfreq.top_n_list("es", 400000) if WORD.fullmatch(w))
with open(SRC / "es_allforms.csv", encoding="utf-8") as f:
    for row in csv.reader(f):
        form, pos, lemmas = row[0].lower(), row[1], row[2:]
        if form in common:
            all_forms[form] += [(l, pos) for l in lemmas]
            if pos == "v":
                for l in lemmas:
                    verb_forms[l].add(form)

chunks, phrases, missing = {}, [], []
own_examples = {}
for line in (HERE / "phrase_examples.txt").read_text(encoding="utf-8").splitlines():
    name, es, en = line.split(" :: ")
    own_examples[name] = (es, en)
texts = [" " + " ".join(re.findall(r"\w+|[.,;:?!¿¡]", s[1].lower())) + " " for s in sentences]
index = defaultdict(set)
for i, t in enumerate(texts):
    for w in t.split():
        index[w].add(i)
for line in (HERE / "phrases.txt").read_text(encoding="utf-8").splitlines():
    if line.startswith("#"):
        continue
    level, pattern, name, meaning, note = line.split(" :: ")
    parts = pattern.split()
    inf = parts[-1] == "+inf"
    parts = parts[:-1] if inf else parts
    changes = "~" in pattern or pattern.startswith("me/te")
    opts = [sorted(verb_forms[p[1:]]) if p[0] == "~" else p.split("/") for p in parts]
    assert all(opts), pattern
    combos = [" ".join(c) for c in itertools.product(*opts)]
    if parts[0].startswith("me/te") and parts[1][0] == "~":  # darme cuenta, dándote cuenta
        joined = [v for v in opts[1] if re.search(r"(r|ndo)(me|te|se|nos)$", v)]
        combos += [" ".join(c) for c in itertools.product(joined, *opts[2:])]
    number = len(phrases)
    for c in combos:
        chunks.setdefault(c, (LEVELS.index(level) + 1, number, "i" if inf else ""))
    best = None
    for c in combos:
        ws = c.split()
        hits = set.intersection(*(index.get(w, set()) for w in ws)) if all(w in index for w in ws) else set()
        for i in hits:
            m = re.search(" " + c + (r" \w*(ar|er|ir)(me|te|se|lo|la|le|nos|los|las|les)* " if inf else " "), texts[i])
            if m and (best is None or sentences[i][0] < sentences[best][0]):
                best = i
    if name in own_examples:
        es, en = own_examples[name]
    elif best is not None:
        es, en = sentences[best][1:]
    else:
        es = en = ""
        missing.append(name)
    phrases.append((name, "V" if changes else "F", meaning, note, clean(es), clean(en)))

# ── Words ──
entries = defaultdict(dict)
for block in (SRC / "es-en.data").read_text(encoding="utf-8").split("_____\n"):
    lines = block.split("\n")
    pos, senses = None, []
    def flush():
        if pos in POS and senses:
            entries[lines[0]].setdefault(pos, []).extend(senses)
    for l in lines[1:]:
        if l.startswith("pos: "):
            flush()
            pos, senses = l[5:].strip(), []
        elif l.startswith("  gloss: "):
            senses.append([l[9:], ""])
        elif l.startswith("    q: ") and senses:
            senses[-1][1] = l[7:]
    flush()

RARE = re.compile(r"obsolete|archaic|dated|historical|rare|poetic|heraldry|nonstandard|misspelling", re.I)
FORM_OF = re.compile(r"(inflection|form|spelling|plural|feminine|participle|diminutive|apocopic|clipping|abbreviation) of|^smart ", re.I)
def meaning(lemma, pos):
    good, spare = [], []
    for g, q in entries.get(lemma, {}).get(pos, []):
        g = re.sub(r'^inflection of "[^"]+": ', "", g)
        g = clean(re.sub(r"\s*\[.*\]", "", g))
        if not g or RARE.search(g) or RARE.search(q):
            continue
        if FORM_OF.search(g):
            spare.append(g)
        elif q and re.search(r"[A-Z]", q):  # one country or a special field
            spare.append(f"{g} ({q.split(',')[0]})")
        else:
            good.append(g)
    out, size = [], 0
    for g in dict.fromkeys(good or spare[:1]):
        if len(g) > 130:
            g = g[:g.rfind(" ", 0, 125)] + "…"
        if out and size + len(g) > 110:
            break
        out.append(g)
        size += len(g)
        if len(out) == 3:
            break
    return "; ".join(dict.fromkeys(p.strip() for g in out for p in re.split(r";(?![^(]*\))", g)))

freq = Counter()
usage = Counter()
with open(SRC / "frequency.csv", encoding="utf-8") as f:
    for row in csv.DictReader(f):
        freq[(row["spanish"], row["pos"])] = int(row["count"])
        for u in (row["usage"] or "").split("|"):
            n, _, form = u.partition(":")
            if form:
                usage[(form, row["spanish"], row["pos"])] = int(n)

wanted, forms = set(), {}
for form, options in all_forms.items():
    ranked = []
    for l, pos in dict.fromkeys(options):
        if pos not in POS or l != l.lower() or not meaning(l, pos):
            continue
        seen = readings[form][(l, pos)]
        ranked.append((-(seen + usage[(form, l, pos)] / 1000), -usage[(form, l, pos)], -freq[(l, pos)], l, pos))
    ranked.sort()
    if not ranked:
        continue
    top = -ranked[0][0]
    keep = [r for n, r in enumerate(ranked) if n == 0 or (-r[0] >= max(1, top * 0.03)) or (top == 0 and n < 3)][:3]
    forms[form] = [(r[3], r[4]) for r in keep]
    wanted.update(forms[form])

def key(e):
    return f"{e[0]}/{e[1]}"

used = Counter()
def example(options):
    """The number of the best sentence, spreading the choice so the same few don't come up all the time."""
    best = min(options, key=lambda o: (sentences[o[1]][0] + o[0] + 2 * used[o[1]], o[1]), default=None)
    if best is None:
        return ""
    used[best[1]] += 1
    return f"@{best[1]}"

lemma_example = {e: example(by_word.get(e, [])) for e in sorted(wanted)}
table = {}
for form, es in sorted(forms.items()):
    table[form] = ["|".join(key(e) + (example(by_form.get((form, *e), [])) or lemma_example[e]) for e in es)]
dictionary = {key(e): (e[0], POS[e[1]], meaning(*e)) for e in wanted}
examples = {}
for i in used:
    examples[str(i)] = (clean(sentences[i][1]), clean(sentences[i][2]))
# The little words are explained by hand.
for n, line in enumerate((HERE / "basic_words.txt").read_text(encoding="utf-8").splitlines()):
    word, pos, text, es, en = line.split(" :: ")
    table[word] = [f"={word}@b{n}"]
    dictionary["=" + word] = (word, pos, text)
    examples[f"b{n}"] = (es, en)

def write(name, table):
    rows = sorted((k.encode(), "\t".join(map(str, v)).encode()) for k, v in table.items())
    (OUT / name).write_bytes(b"".join(k + b"\t" + v + b"\n" for k, v in rows))

OUT.mkdir(parents=True, exist_ok=True)
write("chunks.tsv", chunks)
write("phrases.tsv", {f"{n:04d}": p for n, p in enumerate(phrases)})
write("forms.tsv", table)
write("dict.tsv", dictionary)
write("examples.tsv", examples)
print(len(chunks), "phrase forms;", len(phrases), "phrases;", len(table), "word forms;", len(dictionary), "entries;", len(examples), "examples")
assert not missing, missing
