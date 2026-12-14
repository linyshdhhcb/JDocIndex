"""Macro-average binary relevance at k. Each row contains relevant, ranked and cited IDs."""
from math import log2
from statistics import mean
import json
import sys


def evaluate(rows, k):
    if k < 1 or not rows:
        raise ValueError("positive k and nonempty labels required")
    results = []
    for row in rows:
        gold = set(row["relevant"])
        hits = row["ranked"][:k]
        cited = row["cited"]
        if not gold or len(set(hits)) != len(hits):
            raise ValueError("empty labels or duplicate results")
        ranks = [i for i, item in enumerate(hits, 1) if item in gold]
        ideal = sum(1 / log2(i + 2) for i in range(min(k, len(gold))))
        results.append(dict(recall=len(ranks) / len(gold), precision=len(ranks) / k,
                            mrr=1 / ranks[0] if ranks else 0,
                            ndcg=sum(1 / log2(i + 1) for i in ranks) / ideal,
                            citation_accuracy=mean(x in gold and x in hits for x in cited) if cited else 0))
    return {key: mean(r[key] for r in results) for key in results[0]}


if __name__ == "__main__":
    print(json.dumps(evaluate(json.load(sys.stdin), int(sys.argv[1]))))
