/* SONG — lyric documents follow the audible Media3 item, including nonzero incoming cues. */
(function (host) {
  'use strict';
  let key = '', latest = null, applied = null;
  let revision, generation, mixed = false, tracking = false, lastSeconds = -1;
  let fade = 1, target = 1, reveal = 1;

  function smooth(x) {
    x = Math.max(0, Math.min(1, x));
    return x * x * (3 - 2 * x);
  }
  function matches(mediaKey) {
    return !!applied && key === mediaKey && applied.key === key;
  }
  function sync() {
    // Either the document or the clock can arrive first. A pending B packet
    // leaves A alone. A new B clock must never seek through A's lyric rows.
    const packet = key && latest && latest.key === key ? latest : null;
    if (packet === applied || (!packet && matches(key))) return;
    const doc = packet && packet.document;
    if (doc && Array.isArray(doc.lines) && doc.lines.some(line => line.text && line.text.trim())) {
      if (!matches(key) && mixed) reveal = 0;
      host.EmilyLyrics.setLyrics(doc, 'json');
      applied = packet;
    } else if (applied) {
      if (host.SongTuning && host.SongTuning.preview.kind === 'lyric') host.SongTuning.clear();
      host.EmilyLyrics.clear();
      applied = null;
    }
  }
  function lyrics(packet) {
    latest = packet;
    sync();
  }
  function transport(snapshot) {
    const changed = key !== snapshot.key;
    const reset = changed || revision !== snapshot.seekRevision || generation !== snapshot.generation;
    key = snapshot.key || '';
    revision = snapshot.seekRevision;
    generation = snapshot.generation;
    const mix = snapshot.visualMix;
    mixed = !!(mix && key && mix.from !== mix.to &&
      (key === mix.to || (key === mix.from && mix.progress > 0 && mix.splitMs > 0)) &&
      Number.isFinite(mix.progress) && Number.isFinite(mix.lengthMs) &&
      mix.splitMs >= 0 && mix.splitMs < mix.lengthMs);
    tracking = mixed && snapshot.playing;
    if (reset || !tracking) lastSeconds = -1;
    target = 1;
    if (mixed) {
      // The split belongs to the rendered bridge. B's lyric clock can already
      // be many seconds into the song here. Never use that cue as a mix time.
      const incoming = key === mix.to;
      const side = incoming ? mix.lengthMs - mix.splitMs : mix.splitMs;
      const distance = (mix.progress * mix.lengthMs - mix.splitMs) * (incoming ? 1 : -1);
      const width = Math.min(incoming ? 580 : 820, side * .55);
      target = smooth((distance - Math.min(60, side * .04)) / width);
    }
    if (reset) fade = target;
    if (changed) reveal = 1;
    sync();
  }
  function seconds(value) {
    if (!tracking) return value;
    // Between samples the external clock extrapolates at player speed. The
    // tempo ramp can then correct a few ms backwards across a word boundary.
    if (value < lastSeconds && lastSeconds - value < .12) return lastSeconds;
    lastSeconds = value;
    return value;
  }
  function opacity(dt) {
    const step = Math.max(0, Math.min(.05, dt));
    if (!applied) return 0;
    if (fade !== target) {
      fade += (target - fade) * (1 - Math.exp(-step * 28));
      if (Math.abs(target - fade) < .001) fade = target;
    }
    // A late incoming document still gets a local reveal after the bridge
    // has advanced. Existing per-line transitions keep their own timing.
    reveal = Math.min(1, reveal + step / .32);
    return fade * smooth(reveal);
  }
  host.SongLyricHandoff = { lyrics, transport, matches, seconds, opacity };
})(window);
