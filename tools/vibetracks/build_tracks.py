"""Prepared vibe tracks: an offline pass over RedGIFs clips that writes a toy
level timeline per clip, for the app to follow instead of reading the clip
live on the phone.

With time to spare it can look harder than the phone does:

- Dense optical flow (OpenCV DIS) on every frame at 15 fps, not a 24x24 grid.
- The frame is split into cells; in each few-second window the cell whose
  motion swings back and forth most regularly (0.5-4 strokes a second) is the
  action, wherever it is in the frame, and cells moving with it join in.
  Its motion along its own main axis, summed up, is the stroke position.
- Cuts are found and the stroke tracking restarts after each.
- The sound's onsets (slaps) choose which end of the stroke is the hit, and
  add a small accent; its loudness joins the motion in setting how hard a
  scene is going.

Output: one JSON file mapping clip id to levels 0-100, one per 50 ms (the
app's MotionTimeline step), plus a report of what it found per clip.

    python tools/vibetracks/build_tracks.py --count 50 --work <dir> --out <file.json>
"""

import argparse
import json
import os
import subprocess
import sys
import time
import urllib.parse
import urllib.request

import cv2
import numpy as np

API = "https://api.redgifs.com"
USER_AGENT = "Redcast/1.0 (Android)"
FPS = 15.0
STEP_S = 0.05  # output step, the app's MotionTimeline.STEP_MS
WIDTH = 192
GRID = 8
WINDOW_S = 4.0
HOP_S = 1.0
RHYTHM_NOISE = 0.35
RHYTHM_SPAN = 0.3
MIN_PERIOD_S = 0.3
MAX_PERIOD_S = 1.5
AUDIO_RATE = 16000
HOP_AUDIO = 160  # 10 ms


def get_json(url, token=None):
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    if token:
        request.add_header("Authorization", f"Bearer {token}")
    with urllib.request.urlopen(request, timeout=30) as response:
        return json.load(response)


def trending(count):
    token = get_json(f"{API}/v2/auth/temporary")["token"]
    gifs, page = [], 1
    while len(gifs) < count and page < 10:
        batch = get_json(f"{API}/v2/feeds/trending/popular?count=40&page={page}", token)["gifs"]
        if not batch:
            break
        gifs += [g for g in batch if g.get("type") == 1 and g.get("urls", {}).get("sd")]
        page += 1
    return gifs[:count]


def by_tags(tags, per_tag):
    """The most trending clips for each tag, without repeats."""
    token = get_json(f"{API}/v2/auth/temporary")["token"]
    seen, gifs = set(), []
    for tag in tags:
        query = urllib.parse.urlencode({"tags": tag, "order": "trending", "count": 40, "page": 1})
        taken = 0
        for gif in get_json(f"{API}/v2/gifs/search?{query}", token).get("gifs", []):
            if taken >= per_tag:
                break
            if gif["id"] in seen or gif.get("type") != 1 or not gif.get("urls", {}).get("sd"):
                continue
            seen.add(gif["id"])
            gif["_tag"] = tag
            gifs.append(gif)
            taken += 1
    return gifs


def download(url, path):
    if os.path.exists(path) and os.path.getsize(path) > 0:
        return
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=60) as response, open(path + ".part", "wb") as out:
        out.write(response.read())
    os.replace(path + ".part", path)


# ---------- video ----------

