"""Score prepared tracks against the owner's toy feedback.

The dev overlay files feedback as a Forgejo issue body, one line per moment:

    - **0:39** Too strong · toy 3/10, track 2.2/10, Prepared 180/min

For each labelled moment of a Prepared track, this finds the moment in the old
tracks (the time is whole seconds, so it looks for the step within it whose
level matches the track value shown), then checks whether the new tracks moved
the right way, on the mean level over the half second either side:

- Should stop: better at 0.5/10 or under, or 0.5/10 lower.
- Should go, Too weak: better 0.5/10 higher. Too strong: better 0.5/10 lower.
- Good: ok while the moment or its mean stays within 1.5/10 of before.
- Off-beat and Note can't be scored this way and are only counted.

    forge-api GET /repos/Vermino/redcast/issues/2 > issue2.json   (take .body)
    python tools/vibetracks/score_feedback.py old.json new.json issue2.md issue3.md
"""

import argparse
import collections
import json
import re

STEP_S = 0.05
HALF = 10  # steps either side for the mean: 0.5 s
LINE = re.compile(r"- \*\*(\d+):(\d+)\*\* ([\w\- ]+?) · toy \d+/\d+(?:, track ([\d.]+)/10)?, Prepared ")
CLIP = re.compile(r"### .*?\[(\w+)\]")


def read_labels(paths):
    labels = []
    for path in paths:
        clip = None
        with open(path, encoding="utf-8") as f:
            for line in f:
                m = CLIP.match(line)
                if m:
                    clip = m.group(1)
                    continue
                m = LINE.match(line)
                if m and clip:
                    labels.append({"clip": clip, "t": int(m[1]) * 60 + int(m[2]), "label": m[3],
                                   "track": float(m[4]) if m[4] else None})
    return labels


def locate(levels, t, track):
    centre = int((t + 0.5) / STEP_S)
    if track is not None:
        want = round(track * 10)
        found = [i for i in range(max(0, int((t - 0.5) / STEP_S)), min(len(levels), int((t + 1.5) / STEP_S)))
                 if levels[i] == want]
        if found:
            return min(found, key=lambda i: abs(i - centre))
    return min(centre, len(levels) - 1)


def mean(levels, i):
    part = levels[max(0, i - HALF) : i + HALF + 1]
    return sum(part) / len(part) / 10


def verdict(label, old_at, new_at, old_mean, new_mean):
    d = new_mean - old_mean
    if label == "Good":
        return "ok" if abs(new_at - old_at) <= 1.5 or abs(d) <= 1.5 else "moved"
    if label == "Should stop":
        return "better" if new_mean <= 0.5 or d <= -0.5 else ("worse" if d >= 0.5 else "same")
    if label in ("Should go", "Too weak"):
        return "better" if d >= 0.5 else ("worse" if d <= -0.5 else "same")
    if label == "Too strong":
        return "better" if d <= -0.5 else ("worse" if d >= 0.5 else "same")
    return "n/a"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("old", help="tracks JSON the feedback was given on")
    parser.add_argument("new", help="retuned tracks JSON")
    parser.add_argument("issues", nargs="+", help="feedback issue bodies (markdown)")
    parser.add_argument("-v", "--verbose", action="store_true", help="list every moment not ok or better")
    args = parser.parse_args()
    with open(args.old) as f:
        old = json.load(f)["tracks"]
    with open(args.new) as f:
        new = json.load(f)["tracks"]
    rows = collections.OrderedDict()
    for item in read_labels(args.issues):
        clip, label = item["clip"], item["label"]
        if clip not in old or clip not in new or label == "Note":
            continue
        a, b = old[clip]["levels"], new[clip]["levels"]
        i = locate(a, item["t"], item["track"])
        v = verdict(label, a[i] / 10, b[i] / 10, mean(a, i), mean(b, i))
        rows.setdefault(clip, collections.Counter())[f"{label}: {v}"] += 1
        if args.verbose and v in ("same", "worse", "moved"):
            print(f"  {clip} {item['t']}s {label}: {a[i] / 10:.1f} -> {b[i] / 10:.1f}, "
                  f"mean {mean(a, i):.1f} -> {mean(b, i):.1f}")
    total = collections.Counter()
    for clip, counts in rows.items():
        total.update(counts)
        print(f"{clip:42s} " + ", ".join(f"{k} {n}" for k, n in sorted(counts.items())))
    print(f"{'TOTAL':42s} " + ", ".join(f"{k} {n}" for k, n in sorted(total.items())))


if __name__ == "__main__":
    main()
