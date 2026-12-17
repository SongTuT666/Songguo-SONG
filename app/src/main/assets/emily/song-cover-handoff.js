// One pair, one continuous particle field. PCM pre-read can prepare the image, never advance it.
(function(root){
  'use strict';
  var flow=null;
  function clamp(x){return Math.max(0,Math.min(1,Number(x)||0));}
  function newFlow(from,to){
    if(root.SongDuetPalette)root.SongDuetPalette.begin(from,to);
    return {from:from,to:to,progress:0,target:0,url:'',commit:null,live:false,
      preview:false,owner:from,clock:false,old:null};
  }
  function finish(freeze){
    var f=flow;flow=null;
    if(root.SongDuetPalette)root.SongDuetPalette.reset();
    if(!f||!f.live)return;
    if(!freeze&&f.old&&f.owner===f.from)EmilyScene.restoreEndpoint(f.old);
    EmilyScene.endCoverFlow(!freeze);
  }
  function begin(f,commit,preview){
    if(!commit||flow!==f||f.live)return false;
    if(preview)f.old=EmilyScene.coverEndpoint();
    if(!EmilyScene.beginCoverFlow())return false;
    if(commit()===false){EmilyScene.endCoverFlow(true);return false;}
    if(!preview&&root.SongDuetPalette)root.SongDuetPalette.committed(f.to);
    f.commit=null;f.live=true;f.preview=preview;
    uniforms.uCoverFlow.value=2;
    uniforms.uColorMixT.value=0;
    uniforms.uLoading.value=0;
    return true;
  }
  function prepare(f,url){
    f.url=url;
    EmilyScene.setCover(url,{transaction:true,preview:true,onPrepared:function(commit,token,canvas){
      if(flow!==f||(f.owner!==f.from&&f.owner!==f.to)||f.url!==url)return;
      f.commit=commit;
      if(root.SongDuetPalette)root.SongDuetPalette.prepare(f.to,canvas);
      if(!f.live&&(f.target>0||f.owner===f.to)){
        if(!begin(f,f.commit,true))f.commit=null;
        else if(f.owner===f.to){
          f.old=null;
          if(EmilyScene.onCoverReady)EmilyScene.onCoverReady();
          if(root.EmilyHost&&root.EmilyHost.onPreviewStateChange)root.EmilyHost.onPreviewStateChange(f.to,true);
        }
      }
    },onError:function(){
      if(flow===f&&f.url===url){
        f.url='';
        if(f.owner===f.to&&root.EmilyHost&&root.EmilyHost.onPreviewStateChange){
          root.EmilyHost.onPreviewStateChange(f.to,false);
        }
      }
      /* The ordinary host packet will supply B if possible. */
    }});
  }
  // Called once per accepted transport, including the title change half way through a mix.
  // Return true on a change when the old field should be held until the real cover is ready.
  function transport(value,changed,eligible){
    var mix=value.visualMix,key=value.key,f=flow;
    if(!eligible){finish(false);return false;}
    if(f&&changed&&key!==f.to){
      finish(true);f=null;
    }
    if(!f&&changed){
      f=flow=newFlow(mix&&mix.to===key?mix.from:'',key);
    }
    if(!f&&mix&&key===mix.from&&mix.url)f=flow=newFlow(mix.from,mix.to);
    if(!f)return false;
    var paired=!!mix&&mix.from===f.from&&mix.to===f.to;
    f.clock=paired;
    f.owner=key;
    if(paired){
      f.target=clamp(mix.progress);
      if(key===f.from&&!f.url&&mix.url)prepare(f,mix.url);
    }else {
      f.target=key===f.to?1:0;
      if(key===f.from&&!f.live){finish(false);return false;}
    }
    if(!f.live&&f.commit&&(f.target>0||key===f.to)){
      if(!begin(f,f.commit,true))f.commit=null;
    }
    if(changed&&f.preview&&f.live){
      f.old=null;
      if(EmilyScene.onCoverReady)EmilyScene.onCoverReady();
    }
    return changed;
  }
  function holding(key){return !!flow&&flow.owner===key&&flow.to===key;}
  function ownsPreview(key){return holding(key)&&flow.live&&flow.preview;}
  function preparing(key){return !!flow&&flow.to===key&&!flow.live&&!!flow.url&&!flow.commit;}
  function commitCurrent(key,commit){
    if(!holding(key)||flow.live)return false;
    return begin(flow,commit,false);
  }
  function step(dt){
    var f=flow;
    if(!f||!f.live)return;
    // Smooth the native cadence in frame time. A held audible sample is a hard bound.
    // A manual next, or an interrupted bridge, takes a short continuous route to its endpoint.
    var diff=f.target-f.progress;
    var limit=Math.min(.08,Math.max(0,dt))/(f.clock ? .48 : .96);
    if(f.clock)diff*=1-Math.exp(-dt/.055);
    f.progress=clamp(f.progress+Math.max(-limit,Math.min(limit,diff)));
    if(Math.abs(f.progress-f.target)<.00005)f.progress=f.target;
    uniforms.uColorMixT.value=f.progress;
    uniforms.uLoading.value=0;
    if(!f.clock&&f.progress===f.target)finish(false);
  }
  function state(){
    return flow?{live:flow.live,clock:flow.clock,progress:flow.progress,target:flow.target}:null;
  }
  root.SongCoverHandoff={transport:transport,holding:holding,ownsPreview:ownsPreview,preparing:preparing,
    commitCurrent:commitCurrent,step:step,reset:function(){finish(false);},state:state};
})(window);
