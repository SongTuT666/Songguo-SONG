/*
 * Mineradio Emily entry alpha / preset transition port — GPL-3.0-only.
 * Copyright (C) 2026 XxHuberrr (upstream portions).
 * Upstream: https://github.com/XxHuberrr/Mineradio-paused
 * Revision: d43de565acabfdc1a9c9820a27e81a98ccbebcef
 * Port changes (2026-11-01): extracted original functions unchanged; added
 * Android host / PointerEvent adapters. No new visual modes are introduced.
 * v0.3.2: user-requested host events: ordinary play emits one center ripple;
 * pause settles silently; a changed track assembles on play, then ripples.
 * The shader and copied upstream tween functions remain unchanged.
 * SONG host (2026-11-01): seed transport without replaying an event; an explicit
 * track change can assemble while paused. Generation guards retain the original
 * tween and ripple formulas while cancelling stale host callbacks.
 * SONG cover transaction: gather the old texture, await the winning decoded
 * image at the peak, commit once, then assemble and emit one completion ripple.
 */

// Upstream state: 00-state/07-ui-playback-runtime.js and 15-ripples-cover-depth.js.
var presetTransition = { active: false, start: -10, duration: 0.92, from: 0, to: 0 };
var alphaTween = null;
var loadingTween = null;

function tweenParticleAlpha(from, to, durationMs) {
  if (alphaTween) cancelAnimationFrame(alphaTween.raf);
  var start = performance.now();
  function step(now) {
    var t = (now - start) / durationMs;
    uniforms.uAlpha.value = from + (to - from) * visualEase(t);
    if (t < 1) alphaTween = { raf: requestAnimationFrame(step) };
    else alphaTween = null;
  }
  alphaTween = { raf: requestAnimationFrame(step) };
}

// Original 15-ripples-cover-depth.js:381-407, unchanged.
function visualEase(t) {
  t = Math.max(0, Math.min(1, t));
  return t * t * (3 - 2 * t);
}

function tweenLoading(to, durationMs, onComplete) {
  if (loadingTween) cancelAnimationFrame(loadingTween.raf);
  durationMs = Math.max(1, durationMs || 1);
  if (isHiddenForBackgroundOptimization() || isDeepBackgroundMode()) {
    uniforms.uLoading.value = to;
    loadingTween = null;
    if (onComplete) onComplete();
    return;
  }
  var start = performance.now();
  var from = uniforms.uLoading.value;
  function step(now) {
    var t = Math.min(1, (now - start) / durationMs);
    var eased = visualEase(t);
    uniforms.uLoading.value = from + (to - from) * eased;
    if (t < 1) loadingTween = { raf: requestAnimationFrame(step), velocity: (to - from) * 6 * t * (1 - t) * 1000 / durationMs };
    else {
      uniforms.uLoading.value = to;
      loadingTween = null;
      if (onComplete) onComplete();
    }
  }
  loadingTween = { raf: requestAnimationFrame(step), velocity: 0 };
}

// The Android host has no desktop optimization layer. Keep beatmap.js's
// visibility helper when loaded so backgrounded analysis does not stall on rAF.
if (typeof isHiddenForBackgroundOptimization !== 'function') {
  window.isHiddenForBackgroundOptimization = function isHiddenForBackgroundOptimization() { return !!document.hidden; };
}

