"""Harness check: the shuffled re-mix score (scripts/remix_score.py, run as Appose runs it)
against the scanner maker's unmixing on PerkinElmer's LuCa 7-color sample (5-filter Vectra scan,
8 inForm components, CC-BY 4.0).

Setup (the same as the lead's d_separability / selfcons scripts): the 5 x 8 signature matrix S is
fit by NNLS of each scan channel on the 8 registered inForm components plus an offset, on the
left half of the field; the score and the comparison use 20000 pixels of the right half, binned
4 x 4, offset removed. For each normalization it prints the score per component and Pearson r of
the 8-reference unmix against inForm, and checks that the score ranks the components as r does.

Needs LUMIC (run with the extension's environment python, PYTHONNOUSERSITE=1).

args: component_data.tif scan.qptiff register.json
"""

import json
import pathlib
import sys
import threading

import numpy as np
import tifffile
from lumic import normalize_components, positive_least_squares
from scipy.optimize import nnls
from scipy.stats import spearmanr

comp_p, scan_p, reg_p = sys.argv[1:4]
SCRIPTS = (
    pathlib.Path(__file__).resolve().parents[1]
    / "src/main/resources/qupath/ext/unmixing/scripts"
)
SCRIPT = (SCRIPTS / "remix_score.py").read_text(encoding="utf-8")
INIT_SCOPE = {"__name__": "__appose_init__"}
exec(
    compile(
        "import numpy\n" + (SCRIPTS / "init_unmixing.py").read_text(encoding="utf-8"),
        "init_unmixing.py",
        "exec",
    ),
    INIT_SCOPE,
)
NAMES = ["PD-L1", "CD8", "FoxP3", "CD68", "PD-1", "CK", "DAPI", "AF"]
B = 4

reg = json.load(open(reg_p))
x0, y0, w, h = reg["x0"], reg["y0"], reg["w"], reg["h"]


def binned(a):
    a = a[: a.shape[0] // B * B, : a.shape[1] // B * B].astype(np.float64)
    return a.reshape(a.shape[0] // B, B, a.shape[1] // B, B).mean((1, 3))


A = np.stack([binned(c) for c in tifffile.imread(comp_p, series=0, level=0)])
Y = np.stack(
    [
        binned(
            tifffile.imread(scan_p, series=0, level=0, key=k)[y0 : y0 + h, x0 : x0 + w]
        )
        for k in range(5)
    ]
)
hh, ww = A.shape[1:]
train = np.zeros((hh, ww), bool)
train[:, : ww // 2] = True
At, Yt, Ae, Ye = A[:, train].T, Y[:, train].T, A[:, ~train].T, Y[:, ~train].T
S = np.zeros((5, 8))
off = np.zeros(5)
X = np.hstack([At, np.ones((len(At), 1))])
for c in range(5):
    coef, _ = nnls(X, Yt[:, c])
    S[c], off[c] = coef[:8], coef[8]
rng = np.random.default_rng(0)
idx = rng.choice(len(Ye), 20000, replace=False)
pixels = Ye[idx] - off
truth = Ae[idx]


class FakeNDArray:
    def __init__(self, a):
        self._a = a

    def ndarray(self):
        return self._a


class FakeTask:
    def __init__(self):
        self.outputs = {}

    def update(self, message=None, **kw):
        pass


def score(normalization):
    task = FakeTask()
    scope = {
        "task": task,
        "pixels": FakeNDArray(pixels),
        "basis": FakeNDArray(S.T.copy()),
        "normalization": normalization,
        "seed": 0,
        "unmix_lock": threading.Lock(),
        "solve_abundances": INIT_SCOPE["solve_abundances"],
    }
    exec(compile(SCRIPT, "remix_score.py", "exec"), scope)
    return json.loads(task.outputs["result_json"])


def corr(a, b):
    return (
        float(np.corrcoef(a, b)[0, 1]) if a.std() > 0 and b.std() > 0 else float("nan")
    )


failures = []
print("%-6s %-8s " % ("norm", "") + " ".join("%7s" % n for n in NAMES))
for norm in ("none", "L1", "L2"):
    comps = normalize_components(S.T.copy(), do_norm=False if norm == "none" else norm)
    unmixed = positive_least_squares(pixels, comps, do_norm=False, solver="nnls")
    r = [corr(unmixed[:, j], truth[:, j]) for j in range(8)]
    sc = score(norm)
    s = [np.nan if v is None else v for v in sc["scores"]]
    print("%-6s %-8s " % (norm, "score") + " ".join("%7.3f" % v for v in s))
    print("%-6s %-8s " % (norm, "r inForm") + " ".join("%7.3f" % v for v in r))
    both = [j for j in range(8) if np.isfinite(s[j]) and np.isfinite(r[j])]
    rho = spearmanr([s[j] for j in both], [r[j] for j in both]).correlation
    print("%-6s Spearman(score, r) over %d components = %.2f" % (norm, len(both), rho))
    lowest_score = sorted(both, key=lambda j: s[j])[:2]
    lowest_r = sorted(both, key=lambda j: r[j])[:2]
    print(
        "%-6s two lowest by score: %s; by r: %s"
        % (norm, [NAMES[j] for j in lowest_score], [NAMES[j] for j in lowest_r])
    )
    if norm in ("none", "L2") and set(lowest_score) != {1, 2}:
        failures.append("%s: CD8 and FoxP3 are not the two lowest scores" % norm)
    if norm == "L1" and lowest_score[0] != 2:
        failures.append("L1: FoxP3 is not the lowest score")
    if rho < 0.8:
        failures.append("%s: Spearman %.2f below 0.8" % (norm, rho))

print(
    "[FAIL] " + "; ".join(failures)
    if failures
    else "[OK] the score ranks the components as r does"
)
sys.exit(1 if failures else 0)
