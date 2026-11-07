"""Adds a test list to a tracks file: the clips whose strokes the builder
locked onto best, which the app puts in a "Toy test" list so they're easy to
find on the phone.

    python tools/vibetracks/test_list.py --tracks <tracks.json> --report <report.json> [--count 15]
"""

import argparse
import json

from build_tracks import API, get_json

# Under this, the builder found no steady stroke in the clip.
MIN_RHYTHM = 0.4


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--tracks", required=True)
    parser.add_argument("--report", required=True, action="append", help="builder report(s) to pick from")
    parser.add_argument("--count", type=int, default=15)
    args = parser.parse_args()

    with open(args.tracks) as f:
        data = json.load(f)
    reports = {}
    for path in args.report:
        with open(path) as f:
            reports.update(json.load(f))
    picked = sorted(
        (id_ for id_, r in reports.items() if id_ in data["tracks"] and r.get("motion_rhythm", 0) >= MIN_RHYTHM),
        key=lambda id_: (bool(reports[id_].get("agree")), reports[id_]["motion_rhythm"]),
        reverse=True,
    )[: args.count]

    token = get_json(f"{API}/v2/auth/temporary")["token"]
    gifs = []
    for id_ in picked:
        gif = get_json(f"{API}/v2/gifs/{id_}", token).get("gif")
        if gif:
            gifs.append(gif)
            r = reports[id_]
            print(f"{gif['userName']:28} {r.get('tag') or 'trending':16} {r.get('bpm')}/min  rhythm {r['motion_rhythm']}")
    data["testList"] = {"name": "Toy test", "gifs": gifs}
    with open(args.tracks, "w") as f:
        json.dump(data, f, separators=(",", ":"))
    print(f"{len(gifs)} clips in the test list")


if __name__ == "__main__":
    main()
