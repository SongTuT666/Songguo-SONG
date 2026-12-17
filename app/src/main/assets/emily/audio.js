/*
 * Mineradio Emily audio adapter.
 * Derived from XxHuberrr/Mineradio-paused, commit d43de565acabfdc1a9c9820a27e81a98ccbebcef:
 * public/js/modules/11-main-loop.js, 03-beat/06-sonic-audio-monitor.js,
 * 05-playback/08-audio-graph-controls.js and 05-playback/14-player-controls.js.
 * Copyright (C) 2026 XxHuberrr. GPL-3.0-only; see the bundled LICENSE and NOTICE.
 * Android playback/bridge adaptation by the ParticleCoverDemo contributors.
 * Frequency analysis is native Web Audio, not an approximation of AnalyserNode.
 * SONG adaptation (2026-11-01): optional read-only ExoPlayer PCM/clock host below.
 * Sonic DSP and camera envelopes are retained. SONG routes real source-timed
 * rhythm events before the existing visual mapping; see the adaptation NOTICE.
 */
'use strict';

var audio = null, audioCtx = null, source = null, analyser = null, beatAnalyser = null, gainNode = null, audioReady = false;
var FFT_SIZE = 2048, BEAT_FFT_SIZE = 2048;
var frequencyData = new Uint8Array(FFT_SIZE / 2), timeDomainData = new Uint8Array(FFT_SIZE);
var beatFrequencyData = new Uint8Array(BEAT_FFT_SIZE / 2), beatTimeDomainData = new Uint8Array(BEAT_FFT_SIZE);
var playing = false;
var bass = 0, mid = 0, treble = 0, audioEnergy = 0, beatPulse = 0, prevEnergy = 0;
var smoothBass = 0, smoothMid = 0, smoothTreb = 0, smoothEnergy = 0;
var bassPeak = 0.12, midPeak = 0.10, treblePeak = 0.08, energyPeak = 0.10;
var beatOnsetFlag = false, scheduledBeatPulse = 0, scheduledBeatFlag = false;
var liveCamAvg = 0, liveCamPeak = 0.28, liveCamLastRaw = 0;
var lyricSunEnergy = 0, lyricSunTarget = 0, lyricSunHold = 0, lyricSunAvg = 0, lyricSunPeak = 0.55;

