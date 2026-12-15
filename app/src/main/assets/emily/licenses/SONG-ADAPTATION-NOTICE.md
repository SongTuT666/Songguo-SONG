# Emily renderer in SONG — local host adaptation

Date: 2026-11-01. Integration task: N140. Status: integration in progress; this notice does not assert completed build, installation, visual parity, or performance validation.

This local SONG integration is derived from EmilyCoverDemo 0.3.2 and its fixed Mineradio-paused source revision `d43de565acabfdc1a9c9820a27e81a98ccbebcef`, Copyright (C) 2026 XxHuberrr. The original attribution to emily as a co-creator and source of inspiration is preserved in `UPSTREAM-NOTICE.md`. This is not an official Mineradio release, and no official MR logo or branding is used.

The upstream and derivative rendering sources are provided under GPL-3.0-only. `GPL-3.0-only.txt` contains the complete license; `DEMO-NOTICE.md` and `UPSTREAM-NOTICE.md` preserve the original notices verbatim. Three.js r128 and music-tempo retain their complete MIT licenses in this directory and in the vendor directory. Original module source headers are retained.

SONG changes are limited to the local host boundary needed to replace the existing immersive page's particle cover, visual motion and lyric stage. The planned adaptations use SONG's existing player, real playback position/events, real artwork, real lyric data and actual player PCM instead of the demo's independent HTMLAudioElement/WAV/sample host. Local WebView resources, native bridge scheduling, lifecycle cancellation, playback-state choreography, and a persistent glass settings card are host adaptations; the original shader, particle, camera, gesture, lyric and shared stage-motion implementations are retained as the effect baseline. Individual modified source files document host-boundary adjustments.

The integration does not introduce a second player, independent queue, demo audio, demo lyrics, demo artwork, platform account flow, or desktop surrounding UI. SONG's normal player, navigation, account data, playlists and other pages are outside this integration's visual replacement scope. At the user's explicit request, the old immersive-stage selection and automatic fallback are removed; Emily is the sole music stage. The native surface retains only the existing background and playlist shelf.

The user-required overall jump default is 40%, separately adjustable from particle intensity and camera motion, with 0–200% range. A reset restores this SONG default rather than the demo's separately labelled original-parameters reset of 0% additional jump. Translation visibility and lyric offset remain shared with the existing SONG settings.

For the original demo's modifications, retained components, source origins and third-party attribution, read the unchanged original notices. Their descriptions of the standalone demo host are historical source documentation, not a description of SONG's production playback chain.

Corresponding local source changes and validation evidence are maintained with the SONG workspace under `docs/maintenance/tasks/EMILY-INTEGRATION-2026-11-01.md`. No public release or remote distribution is performed by this task.
# SONG native layout and pose adaptation, 2026-11-01 (843)

The additional `song-layout.js` host adapter maps the original renderer into
SONG 839's cover bounds and measures lyric size, wrapping and row anchors with
the original Android StaticLayout rules. Its default read window is -1..5.
The original particle, camera, gesture, beat-map, lyric builder and stage-motion
source files remain bundled unchanged. Playback observes SONG's one ExoPlayer.

Long rows crop the original lyric textures at real UTF-16 visual-line boundaries;
they retain original word times and share the original live uniforms. Derived
host materials adapt only the back-face UV mirror to the cropped source range.
Color, highlight, glow, audio analysis and timing formulas are retained. Host-owned
planes/materials are released without disposing shared original textures.

For text ellipsized by the original Android two-line limit, hidden source glyphs
are cropped; this adapter does not synthesize the absent ellipsis glyph. The
diagnostic `visualWrap.ellipsisOmitted` reports that presentation limitation.

`song-pose.js` sets the neutral and recenter target to a front-facing pose. It
retains the original camera/gesture functions and their interruptible easing,
subtracting only non-musical sine drift while keeping real beat impulses.
Host diagnostics retain bounded source coordinates and lifecycle facts without
media URLs or credentials. Recovery can rebuild the same Emily host once, seeded
from the current ExoPlayer, rather than selecting a different visual renderer.

In 844, the SONG host supplies the absent optional `syncSkullParticleColors` hook.
The unchanged 0.3.2 lyric palette calls it unconditionally although that standalone
Emily demo does not define or render skull particles. The empty host hook leaves
the Emily palette, materials and shaders unchanged and prevents this legacy-preset
ReferenceError from interrupting cover color updates or host recovery. Controlled
hidden/disposed AbortError callbacks are separately classified as cancellation.

