/*
 * Android host stage motion for the Emily port. GPL-3.0-only.
 * This optional layer does not change Mineradio's camera, lyric, or particle code.
 * It adds a short, beat-triggered screen-space spring to the final projection,
 * so the cover and 3D lyrics move together after the original viewport fit.
 *
 * Frame order:
 *   restore -> original audio/camera/lyrics updates -> step(dt) -> scene.render
 * Strength: 0 = original projection; 1 = up to +4%; 1.2 = +4.88%; 2 = +10%.
 * There is no tempo oscillator and no sustained energy-driven enlargement.
 */
(function () {
  'use strict';

  var ATTACK_SECONDS = 0.024;
  var HOLD_SECONDS = 0.020;
  var RELEASE_SECONDS = 0.320;
  var RETRIGGER_SECONDS = 0.180;
  var DEFAULT_STRENGTH = 0.2;
  var baseProjection = new Float64Array(16);
  var appliedProjection = new Float64Array(16);
  var baseInverse = new Float64Array(16);
  var appliedCamera = null;
  var applied = false;
  var savedInverse = false;
  var elapsed = 0;
  var age = ATTACK_SECONDS + HOLD_SECONDS + RELEASE_SECONDS;
  var amplitude = 0;
  var attackFrom = 0;
  var envelope = 0;
  var lastTrigger = -1000;
  var lastWall = 0;
  var previousAudioTime = NaN;
  var previousBeat = 0, previousPunch = 0, previousOnset = 0, previousTrigger = 0;
  var signalBeat = 0, signalPunch = 0, signalOnset = 0, signalTrigger = 0;
  var signalConfidence = 0, signalPlaying = false, signalAudioTime = NaN;
  var hits = 0;
  var lastSource = '';
  var outputScale = 1;
  var outputOffsetY = 0;
  var maxScale = 1;
  var lastEventAmplitude = 0;

  function finite(value, fallback) {
    var number = Number(value);
    return isFinite(number) ? number : fallback;
  }

  function unit(value) {
    return Math.max(0, Math.min(1, finite(value, 0)));
  }

  function strength() {
    var value = typeof fx !== 'undefined' && fx ? fx.stageJumpStrength : undefined;
    return Math.max(0, Math.min(2, finite(value, DEFAULT_STRENGTH)));
  }

  function readSignals() {
    signalBeat = typeof beatPulse !== 'undefined' ? unit(beatPulse)
        : (typeof uniforms !== 'undefined' && uniforms && uniforms.uBeat ? unit(uniforms.uBeat.value) : 0);
    signalPunch = typeof beatCam !== 'undefined' && beatCam ? unit(beatCam.punch) : 0;
    signalOnset = signalTrigger = signalConfidence = 0;
    var frame = null;
    // The monitor's detached public snapshot allocates. Read its current immutable
    // frame directly when available; fall back for alternate host integrations.
    if (typeof sonicAudioMonitorState !== 'undefined' && sonicAudioMonitorState) {
      frame = sonicAudioMonitorState.frame;
    } else if (typeof getSonicAudioMonitorSnapshot === 'function') {
      var snapshot = getSonicAudioMonitorSnapshot();
      frame = snapshot && snapshot.frame;
    }
    if (frame) {
      signalOnset = unit(frame.kickOnset);
      signalTrigger = unit(frame.triggerPulse);
      signalConfidence = unit(frame.kickConfidence);
    }
    var media = typeof audio !== 'undefined' ? audio : null;
    signalPlaying = media ? !media.paused && !media.ended
        : (typeof playing !== 'undefined' && !!playing);
    signalAudioTime = media ? finite(media.currentTime, NaN) : NaN;
  }

  function rememberSignals() {
    previousBeat = signalBeat;
    previousPunch = signalPunch;
    previousOnset = signalOnset;
    previousTrigger = signalTrigger;
    previousAudioTime = signalAudioTime;
  }

  function projectionIsOurs(cameraObject) {
    var elements = cameraObject && cameraObject.projectionMatrix && cameraObject.projectionMatrix.elements;
    if (!elements) return false;
    for (var i = 0; i < 16; i++) {
      if (Math.abs(elements[i] - appliedProjection[i]) > 1e-10 * (1 + Math.abs(appliedProjection[i]))) return false;
    }
    return true;
  }

  function restore() {
    if (!applied || !appliedCamera) return;
    // If upstream has already rebuilt the projection, it is the new base. Never
    // replace that fresh lens with a stale saved matrix from the previous frame.
    if (projectionIsOurs(appliedCamera)) {
      var elements = appliedCamera.projectionMatrix.elements;
      for (var i = 0; i < 16; i++) elements[i] = baseProjection[i];
      if (savedInverse && appliedCamera.projectionMatrixInverse) {
        var inverse = appliedCamera.projectionMatrixInverse.elements;
        for (var j = 0; j < 16; j++) inverse[j] = baseInverse[j];
      }
    }
    applied = false;
    appliedCamera = null;
    savedInverse = false;
  }

  function clearPulse() {
    age = ATTACK_SECONDS + HOLD_SECONDS + RELEASE_SECONDS;
    amplitude = attackFrom = envelope = 0;
    outputScale = 1;
    outputOffsetY = 0;
  }

  function reset() {
    restore();
    clearPulse();
    elapsed = 0;
    lastTrigger = -1000;
    lastWall = 0;
    hits = 0;
    maxScale = 1;
    lastEventAmplitude = 0;
    lastSource = '';
    readSignals();
    rememberSignals();
  }

  // A new song has a different clock origin. Re-arm the edge detectors at
  // its first sample without cutting off a spring from the last real hit.
  function handoff() {
    readSignals();
    rememberSignals();
    previousAudioTime = NaN;
  }

  function trigger(source) {
    attackFrom = envelope;
    var drive = Math.max(unit((signalBeat - 0.08) / 0.72), unit((signalPunch - 0.035) / 0.52));
    if (signalOnset > .5) drive = Math.max(drive, .6 + signalConfidence * .4);
    if (signalTrigger > .18) drive = Math.max(drive, unit(signalTrigger));
    amplitude = .65 + drive * .35;
    lastEventAmplitude = amplitude;
    age = 0;
    lastTrigger = elapsed;
    lastSource = source;
    hits++;
  }

  function updateEnvelope(dt, audioActive) {
    age += dt;
    if (age < ATTACK_SECONDS) {
      var attack = Math.max(0, age / ATTACK_SECONDS);
      var eased = 1 - Math.pow(1 - attack, 3);
      envelope = attackFrom + (amplitude - attackFrom) * eased;
    } else if (age < ATTACK_SECONDS + HOLD_SECONDS) {
      envelope = amplitude;
    } else if (age < ATTACK_SECONDS + HOLD_SECONDS + RELEASE_SECONDS) {
      var release = (age - ATTACK_SECONDS - HOLD_SECONDS) / RELEASE_SECONDS;
      envelope = amplitude * Math.exp(-release * 5.5) * Math.cos(release * 7);
    } else {
      envelope = 0;
    }
    // A transport pause releases the residual spring; it cannot produce a new hit.
    if (!audioActive && Math.abs(envelope) < .0002) envelope = 0;
  }

  function applyProjection(cameraObject, scale, offsetY) {
    var matrix = cameraObject.projectionMatrix.elements;
    for (var i = 0; i < 16; i++) baseProjection[i] = matrix[i];
    savedInverse = !!(cameraObject.projectionMatrixInverse && cameraObject.projectionMatrixInverse.elements);
    if (savedInverse) {
      for (var j = 0; j < 16; j++) baseInverse[j] = cameraObject.projectionMatrixInverse.elements[j];
    }
    // Scale the X and Y clip rows equally. Add the Y translation multiplied by
    // clip W, so all depths and both the album and lyrics receive the same NDC
    // motion. The Z/W rows, camera.fov, aspect, world matrices and object scales stay intact.
    // Zoom around the stage's optical centre, not the centre of the whole screen.
    // The layout matrix already includes the cover inset. Scaling that inset again
    // moved tall screens upwards by an extra 20+ dp at the largest pulse.
    if (Math.abs(baseProjection[11]) > 1e-6) offsetY += (1 - scale) * baseProjection[9] / baseProjection[11];
    for (var column = 0; column < 4; column++) {
      var offset = column * 4;
      matrix[offset] = baseProjection[offset] * scale;
      matrix[offset + 1] = baseProjection[offset + 1] * scale + baseProjection[offset + 3] * offsetY;
    }
    for (var k = 0; k < 16; k++) appliedProjection[k] = matrix[k];
    if (savedInverse) {
      cameraObject.projectionMatrixInverse.copy(cameraObject.projectionMatrix).invert();
    }
    appliedCamera = cameraObject;
    applied = true;
  }

  function step(dt) {
    // Defensive even if the host already restored at the start of the frame.
    restore();
    dt = Math.max(0, Math.min(.05, finite(dt, 0)));
    elapsed += dt;
    readSignals();
    var wall = typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now();
    var longGap = lastWall > 0 && wall - lastWall > 250;
    var seekJump = isFinite(previousAudioTime) && isFinite(signalAudioTime)
        && Math.abs(signalAudioTime - previousAudioTime) > .55;
    lastWall = wall;
    if (longGap || seekJump) {
      clearPulse();
      rememberSignals();
    }
    var gain = strength();
    if (gain <= 0) {
      clearPulse();
      rememberSignals();
      return;
    }
    var onsetEdge = signalOnset > .5 && previousOnset <= .5;
    var pulseEdge = signalBeat > .14 && signalBeat - previousBeat > .065;
    var cameraEdge = signalPunch > .07 && signalPunch - previousPunch > .024;
    var monitorEdge = signalTrigger > .22 && signalTrigger - previousTrigger > .11;
    if (signalPlaying && !longGap && !seekJump && elapsed - lastTrigger >= RETRIGGER_SECONDS
        && (onsetEdge || pulseEdge || cameraEdge || monitorEdge)) {
      trigger(onsetEdge ? 'kick-onset' : pulseEdge ? 'beat-pulse' : cameraEdge ? 'camera-punch' : 'kick-trigger');
    }
    rememberSignals();
    updateEnvelope(dt, signalPlaying);
    var upperGain = Math.max(0, gain - 1);
    var peakZoom = .04 * gain + .02 * upperGain * upperGain;
    // A requested visual audition replaces only the displayed projection, never the hit history.
    var demo = window.SongTuning && SongTuning.preview;
    var shown = demo && (demo.kind === 'jump' || demo.kind === 'look') ? demo.zoom : envelope;
    outputScale = 1 + shown * peakZoom;
    // About 0.55% of the viewport height at strength 1; scaling is the main cue.
    outputOffsetY = shown * .011 * gain;
    maxScale = Math.max(maxScale, outputScale);
    var cameraObject = typeof camera !== 'undefined' ? camera : null;
    if (!cameraObject || !cameraObject.projectionMatrix) return;
    if (Math.abs(outputScale - 1) < 1e-6 && Math.abs(outputOffsetY) < 1e-6) {
      outputScale = 1;
      outputOffsetY = 0;
      return;
    }
    applyProjection(cameraObject, outputScale, outputOffsetY);
  }

  window.EmilyStageMotion = {
    restore: restore,
    step: step,
    reset: reset,
    handoff: handoff,
    setStrength: function (value) {
      if (typeof fx === 'undefined' || !fx) window.fx = {};
      fx.stageJumpStrength = Math.max(0, Math.min(2, finite(value, 0)));
      if (fx.stageJumpStrength === 0) {
        restore();
        clearPulse();
        readSignals();
        rememberSignals();
      }
      return fx.stageJumpStrength;
    },
    state: function () {
      return {
        strength: strength(),
        scale: outputScale,
        offsetY: outputOffsetY,
        envelope: envelope,
        hits: hits,
        applied: applied,
        peakScale: maxScale,
        amplitude: lastEventAmplitude,
        lastSource: lastSource,
        lastHitSeconds: lastTrigger > -999 ? lastTrigger : null,
        attackMs: ATTACK_SECONDS * 1000,
        holdMs: HOLD_SECONDS * 1000,
        releaseMs: RELEASE_SECONDS * 1000
      };
    }
  };
})();
