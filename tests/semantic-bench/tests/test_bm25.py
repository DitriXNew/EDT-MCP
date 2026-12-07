import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SNIPPET = ("from bench.bm25 import BM25\n"
           "b = BM25(['alpha gamma', 'beta gamma', 'alpha delta', 'beta delta', 'omega'])\n"
           "print(b.rank('beta alpha'))\n")


def ranking_under(seed):
    env = dict(os.environ, PYTHONHASHSEED=str(seed))
    return subprocess.run([sys.executable, "-c", SNIPPET], cwd=ROOT, env=env, capture_output=True, text=True,
                          check=True).stdout.strip()


def test_ties_do_not_depend_on_hash_seed():
    rankings = {ranking_under(seed) for seed in (1, 2, 3, 4)}
    assert rankings == {"[0, 1, 2, 3]"}