(function () {
  var DEFAULT_URL = 'https://appassets.androidplatform.net/audio/demo.wav';
  var title = '内置节奏示例', lastError = '', serial = 0;
  var pendingPlay = false, needsGesture = false, gestureUnlocked = false, gestureSeen = false;
  var analysisElapsed = 0, lastNotifyAt = -1000, pendingSeek = null;
  var recoveryPromise = null, recoveryCancel = null, resumeAfterRecovery = false, recoveryUserGesture = false;
  var AUDIO_FADE_IN_MS = 460, AUDIO_FADE_OUT_MS = 420, AUDIO_SILENCE_GAIN = 0.0001;
  var targetVolume = 1, audioFadeEnvelope = 1, audioFadeSerial = 0;
  var audioFadeTimer = null, audioElementFadeFrame = 0, audioAudibilityRecoveryTimers = [];
  var pausePending = false, audioPauseResolve = null, audioPausePromise = null;
  var playbackControlSerial = 0, hasPlayedCurrentSource = false;
  var pendingVisualStart = true;
  var expectedPauseEvent = null;
  var externalHost = false, externalTransportGeneration = null, externalPcmGeneration = -1;
  var externalTransport = { mediaKey: '', position: 0, duration: 0, observedAt: 0,
    playing: false, ended: false, speed: 1, seekRevision: null, clockReady: true };
  var externalQueue = [], externalSources = [], externalPartial = null, externalExpectedByte = -1;
  var externalFormat = '', externalReleased = false;
  var externalMix = null, mixMappedBatches = 0, mixContinues = 0;
  var externalRhythmSeek = 0;
  var externalSeekFence = null, externalRejectedSeekPcm = 0, externalAcceptedSeekProofs = 0;
  function rhythmEpoch() { return String(externalTransportGeneration) + ':' + externalPcmGeneration + ':' + externalTransport.mediaKey; }
  function rhythmActive() { return externalHost && !externalReleased && !!window.EmilyRhythm; }
  function rhythmTransport(reset) {
    if (!rhythmActive()) return;
    var value = { epoch: rhythmEpoch(), time: externalNow(), playing: externalTransport.playing, seekRevision: externalRhythmSeek };
    if (reset) EmilyRhythm.reset(value); else EmilyRhythm.transport(value);
  }
  function submitRhythm(beat, source, options) {
    if (!rhythmActive()) return false;
    options = Object.assign({}, options || {}, { epoch: rhythmEpoch() });
    EmilyRhythm.submit(beat, source, options); return true;
  }
  var externalDecodeScratch = new Uint8Array(0);
  var externalReceivedBytes = 0, externalScheduledFrames = 0, externalDroppedFrames = 0;
  try {
    var savedVolume = parseFloat(localStorage.getItem('apex-player-volume'));
    if (isFinite(savedVolume)) targetVolume = clampRange(savedVolume, 0, 1);
  } catch (ignored) { }

  // Upstream gain/envelope functions. Android changes only cancellation settlement and host hooks.
  function clearAudioFadeTimers() {
    if (audioFadeTimer) { clearTimeout(audioFadeTimer); audioFadeTimer = null; }
    if (audioElementFadeFrame) { cancelAnimationFrame(audioElementFadeFrame); audioElementFadeFrame = 0; }
    audioAudibilityRecoveryTimers.forEach(function (timer) { clearTimeout(timer); });
    audioAudibilityRecoveryTimers = [];
    pausePending = false;
    audioPausePromise = null;
    if (audioPauseResolve) {
      var resolve = audioPauseResolve; audioPauseResolve = null; resolve(false);
    }
  }
  function currentAudioOutputGain() {
    if (externalHost) return 0;
    if (isFinite(audioFadeEnvelope)) return clampRange(targetVolume * audioFadeEnvelope, 0, 1);
    if (audio && isFinite(audio.volume)) return clampRange(Number(audio.volume), 0, 1);
    if (gainNode && gainNode.gain && isFinite(gainNode.gain.value)) return clampRange(Number(gainNode.gain.value), 0, 1);
    return clampRange(targetVolume, 0, 1);
  }
  function audioSilentFloor() { return targetVolume > 0.001 ? AUDIO_SILENCE_GAIN : 0; }
  function normalizeAudioFadeTarget(value) {
    value = clampRange(Number(value) || 0, 0, 1);
    return value <= 0.001 ? audioSilentFloor() : value;
  }
  function writeAudioOutputGain(value) {
    if (externalHost) {
      if (gainNode && gainNode.gain) gainNode.gain.value = 0;
      return;
    }
    value = normalizeAudioFadeTarget(value);
    audioFadeEnvelope = targetVolume > 0.001 ? clampRange(value / targetVolume, 0, 1) : (value > 0.001 ? 1 : 0);
    var branchValue = gainNode && audioCtx ? Math.sqrt(value) : value;
    if (audio) { audio.muted = false; audio.volume = branchValue; }
    if (gainNode && audioCtx) {
      try {
        var now = audioCtx.currentTime || 0;
        gainNode.gain.cancelScheduledValues(now);
        gainNode.gain.setValueAtTime(branchValue, now);
      } catch (ignored) { }
    }
  }
  function holdAudioOutputGain(now) {
    var current = currentAudioOutputGain();
    if (!gainNode || !audioCtx || !gainNode.gain) return current;
    var param = gainNode.gain;
    try {
      if (typeof param.cancelAndHoldAtTime === 'function') {
        param.cancelAndHoldAtTime(now); return currentAudioOutputGain();
      }
      param.cancelScheduledValues(now); param.setValueAtTime(current, now);
    } catch (error) {
      try { param.cancelScheduledValues(now); param.setValueAtTime(current, now); } catch (ignored) { }
    }
    return current;
  }
  function setAudioOutputGainImmediate(value) {
    value = normalizeAudioFadeTarget(value);
    clearAudioFadeTimers(); writeAudioOutputGain(value);
  }
  function rampAudioOutputGain(value, durationMs) {
    value = normalizeAudioFadeTarget(value);
    durationMs = Math.max(0, Number(durationMs) || 0);
    clearAudioFadeTimers();
    var fadeTicket = audioFadeSerial;
    if (gainNode && audioCtx) holdAudioOutputGain(audioCtx.currentTime || 0);
    if (durationMs <= 0) { writeAudioOutputGain(value); return; }
    var from = currentAudioOutputGain(), started = performance.now();
    function tickAudioFade(nowMs) {
      if (fadeTicket !== audioFadeSerial) return;
      var t = durationMs ? clampRange((nowMs - started) / durationMs, 0, 1) : 1;
      var eased = 1 - Math.pow(1 - t, 3);
      writeAudioOutputGain(from + (value - from) * eased);
      if (t < 1) audioElementFadeFrame = requestAnimationFrame(tickAudioFade);
      else audioElementFadeFrame = 0;
    }
    audioElementFadeFrame = requestAnimationFrame(tickAudioFade);
  }
  function isBackgroundAudioFadeConstrained() {
    try { if (typeof isDeepBackgroundMode === 'function' && isDeepBackgroundMode()) return true; } catch (ignored) { }
    return !!document.hidden;
  }
  function ensureAudiblePlaybackGain() {
    if (!audio || audio.paused || audio.ended || !audio.src || pausePending || targetVolume <= 0.001) return false;
    if (currentAudioOutputGain() > Math.max(0.004, targetVolume * 0.10)) return false;
    setAudioOutputGainImmediate(targetVolume);
    return true;
  }
  function scheduleAudioAudibilityRecovery() {
    audioAudibilityRecoveryTimers.forEach(function (timer) { clearTimeout(timer); });
    audioAudibilityRecoveryTimers = [];
    if (targetVolume <= 0.001) return;
    var fadeTicket = audioFadeSerial, sourceTicket = serial;
    [520, 1400, 3200].forEach(function (delay) {
      audioAudibilityRecoveryTimers.push(setTimeout(function () {
        if (fadeTicket !== audioFadeSerial || sourceTicket !== serial) return;
        ensureAudiblePlaybackGain();
      }, delay));
    });
  }
  function preparePlaybackFadeIn() { audioFadeSerial++; setAudioOutputGainImmediate(0); }
  function startPlaybackFadeIn() {
    audioFadeSerial++;
    if (targetVolume <= 0.001) { setAudioOutputGainImmediate(0); return; }
    if (isBackgroundAudioFadeConstrained()) { setAudioOutputGainImmediate(targetVolume); return; }
    rampAudioOutputGain(targetVolume, AUDIO_FADE_IN_MS);
    scheduleAudioAudibilityRecovery();
  }
  function restorePlaybackGain() { audioFadeSerial++; setAudioOutputGainImmediate(targetVolume); }
  function fadeOutAndPauseAudio() {
    if (!audio || audio.paused) return Promise.resolve(false);
    var fadeTicket = ++audioFadeSerial;
    rampAudioOutputGain(0, AUDIO_FADE_OUT_MS);
    pausePending = true;
    audioPausePromise = new Promise(function (resolve) {
      audioPauseResolve = resolve;
      audioFadeTimer = setTimeout(function () {
        audioFadeTimer = null;
        if (fadeTicket !== audioFadeSerial || !audio) {
          audioPauseResolve = null; pausePending = false; audioPausePromise = null; resolve(false); return;
        }
        audioPauseResolve = null; pausePending = false; audioPausePromise = null;
        try { pauseMediaElement('intent'); } catch (error) { console.warn('[EmilyPause]', error); }
        setAudioOutputGainImmediate(0);
        notify(true); resolve(true);
      }, AUDIO_FADE_OUT_MS + 80);
    });
    notify(true);
    return audioPausePromise;
  }

  // The archive's preset-0 audio defaults, also used by the retained Sonic analysis core.
  function audioFx() {
    var f = typeof fx !== 'undefined' && fx ? fx : {};
    var defaults = { sonicAudioMonitorEnabled: true, sonicAudioAutoTrack: true,
      sonicAudioSensitivity: 100, sonicAudioBandStart: 1, sonicAudioBandEnd: 4,
      sonicAudioThreshold: 32, sonicAudioPulseStrength: 62 };
    Object.keys(defaults).forEach(function (key) { if (f[key] == null) f[key] = defaults[key]; });
    return f;
  }

  function state() {
    return { title: title, duration: audio && isFinite(audio.duration) ? audio.duration : 0,
      currentTime: audio && isFinite(audio.currentTime) ? audio.currentTime : 0,
      playing: !!(playing && audio && !audio.paused && !audio.ended),
      ready: !!(audio && audio.readyState >= 2), error: lastError,
      recovering: !!recoveryPromise,
      fadingOut: pausePending, outputGain: currentAudioOutputGain(), targetVolume: targetVolume,
      needsGesture: needsGesture, gestureUnlocked: gestureUnlocked, gestureSeen: gestureSeen,
      audioContextState: audioCtx ? audioCtx.state : 'uninitialized',
      beatMap: window.EmilyBeatMap ? EmilyBeatMap.state() : null,
      bass: bass, mid: mid, high: treble, energy: audioEnergy, beat: beatPulse };
  }

  function notify(force) {
    // SONG's external observer is included in the opt-in complete host snapshot.
    // The standalone demo retains its original partial audio-state notifications.
    if (externalHost) return;
    var now = performance.now();
    if (!force && now - lastNotifyAt < 150) return;
    lastNotifyAt = now;
    try {
      if (window.Android && typeof window.Android.onState === 'function')
        window.Android.onState(JSON.stringify(state()));
    } catch (ignored) { }
  }

  function mediaError() {
    if (!audio || !audio.error) return '音频加载失败';
    var labels = { 1: '音频读取已取消', 2: '无法读取本地音频数据', 3: '设备无法解码这个音频文件', 4: '音频格式或地址不受支持' };
    return labels[audio.error.code] || '音频播放失败';
  }

  function resetAnalysis(time, carry) {
    rhythmTransport(true);
    analysisElapsed = 0;
    frequencyData.fill(0); beatFrequencyData.fill(0);
    timeDomainData.fill(128); beatTimeDomainData.fill(128);
    if (typeof resetAudioVisualState === 'function') resetAudioVisualState({preserveEnvelope: !!carry});
    else {
      if (!carry) {
        bass = mid = treble = audioEnergy = beatPulse = prevEnergy = 0;
        smoothBass = smoothMid = smoothTreb = smoothEnergy = 0;
        bassPeak = 0.12; midPeak = 0.10; treblePeak = 0.08; energyPeak = 0.10;
      }
      scheduledBeatPulse = 0; scheduledBeatFlag = beatOnsetFlag = false;
    }
    // Keep only the measured band envelopes and the spring already in flight.
    // Neither a queued beat nor an onset from the previous song may fire on B.
    if (carry) beatPulse = 0;
    if (typeof resetRealtimeBeatEngine === 'function') resetRealtimeBeatEngine();
    if (carry && typeof resetBeatCameraSync === 'function') resetBeatCameraSync(time || 0,{preserveMomentum:true});
    else if (typeof syncBeatCameraToTime === 'function') syncBeatCameraToTime(time || 0);
    if (typeof syncBeatMapPlaybackCursor === 'function' && currentBeatMap)
      syncBeatMapPlaybackCursor(time || 0, true);
    if (typeof sonicAudioResetTransientState === 'function') sonicAudioResetTransientState(null);
    if (typeof sonicAudioMonitorState !== 'undefined') {
      sonicAudioMonitorState.prev.fill(0);
      sonicAudioMonitorState.smooth = {};
      sonicAudioMonitorState.frame = null;
      sonicAudioMonitorState.lastAudioTime = time || 0;
    }
  }

  function ensureElement() {
    if (externalHost) return audio;
    if (audio) return audio;
    audio = document.createElement('audio');
    audio.preload = 'auto'; audio.crossOrigin = 'anonymous';
    audio.playsInline = true; audio.setAttribute('playsinline', '');
    audio.setAttribute('webkit-playsinline', '');
    audio.style.display = 'none';
    (document.body || document.documentElement).appendChild(audio);
    audio.addEventListener('loadedmetadata', function () {
      if (pendingSeek != null) {
        var seek = pendingSeek; pendingSeek = null;
        try { audio.currentTime = Math.min(seek, isFinite(audio.duration) ? audio.duration : seek); } catch (ignored) { }
      }
      notify(true);
    });
    ['loadeddata', 'canplay', 'durationchange', 'timeupdate', 'waiting', 'stalled'].forEach(function (event) {
      audio.addEventListener(event, function () { notify(event !== 'timeupdate'); });
    });
    audio.addEventListener('play', function () { expectedPauseEvent = null; playing = true; lastError = ''; notify(true); });
    audio.addEventListener('playing', function () {
      playing = true;
      needsGesture = !!(audioCtx && audioCtx.state !== 'running');
      if (!needsGesture) pendingPlay = false;
      notify(true);
    });
    audio.addEventListener('pause', function () {
      // A queued old-source pause event can arrive after a new play has already won.
      if (!audio.paused && !audio.ended) return;
      var ownPause = expectedPauseEvent && expectedPauseEvent.serial === serial;
      expectedPauseEvent = null;
      playing = false; pendingVisualStart = true;
      // Intent pause already emitted its one ripple; source/host pauses already cancelled.
      if (!ownPause && window.EmilyTransitions && typeof EmilyTransitions.cancel === 'function') EmilyTransitions.cancel();
      notify(true);
    });
    audio.addEventListener('ended', function () {
      if (!audio.ended) return;
      playing = false; pendingPlay = false; pendingVisualStart = true;
      if (window.EmilyTransitions && typeof EmilyTransitions.cancel === 'function') EmilyTransitions.cancel();
      notify(true);
    });
    audio.addEventListener('seeked', function () { resetAnalysis(audio.currentTime); notify(true); });
    audio.addEventListener('error', function () {
      if (!audio.error) return;
      lastError = mediaError(); playing = false; pendingPlay = false; pendingVisualStart = true; notify(true);
      if (window.EmilyTransitions && typeof EmilyTransitions.cancel === 'function') EmilyTransitions.cancel();
    });
    return audio;
  }

  function ensureGraph(rebuildAnalysers) {
    if (externalHost) return ensureExternalGraph();
    ensureElement();
    if (!audioCtx) {
      var Ctor = window.AudioContext || window.webkitAudioContext;
      if (!Ctor) throw new Error('此 WebView 不支持 Web Audio');
      audioCtx = new Ctor();
      source = audioCtx.createMediaElementSource(audio);
      audioCtx.addEventListener('statechange', function () {
        needsGesture = pendingPlay && audioCtx.state !== 'running';
        if (audioCtx.state === 'running') gestureUnlocked = true;
        if (audioCtx.state === 'running' && !audio.paused) pendingPlay = false;
        notify(true);
      });
    }
    if (!analyser || rebuildAnalysers) {
      source.disconnect();
      if (analyser) analyser.disconnect();
      if (beatAnalyser) beatAnalyser.disconnect();
      if (gainNode) gainNode.disconnect();
      analyser = audioCtx.createAnalyser();
      beatAnalyser = audioCtx.createAnalyser();
      gainNode = audioCtx.createGain();
      analyser.fftSize = FFT_SIZE; analyser.smoothingTimeConstant = 0.58;
      beatAnalyser.fftSize = BEAT_FFT_SIZE; beatAnalyser.smoothingTimeConstant = 0.10;
      source.connect(analyser); source.connect(beatAnalyser);
      analyser.connect(gainNode); gainNode.connect(audioCtx.destination);
      writeAudioOutputGain(currentAudioOutputGain());
      audioReady = true;
    }
  }

  function requestPlay(userGesture, recoveryAttempted) {
    if (externalHost) return Promise.resolve(state());
    // Sticky until the winning play promise completes: reentrant requests must not lose this edge.
    if (!audio || audio.paused || audio.ended || pausePending || !hasPlayedCurrentSource) pendingVisualStart = true;
    if (recoveryPromise && !recoveryAttempted) {
      resumeAfterRecovery = true;
      recoveryUserGesture = recoveryUserGesture || !!userGesture;
      return recoveryPromise;
    }
    // A foregrounded Android media pipeline may retain an error although its local URL is valid.
    // Recreate the same element's pipeline once, then retry playback without re-running analysis.
    if (audio && audio.error && !recoveryAttempted) return recover(true, userGesture);
    var ticket = serial;
    var controlTicket = ++playbackControlSerial;
    var fastResume = hasPlayedCurrentSource && !recoveryAttempted;
    pendingPlay = true; lastError = '';
    if (userGesture || (navigator.userActivation && navigator.userActivation.isActive)) gestureSeen = true;
    try {
      ensureGraph(false);
      // Match upstream's fast manual resume; a first start/recovery uses its ordinary fade-in.
      if (fastResume) restorePlaybackGain();
      else preparePlaybackFadeIn();
      // Start both in the same gesture task; awaiting resume() first can lose transient activation.
      var resume = audioCtx.state === 'suspended' ? audioCtx.resume() : Promise.resolve();
      var start = audio.play();
      needsGesture = audioCtx.state !== 'running';
      return Promise.all([resume, start]).then(function () {
        if (ticket !== serial || controlTicket !== playbackControlSerial || audio.paused) return state();
        needsGesture = audioCtx.state !== 'running';
        if (!needsGesture) gestureUnlocked = true;
        if (!needsGesture) pendingPlay = false;
        hasPlayedCurrentSource = true;
        if (!fastResume) startPlaybackFadeIn();
        if (pendingVisualStart) {
          pendingVisualStart = false;
          if (window.EmilyTransitions && typeof EmilyTransitions.onPlaybackResume === 'function')
            EmilyTransitions.onPlaybackResume();
        }
        if (window.EmilyLyrics && typeof EmilyLyrics.onPlaybackResume === 'function')
          EmilyLyrics.onPlaybackResume(fastResume ? 'manual-resume-fast' : 'playback-started');
        notify(true); return state();
      }).catch(function (error) {
        if (ticket !== serial || controlTicket !== playbackControlSerial || error.name === 'AbortError') return state();
        if (error.name === 'NotAllowedError') needsGesture = true;
        else { lastError = error.message || '音频播放失败'; pendingPlay = false; }
        playing = !audio.paused;
        restorePlaybackGain();
        notify(true); return state();
      });
    } catch (error) {
      pendingPlay = false; playing = false; lastError = error.message || String(error);
      notify(true); return Promise.resolve(state());
    }
  }

  function load(url, nextTitle, autoplay) {
    if (externalHost) return Promise.resolve(state());
    var hadSource = !!(audio && (audio.currentSrc || audio.src));
    if (recoveryCancel) recoveryCancel();
    resumeAfterRecovery = false;
    serial++;
    playbackControlSerial++;
    hasPlayedCurrentSource = false;
    pendingVisualStart = true;
    if (window.EmilyTransitions && typeof EmilyTransitions.cancel === 'function') EmilyTransitions.cancel();
    if (window.EmilyTransitions && typeof EmilyTransitions.onTrackChange === 'function')
      EmilyTransitions.onTrackChange({ initial: !hadSource });
    audioFadeSerial++; setAudioOutputGainImmediate(0);
    if (window.EmilyBeatMap) EmilyBeatMap.reset();
    pendingPlay = false; pendingSeek = null;
    ensureElement(); pauseMediaElement('load'); playing = false;
    title = nextTitle || '内置节奏示例'; lastError = ''; needsGesture = false;
    try {
      ensureGraph(true);
      audio.src = url || DEFAULT_URL;
      audio.load();
      resetAnalysis(0);
      if (typeof resetCinemaTrackProfile === 'function') resetCinemaTrackProfile({ name: title });
      if (window.EmilyBeatMap) EmilyBeatMap.load(audio.src, serial);
      notify(true);
      return autoplay === false ? Promise.resolve(state()) : requestPlay(false);
    } catch (error) {
      lastError = error.message || String(error); notify(true); return Promise.resolve(state());
    }
  }

  function pause() {
    if (externalHost) return Promise.resolve(state());
    pendingVisualStart = true;
    resumeAfterRecovery = false;
    pendingPlay = false; needsGesture = false;
    playbackControlSerial++;
    if (pausePending && audioPausePromise) return audioPausePromise.then(function () { return state(); });
    if (!audio || audio.paused || recoveryPromise) return Promise.resolve(pauseImmediately());
    if (window.EmilyTransitions && typeof EmilyTransitions.onPlaybackPause === 'function')
      EmilyTransitions.onPlaybackPause();
    return fadeOutAndPauseAudio().then(function () { return state(); });
  }

  function pauseImmediately() {
    if (externalHost) return state();
    pendingVisualStart = true;
    if (window.EmilyTransitions && typeof EmilyTransitions.cancel === 'function') EmilyTransitions.cancel();
    resumeAfterRecovery = false;
    pendingPlay = false; needsGesture = false;
    playbackControlSerial++;
    audioFadeSerial++; setAudioOutputGainImmediate(0);
    pauseMediaElement('immediate');
    playing = false; notify(true); return state();
  }

  function recover(autoplay, userGesture) {
    if (externalHost) { resumeExternalGraph(); return Promise.resolve(state()); }
    if (recoveryPromise) {
      if (autoplay) resumeAfterRecovery = true;
      recoveryUserGesture = recoveryUserGesture || !!userGesture;
      return recoveryPromise;
    }
    if (!audio || !audio.error) return autoplay ? requestPlay(!!userGesture, true) : Promise.resolve(state());
    var savedSource = audio.currentSrc || audio.src;
    if (!savedSource) return Promise.resolve(state());
    var savedPosition = isFinite(audio.currentTime) ? Math.max(0, audio.currentTime) : 0;
    var ticket = ++serial;
    playbackControlSerial++;
    hasPlayedCurrentSource = false;
    pendingVisualStart = true;
    if (window.EmilyTransitions && typeof EmilyTransitions.cancel === 'function') EmilyTransitions.cancel();
    audioFadeSerial++; setAudioOutputGainImmediate(0);
    resumeAfterRecovery = !!autoplay;
    recoveryUserGesture = !!userGesture;
    pendingPlay = false; needsGesture = false; lastError = '';
    pauseMediaElement('recover'); playing = false;
    pendingSeek = savedPosition;
    var resolveRecovery, done = false, timer;
    recoveryPromise = new Promise(function (resolve) { resolveRecovery = resolve; });
    var result = recoveryPromise;
    function finish(ok, cancelled) {
      if (done) return;
      done = true;
      clearTimeout(timer);
      audio.removeEventListener('loadedmetadata', onMetadata);
      audio.removeEventListener('error', onRecoveryError);
      recoveryPromise = null; recoveryCancel = null;
      if (cancelled || ticket !== serial) { resolveRecovery(state()); return; }
      if (!ok) {
        resumeAfterRecovery = false;
        pendingSeek = null;
        pendingPlay = false; playing = false;
        if (!lastError) lastError = audio.error ? mediaError() : '音频恢复超时，请重新选择文件';
        notify(true); resolveRecovery(state()); return;
      }
      lastError = '';
      var resume = resumeAfterRecovery, gesture = recoveryUserGesture;
      resumeAfterRecovery = false;
      notify(true);
      if (resume) requestPlay(gesture, true).then(resolveRecovery);
      else resolveRecovery(state());
    }
    function onMetadata() {
      // The element's original loadedmetadata listener consumes pendingSeek before this listener.
      // Seeking preserves currentBeatMap; the ordinary seeked handler only realigns its cursors.
      finish(true, false);
    }
    function onRecoveryError() { finish(false, false); }
    recoveryCancel = function () { finish(false, true); };
    audio.addEventListener('loadedmetadata', onMetadata);
    audio.addEventListener('error', onRecoveryError);
    timer = setTimeout(function () { finish(false, false); }, 15000);
    try {
      audio.src = savedSource;
      audio.load();
      notify(true);
    } catch (error) {
      lastError = error.message || String(error);
      finish(false, false);
    }
    return result;
  }

  function pauseMediaElement(reason) {
    if (externalHost) return;
    if (!audio) return;
    // A pause() on an already paused element emits no event. Clear any obsolete expectation.
    expectedPauseEvent = audio.paused ? null : { serial: serial, reason: reason };
    audio.pause();
  }

  function seek(seconds) {
    if (externalHost) return state();
    seconds = Math.max(0, Number(seconds) || 0);
    ensureElement();
    if (audio.readyState < 1) pendingSeek = seconds;
    else {
      try { audio.currentTime = Math.min(seconds, isFinite(audio.duration) ? audio.duration : seconds); }
      catch (error) { lastError = error.message || '暂时无法跳转'; }
    }
    resetAnalysis(seconds); notify(true); return state();
  }

  function writeUniforms() {
    if (typeof uniforms === 'undefined' || !uniforms) return;
    if (uniforms.uBass) uniforms.uBass.value = bass;
    if (uniforms.uMid) uniforms.uMid.value = mid;
    if (uniforms.uTreble) uniforms.uTreble.value = treble;
    if (uniforms.uBeat) uniforms.uBeat.value = beatPulse;
    if (uniforms.uEnergy) uniforms.uEnergy.value = audioEnergy;
  }

  function step(dt, snapshot) {
    dt = Math.max(0.001, Math.min(0.1, Number(dt) || 1 / 60));
    beatOnsetFlag = false;
    analysisElapsed += dt;
    if (analysisElapsed + 0.0001 < 1 / 60) { writeUniforms(); notify(false); return snapshot === false ? null : state(); }
    var audioStepDt = analysisElapsed;
    // This elapsed interval has been consumed. Reusing its phase remainder counts time twice.
    // Retain the Android adapter's 60 Hz target/tolerance, with upstream pendingDt-reset semantics.
    analysisElapsed = 0;
    var f = audioFx();
    var sonicAudioFrame = null;
    if (analyser && playing && audio && !audio.paused) {
      analyser.getByteFrequencyData(frequencyData);
      analyser.getByteTimeDomainData(timeDomainData);
      var rms = 0;
      for (var j = 0; j < timeDomainData.length; j++) {
        var tv = (timeDomainData[j] - 128) / 128;
        rms += tv * tv;
      }
      rms = Math.sqrt(rms / timeDomainData.length);
      var sr = audioCtx.sampleRate;
      var subKick = beatBandRms(frequencyData, sr, FFT_SIZE, 38, 74);
      var kickCore = beatBandRms(frequencyData, sr, FFT_SIZE, 52, 165);
      var kickBody = beatBandRms(frequencyData, sr, FFT_SIZE, 165, 420);
      var bKick = Math.min(1, kickCore * 0.86 + subKick * 0.42 + kickBody * 0.10);
      var voc = beatBandRms(frequencyData, sr, FFT_SIZE, 420, 2600);
      var mInst = beatBandRms(frequencyData, sr, FFT_SIZE, 2600, 6200);
      var tHigh = beatBandRms(frequencyData, sr, FFT_SIZE, 6200, Math.min(16000, sr / 2));
      bassPeak = Math.max(bassPeak * 0.994, bKick, 0.030);
      midPeak = Math.max(midPeak * 0.993, mInst, 0.026);
      treblePeak = Math.max(treblePeak * 0.992, tHigh, 0.018);
      energyPeak = Math.max(energyPeak * 0.995, rms, 0.030);
      var rb = Math.min(1, Math.pow(bKick / Math.max(0.038, bassPeak * 0.66), 0.78));
      var rm = Math.min(1, Math.pow(mInst / Math.max(0.025, midPeak * 0.70), 0.86));
      var rt = Math.min(1, Math.pow(tHigh / Math.max(0.020, treblePeak * 0.74), 0.92));
      var re = Math.min(1, Math.pow(rms / Math.max(0.034, energyPeak * 0.68), 0.82));
      var bassOnset = Math.max(0, rb - smoothBass);
      var energyOnset = Math.max(0, re - prevEnergy);
      prevEnergy = prevEnergy * 0.88 + re * 0.12;
      var realtimeBeat = processRealtimeBeatEngine(audioStepDt);
      if (realtimeBeat && realtimeBeat.hit) {
        var beatMapReadyForCamera = currentBeatMap && currentBeatMap.cameraBeats && currentBeatMap.cameraBeats.length >= 4;
        var waitingForBeatMap = !beatMapReadyForCamera
          && ((typeof beatMapBusy !== 'undefined' && beatMapBusy)
            || (typeof beatAnalysisTimer !== 'undefined' && beatAnalysisTimer) || audio.currentTime < 18);
        var liveKickFrame = realtimeBeat.low > 0.42 && rb > 0.34 && bassOnset > 0.048 && energyOnset > 0.008;
        var liveStrongHit = realtimeBeat.confidence > 0.62 && realtimeBeat.strength > 0.54 && realtimeBeat.score > 0.44 && liveKickFrame;
        var liveTempoHit = realtimeBeat.tempoAssist && realtimeBeat.confidence > 0.62 && realtimeBeat.strength > 0.50 && realtimeBeat.low > 0.40 && bassOnset > 0.036;
        var liveFallbackOk = waitingForBeatMap ? liveStrongHit || liveTempoHit
          : realtimeBeat.confidence > 0.68 && realtimeBeat.strength > 0.62 && realtimeBeat.low > 0.44 && (liveKickFrame || realtimeBeat.score > 0.52);
        if ((!beatMapReadyForCamera || rhythmActive()) && liveFallbackOk) {
          var liveBeat = { time: realtimeBeat.time, strength: realtimeBeat.strength,
            confidence: realtimeBeat.confidence, low: realtimeBeat.low, body: realtimeBeat.body,
            snap: realtimeBeat.snap, mass: realtimeBeat.mass, sharpness: realtimeBeat.sharpness,
            combo: realtimeBeat.combo,
            impact: clamp01(realtimeBeat.strength * 0.46 + realtimeBeat.confidence * 0.20 + realtimeBeat.low * 0.28),
            preview: waitingForBeatMap, primary: true, dj: false };
          var previewPulseScale = waitingForBeatMap ? 0.68 : 1;
          var rtPulse = Math.min(waitingForBeatMap ? 0.56 : 0.76,
            realtimeBeat.strength * (realtimeBeat.tempoAssist ? 0.76 : 0.84) * previewPulseScale);
          if (rhythmActive()) {
            liveBeat.songPulse = rtPulse; submitRhythm(liveBeat, 'live');
          } else {
            scheduleBeatCamera(liveBeat, 'live');
            if (rtPulse > beatPulse + 0.09) beatOnsetFlag = true;
            beatPulse = Math.max(beatPulse, rtPulse);
          }
        }
      } else if (bassOnset > 0.075 && rb > 0.32 && energyOnset > 0.020) {
        beatPulse = Math.max(beatPulse, Math.min(0.12, bassOnset * 0.18));
      }
      beatPulse *= Math.pow(0.36, audioStepDt);
      // Original tick location: scheduled pulses are merged after live detection and its decay.
      if (window.EmilyBeatMap) EmilyBeatMap.step(audioStepDt);
      if (rhythmActive()) { rhythmTransport(false); EmilyRhythm.tick(audio.currentTime); }
      if (scheduledBeatFlag) { beatOnsetFlag = true; scheduledBeatFlag = false; }
      if (scheduledBeatPulse > beatPulse) beatPulse = scheduledBeatPulse;
      scheduledBeatPulse *= Math.pow(0.32, audioStepDt);
      if (typeof stepSonicAudioMonitor === 'function') {
        var sonicMonitorFrame = stepSonicAudioMonitor(frequencyData, audioStepDt, {
          fx: f, playing: true, beat: beatPulse, sampleRate: sr, fftSize: FFT_SIZE, currentTime: audio.currentTime });
        if (f.sonicAudioMonitorEnabled !== false) sonicAudioFrame = sonicMonitorFrame;
      } else if (f.sonicAudioMonitorEnabled !== false && typeof getSonicAudioMonitorSnapshot === 'function') {
        sonicAudioFrame = getSonicAudioMonitorSnapshot().frame;
      }
      function env(previous, next, attack, release) { return previous + (next - previous) * (next > previous ? attack : release); }
      smoothBass = env(smoothBass, Math.min(0.82, rb * 0.78 + re * 0.025), 0.28, 0.075);
      smoothMid = env(smoothMid, Math.min(0.68, rm * 0.64 + re * 0.025), 0.18, 0.060);
      smoothTreb = env(smoothTreb, Math.min(0.56, rt * 0.54), 0.18, 0.055);
      smoothEnergy = env(smoothEnergy, Math.min(0.72, re), 0.16, 0.055);
      var sample = { energy: re, low: rb, vocal: voc, melody: rm, lowOnset: bassOnset, energyOnset: energyOnset };
      if (sonicAudioFrame && sonicAudioFrame.sonicDetailed) {
        var sonicLowDrive = clamp01((Number(sonicAudioFrame.subBass) || 0) * 0.58
          + (Number(sonicAudioFrame.bass) || 0) * 0.78 + (Number(sonicAudioFrame.lowMid) || 0) * 0.26
          + (Number(sonicAudioFrame.kickEnvelope) || 0) * 0.24);
        var sonicLowOnset = clampRange((Number(sonicAudioFrame.kickFlux) || 0) * 0.14
          + (Number(sonicAudioFrame.kickOnset) || 0) * 0.065 + (Number(sonicAudioFrame.triggerPulse) || 0) * 0.085, 0, 0.18);
        var sonicEnergyDrive = clamp01((Number(sonicAudioFrame.energy) || 0) * 0.88 + sonicLowOnset * 0.74);
        sample.energy = Math.max(sample.energy, sonicEnergyDrive);
        sample.low = Math.max(sample.low, sonicLowDrive);
        sample.lowOnset = Math.max(sample.lowOnset, sonicLowOnset);
        sample.energyOnset = Math.max(sample.energyOnset, sonicLowOnset * 0.62);
      }
      updateCinemaDynamics(Math.max(re, sample.energy * 0.92), Math.max(rb, sample.low * 0.90));
      updateCinemaTrackProfile(sample);
      // Upstream 11-main-loop.js L506-520: sustained chorus/high-register lyric sunlight.
      var sunEnergy = clamp01((smoothEnergy - 0.18) / 0.38);
      var sunVoice = clamp01((voc - 0.11) / 0.34);
      var sunMelody = clamp01((smoothMid - 0.16) / 0.27);
      var sunAir = clamp01((smoothTreb - 0.105) / 0.17);
      var sunRaw = clamp01(sunEnergy * 0.36 + sunVoice * 0.18 + sunMelody * 0.26 + sunAir * 0.20);
      sunRaw = sunRaw * sunRaw * (3 - 2 * sunRaw);
      lyricSunAvg += (sunRaw - lyricSunAvg) * 0.006;
      lyricSunPeak = Math.max(0.48, lyricSunPeak * 0.9985, sunRaw);
      var sunThreshold = Math.max(0.78, lyricSunAvg + 0.20, lyricSunPeak * 0.74);
      var sunGate = clamp01((sunRaw - sunThreshold) / Math.max(0.08, 1.0 - sunThreshold));
      sunGate = sunGate * sunGate * (3 - 2 * sunGate);
      lyricSunHold += (sunGate - lyricSunHold) * (sunGate > lyricSunHold ? 0.035 : 0.014);
      lyricSunTarget = lyricSunHold > 0.16 ? clamp01((lyricSunHold - 0.16) / 0.84) : 0;
      lyricSunEnergy += (lyricSunTarget - lyricSunEnergy) * (lyricSunTarget > lyricSunEnergy ? 0.075 : 0.030);
    } else {
      var idleDecay = Math.max(1, audioStepDt * 60);
      if (typeof stepSonicAudioMonitor === 'function') stepSonicAudioMonitor(null, audioStepDt, { fx: f, playing: false });
      smoothBass *= Math.pow(0.91, idleDecay); smoothMid *= Math.pow(0.91, idleDecay);
      smoothTreb *= Math.pow(0.91, idleDecay); smoothEnergy *= Math.pow(0.91, idleDecay);
      beatPulse *= Math.pow(0.82, idleDecay);
      liveCamAvg *= Math.pow(0.94, idleDecay);
      liveCamPeak = Math.max(0.28, liveCamPeak * Math.pow(0.98, idleDecay));
      liveCamLastRaw *= Math.pow(0.80, idleDecay);
      lyricSunTarget = 0;
      lyricSunHold *= Math.pow(0.90, idleDecay);
      lyricSunEnergy *= Math.pow(0.92, idleDecay);
      lyricSunAvg *= Math.pow(0.995, idleDecay);
      lyricSunPeak = Math.max(0.48, lyricSunPeak * Math.pow(0.997, idleDecay));
    }
    audioEnergy = Math.max(smoothEnergy, beatPulse * 0.30);
    // Keep the reference analyser gain for lyrics/camera. Surface displacement
    // owns the user's amplitude exactly once, in the cover vertex shader.
    var audioIntensity = 0.85;
    bass = Math.min(0.90, smoothBass * 1.05 + beatPulse * 0.18) * audioIntensity;
    mid = Math.min(0.72, smoothMid * 1.12) * audioIntensity;
    treble = Math.min(0.62, smoothTreb * 1.20) * audioIntensity;
    if (rhythmActive() && playing && audio && !audio.paused) {
      var timbre = EmilyRhythm.sample(audio.currentTime);
      // Small source-timed accents use the existing wrinkle/fine-jitter inputs.
      // High-only attacks never become a large camera or whole-stage hit.
      mid = Math.min(.72 * audioIntensity, mid + timbre.wideImpact * .045 * audioIntensity);
      treble = Math.min(.62 * audioIntensity, treble + timbre.highImpact * .055 * audioIntensity);
    }
    writeUniforms(); notify(false); return snapshot === false ? null : state();
  }

  // Production host boundary. Original analysers retain the continuous visual
  // bands; source-timed transient routing above augments their impact timing.
  // The native ExoPlayer remains the sole audible player and source of media time.
  function externalNow() {
    var t = externalTransport.position;
    if (externalTransport.playing && !externalTransport.ended && externalTransport.clockReady !== false)
      t += Math.min(0.25, Math.max(0, performance.now() - externalTransport.observedAt) / 1000) * externalTransport.speed;
    return Math.max(0, externalTransport.duration > 0 ? Math.min(t, externalTransport.duration) : t);
  }

  function externalState() {
    return { transportGeneration: externalTransportGeneration, pcmGeneration: externalPcmGeneration,
      receivedBytes: externalReceivedBytes, scheduledFrames: externalScheduledFrames,
      droppedFrames: externalDroppedFrames, pendingChunks: externalQueue.length,
      activeSources: externalSources.length, outputGain: 0,
      mixMappedBatches: mixMappedBatches, mixContinues: mixContinues,
      mediaKey: externalTransport.mediaKey, currentTime: externalNow(),
      clockReady: externalTransport.clockReady,
      seekPcmFence: { active: !!externalSeekFence, floor: externalSeekFence ? externalSeekFence.generation : null,
        targetStampMs: externalSeekFence ? externalSeekFence.stamp : null, acceptedProofs: externalAcceptedSeekProofs,
        rejectedBatches: externalRejectedSeekPcm },
      contextState: audioCtx ? audioCtx.state : 'uninitialized',
      fftSize: analyser ? analyser.fftSize : 0,
      smoothing: analyser ? analyser.smoothingTimeConstant : 0,
      beatSmoothing: beatAnalyser ? beatAnalyser.smoothingTimeConstant : 0,
      rhythm: rhythmActive() ? EmilyRhythm.state() : null };
  }

  function stopExternalSources(preserve) {
    var t = externalNow();
    var old = externalSources;
    externalSources = [];
    old.forEach(function (entry) {
      if (preserve && entry.end > t) externalQueue.push(entry);
      try { entry.node.onended = null; entry.node.stop(); entry.node.disconnect(); } catch (ignored) { }
      entry.node = null;
    });
    externalQueue.sort(function (a, b) { return a.start - b.start; });
  }

  function clearExternalPcm(resetDsp, carry, keepScheduled) {
    if (!keepScheduled) stopExternalSources(false);
    externalQueue = []; externalPartial = null; externalExpectedByte = -1; externalFormat = '';
    if (resetDsp) resetAnalysis(externalNow(), carry);
  }

  function ensureExternalGraph() {
    if (externalReleased) return;
    if (!audioCtx || audioCtx.state === 'closed') {
      var Ctor = window.AudioContext || window.webkitAudioContext;
      if (!Ctor) throw new Error('此 WebView 不支持 Web Audio');
      try { audioCtx = new Ctor({ latencyHint: 'interactive' }); }
      catch (ignored) { audioCtx = new Ctor(); }
      audioCtx.addEventListener('statechange', function () {
        if (!externalHost || !audioCtx) return;
        if (!externalTransport.playing && audioCtx.state === 'running') {
          var suspend = audioCtx.suspend();
          if (suspend && suspend.catch) suspend.catch(function () {});
          needsGesture = false;
          return;
        }
        needsGesture = externalTransport.playing && audioCtx.state !== 'running';
        if (audioCtx.state === 'running') { gestureUnlocked = true; scheduleExternalPcm(); }
      });
      analyser = audioCtx.createAnalyser(); beatAnalyser = audioCtx.createAnalyser();
      analyser.fftSize = FFT_SIZE; analyser.smoothingTimeConstant = 0.58;
      beatAnalyser.fftSize = BEAT_FFT_SIZE; beatAnalyser.smoothingTimeConstant = 0.10;
      gainNode = audioCtx.createGain();
      // Immutable analysis-only route. No HTMLAudioElement or audible output is used.
      gainNode.gain.value = 0;
      analyser.connect(gainNode); gainNode.connect(audioCtx.destination);
      audioReady = true;
    }
    return audioCtx;
  }

  function resumeExternalGraph() {
    var ctx = ensureExternalGraph();
    if (!ctx) return;
    if (ctx.state === 'suspended') {
      var resume = ctx.resume();
      if (resume && resume.catch) resume.catch(function () { needsGesture = true; });
    }
    needsGesture = ctx.state !== 'running';
  }

  function bindExternal(initial) {
    externalHost = true; externalReleased = false;
    pendingPlay = false; pendingVisualStart = false; pausePending = false;
    playbackControlSerial++; audioFadeSerial++; clearAudioFadeTimers();
    if (recoveryCancel) recoveryCancel();
    if (audio && typeof audio.pause === 'function') {
      try { audio.pause(); audio.removeAttribute('src'); audio.load(); } catch (ignored) { }
    }
    audio = { get currentTime() { return externalNow(); },
      get duration() { return externalTransport.duration; },
      get paused() { return !externalTransport.playing; },
      get ended() { return externalTransport.ended; },
      get readyState() { return externalTransport.mediaKey ? 2 : 0; },
      get src() { return externalTransport.mediaKey ? 'native-pcm:' + externalTransport.mediaKey : ''; },
      get currentSrc() { return this.src; }, volume: 0, muted: true, error: null };
    if (initial && initial.playing) ensureExternalGraph();
    if (window.EmilyRhythm) EmilyRhythm.configure({
      lookahead: beatCam.lookahead,
      camera: function (beat, source) { scheduleBeatCamera(window.SongStage ? SongStage.camera(beat) : beat, source === 'native' ? 'live' : source); },
      pulse: function (beat) {
        if (isFinite(beat.songPulse)) { scheduledBeatPulse = Math.max(scheduledBeatPulse, beat.songPulse); scheduledBeatFlag = true; }
        else triggerScheduledBeat(beat);
      }
    });
    updateExternal(initial || {});
    return state();
  }

  function updateExternal(next) {
    if (!externalHost || externalReleased) return state();
    next = next || {};
    if (window.EmilySongClock && !EmilySongClock.acceptTransport(next)) return state();
    var previousPlaying = externalTransport.playing;
    var before = externalNow();
    var hasPosition = isFinite(next.positionMs);
    var position = hasPosition ? Math.max(0, Number(next.positionMs) / 1000) : before;
    var key = next.mediaKey == null ? externalTransport.mediaKey : String(next.mediaKey);
    var previousKey = externalTransport.mediaKey, mix = next.visualMix;
    // A dual-deck fade (splitMs = 0) already has the primary deck's media clock.
    // The encoded bridge instead reports a single continuous audio-sink timeline.
    // progress = 0 may precede playback by minutes while artwork is prefetched.
    var bridge = mix && mix.progress > 0 && mix.splitMs > 0 && (key === mix.from || key === mix.to);
    var continuing = bridge && previousPlaying && externalMix && externalMix.from === mix.from &&
      externalMix.to === mix.to && previousKey === mix.from && key === mix.to &&
      mix.progress >= externalMix.progress && (mix.progress - externalMix.progress) * mix.lengthMs < 500;
    var changed = key !== externalTransport.mediaKey ||
      (next.generation != null && next.generation !== externalTransportGeneration);
    var explicitSeek = next.seekRevision != null && externalTransport.seekRevision != null &&
      next.seekRevision !== externalTransport.seekRevision;
    var nextPlaying = next.playing == null ? externalTransport.playing : !!next.playing && !next.error && !next.ended;
    var nextSpeed = next.playbackSpeed == null ? externalTransport.speed : Math.max(.1, Math.min(8, Number(next.playbackSpeed) || 1));
    var clockEpoch = String(next.generation == null ? externalTransportGeneration : next.generation) + ':' + key + ':' +
      String(next.seekRevision == null ? externalTransport.seekRevision : next.seekRevision);
    var mapped = hasPosition && window.EmilySongClock ? EmilySongClock.resolve({ epoch: clockEpoch,
      sampledAtMs: next.sampledAtMs, timestamped: Object.prototype.hasOwnProperty.call(next, 'sampledAtMs'),
      sampleUncertaintyMs: next.sampleUncertaintyMs, playing: nextPlaying }) :
      { accepted: hasPosition, legacy: true, jsSampleAtMs: performance.now(), ageMs: 0 };
    var correctedPosition = mapped.accepted ? position + (nextPlaying ? Math.min(.25, mapped.ageMs / 1000) * nextSpeed : 0) : before;
    var seeked = explicitSeek || hasPosition && mapped.accepted &&
      (correctedPosition + 0.08 < before || Math.abs(correctedPosition - before) > 0.30);
    externalMix = bridge || next.stageMix ? {
      from: mix && mix.from, to: mix && mix.to, progress: mix && mix.progress,
      stamp: next.sampledAtMs, position: position, valid: mapped.accepted
    } : null;
    if (changed) externalSeekFence = null;
    else if (explicitSeek) externalSeekFence = { generation: externalPcmGeneration, revision: next.seekRevision,
      position: position, stamp: next.sampledAtMs, uncertainty: next.sampleUncertaintyMs, playing: nextPlaying, speed: nextSpeed };
    else if (externalSeekFence && hasPosition && typeof next.sampledAtMs === 'number' && isFinite(next.sampledAtMs) &&
        (typeof externalSeekFence.stamp !== 'number' || next.sampledAtMs >= externalSeekFence.stamp)) {
      // Refresh from actual native samples through buffering/pause/no-op seek.
      // Neither elapsed wall time nor message receipt can release PCM ownership.
      externalSeekFence.position = position; externalSeekFence.stamp = next.sampledAtMs;
      externalSeekFence.uncertainty = next.sampleUncertaintyMs; externalSeekFence.playing = nextPlaying; externalSeekFence.speed = nextSpeed;
    }
    if (next.seekRevision != null) externalTransport.seekRevision = next.seekRevision;
    if (hasPosition && mapped.accepted) {
      externalTransport.position = position; externalTransport.observedAt = mapped.jsSampleAtMs; externalTransport.clockReady = true;
    } else if (hasPosition && (changed || explicitSeek || !externalTransport.mediaKey)) {
      // The authoritative seek/source position is valid, but an unmapped/very old
      // timestamp cannot become a receipt-anchored running clock.
      externalTransport.position = position; externalTransport.observedAt = 0; externalTransport.clockReady = false;
    } else if (!nextPlaying) {
      // A delayed pause still stops immediately. Keep the newest confirmed raw
      // position, not an older packet or a speculative receipt-time extrapolation.
      externalTransport.observedAt = 0; externalTransport.clockReady = false;
    } else if (previousPlaying !== nextPlaying) {
      externalTransport.position = before; externalTransport.observedAt = 0; externalTransport.clockReady = false;
    }
    externalTransport.mediaKey = key;
    if (next.generation != null) externalTransportGeneration = next.generation;
    if (next.durationMs != null) externalTransport.duration = Math.max(0, Number(next.durationMs) || 0) / 1000;
    if (next.playbackSpeed != null) externalTransport.speed = Math.max(0.1, Math.min(8, Number(next.playbackSpeed) || 1));
    if (next.ended != null) externalTransport.ended = !!next.ended;
    if (next.title != null) title = String(next.title);
    if (next.error != null) lastError = String(next.error || '');
    if (next.playing != null) externalTransport.playing = !!next.playing && !lastError && !externalTransport.ended;
    playing = externalTransport.playing;
    if (changed || seeked) {
      externalRhythmSeek++;
      var carry = !!(previousKey && key && changed && previousKey !== key && !lastError &&
        !externalTransport.ended && (playing || next.playWhenReady));
      var sameOutput = continuing && playing;
      if (sameOutput) {
        // These analyser nodes already contain the audible mixed output (not
        // the old song). The title switch changes only their media coordinates.
        var delta = externalNow() - before;
        externalSources.forEach(function(entry) { entry.start += delta; entry.end += delta; });
        mixContinues++;
      }
      clearExternalPcm(true, carry, sameOutput);
      if (carry && window.EmilyStageMotion && EmilyStageMotion.handoff) EmilyStageMotion.handoff();
      // Source PCM generation has its own monotonic sequence, independent of transport.
      if (changed) externalPcmGeneration = -1;
    } else if (previousPlaying && !playing) {
      stopExternalSources(true);
      // Match the original paused camera frame immediately. A fast resume can
      // arrive before that frame; its rearmed future hit must have only one owner.
      if (typeof beatCam !== 'undefined') beatCam.events.length = 0;
    }
    rhythmTransport(false);
    if (playing) { resumeExternalGraph(); scheduleExternalPcm(); }
    else if (audioCtx && audioCtx.state !== 'closed' && audioCtx.state !== 'suspended') {
      var suspend = audioCtx.suspend();
      if (suspend && suspend.catch) suspend.catch(function () {});
    }
    notify(false);
    return state();
  }

  function resetExternal(nextGeneration) {
    if (nextGeneration != null) externalTransportGeneration = nextGeneration;
    externalMix = null;
    clearExternalPcm(true);
    return state();
  }

  function scheduleExternalPcm() {
    if (!externalHost || externalReleased || !externalTransport.playing || !audioCtx || audioCtx.state !== 'running') return;
    var now = externalNow(), contextNow = audioCtx.currentTime;
    var remaining = [];
    externalQueue.forEach(function (entry) {
      if (entry.end <= now - 0.015) { externalDroppedFrames += entry.buffer.length; return; }
      // Keep native prebuffer bounded. Never let a future frame drive today's analyser.
      if (entry.start - now > 0.75 || externalSources.length >= 160) { remaining.push(entry); return; }
      var offset = Math.max(0, now - entry.start);
      if (offset >= entry.buffer.duration) { externalDroppedFrames += entry.buffer.length; return; }
      var node = audioCtx.createBufferSource(); node.buffer = entry.buffer;
      node.playbackRate.value = externalTransport.speed;
      node.connect(analyser); node.connect(beatAnalyser);
      entry.node = node;
      node.onended = function () {
        var i = externalSources.indexOf(entry);
        if (i >= 0) externalSources.splice(i, 1);
        try { node.disconnect(); } catch (ignored) { }
      };
      var when = contextNow + Math.max(0, (entry.start - now) / externalTransport.speed);
      externalSources.push(entry);
      node.start(when, offset);
      externalScheduledFrames += entry.buffer.length - Math.floor(offset * entry.buffer.sampleRate);
    });
    externalQueue = remaining;
  }

  function decodeExternalPacket(packet, offsetUs) {
    var channels = Number(packet.channels), rate = Number(packet.sampleRate);
    var bps = packet.encoding === 'float32' ? 4 : packet.encoding === 'pcm16' ? 2 : 0;
    if (!bps || channels < 1 || channels > 32 || rate < 8000 || rate > 384000) return;
    var raw = packet.bytes;
    if (!(raw instanceof Uint8Array)) {
      var binary = atob(packet.data || '');
      // Text fallback retains its reusable scratch. Binary packets are views of
      // the received ArrayBuffer; AudioBuffer still owns all decoded samples.
      if (externalDecodeScratch.length < binary.length) externalDecodeScratch = new Uint8Array(binary.length);
      raw = externalDecodeScratch.subarray(0, binary.length);
      for (var i = 0; i < binary.length; i++) raw[i] = binary.charCodeAt(i);
    }
    externalReceivedBytes += raw.length;
    var bytePosition = Number(packet.startBytePosition), frameBytes = bps * channels;
    var format = rate + ':' + channels + ':' + bps;
    if (format !== externalFormat || bytePosition !== externalExpectedByte) externalPartial = null;
    externalFormat = format; externalExpectedByte = bytePosition + raw.length;
    var firstByte = bytePosition, input = raw;
    if (externalPartial && externalPartial.bytes.length) {
      input = new Uint8Array(externalPartial.bytes.length + raw.length);
      input.set(externalPartial.bytes); input.set(raw, externalPartial.bytes.length);
      firstByte = externalPartial.bytePosition;
    }
    var skip = (frameBytes - firstByte % frameBytes) % frameBytes;
    var count = Math.floor((input.length - skip) / frameBytes);
    if (count <= 0) { externalPartial = { bytes: input.slice(), bytePosition: firstByte }; return; }
    var used = skip + count * frameBytes;
    externalPartial = used < input.length ? { bytes: input.slice(used), bytePosition: firstByte + used } : null;
    var buffer = audioCtx.createBuffer(channels, count, rate);
    if (bps === 2 && ((input.byteOffset + skip) & 1) === 0) {
      var pcm16 = new Int16Array(input.buffer, input.byteOffset + skip, count * channels);
      var inv16 = 1 / 32768;
      if (channels === 2) {
        var chL = buffer.getChannelData(0), chR = buffer.getChannelData(1);
        for (var f2 = 0, si = 0; f2 < count; f2++, si += 2) {
          chL[f2] = pcm16[si] * inv16;
          chR[f2] = pcm16[si + 1] * inv16;
        }
      } else {
        for (var c16 = 0; c16 < channels; c16++) {
          var d16 = buffer.getChannelData(c16);
          for (var f16 = 0, si16 = c16; f16 < count; f16++, si16 += channels) {
            d16[f16] = pcm16[si16] * inv16;
          }
        }
      }
    } else {
      var view = new DataView(input.buffer, input.byteOffset, input.byteLength);
      for (var c = 0; c < channels; c++) {
        var data = buffer.getChannelData(c);
        for (var f = 0; f < count; f++) {
          var at = skip + (f * channels + c) * bps;
          var value = bps === 4 ? view.getFloat32(at, true) : view.getInt16(at, true) / 32768;
          data[f] = isFinite(value) ? Math.max(-1, Math.min(1, value)) : 0;
        }
      }
    }
    // packet timestamp belongs to floor(packet byte position / frame size).
    var packetFrame = Math.floor(bytePosition / frameBytes), firstFrame = (firstByte + skip) / frameBytes;
    var start = (Number(packet.presentationTimeUs) - offsetUs) / 1000000 + (firstFrame - packetFrame) / rate;
    externalQueue.push({ buffer: buffer, start: start, end: start + count / rate, node: null });
  }

  function pcmResult(snapshot) { return snapshot === false ? null : externalState(); }

  function pcmOwnsSeek(batch, generation) {
    var fence = externalSeekFence;
    if (!fence) return true;
    if (fence.generation >= 0 && generation < fence.generation) return false;
    var stamp = batch.positionSampledAtMs, validStamp = typeof stamp === 'number' && isFinite(stamp) &&
      typeof fence.stamp === 'number' && isFinite(fence.stamp) && stamp >= fence.stamp;
    var elapsed = validStamp ? Math.max(0, stamp - fence.stamp) / 1000 : 0;
    var expected = fence.position + (fence.playing ? elapsed * fence.speed : 0);
    var uncertainty = (Math.max(0, Number(fence.uncertainty) || 0) + Math.max(0, Number(batch.positionSampleUncertaintyMs) || 0)) / 1000 * fence.speed;
    var positionMatches = validStamp && uncertainty <= .008 && typeof batch.positionUs === 'number' && isFinite(batch.positionUs) &&
      Math.abs(batch.positionUs / 1000000 - expected) <= .002 + uncertainty;
    var offset = batch.outputStreamOffsetUs, content = false, contentMatches = typeof offset === 'number' && isFinite(offset);
    (batch.packets || []).forEach(function (packet) {
      var bps = packet.encoding === 'pcm16' ? 2 : packet.encoding === 'float32' ? 4 : 0;
      var bytes = packet.bytes instanceof Uint8Array ? packet.bytes.byteLength : typeof packet.data === 'string' ? Math.max(0, Math.floor(packet.data.length * 3 / 4) - (/==$/.test(packet.data) ? 2 : /=$/.test(packet.data) ? 1 : 0)) : 0;
      var frames = bps && packet.channels > 0 ? Math.floor(bytes / (bps * packet.channels)) : 0;
      var start = (packet.presentationTimeUs - offset) / 1000000, end = start + Math.max(1, frames) / packet.sampleRate;
      content = content || bytes > 0;
      if (packet.generation !== generation || !isFinite(start) || !isFinite(end) || bytes <= 0 ||
          end < expected - .015 || start > expected + 4 || end > expected + 4.5) contentMatches = false;
    });
    (batch.rhythms || []).forEach(function (frame) {
      var time = (frame.sampleTimeUs - offset) / 1000000;
      content = true;
      if (frame.outputStreamOffsetUs !== offset || !isFinite(time) || time < expected - .120 || time > expected + 4) contentMatches = false;
    });
    if (!content || !contentMatches) return false;
    var newer = fence.generation >= 0 && generation > fence.generation;
    // A new stream may prebuffer before its sink clock is available. Its actual
    // PTS must fit the target; a present but contradictory clock is never used.
    if (newer && batch.positionUs == null && stamp == null) { externalAcceptedSeekProofs++; return true; }
    if (!positionMatches) return false;
    if (newer) externalSeekFence = null;
    else if (fence.generation < 0) fence.generation = generation;
    externalAcceptedSeekProofs++;
    return true;
  }

  var externalMetadataDecoder = null;
  function parseExternalBinary(payload) {
    if (!(payload instanceof ArrayBuffer) || payload.byteLength < 4 || payload.byteLength > 1310720) throw new Error('Invalid PCM envelope');
    var bytes = new Uint8Array(payload), length = new DataView(payload).getUint32(0, true);
    if (!length || length > 1048576 || length > bytes.length - 4) throw new Error('Invalid PCM header');
    if (!externalMetadataDecoder) externalMetadataDecoder = new TextDecoder('utf-8', {fatal:true});
    var batch = JSON.parse(externalMetadataDecoder.decode(bytes.subarray(4, 4 + length)));
    if (!batch || batch.pcmWireVersion !== 1 || typeof batch.requestId !== 'string') throw new Error('Invalid PCM version');
    var at = 4 + length, packets = batch.packets || [], rhythms = batch.rhythms || [];
    if (!Array.isArray(packets) || packets.length > 128 || !Array.isArray(rhythms) || rhythms.length > 128 ||
        rhythms.some(function (frame) { return !frame || typeof frame !== 'object' || Array.isArray(frame); }) ||
        batch.empty && (packets.length || rhythms.length)) throw new Error('Invalid PCM packets');
    packets.forEach(function (packet) {
      var size = packet && packet.byteLength;
      if (!Number.isSafeInteger(size) || size <= 0 || size > 131072 || size > bytes.length - at) throw new Error('Invalid PCM size');
      packet.bytes = bytes.subarray(at, at + size);at += size;
    });
    if (at !== bytes.length) throw new Error('Invalid PCM payload');
    return batch;
  }

  function feedExternalPcm(payload, snapshot) {
    if (!externalHost || externalReleased) return pcmResult(snapshot);
    var batch;
    try { batch = payload instanceof ArrayBuffer ? parseExternalBinary(payload) : typeof payload === 'string' ? JSON.parse(payload) : payload; }
    catch (ignored) { return pcmResult(snapshot); }
    if (!batch || (batch.mediaKey && externalTransport.mediaKey && batch.mediaKey !== externalTransport.mediaKey)) return pcmResult(snapshot);
    var epoch = Number(batch.generation);
    if (!isFinite(epoch) || epoch < externalPcmGeneration) return pcmResult(snapshot);
    if (!pcmOwnsSeek(batch, epoch)) { externalRejectedSeekPcm++; return pcmResult(snapshot); }
    if (epoch !== externalPcmGeneration) {
      var first = externalPcmGeneration < 0;
      externalPcmGeneration = epoch;
      // updateExternal already reset the detector at a title change. An offset
      // change inside one bridge is also not a new audible performance.
      if (first) rhythmTransport(true);
      else if (externalMix && playing && !externalSeekFence) {
        externalPartial = null; externalExpectedByte = -1;
        rhythmTransport(true);
      } else clearExternalPcm(true);
    }
    if (playing) ensureExternalGraph();
    var offset = Number(batch.outputStreamOffsetUs);
    if (batch.outputStreamOffsetUs == null || !isFinite(offset) || !audioCtx) return pcmResult(snapshot);
    if (externalMix && batch.positionUs != null && isFinite(batch.positionUs)) {
      // The sink may already use B's stream offset while the player still
      // displays A. Sink position can even be negative in the new coordinates.
      // Subtract PTS and position from the SAME batch. Rebase that interval
      // against the player sample, never against packet arrival or title time.
      var elapsedMs = batch.positionSampledAtMs - externalMix.stamp;
      var legacy = batch.positionSampledAtMs === undefined && externalMix.stamp === undefined;
      if (!externalMix.valid || !legacy && (!Number.isFinite(batch.positionSampledAtMs) ||
          !Number.isFinite(externalMix.stamp) || Math.abs(elapsedMs) > 250)) return pcmResult(snapshot);
      var mediaAtSample = externalMix.position + (playing && !legacy ? elapsedMs * externalTransport.speed / 1000 : 0);
      offset += Number(batch.positionUs) - mediaAtSample * 1000000;
      mixMappedBatches++;
    } else if (!externalMix && batch.positionUs != null && isFinite(batch.positionUs)) {
      var mapped = window.EmilySongClock ? EmilySongClock.resolve({
        epoch: String(externalTransportGeneration) + ':' + externalTransport.mediaKey + ':' + String(externalTransport.seekRevision),
        sampledAtMs: batch.positionSampledAtMs, timestamped: Object.prototype.hasOwnProperty.call(batch, 'positionSampledAtMs'),
        sampleUncertaintyMs: batch.positionSampleUncertaintyMs,
        playing: externalTransport.playing }) : { accepted: true, jsSampleAtMs: performance.now() };
      if (mapped.accepted) {
        externalTransport.position = Math.max(0, Number(batch.positionUs) / 1000000);
        externalTransport.observedAt = mapped.jsSampleAtMs; externalTransport.clockReady = true;
      }
    }
    rhythmTransport(false);
    (batch.rhythms || []).forEach(function (frame) {
      if (frame.outputStreamOffsetUs == null || batch.outputStreamOffsetUs == null ||
        !isFinite(frame.outputStreamOffsetUs) || !isFinite(frame.sampleTimeUs) ||
        Number(frame.outputStreamOffsetUs) !== Number(batch.outputStreamOffsetUs)) return;
      var lo = clamp01(Number(frame.lowImpact) || 0), wide = clamp01(Number(frame.wideImpact) || 0);
      var hi = clamp01(Number(frame.highImpact) || 0), strength = Math.max(lo, wide * .72);
      submitRhythm({ time: (Number(frame.sampleTimeUs) - offset) / 1000000,
        decisionTime: (Number(frame.sampleTimeUs) - offset) / 1000000,
        onsetTime: frame.onsetTimeUs != null && isFinite(frame.onsetTimeUs) ?
          (Number(frame.onsetTimeUs) - offset) / 1000000 : null,
        onsetFrame: frame.onsetFrame == null ? null : Number(frame.onsetFrame), attackId: Number(frame.attackId) || 0,
        sourceFrame: Number(frame.sourceFrame), lowImpact: lo, wideImpact: wide, highImpact: hi,
        sustainedLow: clamp01(Number(frame.sustainedLow) || 0), confidence: clamp01(Number(frame.confidence) || 0),
        strength: strength, low: lo, body: wide, snap: Math.max(wide * .55, hi * .25),
        mass: lo, sharpness: Math.max(lo, wide), impact: strength, primary: true,
        sourceTimed: true, dj: false }, 'native');
    });
    (batch.packets || []).forEach(function (packet) {
      if (Number(packet.generation) !== externalPcmGeneration || !isFinite(packet.presentationTimeUs)) return;
      try { decodeExternalPacket(packet, offset); }
      catch (error) { lastError = 'PCM观察失败：' + (error.message || String(error)); }
    });
    if (externalQueue.length > 256) externalQueue.splice(0, externalQueue.length - 256);
    if (externalTransport.playing) { resumeExternalGraph(); scheduleExternalPcm(); }
    return pcmResult(snapshot);
  }

  function releaseExternal() {
    if (!externalHost) return;
    externalTransport.position = externalNow(); externalTransport.observedAt = performance.now();
    externalTransport.playing = false; playing = false; externalReleased = true;
    clearExternalPcm(false);
    externalDecodeScratch = new Uint8Array(0);
    if (audioCtx) { try { var closing = audioCtx.close(); if (closing && closing.catch) closing.catch(function () {}); } catch (ignored) { } }
    audioCtx = null; source = null; analyser = null; beatAnalyser = null; gainNode = null; audioReady = false;
  }

  function unlock(event) {
    if (event && event.isTrusted === false) return;
    gestureSeen = true;
    if (externalHost) { if (!externalReleased && externalTransport.playing) resumeExternalGraph(); return; }
    if (pendingPlay || (audio && !audio.paused && audioCtx && audioCtx.state !== 'running')) requestPlay(true);
  }
  document.addEventListener('pointerdown', unlock, { passive: true });
  document.addEventListener('touchend', unlock, { passive: true });
  document.addEventListener('keydown', unlock);
  window.EmilyAudio = { load: load, play: function () { return requestPlay(false); }, toggle: function () {
    if (pausePending) return requestPlay(false);
    return audio && !audio.paused ? pause() : requestPlay(false);
  }, pause: pause, pauseImmediately: pauseImmediately, seek: seek, recover: recover, step: step, state: state,
  bindExternal: bindExternal, updateExternal: updateExternal, resetExternal: resetExternal,
  feedExternalPcm: feedExternalPcm, parseExternalBinary: parseExternalBinary, externalState: externalState, releaseExternal: releaseExternal,
  usesRhythmRouter: rhythmActive, submitRhythm: submitRhythm };
})();

