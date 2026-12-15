/* SONG stage analysis. Each 20 ms frame contains seven log-RMS values and confidence.
 * Columns are drums, bass, accompaniment, voice, low kit, upper kit, mix, confidence.
 * This file never opens media, changes playback, or synthesizes a beat. */
function SongStagePlan(bytes) {
  'use strict';
  const n=bytes.length>>>3;
  if(n<1||n*8!==bytes.length)throw Error('stage data');
  const unit=x=>Math.max(0,Math.min(1,x));
  const ease=x=>{x=unit(x);return x*x*(3-2*x);};
  const db=new Float32Array(256);
  for(let i=1;i<256;i++)db[i]=Math.pow(10,(i-255)/60);
  function quantile(column,fraction) {
    const bins=new Uint32Array(256);
    for(let i=column;i<bytes.length;i+=8)bins[bytes[i]]++;
    let count=0;
    for(let i=0;i<256;i++){count+=bins[i];if(count>=n*fraction)return db[i];}
    return 1;
  }
  // A nearly absent lane must stay quiet: never normalise the separation floor to 1.
  const ref=Math.max(.006,quantile(6,.88));
  const rms=[.52,.44,.56,.47,.42,.16,1].map((floor,j)=>
    Math.max(j===6?ref:ref*floor,quantile(j,.94)));
  const drum=new Float32Array(n),air=new Float32Array(n),kick=new Float32Array(n);
  const voice=new Float32Array(n),bass=new Float32Array(n),bed=new Float32Array(n);
  const lift=new Float32Array(n), build=new Float32Array(n),level=new Float32Array(n);
  const certainty=new Float32Array(n), peaks=new Float32Array(n), tickAge=new Float32Array(n);
  let vocalPower=0,totalPower=0,localVoice=0,localTotal=0,peakVoice=0;
  for(let i=0;i<n;i++){
    const v=db[bytes[i*8+3]],m=db[bytes[i*8+6]];
    vocalPower+=v*v;totalPower+=m*m;localVoice+=v*v;localTotal+=m*m;
    if(i%50===49||i===n-1){
      peakVoice=Math.max(peakVoice,Math.sqrt(localVoice/(localTotal+ref*ref*2.5)));
      localVoice=localTotal=0;
    }
  }
  // Low-level instrumental leakage is common in the formant band. A real solo
  // still opens the gate, even if it is brief relative to a long introduction.
  const voiceReliability=Math.max(ease((Math.sqrt(vocalPower/(totalPower+1e-12))-.06)/.16),ease((peakVoice-.26)/.30));
  let last=0,low=0,top=0,body=0,trigger=-100,impact=0;
  const follow=(a,i,x,up,down)=>{const z=i?a[i-1]:x; a[i]=z+(x-z)*(x>z?up:down);};
  for(let i=0,k=0;i<n;i++,k+=8) {
    const amplitude=db[bytes[k+6]], gate=ease((amplitude/ref-.016)/.14);
    const music=unit(amplitude/ref),v=db[bytes[k+3]];
    const d=unit(db[bytes[k]]/rms[0])*gate,l=unit(db[bytes[k+4]]/rms[4])*gate;
    const h=unit(db[bytes[k+5]]/rms[5])*gate;
    const onset=unit(Math.max(0,l-low)*1.4+Math.max(0,d-body)*.92);
    const hats=unit(Math.max(0,h-top)*1.55+.23*h);
    const punch=onset*(.08+.92*ease(l/.40));
    // One local maximum per hit. Hats get a surface response only, never camera impulses.
    if(punch>.19 && i-trigger>=6 && punch>last){trigger=i;impact=punch;}
    else if(i-trigger<=2)impact=Math.max(impact,punch);
    tickAge[i]=unit((i-trigger)/19);
    peaks[i]=impact*(1-ease((i-trigger-1)/18));
    kick[i]=punch;last=punch;
    low+=.38*(l-low);body+=.40*(d-body);top+=.42*(h-top);
    follow(air,i,hats,.73,.30);follow(drum,i,d,.6,.20);
    follow(voice,i,voiceReliability*ease((v/rms[3]-.06)/.84)*ease((v/(amplitude+.0001)-.08)/.28)*gate,.39,.115);
    follow(bass,i,unit(db[bytes[k+1]]/rms[1])*gate,.15,.074);
    follow(bed,i,unit(db[bytes[k+2]]/rms[2])*gate,.17,.079);
    follow(level,i,music,.18,.08);
    follow(certainty,i,gate*ease((bytes[k+7]/255-.29)/.53),.16,.085);
  }
  // Section evidence: local contrast and recurring combinations of activity. Only
  // transitions with a real leading attack get a pre-roll and a release.
  const spans=[],active=[];
  const width=100;
  function summary(lo,hi){
    let d=0,b=0,v=0,x=0,l=0,h=0,nt=0;
    for(let i=lo;i<hi;i++){
      d+=drum[i];b+=bass[i];v+=voice[i];x+=bed[i];l+=level[i];h+=air[i];
      if(kick[i]>.28)nt++;
    }
    const s=1/Math.max(1,hi-lo),e=(d*.29+b*.19+x*.12+v*.12+l*.23+h*.05)*s;
    return {d:d*s,b:b*s,v:v*s,x:x*s,l:l*s,h:h*s,nt:nt,e:e};
  }
  for(let i=0;i<n;i+=width)active.push(summary(i,Math.min(i+width,n)));
  let sorted=active.map(s=>s.e).sort((a,b)=>a-b);
  const topEnergy=sorted[Math.floor(sorted.length*.78)],bottom=sorted[Math.floor(sorted.length*.24)];
  const change=new Float32Array(n), roles=[], targets=[];
  const distance=(a,b)=>.28*Math.abs(a.d-b.d)+.19*Math.abs(a.b-b.b)+.24*Math.abs(a.v-b.v)+
    .135*Math.abs(a.x-b.x)+.075*Math.abs(a.h-b.h)+.08*Math.abs(a.l-b.l);
  function repeats(j) {
    // A repeated loud frame is not a chorus. Require a similar neighbouring
    // sequence and at least twelve seconds between the two matching phrases.
    if(j<1||j>=active.length-1)return false;
    // Limit the neighbourhood search, not the song length.
    for(let k=Math.max(1,j-120);k<Math.min(active.length-1,j+121);k++){
      if(Math.abs(k-j)<6||distance(active[k],active[j])>.092)continue;
      let d=0;
      for(let m=-1;m<=1;m++)d+=distance(active[j+m],active[k+m]);
      if(d<.27)return true;
    }
    return false;
  }
  let lastBuild=-500,hot=false;
  for(let j=0;j<active.length;j++){
    const a=active[j],start=j*width,prev=j?active[j-1]:a,next=active[j+1]||a;
    const energy=.23*prev.e+.54*a.e+.23*next.e;
    const rising=a.e-prev.e, strong=energy>=topEnergy*(hot ? .86 : .95);
    const full=strong && energy>bottom+(hot ? .027 : .049) && energy>.31;
    const same=full&&repeats(j);
    let role=a.l<.06?'quiet':a.v>.17?'verse':'interlude';
    if(full && a.d>.21 && (a.nt>=2||hot))role=a.v<.18?'drop':same?'hook':'peak';
    if(!full && a.d<.13 && prev.d>.29 && a.l>.06)role='break';
    if(j<3 && a.v<.12 && !full && a.l>.06)role='intro';
    if(j>=active.length-3 && a.e<bottom && !full && a.l>.06)role='outro';
    roles.push(role);
    hot=full;
    const high=full?unit((energy-bottom)/Math.max(.18,topEnergy-bottom))*(same ? .88 : .67):0;
    targets.push(high);
    // Locate an actual kick near the change. No artificial beat is generated in
    // silence, during a voice-only rise or repeatedly within the same build-up.
    if(j>=1 && n>=450 && a.e>.30 && rising>.095 && a.d-prev.d>.075 && start-lastBuild>=260){
      let index=-1,best=.24;
      for(let k=Math.max(0,start-48);k<Math.min(n,start+54);k++){
        const score=kick[k]-.0032*Math.abs(k-start);
        if(score>best){index=k;best=score;}
      }
      if(index>=0) {
        lastBuild=index;
        const amount=ease(rising/.30);
        for(let k=Math.max(0,index-142);k<index;k++)build[k]=Math.max(build[k],amount*ease(1-(index-k)/142)*ease(level[k]/.19));
        for(let k=index;k<Math.min(n,index+85);k++)change[k]=Math.max(change[k],amount*(1-ease((k-index)/85)));
      }
    }
  }
  const loud=v=>v==='hook'||v==='peak';
  for(let j=0;j<roles.length;j++){
    const start=j*width;
    let role=roles[j];
    if(role!=='quiet'&&role!=='break'&&j&&j+1<roles.length){
      const left=roles[j-1],right=roles[j+1];
      if(left===right&&left!=='quiet')role=left;
      if(loud(left)&&loud(role)&&loud(right))role=left==='hook'||right==='hook'?'hook':role;
    }
    for(let i=start;i<Math.min(n,start+width);i++)follow(lift,i,targets[j],.048,.028);
    if(!spans.length||spans[spans.length-1].role!==role)spans.push({at:start,role:role});
  }
  for(let i=0;i<n;i++)lift[i]=Math.max(lift[i],change[i]);
  return {n:n,drum:drum,air:air,hit:peaks,age:tickAge,kick:kick,voice:voice,bass:bass,bed:bed,level:level,
    confidence:certainty,build:build,lift:lift,sections:spans};
}
if(typeof module!=='undefined'&&module.exports)module.exports=SongStagePlan;