# SONG continuity corrections, 2026-11-01 (845)

The native bridge now compares normalized lyric/settings JSON with the stored
normalized value. This prevents an unchanged lyric document (for example numeric
0.0 serialized as 0) from being reimported and clearing the stage on row updates.
The native artwork snapshot carries its actual artwork URI and song identity;
queued encodes from a previous song cannot be published as the current cover.

The host boundary in `render.js` adds optional prepare/commit callbacks with a
single-use token. A song change gathers the current particles, waits for the
winning cover to decode, commits that cover, and then performs the original
assembly and one completion ripple. Only this track transaction replaces both
cover textures together; ordinary updates to the same song retain the original
color blend. Playback-resume and music-triggered ripples cannot overlap that
transaction. Original particle/shader/depth coefficients are retained; this is a
documented scheduling correction to the original renderer's host boundary.

The SONG layout adapter carries its displayed row transforms continuously across
native cue updates. The original lyric source, timing, highlight, translation,
textures and style formulas remain the effect source; steady native SONG layout
anchors and text sizes continue to be the layout target.

# Follow-up continuity corrections, 2026-11-01 (846)

A play intent created by a song-change transaction retains that transaction's
identity until the player's actual-playing acknowledgement arrives. A late
acknowledgement cannot emit a second ripple after the track completion ripple;
explicit later pause/resume remains a separate interaction. There is no arbitrary
time debounce or suppression of all future playback events for the same song.

Neutral row calibration uses the same native active-index basis as its native row
profile. Combining a new JavaScript presentation index with an older native profile
previously added a brief downward compensation before the original upward scroll.
The correction preserves original cue/highlight timing, shine animation, targets
and the existing short continuous calibration response.

# Cinema grouping and control adaptation, 2026-11-01 (847)

SONG cinema layout treats each original/translation pair as a complete phrase
group. A smaller internal gap keeps a translation with its original, and group
spacing accounts for the translated text actually displayed. Host transform
handoff keeps the phrase pair together during cue changes and seeks. Original
lyric content, word timing, glyph source and audio formulas remain in use.

The single-line display option is removed from the production controls; legacy
single-line selections normalize to dual-line. SONG's requested overall jump
default is now 40%. A one-time atomic preferences migration updates the existing
jump value while preserving other saved renderer parameters; later explicit
changes remain persistent across restarts.

The local tuning controls adapt the supplied Android liquid-glass reference's
track recording, refracting pressure lens and continuous selection/press motion.
They retain the existing SONG more-card carrier, return route, motion policy and
platform/quality fallbacks. No demo UI, playback controls or sample media is used.

Only production circular presentation ripples are owned by playback/resume and
song-change events. The optional upstream music-onset circle source remains
available by default in the renderer, and is disabled by the SONG host. Ripple
decay, real audio analysis, particle movement, camera, lyrics and shared beat
motion continue to use the original music signals and formulas.

Native layout now uses the same visible, trimmed, stably ordered cue list as the
retained Emily importer. Authoritative blank cues and original lyric/word data
remain intact for other SONG screens. A position-sampled host layout packet is
submitted before its corresponding transport packet, avoiding mixed seek bases.

Before the original asynchronous resident-row snapshot/merge, the host restores
its temporary projection and row transforms in reverse ownership order. Newly
loaded readability and glow layers then inherit canonical lyric transforms,
preventing a second application of the host font-fit scale. This changes the
integration boundary, not the original lyric renderer or its timing formulas.

# Corrected overall-jump ruler, 2026-11-01 (848)

The user clarified that the visible music-driven zoom at the old zero-extra
setting must be labeled 40%. This replaces 847's interpretation of lowering the
extra gain to 0.4. Version-2 preferences map old gain g to 0.4 + 0.8*g, preserving
all other values and existing motion at the migrated setting. Explicit new zero
values remain zero on later reads and restarts.

The SONG host gives the unchanged stage-motion renderer extra gain
max(0, (level - 0.4)/0.8). At the new 40% anchor it adds no extra pulse, so the
original beat-camera zoom is unchanged. Below 40%, the SONG pose adapter scales
only the musical radial offset and FOV target, before their original smoothing.
The upstream camera and stage-motion modules remain byte-identical. Camera
angles, roll, pointer/drag/pinch/recenter state, particle shape motion and lyric
shaders retain their existing independent controls and audio input. At zero the
musical zoom releases naturally; independent camera rotation and local effects
are not disabled. Existing 200% maximum maps to the previous maximum extra gain.

