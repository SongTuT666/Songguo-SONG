/* SONG · time-aligned visual controls. This module has no player methods. */
(function(host) {
  'use strict';
  const now=()=>performance.now(), clamp=x=>Math.max(0,Math.min(1,x));
  const frameRate=50, step=8, chunk=600, context=48, cacheFrames=45000, memory=new Map();
  let total=0, mode='original', enabled=true, active=false, current=null, plan=null, identity='', epoch=0;
  let worker=null, workerUrl=null, chunkTimer=0, task=0, state='off', stats={}, lastTime=-1, prevMix=null, mix=null, mixAt=0;
  let coldAt=0, rendered=false, cacheHits=0, cacheWrites=0, discards=0, peakDelay=0;
  let lastGen=-1, lastOriginKey='', lastOrigin='';
  const lanes=['drum','voice','bed','bass','hit','age','air','kick','level','confidence','lift','build'];
  const fx={amount:0,parts:0,section:'',source:'pcm'};
  let partsMix=0,structureMix=0;
  const selected=()=>mode!=='original'&&enabled;
  function resetFx(){
    lastTime=-1;fx.source='pcm';fx.section='';fx.amount=fx.parts=partsMix=structureMix=0;
    for(const k of lanes)fx[k]=0;
  }
  resetFx();
  function stop(){
    ++task;
    if(chunkTimer&&typeof clearTimeout==='function'){clearTimeout(chunkTimer);chunkTimer=0;}
    if(worker){worker.terminate();worker=null;}
    if(workerUrl){URL.revokeObjectURL(workerUrl);workerUrl=null;}
  }
  function end(reason){
    stop();state=reason;
  }
  function discard(){
    end('idle');identity='';plan=null;stats={};coldAt=0;peakDelay=0;
  }
  function invalidate(){
    discard();memory.clear();total=0;prevMix=mix=current=null;epoch=0;lastGen=-1;lastOriginKey='';lastOrigin='';resetFx();
  }
  function suspend(){
    active=false;mix=prevMix=null;resetFx();
    if(worker)end('suspended');
  }
  function settings(value){
    const before=selected();
    mode=['parts','sections','arrange'].indexOf(value.stageMode)>=0?value.stageMode:'original';
    enabled=value.motionEnabled!==false;
    if(!selected()){
      if(state==='preview')discard();
      else if(worker)end('off');
    }
    return selected()&&!before&&(!plan||state==='preview');
  }
  function unbase64(s){
    const str=atob(s), out=new Uint8Array(str.length);
    for(let i=0;i<out.length;i++)out[i]=str.charCodeAt(i);
    return out;
  }
  function base64(bytes){
    let str='';
    for(let i=0;i<bytes.length;i+=8192)str+=String.fromCharCode.apply(null,bytes.subarray(i,i+8192));
    return btoa(str);
  }
  function transport(v,visible){
    const changed=!current||v.key!==current.key||v.generation!==current.generation||v.analysisEpoch!==current.analysisEpoch;
    const continuingBridge=!!(prevMix&&prevMix.plan&&mix&&v.stageMix&&
      prevMix.id===v.stageMix.id&&v.stageMix.ms>=mix.ms-40&&v.stageMix.ms-mix.ms<800);
    if(changed)discard();
    // Media3 can publish the incoming title halfway through a still-audible print.
    // Keep that print's visual clock continuous even when the source clock wraps.
    if(!continuingBridge&&(changed||v.seekRevision!==current.seekRevision))resetFx();
    current=v;active=!!(visible&&v.key&&!v.error);epoch=v.analysisEpoch;
    if(!active){suspend();return;}
    mix=v.stageMix||null;mixAt=now();
    if(!mix){prevMix=null;return;}
    if(!prevMix||prevMix.id!==mix.id)prevMix={id:mix.id};
    if(mix.data&&!prevMix.plan)try{
      const bytes=unbase64(mix.data);
      if(bytes.length>0&&bytes.length<=8*1600){prevMix.plan=SongStagePlan(bytes);prevMix.first=mix.first;}
    }catch(ignored){}
  }
  function remember(key,bytes){
    if(!key||bytes.length>cacheFrames*step)return;
    if(memory.has(key)){total-=memory.get(key).length;memory.delete(key);}
    while(memory.size>=12||total+bytes.length>2097152){
      const id=memory.keys().next().value;total-=memory.get(id).length;memory.delete(id);
    }
    total+=bytes.length;memory.set(key,bytes);
  }
  function cacheToken(key){
    if(!key||!host.Android||typeof Android.saveStage!=='function')return '';
    try{
      const parsed=JSON.parse(key);
      if(/^[0-9a-f]{64}$/.test(parsed[3])&&Number.isInteger(parsed[2]))return parsed[2]+'-'+parsed[3];
    }catch(ignored){}
    return '';
  }
  function accept(bytes,prepared,source,key,skipMemory){
    if(!bytes||!bytes.length||bytes.length%step||(!prepared&&bytes.length>cacheFrames*step))return false;
    plan=prepared||SongStagePlan(bytes);state=source;identity=key||'';
    if(!skipMemory){
      remember(key,bytes);
      if(current&&key){lastGen=current.generation;lastOriginKey=key;lastOrigin=source;}
    }
    return true;
  }
  function needsAnalysis(){
    return selected()&&active&&!worker&&((!plan&&['idle','off','suspended'].includes(state))||state==='preview');
  }
  async function loadPreview(url,ownerGen,ownerEpoch,signal){
    if(!url||!selected()||!active||plan||worker||!current||current.generation!==ownerGen||current.analysisEpoch!==ownerEpoch)return false;
    const ticket=task;
    try{
      const r=await fetch(url,signal?{signal:signal}:undefined);
      if(!r||!r.ok||r.status!==200)return false;
      const bytes=new Uint8Array(await r.arrayBuffer());
      if(ticket!==task||!active||!selected()||!current||current.generation!==ownerGen||current.analysisEpoch!==ownerEpoch)return false;
      if(plan&&state!=='preview')return false;
      if(!bytes||bytes.length<500*step||bytes.length%step||bytes.length>cacheFrames*step)return false;
      const prepared=SongStagePlan(bytes);
      return accept(bytes,prepared,'preview','__preview__:'+ownerGen+':'+ownerEpoch,true);
    }catch(ignored){
      return false;
    }
  }
  async function restore(key){
    if(!selected()||!active)return true;
    if(!key)return false;
    if((plan||worker)&&key===identity)return true;
    let ticket=task, token=cacheToken(key);
    let data=memory.get(key),from='memory';
    if(data&&current&&current.generation===lastGen&&key===lastOriginKey&&lastOrigin){
      from=lastOrigin;
    }
    try{
      if(!data&&token){
        const r=await fetch('/emily/stage/'+epoch+'/'+token);
        if(r.ok){
          data=new Uint8Array(await r.arrayBuffer());
          const origin=r.headers&&r.headers.get('X-Song-Stage-Origin');
          from=origin==='fresh'?'ready':(origin==='prewarm'?'prewarm':(origin==='memory'?'memory':'disk'));
        }
      }
    }catch(ignored){}
    if(ticket!==task||!active||!selected())return true;
    if(!data||!data.length||data.length%step||data.length>cacheFrames*step)return false;
    const started=now();
    function install(prepared){
      if(ticket!==task||!active||!selected())return;
      stop();
      if(accept(data,prepared,from,key,false)){
        cacheHits++;stats={ms:0,copyMs:0,frames:plan.n,ratio:0,elapsed:Math.round(now()-started),complete:true};
      }
    }
    // A cached song skips the network weights, FFT and inference entirely. Build its
    // envelopes off the rendering thread as well, especially on low-power devices.
    if(data.length>1600*step&&typeof Worker==='function'){
      try{
        const wasPreview=state==='preview';
        stop();
        ticket=task;
        worker=compute(false);
        identity=key;state=wasPreview?'preview':(from==='ready'?'analyzing':'restoring');
        worker.onerror=function(ev){if(ev.preventDefault)ev.preventDefault();install(null);};
        worker.onmessage=function(ev){install(ev.data.plan);};
        worker.postMessage({cached:data});
        return true;
      }catch(ignored){}
    }
    install(null);
    return true;
  }
  function job(){
    let fn,data,process;
    self.onmessage=function(e){
      const v=e.data, a=performance.now();
      let ms=0;
      if(v.cached)data=v.cached;
      else{
        if(v.weights){fn=self.start(v.weights);process=fn.song(v.total);}
        data=process(v.l,v.r,v.rate,v.origin,v.first,v.frames,v.pos,v.end);
        ms=performance.now()-a;
        if(v.end<v.total){self.postMessage({ms:ms});return;}
      }
      const result=self.layout(data);
      const transfers=[data.buffer];
      for(const name in result)if(ArrayBuffer.isView(result[name]))transfers.push(result[name].buffer);
      self.postMessage({ms:ms,kernel:fn?fn.kernel:'cache',bytes:data,plan:result,planMs:performance.now()-a-ms},transfers);
    };
  }
  function compute(inference){
    const source=(inference?'self.start=('+SongStageEstimator.toString()+');':'')+
      'self.layout=('+SongStagePlan.toString()+');('+job.toString()+')();';
    workerUrl=URL.createObjectURL(new Blob([source],{type:'application/javascript'}));
    return new Worker(workerUrl);
  }
  function decoded(buffer,key,owner,decodeMs){
    if(!active||!selected()||!current||owner!==current.generation||(plan&&state!=='preview')||worker)return;
    if(typeof Worker!=='function'||!host.SongStageWeights){end('unavailable');return;}
    const rate=buffer.sampleRate, frames=Math.ceil(buffer.length*frameRate/rate);
    if(!Number.isSafeInteger(frames)||rate<8000||rate>192000||frames<1){end('unsupported');return;}
    stop();
    // 10% is a measurement target, never a timeout. Finish every block for the
    // current track even on slower devices. Discard only if its owner is gone.
    const ticket=task, duration=1000*buffer.length/rate, started=now();
    let pos=0,ms=0,copyMs=0,endFrame=0;
    identity=key||'';state='analyzing';coldAt=started;rendered=false;
    function measure(planMs){
      const elapsed=now()-started;
      stats={ms:Math.round(ms),copyMs:Math.round(copyMs),planMs:Math.round(planMs),frames:pos,
        durationMs:Math.round(duration),decodeMs:Math.round(decodeMs||0),ratio:(ms+copyMs+planMs)/duration,
        elapsed:Math.round(elapsed),wallRatio:elapsed/duration,complete:pos===frames};
    }
    try{
      worker=compute(true);
      const l=buffer.getChannelData(0),r=buffer.numberOfChannels>1?buffer.getChannelData(1):l;
      function advance(){
        if(ticket!==task||!worker)return;
        try{
          const sliceStart=now();
          const first=Math.max(0,pos-context);
          endFrame=Math.min(pos+chunk,frames);
          const stopAt=Math.min(frames,endFrame+context);
          const origin=Math.max(0,Math.floor((first-2)*rate/frameRate));
          const end=Math.ceil((stopAt+2)*rate/frameRate);
          const left=l.slice(origin,end),right=l===r?left:r.slice(origin,end);
          worker.postMessage({l:left,r:right,rate:rate,origin:origin,first:first,frames:stopAt-first,
            total:frames,pos:pos,end:endFrame,weights:pos===0?host.SongStageWeights:null},
            l===r?[left.buffer]:[left.buffer,right.buffer]);
          copyMs+=now()-sliceStart;
        }catch(ignored){end('unavailable');}
      }
      worker.onerror=function(ev){if(ev&&ev.preventDefault)ev.preventDefault();if(ticket===task)end('unavailable');};
      worker.onmessage=function(ev){
        if(ticket!==task||!selected()||!active){discards++;return;}
        try{
          const result=ev.data;
          ms+=result.ms;pos=endFrame;
          measure(result.planMs||0);
          if(pos<frames){
            advance();
            return;
          }
          if(!result.bytes||result.bytes.length!==frames*step||!result.plan||result.plan.n!==frames){
            end('unavailable');return;
          }
          stats.kernel=result.kernel;
          end('ready');
          if(accept(result.bytes,result.plan,'ready',key)){
            // The cache size limits persistence only, never the number of frames analysed.
            const token=frames<=cacheFrames?cacheToken(key):'';
            if(token)try{Android.saveStage(String(epoch),token,base64(result.bytes));cacheWrites++;}catch(ignored){}
          }
        }catch(ignored){end('unavailable');}
      };
      advance();
    }catch(ignored){end('unavailable');}
  }
  function sample(time,dt,playing){
    let p=plan,t=time,source='song';
    if(mix){
      // The decoder and title can switch early. Only the actually audible bridge owns this interval.
      p=prevMix&&prevMix.plan;source='mix';
      if(p)t=(mix.ms+Math.min(190,Math.max(0,now()-mixAt))*(current.playing?current.playbackSpeed||1:0)-prevMix.first)/1000;
    }
    const idx=t*frameRate-.5;
    if(!Number.isFinite(time)||time<0||!Number.isFinite(idx))return resetFx();
    if(lastTime>=0&&fx.source===source&&(t<lastTime-.1||t>lastTime+.8))resetFx();
    lastTime=t;
    // A held A/B comparison mutes only the influence of the model; decoding,
    // cache ownership and the audible media clock continue without interruption.
    const valid=playing&&selected()&&active&&p&&idx>=-.5&&idx<p.n-.5&&!(host.SongTuning&&host.SongTuning.original);
    const k=valid?Math.max(0,Math.floor(idx)):0,j=valid?Math.min(p.n-1,k+1):0,u=clamp(idx-k);
    const strength=valid?(.42+.58*p.confidence[k])*(source==='mix'?Math.min(1,k/6,(p.n-k)/6):1):0;
    const delta=Math.min(.10,dt);
    // One shared analysis; changing layers must never start a second decode.
    const settle=1-Math.exp(-delta/.092);
    const partsWanted=mode==='parts'||mode==='arrange',structureWanted=mode==='sections'||mode==='arrange';
    if(!fx.amount){partsMix=+partsWanted;structureMix=+structureWanted;}
    partsMix+=(+partsWanted-partsMix)*settle;
    structureMix+=(+structureWanted-structureMix)*settle;
    if(!partsWanted&&partsMix<.001)partsMix=0;
    if(!structureWanted&&structureMix<.001)structureMix=0;
    fx.amount+=(strength-fx.amount)*(1-Math.exp(-delta/(valid ? .135 : .108)));
    fx.parts=fx.amount*partsMix;
    if(!valid){
      if(fx.amount<.001)resetFx();
      return;
    }
    if(!rendered&&coldAt){peakDelay=now()-coldAt;rendered=true;}
    fx.source=source;
    for(const name of lanes){
      const v=p[name];
      fx[name]=name==='age'?v[k]:v[k]+u*(v[j]-v[k]);
    }
    fx.lift*=structureMix;fx.build*=structureMix;
    fx.section='';
    if(structureWanted)for(let i=p.sections.length-1;i>=0;i--){
      if(p.sections[i].at<=k){fx.section=p.sections[i].role;break;}
    }
  }
  function camera(beat){
    if(!beat||!fx.parts||!selected()||!Number.isFinite(beat.strength))return beat;
    let punch=fx.hit;
    if(plan&&!mix&&Number.isFinite(beat.time)){
      const i=Math.floor(beat.time*frameRate);
      for(let j=Math.max(0,i-3);j<=Math.min(plan.n-1,i+3);j++)punch=Math.max(punch,plan.kick[j]);
    }
    // Modulate only events already accepted by EmilyRhythm. Long bass or hats cannot start a shake.
    const factor=1+fx.parts*(.68*punch+.14*fx.drum-.62);
    const result=Object.assign({},beat,{strength:clamp(beat.strength*factor)});
    if(Number.isFinite(beat.impact))result.impact=clamp(beat.impact*factor);
    return result;
  }
  function phase(){
    if(!selected())return 'off';
    if(mix)return prevMix&&prevMix.plan?'mix':'pcm';
    return state;
  }
  function stateOf(){
    return {mode:mode,hasTrace:!!(prevMix&&prevMix.plan),phase:selected()?state:'off',analysis:stats,firstVisualMs:Math.round(peakDelay),
      cacheHits:cacheHits,cacheWrites:cacheWrites,bytes:total,discards:discards,sections:plan?plan.sections.length:0,
      controls:Object.assign({},fx)};
  }
  host.SongStage={needsAnalysis:needsAnalysis,settings:settings,transport:transport,suspend:suspend,clear:invalidate,restore:restore,loadPreview:loadPreview,decoded:decoded,
    controls:fx,sample:sample,camera:camera,phase:phase,state:stateOf,selected:selected};
})(window);