function triggerPresetParticleTransition(fromPreset, toPreset) {
  presetTransition.active = true;
  presetTransition.start = uniforms.uTime.value;
  presetTransition.duration = toPreset === 5 ? 0.30 : 0.24;
  presetTransition.from = fromPreset;
  presetTransition.to = toPreset;
  var newVisual = toPreset >= 4;
  var wallpaperFlow = toPreset === 5;
  uniforms.uScatter.value = Math.max(uniforms.uScatter.value, fx.scatter + (newVisual ? (wallpaperFlow ? 0.008 : 0.024) : 0.12));
  uniforms.uBurstAmt.value = Math.max(uniforms.uBurstAmt.value, wallpaperFlow ? 0.05 : 0.15);
  camPunch = Math.max(camPunch, wallpaperFlow ? 0.04 : 0.12);
  for (var i = 0; i < 3; i++) {
    triggerRipple((Math.random() - 0.5) * 3.4, (Math.random() - 0.5) * 3.4, 0.58 + Math.random() * 0.32);
  }
  var card = document.querySelector('.preset-card[data-preset="' + toPreset + '"]');
  if (card) {
    card.classList.remove('switching');
    void card.offsetWidth;
    card.classList.add('switching');
    setTimeout(function () { card.classList.remove('switching'); }, 760);
  }
}

function tickPresetTransition() {
  if (!presetTransition.active) return;
  var raw = (uniforms.uTime.value - presetTransition.start) / presetTransition.duration;
  var t = Math.max(0, Math.min(1, raw));
  var wave = Math.sin(t * Math.PI);
  var newVisual = presetTransition.to >= 4;
  var wallpaperFlow = presetTransition.to === 5;
  uniforms.uScatter.value = Math.max(uniforms.uScatter.value, fx.scatter + wave * (newVisual ? (wallpaperFlow ? 0.008 : 0.026) : 0.16));
  uniforms.uBurstAmt.value = Math.max(uniforms.uBurstAmt.value, wave * (wallpaperFlow ? 0.045 : (newVisual ? 0.12 : 0.15)));
  uniforms.uPointScale.value = fx.point * (1 + wave * (wallpaperFlow ? 0.016 : 0.048));
  if (raw >= 1) {
    presetTransition.active = false;
    syncFxUniforms();
  }
}