def read_flow(path):
    """Per analysis step: cell flow (steps, GRID*GRID, 2), cut flags, times.

    Flow runs between every frame the file has, and each frame gap's movement
    is shared between the 1/FPS steps it spans. Sampling frames down instead
    (24 to 15 a second, say) spaces them unevenly in a pattern that repeats,
    and that reads as a rhythm of its own."""
    capture = cv2.VideoCapture(path)
    native = capture.get(cv2.CAP_PROP_FPS) or 30.0
    dis = cv2.DISOpticalFlow_create(cv2.DISOPTICAL_FLOW_PRESET_FAST)
    sums = {}
    cut_steps = set()
    previous = previous_thumb = None
    index = 0
    while True:
        ok, frame = capture.read()
        if not ok:
            break
        h, w = frame.shape[:2]
        gray = cv2.cvtColor(cv2.resize(frame, (WIDTH, max(16, round(h * WIDTH / w)))), cv2.COLOR_BGR2GRAY)
        thumb = cv2.resize(gray, (32, 32)).astype(np.float32)
        if previous is not None:
            start, end = (index - 1) / native * FPS, index / native * FPS
            if float(np.mean(np.abs(thumb - previous_thumb))) > 40.0:
                cut_steps.add(int(end))
            else:
                flow = dis.calc(previous, gray, None)
                gh, gw = gray.shape[0] // GRID, gray.shape[1] // GRID
                pooled = flow[: gh * GRID, : gw * GRID].reshape(GRID, gh, GRID, gw, 2).mean(axis=(1, 3))
                pooled = pooled.reshape(GRID * GRID, 2)
                for step in range(int(start), int(np.ceil(end))):
                    share = (min(end, step + 1) - max(start, step)) / (end - start)
                    if share > 0:
                        sums[step] = sums.get(step, 0) + pooled * share
        previous, previous_thumb = gray, thumb
        index += 1
    capture.release()
    if not sums:
        return None
    steps = max(max(sums), max(cut_steps, default=0)) + 1
    zero = np.zeros((GRID * GRID, 2), np.float32)
    cells = np.array([sums.get(i, zero) for i in range(steps)])
    cuts = np.array([i in cut_steps for i in range(steps)])
    times = (np.arange(steps) + 0.5) / FPS
    return cells, cuts, times


def autocorr_peak(signal, lo, hi):
    """The strongest repeat in lags lo..hi: the highest local peak of the
    normalised autocorrelation (a slide downhill from lag 0 isn't a repeat),
    and its lag."""
    s = signal - signal.mean()
    # Take out a straight-line drift, which looks like a repeat at every lag.
    x = np.arange(len(s))
    s = s - np.polyval(np.polyfit(x, s, 1), x) if len(s) > 2 else s
    energy = float(np.dot(s, s))
    if energy <= 1e-9 or hi + 1 >= len(s):
        return 0.0, None
    r = np.array([1.0] + [float(np.dot(s[:-lag], s[lag:])) / energy for lag in range(1, hi + 2)])
    best, best_lag = 0.0, None
    for lag in range(max(lo, 2), hi):
        if r[lag] > r[lag - 1] and r[lag] >= r[lag + 1] and r[lag] > best:
            best, best_lag = r[lag], lag
    return best, best_lag


