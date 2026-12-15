/* SONG · renderer-only visual auditions and orbit response. No synthetic audio events. */
(function(host){
  'use strict';
  const preview={kind:'',wave:0,zoom:0,sway:0,nod:0};
  let started=0,elapsed=0,original=false;
  // Follow the actual leading kick, not a free-running pan. Two lobes are enough
  // to finish a previous release while the next stroke starts at zero.
  let hit=-Infinity,prior=-Infinity,gain=0,priorGain=0;
  function resetSway(){hit=prior=-Infinity;gain=priorGain=0;}
  function stroke(age){
    if(!(age>0&&age<.56))return 0;
    const u=age<.15?age/.15:(.56-age)/.41;
    return .136*u*u*(3-2*u);
  }
  function acceptBeat(ev,time){
    if(!ev||ev.dj||!Number.isFinite(ev.hit)||!Number.isFinite(ev.amp)||
       !(time>=ev.hit&&time-ev.hit<.16)||ev.hit-hit<.34||ev.amp<=.18||
       !(ev.low+ev.body>.41)||ev.snap>.58)return;
    prior=hit;priorGain=gain;
    hit=ev.hit;gain=(gain>0?-1:1)*Math.min(1,(ev.amp-.15)/.52);
  }
  function swayAt(t){return gain*stroke(t-hit)+priorGain*stroke(t-prior);}
  function reset(){clear();resetSway();}
  function clear(){
    preview.kind='';elapsed=0;original=false;
    preview.wave=preview.zoom=preview.sway=preview.nod=0;
  }
  function show(kind, now){
    if(kind==='original'){clear();original=true;return;}
    if(!['wave','speed','jump','sway','look','lyric'].includes(kind)){clear();return;}
    // Repeated input while dragging extends a continuous example, without a phase reset.
    if(kind!=='look'&&kind!=='lyric'&&preview.kind===kind&&now-started<1900)return;
    clear();preview.kind=kind;started=now;
  }
  function frame(now, lyricReady){
    if(!preview.kind)return;
    // A freshly imported song may still be preparing the cue. Give the user
    // the full entrance animation once the real text exists.
    if(preview.kind==='lyric'&&lyricReady===false){started=now;elapsed=0;return;}
    const t=Math.max(0,(now-started)/1000);
    if(t>=2.4){clear();return;}
    elapsed=t;
    const edge=Math.min(1,t/.14,(2.4-t)/.36);
    const envelope=edge*edge*(3-2*edge);
    const a=t*Math.PI*2/.72;
    // A fixed drive makes the speed change legible. A pulse isolates amplitude.
    if(preview.kind==='speed')preview.wave=envelope*.90;
    if(preview.kind==='wave'||preview.kind==='look')preview.wave=envelope*(.64-.36*Math.cos(a));
    if(preview.kind==='jump'||preview.kind==='look'){
      // Same attack/hold/release shape as the projection pulse, without inserting a beat.
      const age=(t+.56)%.72;
      const release=(age-.044)/.32;
      preview.zoom=envelope*(age<.024?1-Math.pow(1-age/.024,3):
        age<.044?1:age<.364?Math.exp(-release*5.5)*Math.cos(release*7):0);
    }
    if(preview.kind==='sway'||preview.kind==='look'){
      const strokeTime=t+.56;
      preview.sway=envelope*stroke(strokeTime%.72)*(Math.floor(strokeTime/.72)%2?1:-1);
      preview.nod=envelope*Math.sin(a)*.002;
    }
  }
  // The baseline 20% jump x 20% camera previously produced a .10 lens gain.
  // Only the jump control now contributes to forward motion, even when sway is zero.
  function lensGain(level){return Math.max(0,Math.min(2,Number.isFinite(level)?level:.2))*.5;}
  // One scale ceiling for a native sentence and its translation, after line wrapping.
  // Keep the authored 1x layout. Reserve the side margins and the strongest beat zoom.
  function lyricLimit(row,viewport){
    if(!row||!(viewport>0))return 1.4;
    let widest=0;
    function measure(lines,pad){
      if(!Array.isArray(lines))return;
      for(const line of lines)if(Number.isFinite(line.widthPx))widest=Math.max(widest,line.widthPx*pad);
    }
    measure(row.primaryVisualLines,1);
    if(row.translationVisible)measure(row.translationVisualLines,1.14);
    return widest>0?Math.max(1,Math.min(1.4,.846*viewport/widest)):1.4;
  }
  host.SongTuning={preview:preview,show:show,clear:clear,frame:frame,
    reset:reset,resetSway:resetSway,acceptBeat:acceptBeat,swayAt:swayAt,lensGain:lensGain,lyricLimit:lyricLimit,
    get original(){return original;},get lyricTime(){return preview.kind==='lyric'?elapsed:-1;}};
})(window);
