# Toy sync

Redcast can drive Lovense toys from the clip playing in the full-screen
player, straight over Bluetooth LE (no Lovense app). Settings → Toys pairs a
toy (a numbered setup that looks for toys by itself, shows each with its
icon, and a 2-second Test buzz), sets its strongest level and picks what it
follows. Once a toy is paired, the player shows a toy button at the foot of
its button column: tap it to start, tap again to stop at once. Until then the
player shows nothing about toys.

While it runs, a chip at the top left of the player says what it follows and
how hard. The chip, and the toy icon in every page's header, open the toy
sheet: each toy as a card (connection, whose it is, battery), a trace of the
last few seconds, Sound / Motion / Manual, the strongest level and one round
stop button.

## Modes

**Sound.** A Media3 `TeeAudioProcessor`, added to the player's audio sink in
`RedcastApp.createPlayer()`, hands the decoded sound to `AudioTap` on the
playback thread. It measures loudness every 25 ms and `LoudnessFollower`
turns it into an intensity (0-1) on the clip's own scale: over the last 6 s
its loud is the 97th percentile and its quiet the 20th (kept 20-30 dB apart),
so one loud spike doesn't squash the rest and a quiet clip uses the whole
range. Anything under -60 dBFS is silence. While a scene has sound the toy
holds a base buzz and sounds rise from there, instead of slamming between off
and full; the Response setting picks Steady (base 40%, slow 0.9 s fall),
Balanced, or Punchy (base 8%, 0.3 s fall). Rises take about 70 ms. The tap sits before the volume, so muting the clip doesn't
stop the toy. The decoded sound runs a little ahead of the speaker, so the
player reads the intensity from 200 ms back.

**Motion.** RedGIFs clips are a minute at most, so before a clip plays
`MotionAnalyzer` fetches its SD file, decodes every frame on the phone's
decoder, shrinks about 15 frames a second to a 24x24 grey grid (optionally
only the centre 60% of the frame) and measures the change between frames,
less any change shared by the whole frame (fades, flashes). It also takes
96-bin row and column brightness profiles and cross-correlates them frame to
frame, which gives how far the picture slid up/down and sideways: summed up,
that is the stroke position.
`MotionTimeline` puts each clip on its own scale (its quietest tenth is
nothing, its busiest twentieth full), finds the dominant rhythm by
autocorrelation (one motion every 0.3-2.5 s). When the stroke position
swings with a clear rhythm, the toy pulses once per stroke, scaled by how
busy the scene is; otherwise it falls back to blending short motion energy
with a slower envelope. The player reads it at its own position, so it stays in step
through seeks and loops. The current and next clip are read ahead.

Where the stroking stops, the toy rests. A still picture sits in the middle of
the stroke range, so without a check it buzzed through every pause at a
quarter strength or more. `Strokes.going` compares the swing within a stroke
either side of each moment with the clip's usual full swing: under 15% of it
is nothing, 30% is all there, eased over half a stroke. This is checked on
made-up strokes with a pause (`SyncTest.aPauseInTheStrokingRests`), not yet
on real clips or by feel.

A clip's timeline is kept on disk once read (`TimelineStore`: a level a byte,
about a kilobyte a clip, the 500 most recent), so a clip that comes round
again isn't fetched and decoded again. `MotionTimeline.READER_VERSION` goes
up whenever a clip would be read differently, which leaves the old files
unread. The reader fetches through the player's disk cache, so a clip the
player already has in SD isn't downloaded twice.

**Manual.** The pad (`ManualPad`, `ManualPadOverlay`) takes over from the clip:
a fader per function, full at the top and off at the bottom, one finger per
lane. Which lanes there are comes from the part each motor already plays
(`ToyMix.motorRoles`): motors that follow the rhythm share the first lane
(Power), and motors that take the depth of a stroke, such as thrust, stroke,
rotation or a second vibrator, get the second. A stroker takes a speed, so
its lane is a speed. Lifting a finger stops its lane unless Hold is on; Loop
repeats the last 8 seconds drawn once every finger is up. The strongest level
still caps it, the 10-minute limit still applies, and unlike the other modes
it keeps going while the clip is paused: the finger is in charge. Manual is
only in the player and isn't a saved mode: closing the pad goes back to
following the clip.