/* Pure DSP core from 03-beat/06-sonic-audio-monitor.js is appended below.
 * Its DOM monitor panel (original lines 625 onward) is omitted.
 * SONG (2026-11-03): share beat-window levels within one analysis frame only. */
var SONIC_AUDIO_BASE_BINS = 512;
var SONIC_AUDIO_MAX_BAND_START = SONIC_AUDIO_BASE_BINS - 2;
var SONIC_AUDIO_MAX_BAND_END = SONIC_AUDIO_BASE_BINS;
var SONIC_AUDIO_AUTO_TRACK_SCAN_BINS = 192;
var SONIC_AUDIO_DEFAULT_SAMPLE_RATE = 44100;

var sonicAudioMonitorState = {
  raw: new Uint8Array(SONIC_AUDIO_BASE_BINS),
  prev: new Float32Array(SONIC_AUDIO_BASE_BINS),
  smooth: {},
  beat: null,
  kick: { noiseFloor: 0, kickLevel: 0, kickOnset: 0, kickEnvelope: 0 },
  trigger: {
    smoothedFlux: 0,
    previousSmoothedFlux: 0,
    history: new Array(40).fill(0),
    historyIndex: 0,
    beatHold: 0,
    cooldownRemaining: 0,
    lastEnergy: 0,
    lastThreshold: 0,
    pulse: 0
  },
  autoTrack: {
    frames: [],
    lastAt: 0,
    start: 1,
    end: 2,
    windowIndex: 1,
    hzStart: 52,
    hzEnd: 165,
    sensitivity: 0.85
  },
  meta: null,
  frame: null,
  panelOpen: false,
  raf: 0,
  lastDrawAt: 0,
  lastOnsetAt: 0,
  lastAudioTime: 0
};