# Foreground glass shelf and retained entry, 2026-11-01 (849)

The playlist shelf now belongs to a foreground Compose layer after the captured
native background and Emily stage. Its real backdrop includes the live particles
and lyrics; it cannot sample itself. Shared StageShelfLayout projection and the
original card-foreground raster keep the existing cover, type and 3D arrangement.
Five owned rasters are prepared off the main thread only while the shelf is
visible. Full projective source mapping supports the yawed side faces; no second
GL context or duplicate playback chain is introduced. Emily geometry no longer
reserves space for the shelf, while the original shelf touch ownership is kept.

A single visual WebView may be parked in its Activity's decor owner and reused
on reentry. UI callbacks are lease-scoped; parked views release the player
listener/PCM reader, cancel gesture messages and the host RAF, and clear UI
closures. Activity destruction and parked memory pressure release the retained
view. Existing lyric/cover resources remain reusable; independent upstream
finite prewarm/release timers are not claimed to be a fully stopped JS runtime.
Cold entry displays the current real artwork until a successfully rendered,
matching cover reaches visible alpha >= 0.8, then hands off continuously. This
is a transient real-artwork handoff, not an alternate particle/lyric stage.

# Particle-only loading, 2026-11-01 (850)

The user's latest instruction replaces 849's transient still-artwork handoff.
There is no static cover overlay in the entry UI. A cold unresolved cover now
uses the original particle loading trajectory (.78 gather peak over 90ms and
420ms return) under an entry-specific owner. The winning current cover commits
at the gathered peak; entry loading emits no additional playback/track ripple.
An already prepared warm view skips this loading transaction.

Until the real current texture is available, only the main particle material
uses a private neutral one-pixel sampler table. Real global cover state, lyric
palette, shader source, particle count, audio input and camera/jump settings are
unchanged. Ownership cancellation restores the real uniform table; the neutral
texture is released at disposal. Reduced motion commits without entry tweens.
The native first-presentation callback now diagnoses a successfully rendered
visible particle frame, including the loading swirl; it no longer hides the
stage pending a still-artwork crossfade. Original 849 evidence is kept as an
intermediate installed build, not this latest scheme's Main verification.

# Actual cached sampler correction, 2026-11-01 (851)

The installed 850 build exposed a real Three r128 cache mismatch: material
uniforms had been restored in JavaScript, while the cached program still used
its temporary one-pixel loading sampler. Logical hasCover/GL0 did not establish
that the original cover particles were rendering. That failed result is kept.

851 keeps the uniform container and uniform object identities stable. A neutral
loading sample is a synchronous render-only value override; try/finally restores
the real texture/flags even on draw failure, with uniform upload requested for
the following real-cover frame. No private renderer-properties mutation is part
of the production fix. Original cover shader, particle count, depth/ripple,
lyrics, camera and audio algorithms remain unchanged. Qualification additionally
requires observing the real primary draw and the returned cover appearance.

# Paused-session and foreground restoration, 2026-11-02 (852)

The native host now resolves one visual snapshot for transport, layout, artwork
acceptance and presentation identity. A populated ExoPlayer timeline remains
authoritative. Only when that timeline is empty and playback is paused may the
host use the existing controller's confirmed current song, position and duration.
This snapshot contains no playable URL, does not advance a clock, and cannot
start or change playback. Its owner callback is cleared when the view is parked
or disposed; a mismatching or cleared session cannot supply another song's art.

The JavaScript host separately records the native request to display the scene
and the document's effective visibility. A hidden document pauses drawing while
retaining that request; returning visibility resumes only a still-requested host.
Explicit native suspension, disposal and fatal errors cannot be undone by a late
document visibility event. The original rendering, lyrics, particle count,
projection layout, camera, ripple algorithms and user parameters are preserved.

# Equivalent work reduction, 2026-11-02 (853)

SONG now memoizes the lyric virtual-prefix key against its full original inputs
and lyric generations, and delays pure glyph metrics for rows without a native
or retained transition profile. Original layout, spacing, highlight, projection
and animation formulas are unchanged. Independent lyric prewarm scheduling is
leased to the visible host: pause/park keeps builder state and caches, invalidates
old callback arms, and resumes pending work; disposal closes the local queue.

