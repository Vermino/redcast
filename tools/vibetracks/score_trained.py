"""Score vibe tracks against hand-trained tracks: how close is a track to what a
person pressed out for the same clip?

`score_feedback.py` only says whether a retune moved labelled moments the right
way compared with the tracks before it. This gives each set of tracks a score of
its own, so two builders (or two settings of one) can be compared directly, and
a retune can be checked on clips it wasn't tuned on.

Trained tracks come from train mode: one character per 50 ms, 0-9, or '.' where
nothing was pressed out. They are read from any mix of

- `trained.json` from `trainer.py` ({clip id: {"levels": "..."}}), and
- feedback issue bodies saved as text, with fenced ```trained <clip id> blocks.

Per clip, over the steps that were pressed out:

- lag: a hand runs behind the picture, so the trained track is slid up to
  --max-lag earlier to where it fits the track best. A steady lag across clips
  is the hand; a lag that jumps about is the track being off the beat.
- corr: how alike the two shapes are at that lag (1 is the same shape).
- mae: the mean gap between them, in levels of 10.
- rest: of the steps the person left still, the share the track also keeps
  still (under --still). The toy buzzing through a pause is the complaint heard
  most, and it barely shows in corr.
- go: of the steps the person pressed, the share where the track is going too.

    python tools/vibetracks/score_trained.py app/src/main/assets/vibetracks.json \
        ~/redcast-training/trained.json issue7.md
    python tools/vibetracks/score_trained.py old.json new.json -- trained.json

With two track files (before the `--`), it prints both and the change.
A clip counts only when at least --min-steps of it were pressed out.
"""

import argparse
import json
import re
import sys

STEP_S = 0.05
BLOCK = re.compile(r"```trained\s+(\w+)\s*\n([0-9.\s]+?)```")


def read_trained(paths):
    """{clip id: levels string}; a later file's track for a clip replaces an earlier one's."""
    trained = {}
    for path in paths:
        with open(path, encoding="utf-8") as f:
            text = f.read()
        try:
            data = json.loads(text)
        except ValueError:
            data = None
        if isinstance(data, dict):
            # An issue saved whole from the API: its body holds the blocks.
            if isinstance(data.get("body"), str):
                text = data["body"]
            else:
                for clip, track in data.items():
                    levels = track.get("levels") if isinstance(track, dict) else None
                    if isinstance(levels, str):
                        trained[clip] = levels
                continue
        for clip, levels in BLOCK.findall(text):
            trained[clip] = re.sub(r"\s", "", levels)
    return trained


def as_levels(text):
    """A trained string as (levels 0-10, pressed-out mask)."""
    values = [int(c) * 10 / 9 if c.isdigit() else 0.0 for c in text]
    mask = [c.isdigit() for c in text]
    return values, mask


def pearson(a, b):
    n = len(a)
    if n < 3:
        return 0.0
    ma, mb = sum(a) / n, sum(b) / n
    va = sum((x - ma) ** 2 for x in a)
    vb = sum((y - mb) ** 2 for y in b)
    if va <= 1e-9 or vb <= 1e-9:
        return 0.0
    return sum((x - ma) * (y - mb) for x, y in zip(a, b)) / (va * vb) ** 0.5


def score_clip(track, trained_text, max_lag_steps, still, min_steps):
    """Scores for one clip, or None when too little of it was pressed out.

    [track] is levels 0-100 per step, as in the tracks file."""
    hand, mask = as_levels(trained_text)
    n = min(len(track), len(hand))
    pred = [v / 10 for v in track[:n]]
    best = None
    for lag in range(0, max_lag_steps + 1):
        # The hand at step i + lag answers the picture at step i.
        pairs = [(pred[i], hand[i + lag]) for i in range(n - lag) if mask[i + lag]]
        if len(pairs) < min_steps:
            continue
        a, b = zip(*pairs)
        corr = pearson(a, b)
        if best is None or corr > best[0]:
            best = (corr, lag, pairs)
    if best is None:
        return None
    corr, lag, pairs = best
    rest = [p for p, h in pairs if h == 0]
    go = [p for p, h in pairs if h > 0]
    return {
        "steps": len(pairs),
        "lag_s": round(lag * STEP_S, 2),
        "corr": round(corr, 3),
        "mae": round(sum(abs(p - h) for p, h in pairs) / len(pairs), 2),
        "rest": round(sum(p <= still for p in rest) / len(rest), 3) if rest else None,
        "go": round(sum(p > still for p in go) / len(go), 3) if go else None,
        "rest_steps": len(rest),
        "go_steps": len(go),
    }