var SONIC_AUDIO_BAND_EDGES = [
  ['subBass', 32, 58],
  ['bass', 58, 118],
  ['lowMid', 118, 260],
  ['mid', 260, 720],
  ['highMid', 720, 1800],
  ['presence', 1800, 4200],
  ['brilliance', 4200, 9000],
  ['air', 9000, 16000]
];
var SONIC_AUDIO_BEAT_WINDOWS = [
  { name: 'Deep', startHz: 36, endHz: 82, bias: 1.04 },
  { name: 'Club', startHz: 46, endHz: 118, bias: 1.22 },
  { name: 'Kick', startHz: 54, endHz: 142, bias: 1.16 },
  { name: 'Punch', startHz: 68, endHz: 156, bias: 1.02 },
  { name: 'Body', startHz: 86, endHz: 190, bias: 0.86 },
  { name: 'Wide', startHz: 38, endHz: 155, bias: 0.78 }
];

function sonicAudioClamp(value, min, max) {
  value = Number(value);
  if (!isFinite(value)) value = min;
  return Math.max(min, Math.min(max, value));
}

function sonicAudioClamp01(value) {
  return sonicAudioClamp(value, 0, 1);
}

function sonicAudioBlendForRate(rate, dt) {
  return sonicAudioClamp(1 - Math.exp(-Math.max(0, rate) * Math.max(0, dt || 0)), 0, 1);
}