The native bridge reuses complete settings/layout JSON and canonical input
objects while retaining the exact native clock, cue calculation and seek events.
Periodic observer snapshots require an explicit subscriber. The external-audio
observer's redundant local notifications are suppressed in favor of that host
subscription; standalone Demo notifications and all DSP/PCM algorithms remain.
On-demand diagnostics and error/presentation messages are retained.

The native background renderer lazily creates unused legacy stage resources.
It preserves the original background shader, artwork sampling, tint and blend.
Only an eligible paused background whose actual presented inputs repeat exactly
after all responses settle may sleep; revisions invalidate that decision.
Emily's original pause motion, particle count, playback frame rate, texture
quality, glass effects, parameters and the existing playback chain are retained.
Operation counts and synthetic pixel comparisons do not establish device power
or thermal savings. Those results remain separately qualified by maintenance.

# Pending-resume identity hold, 2026-11-02 (854)

During online resume the existing controller may publish a pending-play intent
before ExoPlayer has a MediaItem. That intent must not erase the confirmed song
identity or saved presentation clock. The native visual snapshot now retains a
matching controller session while the actual timeline is empty and actual Exo
playback has not started, including a pending playWhenReady request. A populated
timeline remains authoritative; mismatching/cleared songs cannot supply a hold.
Transport playing, playWhenReady, state and media URLs still come from the real
native player/item. The original sampler, color, loading trajectory, alpha and
ripple algorithms are unchanged. 853 is retained as an uninstalled intermediate
build of the four work reductions; 854 includes those reductions and this hold.

# Six further work reductions, 2026-11-02 (855)

Native background consumers may request the original windowed RMS/envelope without
unused spectrum/beat work; full consumers retain the original DSP. Emily final
BeatMap results are bounded and keyed by verified content, source, decode rate and
analysis profile/version, preserving the original algorithm. PCM packets may be
joined only across exact source-clock/format/byte continuity; original protective
source copies and player clocks remain. The byte decode scratch is reused and
unconsumed state snapshots/paused-empty polls are omitted. The inner glass capture
is leased to actual consumers and waits for a fresh recording when re-enabled;
outer playback glass capture is retained. Shelf raster faces use a bounded warm
cache. The stable primary cover-color branch omits the mathematically unused
previous texture read while preserving the original transition mix and uniforms
container. Particle count, quality, playback frame rate, geometry, lyrics, glow,
refraction and motion parameters remain unchanged. Counts and software pixel
comparisons do not establish real Android battery or thermal savings.

# Verified-content cache identity correction, 2026-11-02 (856)

A real same-content revisit in 855 missed because Media3 temporarily reported an
unknown declared duration. The original analyzer uses the decoded duration, not
that estimate. Cache identity v2 therefore ignores the estimate and retains
full encoded-content SHA-256, source identity, actual decode sample rate and
original analysis profile/version. The analysis and motion algorithms are unchanged.

## 857 / 1.2.719 — source-timed rhythm routing (2026-11-02)

SONG adds a bounded rhythm router and streaming real-PCM transient estimates. Map, live and native events share the ExoPlayer media clock and per-hit camera/pulse ownership. Native low/wide/high transient estimates distinguish sustained low energy from attacks; they are not separated instrument stems. The original render quality, lyric timing, camera envelopes and 40% scale remain. Native source-timed camera attacks use their PCM media timestamp rather than bridge-arrival time; small wide/high accents feed the existing wrinkle/jitter uniforms. No second audible player, model or dependency is introduced.

## 859 / 1.2.721 — sample age, observed onsets and dense-hit identity (2026-11-02)

SONG adds a bounded Native-monotonic to JavaScript-performance clock mapping using synchronous read brackets. Transport and real PCM presentation positions carry their original sampling midpoint and uncertainty; delivery time is not presented as sampling time. Calibration stops while hidden, uses bounded retry rates, and does not create audio playback. Control ordering, seek/media ownership and position freshness are handled separately.

The real-PCM transient estimator retains its original decision frame/time and adds a causal observed power-rise estimate with bounded history and per-episode identity. The router may place discrete camera/pulse events on a validated onset; continuous bands retain their original decision clock. Confirmed distinct nearby attacks do not share the legacy70ms uncertainty group. Unidentified events retain the original conservative duplicate protection.

