/* SONG — two current Emily rows driven by the audible bridge. No secondary
 * lyrics document, audio player, drawing surface or independent frame loop. */
(function (host) {
  'use strict';
  const lanes = [{ name: 'from' }, { name: 'to' }];
  let mix = null, phase = 0, playing = false, speed = 1;

  function smooth(t) {
    t = Math.max(0, Math.min(1, t));
    return t * t * (3 - 2 * t);
  }
  function valid(side) {
    return side && side.layout && side.line && typeof side.line.text === 'string' &&
      side.line.text.trim() && Number.isFinite(side.positionMs);
  }
  function transport(snapshot) {
    const next = snapshot && snapshot.visualMix;
    const pair = next && next.duet;
    if (!pair || next.from === next.to || (snapshot.key !== next.from && snapshot.key !== next.to) ||
        !valid(pair.from) || !valid(pair.to)) {
      mix = null;
      return;
    }
    if (lanes[0].key && (next.from !== lanes[0].key || next.to !== lanes[1].key)) dispose();
    mix = next;
    playing = !!snapshot.playing;
    speed = snapshot.playbackSpeed > 0 ? snapshot.playbackSpeed : 1;
    for (const lane of lanes) {
      const side = pair[lane.name];
      lane.key = next[lane.name];
      lane.side = side;
      lane.elapsed = 0;
    }
  }
  function release(cue) {
    if (!cue) return;
    if (cue.build) cancelCooperativeLyricMeshBuild(cue.build);
    if (cue.mesh) disposeLyricMesh(cue.mesh);
  }
  function dispose() {
    for (const lane of lanes) {
      release(lane.pending);
      release(lane.live);
      release(lane.tail);
      lane.pending = lane.live = lane.tail = lane.side = lane.key = null;
    }
    phase = 0;
    mix = null;
  }

  // Emily's three material factories capture their uniform object by reference.
  // Scope these synchronous builder slices only; existing solo materials retain
  // the original uniform, including when the active Media3 item changes.
  function withVoice(cue, action) {
    const palette = stageLyrics.palette, fade = emilyLyricHandoffOpacity;
    try {
      stageLyrics.palette = cue.palette;
      emilyLyricHandoffOpacity = cue.fade;
      return action();
    } finally {
      stageLyrics.palette = palette;
      emilyLyricHandoffOpacity = fade;
    }
  }
  function same(cue, line) {
    return cue && cue.source.t === line.t && cue.source.text === line.text &&
      cue.source.translation === line.translation && cue.mode === fx.lyricDisplayMode &&
      cue.translationMode === fx.lyricTranslationMode;
  }
  function create(lane, source) {
    // Import exactly as the active document would, including zero-duration
    // words, provider character ranges and inferred line durations.
    const line = host.EmilyLyrics.parse([source], 'json').lines[0];
    const entry = { text: line.text, role: 'current', alpha: 1, scale: 1,
      translation: line.translation, lineIndex: 0, virtualIndex: 0 };
    const rows = applyLyricTranslationModeToEntries([entry], 0);
    const payload = { mode: fx.lyricDisplayMode, entries: rows.entries, activeLine: 0, trackIndex: 0 };
    const palette = host.SongDuetPalette && SongDuetPalette.get(lane.key) || stageLyrics.palette;
    const cue = { source, line, palette, mode: fx.lyricDisplayMode, translationMode: fx.lyricTranslationMode,
      fade: { value: 0 }, blend: 0, layout: lane.side.layout };
    cue.build = withVoice(cue, () => beginCooperativeLyricMeshBuild(payload));
    return cue;
  }
  function advance(lane) {
    const cue = lane.pending;
    withVoice(cue, () => {
      // Share the existing cooperative builder, including the exact masks,
      // readability layer, glow texture and animated word shader.
      // Keep per-lane slice tight (1.1 ms) so 2 duet lanes never blow a 120 Hz cover handoff frame.
      const start = stageLyricNowMs();
      let remaining = 1.1;
      do {
        if (stepCooperativeLyricMeshBuild(cue.build, 4, remaining)) {
          const mesh = finishCooperativeLyricMeshBuild(cue.build);
          cue.build = null;
          if (!mesh) { lane.pending = null; return; }
          cue.mesh = mesh;
          mesh.userData.duet = true;
          for (const row of mesh.userData.lyric.rowLayers) row.songDuet = true;
          resetPreparedStageLyricMesh(mesh, mesh.userData.payload, lane.live ? 1 : 0);
          primeLyricMeshOpacity(mesh, lane.live ? .34 : .24);
          stageLyrics.group.add(mesh);
          return;
        }
        remaining = 1.1 - (stageLyricNowMs() - start);
      } while (remaining > 0);
    });
  }
  function ready(cue) {
    return cue && cue.mesh && cue.mesh.userData.lyric.rowLayers.every(row => row.renderLineUploaded);
  }
  function prepare(lane, dt) {
    const line = lane.side.line;
    if (lane.pending && !same(lane.pending, line)) {
      release(lane.pending);
      lane.pending = null;
    }
    if (!same(lane.live, line) && !lane.pending) lane.pending = create(lane, line);
    if (lane.pending && lane.pending.build) advance(lane);
    if (ready(lane.pending)) {
      release(lane.tail);
      lane.tail = lane.live;
      if (lane.tail) {
        const old = lane.tail.mesh.userData;
        old.state = 'out';
        old.exitDirection = 1;
        old.age = 0;
      }
      lane.live = lane.pending;
      lane.pending = null;
      lane.live.blend = lane.tail ? 0 : 1;
    }
    const cue = lane.pending || lane.live;
    if (!cue || !cue.mesh) return;
    cue.layout = lane.side.layout;
    const palette = host.SongDuetPalette && SongDuetPalette.get(lane.key);
    if (palette && palette !== cue.palette) {
      cue.palette = palette;
      withVoice(cue, () => applyLyricPaletteToMesh(cue.mesh));
    }
    // The host supplies two independently corrected source positions. Never
    // read a word time from the other song or apply the user's offset twice.
    const now = lane.side.positionMs / 1000 + lane.elapsed * speed;
    lane.elapsed = playing ? Math.min(.25, lane.elapsed + dt) : 0;
    const next = { t: cue.line.t + (cue.line.duration || 4.8) };
    updateLyricMeshProgress(cue.mesh, getLyricLineProgress(cue.line, next, now),
      { nativeKaraoke: lyricLineHasNativeKaraoke(cue.line) });
  }
  function step(dt) {
    if (!mix && !lanes[0].key) return;
    if (!fx.particleLyrics || !stageLyrics.group) { dispose(); return; }
    dt = Math.max(0, Math.min(.05, Number(dt) || 0));
    if (mix) {
      for (const lane of lanes) prepare(lane, dt);
      // Keep the solo visible until both sets of glyphs have reached WebGL.
      if (lanes[0].live && lanes[1].live) phase = Math.min(1, phase + dt / .22);
    } else {
      phase = Math.max(0, phase - dt / .21);
      if (!phase) { dispose(); return; }
    }
    const alpha = smooth((phase - .16) / .84);
    for (const lane of lanes) {
      if (!lane.live) continue;
      lane.live.blend = Math.min(1, lane.live.blend + dt / .19);
      const blend = smooth(lane.live.blend);
      lane.live.fade.value = alpha * blend;
      if (lane.tail) {
        lane.tail.fade.value = alpha * (1 - blend);
        if (blend >= 1) { release(lane.tail); lane.tail = null; }
      }
    }
  }
  function tickMeshes(tickMesh) {
    if (!lanes[0].key) return;
    for (const lane of lanes) {
      for (const cue of [lane.pending, lane.live, lane.tail]) {
        if (!cue || !cue.mesh) continue;
        if (cue.mesh.parent !== stageLyrics.group) stageLyrics.group.add(cue.mesh);
        withVoice(cue, () => tickMesh(cue.mesh, cue !== lane.tail));
      }
    }
  }
  function forEachMesh(visit) {
    for (const lane of lanes) {
      if (lane.tail) visit(lane.tail.mesh, lane.tail.layout, lane.name);
      if (lane.live) visit(lane.live.mesh, lane.live.layout, lane.name);
    }
  }
  host.SongDuet = { transport, step, tickMeshes, forEachMesh, dispose, opacity: () => smooth(phase / .77) };
})(window);
