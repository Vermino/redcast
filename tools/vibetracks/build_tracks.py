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


def by_ids(ids, tags=None):
    token = get_json(f"{API}/v2/auth/temporary")["token"]
    gifs = []
    for id_ in ids:
        gif = get_json(f"{API}/v2/gifs/{id_}", token).get("gif")
        if gif and gif.get("urls", {}).get("sd"):
            gif["_tag"] = (tags or {}).get(id_)
            gifs.append(gif)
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
        # The clip's first and last windows count fully out to its ends, so a
        # stroke that's there from the start is sure from the start.
        t_sure = t.copy()
        if start == starts[0]:
            t_sure[: n // 2] = t.max()
        if start == starts[-1]:
            t_sure[n // 2 :] = t.max()
        weight[start : start + n] += t
        # Noise and pans repeat at about 0.3 by chance; a real stroke is well above.
        sure = float(np.clip((strength_best - RHYTHM_NOISE) / RHYTHM_SPAN, 0, 1))
        confidence[start : start + n] = np.maximum(confidence[start : start + n], sure * t_sure / t.max())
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
    # Each stroke's far end reaches 1, so every hit can reach the level the action calls for.
    return np.clip(position / (amplitude + 1e-6), -1, 1)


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

# Stroke speed (frame widths a second) and depth (frame widths) that drive the toy to full.
FULL_ACTION = 0.5
FULL_DEPTH = 0.16
# Under this share of a clip's usual action, the action has stopped.
STOPPED = 0.3
# How much of a gentle stroke's level stays between hits.
TROUGH = 0.6
ACCENT = 0.15
# Rhythm confidence from which a stroke counts as locked (fully at +LOCK_SPAN).
LOCK_FROM = 0.5
LOCK_SPAN = 0.3
# A locked stroke only counts as stopped under this share of the clip's usual action.
LOCKED_STOPPED = 0.1
# Motion without a stroke counts in full up to LOOSE_BURST times the clip's
# usual motion (and at least LOOSE_KNEE frame widths a second), and fades out
# by twice that: a burst that far above the rest of the clip is a body right
# at the lens, a camera move or a change of position, not the sex.
LOOSE_KNEE = 0.2
LOOSE_BURST = 3.0
# How much of its trough a locked stroke loses (1: back to 0 between thrusts).
SWING = 1.0
# The hit's curve: a narrow peak on a loose stroke, a broad one on a locked
# stroke, so it still lands with levels going out every 100 ms.
HIT_POWER = 1.5
HIT_POWER_LOCKED = 1.0
DRIVE_POWER = 0.8
# A locked stroke going at a moderate pace (from FLOOR_FROM on the fixed scale,
# fully FLOOR_SPAN above it) drives at least this hard.
LOCKED_FLOOR = 0.55
FLOOR_FROM = 0.1
FLOOR_SPAN = 0.15
# Action this hard (on the fixed scale) is going whatever the clip's usual:
# a warm-up isn't a pause just because the clip gets much harder later.
GOING = 0.07
GOING_SPAN = 0.05


def shifted(values, steps):
    """[values] moved [steps] later (earlier when negative), holding the end
    value at the edge it leaves. np.roll would bring the clip's last moments
    round to its start."""
    if steps == 0:
        return values
    out = np.empty_like(values)
    if steps > 0:
        out[:steps] = values[0]
        out[steps:] = values[:-steps]
    else:
        out[steps:] = values[-1]
        out[:steps] = values[-steps:]
    return out


def smooth(values, rise_s, fall_s):
    out = np.zeros_like(values)
    level = 0.0
    for i, v in enumerate(values):
        tau = rise_s if v > level else fall_s
        level += (v - level) * (1 - np.exp(-STEP_S / tau))
        out[i] = level
    return out


def stroke_depth(velocity, cuts):
    """How far each stroke travels (frame widths), over about 1.5 s."""
    position = np.zeros_like(velocity)
    run = 0.0
    for i, v in enumerate(velocity):
        run = 0.0 if cuts[i] else run + v
        position[i] = run
    position -= moving_average(position, 2.0 * FPS)
    half = int(0.75 * FPS)
    return np.array([
        np.percentile(position[max(0, i - half) : i + half + 1], 95)
        - np.percentile(position[max(0, i - half) : i + half + 1], 5)
        for i in range(len(position))
    ]) / WIDTH


def strength(hard, locked=None, scale=None):
    """How hard to drive the toy (0-1), from how hard the action goes (1 is
    full on the fixed scale). Mostly on that fixed scale, so slow, shallow
    sex stays gentle and deep or fast sex runs hard in any clip, with some of
    the clip's own scale so a calm clip still moves. When the action stops,
    it drops to nothing within about half a second."""
    scale = hard if scale is None else scale
    usual = np.percentile(scale, 75)
    fixed = np.clip(hard, 0, 1) ** DRIVE_POWER
    own = np.clip(hard / (np.percentile(scale, 95) + 1e-9), 0, 1)
    drive = 0.7 * fixed + 0.3 * own
    # A slow but steady stroke is still going: a locked stroke only counts as
    # stopped far below the clip's usual, and anything over GOING is going.
    stopped = STOPPED if locked is None else STOPPED - (STOPPED - LOCKED_STOPPED) * locked
    moving = np.clip((hard / (usual + 1e-9) - stopped) / 0.3, 0, 1)
    moving = np.maximum(moving, np.clip((hard - GOING) / GOING_SPAN, 0, 1))
    # A locked stroke at a moderate pace keeps a floor.
    if locked is not None:
        drive = np.maximum(drive, LOCKED_FLOOR * locked * np.clip((hard - FLOOR_FROM) / FLOOR_SPAN, 0, 1))
    return smooth(drive * moving, 0.15, 0.35)


def hold_edges(confidence):
    """The clip's first and last half window hold the confidence found at the
    middle of that window, instead of fading in from 0 over the first 2 s
    (readings saved before stroke_velocity did this themselves)."""
    conf = confidence.copy()
    c = int(WINDOW_S / 2 * FPS)
    if len(conf) > 2 * c:
        conf[:c] = np.maximum(conf[:c], conf[c])
        conf[-c:] = np.maximum(conf[-c:], conf[-c - 1])
    return conf


def local_swing(hit, period_steps):
    """Each stroke stretched to run from 0 to 1: the hit against the lowest
    and highest it reaches within about one stroke either side."""
    half = max(2, int(round(period_steps)))
    n = len(hit)
    lo = np.array([hit[max(0, i - half) : i + half + 1].min() for i in range(n)])
    hi = np.array([hit[max(0, i - half) : i + half + 1].max() for i in range(n)])
    span = hi - lo
    return np.where(span > 0.1, np.clip((hit - lo) / np.maximum(span, 1e-6), 0, 1), hit)

def analyse(path, audio_path=None):
    """The raw readings of a clip, kept so the fusion can be retuned without
    decoding it again (`--signals`)."""
    flow = read_flow(path)
    if flow is None:
        return None
    cells, cuts, times = flow
    velocity, confidence, periods = stroke_velocity(cells)
    signals = {
        "velocity": velocity, "confidence": confidence, "cuts": cuts, "times": times,
        "speed": np.sqrt((cells ** 2).sum(axis=2)).mean(axis=1),
        "periods": np.array(periods),
    }
    audio = read_audio(audio_path or path)
    if audio is not None:
        signals["flux"], signals["db"] = audio
    return signals


def build_track(path, duration, audio_path=None, signals_path=None):
    signals = analyse(path, audio_path)
    if signals is None:
        return None, {"error": "no frames"}
    if signals_path:
        np.savez_compressed(signals_path, **signals)
    return fuse(signals, duration)


def fuse(signals, duration, debug=None):
    velocity, confidence, cuts, times = signals["velocity"], signals["confidence"], signals["cuts"], signals["times"]
    periods = list(signals["periods"])
    speed = signals["speed"]
    position = stroke_position(velocity, cuts)

    steps = int(np.ceil(duration / STEP_S))
    out_t = np.arange(steps) * STEP_S
    pos = resample(times, position, out_t)
    conf = resample(times, hold_edges(confidence), out_t)
    locked = np.clip((conf - LOCK_FROM) / LOCK_SPAN, 0, 1)
    # How hard the action goes, in frame widths a second: the stroke's own
    # speed where there's a stroke, all the motion on screen where there isn't.
    per_second = FPS / WIDTH
    stroke_speed = np.sqrt(moving_average(resample(times, velocity, out_t) ** 2, 0.6 / STEP_S)) * per_second
    motion = moving_average(resample(times, speed, out_t), 0.6 / STEP_S) * per_second
    knee = max(LOOSE_KNEE, LOOSE_BURST * float(np.median(motion)))
    loose_motion = np.where(motion <= knee, motion, knee * np.clip((2 * knee - motion) / knee, 0, 1))
    depth = resample(times, stroke_depth(velocity, cuts), out_t)
    # In a clip that mostly strokes, losing the stroke means the action
    # stopped; only a clip without a steady stroke follows any motion instead.
    stroking = float(np.mean(conf))
    loose_share = (1 - conf) * (1 - stroking)
    stroke_hard = conf * np.clip(0.5 * stroke_speed / FULL_ACTION + 0.5 * depth / FULL_DEPTH, 0, 1.5)
    hard = stroke_hard + loose_share * loose_motion / FULL_ACTION
    # The clip's own scale still counts all its motion, so taking out the
    # bursts doesn't make the rest of the clip seem busier.
    hard_all = stroke_hard + loose_share * motion / FULL_ACTION
    energy = normalise(moving_average(resample(times, speed, out_t), 0.2 / STEP_S))

    audio = (signals["flux"], signals["db"]) if "flux" in signals else None
    report = {}
    shift = 0
    sign = 1.0
    audio_conf = 0.0
    onset = np.zeros(steps)
    if audio is not None:
        flux, db = audio
        onset = normalise(to_steps(flux, 100, steps, STEP_S), 50, 99)
        # Which end of the stroke is the hit, and how far the picture runs
        # from the sound: the end and offset the slaps line up with best.
        # The offset is looked for within a quarter of a stroke at most. A
        # stroke lines up with its slaps just as well the other way up half a
        # stroke later, so searching further than that can't tell the two ends
        # apart: at over 100 strokes a minute both fell inside the old 0.3 s
        # search, and whichever scored a hair higher won, half a stroke out.
        reach_s = min(0.3, float(np.median(periods)) / 4) if periods else 0.3
        reach = max(1, int(round(reach_s / STEP_S)))
        best = 0.0
        for lag in range(-reach, reach + 1):
            moved = shifted(pos, lag)
            corr = float(np.corrcoef(moved, onset)[0, 1]) if np.std(moved) > 0 else 0.0
            if abs(corr) > abs(best):
                best, shift = corr, lag
        sign = 1.0 if best >= 0 else -1.0
        audio_strength, audio_lag = autocorr_peak(onset, int(MIN_PERIOD_S / STEP_S), int(MAX_PERIOD_S / STEP_S))
        audio_conf = float(np.clip((audio_strength - 0.15) / 0.35, 0, 1))
        report.update(audio=True, hit_corr=round(abs(best), 3), offset_s=round(shift * STEP_S, 2),
                      hit_end="high" if sign > 0 else "low",
                      audio_rhythm=round(audio_strength, 3),

                      audio_period_s=round(audio_lag * STEP_S, 3) if audio_lag else None)
    else:
        report.update(audio=False)

    drive = strength(hard, locked, hard_all)
    hit = np.clip((1 + sign * shifted(pos, shift)) / 2, 0, 1)
    # A locked stroke swings fully every time: each stroke runs from its own
    # low to its own high, not to the loudest of the last few seconds.
    period_steps = (float(np.median(periods)) if periods else 0.5) / STEP_S
    power = HIT_POWER + (HIT_POWER_LOCKED - HIT_POWER) * locked
    hit = (locked * local_swing(hit, period_steps) + (1 - locked) * hit) ** power
    # Deep strokes swing from nothing to full on every hit; shallow ones ride
    # a softer wave, unless the stroke is locked: then it goes back near 0
    # between thrusts.
    trough = TROUGH * (1 - np.clip(depth / FULL_DEPTH, 0, 1)) * (1 - SWING * locked)
    stroke_level = drive * (trough + (1 - trough) * hit)
    # Where the picture has no clear stroke but the sound has a beat, the beat leads.
    beat = moving_average(onset, 0.15 / STEP_S)
    beat = beat / (beat.max() + 1e-9)
    loose = drive * (audio_conf * (0.4 + 0.6 * beat) + (1 - audio_conf) * (0.7 + 0.3 * energy))
    level = conf * stroke_level + loose_share * loose + ACCENT * onset * drive
    level = np.clip(level, 0, 1)
    if debug is not None:
        debug.update(conf=conf, hard=hard, drive=drive, depth=depth, hit=hit, onset=onset, pos=pos,
                     stroke_speed=stroke_speed, motion=motion, loose_share=loose_share, level=level,
                     stroking=stroking, audio_conf=audio_conf)
    report["drive_p50"] = round(float(np.median(drive)), 2)
    report["speed_p90"] = round(float(np.percentile(stroke_speed, 90)), 3)
    report["depth_p90"] = round(float(np.percentile(depth, 90)), 3)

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


def rebuild(args):
    """Fuse again from saved readings: for tuning the levels quickly."""
    tracks, reports = {}, {}
    if args.merge and os.path.exists(args.merge):
        with open(args.merge) as existing:
            tracks.update(json.load(existing).get("tracks", {}))
    for name in sorted(os.listdir(args.signals)):
        if not name.endswith(".npz"):
            continue
        id_ = name[:-4]
        with open(os.path.join(args.signals, id_ + ".json")) as f:
            meta = json.load(f)
        with np.load(os.path.join(args.signals, name)) as data:
            signals = {key: data[key] for key in data.files}
        levels, report = fuse(signals, meta["duration"])
        report.update(user=meta.get("user"), tag=meta.get("tag"), has_audio_api=meta.get("has_audio_api"))
        reports[id_] = report
        tracks[id_] = {"step": int(STEP_S * 1000), "bpm": report.get("bpm"), "levels": levels}
    write(args, tracks, reports)


def write(args, tracks, reports):
    data = {"v": 1, "built": int(time.time()), "tracks": tracks}
    # The app's "Toy test" list (from test_list.py) rides along in the same file: keep it.
    for source in (args.merge, args.out):
        if source and os.path.exists(source):
            with open(source) as existing:
                kept = json.load(existing).get("testList")
            if kept:
                data["testList"] = kept
                break
    with open(args.out, "w") as out:
        json.dump(data, out, separators=(",", ":"))
    if args.report:
        with open(args.report, "w") as out:
            json.dump(reports, out, indent=1)
    print(f"wrote {len(tracks)} tracks to {args.out}", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--count", type=int, default=50)
    parser.add_argument("--work", required=True, help="folder for downloaded clips")
    parser.add_argument("--out", required=True, help="tracks JSON to write")
    parser.add_argument("--report", help="per-clip report JSON")
    parser.add_argument("--keep", action="store_true", help="keep the downloaded clips")
    parser.add_argument("--tags", help="comma-separated tags to take clips from instead of Trending")
    parser.add_argument("--per-tag", type=int, default=10)
    parser.add_argument("--ids-from", help="a report JSON: rebuild exactly its clips")
    parser.add_argument("--merge", help="tracks JSON to add to (its clips are kept unless rebuilt)")
    parser.add_argument("--signals", help="folder to keep each clip's raw readings in (a few hundred KB each)")
    parser.add_argument("--from-signals", action="store_true",
                        help="rebuild from the readings in --signals, without fetching or decoding")
    args = parser.parse_args()
    os.makedirs(args.work, exist_ok=True)

    if args.signals:
        os.makedirs(args.signals, exist_ok=True)
    if args.from_signals:
        return rebuild(args)
    if args.ids_from:
        with open(args.ids_from) as f:
            old = json.load(f)
        gifs = by_ids(list(old), {id_: r.get("tag") for id_, r in old.items()})
    elif args.tags:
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
            signals_path = os.path.join(args.signals, gif["id"] + ".npz") if args.signals else None
            levels, report = build_track(path, float(gif.get("duration") or 0) or 60.0, sound_path, signals_path)
            if signals_path:
                with open(os.path.join(args.signals, gif["id"] + ".json"), "w") as meta:
                    json.dump({"duration": float(gif.get("duration") or 0) or 60.0, "user": gif.get("userName"),
                               "tag": gif.get("_tag"), "has_audio_api": bool(gif.get("hasAudio"))}, meta)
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
    write(args, tracks, reports)


if __name__ == "__main__":
    sys.exit(main())