def stroke_velocity(cells):
    """Stroke velocity per step, rhythm confidence per step and periods found."""
    steps = len(cells)
    win = int(WINDOW_S * FPS)
    hop = int(HOP_S * FPS)
    lo, hi = int(MIN_PERIOD_S * FPS), int(MAX_PERIOD_S * FPS)
    velocity = np.zeros(steps)
    weight = np.zeros(steps)
    confidence = np.zeros(steps)
    periods = []
    starts = list(range(0, max(1, steps - win + 1), hop))
    if steps > win and starts[-1] != steps - win:
        starts.append(steps - win)
    previous_tail = None  # (start, values) of the last window, to keep its sign
    taper = np.hanning(min(win, steps) + 2)[1:-1]
    for start in starts:
        block = cells[start : start + win]  # (n, cells, 2)
        n = len(block)
        if n < hi + 2:
            continue
        scores, series = [], []
        for c in range(block.shape[1]):
            xy = block[:, c, :] - block[:, c, :].mean(axis=0)
            cov = xy.T @ xy
            values, vectors = np.linalg.eigh(cov)
            axis = vectors[:, -1]
            s = xy @ axis
            strength, lag = autocorr_peak(s, lo, hi)
            scores.append(strength * float(np.std(s)))
            series.append((s, strength, lag))
        scores = np.array(scores)
        best = int(np.argmax(scores))
        s_best, strength_best, lag_best = series[best]
        if scores[best] <= 1e-6:
            continue
        total = np.zeros(n)
        for c in np.argsort(scores)[::-1][:6]:
            if scores[c] < 0.5 * scores[best]:
                break
            s = series[c][0]
            corr = float(np.corrcoef(s, s_best)[0, 1]) if np.std(s) > 0 else 0.0
            if abs(corr) < 0.5:
                continue
            total += np.sign(corr) * s * scores[c]
        total /= np.abs(total).max() + 1e-9
        total *= np.std(s_best) + 1e-9
        if previous_tail is not None:
            p_start, p_values = previous_tail
            overlap = p_start + len(p_values) - start
            if overlap > 4:
                a = p_values[-overlap:]
                b = total[:overlap]
                if np.dot(a, b) < 0:
                    total = -total
        previous_tail = (start, total)
        t = taper[:n]
        velocity[start : start + n] += total * t
        weight[start : start + n] += t
        # Noise and pans repeat at about 0.3 by chance; a real stroke is well above.
        sure = float(np.clip((strength_best - RHYTHM_NOISE) / RHYTHM_SPAN, 0, 1))
        confidence[start : start + n] = np.maximum(confidence[start : start + n], sure * t / t.max())
        if sure > 0.3 and lag_best:
            periods.append(lag_best / FPS)
    velocity = np.divide(velocity, weight, out=np.zeros_like(velocity), where=weight > 0)
    return velocity, np.clip(confidence, 0, 1), periods