def score_all(tracks, trained, max_lag_steps, still, min_steps):
    rows = {}
    for clip, text in sorted(trained.items()):
        if clip not in tracks:
            continue
        row = score_clip(tracks[clip]["levels"], text, max_lag_steps, still, min_steps)
        if row:
            rows[clip] = row
    return rows


def overall(rows):
    """Step-weighted means across clips, so a clip pressed out in full counts for more."""
    if not rows:
        return None
    steps = sum(r["steps"] for r in rows.values())

    def weighted(key, weight):
        have = [(r[key], r[weight]) for r in rows.values() if r[key] is not None and r[weight]]
        total = sum(w for _, w in have)
        return round(sum(v * w for v, w in have) / total, 3) if total else None

    return {
        "clips": len(rows),
        "steps": steps,
        "corr": weighted("corr", "steps"),
        "mae": weighted("mae", "steps"),
        "rest": weighted("rest", "rest_steps"),
        "go": weighted("go", "go_steps"),
    }


def show(value):
    return "  -  " if value is None else f"{value:5.2f}"


def print_rows(name, rows):
    print(f"{name}")
    print(f"  {'clip':42s} steps  lag   corr   mae  rest    go")
    for clip, r in rows.items():
        print(f"  {clip:42s} {r['steps']:5d} {r['lag_s']:4.2f} {show(r['corr'])} {show(r['mae'])} "
              f"{show(r['rest'])} {show(r['go'])}")
    total = overall(rows)
    if total:
        print(f"  {'ALL (' + str(total['clips']) + ' clips)':42s} {total['steps']:5d}      {show(total['corr'])} "
              f"{show(total['mae'])} {show(total['rest'])} {show(total['go'])}")
    else:
        print("  no clip has both a track and enough pressed out")
    return total


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("files", nargs="+",
                        help="a tracks JSON, then trained files; or two tracks JSONs, '--', then trained files")
    parser.add_argument("--max-lag", type=float, default=0.5, help="the most the hand may run behind, in seconds")
    parser.add_argument("--still", type=float, default=0.6,
                        help="a track level (of 10) at or under this is still: the app's dead zone")
    parser.add_argument("--min-steps", type=int, default=60, help="pressed-out steps a clip needs to count (60 is 3 s)")
    parser.add_argument("--json", action="store_true", help="print the scores as JSON instead of a table")
    raw = list(sys.argv[1:] if argv is None else argv)
    compare = None
    if "--" in raw:
        split = raw.index("--")
        compare = raw[split + 1:]
        raw = raw[:split]
    args = parser.parse_args(raw)
    if compare is not None:
        track_files, trained_files = args.files, compare
    else:
        track_files, trained_files = args.files[:1], args.files[1:]
    if not trained_files or len(track_files) not in (1, 2):
        parser.error("give one or two tracks files and at least one trained file")

    trained = read_trained(trained_files)
    lag_steps = int(round(args.max_lag / STEP_S))
    results = []
    for path in track_files:
        with open(path, encoding="utf-8") as f:
            tracks = json.load(f)["tracks"]
        results.append((path, score_all(tracks, trained, lag_steps, args.still, args.min_steps)))

    if args.json:
        print(json.dumps({path: {"clips": rows, "all": overall(rows)} for path, rows in results}, indent=1))
        return 0
    print(f"{len(trained)} trained tracks read")
    totals = [print_rows(path, rows) for path, rows in results]
    if len(totals) == 2 and all(totals):
        before, after = totals
        print("change: " + ", ".join(
            f"{key} {after[key] - before[key]:+.3f}" for key in ("corr", "mae", "rest", "go")
            if before[key] is not None and after[key] is not None))
    return 0


if __name__ == "__main__":
    sys.exit(main())
