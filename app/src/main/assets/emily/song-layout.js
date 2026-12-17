/* SONG 839 layout host for EmilyCoverDemo 0.3.2, 2026-11-01. GPL-3.0-only.
 * Host-only projection and neutral text-container adaptation. The original
 * particle/lyric builders, shaders, camera, gestures and motion are unchanged.
 * 842: native visual-line geometry crops retain the source texture UV and real
 * karaoke progress. Derived materials adapt only backface crop coordinates.
 * 2026-11-04: reuse validated row metrics and static wrap signatures/workspaces.
 */
(function () {
  'use strict';
  var LOGICAL_WIDTH = 768, REST_DISTANCE = 6.6, REST_TILT = 0, REST_FOV = 45;
  var REST_CURRENT_Y = .20, REST_CURRENT_Z = 1.48, REST_CURRENT_SCALE = 1.015;
  var COVER_HALF_NDC = 2.4 / (REST_DISTANCE * Math.tan(REST_FOV * Math.PI / 360));
  var layout = null, layoutText = '', width = 0, height = 0, mapping = null, reference = null;
  var projectionBase = new Float64Array(16), projectionApplied = new Float64Array(16), inverseBase = new Float64Array(16);
  var projectionCamera = null, projectionSaved = false, inverseSaved = false;
  var transforms = [], rowMap = Object.create(null), calibrationCache = Object.create(null);
  var transformRecords = new WeakMap(), rowCalibrations = new WeakMap();
  var glyphMetricsByMesh = new WeakMap();
  var windowProfiles = new WeakMap();
  var visualLayers = new Set(), visualLayerBySource = new WeakMap(), visualVisibility = [];
  var visualRoot = null, visualScene = null, visualFrame = 0, measureContext = null;
  var visualRangesByRow = new WeakMap();
  var visualStats = { layers: 0, planes: 0, ellipsisOmitted: 0, failures: 0 };
  var optimizedVisualStats = visualStats, diagnosticBaselineFrame = false;
  var lastState = { enabled: false, rows: [] };
  // Rendering records values each frame; only an explicit state read materializes
  // a public snapshot. Published arrays/stat objects never alias reusable workspaces.
  var diagnosticRows = [], frameDiagnosticRows = diagnosticRows, spareDiagnosticRows = [];
  var diagnostic = { enabled: false, viewport: null, activeIndex: -1, rootScale: 1,
    offsetX: 0, offsetY: 0, offsetZ: 0, readWindow: false,
    layers: 0, planes: 0, ellipsisOmitted: 0, failures: 0 };
  var unitCalibration = { scale: 1, offset: new THREE.Vector3() };
  var continuityByObject = new WeakMap(), continuityGeometry = '', nativeProfileByRow = new WeakMap();
  var continuityTarget = new THREE.Vector3(), continuityScale = new THREE.Vector3();
  var continuityLocal = new THREE.Vector3(), continuityQuaternion = new THREE.Quaternion();
  var continuityAxes = ['x', 'y', 'z'];
  var oldCount = typeof lyricDisplayLineCountForMode === 'function' ? lyricDisplayLineCountForMode : null;
  var oldOffsets = typeof lyricDisplayOffsetsForMode === 'function' ? lyricDisplayOffsetsForMode : null;
  var oldQueuePointer = typeof queueParticlePointerFrame === 'function' ? queueParticlePointerFrame : null;
  var oldViewportFit = typeof lyricRowLiveViewportScale === 'function' ? lyricRowLiveViewportScale : null;
  var oldResidentTransformSnapshot = typeof stageLyricResidentTransformSnapshot === 'function' ? stageLyricResidentTransformSnapshot : null;

  // Resident builds can finish between rendered frames. Their new effect layers
  // copy the existing primary mesh, which must be in the original lyric basis,
  // not this host's temporarily applied size/position (otherwise scale is fitted twice).
  if (oldResidentTransformSnapshot) stageLyricResidentTransformSnapshot = function () {
    if (window.EmilyStageMotion && EmilyStageMotion.restore) EmilyStageMotion.restore();
    restore();
    return oldResidentTransformSnapshot.apply(this, arguments);
  };

  function finite(v, fallback) { v = Number(v); return isFinite(v) ? v : fallback; }
  function near(a, b) { return Math.abs(a - b) <= 1e-9 * (1 + Math.abs(b)); }
  function available() { return !!(layout && mapping && typeof THREE !== 'undefined' && typeof camera !== 'undefined' && camera); }
  function profile(mode) { return !!layout && String(mode || (typeof fx !== 'undefined' && fx.lyricDisplayMode) || 'cinema') === 'cinema'; }
  function disableDiagnosticState() {
    diagnostic.enabled = false;
    // A baseline frame's rows belong to its published snapshot, not our pool.
    diagnosticRows = null;
    frameDiagnosticRows.length = spareDiagnosticRows.length = 0;
    var bench = window.__songJsEquivalenceBench;
    if (bench && bench.baseline === true) {
      lastState = { enabled: false, rows: [] };
      bench.snapshotBuilds++;
    } else lastState = null;
  }
  function diagnosticState() {
    if (lastState) return lastState;
    var bench = window.__songJsEquivalenceBench;
    if (bench) bench.snapshotBuilds++;
    if (!diagnostic.enabled) return (lastState = { enabled: false, rows: [] });
    return (lastState = { enabled: true, viewport: diagnostic.viewport,
      nativeActiveIndex: diagnostic.activeIndex, rootScale: diagnostic.rootScale,
      rootOffset: { x: diagnostic.offsetX, y: diagnostic.offsetY, z: diagnostic.offsetZ },
      readWindow: diagnostic.readWindow ? [-1, 0, 1, 2, 3, 4, 5] : null,
      rows: diagnosticRows.slice(), visualWrap: { layers: diagnostic.layers, planes: diagnostic.planes,
        ellipsisOmitted: diagnostic.ellipsisOmitted, failures: diagnostic.failures } });
  }
  // Latest SONG layout overrides the default read window only. Explicit single,
  // dual, triple and custom choices retain the complete original functions.
  var SONG_CINEMA_OFFSETS = [-1, 0, 1, 2, 3, 4, 5];
  if (oldCount) lyricDisplayLineCountForMode = function (mode) { return profile(mode) ? 7 : oldCount(mode); };
  if (oldOffsets) lyricDisplayOffsetsForMode = function (mode) { return profile(mode) ? SONG_CINEMA_OFFSETS : oldOffsets(mode); };
  if (oldViewportFit) lyricRowLiveViewportScale = function (row, intendedScale) {
    var line = row && (row.isTranslation ? finite(row.parentIndex, row.lineIndex) : row.lineIndex);
    if (layout && (row && row.songDuet || rowMap[String(line)])) {
      // Native measured em/wrap owns the available width; fitting the canonical
      // pre-layout viewport again would shrink the same source glyphs twice.
      row.viewportFitScale = 1; return 1;
    }
    return oldViewportFit(row, intendedScale);
  };
  // Original gesture deltas/spin retain physical client coordinates. Only the
  // queued ray/parallax input crosses from this host's viewport back into the
  // canonical projection restored before the original gesture frame step.
  if (oldQueuePointer) queueParticlePointerFrame = function (clientX, clientY) {
    if (!mapping || !layout) return oldQueuePointer.call(this, clientX, clientY);
    var vw = Math.max(1, finite(window.innerWidth, width || 1));
    var vh = Math.max(1, finite(window.innerHeight, height || 1));
    var nx = ((clientX / vw) * 2 - 1 - mapping.offsetX) / mapping.scaleX;
    var ny = (1 - (clientY / vh) * 2 - mapping.offsetY) / mapping.scaleY;
    return oldQueuePointer.call(this, (nx + 1) * vw * .5, (1 - ny) * vh * .5);
  };

  function sameMatrix(matrix, snapshot) {
    if (!matrix || !matrix.elements) return false;
    for (var i = 0; i < 16; i++) if (!near(matrix.elements[i], snapshot[i])) return false;
    return true;
  }
  function remember(object) {
    if (!object || !object.position || !object.scale) return null;
    var record = transformRecords.get(object);
    if (!record) {
      record = { object: object, position: object.position.clone(), scale: object.scale.clone(),
        appliedPosition: object.position.clone(), appliedScale: object.scale.clone() };
      transformRecords.set(object, record);
    }
    record.position.copy(object.position); record.scale.copy(object.scale);
    transforms.push(record); return record;
  }
  function seal(record) { record.appliedPosition.copy(record.object.position); record.appliedScale.copy(record.object.scale); }
  function sameVector(a, b) { return b && near(a.x, b.x) && near(a.y, b.y) && near(a.z, b.z); }
  function restore() {
    restoreVisuals();
    if (projectionSaved && projectionCamera && sameMatrix(projectionCamera.projectionMatrix, projectionApplied)) {
      projectionCamera.projectionMatrix.fromArray(projectionBase);
      if (inverseSaved && projectionCamera.projectionMatrixInverse) projectionCamera.projectionMatrixInverse.fromArray(inverseBase);
    }
    projectionSaved = false; projectionCamera = null; inverseSaved = false;
    // Reverse order allows the root container and its authored children to
    // resume from their own previous-frame state, without accumulated scaling.
    for (var i = transforms.length - 1; i >= 0; i--) {
      var r = transforms[i], o = r.object;
      if (sameVector(o.position, r.appliedPosition)) o.position.copy(r.position);
      if (sameVector(o.scale, r.appliedScale)) o.scale.copy(r.scale);
    }
    transforms.length = 0;
    prepareWindow();
  }
  function restoreVisuals() {
    for (var i = 0; i < visualVisibility.length; i++) {
      var item = visualVisibility[i];
      item.source.visible = item.visible;
    }
    visualVisibility.length = 0;
    visualLayers.forEach(function (record) { record.clones.forEach(function (mesh) { mesh.visible = false; }); });
  }
  function disposeVisualLayer(record) {
    record.clones.forEach(function (mesh) {
      if (mesh.parent) mesh.parent.remove(mesh);
      mesh.geometry.dispose(); mesh.material.dispose();
      // Uniform objects and texture values belong to the unchanged source.
    });
    visualLayers.delete(record); visualLayerBySource.delete(record.source);
  }
  function sweepVisuals(all) {
    visualLayers.forEach(function (record) { if (all || record.seen !== visualFrame) disposeVisualLayer(record); });
    if (all && visualRoot) {
      if (visualRoot.parent) visualRoot.parent.remove(visualRoot);
      visualRoot = null; visualScene = null;
    }
  }
  function prepareWindowMesh(mesh) {
    var data = mesh && mesh.userData && mesh.userData.lyric;
    if (!data || !Array.isArray(data.rowLayers)) return;
    var saved = windowProfiles.get(data);
    if (!profile(data.displayMode || (typeof fx !== 'undefined' && fx.lyricDisplayMode))) {
      if (saved && near(data.trackVisibleRadius, saved.applied)) data.trackVisibleRadius = saved.original;
      windowProfiles.delete(data); return;
    }
    var active = finite(data.trackPresentationLineIndex, finite(data.trackTargetLineIndex, layout.activeIndex));
    var center = typeof lyricPrimaryVirtualIndex === 'function' ? lyricPrimaryVirtualIndex(active) : active;
    var radius = finite(data.trackVisibleRadius, 3);
    var rows = data.rowLayers;
    for (var i = 0; i < rows.length; i++) {
      var row = rows[i];
      var line = row.isTranslation ? finite(row.parentIndex, -1) : finite(row.lineIndex, -1);
      if (line >= active - 1 && line <= active + 5)
        radius = Math.max(radius, Math.abs(finite(row.virtualIndex, line) - center) + .10);
    }
    if (!saved) saved = { original: data.trackVisibleRadius, applied: radius };
    saved.applied = radius; windowProfiles.set(data, saved); data.trackVisibleRadius = radius;
  }
  function prepareWindow() {
    if (typeof stageLyrics === 'undefined' || !stageLyrics) return;
    if (stageLyrics.current) prepareWindowMesh(stageLyrics.current);
    var outgoing = stageLyrics.outgoing;
    if (outgoing && outgoing.length) {
      for (var i = 0; i < outgoing.length; i++) prepareWindowMesh(outgoing[i]);
    }
  }
  function projectionMap(matrix, sx, sy, ox, oy) {
    var e = matrix.elements;
    for (var c = 0; c < 4; c++) {
      var at = c * 4, x = e[at], y = e[at + 1], w = e[at + 3];
      e[at] = x * sx + w * ox;
      e[at + 1] = y * sy + w * oy;
    }
  }
  function updateReference() {
    if (!mapping || typeof THREE === 'undefined') return;
    reference = new THREE.PerspectiveCamera(REST_FOV, 1, .1, 100);
    reference.position.set(0, REST_DISTANCE * Math.sin(REST_TILT), REST_DISTANCE * Math.cos(REST_TILT));
    reference.lookAt(0, 0, 0); reference.updateMatrixWorld(true);
    projectionMap(reference.projectionMatrix, mapping.scaleX, mapping.scaleY, mapping.offsetX, mapping.offsetY);
    reference.projectionMatrixInverse.copy(reference.projectionMatrix).invert();
  }
  function configure(value) {
    // Slider changes carry a fresh copy of the same native layout. Preserve the
    // calibrated glyphs and projection while dragging. Use all row data so a
    // new cue, translation or type size is never confused with the previous one.
    var serialized = value ? JSON.stringify(value) : '';
    if (mapping && layout && serialized === layoutText) return;
    layoutText = '';
    if (window.EmilyStageMotion && EmilyStageMotion.restore) EmilyStageMotion.restore();
    restore();
    layout = value && finite(value.viewportWidth, 0) > 0 && finite(value.viewportHeight, 0) > 0 ? value : null;
    var geometry = layout ? [layout.viewportWidth, layout.viewportHeight, layout.coverCenterX,
      layout.coverCenterY, layout.coverSide, layout.lyricBottom].join(':') : '';
    if (geometry !== continuityGeometry) {
      continuityGeometry = geometry; continuityByObject = new WeakMap(); nativeProfileByRow = new WeakMap();
    }
    rowMap = Object.create(null); calibrationCache = Object.create(null); rowCalibrations = new WeakMap();
    if (layout) (layout.rows || []).forEach(function (row) { rowMap[String(row.lineIndex)] = row; });
    prepareWindow();
    resize();
    layoutText = serialized;
  }
  function resize() {
    if (typeof renderer === 'undefined' || !renderer || typeof camera === 'undefined' || !camera) return;
    var container = typeof emilyContainer !== 'undefined' && emilyContainer;
    var w = Math.max(1, finite(container && container.clientWidth, finite(window.innerWidth, 1)));
    var h = Math.max(1, finite(container && container.clientHeight, finite(window.innerHeight, 1)));
    width = w; height = h;
    var canvas = renderer.domElement;
    var logicalHeight = LOGICAL_WIDTH * h / w;
    if (canvas.style.width !== w + 'px' || canvas.style.height !== h + 'px' || canvas.style.left !== '0px' || canvas.style.top !== '0px') {
      renderer.setSize(LOGICAL_WIDTH, logicalHeight, false);
      canvas.style.position = 'absolute'; canvas.style.width = w + 'px'; canvas.style.height = h + 'px';
      canvas.style.left = '0px'; canvas.style.top = '0px';
    }
    if (camera.aspect !== 1) { camera.aspect = 1; camera.updateProjectionMatrix(); }
    if (!layout) { mapping = null; canvas.style.clipPath = ''; disableDiagnosticState(); return; }
    var rx = w / Number(layout.viewportWidth), ry = h / Number(layout.viewportHeight);
    var side = Math.max(1, finite(layout.coverSide, w) * rx);
    var cx = finite(layout.coverCenterX, Number(layout.viewportWidth) * .5) * rx;
    var cy = finite(layout.coverCenterY, Number(layout.viewportHeight) * .5) * ry;
    var sx = side / (COVER_HALF_NDC * w);
    mapping = { width: w, height: h, logicalWidth: LOGICAL_WIDTH, logicalHeight: logicalHeight,
      ratioX: rx, ratioY: ry, coverSide: side, coverCenterX: cx, coverCenterY: cy,
      scaleX: sx, scaleY: sx * w / h, offsetX: 2 * cx / w - 1, offsetY: 1 - 2 * cy / h };
    var bottom = Math.max(0, Math.min(h, finite(layout.lyricBottom, Number(layout.viewportHeight)) * ry));
    // Preserve the full projection viewport. CSS clips output before native
    // shelf/player layers; no scissor clear or stale framebuffer strip is used.
    canvas.style.clipPath = 'inset(0px 0px ' + Math.max(0, h - bottom) + 'px 0px)';
    updateReference();
  }
  function glyphMetrics(row, data) {
    var mesh = row && row.mesh || data && data.activeRowMesh;
    var mask = row && row.lineMask || data && (data.activeMask || data.mask);
    if (!mesh || !mask) return null;
    var geo = mesh.geometry && mesh.geometry.parameters || {};
    var raster = Math.max(.001, finite(mask.rasterScale, 1));
    var logicalH = Math.max(1, finite(mask.logicalHeight, finite(mask.height, 384) / raster));
    var logicalFont = Math.max(1, finite(mask.logicalFontSize, finite(mask.fontSize, 128) / raster));
    var entry = mask.entries && mask.entries[0] || {};
    var entryScale = finite(entry.scale, 1) || 1;
    var font = logicalFont * entryScale;
    var baseline = finite(mask.logicalLineY0, finite(mask.lineY0, logicalH * .5 + logicalFont * .36) / raster);
    var lineHeight = finite(mask.logicalLineHeight, finite(mask.lineHeight, logicalFont) / raster);
    baseline += finite(entry.lineOffset, 0) * lineHeight;
    var planeH = Math.max(.001, finite(geo.height, row && row.lineWorldH || data && data.worldH || .72));
    var em = planeH * font / logicalH, centerY = planeH * (.5 - (baseline - font * .36) / logicalH);
    var cached = glyphMetricsByMesh.get(mesh);
    if (cached && cached.mask === mask && cached.em === em && cached.centerY === centerY &&
        cached.logicalFontSize === logicalFont && cached.entryScale === entryScale && cached.planeHeight === planeH) return cached;
    var result = { mesh: mesh, mask: mask, em: em, centerY: centerY,
      logicalFontSize: logicalFont, entryScale: entryScale, planeHeight: planeH };
    glyphMetricsByMesh.set(mesh, result); return result;
  }
  function project(world) { return world.clone().project(reference); }
  function px(point) { return { x: (point.x + 1) * width * .5, y: (1 - point.y) * height * .5 }; }
  function fontPixels(anchor, em) {
    var a = px(project(anchor.clone().add(new THREE.Vector3(0, em * .5, 0))));
    var b = px(project(anchor.clone().add(new THREE.Vector3(0, -em * .5, 0))));
    return Math.hypot(a.x - b.x, a.y - b.y);
  }
  function worldAtPixel(x, y, depth) { return new THREE.Vector3(x / width * 2 - 1, 1 - y / height * 2, depth).unproject(reference); }
  function activeRow(data) {
    var rows = data && data.rowLayers || [], wanted = finite(layout && layout.activeIndex, -1), fallback = null;
    for (var i = 0; i < rows.length; i++) {
      if (!rows[i].isPrimary) continue;
      if (Number(rows[i].lineIndex) === wanted) return rows[i];
      if (rows[i].isActive) fallback = rows[i];
    }
    return fallback || rows.filter(function (r) { return r.isPrimary; })[0] || null;
  }
  function rootCalibration(metric) {
    var active = rowMap[String(layout.activeIndex)] || {};
    var target = finite(active.primaryFontPx, finite(layout.lyricFontPx, 0)) * mapping.ratioY;
    if (!(target > 0) || !metric) return diagnosticBaselineFrame ? { scale: 1, offset: new THREE.Vector3() } : unitCalibration;
    var key = [metric.em, metric.centerY, target, mapping.scaleX, mapping.scaleY, mapping.offsetX, mapping.offsetY,
      active.primaryCenterX, active.primaryCenterY].join(':');
    if (calibrationCache[key]) return calibrationCache[key];
    var local = new THREE.Vector3(0, REST_CURRENT_Y + metric.centerY * REST_CURRENT_SCALE,
      REST_CURRENT_Z + .055 * REST_CURRENT_SCALE);
    var lo = .03, hi = 3;
    for (var i = 0; i < 24; i++) {
      var mid = (lo + hi) * .5;
      if (fontPixels(local.clone().multiplyScalar(mid), metric.em * REST_CURRENT_SCALE * mid) < target) lo = mid;
      else hi = mid;
    }
    var scale = (lo + hi) * .5, anchor = local.multiplyScalar(scale);
    var center = project(anchor);
    var tx = finite(active.primaryCenterX, finite(layout.lyricCenterX, layout.coverCenterX)) * mapping.ratioX;
    var ty = finite(active.primaryCenterY, finite(layout.lyricCenterY, layout.coverCenterY)) * mapping.ratioY;
    var result = { scale: scale, offset: worldAtPixel(tx, ty, center.z).sub(anchor), anchorY: anchor.y };
    calibrationCache[key] = result;
    return result;
  }
  function rowRest(row, data, duet) {
    // Native anchors and the neutral row basis must describe the same packet.
    // The lyric presentation can lead it by 50ms; subtracting that newer row's
    // basis from older native anchors first pushes the whole track backwards.
    var targetLine = duet ? 0 : finite(layout.activeIndex, finite(data.trackPresentationLineIndex, data.trackTargetLineIndex));
    var activeVirtual = typeof lyricPrimaryVirtualIndex === 'function' ? lyricPrimaryVirtualIndex(targetLine) : targetLine;
    var virtual = finite(row.virtualIndex, finite(row.lineIndex, 0));
    var delta = virtual - activeVirtual, abs = Math.min(5.5, Math.abs(delta));
    var lineStep = finite(data.lineWorldStep, .48), y = -delta * lineStep;
    var parentLine = finite(row.parentIndex, finite(row.lineIndex, -1));
    var focused = row.isPrimary ? Number(row.lineIndex) === targetLine : parentLine === targetLine;
    if (row.isTranslation && typeof lyricTranslationAnchoredY === 'function')
      y = lyricTranslationAnchoredY(row, 0, activeVirtual, lineStep, finite(data.translationLineStepWorld, lineStep), activeVirtual, 0, focused, !!data.usesTrack);
    var scale = Math.max(.84, Math.min(1.02, 1 - (focused ? 0 : abs) * .026));
    if (row.isTranslation) scale *= Math.max(.72, Math.min(1.34, finite(row.fontScale, 1))) * (focused ? 1.16 : 1);
    return { position: new THREE.Vector3(0, y, .055 - (focused ? 0 : Math.pow(abs, 1.06) * .145) + (row.isTranslation && focused ? .065 : 0)), scale: scale };
  }
  // Native row geometry and the original lyric presentation cross line boundaries
  // on independent clocks. Their integer calibration changes must not teleport an
  // already visible source mesh. Correct only that host-basis discontinuity; the
  // original track scroll, opacity, karaoke cue and shader uniforms advance now.
  function settleContinuityVector(offset, velocity, dt) {
    var rate = 42, decay = Math.exp(-rate * dt);
    for (var i = 0; i < continuityAxes.length; i++) {
      var axis = continuityAxes[i], x = offset[axis], v = velocity[axis], carried = v + rate * x;
      offset[axis] = (x + carried * dt) * decay;
      velocity[axis] = (v - rate * carried * dt) * decay;
      if (Math.abs(offset[axis]) < 1e-7 && Math.abs(velocity[axis]) < 1e-6) offset[axis] = velocity[axis] = 0;
    }
  }
  function carryRowTransform(object, key) {
    object.updateWorldMatrix(true, false);
    object.matrixWorld.decompose(continuityTarget, continuityQuaternion, continuityScale);
    var now = performance.now(), state = continuityByObject.get(object);
    if (!state) {
      state = { key: key, at: now, shown: continuityTarget.clone(), shownScale: continuityScale.clone(),
        offset: new THREE.Vector3(), velocity: new THREE.Vector3(),
        scaleOffset: new THREE.Vector3(), scaleVelocity: new THREE.Vector3() };
      continuityByObject.set(object, state); return;
    }
    var dt = Math.max(0, Math.min(.05, (now - state.at) / 1000));
    if (state.key === key && state.offset.lengthSq() === 0 && state.velocity.lengthSq() === 0 &&
        state.scaleOffset.lengthSq() === 0 && state.scaleVelocity.lengthSq() === 0) {
      state.shown.copy(continuityTarget); state.shownScale.copy(continuityScale); state.at = now; return;
    }
    if (state.key !== key) {
      // Carry the current displayed pose and the correction's existing velocity,
      // including when another native/presentation update interrupts the response.
      state.offset.copy(state.shown).sub(continuityTarget);
      state.scaleOffset.copy(state.shownScale).sub(continuityScale);
      state.key = key;
    }
    // A short critically damped seam correction (~110ms to 95%), with no delayed
    // active index or independent lyric timer. Steady native anchors remain exact.
    settleContinuityVector(state.offset, state.velocity, dt);
    settleContinuityVector(state.scaleOffset, state.scaleVelocity, dt);
    state.shown.copy(continuityTarget).add(state.offset);
    state.shownScale.copy(continuityScale).add(state.scaleOffset);
    continuityLocal.copy(state.shown);
    if (object.parent) object.parent.worldToLocal(continuityLocal);
    object.position.copy(continuityLocal);
    object.scale.x *= Math.max(.001, state.shownScale.x) / Math.max(.001, continuityScale.x);
    object.scale.y *= Math.max(.001, state.shownScale.y) / Math.max(.001, continuityScale.y);
    object.scale.z *= Math.max(.001, state.shownScale.z) / Math.max(.001, continuityScale.z);
    state.at = now;
  }
  // A stale span (e.g. a provider's original whitespace versus the texture's
  // collapsed spaces) must not expose the uncropped source. Keep the measured
  // baselines and choose cuts on the displayed text, once per changed signature.
  function recoverVisualLines(text, lines, prefix) {
    var edges = [], at = 0;
    if (typeof Intl !== 'undefined' && Intl.Segmenter) {
      var segments = new Intl.Segmenter(undefined, { granularity: 'grapheme' }).segment(text);
      for (var segment of segments) edges.push(segment.index + segment.segment.length);
    } else {
      Array.from(text).forEach(function (ch) { at += ch.length; edges.push(at); });
    }
    if (edges.length < lines.length) return null;
    var ranges = [], start = 0, first = 0;
    for (var i = 0; i < lines.length; i++) {
      var remaining = lines.length - i, p0 = prefix(start), end = text.length;
      if (remaining > 1) {
        var target = p0 + (1 - p0) / remaining;
        var lo = first, hi = edges.length - remaining;
        while (lo < hi) {
          var mid = (lo + hi) >> 1;
          if (prefix(edges[mid]) < target) lo = mid + 1; else hi = mid;
        }
        // Prefer a nearby word boundary. For CJK or one unbroken word use
        // the glyph boundary nearest the target width.
        var split = lo, radius = Math.max(1, Math.round((edges.length - first) / remaining * .32));
        for (var d = 0; d <= radius; d++) {
          if (lo - d >= first && text.charAt(edges[lo - d]) === ' ') { split = lo - d; break; }
          if (lo + d <= edges.length - remaining && text.charAt(edges[lo + d]) === ' ') { split = lo + d; break; }
        }
        end = edges[split];
        first = split + 1;
      }
      if (end <= start) return null;
      ranges.push({ start: start, end: end, p0: p0, p1: prefix(end),
        offset: finite(lines[i].centerYOffsetPx, 0), omitted: false });
      start = end;
      if (text.charAt(start) === ' ') { start++; first++; }
    }
    return ranges;
  }
  function visualLineRanges(row, nativeRow) {
    var lines = nativeRow[row.isTranslation ? 'translationVisualLines' : 'primaryVisualLines'];
    if (!Array.isArray(lines) || lines.length < 2 || lines.length > 4) return null;
    var text = String(row.text || ''), mask = row.lineMask || {};
    if (!text || typeof lyricMeasureTextAtSize !== 'function') return null;
    var entry = mask.entries && mask.entries[0] || {};
    var weight = typeof lyricEntryWeight === 'function' ? lyricEntryWeight(entry) : 900;
    var font = Math.max(1, finite(mask.logicalFontSize, finite(mask.fontSize, 128) / Math.max(.001, finite(mask.rasterScale, 1)))) * (finite(entry.scale, 1) || 1);
    var cached = visualRangesByRow.get(row);
    var letterSpacing = typeof fx !== 'undefined' && fx.lyricLetterSpacing;
    var sameInputs = cached && cached.lines.length === lines.length && cached.text === text && cached.font === font && cached.weight === weight &&
      cached.letterSpacing === letterSpacing;
    if (sameInputs) for (var n = 0; n < lines.length; n++) {
      var current = lines[n], saved = cached.lines[n];
      if (current.start !== saved.start || current.visibleEnd !== saved.visibleEnd || current.end !== saved.end ||
          current.ellipsisStart !== saved.ellipsisStart || current.ellipsisCount !== saved.ellipsisCount) { sameInputs = false; break; }
    }
    // Native packets may replace or mutate row objects. Validate scalar content,
    // retaining the original string-key equivalence on every changed signature.
    var key = sameInputs ? cached.key : [text, font, weight, letterSpacing,
      lines.map(function (l) { return [l.start, l.visibleEnd, l.end, l.ellipsisStart, l.ellipsisCount].join(','); }).join(';')].join(':');
    if (!sameInputs) {
      var inputs = lines.map(function (l) { return { start: l.start, visibleEnd: l.visibleEnd, end: l.end,
        ellipsisStart: l.ellipsisStart, ellipsisCount: l.ellipsisCount }; });
      if (cached && cached.key === key) {
        cached.text = text; cached.font = font; cached.weight = weight;
        cached.letterSpacing = letterSpacing; cached.lines = inputs;
      }
    }
    if (cached && cached.key === key) {
      for (var n = 0; n < cached.ranges.length; n++) cached.ranges[n].offset = finite(lines[n].centerYOffsetPx, 0);
      return cached.ranges;
    }
    if (!measureContext) measureContext = document.createElement('canvas').getContext('2d');
    var full = Math.max(1, lyricMeasureTextAtSize(measureContext, text, font, weight));
    function prefix(index) { return index <= 0 ? 0 : lyricMeasureTextAtSize(measureContext, text.slice(0, index), font, weight) / full; }
    function splitSurrogate(index) { return index > 0 && index < text.length && /[\uD800-\uDBFF]/.test(text.charAt(index - 1)) && /[\uDC00-\uDFFF]/.test(text.charAt(index)); }
    var result = [];
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i], start = Math.floor(finite(line.start, -1));
      var end = Math.floor(finite(line.visibleEnd, finite(line.end, -1)));
      var omitted = finite(line.ellipsisCount, 0) > 0;
      if (omitted) end = Math.min(end, start + Math.max(0, finite(line.ellipsisStart, 0)));
      if (start < 0 || end <= start || end > text.length || splitSurrogate(start) || splitSurrogate(end) ||
          (i && start < result[i - 1].end)) {
        result = recoverVisualLines(text, lines, prefix);
        if (!result) return null;
        break;
      }
      result.push({ start: start, end: end, p0: Math.max(0, Math.min(1, prefix(start))),
        p1: Math.max(0, Math.min(1, prefix(end))), offset: finite(line.centerYOffsetPx, 0), omitted: omitted });
    }
    visualRangesByRow.set(row, { key: key, ranges: result, text: text, font: font, weight: weight,
      letterSpacing: letterSpacing, lines: inputs,
      layerKey: result.map(function (r) { return [r.start, r.end, r.p0, r.p1].join(','); }).join(';') });
    return result;
  }
  function cropMaterial(source, u0, u1, halo) {
    var marker = 'vec2 uv = gl_FrontFacing ? vUv : vec2(1.0 - vUv.x, vUv.y);';
    if (!source.isShaderMaterial || source.fragmentShader.indexOf(marker) < 0) return null;
    var material = source.clone();
    // Reuse the original mutable uniform objects. Updates to map/opacity/colors,
    // real native-word progress, glow and glitch are immediately shared.
    material.uniforms = Object.assign({}, source.uniforms, { uSongCropUV: { value: new THREE.Vector2(u0, u1) } });
    material.fragmentShader = source.fragmentShader
      .replace('precision highp float;', 'precision highp float;\nuniform vec2 uSongCropUV;')
      .replace(marker, 'vec2 uv = gl_FrontFacing ? vUv : vec2(uSongCropUV.x + uSongCropUV.y - vUv.x, vUv.y);');
    // The glow texture is wider than the glyphs. Only feather its cropped interior
    // edges, leaving the primary and the karaoke UV interval completely untouched.
    if (halo) material.fragmentShader = material.fragmentShader.replace(
      'gl_FragColor = vec4(uColor, tex.a * uOpacity);',
      'float softEdge = min(0.055, (uSongCropUV.y - uSongCropUV.x) * 0.16);' +
      'float left = uSongCropUV.x > 0.0001 ? smoothstep(0.0, softEdge, uv.x - uSongCropUV.x) : 1.0;' +
      'float right = uSongCropUV.y < 0.9999 ? smoothstep(0.0, softEdge, uSongCropUV.y - uv.x) : 1.0;' +
      'gl_FragColor = vec4(uColor, tex.a * uOpacity * left * right);');
    material.needsUpdate = true;
    return material;
  }
  function ensureVisualRoot() {
    if (typeof scene === 'undefined' || !scene) return false;
    if (visualScene !== scene) { sweepVisuals(true); visualScene = scene; }
    if (!visualRoot) { visualRoot = new THREE.Group(); visualRoot.name = 'SONG native visual lines'; scene.add(visualRoot); }
    visualRoot.renderOrder = typeof stageLyrics !== 'undefined' && stageLyrics.group ? stageLyrics.group.renderOrder : 260;
    return true;
  }
  function applyVisualLayer(source, row, ranges, metric, nativeFont, kind) {
    if (!source || !source.geometry || !source.material || !ensureVisualRoot()) return;
    var material = source.material, mask = row.lineMask || {};
    var texture = material.uniforms && material.uniforms.uMap && material.uniforms.uMap.value;
    var meta = texture && texture.userData || {}, textureW, textWidth;
    var textMin, textMax;
    if (kind === 'glow') {
      textureW = Math.max(1, finite(meta.width, texture && texture.image && texture.image.width || 1));
      textWidth = Math.max(1, finite(meta.textWidth, textureW));
      textMin = .5 - textWidth / textureW * .5; textMax = .5 + textWidth / textureW * .5;
    } else {
      textMin = finite(material.uniforms && material.uniforms.uTextMin && material.uniforms.uTextMin.value, finite(mask.textMin, .05));
      textMax = finite(material.uniforms && material.uniforms.uTextMax && material.uniforms.uTextMax.value, finite(mask.textMax, .95));
    }
    var geo = source.geometry.parameters || {}, gw = finite(geo.width, 0), gh = finite(geo.height, 0);
    if (!(gw > 0 && gh > 0 && textMax > textMin)) return;
    var geometryId = source.geometry.uuid, materialId = material.uuid, rangesKey = visualRangesByRow.get(row).layerKey;
    var record = visualLayerBySource.get(source);
    if (record && (record.geometryId !== geometryId || record.materialId !== materialId || record.textMin !== textMin ||
        record.textMax !== textMax || record.width !== gw || record.height !== gh || record.rangesKey !== rangesKey)) {
      disposeVisualLayer(record); record = null;
    }
    if (!record) {
      record = { source: source, geometryId: geometryId, materialId: materialId, textMin: textMin, textMax: textMax,
        width: gw, height: gh, rangesKey: rangesKey, clones: [], specs: [], seen: visualFrame };
      for (var i = 0; i < ranges.length; i++) {
        var range = ranges[i], ink0 = textMin + range.p0 * (textMax - textMin), ink1 = textMin + range.p1 * (textMax - textMin);
        // Keep source exterior halo/padding on its real first/last fragment.
        // Interior cuts remain exact UTF16-prefix advances, without neighbour glyphs.
        var u0 = range.start === 0 ? 0 : ink0;
        var u1 = range.p1 >= 1 - 1e-8 ? 1 : ink1;
        u0 = Math.max(0, u0); u1 = Math.min(1, u1);
        var derived = cropMaterial(material, u0, u1, kind === 'glow');
        if (!derived || !(u1 > u0)) {
          if (derived) derived.dispose();
          record.clones.forEach(function (m) { if (m.parent) m.parent.remove(m); m.geometry.dispose(); m.material.dispose(); });
          visualStats.failures++; return;
        }
        var geometry = new THREE.PlaneGeometry(gw * (u1 - u0), gh);
        var uv = geometry.attributes.uv;
        for (var v = 0; v < uv.count; v++) uv.setX(v, u0 + uv.getX(v) * (u1 - u0));
        uv.needsUpdate = true;
        var clone = new THREE.Mesh(geometry, derived); clone.matrixAutoUpdate = false;
        clone.frustumCulled = source.frustumCulled;
        clone.name = 'SONG source-UV visual line'; clone.visible = false;
        visualRoot.add(clone); record.clones.push(clone);
        record.specs.push({ x: gw * ((u0 + u1) * .5 - (ink0 + ink1) * .5),
          uv0: u0, uv1: u1, start: range.start, end: range.end,
          offsetMatrix: new THREE.Matrix4(), scaleMatrix: new THREE.Matrix4() });
      }
      visualLayers.add(record); visualLayerBySource.set(source, record);
    }
    record.seen = visualFrame;
    var wasVisible = source.visible;
    source.updateWorldMatrix(true, false);
    var unfitX = 1 / Math.max(.01, finite(mask.fitScaleX, 1));
    for (var c = 0; c < record.clones.length; c++) {
      var child = record.clones[c], spec = record.specs[c];
      var dy = -ranges[c].offset / Math.max(.001, nativeFont) * metric.em;
      child.matrix.copy(source.matrixWorld).multiply(spec.offsetMatrix.makeTranslation(spec.x * unfitX, dy, 0))
        .multiply(spec.scaleMatrix.makeScale(unfitX, 1, 1));
      child.matrixWorldNeedsUpdate = true;
      child.visible = wasVisible; child.renderOrder = source.renderOrder;
      // Preserve source object flags updated by the original layer scheduler.
      child.material.depthTest = material.depthTest; child.material.depthWrite = material.depthWrite;
      child.material.blending = material.blending;
    }
    visualVisibility.push({ source: source, visible: wasVisible }); source.visible = false;
    visualStats.layers++; visualStats.planes += record.clones.length;
  }
  function applyVisualLines(row, nativeRow, metric, ranges) {
    if (!ranges) return;
    var font = finite(nativeRow[row.isTranslation ? 'translationFontPx' : 'primaryFontPx'], 0);
    if (!(font > 0)) return;
    for (var i = 0; i < ranges.length; i++) if (ranges[i].omitted) visualStats.ellipsisOmitted++;
    applyVisualLayer(row.mesh, row, ranges, metric, font, 'primary');
    applyVisualLayer(row.readability, row, ranges, metric, font, 'readability');
    applyVisualLayer(row.glow, row, ranges, metric, font, 'glow');
  }
  function hideSource(object) {
    if (object && object.visible) {
      visualVisibility.push({ source: object, visible: true });
      object.visible = false;
    }
  }
  function adaptRows(mesh, calibration, diagnostics, duetRow, lane, shiftY) {
    var data = mesh && mesh.userData && mesh.userData.lyric;
    if (!data || !Array.isArray(data.rowLayers)) return;
    var continuityKey = layout.activeIndex + ':' + data.trackPresentationLineIndex + ':' + data.trackTargetLineIndex;
    if (duetRow) continuityKey += ':' + lane + ':' + shiftY;
    data.rowLayers.forEach(function (row) {
      var line = row.isTranslation ? finite(row.parentIndex, row.lineIndex) : row.lineIndex;
      var nativeRow = duetRow || rowMap[String(line)];
      if (duetRow && row.isTranslation && !nativeRow.translationVisible) {
        hideSource(row.mesh); hideSource(row.readability); hideSource(row.glow);
        return;
      }
      // The native seven-row window drops its trailing row at an integer boundary,
      // while that exact original mesh is still fading. Keep its own last profile
      // through the authored fade instead of exposing canonical coordinates for a
      // frame. Weak row identity prevents a profile leaking into another song.
      if (nativeRow) nativeProfileByRow.set(row, nativeRow);
      else if (row.renderWindowActive && row.mesh && row.mesh.visible) nativeRow = nativeProfileByRow.get(row);
      else nativeProfileByRow.delete(row);
      // Only a measured row can own pixels in the seven-line view. Never let
      // an uploaded source, shadow or glow bypass the cropped visual lines.
      // Other display modes keep their authored basis.
      if (data.usesTrack && profile(data.displayMode) && (!nativeRow || row.renderWindowActive === false)) {
        hideSource(row.mesh); hideSource(row.readability); hideSource(row.glow);
        return;
      }
      if (!nativeRow || !row.mesh) return;
      var metric = glyphMetrics(row, data);
      if (!metric) return;
      var translation = !!row.isTranslation;
      var ranges = visualLineRanges(row, nativeRow);
      var targetFont = finite(nativeRow[translation ? 'translationFontPx' : 'primaryFontPx'], 0) * mapping.ratioY;
      if (!(targetFont > 0)) return;
      var key = [data.trackPresentationLineIndex, data.trackTargetLineIndex, row.virtualIndex,
        metric.em, metric.centerY, row.fontScale, calibration.scale].join(':');
      if (duetRow) key += ':' + continuityKey + ':' + targetFont + ':' + nativeRow.translationCenterY;
      var cached = rowCalibrations.get(row);
      if (!cached || cached.key !== key) {
        var rest = rowRest(row, data, duetRow);
        var anchorLocal = rest.position.clone().add(new THREE.Vector3(0, metric.centerY * rest.scale, 0));
        var anchorWorld = anchorLocal.clone().multiplyScalar(REST_CURRENT_SCALE)
          .add(new THREE.Vector3(0, REST_CURRENT_Y, REST_CURRENT_Z)).multiplyScalar(calibration.scale).add(calibration.offset);
        var nativeX = nativeRow[translation ? 'translationCenterX' : 'primaryCenterX'] * mapping.ratioX;
        var nativeY = (nativeRow[translation ? 'translationCenterY' : 'primaryCenterY'] + (shiftY || 0)) * mapping.ratioY;
        var desiredWorld = worldAtPixel(nativeX, nativeY, project(anchorWorld).z);
        var sourceFont = fontPixels(desiredWorld, metric.em * rest.scale * REST_CURRENT_SCALE * calibration.scale);
        if (!(sourceFont > .001)) return;
        var factor = Math.max(.08, Math.min(8, targetFont / sourceFont));
        var desired = desiredWorld.sub(calibration.offset)
          .multiplyScalar(1 / calibration.scale).sub(new THREE.Vector3(0, REST_CURRENT_Y, REST_CURRENT_Z)).multiplyScalar(1 / REST_CURRENT_SCALE);
        cached = { key: key, rest: rest, factor: factor,
          widthLimit: window.SongTuning ? SongTuning.lyricLimit(nativeRow, layout.viewportWidth) : 1.4,
          targetPosition: desired.sub(new THREE.Vector3(0, metric.centerY * rest.scale * factor, 0)),
          diagnostic: { lineIndex: Number(line), translation: translation, targetFontPx: targetFont,
            neutralFontPx: sourceFont * factor, targetX: nativeX, targetY: nativeY, factor: factor,
            logicalFontSize: metric.logicalFontSize, entryScale: metric.entryScale } };
        rowCalibrations.set(row, cached);
      }
      var size = typeof fx !== 'undefined' && fx ? finite(fx.lyricScale, 1) : 1;
      var widthLimit = cached.widthLimit;
      // Canvas font weight, letter spacing and fallback fonts can exceed
      // StaticLayout's advances. Fit the widest *visible* fragment only.
      var mask = metric.mask, ink = finite(mask.textMax, 0) - finite(mask.textMin, 0);
      if (ink > 0 && row.lineWorldW > 0 && size > 0) {
        var fraction = ranges ? 0 : 1;
        if (ranges) for (var r = 0; r < ranges.length; r++)
          fraction = Math.max(fraction, ranges[r].p1 - ranges[r].p0);
        var inkPx = row.lineWorldW * ink * fraction * targetFont / metric.em;
        if (ranges) inkPx /= Math.max(.01, finite(mask.fitScaleX, 1));
        if (inkPx > 0) widthLimit = Math.min(widthLimit, .88 * mapping.width / inkPx);
      }
      var pairFactor = cached.factor * (size > widthLimit ? widthLimit / size : 1);
      var nodes = cached.nodes || (cached.nodes = [null, null, null]);
      nodes[0] = row.mesh; nodes[1] = row.readability; nodes[2] = row.glow;
      for (var i = 0; i < nodes.length; i++) {
        var object = nodes[i];
        if (!object) continue;
        var saved = remember(object);
        // Font fitting owns glyph scale, not the shared track displacement.
        // Multiplying movement by each row's different font factor separates a
        // sentence from its translation during fast cue/seek motion.
        object.position.sub(cached.rest.position).add(cached.targetPosition);
        object.scale.multiplyScalar(pairFactor);
        carryRowTransform(object, continuityKey);
        seal(saved);
      }
      applyVisualLines(row, nativeRow, metric, ranges);
      diagnostics.push(cached.diagnostic);
    });
  }
  function adaptDuet(calibration, diagnostics, requested) {
    if (!window.SongDuet || !SongDuet.forEachMesh) return;
    // Both singers are active lines on their own clocks. Keep a shared seam, so
    // a newly wrapped sentence cannot push the other singer up or down mid-word.
    var center = finite(layout.lyricCenterY, layout.coverCenterY);
    var zoom = Math.max(1, finite(requested, 1));
    var top = Math.max(0, Math.min(center - mapping.coverSide / mapping.ratioY * .5, layout.viewportHeight * .04));
    var bottom = finite(layout.lyricBottom, layout.viewportHeight);
    SongDuet.forEachMesh(function (mesh, row, lane) {
      if (!row || !(row.primaryFontPx > 0) || !isFinite(row.primaryCenterY)) return;
      var above = finite(row.primaryBlockHeightPx, row.primaryFontPx * 1.2) * .5;
      var below = row.translationVisible ? Math.max(above, row.translationCenterY -
        row.primaryCenterY + row.translationBlockHeightPx * .5) : above;
      var gap = row.primaryFontPx * .36;
      var offset = lane === 'from'
        ? Math.max(-below - gap, (top - center) / zoom + above)
        : Math.min(above + gap, (bottom - center) / zoom - below);
      // Pass one translation for the entire measured pair. The same native UTF-16
      // cuts, shader uniforms, word progress and glow geometry serve both lanes.
      adaptRows(mesh, calibration, diagnostics, row, lane, center + offset - row.primaryCenterY);
    });
  }
  function apply() {
    // Defensive when invoked twice without an upstream update.
    restore();
    // Optional CDP-injected observation object only; no persisted/UI/URL switch.
    var bench = window.__songJsEquivalenceBench;
    diagnosticBaselineFrame = !!(bench && bench.baseline === true);
    if (bench) bench.layoutFrames++;
    visualFrame++;
    if (diagnosticBaselineFrame) visualStats = { layers: 0, planes: 0, ellipsisOmitted: 0, failures: 0 };
    else {
      visualStats = optimizedVisualStats;
      visualStats.layers = visualStats.planes = visualStats.ellipsisOmitted = visualStats.failures = 0;
    }
    if (!available()) { sweepVisuals(true); return; }
    // Keep mapping synchronized with live DOM viewport even before an async window resize event fires.
    var container = typeof emilyContainer !== 'undefined' && emilyContainer;
    var liveW = Math.max(1, finite(container && container.clientWidth, finite(window.innerWidth, 1)));
    var liveH = Math.max(1, finite(container && container.clientHeight, finite(window.innerHeight, 1)));
    if (liveW > 1 && liveH > 1 && (mapping.width !== liveW || mapping.height !== liveH)) {
      resize();
      if (!available()) { sweepVisuals(true); return; }
    }
    var e = camera.projectionMatrix.elements;
    for (var i = 0; i < 16; i++) projectionBase[i] = e[i];
    inverseSaved = false;
    projectionMap(camera.projectionMatrix, mapping.scaleX, mapping.scaleY, mapping.offsetX, mapping.offsetY);
    for (var k = 0; k < 16; k++) projectionApplied[k] = camera.projectionMatrix.elements[k];
    projectionCamera = camera; projectionSaved = true;
    if (!diagnosticBaselineFrame) frameDiagnosticRows.length = 0;
    var rows = diagnosticBaselineFrame ? [] : frameDiagnosticRows;
    var calibration = diagnosticBaselineFrame ? { scale: 1, offset: new THREE.Vector3() } : unitCalibration;
    if (typeof stageLyrics !== 'undefined' && stageLyrics && stageLyrics.group) {
      var current = stageLyrics.current, data = current && current.userData && current.userData.lyric;
      calibration = rootCalibration(glyphMetrics(activeRow(data), data));
      var record = remember(stageLyrics.group);
      stageLyrics.group.scale.multiplyScalar(calibration.scale);
      stageLyrics.group.position.add(calibration.offset);
      // Font size changes text in its own plane. Scaling its camera distance too
      // causes 1.40x to project at ~1.57x and cuts the first and last glyphs.
      var requested = typeof fx !== 'undefined' && fx ? finite(fx.lyricScale, 1) : 1;
      if (requested > 0 && requested !== 1) {
        stageLyrics.group.scale.z /= requested;
        stageLyrics.group.position.y += (1 - requested) * (calibration.anchorY || 0);
      }
      seal(record);
      adaptRows(current, calibration, rows);
      (stageLyrics.outgoing || []).forEach(function (mesh) { adaptRows(mesh, calibration, rows); });
      adaptDuet(calibration, rows, requested);
    }
    sweepVisuals(false);
    // Commit only after the full original apply path succeeds. A failed apply
    // keeps the previous diagnostic frame, just as the eager snapshot did.
    if (diagnosticBaselineFrame) {
      // The retained legacy branch intentionally performs the original eager
      // allocation pattern, including owning rows/stats, for same-scene A/B.
      lastState = { enabled: true, viewport: mapping, nativeActiveIndex: finite(layout.activeIndex, -1),
        rootScale: calibration.scale, rootOffset: { x: calibration.offset.x, y: calibration.offset.y, z: calibration.offset.z },
        readWindow: profile(typeof fx !== 'undefined' && fx.lyricDisplayMode) ? [-1, 0, 1, 2, 3, 4, 5] : null,
        rows: rows, visualWrap: visualStats };
      if (bench) bench.snapshotBuilds++;
    } else {
      diagnosticRows = rows;
      frameDiagnosticRows = spareDiagnosticRows; spareDiagnosticRows = rows;
      diagnostic.enabled = true; diagnostic.viewport = mapping;
      diagnostic.activeIndex = finite(layout.activeIndex, -1); diagnostic.rootScale = calibration.scale;
      diagnostic.offsetX = calibration.offset.x; diagnostic.offsetY = calibration.offset.y; diagnostic.offsetZ = calibration.offset.z;
      diagnostic.readWindow = profile(typeof fx !== 'undefined' && fx.lyricDisplayMode);
      diagnostic.layers = visualStats.layers; diagnostic.planes = visualStats.planes;
      diagnostic.ellipsisOmitted = visualStats.ellipsisOmitted; diagnostic.failures = visualStats.failures;
      lastState = null;
    }
  }
  function reset() {
    continuityByObject = new WeakMap(); nativeProfileByRow = new WeakMap(); continuityGeometry = '';
    if (window.EmilyStageMotion && EmilyStageMotion.restore) EmilyStageMotion.restore();
    layoutText = ''; layout = null; restore(); mapping = null; rowMap = Object.create(null); calibrationCache = Object.create(null);
    sweepVisuals(true);
    rowCalibrations = new WeakMap(); glyphMetricsByMesh = new WeakMap(); visualRangesByRow = new WeakMap(); disableDiagnosticState();
  }
  function hasValidMapping() {
    if (!available() || !mapping || !layout) return false;
    var container = typeof emilyContainer !== 'undefined' && emilyContainer;
    var liveW = finite(container && container.clientWidth, finite(window.innerWidth, 0));
    var liveH = finite(container && container.clientHeight, finite(window.innerHeight, 0));
    if (liveW <= 1 || liveH <= 1 || mapping.width <= 1 || mapping.height <= 1) return false;
    if (Math.abs(mapping.width - liveW) > 2 || Math.abs(mapping.height - liveH) > 2) return false;
    var layoutAspect = Number(layout.viewportWidth) / Number(layout.viewportHeight);
    var liveAspect = liveW / liveH;
    return isFinite(layoutAspect) && isFinite(liveAspect) && Math.abs(layoutAspect - liveAspect) < 0.08;
  }
  window.EmilySongLayout = { configure: configure, resize: resize, restore: restore, apply: apply,
    reset: reset, state: diagnosticState, glyphMetrics: glyphMetrics,
    hasNativeProfile: function () { return !!layout; },
    hasValidMapping: hasValidMapping };
})();
