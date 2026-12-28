"""Makes app/src/main/assets/dutch_tokens.bin and dutch_words.txt, which hold the speech model to Dutch.

Usage: python tools/dutch.py <unpacked speech model folder>. Needs numpy and wordfreq (word frequencies, CC BY-SA 4.0).
"""
import collections, math, os, re, sys

import numpy as np
from wordfreq import top_n_list, word_frequency

MODEL = sys.argv[1]
ASSETS = os.path.join(os.path.dirname(__file__), "../app/src/main/assets/")
CLOSE = ["en", "fr", "de", "es"]  # Most likely to be mixed up with Dutch.
OTHERS = CLOSE + ["it", "pt", "pl", "sv", "da", "cs", "fi", "hu", "ro"]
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


def shares(language):
    """How often each word piece is used in a language."""
    count = collections.Counter()
    for word in top_n_list(language, 40000):
        f = word_frequency(word, language)
        for form, share in ((word, 0.85), (word.capitalize(), 0.15)):
            for piece in pieces(form):
                count[piece] += f * share
    total = sum(count.values())
    return {piece: n / total for piece, n in count.items()}


dutch, others = shares("nl"), [shares(l) for l in OTHERS]
bias = np.zeros(OUTPUTS, "<f4")
for token, number in tokens.items():
    text = token.replace("\u2581", "")
    if re.fullmatch(r"<.*>", token) or not re.search(r"\w", text) or text.isdigit():
        continue
    here = dutch.get(token, 0)
    there = max(o.get(token, 0) for o in (others if here < 1e-6 else others[:len(CLOSE)]))
    bias[number] = max(-3, 0.5 * min(0, math.log((here + 2e-6) / (there + 2e-6))))
bias[tokens["<blk>"]] = -1  # Lower scores for words would otherwise make it report nothing more often.
bias.tofile(ASSETS + "dutch_tokens.bin")

words = set(top_n_list("nl", 20000)).union(*(top_n_list(l, 6000) for l in CLOSE))
with open(ASSETS + "dutch_words.txt", "w", encoding="utf8") as out:
    for word in sorted(words):
        if not re.fullmatch(r"[^\W\d_]+", word):
            continue
        here, *there = (math.log10(word_frequency(word, l) + 1e-7) for l in ["nl"] + CLOSE)
        score = round(10 * max(-3, min(3, here - max(there))))
        if score:
            out.write(f"{word} {score}\n")