// syncFxUniforms is the upstream transition completion hook. The Android
// renderer exposes the same original defaults under its deferred-init name.
function syncFxUniforms() { emilySyncUniforms(); }
(function () {
  'use strict';
  var initialized=false,firstPlayback=false,playbackActive=false,pendingTrack=false;
  var generation=0,entries=0,playEvents=0,pauseEvents=0,trackChanges=0;
  var rippleEvents=0,lastRippleReason='',phase='idle';
  var trackActive=false,trackIdentity='',trackPeak=false,trackPrepared=null,trackCommitted=false,trackEmitRipple=true;
  var trackCompleted=false,trackRippleEmitted=false,ownedPlayAcks=0,lastPlayOwner='';
  var trackMotion=null;
  var flow={active:false,identity:'',phase:'idle',loading:0,velocity:0,colorProgress:1,committed:false};
  function loadingVelocity(){
    return trackMotion?trackMotion.velocity:loadingTween&&isFinite(loadingTween.velocity)?loadingTween.velocity:0;
  }
  function beginCoverFlow(){
    if(window.EmilyScene&&typeof EmilyScene.beginCoverFlow==='function')EmilyScene.beginCoverFlow();
  }
  function endCoverFlow(complete){
    if(window.EmilyScene&&typeof EmilyScene.endCoverFlow==='function')EmilyScene.endCoverFlow(complete);
  }
  function installTrackMotion(from,target,seconds,velocity,onComplete){
    trackMotion={ticket:generation,from:from,to:target,velocity:velocity,startVelocity:velocity,
      elapsed:0,duration:Math.max(.000001,seconds),complete:onComplete};
    flow.loading=from;flow.velocity=velocity;
  }
  function startTrackMotion(target,durationMs,velocity,onComplete){
    if(loadingTween)cancelAnimationFrame(loadingTween.raf);
    loadingTween=null;
    var from=uniforms.uLoading.value,span=target-from;
    velocity=isFinite(velocity)?velocity:0;
    if(Math.abs(span)<1e-7&&Math.abs(velocity)<1e-6){
      uniforms.uLoading.value=target;flow.loading=target;flow.velocity=0;
      trackMotion=null;if(onComplete)onComplete();return;
    }
    var seconds=durationMs/1000;
    if(Math.abs(span)>1e-7)seconds*=Math.min(1,Math.sqrt(Math.abs(span)/.78));
    // Hermite's first Bezier control must stay inside the valid loading range.
    // This preserves the incoming velocity, including a brief real reversal,
    // without clipping the displayed value or overshooting a target.
    if(velocity>0){
      var upper=target>from?target:1;
      var limit=3*Math.max(0,upper-from)/velocity;
    }else if(velocity<0){
      var lower=target<from?target:0;
      var limit=3*Math.max(0,from-lower)/-velocity;
    }
    if(span*velocity<0&&limit<seconds*.2){
      // Near a bound, brake over the tiny remaining distance first. Shrinking
      // the entire distant gather to that millisecond would cause a new jump.
      var ticket=generation,boundary=velocity>0?1:0;
      installTrackMotion(from,boundary,limit,velocity,function(){
        if(ticket===generation&&trackActive)startTrackMotion(target,durationMs,0,onComplete);
      });
      return;
    }
    if(velocity)seconds=Math.min(seconds,limit);
    installTrackMotion(from,target,seconds,velocity,onComplete);
  }
  function advanceTrackMotion(dt){
    var current=trackMotion;
    if(!current||current.ticket!==generation||!trackActive)return;
    dt=Math.max(0,Math.min(.05,Number(dt)||0));
    current.elapsed=Math.min(current.duration,current.elapsed+dt);
    var t=current.elapsed/current.duration,t2=t*t,t3=t2*t,span=current.to-current.from;
    uniforms.uLoading.value=current.from+span*(3*t2-2*t3)+current.startVelocity*current.duration*(t3-2*t2+t);
    current.velocity=span*(6*t-6*t2)/current.duration+current.startVelocity*(3*t2-4*t+1);
    flow.loading=uniforms.uLoading.value;flow.velocity=current.velocity;
    if(flow.phase==='assemble')flow.colorProgress=visualEase(current.elapsed/(current.duration*.72));
    if(t>=1){
      uniforms.uLoading.value=current.to;flow.loading=current.to;flow.velocity=0;
      trackMotion=null;current.complete&&current.complete();
    }
  }
  function state() {
    return {version:'0.3.2',initialized:initialized,playing:playbackActive,
      phase:phase,entries:entries,assemblies:entries,playEvents:playEvents,
      pauseEvents:pauseEvents,trackChanges:trackChanges,pendingTrack:pendingTrack,
      rippleEvents:rippleEvents,lastRippleReason:lastRippleReason,
      trackActive:trackActive,trackIdentity:trackIdentity,coverReady:!!trackPrepared,
      coverCommitted:trackCommitted,trackEmitRipple:trackEmitRipple,
      trackCompleted:trackCompleted,trackRippleEmitted:trackRippleEmitted,
      ownedPlayAcks:ownedPlayAcks,lastPlayOwner:lastPlayOwner,
      loading:uniforms?uniforms.uLoading.value:0,
      alpha:uniforms?uniforms.uAlpha.value:0,pending:!!loadingTween||!!trackMotion};
  }
  function emitCenterRipple(reason) {
    // Host interaction, not a music beat. Use a shader-readable slot even
    // after a long silent gap: the original shader iterates the first N slots.
    rippleIdx=0;
    triggerRipple(0,0,0.95);
    rippleActiveCount=Math.max(1,Number(rippleActiveCount)||0);
    // A host completion owns this instant. Keep the original music-wave
    // cooldown so the newly unblocked bass cannot add a second onset wave.
    if(typeof lastRippleAt!=='undefined')lastRippleAt=uniforms.uTime.value;
    rippleEvents++;
    lastRippleReason=reason;
  }
  function retirePreviousRipples(){
    if(typeof ripples!=='undefined'&&ripples)for(var i=0;i<ripples.length;i++){ripples[i].str=0;ripples[i].age=-10;}
    rippleActiveCount=0;rippleIdx=0;
    if(uniforms.uRippleCount)uniforms.uRippleCount.value=0;
  }
  function assembleTrack(ticket){
    if(ticket!==generation||!trackActive)return;
    phase='assemble';flow.phase='assemble';flow.committed=trackCommitted;flow.colorProgress=0;
    startTrackMotion(0,360,loadingVelocity(),function(){
      if(ticket!==generation||!trackActive)return;
      var emit=trackEmitRipple;
      flow.loading=0;flow.velocity=0;flow.colorProgress=1;
      endCoverFlow(true);flow.active=false;flow.phase='idle';
      phase='idle';trackActive=false;pendingTrack=false;trackPrepared=null;trackCompleted=true;
      if(emit){trackRippleEmitted=true;emitCenterRipple('track-complete');}
    });
  }
  function tryPreparedTrack(ticket){
    if(ticket!==generation||!trackActive||!trackPeak||!trackPrepared)return;
    var prepared=trackPrepared;trackPrepared=null;
    if(prepared.commit()===false)return;
    trackCommitted=true;
    retirePreviousRipples();
    assembleTrack(ticket);
  }
  function onCoverPrepared(value){
    if(!trackActive||!value||String(value.identity)!==trackIdentity||typeof value.commit!=='function')return false;
    if(trackCommitted)return false;
    trackPrepared=value;tryPreparedTrack(generation);return true;
  }
  function init() {
    if (initialized || !uniforms) return;
    initialized=true;
    uniforms.uAlpha.value=0;
    // Original visible-home reveal: 04-home-empty-wallpaper.js:75-77.
    tweenParticleAlpha(0,0.96,920);
  }
  function onPlaybackResume(options) {
    if (playbackActive || !uniforms) return state();
    playbackActive=true;
    playEvents++;
    if (!firstPlayback) {
      firstPlayback=true;
      // Original firstVisualPlay branch: 13-playback-start-audio.js:1148-1153.
      tweenParticleAlpha(uniforms.uAlpha.value || 0,1.0,220);
    }
    // The logical play request may belong to a track whose cover animation
    // finished before Media3 became actually playing. Ownership survives that
    // completion, without a time window or swallowing a later user resume.
    var owner=options&&options.ownerTrack!=null?String(options.ownerTrack):'';
    var owned=!!owner&&owner===trackIdentity&&(trackActive||trackCompleted);
    if(owned){ownedPlayAcks++;lastPlayOwner=owner;}
    // A track transaction already owns its single completion ripple.
    if (trackActive || phase==='expand' || phase==='assemble') {trackEmitRipple=true;return state();}
    if(owned&&trackCompleted&&trackRippleEmitted)return state();
    if (!pendingTrack) {
      emitCenterRipple('play');
      if(owned&&trackCompleted)trackRippleEmitted=true;
      return state();
    }
    // Only an armed track change assembles. A load without autoplay leaves
    // this pending until its winning play; initial bootstrap does not arm it.
    pendingTrack=false;
    var velocity=loadingVelocity();beginCoverFlow();
    var ticket=++generation;
    trackActive=true;trackPeak=false;trackCommitted=true;trackEmitRipple=true;trackCompleted=false;trackRippleEmitted=false;
    entries++;
    phase='expand';flow.active=true;flow.identity=trackIdentity;flow.phase='gather';flow.colorProgress=0;flow.committed=true;
    startTrackMotion(0.78,150,velocity,function () {
      if (ticket!==generation) return;
      assembleTrack(ticket);
    });
    return state();
  }
  function onPlaybackPause() {
    if (!uniforms || (!playbackActive&&!trackActive)) return state();
    playbackActive=false;
    pauseEvents++;
    // An explicit pause cannot emit a new completion. Finish a winning image
    // silently; resuming while this transaction is active re-arms its one ripple.
    if(trackActive){trackEmitRipple=false;return state();}
    var ticket=++generation;
    var current=uniforms.uLoading.value || 0;
    if (current<=0.001 && !loadingTween) {
      phase='idle';
      return state();
    }
    phase='settle';
    // Original hideLoading settling durations; a quick pause cannot leave the
    // cover in the mist shape or allow a stale peak callback to restart it.
    tweenLoading(0,current>0.38?126:96,function () {
      if (ticket===generation) phase='idle';
    });
    return state();
  }
  function onTrackChange(options) {
    var initial=!!(options && options.initial),velocity=loadingVelocity();
    // Capture the last rendered colour field before resetting its progress.
    if(!initial&&options&&options.assembleImmediately)beginCoverFlow();
    else if(flow.active)endCoverFlow(false);
    cancel({preserveLoading:true});
    pendingTrack=!initial;
    if (!initial) trackChanges++;
    if (!initial && options && options.assembleImmediately) {
      pendingTrack=true;trackActive=true;trackPeak=false;trackPrepared=null;trackCommitted=false;trackEmitRipple=true;
      trackIdentity=String(options.identity==null?'':options.identity);
      var ticket=++generation;
      entries++;
      phase='expand';flow.active=true;flow.identity=trackIdentity;flow.phase='gather';flow.colorProgress=0;flow.committed=false;
      startTrackMotion(0.78,150,velocity,function () {
        if (ticket!==generation) return;
        trackPeak=true;
        if(options.waitForCover){phase='cover-wait';flow.phase='cover-wait';tryPreparedTrack(ticket);}
        else{trackCommitted=true;assembleTrack(ticket);}
      });
    }
    return state();
  }
  function cancel(options) {
    if(!(options&&options.preserveLoading)&&flow.active)endCoverFlow(false);
    generation++;
    playbackActive=false;
    phase='idle';
    if (loadingTween) cancelAnimationFrame(loadingTween.raf);
    loadingTween=null;
    if (alphaTween) cancelAnimationFrame(alphaTween.raf);
    alphaTween=null;
    trackMotion=null;
    if (!(options&&options.preserveLoading)&&uniforms && uniforms.uLoading) uniforms.uLoading.value=0;
    trackActive=false;trackIdentity='';trackPeak=false;trackPrepared=null;trackCommitted=false;pendingTrack=false;
    trackCompleted=false;trackRippleEmitted=false;
    flow.active=false;flow.identity='';flow.phase='idle';flow.loading=uniforms&&uniforms.uLoading?uniforms.uLoading.value:0;
    flow.velocity=0;flow.colorProgress=1;flow.committed=false;
    // Background/source cancellation releases the entire cover transaction;
    // foreground seeds the current image without replaying a hidden event.
    return state();
  }
  function step(dt) {
    // Called after EmilyScene.step: original order is burst decay -> transition.
    // Track loading/colour share this main frame. Generic entry keeps its RAF.
    // Center ripples
    // are dispatched at accepted host events, never from this frame loop.
    advanceTrackMotion(dt);tickPresetTransition();
  }
  function isPlaybackActive() { return playbackActive&&!trackActive; }
  function seedPlayback(active) {
    playbackActive=!!active;
    if(!trackActive)pendingTrack=false;
    if(active)firstPlayback=true;
    return state();
  }
  window.EmilyTransitions={init:init,step:step,onPlaybackResume:onPlaybackResume,
    onPlaybackPause:onPlaybackPause,onTrackChange:onTrackChange,cancel:cancel,state:state,
    isPlaybackActive:isPlaybackActive,seedPlayback:seedPlayback,onCoverPrepared:onCoverPrepared,
    flowState:function(){
      if(!flow.active){flow.loading=uniforms&&uniforms.uLoading?uniforms.uLoading.value:0;flow.velocity=loadingVelocity();}
      return flow;
    }};
})();
