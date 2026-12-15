/* SONG front-facing host pose, 2026-11-01. GPL-3.0-only.
 * This adapter removes idle drift, preserves gesture priority and separates
 * beat-driven lateral orbit from the forward spring and lens response.
 */
(function () {
  'use strict';
  var initialized = false, recenterEvents = 0, cinemaFrames = 0;
  var removed = { theta: 0, phi: 0, radius: 0 };
  var originalUpdateCinema = typeof updateCinema === 'function' ? updateCinema : null;
  var originalUpdateCamera = typeof updateCamera === 'function' ? updateCamera : null;

  // The stage spring and camera distance share one zoom dial. Lateral orbit,
  // tilt and roll keep the independent camera dial. The neutral framing stays fixed.
  function jumpGain() {
    return SongTuning.lensGain(fx && fx.songStageJumpStrength);
  }

  function nativeProfile() {
    if (!initialized || !window.EmilySongLayout) return false;
    if (typeof EmilySongLayout.hasNativeProfile === 'function') return EmilySongLayout.hasNativeProfile();
    return !!(EmilySongLayout.state && EmilySongLayout.state().enabled);
  }
  function target() {
    if (typeof orbit === 'undefined' || !orbit) return false;
    orbit.baselineTheta = 0; orbit.baselinePhi = 0; orbit.baselineRadius = 6.6;
    return true;
  }
  if (originalUpdateCinema) updateCinema = function (dt) {
    var result = originalUpdateCinema.apply(this, arguments);
    removed.theta = removed.phi = removed.radius = 0;
    if (!initialized || !fx) return result;
    if (!fx.cinema) {
      var tailGain = jumpGain();
      if (tailGain < 1) orbit.cineRadius *= Math.pow(tailGain, emilyFrameScale(dt));
      return result;
    }
    // Exactly the idle terms in the retained updateCinema(), evaluated after
    // its cinemaT advance, beat update, rotating damp and DJ/shake selection.
    var damp = orbit.rotating ? .25 : 1;
    var dj = !!(typeof djMode !== 'undefined' && djMode.active);
    var shake = Math.max(0, Math.min(1.8, Number(fx.cinemaShake) || 0));
    var idleDamp = damp * (dj ? .72 : 1) * shake;
    removed.theta = Math.sin(cinemaT * .08) * .012 * idleDamp;
    removed.phi = Math.sin(cinemaT * .06 + 1) * .010 * idleDamp;
    removed.radius = Math.sin(cinemaT * .04 + 2) * .080 * idleDamp;
    orbit.cineTheta -= removed.theta;
    orbit.cinePhi -= removed.phi;
    var focusDamp = orbit.focus.active ? (dj ? .66 : .55) : (dj ? 1.12 : 1);
    orbit.cineRadius = -beatCam.radiusKick * focusDamp * jumpGain() * (dj ? 1.22 : 1.18);
    var example = SongTuning.preview;
    var handsFree = !orbit.rotating && !orbit.recentering && !orbit.focus.active;
    if (handsFree && !dj && shake > 0 && typeof audio !== 'undefined' && audio && !audio.paused) {
      orbit.cineTheta += SongTuning.swayAt(audio.currentTime) * shake;
    }
    if ((example.kind === 'sway' || example.kind === 'look') && handsFree) {
      orbit.cineTheta = example.sway * shake;
      orbit.cinePhi = example.nod * shake;
    }
    cinemaFrames++;
    return result;
  };

  if (originalUpdateCamera) updateCamera = function (dt) {
    if (!initialized || !fx) return originalUpdateCamera.apply(this, arguments);
    var gain = jumpGain();
    // Capture before upstream decays camPunch. Keep its orbit, gestures,
    // recenter, roll and easing; replace only the music-driven FOV lens.
    var previousFov = camera.fov;
    var punch = Math.max(camPunch * .55, beatCam.punch * .54 + beatCam.radiusKick * .16);
    var dj = !!(typeof djMode !== 'undefined' && djMode.active);
    var targetFov = BASE_FOV - punch * (dj ? 2.62 : 2.35) * gain;
    var ease = targetFov < previousFov ? .24 : .12;
    var result = originalUpdateCamera.apply(this, arguments);
    camera.fov = previousFov + (targetFov - previousFov) * emilyFrameBlend(ease, dt);
    camera.updateProjectionMatrix();
    return result;
  };

  function init() {
    if (initialized) return state();
    if (!target()) return state();
    initialized = true;
    // The first visible frame uses the new neutral pose. Subsequent recenter
    // requests are delegated to the original interruptible gesture path.
    orbit.userTheta = orbit.theta = 0;
    orbit.userPhi = orbit.phi = 0;
    orbit.userRadius = orbit.radius = 6.6;
    orbit.cineTheta = orbit.cinePhi = orbit.cineRadius = 0;
    orbit.centerLocked = true; orbit.recentering = false; orbit.recenterStartedAt = 0;
    if (orbit.lookAt && orbit.lookAt.set) orbit.lookAt.set(0, 0, 0);
    if (orbit.focus) orbit.focus.active = false;
    if (typeof clearCenteredViewOffsets === 'function') clearCenteredViewOffsets();
    if (typeof particles !== 'undefined' && particles && particles.rotation) particles.rotation.set(0, 0, 0);
    if (typeof camera !== 'undefined' && camera) {
      camera.position.set(0, 0, 6.6); camera.lookAt(0, 0, 0);
      camera.rotation.z = 0;
      camera.updateMatrixWorld(true); camera.updateProjectionMatrix();
    }
    return state();
  }
  function recenter() {
    if (!initialized) init();
    target(); recenterEvents++;
    // No direct current/user pose writes here: keep original distance-aware
    // easing, momentum damping, pointer clearing and cancellation semantics.
    if (window.EmilyGestures && typeof EmilyGestures.recenter === 'function') EmilyGestures.recenter();
    return state();
  }
  function state() {
    var o = typeof orbit !== 'undefined' && orbit;
    var c = typeof camera !== 'undefined' && camera;
    return { initialized: initialized, nativeProfile: nativeProfile(), recenterEvents: recenterEvents,
      jumpBaselineGain: jumpGain(), jumpReference: 2,
      cinemaFrames: cinemaFrames, removedIdle: { theta: removed.theta, phi: removed.phi, radius: removed.radius },
      baseline: o ? { theta: o.baselineTheta, phi: o.baselinePhi, radius: o.baselineRadius } : null,
      user: o ? { theta: o.userTheta, phi: o.userPhi, radius: o.userRadius } : null,
      actual: o ? { theta: o.theta, phi: o.phi, radius: o.radius, recentering: o.recentering, centerLocked: o.centerLocked } : null,
      camera: c ? { position: c.position.toArray(), quaternion: c.quaternion.toArray(), rotation: [c.rotation.x, c.rotation.y, c.rotation.z] } : null };
  }
  window.EmilySongPose = { init: init, recenter: recenter, state: state };
})();
