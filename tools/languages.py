"""Makes app/src/main/assets/languages/, which holds the speech model to the chosen language.

<code>.tokens: one byte for every output of the model, how much to lower its score in twentieths.
<code>.words: words and how typical they are for the language, in tenths, below zero for more common elsewhere.

Usage: python tools/languages.py <unpacked speech model folder>. Needs numpy and wordfreq (word frequencies, CC BY-SA 4.0).
"""
import collections, math, os, re, sys

import numpy as np
from wordfreq import top_n_list, word_frequency

MODEL = sys.argv[1]
ASSETS = os.path.join(os.path.dirname(__file__), "../app/src/main/assets/languages/")
# What the model can hear, apart from Estonian and Maltese, which wordfreq does not cover. Croatian is "sh" there.
LANGUAGES = "bg cs da de el en es fi fr hr hu it lt lv nl pl pt ro ru sk sl sv uk".split()
# Every language is told apart from the big ones, and from the ones that resemble it.
BIG = ["en", "fr", "de", "es"]
RELATED = {
    "da": ["sv"], "sv": ["da"], "cs": ["sk", "pl"], "sk": ["cs", "pl"], "pl": ["cs"], "hr": ["sl"], "sl": ["hr"],
    "es": ["pt", "it"], "pt": ["it"], "it": ["pt"], "ro": ["it"], "fr": ["it"], "en": ["nl"], "de": ["nl"],
    "uk": ["ru", "bg"], "ru": ["uk", "bg"], "bg": ["ru", "uk"],
}
OUTPUTS = 8198  # 8192 word pieces, a blank and 5 durations.

tokens = {}
for line in open(f"{MODEL}/tokens.txt", encoding="utf8"):
    token, number = line.rstrip("\n").rsplit(" ", 1)
    tokens[token] = int(number)
scores = {}
for line in open(f"{MODEL}/bpe.vocab", encoding="utf8"):
    token, score = line.rstrip("\n").split("\t")
    if token in tokens:
        scores[token] = float(score)


def pieces(word):
    """Splits a word the way the model does: joins the best pair until none is left."""
    out = list("\u2581" + word)
    while len(out) > 1:
        best = max(range(len(out) - 1), key=lambda i: scores.get(out[i] + out[i + 1], -1e9))
        if out[best] + out[best + 1] not in scores:
            break
        out[best:best + 2] = [out[best] + out[best + 1]]
    return out


def name(language):
    return "sh" if language == "hr" else language


def shares(language):
    """How often each word piece is used in a language."""
    count = collections.Counter()
    for word in top_n_list(name(language), 25000):
        f = word_frequency(word, name(language))
        for form, share in ((word, 0.85), (word.capitalize(), 0.15)):
            for piece in pieces(form):
                count[piece] += f * share
    total = sum(count.values())
    return {piece: n / total for piece, n in count.items()}


def level(word, language):
    return math.log10(word_frequency(word, name(language)) + 1e-7)


os.makedirs(ASSETS, exist_ok=True)
share = {language: shares(language) for language in LANGUAGES}
for language in LANGUAGES:
    close = [l for l in BIG + RELATED.get(language, []) if l != language]
    others = [l for l in LANGUAGES if l != language]
    lower = np.zeros(OUTPUTS)
    for token, number in tokens.items():
        text = token.replace("\u2581", "")
        if re.fullmatch(r"<.*>", token) or not re.search(r"\w", text) or text.isdigit():
            continue
        here = share[language].get(token, 0)
        there = max(share[l].get(token, 0) for l in (others if here < 1e-6 else close))
        lower[number] = min(3, 0.5 * max(0, math.log((there + 2e-6) / (here + 2e-6))))
    lower[tokens["<blk>"]] = 1  # Lower scores for words would otherwise make it report nothing more often.
    np.round(lower * 20).astype("u1").tofile(f"{ASSETS}{language}.tokens")

    words = set(top_n_list(name(language), 12000)).union(*(top_n_list(name(l), 4000) for l in close))
    with open(f"{ASSETS}{language}.words", "w", encoding="utf8") as out:
        for word in sorted(words):
            if not re.fullmatch(r"[^\W\d_]+", word):
                continue
            score = round(10 * max(-3, min(3, level(word, language) - max(level(word, l) for l in close))))
            if score:
                out.write(f"{word} {score}\n")