function sonicAudioScaleBin(baseBin, len) {
  len = Math.max(1, Math.round(Number(len) || 1));
  return Math.max(0, Math.min(len - 1, Math.round((Number(baseBin) || 0) * len / SONIC_AUDIO_BASE_BINS)));
}

function sonicAudioResolveAnalysisMeta(data, opts) {
  opts = opts || {};
  var len = Math.max(1, data && data.length ? data.length : SONIC_AUDIO_BASE_BINS);
  var sampleRate = Number(opts.sampleRate)
    || (typeof audioCtx !== 'undefined' && audioCtx && Number(audioCtx.sampleRate))
    || SONIC_AUDIO_DEFAULT_SAMPLE_RATE;
  var fftSize = Number(opts.fftSize)
    || (typeof analyser !== 'undefined' && analyser && Number(analyser.fftSize))
    || len * 2;
  if (!isFinite(sampleRate) || sampleRate < 8000) sampleRate = SONIC_AUDIO_DEFAULT_SAMPLE_RATE;
  if (!isFinite(fftSize) || fftSize < len * 2) fftSize = len * 2;
  return {
    len: len,
    sampleRate: sampleRate,
    fftSize: fftSize,
    nyquist: sampleRate / 2,
    binHz: sampleRate / fftSize
  };
}