Original rendering quality, particle count, authored camera/stage curves, lyric cue/highlight timing, playback controls and the40-percent scale remain. No separated stems, model, dependency upgrade, synthetic beat timer or additional audible player is introduced. These are source-timing and heuristic detection estimates, not claims of exact acoustic onset, calibrated classification probability, zero end-to-end latency, every-song accuracy or measured power reduction. All upstream notices and licenses remain included.

## 860 / 1.2.722 — committed rhythm ownership and phase-safe spectral evidence (2026-11-02)

The first actual dispatch of a grouped hit commits one bounded, immutable source,
timestamp and beat snapshot for camera and whole-stage pulse. A later candidate
cannot retarget the other lane after the camera has started. Original lane
eligibility, camera/pulse envelopes, pause rearming and source epoch fences remain.

Native rhythm analysis now filters each real PCM channel before averaging power;
opposite stereo phases cannot cancel through a signed mono downmix. The existing
legacy mono analysis and audible PCM output remain unchanged. Partial source frames
retain their original byte/PTS ownership and the decoder reuses channel storage.

SONG independently implements causal harmonic/percussive spectral evidence based on
Derry FitzGerald, “Harmonic/Percussive Separation Using Median Filtering”, DAFx2010
(https://dafx10.iem.at/papers/DerryFitzGerald_DAFx10_P15.pdf). Analysis uses existing
SONG FFT code, bounded past-only time/frequency medians and soft masks with an
ambiguous residual. It does not copy librosa code or add a dependency. Analysis-only
resampling bounds the spectral rate at16kHz; one/two-channel spectra combine power.
Unknown clocks, warm-up, silence and unsupported multichannel separation fall back.

Fresh confident evidence only supplies bounded positive transient confidence and
reduces percussive leakage in the continuous low texture. It never creates/removes
an observed hit, rewrites its onset/identity, reconstructs audio, or separates real
vocal/drum/bass stems. Authored rendering/motion curves, quality, particle count,
lyrics and40-percent scale remain. CPU fixtures do not establish Android battery,
thermal, every-song beat accuracy or acoustic/display zero-latency qualification.

## 861 / 1.2.723 — continuous real-cover particle handoff (2026-11-02)

SONG changes only the real track-change cover handoff. The loading spiral retains
the old/current cover's own colour rather than injecting the fixed blue-green mist
palette. Arriving cover colour and edge/depth fields hand over with one bounded,
time-independent spatial mask. The regular rendering branch and original geometry,
particle count, lyric layout/timing, music response and playback chain remain.

Track loading follows a shared presentation-value/velocity trajectory in the host
frame loop. Cover readiness, latest identity and generation still own the single
commit and completion ripple; a late image or playback acknowledgement cannot
replay a retired track. The colour handoff completes before that completion ripple.

Redirecting an in-progress colour handoff freezes the actually displayed raw colour
and edge field using a fixed pair of small GPU targets, aligned to the unchanged
particle grid. This capture runs only on interruption, never as an additional
steady-frame pass, and does not read pixels back to the CPU in production. Targets,
material and geometry have an explicit lifecycle. A hidden cancellation silently
settles the last committed real cover without synthesizing a playback event.

Scoped software GPU/source feedback does not certify every Android physical frame,
all interruption sequences, power/thermal savings or exact Demo/Apple equivalence.
All upstream notices and licenses remain included.

## 866 / 1.2.728 — retained-scene first-frame handoff (2026-11-03)

SONG seeds the current native track before resuming a parked Emily host. A new
visible activation holds the retained WebView buffer transparent until the current song's
rendered cover or gathered loading spiral is ready, then waits for Android's
WebView visual-state acknowledgement before revealing it. Lease, song and frame
ticket ownership reject callbacks from previous attachments or replaced tracks.
The host echoes the activation epoch with its safe-draw acknowledgement. If the
confirmed UI song changes before its native resource, a fresh acknowledgement can
be requested without replaying loading, playback or ripple events.
The initial flat neutral grid is not accepted as an entry presentation.

This is host/lifecycle coordination only. The particle shaders, 33,489-particle
grid, cover colour flow, loading trajectories, camera, lyric renderer, native
audio analysis and single-player chain remain unchanged. Upstream source notices,
GPL and dependency licenses remain included. Scoped tests and encoded recordings
do not establish all-device or all-physical-frame qualification.

## 867 / 1.2.729 — bounded dynamic work without effect reduction (2026-11-03)

SONG shares the actual six Sonic frequency-window results within one analysis
frame, retaining independently owned historical frames and the original DSP
ordering. Invisible resident lyric text rows keep their continuous position and
scale recurrence while avoiding redundant settled material/state work. Full-song
text, word timing, translation, seek behaviour and native layout remain retained.
The native background samples only its contributing artwork at exact blend
endpoints, preserving the original two-texture interpolation between endpoints.
Settled native pauses use event-driven transport plus a one-second player-identity
health check; active clocks and unresolved/presentation transitions keep the
80ms cadence. This does not stop the authored paused visual RAF or create a player.

Particle count, playing frame rate, resolution, animation trajectories, genuine
audio analysis and the single playback chain remain unchanged. All upstream and
dependency licenses are retained. Scoped equivalence and Main checks are not a
measurement of battery savings, thermal behaviour or all-device qualification.

## 862 / 1.2.724 — exact interrupted-capture GL state restoration (2026-11-02)

The cover-field capture additionally preserves the actual physical viewport,
scissor box and scissor-test state through the existing Three r128 state cache,
as well as its logical renderer values. This avoids re-scaling an initially
unapplied scissor box when the Android display pixel ratio is fractional. These
small state reads occur only when a colour handoff is interrupted; no steady-frame
pass or production pixel readback is added. The861 colour, depth and motion
handoff algorithms remain unchanged.

## 869 / 1.2.731 — stable uniform input parsing reuse (2026-11-03)

The local render adapter reuses normalized cover resolution and parsed numeric
or valid hexadecimal tint colours when their primitive inputs are unchanged.
Every uniform assignment and RGB restoration still runs on each sync; mutable
and unsupported colour inputs retain the original Three r128 parsing behaviour.
No shader, particle count, resolution, frame cadence, authored transition,
camera, lyric layout or audio algorithm is changed. All upstream and dependency
licences and attribution remain retained. Scoped equivalence checks do not
establish Android power, temperature or all-device performance improvements.

## 870 / 1.2.732 — optional binary PCM and verified analysis receipts (2026-11-03)

The SONG host can transport the same native PCM batches through a feature-gated
AndroidX WebKit ArrayBuffer channel. Both transports retain the original sample
format, timing, rhythm metadata and downstream decoder/analysis, with bounded
demand, lifecycle/seek fencing and the original text fallback. The host's binary
wrapper and channel ownership are SONG adaptations; they are not an upstream
render or DSP replacement. The bundled AndroidX WebKit licence is retained here.

The optional full-track beat preparation can reuse an existing result before
transferring the audio again only after the current source/authority and a server
strong-ETag revalidation confirm an already completely read immutable resource.
Private temporary encoded files and tickets are bounded; unknown/weak/restricted
identities retain the original full-read and content-hash path. No decoded PCM,
second player, replacement analysis algorithm or guessed beat source is added.

All shader, particle count, resolution, camera, lyric layout, stage motion and
transition algorithms remain the retained effect baseline. These changes do not
establish a battery/thermal improvement percentage or every-device qualification.

## Optional SONG stage controls, 2026-12-14

This revision adds local 50 Hz control curves, instrumental onset and vocal-envelope modulation, and a visual clock for approved mixed transitions. The source changes in beatmap.js, song-runtime.js, render.js, shaders.js, lyrics.js and the rhythm integration remain part of this adaptation. The independent lab uses the same renderer. All pre-existing notices and licenses are retained.

The lightweight temporal network was trained locally on a subset of the SoundSafari/CC0-1.0-Music collection, commit 655388f987eacf6d08d73080fcc3e727f267bfde. The training manifest and the source of the embedded WebAssembly arithmetic are in tools/AutoMixLab/stage. No training recordings, user recordings or teacher-model audio weights are included in these stage assets.

## Stage tuning and independent visual controls, 2026-12-14

SONG adds song-tuning.js and adapts the camera, pose, stage motion, particle shaders, lyrics, layout, stage controls and runtime. The original gesture and beat sources feed separate forward and lateral controls. Local visual auditions have no playback transport. Lyrics reuse motion parameters across rows, batch initial preparation and fit the native bilingual layout. Section and instrument responses may be selected separately. Retained GPL-3.0-only sources and notices remain applicable.
