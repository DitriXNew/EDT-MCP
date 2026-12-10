"""Plain Okapi BM25 over the splitter's tokens (the keyword baseline of Phase 0A)."""
import math
from collections import Counter, defaultdict

from .splitter import bm25_tokens


class BM25:
    def __init__(self, texts, k1=1.2, b=0.75):
        self.k1, self.b = k1, b
        self.postings = defaultdict(list)  # term -> [(doc, tf)]
        self.lengths = []
        for i, text in enumerate(texts):
            toks = bm25_tokens(text)
            self.lengths.append(len(toks))
            for term, tf in Counter(toks).items():
                self.postings[term].append((i, tf))
        self.n = len(texts)
        self.avg = sum(self.lengths) / max(self.n, 1)

    def rank(self, query, depth=200):
        scores = defaultdict(float)
        for term in sorted(set(bm25_tokens(query))):  # a fixed summation order: equal scores stay equal
            plist = self.postings.get(term)
            if not plist:
                continue
            idf = math.log(1 + (self.n - len(plist) + 0.5) / (len(plist) + 0.5))
            for doc, tf in plist:
                norm = tf + self.k1 * (1 - self.b + self.b * self.lengths[doc] / self.avg)
                scores[doc] += idf * tf * (self.k1 + 1) / norm
        return sorted(scores, key=lambda doc: (-scores[doc], doc))[:depth]  # ties by doc index, not hash order