function sonicAudioHzToBin(meta, hz, mode) {
  meta = meta || sonicAudioResolveAnalysisMeta(null, null);
  var raw = (Number(hz) || 0) / Math.max(0.001, meta.binHz || 1);
  var bin = mode === 'ceil' ? Math.ceil(raw) : (mode === 'floor' ? Math.floor(raw) : Math.round(raw));
  return Math.max(1, Math.min(Math.max(1, meta.len - 1), bin));
}

function sonicAudioHzToBase(meta, hz) {
  meta = meta || sonicAudioResolveAnalysisMeta(null, null);
  var base = (Number(hz) || 0) / Math.max(1, meta.nyquist || SONIC_AUDIO_DEFAULT_SAMPLE_RATE / 2) * SONIC_AUDIO_BASE_BINS;
  return Math.round(sonicAudioClamp(base, 0, SONIC_AUDIO_MAX_BAND_END));
}

function sonicAudioBaseRangeToHz(meta, baseStart, baseEnd) {
  meta = meta || sonicAudioResolveAnalysisMeta(null, null);
  var nyquist = Math.max(1, meta.nyquist || SONIC_AUDIO_DEFAULT_SAMPLE_RATE / 2);
  var startHz = sonicAudioClamp(baseStart, 0, SONIC_AUDIO_MAX_BAND_END) / SONIC_AUDIO_BASE_BINS * nyquist;
  var endHz = sonicAudioClamp(baseEnd, 0, SONIC_AUDIO_MAX_BAND_END) / SONIC_AUDIO_BASE_BINS * nyquist;
  return {
    startHz: Math.min(startHz, endHz),
    endHz: Math.max(startHz, endHz)
  };
}

function sonicAudioBaseBinValue(data, baseBin) {
  if (!data || !data.length) return 0;
  return (data[sonicAudioScaleBin(baseBin, data.length)] || 0) / 255;
}

function sonicAudioRangeAverage(data, baseStart, baseEnd, weighted) {
  if (!data || !data.length) return 0;
  baseStart = Math.max(0, Math.round(Number(baseStart) || 0));
  baseEnd = Math.max(baseStart, Math.round(Number(baseEnd) || baseStart));
  var start = sonicAudioScaleBin(baseStart, data.length);
  var end = sonicAudioScaleBin(baseEnd, data.length);
  if (end < start) {
    var tmp = start;
    start = end;
    end = tmp;
  }
  var sum = 0;
  var total = 0;
  var center = (start + end) / 2;
  var half = Math.max(1, (end - start + 1) / 2);
  for (var i = start; i <= end; i++) {
    var weight = 1;
    if (weighted) {
      var distance = Math.abs(i - center);
      weight = 0.35 + 0.65 * (1 - Math.min(1, distance / half));
    }
    sum += ((data[i] || 0) / 255) * weight;
    total += weight;
  }
  return total > 0 ? sum / total : 0;
}

function sonicAudioHzRangeAverage(data, meta, hzStart, hzEnd, weighted) {
  if (!data || !data.length) return 0;
  meta = meta || sonicAudioResolveAnalysisMeta(data, null);
  var start = sonicAudioHzToBin(meta, Math.min(hzStart, hzEnd), 'floor');
  var end = sonicAudioHzToBin(meta, Math.max(hzStart, hzEnd), 'ceil');
  if (end < start) {
    var tmp = start;
    start = end;
    end = tmp;
  }
  var sum = 0;
  var total = 0;
  var center = (start + end) / 2;
  var half = Math.max(1, (end - start + 1) / 2);
  for (var i = start; i <= end; i++) {
    var weight = 1;
    if (weighted) {
      var distance = Math.abs(i - center);
      weight = 0.38 + 0.62 * (1 - Math.min(1, distance / half));
    }
    var v = (data[i] || 0) / 255;
    sum += v * v * weight;
    total += weight;
  }
  return total > 0 ? Math.sqrt(sum / total) : 0;
}

function sonicAudioFollowValue(previous, next, attackRate, releaseRate, dt) {
  previous = Number(previous) || 0;
  next = sonicAudioClamp01(next);
  var rate = next > previous ? attackRate : releaseRate;
  return previous + (next - previous) * sonicAudioBlendForRate(rate, dt || 1 / 60);
}