## Timing

A level takes a moment to be felt: up to 100 ms waiting for the next send,
then Bluetooth and the motor getting up to speed. So the toy is sent what the
clip will be doing a little later (`ToySync.leadMs`): tracks and motion
timelines are read that far ahead of the player's position, and the sound,
which is decoded about 200 ms before it's heard, is read that much less far
back. The lead is 150 ms unless changed, an estimate that hasn't been
measured on a toy yet. Settings â†’ Toys â†’ **Timing** moves it (0-600 ms), with
a separate **Timing while casting**, where the TV shows the picture late.

In Sound mode a clip without sound (the API's `hasAudio`) uses motion. In
Motion mode a clip with sound follows its sound until its motion is read.

On a Galaxy Z Fold3 (hardware `c2.qti.avc.decoder`), a 60-second clip
(about 12 MB) downloads in about 1 s and decodes in about 6 s, of which
shrinking the frames is a quarter of a second. Emulators are far slower
(30-200 s on a loaded laptop) and say nothing about phones.

### How many clips have sound

Measured 2026-11-07 on 84 Trending clips: 90% have an audio track, and the
API's `hasAudio` flag matched every file checked with ffprobe. Loudness
varies far more than presence: average levels ran from -68 to -12 dBFS, and
several tracks are near-silent room tone, which is why the follower adapts
per clip.

## Prepared tracks (prototype)

`tools/vibetracks/build_tracks.py` reads clips ahead of time on a computer,
where there is time to look harder than the phone can before a clip plays,
and writes `app/src/main/assets/vibetracks.json`: per clip id, a level 0-100
every 50 ms. In the player a clip with a track follows it whatever the mode
(the bubble says "Prepared"); Settings → Toys → Prepared tracks turns that
off to compare with the live reading.

How it reads a clip:

- Dense optical flow (OpenCV DIS) on every frame at 15 fps, pooled into an
  8x8 grid of cells.
- In each 4-second window, the cell whose motion along its own main axis
  repeats most strongly (a stroke every 0.3-1.5 s) is the action, wherever
  it is in the frame; cells moving with it join in. Summed, that motion is
  the stroke position. Cuts restart it.
- The sound's onsets (slaps) choose which end of the stroke is the hit and
  the picture-to-sound offset (within 0.3 s), add a small accent, and lead
  where the picture has no clear stroke but the sound has a beat. Loudness
  joins the motion in setting how hard a scene is going.
- Strength comes from how fast and how deep the strokes go, mostly on a
  fixed scale (0.5 frame widths a second, or strokes 0.16 frame widths
  deep, is full), so slow sex stays gentle and hard sex runs hard in any
  clip. Depth also sets the swing: deep thrusts go from nothing to full on
  every hit, shallow ones ride a softer wave. In a clip that mostly strokes,
  losing the stroke means the action stopped and the toy goes quiet within
  half a second; only clips with no steady stroke follow any motion instead.

The first owner test (2026-11-07) shaped this: a slow start and a pause both
kept buzzing at 3-6 of 10, and deep thrusts didn't swing 0 to 10. With the
raw readings kept (`--signals`, then `--from-signals` to fuse them again in
seconds), the same clips now rest at 0 through the pause, swing 0-8 on the
deep thrusts and stay at 0-3 through the slow start.

The second owner test (2026-11-07, 288 labelled moments in issues #2 and
#3) changed four rules. `tools/vibetracks/score_feedback.py` checks each
labelled moment against the old tracks:

- **Sure from the start.** Rhythm confidence used to fade in over a clip's
  first 2 s (and out over its last), so loops started silent. The first and
  last windows now count fully out to the clip's ends.
- **Slow, steady strokes keep going.** A locked stroke (confidence over 0.5)
  only counts as stopped below a tenth of the clip's usual action, not 0.3.
  Any action over 0.07 on the fixed scale counts as going, so a warm-up isn't
  read as a pause because the clip gets harder later. A locked stroke at a
  moderate pace drives at least 0.55.
- **Bursts aren't sex.** Motion without a stroke counts up to 3 times the
  clip's usual motion, and fades out by 6 times. That much unrhythmic
  movement is a body at the lens or a change of position. The clip's own
  scale still counts the bursts.
- **Deeper swing on locked strokes.** Each stroke is stretched to run from
  its own low to its own high, and goes back to 0 between thrusts. The peak
  is broader (power 1, not 1.5), so it still lands when levels go out every
  100 ms.

Results on the labelled moments:

| Label | Count | Moved the right way | Already met before |
| --- | --- | --- | --- |
| Should go | 63 | 39 | 0 |
| Should stop | 41 | 25 more | 4 |
| Too weak | 6 | 1 | 0 |
| Good | 145 | 144 stay within 1.5/10 | |

Between strokes, grackle's level now drops below 1/10 where it used to
stay near 2. Peaks are unchanged, and cero's rise from 7 to 9. What's still
wrong:

- actualnavajowhitehydra: 12 "Should stop" and 6 "Should go" are unchanged.
  The motion there looks the same as the motion that should play.
- ancientilliterateblacknorwegianelkhound: the "Should go" section has a
  stroke that barely moves, the same as kestrel's slow start, which the
  owner wanted gentle.
- Off-beat: the picture's strokes already line up with the slaps where the
  sound has any. Most off-beat labels fell where the track was 0 or still
  ramping in, and the onset alignment didn't change.

It takes about 8 s a clip on a laptop CPU. Some mobile files leave the sound
out, so it fetches the full file for sound when the API says there is some.

### Which end of the stroke is the hit

The builder slides the stroke position against the sound's slaps and takes
the offset and the end (top or bottom of the stroke) that line up best. It
used to look up to 0.3 s either way. But a stroke lines up with its slaps
just as well the other way up half a stroke later, so at over 100 strokes a
minute both answers were inside the search and whichever scored a hair higher
won, sometimes half a stroke out. The search now reaches a quarter of a
stroke at most (and never wraps the end of the clip round to its start). On
the three clips in `~/redcast-training/clips` this changes one:
actualnavajowhitehydra, at 150 a minute, where the old search had settled
0.25 s out, more than half its 0.4 s stroke. Its slaps barely line up with
its strokes either way (0.06-0.08), so this may or may not be what the
"off-beat" notes on it were about. The bundled tracks have **not** been
rebuilt with this: that needs the 50 clips read again and a feel test.

### Scoring against trained tracks

`score_feedback.py` only says whether a retune moved labelled moments the
right way from where they were. `tools/vibetracks/score_trained.py` scores a
tracks file on its own against hand-trained tracks (from `trained.json` or
the ` ```trained` blocks in feedback issues): per clip, the lag at which the
hand fits best, how alike the shapes are (corr), the mean gap in levels of 10
(mae), and how often the track is still where the person was (rest) and going
where they were (go). Give it two tracks files to see the change between
them. `python -m unittest tools/vibetracks/test_score_trained.py` checks it.

There is too little trained yet to tune by: on 2026-11-10 the training folder
held two takes covering 9 seconds between them. Once there are whole clips
pressed out, the plan is to split them into clips to tune on and clips to
check on, fit the builder's constants to the first with this score, and only
keep a change that also scores better on the second.

Checked on synthetic clips (a textured block stroking at 45-150 a minute
over a smoothly panning, noisy background, at 24, 25 and 30 fps): it finds
the right rate every time and pulses once per stroke, while clips with only
a pan or noise score far below the stroke threshold (0.19 against 0.86).
Flow is measured between every frame and shared out by time: sampling 24 fps
down to 15 first made a false 180-a-minute rhythm.

On 48 Trending clips (2026-11-07), 12 have clearly locked
strokes, 9 partly, and 27 none the picture can show (close-ups, still
shots, cuts), where motion level and the sound's beat lead instead. There is
no ground truth short of feeling it: where a clip has sound, its motion rate
matched its slap rate in 13 of 36, but only 5 clips have a clean slap beat,
so that measure says little either way. The owner's feel test against the
live modes is the real check. Intercourse clips (by tag: Doggystyle,
Missionary, Cowgirl, Reverse Cowgirl, Riding) lock far better: 32 of 50,
and where the sound has a clean beat the rates matched in 8 of 10. Those 50
are what ships now, with the best 15 in a "Toy test" list in the app.

Next, if it feels better: run it on a schedule for new Trending clips and
serve the tracks from a small API instead of shipping them in the app; add
pose tracking (hips) where a body is in view; and a thumbs up/down in the
player to collect which tracks feel right.

## Train mode and clip length (dev builds)

Train mode is how a tester says what a clip should feel like. Press **Train**
on the dev strip: the clip loops at half speed, swiping, sorting and pausing
are off, the clip's buttons and details hide, and the toy follows your finger.
The whole clip between the strip and the toy button is one touchpad
(`TrainPad`), so a touch can't land on anything under it. Hold anywhere while
it should vibrate and let go where it should be still. The finger's height is
the level, like a fader: the top is full, the bottom barely on. The bar down
the right edge and the number beside it show the level, and the phone ticks
lightly at each tenth. A second finger takes over from the first. **Speed**
cycles 1/4x, 1/2x and 1x. The track is recorded against the clip's own
position, so it plays back in time at any speed, and the strip shows it
filling in as you go. **Redo** clears the clip's track.

**Play back** starts the clip over at full speed with the toy following your
track, however little is pressed out, to check it before sending. **Train
more** goes back to the pad. **Send** files the track as an issue right away.

Every 50 ms tick while the clip plays is recorded into a trained track
(`sync/TrainedTracks.kt`): one character per step, `0`-`9`, or `.` where
nothing was recorded. A track at least half pressed out is what the toy follows
for that clip from then on, ahead of prepared tracks. Tracks go in the issue as
fenced ` ```trained <id>` blocks, for `tools/vibetracks` to learn from: each is
a hand-labelled level for every 50 ms of a clip, to compare with what motion
reading and the prepared tracks give. A sent track stays on the phone, so the
toy keeps following it, and is only sent again (from Play back or Settings →
Toys → Send toy feedback) once it changes.

The same tracks can be pressed out on a computer, which is quicker for a lot
of clips: `python tools/vibetracks/trainer.py` opens a page in the browser
(only the Python standard library is needed). Hold the mouse button on the
clip, higher for stronger, or hold Space or a number key; the scroll wheel
sets the Space level. It starts with the clips that have prepared tracks, so
the motion reader's track shows beside yours on the timeline, and can also
take Trending or tags. Speed, scrubbing, Play back (the meter follows your
track) and Redo work as on the phone. Tracks are saved as you go to
`~/redcast-training/trained.json` in the phone's format, plus a `speeds`
string saying how fast the clip was playing at each step; every finished take
is also added to `takes.jsonl`, so a clip pressed out twice shows how far
behind the clip the hand runs. There's no toy on the desktop yet.

Short clips make the toy jump from one scene to the next. Two things help:

- A clip change no longer drops the toy to still. The governor holds the last
  level until the next clip's first reading (a second at most), and Build
  carries its swell across.
- Settings → Toys → **Clip length** (Any, 15 s, 30 s or 45 s) keeps shorter
  clips out of the player while a toy mode is on. The clip you tapped still
  plays first; the rest of the listing is filtered (`Feed.filtered`), reading
  up to five pages ahead to find one long enough.

## Several toys

Up to four toys can be paired at once, for one person with two toys (say an
anal toy and a vibrator) or for two people. Tap a toy in Settings → Toys to
set how it plays (`toys/ToyMix.kt`):

- **Plays along**: off keeps the toy still while the others play.
- **Strongest**: its own top, at or under the overall strength. Raising the
  overall later doesn't raise a toy that was set lower.
- **Follows**: the same clip reading, three ways.
  - *Rhythm* is every stroke, as one toy has always played.
  - *Depth* lets only the hard strokes through (below 0.35 is nothing, then
    it opens up on a curve).
  - *Build* is a slow follower: about 4 s to climb, 8 s to fall, so it swells
    through a scene instead of pulsing.
  - *Mirror* copies the first enabled toy.
- **Whose**: Me or Partner. With any Partner toy, the player shows a "Stop
  partner" button above the toy bubble. It stops and restarts just those
  toys. The toy bubble's stop still stops everything.
- **Split its motors** (toys with two functions): the first motor follows the
  toy's role. A rotating, thrusting or sucking function takes Depth, or Rhythm
  when the toy is on Depth. A pump (Max) takes Build. A second vibrator takes
  the other of Rhythm and Depth. Off sends one level to all of them.

The safety rules below hold per toy: the governor works out the readings
once, every change goes to each toy's own mix, and every level is capped at
the overall strength again in `ToyLink`. In dev builds the overlay shows
what each toy was sent ("Nora 6/3 · Lush 4"), and toy feedback records it.

## Safety

The rules come from Chronicle's ToyLink, whose Lovense code this is ported
from (`toys/`):

- Every level is capped at the ceiling, half power (10 of 20) unless changed,
  in `ToyGovernor` and again in `ToyLink` before anything is written. A
  clip's loudest or busiest moment reaches the ceiling, never more.
- Nothing reaches a toy until the viewer presses start in the player.
- A level only holds while fresh readings arrive: the toy goes quiet within a
  second of anything stopping the feed (including a next clip that has no
  reading yet), and on pause at once.
- A run stops by itself after 10 minutes.
- The stop button, leaving the player, the app going to the background,
  starting or ending a cast, turning the mode off and a lost Bluetooth link
  all stop it, and it stays stopped until started again.
- While casting, the phone is the remote: the toy follows the Cast device's
  clip and position (`approximateStreamPosition`). There's no sound on the
  phone then, so clips without a prepared track follow motion instead.
- A toy is sent 0 when it connects and before the phone lets go of it.
- Levels go out at most every 100 ms and only when they change.
- A stop can't be held up behind other writes. Each toy's commands go through
  a `CommandQueue`: a stop goes to the front, and if Android never reports a
  write as done the queue moves on after 400 ms instead of waiting for ever.
- If the app crashes, every toy is sent a stop on the way down. This is best
  effort: a toy holds its last level until told otherwise, and if Android
  kills the process outright there is nothing left to send it.

## Finding and holding toys

The player looks for the remembered toys when it opens with a toy mode on,
and again each time the app comes back to the screen, so a toy switched on
after the app started connects without a visit to Settings. The quiet watch
gives up after two minutes; the next visit looks again. When the app leaves
the screen the watch stops at once, and toys still held are let go after a
minute unless the app is back by then, so a toy isn't kept from its own app
by a Redcast nobody is looking at.


## Limits

- Sound can't tell a moan from music: a loud soundtrack drives the toy too.
- Motion is any change on screen: camera moves and cuts count as motion.
  The centre-only option helps when the action is framed in the middle.
- The 200 ms sound offset is a fixed estimate of the phone's audio buffer.
- Only Lovense toys. Chronicle's Kiiroo and Magic Motion code wasn't brought
  over: it's still unchecked on real toys there.

## Recognising acts (not built)

Following what is happening, not just how much moves, would need a
classifier on short video windows:

- **Model.** A small video model (for example a MoViNet-A0/A1 or an X3D-XS
  style network, 2-5 M parameters) fine-tuned to a handful of classes
  (thrusting, oral, hand, grinding, idle, cut/transition), run on 8-16
  frames at 172 px, int8-quantised for TensorFlow Lite or ONNX Runtime with
  NNAPI/GPU. On a recent phone that's roughly 20-60 ms per window, so a
  60-second clip at two windows a second takes a few seconds, the same
  budget as the motion pass.
- **Data.** The hard part. Several thousand labelled clip segments per class,
  hand-labelled with start/end times, plus negatives. No public dataset fits,
  and labelling adult content needs consent-safe sourcing and a clear
  policy. Funscript-style community stroke scripts could supply timing
  labels for the stroke rhythm itself.
- **Use.** The class would choose a pattern (steady build for grinding,
  stroke-locked pulses for thrusting) and the motion energy would still set
  timing and strength, so a wrong label degrades to today's behaviour.
- **Cost.** App size grows by 5-15 MB; inference stays on the phone, as all
  of this does. Expect weeks of labelling and training before it beats the
  plain motion follower.