def moving_average(values, width):
    width = max(1, int(width))
    kernel = np.ones(width) / width
    return np.convolve(np.pad(values, (width // 2, width - 1 - width // 2), mode="edge"), kernel, mode="valid")


def stroke_position(velocity, cuts):
    """Summed velocity with drift taken out, restarted at cuts, scaled to about -1..1."""
    position = np.zeros_like(velocity)
    run = 0.0
    for i, v in enumerate(velocity):
        run = 0.0 if cuts[i] else run + v
        position[i] = run
    position -= moving_average(position, 2.0 * FPS)
    amplitude = np.array([
        np.percentile(np.abs(position[max(0, i - int(1.5 * FPS)) : i + int(1.5 * FPS) + 1]), 90)
        for i in range(len(position))
    ])
    return np.clip(position / (amplitude + 1e-6), -1.5, 1.5) / 1.5


# ---------- sound ----------

def has_audio_stream(path):
    probe = subprocess.run(
        ["ffprobe", "-v", "error", "-select_streams", "a", "-show_entries", "stream=index", "-of", "csv=p=0", path],
        capture_output=True, text=True,
    )
    return bool(probe.stdout.strip())


def read_audio(path):
    """Onset strength and loudness (dB) per 10 ms, or None when silent or missing."""
    try:
        raw = subprocess.run(
            ["ffmpeg", "-v", "quiet", "-i", path, "-vn", "-ac", "1", "-ar", str(AUDIO_RATE), "-f", "f32le", "-"],
            capture_output=True, check=True, timeout=120,
        ).stdout
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
        return None
    samples = np.frombuffer(raw, np.float32)
    if len(samples) < AUDIO_RATE:
        return None
    n = 512
    frames = 1 + (len(samples) - n) // HOP_AUDIO
    index = np.arange(n)[None, :] + HOP_AUDIO * np.arange(frames)[:, None]
    windowed = samples[index] * np.hanning(n)
    spectrum = np.abs(np.fft.rfft(windowed, axis=1))
    freqs = np.fft.rfftfreq(n, 1 / AUDIO_RATE)
    band = (freqs >= 150) & (freqs <= 5000)
    log_spec = np.log1p(100 * spectrum[:, band])
    flux = np.maximum(np.diff(log_spec, axis=0, prepend=log_spec[:1]), 0).sum(axis=1)
    rms = np.sqrt(np.mean(samples[index] ** 2, axis=1))
    db = 20 * np.log10(np.maximum(rms, 1e-5))
    if np.percentile(db, 90) < -80:
        return None
    return flux, db


def to_steps(values, rate, steps, step_s, reduce=np.max):
    out = np.zeros(steps)
    per = step_s * rate
    for i in range(steps):
        a, b = int(i * per), int((i + 1) * per)
        chunk = values[a : max(b, a + 1)]
        out[i] = reduce(chunk) if len(chunk) else (out[i - 1] if i else 0)
    return out


def normalise(values, lo_pct=10, hi_pct=95, still=None):
    """Scale to 0-1 between the clip's quiet and busy percentiles. With
    [still], the quiet end is never above that share of the busy end, so a
    clip that never stops doesn't drop to nothing in its calmest stretch."""
    lo, hi = np.percentile(values, lo_pct), np.percentile(values, hi_pct)
    if still is not None:
        lo = min(lo, still * hi)
    if hi - lo < 1e-9:
        return np.zeros_like(values)
    return np.clip((values - lo) / (hi - lo), 0, 1)


def resample(times, values, out_times):
    return np.interp(out_times, times, values, left=values[0], right=values[-1])


# ---------- fusion ----------

def build_track(path, duration, audio_path=None):
    flow = read_flow(path)
    if flow is None:
        return None, {"error": "no frames"}
    cells, cuts, times = flow
    velocity, confidence, periods = stroke_velocity(cells)
    position = stroke_position(velocity, cuts)
    speed = np.sqrt((cells ** 2).sum(axis=2)).mean(axis=1)

    steps = int(np.ceil(duration / STEP_S))
    out_t = np.arange(steps) * STEP_S
    pos = resample(times, position, out_t)
    conf = resample(times, confidence, out_t)
    motion_env = normalise(moving_average(resample(times, np.abs(velocity) + 0.3 * speed, out_t), 1.0 / STEP_S), still=0.15)
    energy = normalise(moving_average(resample(times, speed, out_t), 0.2 / STEP_S))

    audio = read_audio(audio_path or path)
    report = {}
    shift = 0
    sign = 1.0
    audio_conf = 0.0
    onset = np.zeros(steps)
    env = motion_env
    if audio is not None:
        flux, db = audio
        onset = normalise(to_steps(flux, 100, steps, STEP_S), 50, 99)
        loud = normalise(to_steps(db, 100, steps, STEP_S, np.mean), 20, 97)
        env = 0.7 * motion_env + 0.3 * moving_average(loud, 1.0 / STEP_S)
        # Which end of the stroke is the hit, and how far the picture runs
        # from the sound: the end and offset the slaps line up with best.
        best = 0.0
        for lag in range(-int(0.3 / STEP_S), int(0.3 / STEP_S) + 1):
            moved = np.roll(pos, lag)
            corr = float(np.corrcoef(moved, onset)[0, 1]) if np.std(moved) > 0 else 0.0
            if abs(corr) > abs(best):
                best, shift = corr, lag
        sign = 1.0 if best >= 0 else -1.0
        audio_strength, audio_lag = autocorr_peak(onset, int(MIN_PERIOD_S / STEP_S), int(MAX_PERIOD_S / STEP_S))
        audio_conf = float(np.clip((audio_strength - 0.15) / 0.35, 0, 1))
        report.update(audio=True, hit_corr=round(abs(best), 3), offset_s=round(shift * STEP_S, 2),
                      audio_rhythm=round(audio_strength, 3),
                      audio_period_s=round(audio_lag * STEP_S, 3) if audio_lag else None)
    else:
        report.update(audio=False)

    hit = np.clip((1 + sign * np.roll(pos, shift)) / 2, 0, 1) ** 1.5
    stroke_level = 0.25 + 0.75 * hit
    # Where the picture has no clear stroke but the sound has a beat, the beat leads.
    beat = moving_average(onset, 0.15 / STEP_S)
    beat = beat / (beat.max() + 1e-9)
    loose = audio_conf * beat + (1 - audio_conf) * (0.5 * energy + 0.5 * env)
    shaped = conf * stroke_level + (1 - conf) * loose
    level = (0.35 + 0.65 * env) * shaped + 0.2 * onset * env
    level[env < 0.04] = 0.0
    # The clip's busiest moments reach the ceiling, as the phone's own readings do.
    top = np.percentile(level, 97)
    level = np.clip(level / top, 0, 1) if top > 0.05 else level

    period = float(np.median(periods)) if periods else None
    report.update(
        motion_rhythm=round(float(np.mean(confidence)), 3),
        motion_period_s=round(period, 3) if period else None,
        bpm=round(60 / period) if period else None,
        cuts=int(cuts.sum()),
    )
    audio_period = report.get("audio_period_s")
    if period and audio_period:
        ratio = max(period, audio_period) / min(period, audio_period)
        # Two slaps a stroke (in and out) or one: either way the same rhythm.
        report["agree"] = bool(min(abs(ratio - 1), abs(ratio - 2)) < 0.15)
    return [int(round(v * 100)) for v in level], report


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--count", type=int, default=50)
    parser.add_argument("--work", required=True, help="folder for downloaded clips")
    parser.add_argument("--out", required=True, help="tracks JSON to write")
    parser.add_argument("--report", help="per-clip report JSON")
    parser.add_argument("--keep", action="store_true", help="keep the downloaded clips")
    parser.add_argument("--tags", help="comma-separated tags to take clips from instead of Trending")
    parser.add_argument("--per-tag", type=int, default=10)
    parser.add_argument("--merge", help="tracks JSON to add to (its clips are kept unless rebuilt)")
    args = parser.parse_args()
    os.makedirs(args.work, exist_ok=True)

    if args.tags:
        gifs = by_tags([t.strip() for t in args.tags.split(",") if t.strip()], args.per_tag)
    else:
        gifs = trending(args.count)
    print(f"{len(gifs)} clips", flush=True)
    tracks, reports = {}, {}
    if args.merge and os.path.exists(args.merge):
        with open(args.merge) as existing:
            tracks.update(json.load(existing).get("tracks", {}))
    for number, gif in enumerate(gifs, 1):
        path = os.path.join(args.work, gif["id"] + ".mp4")
        sound_path = None
        started = time.time()
        try:
            download(gif["urls"]["sd"], path)
            # Some mobile files leave the sound out; the full file has it.
            if gif.get("hasAudio") and not has_audio_stream(path) and gif["urls"].get("hd"):
                sound_path = os.path.join(args.work, gif["id"] + "-hd.mp4")
                download(gif["urls"]["hd"], sound_path)
            levels, report = build_track(path, float(gif.get("duration") or 0) or 60.0, sound_path)
        except Exception as error:  # one bad clip shouldn't stop the batch
            levels, report = None, {"error": repr(error)}
        finally:
            if not args.keep:
                for leftover in (path, sound_path):
                    if leftover and os.path.exists(leftover):
                        os.remove(leftover)
        report["seconds"] = round(time.time() - started, 1)
        report["has_audio_api"] = bool(gif.get("hasAudio"))
        report["user"] = gif.get("userName")
        report["tag"] = gif.get("_tag")
        report["duration"] = round(float(gif.get("duration") or 0))
        reports[gif["id"]] = report
        if levels:
            tracks[gif["id"]] = {"step": int(STEP_S * 1000), "bpm": report.get("bpm"), "levels": levels}
        print(number, gif["id"], json.dumps(report), flush=True)

    with open(args.out, "w") as out:
        json.dump({"v": 1, "built": int(time.time()), "tracks": tracks}, out, separators=(",", ":"))
    if args.report:
        with open(args.report, "w") as out:
            json.dump(reports, out, indent=1)
    print(f"wrote {len(tracks)} tracks to {args.out}", flush=True)


if __name__ == "__main__":
    sys.exit(main())