function sonicAudioComputeHzBands(data, meta) {
  var values = {};
  var energySum = 0;
  for (var b = 0; b < SONIC_AUDIO_BAND_EDGES.length; b++) {
    var band = SONIC_AUDIO_BAND_EDGES[b];
    var value = sonicAudioHzRangeAverage(data, meta, band[1], band[2], false);
    values[band[0]] = value;
    energySum += value;
  }
  values.kickSub = sonicAudioHzRangeAverage(data, meta, 38, 78, true);
  values.kickCore = sonicAudioHzRangeAverage(data, meta, 52, 165, true);
  values.kickPunch = sonicAudioHzRangeAverage(data, meta, 72, 190, true);
  values.kickWide = sonicAudioHzRangeAverage(data, meta, 38, 220, true);
  values.body = sonicAudioHzRangeAverage(data, meta, 165, 420, true);
  values.vocal = sonicAudioHzRangeAverage(data, meta, 420, 2600, false);
  values.snap = sonicAudioHzRangeAverage(data, meta, 1800, 9200, false);
  values.lowDrive = sonicAudioClamp01(values.kickCore * 0.86 + values.kickSub * 0.42 + values.body * 0.10);
  values.lowDominance = values.lowDrive / Math.max(0.001, values.vocal * 0.72 + values.body * 0.34 + values.snap * 0.12);
  values.energy = sonicAudioClamp01((energySum / SONIC_AUDIO_BAND_EDGES.length) * 0.82 + values.lowDrive * 0.18);
  return values;
}

function sonicAudioEnsureBuffers(len) {
  len = Math.max(1, Math.round(Number(len) || 512));
  if (!sonicAudioMonitorState.raw || sonicAudioMonitorState.raw.length !== len) {
    sonicAudioMonitorState.raw = new Uint8Array(len);
    sonicAudioMonitorState.prev = new Float32Array(len);
  }
}

function sonicAudioResetTransientState(meta) {
  sonicAudioMonitorState.beat = createSonicBeatState();
  sonicAudioMonitorState.kick = { noiseFloor: 0, kickLevel: 0, kickOnset: 0, kickEnvelope: 0 };
  sonicAudioMonitorState.trigger = {
    smoothedFlux: 0,
    previousSmoothedFlux: 0,
    history: new Array(40).fill(0),
    historyIndex: 0,
    beatHold: 0,
    cooldownRemaining: 0,
    lastEnergy: 0,
    lastThreshold: 0,
    pulse: 0
  };
  sonicAudioMonitorState.autoTrack.frames = [];
  sonicAudioMonitorState.autoTrack.lastAt = 0;
  sonicAudioMonitorState.autoTrack.windowIndex = 1;
  sonicAudioMonitorState.autoTrack.hzStart = 46;
  sonicAudioMonitorState.autoTrack.hzEnd = 118;
  if (meta) {
    sonicAudioMonitorState.autoTrack.start = sonicAudioHzToBase(meta, 46);
    sonicAudioMonitorState.autoTrack.end = sonicAudioHzToBase(meta, 118);
  } else {
    sonicAudioMonitorState.autoTrack.start = 1;
    sonicAudioMonitorState.autoTrack.end = 3;
  }
}

function normalizeSonicAudioSettings(sourceFx) {
  var f = sourceFx || (typeof fx !== 'undefined' ? fx : {}) || {};
  var start = Math.round(sonicAudioClamp(f.sonicAudioBandStart == null ? 1 : f.sonicAudioBandStart, 0, SONIC_AUDIO_MAX_BAND_START));
  var end = Math.round(sonicAudioClamp(f.sonicAudioBandEnd == null ? 4 : f.sonicAudioBandEnd, 2, SONIC_AUDIO_MAX_BAND_END));
  if (end < start + 1) end = Math.min(SONIC_AUDIO_MAX_BAND_END, start + 1);
  return {
    enabled: f.sonicAudioMonitorEnabled !== false,
    autoTrack: f.sonicAudioAutoTrack !== false,
    sensitivity: Math.round(sonicAudioClamp(f.sonicAudioSensitivity == null ? 100 : f.sonicAudioSensitivity, 0, 100)),
    bandStart: start,
    bandEnd: end,
    threshold: Math.round(sonicAudioClamp(f.sonicAudioThreshold == null ? 32 : f.sonicAudioThreshold, 0, 100)),
    pulseStrength: Math.round(sonicAudioClamp(f.sonicAudioPulseStrength == null ? 62 : f.sonicAudioPulseStrength, 0, 100))
  };
}

function sonicAudioNormalizeFx(sourceFx) {
  var f = sourceFx || (typeof fx !== 'undefined' ? fx : null);
  if (!f) return;
  var next = normalizeSonicAudioSettings(f);
  f.sonicAudioMonitorEnabled = next.enabled;
  f.sonicAudioAutoTrack = next.autoTrack;
  f.sonicAudioSensitivity = next.sensitivity;
  f.sonicAudioBandStart = next.bandStart;
  f.sonicAudioBandEnd = next.bandEnd;
  f.sonicAudioThreshold = next.threshold;
  f.sonicAudioPulseStrength = next.pulseStrength;
}

function sonicAudioBeatParams(sensitivity) {
  sensitivity = sonicAudioClamp(sensitivity, 0, 100);
  var lower = sensitivity <= 50 ? sensitivity / 50 : 1;
  var upper = sensitivity > 50 ? (sensitivity - 50) / 50 : 0;
  var strict = { thresholdStdDevGain: 2.6, thresholdFloor: 0.05, minTriggerFlux: 0.07 };
  var normal = { thresholdStdDevGain: 1.8, thresholdFloor: 0.028, minTriggerFlux: 0.045 };
  var sensitive = { thresholdStdDevGain: 1.1, thresholdFloor: 0.016, minTriggerFlux: 0.025 };
  var mid = {
    thresholdStdDevGain: strict.thresholdStdDevGain + (normal.thresholdStdDevGain - strict.thresholdStdDevGain) * lower,
    thresholdFloor: strict.thresholdFloor + (normal.thresholdFloor - strict.thresholdFloor) * lower,
    minTriggerFlux: strict.minTriggerFlux + (normal.minTriggerFlux - strict.minTriggerFlux) * lower
  };
  return {
    thresholdStdDevGain: mid.thresholdStdDevGain + (sensitive.thresholdStdDevGain - mid.thresholdStdDevGain) * upper,
    thresholdFloor: mid.thresholdFloor + (sensitive.thresholdFloor - mid.thresholdFloor) * upper,
    minTriggerFlux: mid.minTriggerFlux + (sensitive.minTriggerFlux - mid.minTriggerFlux) * upper
  };
}

function createSonicBeatState() {
  return {
    activeWindowIndex: 1,
    windowScores: new Array(SONIC_AUDIO_BEAT_WINDOWS.length).fill(0),
    previousWindowLevels: new Array(SONIC_AUDIO_BEAT_WINDOWS.length).fill(0),
    fluxHistory: new Array(90).fill(0),
    fluxHistoryIndex: 0,
    smoothedFlux: 0,
    previousSmoothedFlux: 0,
    cooldownRemaining: 0
  };
}

function sonicAudioFluxStats(history) {
  var sum = 0;
  var i;
  for (i = 0; i < history.length; i++) sum += history[i] || 0;
  var avg = sum / Math.max(1, history.length);
  var variance = 0;
  for (i = 0; i < history.length; i++) variance += Math.pow((history[i] || 0) - avg, 2);
  variance /= Math.max(1, history.length);
  return { avg: avg, stdDev: Math.sqrt(variance) };
}

function sonicAudioStepKickEnvelope(rawKickLevel, onset, dt) {
  var k = sonicAudioMonitorState.kick;
  var safeRaw = sonicAudioClamp01(rawKickLevel);
  var floorRate = safeRaw > k.noiseFloor ? 1.15 : 0.35;
  var noiseFloor = k.noiseFloor + (safeRaw - k.noiseFloor) * sonicAudioBlendForRate(floorRate, dt);
  var kickLevel = sonicAudioClamp01(safeRaw - noiseFloor - 0.025);
  var breathTarget = Math.min(0.11, kickLevel * 0.18);
  var onsetTarget = onset ? Math.max(0.48, kickLevel * 0.95) : 0;
  var targetEnvelope = Math.max(breathTarget, onsetTarget);
  var envelopeRate = targetEnvelope > k.kickEnvelope ? 42 : 11.5;
  var kickEnvelope = Math.max(breathTarget, k.kickEnvelope + (targetEnvelope - k.kickEnvelope) * sonicAudioBlendForRate(envelopeRate, dt));
  sonicAudioMonitorState.kick = {
    noiseFloor: noiseFloor,
    kickLevel: kickLevel,
    kickOnset: onset ? 1 : 0,
    kickEnvelope: sonicAudioClamp01(kickEnvelope)
  };
  return sonicAudioMonitorState.kick;
}

function sonicAudioComputeBeatWindowLevels(data, meta) {
  // Allocate per frame: autoTrack retains these read-only levels in its history.
  return SONIC_AUDIO_BEAT_WINDOWS.map(function (win) {
    return sonicAudioHzRangeAverage(data, meta, win.startHz, win.endHz, true);
  });
}

function sonicAudioStepBeatDetector(data, dt, settings, meta, bands, windowLevels) {
  if (!sonicAudioMonitorState.beat) sonicAudioMonitorState.beat = createSonicBeatState();
  var s = sonicAudioMonitorState.beat;
  var params = sonicAudioBeatParams(settings.sensitivity);
  windowLevels = windowLevels || sonicAudioComputeBeatWindowLevels(data, meta);
  var dominanceBoost = sonicAudioClamp((bands && bands.lowDominance) || 0, 0.65, 2.25) / 2.25;
  var domFactor = 0.70 + dominanceBoost * 0.70;
  var scores = s.windowScores;
  for (var wi = 0; wi < scores.length; wi++) {
    var fluxValue = Math.max(0, windowLevels[wi] - (s.previousWindowLevels[wi] || 0));
    var win = SONIC_AUDIO_BEAT_WINDOWS[wi];
    scores[wi] = scores[wi] * 0.945 + fluxValue * (win.bias || 1) * domFactor;
  }
  var activeWindowIndex = settings.autoTrack && sonicAudioMonitorState.autoTrack.windowIndex != null
    ? sonicAudioMonitorState.autoTrack.windowIndex
    : (s.activeWindowIndex || 0);
  for (var i = 0; i < scores.length; i++) {
    if (scores[i] > scores[activeWindowIndex] * 1.10) activeWindowIndex = i;
  }
  var rawFlux = Math.max(0, windowLevels[activeWindowIndex] - (s.previousWindowLevels[activeWindowIndex] || 0));
  var smoothedFlux = s.smoothedFlux + (rawFlux - s.smoothedFlux) * 0.46;
  var stats = sonicAudioFluxStats(s.fluxHistory);
  var threshold = Math.max(params.thresholdFloor, stats.avg + stats.stdDev * params.thresholdStdDevGain);
  var cooldownRemaining = Math.max(0, s.cooldownRemaining - Math.max(0, dt || 0));
  var lowDominance = (bands && bands.lowDominance) || 0;
  var lowGate = (bands && bands.lowDrive) || windowLevels[activeWindowIndex] || 0;
  var vocalMask = bands ? (bands.vocal * 0.62 + bands.snap * 0.16) : 0;
  var drumGate = lowGate > 0.045 && (lowDominance > 0.78 || lowGate > vocalMask * 1.04 || ((bands && bands.kickSub) || 0) > 0.085);
  var instantRise = rawFlux > threshold && rawFlux >= params.minTriggerFlux;
  var peakConfirm = s.previousSmoothedFlux > threshold && s.previousSmoothedFlux >= smoothedFlux && s.previousSmoothedFlux >= params.minTriggerFlux * 0.86;
  var onset = cooldownRemaining <= 0 && drumGate && (instantRise || peakConfirm);
  var displayedFlux = instantRise ? rawFlux : (onset ? Math.max(s.previousSmoothedFlux, smoothedFlux) : smoothedFlux);
  s.fluxHistory[s.fluxHistoryIndex] = smoothedFlux;
  var nextHistoryIndex = (s.fluxHistoryIndex + 1) % s.fluxHistory.length;
  var kickLevel = Math.max(windowLevels[activeWindowIndex], (bands && bands.lowDrive) || 0);
  var kick = sonicAudioStepKickEnvelope(kickLevel, onset, dt || 1 / 60);
  s.activeWindowIndex = activeWindowIndex;
  s.previousWindowLevels = windowLevels;
  s.fluxHistoryIndex = nextHistoryIndex;
  s.smoothedFlux = smoothedFlux;
  s.previousSmoothedFlux = smoothedFlux;
  s.cooldownRemaining = onset ? 0.12 : cooldownRemaining;
  if (onset) sonicAudioMonitorState.lastOnsetAt = performance.now();
  var activeWindow = SONIC_AUDIO_BEAT_WINDOWS[activeWindowIndex];
  return {
    kickLevel: kick.kickLevel,
    kickFlux: displayedFlux,
    kickThreshold: threshold,
    kickOnset: onset ? 1 : 0,
    kickEnvelope: kick.kickEnvelope,
    kickConfidence: sonicAudioClamp(displayedFlux / Math.max(0.001, threshold * 1.85), 0, 1),
    kickLowDominance: sonicAudioClamp(lowDominance / 1.8, 0, 1),
    kickWindowName: activeWindow.name,
    kickWindowStart: sonicAudioHzToBase(meta, activeWindow.startHz),
    kickWindowEnd: sonicAudioHzToBase(meta, activeWindow.endHz),
    kickHzStart: activeWindow.startHz,
    kickHzEnd: activeWindow.endHz
  };
}

function sonicAudioTrackAutoPulse(data, now, meta, bands, windowLevels) {
  var tracker = sonicAudioMonitorState.autoTrack;
  var levels = windowLevels || sonicAudioComputeBeatWindowLevels(data, meta);
  tracker.frames.push({
    time: now,
    levels: levels,
    lowDominance: (bands && bands.lowDominance) || 0,
    body: (bands && bands.body) || 0,
    vocal: (bands && bands.vocal) || 0,
    snap: (bands && bands.snap) || 0
  });
  while (tracker.frames.length && now - tracker.frames[0].time > 1450) tracker.frames.shift();
  if (now - tracker.lastAt <= 360 || tracker.frames.length < 8) return;
  tracker.lastAt = now;
  var scores = new Array(SONIC_AUDIO_BEAT_WINDOWS.length);
  for (var b = 0; b < scores.length; b++) scores[b] = { index: b, avg: 0, max: 0, score: 0 };
  for (var f = 1; f < tracker.frames.length; f++) {
    var cur = tracker.frames[f];
    var prev = tracker.frames[f - 1];
    var highMask = cur.vocal * 0.58 + cur.snap * 0.22 + cur.body * 0.18;
    var dominance = sonicAudioClamp(cur.lowDominance, 0.65, 2.20) / 2.20;
    for (var k = 0; k < scores.length; k++) {
      var diff = Math.max(0, cur.levels[k] - prev.levels[k]);
      var win = SONIC_AUDIO_BEAT_WINDOWS[k];
      var width = Math.max(1, win.endHz - win.startHz);
      var widthPenalty = sonicAudioClamp(Math.sqrt(82 / width), 0.68, 1.16);
      var bodyPenalty = win.endHz > 160 ? 1 / (1 + cur.body * 0.42 + highMask * 0.22) : 1;
      var weighted = diff * (win.bias || 1) * widthPenalty * bodyPenalty * (0.72 + dominance * 0.60) / (1 + highMask * 0.78);
      scores[k].avg += weighted;
      scores[k].max = Math.max(scores[k].max, weighted);
    }
  }
  scores.forEach(function (item) {
    item.avg /= Math.max(1, tracker.frames.length - 1);
    item.score = item.max * 0.70 + item.avg * 0.30;
  });
  scores.sort(function (a, b2) {
    if (Math.abs(b2.score - a.score) > 0.003) return b2.score - a.score;
    var aw = SONIC_AUDIO_BEAT_WINDOWS[a.index];
    var bw = SONIC_AUDIO_BEAT_WINDOWS[b2.index];
    return (aw.endHz - bw.endHz) || ((aw.endHz - aw.startHz) - (bw.endHz - bw.startHz));
  });
  if (!scores.length || scores[0].score < 0.010) return;
  var best = SONIC_AUDIO_BEAT_WINDOWS[scores[0].index];
  tracker.windowIndex = scores[0].index;
  tracker.hzStart = best.startHz;
  tracker.hzEnd = best.endHz;
  tracker.start = Math.round(sonicAudioClamp(sonicAudioHzToBase(meta, best.startHz), 0, SONIC_AUDIO_MAX_BAND_START));
  tracker.end = Math.round(sonicAudioClamp(sonicAudioHzToBase(meta, best.endHz), tracker.start + 1, SONIC_AUDIO_MAX_BAND_END));
  tracker.sensitivity = sonicAudioClamp(0.72 + Math.min(0.24, scores[0].score * 2.8), 0.72, 0.96);
}

function sonicAudioEvaluateSelectedTrigger(data, settings, dt, meta, beatData) {
  var trigger = sonicAudioMonitorState.trigger;
  var start = settings.autoTrack ? sonicAudioMonitorState.autoTrack.start : settings.bandStart;
  var end = settings.autoTrack ? sonicAudioMonitorState.autoTrack.end : settings.bandEnd;
  start = Math.round(sonicAudioClamp(start, 0, SONIC_AUDIO_MAX_BAND_START));
  end = Math.round(sonicAudioClamp(end, start + 1, SONIC_AUDIO_MAX_BAND_END));
  var manualHz = sonicAudioBaseRangeToHz(meta, start, end);
  var hzStart = settings.autoTrack ? sonicAudioMonitorState.autoTrack.hzStart : manualHz.startHz;
  var hzEnd = settings.autoTrack ? sonicAudioMonitorState.autoTrack.hzEnd : manualHz.endHz;
  var energy = settings.autoTrack && beatData ? beatData.kickLevel : sonicAudioHzRangeAverage(data, meta, hzStart, hzEnd, false);
  var startBin = sonicAudioHzToBin(meta, hzStart, 'floor');
  var endBin = sonicAudioHzToBin(meta, hzEnd, 'ceil');
  var flux = 0;
  var count = 0;
  for (var i = Math.min(startBin, endBin); i <= Math.max(startBin, endBin); i++) {
    var val = (data[i] || 0) / 255;
    var diff = val - (sonicAudioMonitorState.prev[i] || 0);
    if (diff > 0.01) flux += diff;
    count++;
  }
  flux /= Math.max(1, count);
  var triggered = false;
  var strength = 0;
  if (settings.autoTrack) {
    flux = Math.max(flux, beatData ? beatData.kickFlux * 0.72 : 0);
    trigger.smoothedFlux += (flux - trigger.smoothedFlux) * 0.48;
    trigger.history[trigger.historyIndex] = trigger.smoothedFlux;
    trigger.historyIndex = (trigger.historyIndex + 1) % trigger.history.length;
    var stats = sonicAudioFluxStats(trigger.history);
    var thresholdMultiplier = Math.max(0.1, 5.0 - sonicAudioMonitorState.autoTrack.sensitivity * 4.0);
    var adaptiveThreshold = Math.max(0.01, stats.avg + stats.stdDev * thresholdMultiplier);
    var isPeak = (beatData && beatData.kickOnset > 0) || (flux > adaptiveThreshold && flux > trigger.previousSmoothedFlux * 1.04);
    if (trigger.beatHold > 0) trigger.beatHold--;
    else if (isPeak) {
      triggered = true;
      trigger.beatHold = Math.max(3, Math.round(8 + (1 - settings.pulseStrength / 100) * 10));
      strength = sonicAudioClamp01(Math.max(flux * 24, (beatData ? beatData.kickConfidence : 0) * 0.68 + energy * 0.32) * (settings.pulseStrength / 100));
    }
    trigger.lastEnergy = Math.max(energy, trigger.smoothedFlux * 8);
    trigger.lastThreshold = adaptiveThreshold * 8;
    trigger.previousSmoothedFlux = trigger.smoothedFlux;
  } else {
    trigger.cooldownRemaining = Math.max(0, trigger.cooldownRemaining - Math.max(0, dt || 0));
    var threshold = settings.threshold / 100;
    if (trigger.cooldownRemaining <= 0 && energy > threshold) {
      triggered = true;
      trigger.cooldownRemaining = 0.18;
      strength = sonicAudioClamp01((energy - threshold) / Math.max(0.05, 1 - threshold) + settings.pulseStrength / 220);
    }
    trigger.lastEnergy = energy;
    trigger.lastThreshold = threshold;
  }
  trigger.pulse = Math.max(trigger.pulse * Math.pow(0.10, Math.max(0.001, dt || 1 / 60)), triggered ? strength : 0);
  return {
    triggerBandStart: start,
    triggerBandEnd: end,
    triggerHzStart: hzStart,
    triggerHzEnd: hzEnd,
    triggerEnergy: trigger.lastEnergy,
    triggerThreshold: trigger.lastThreshold,
    triggerPulse: trigger.pulse,
    triggerOnset: triggered ? 1 : 0
  };
}

function sonicAudioCopyRawAndPrevious(data) {
  var len = data.length;
  sonicAudioEnsureBuffers(len);
  sonicAudioMonitorState.raw.set(data);
}

function sonicAudioCommitPrevious(data) {
  for (var i = 0; i < data.length; i++) sonicAudioMonitorState.prev[i] = (data[i] || 0) / 255;
}

function sonicAudioDecayFrame(dt) {
  var frame = sonicAudioMonitorState.frame;
  var decay = Math.pow(0.08, Math.max(0.001, dt || 1 / 60));
  if (!frame) return null;
  [
    'subBass', 'bass', 'lowMid', 'mid', 'highMid', 'presence', 'brilliance', 'air',
    'body', 'vocal', 'snap', 'lowDrive', 'treble', 'energy', 'kickEnvelope', 'kickLevel',
    'kickFlux', 'kickOnset', 'kickConfidence', 'kickLowDominance', 'triggerEnergy', 'triggerPulse', 'beat'
  ].forEach(function (key) {
    frame[key] = sonicAudioClamp01((Number(frame[key]) || 0) * decay);
  });
  sonicAudioMonitorState.trigger.pulse = frame.triggerPulse || 0;
  return frame;
}

function stepSonicAudioMonitor(rawData, dt, opts) {
  opts = opts || {};
  var settings = normalizeSonicAudioSettings(opts.fx || (typeof fx !== 'undefined' ? fx : null));
  var playing = opts.playing !== false && rawData && rawData.length && settings.enabled;
  if (!playing) return sonicAudioDecayFrame(dt);
  var data = rawData;
  var meta = sonicAudioResolveAnalysisMeta(data, opts);
  sonicAudioMonitorState.meta = meta;
  sonicAudioEnsureBuffers(data.length);
  var currentTime = Number(opts.currentTime);
  if (isFinite(currentTime)) {
    if (sonicAudioMonitorState.lastAudioTime > 0 && currentTime + 0.30 < sonicAudioMonitorState.lastAudioTime) {
      sonicAudioResetTransientState(meta);
      if (sonicAudioMonitorState.prev && sonicAudioMonitorState.prev.fill) sonicAudioMonitorState.prev.fill(0);
      sonicAudioMonitorState.smooth = {};
    }
    sonicAudioMonitorState.lastAudioTime = currentTime;
  }
  sonicAudioCopyRawAndPrevious(data);
  var now = performance.now();
  var values = sonicAudioComputeHzBands(data, meta);
  var windowLevels = sonicAudioComputeBeatWindowLevels(data, meta);
  if (settings.autoTrack) sonicAudioTrackAutoPulse(data, now, meta, values, windowLevels);
  var lowSum = values.subBass + values.bass + values.lowMid + values.mid * 0.42;
  var midSum = values.mid * 0.58 + values.highMid + values.presence * 0.26;
  var highSum = values.presence * 0.74 + values.brilliance + values.air;
  var totalTone = Math.max(0.001, lowSum + midSum + highSum);
  var legacyBass = values.lowDrive;
  var legacyMid = sonicAudioClamp01(values.mid * 0.58 + values.highMid * 0.42);
  var legacyTreble = sonicAudioClamp01(values.presence * 0.42 + values.brilliance * 0.38 + values.air * 0.20);
  var energy = values.energy;
  var warmth = lowSum / totalTone;
  var brightness = highSum / totalTone;
  var smooth = sonicAudioMonitorState.smooth;
  Object.keys(values).forEach(function (key) {
    smooth[key] = sonicAudioFollowValue(smooth[key], values[key], 34, 10, dt || 1 / 60);
  });
  smooth.bass = (smooth.bass || 0);
  smooth.treble = sonicAudioFollowValue(smooth.treble, legacyTreble, 30, 9, dt || 1 / 60);
  smooth.energy = sonicAudioFollowValue(smooth.energy, energy, 28, 8, dt || 1 / 60);
  var beatData = sonicAudioStepBeatDetector(data, dt || 1 / 60, settings, meta, values, windowLevels);
  var triggerData = sonicAudioEvaluateSelectedTrigger(data, settings, dt || 1 / 60, meta, beatData);
  sonicAudioCommitPrevious(data);
  var kickEnvelope = sonicAudioClamp01(Math.max(beatData.kickEnvelope, triggerData.triggerPulse, Number(opts.beat) || 0));
  var frame = Object.assign({
    sonicDetailed: true,
    sonicHzDetailed: true,
    bass: smooth.bass || values.bass,
    mid: smooth.mid || values.mid,
    treble: smooth.treble || legacyTreble,
    energy: smooth.energy || energy,
    beat: kickEnvelope,
    warmth: warmth,
    brightness: brightness,
    sharpness: sonicAudioClamp01(brightness * 0.42 + values.snap * 0.14 + beatData.kickOnset * 0.28),
    smoothness: sonicAudioClamp01(1 - legacyTreble * 0.32 + legacyMid * 0.12),
    density: sonicAudioClamp01(0.40 + legacyTreble * 0.24 + values.vocal * 0.12 + kickEnvelope * 0.16)
  }, smooth, beatData, triggerData);
  frame.kickEnvelope = kickEnvelope;
  sonicAudioMonitorState.frame = frame;
  return frame;
}

function getSonicAudioMonitorSnapshot() {
  var frame = sonicAudioMonitorState.frame || {};
  return {
    frame: Object.assign({}, frame),
    panelOpen: !!sonicAudioMonitorState.panelOpen,
    rawLength: sonicAudioMonitorState.raw ? sonicAudioMonitorState.raw.length : 0,
    baseBins: SONIC_AUDIO_BASE_BINS,
    sampleRate: sonicAudioMonitorState.meta ? sonicAudioMonitorState.meta.sampleRate : 0,
    fftSize: sonicAudioMonitorState.meta ? sonicAudioMonitorState.meta.fftSize : 0,
    autoBandStart: sonicAudioMonitorState.autoTrack.start,
    autoBandEnd: sonicAudioMonitorState.autoTrack.end,
    lastOnsetAt: sonicAudioMonitorState.lastOnsetAt || 0
  };
}
