/* SONG · four-source visual envelopes. Local analysis worker; no playback or network access.
 * The small temporal network estimates source power, never isolated audio. See tools/AutoMixLab/stage. */
function SongStageEstimator(weights) {
  'use strict';
  const size=1024, hop=320, bins=48, input=97, width=weights.width;
  const win=new Float32Array(size), cos=new Float32Array(512), sin=new Float32Array(512);
  const rev=new Uint16Array(size), r=new Float32Array(size), im=new Float32Array(size);
  const mid=new Float32Array(bins), side=new Float32Array(bins), old=new Float32Array(24);
  const edges=weights.edges, bands=weights.bands;
  for(let i=0;i<size;i++){
    const a=i*Math.PI*2/size;
    win[i]=.5-.5*Math.cos(a);
    if(i<512){cos[i]=Math.cos(a);sin[i]=-Math.sin(a);}
    let v=0;for(let j=i,k=0;k<10;k++,j>>=1)v=(v<<1)|(j&1);
    rev[i]=v;
  }
  const layers=weights.layers.map(function(layer){
    const q=atob(layer.q), w=new Float32Array(q.length), bias=new Float32Array(layer.bias);
    const stride=q.length/bias.length;
    for(let y=0,i=0;y<bias.length;y++)for(let j=0;j<stride;j++,i++){
      w[i]=((q.charCodeAt(i)<<24)>>24)*layer.scale[y];
    }
    return {w:w,b:bias};
  });
  const clamp=(x,min,max)=>Math.min(max,Math.max(min,x));
  // A linear-phase antialias filter, tabulated for fractional sample positions. Each
  // chunk has its own absolute sample origin; there is no block-by-block rate drift.
  let lastRate=0, table;
  function resample(l,rt,rate,origin,first,count){
    const step=rate/16000, span=Math.ceil(Math.max(1,step)*4);
    if(rate!==lastRate){
      table=new Float32Array(span*2*64);
      const cutoff=Math.min(1,1/step)*.95;
      for(let j=0;j<64;j++){
        let base=j*span*2, sum=0;
        for(let k=0;k<2*span;k++){
          const t=k+1-span-j/64, x=t*Math.PI*cutoff;
          const coeff=(x===0?1:Math.sin(x)/x)*(.5+.5*Math.cos(t*Math.PI/span));
          table[base+k]=coeff;sum+=coeff;
        }
        for(let k=0;k<2*span;k++)table[base+k]/=sum;
      }
      lastRate=rate;
    }
    const a=new Float32Array(count), b=new Float32Array(count);
    for(let i=0;i<count;i++){
      const pos=(first+i)*step-origin, p=Math.floor(pos), m=Math.floor((pos-p)*64)*2*span;
      const start=p+1-span, limit=Math.min(2*span,l.length-start);
      let x=0,y=0;
      for(let j=Math.max(0,-start);j<limit;j++){
        const c=table[m+j];x+=c*l[start+j];y+=c*rt[start+j];
      }
      a[i]=(x+y)*.5;b[i]=(x-y)*.5;
    }
    return [a,b];
  }
  function spectrum(a,b,lo){
    // One complex transform carries the middle and side channels as two real signals.
    for(let i=0;i<size;i++){const j=rev[i];r[j]=a[lo+i]*win[i];im[j]=b[lo+i]*win[i];}
    for(let half=1;half<size;half*=2){
      const step=512/half;
      for(let off=0;off<size;off+=2*half)for(let i=off,k=0;i<off+half;i++,k+=step){
        const j=i+half,c=cos[k],s=sin[k],x=c*r[j]-s*im[j],y=c*im[j]+s*r[j];
        r[j]=r[i]-x;im[j]=im[i]-y;r[i]+=x;im[i]+=y;
      }
    }
    for(let k=0;k<bins;k++){
      let m=0,s=0;
      for(let i=edges[k];i<edges[k+1];i++){
        const j=size-i, x=r[i]+r[j],y=im[i]-im[j],u=r[i]-r[j],v=im[i]+im[j];
        m+=x*x+y*y;s+=u*u+v*v;
      }
      mid[k]=(m+s)/786432;side[k]=s/786432;
    }
  }
  function frontend(a,b,frames){
    const features=new Float32Array(frames*input), power=new Float32Array(frames*5);
    const history=new Float32Array(3),sub=new Float64Array(frames+1),total=new Float64Array(frames+1);
    for(let t=0;t<frames;t++){
      spectrum(a,b,t*hop);
      const ix=t*input;
      let level=0;
      for(let p=0;p<5;p++){
        let sum=0;
        for(let i=bands[p];i<bands[p+1];i++)sum+=mid[i];
        power[t*5+p]=sum;level+=sum;
      }
      sub[t+1]=sub[t]+mid[0]+mid[1]+mid[2]+mid[3]+mid[4];
      total[t+1]=total[t]+level;
      const ln=Math.log(level+1e-10);
      for(let j=0;j<bins;j++)features[ix+j]=Math.log(mid[j]+level*1e-7+1e-12)-ln;
      for(let j=0;j<24;j++){
        const e=mid[2*j]+mid[2*j+1], m=Math.log(e+level*1e-6+1e-10);
        features[ix+48+j]=(side[2*j]+side[2*j+1])/(e+level*1e-5+1e-11);
        features[ix+72+j]=t?m-old[j]:0;old[j]=m;
      }
      if(!t)history.fill(ln);
      features[ix+96]=ln-history[t%3];history[t%3]=ln;
      for(let j=0;j<input;j++)
        features[ix+j]=clamp((features[ix+j]-weights.mean[j])*weights.scale[j],-5,5);
    }
    return {features:features,power:power,sub:sub,total:total};
  }
  function infer(features,frames){
    let a=features;
    const h=new Float32Array(frames*width), g=new Float32Array(frames*width);
    for(let i=0;i<layers.length;i++){
      const layer=layers[i], b=layer.b, w=layer.w, out=b.length;
      const last=i===layers.length-1, dest=last?new Float32Array(frames*out):a===h?g:h;
      const d=weights.dilation[i-1]||0, stride=i===0?input:width;
      const span=d?3:1;
      for(let t=0;t<frames;t++){
        const offset=t*stride;
        for(let y=0,wi=0;y<out;y++){
          let z=b[y]+(d?a[offset+y]:0);
          for(let part=0;part<span;part++){
            let j=offset+(part-1)*d*stride;
            if(j<0||j>=a.length){wi+=stride;continue;}
            const end=j+stride;
            for(;j+3<end;j+=4,wi+=4)
              z+=a[j]*w[wi]+a[j+1]*w[wi+1]+a[j+2]*w[wi+2]+a[j+3]*w[wi+3];
            for(;j<end;j++,wi++)z+=a[j]*w[wi];
          }
          dest[t*out+y]=last?z:Math.max(0,z);
        }
      }
      a=dest;
    }
    return a;
  }
  // The optional import-free SIMD module computes the same convolutions as infer().
  // A WebView without SIMD runs the identical model, at the same temporal resolution.
  function accelerated(){
    if(!weights.simd || width!==64 || typeof WebAssembly!=='object')return null;
    try{
      const str=atob(weights.simd),bin=new Uint8Array(str.length);
      for(let i=0;i<str.length;i++)bin[i]=str.charCodeAt(i);
      const mod=new WebAssembly.Module(bin);
      if(WebAssembly.Module.imports(mod).length)return null;
      const kernel=new WebAssembly.Instance(mod,{}).exports;
      const start=kernel.base(),memory=new Float32Array(kernel.memory.buffer,start,kernel.capacity());
      const h=1104*input,g=h+1104*width;
      let next=g+1104*width;
      const addr=i=>start+4*i;
      const steps=layers.map(function(layer,i){
        const out=layer.b.length,stride=layer.w.length/out;
        const dim=i?width:input,d=weights.dilation[i-1]||0;
        const b=next;next+=out;
        const w=next;next+=layer.w.length;
        if(out%4 || stride!==dim*(d?3:1)||next>memory.length)throw Error('stage layout');
        memory.set(layer.b,b);
        for(let k=0;k<stride;k++)for(let j=0;j<out;j++)memory[w+k*out+j]=layer.w[j*stride+k];
        return {w:addr(w),b:addr(b),dim:dim,out:out,d:d};
      });
      return function(features,n){
        memory.set(features,0);
        let prev=0;
        for(let i=0;i<steps.length;i++){
          const p=steps[i],dest=prev===h?g:h;
          kernel.conv(addr(prev),addr(dest),p.w,p.b,n,p.dim,p.out,p.d,i===steps.length-1?1:0);
          prev=dest;
        }
        return memory.subarray(prev,prev+n*20);
      };
    }catch(ignored){return null;}
  }
  let fast=accelerated();
  function analyze(l,rt,rate,origin,first,frames,cues,offset,pos,end){
    if(rate<8000||rate>192000||frames<=0||frames>1100||l.length!==rt.length)throw Error('stage input');
    const data=resample(l,rt,rate,origin,first*hop-352,frames*hop+704);
    const {features,power,sub,total:levels}=frontend(data[0],data[1],frames);
    let z;
    if(fast)try{z=fast(features,frames);}catch(ignored){fast=null;analyze.kernel='js';}
    if(!z)z=infer(features,frames);
    const result=new Uint8Array(frames*8), p=new Float64Array(7);
    for(let t=0;t<frames;t++){
      p.fill(0);let confidence=0;
      for(let i=0;i<5;i++){
        const k=t*20+i*4, energy=power[t*5+i], peak=Math.max(z[k],z[k+1],z[k+2],z[k+3]);
        let total=0;
        for(let j=k;j<k+4;j++){z[j]=Math.exp(z[j]-peak);total+=z[j];}
        const gain=energy/total;
        for(let j=0;j<4;j++)p[j]+=gain*z[k+j];
        if(i===0)p[4]+=gain*z[k];
        if(i>=3)p[5]+=gain*z[k];
        p[6]+=energy;confidence+=gain;
      }
      // The network suppresses instrumental false positives. When vocal energy is
      // plausible, the formant band recovers attacks lost to decorrelation/reverb.
      const formant=Math.sqrt(power[t*5+2]), lead=Math.sqrt(p[3]);
      if(cues&&t+offset>=pos&&t+offset<end){
        const k=3*(t+offset);
        cues[k]=lead;cues[k+1]=formant;cues[k+2]=p[6];
      }
      // Speaker captures can have strong room rumble while bass notes are absent.
      // Require some actual fundamental energy before driving sustained sub motion.
      const lo=Math.max(0,t-24),hi=Math.min(frames,t+25);
      const fundamental=(sub[hi]-sub[lo])/(levels[hi]-levels[lo]+1e-9);
      const support=clamp((fundamental-.0002)/.021,0,1);
      p[1]*=.007+.993*support;
      // 1/3 dB per byte, from -85 dBFS; last byte is energy-weighted mask concentration.
      for(let j=0;j<7;j++)result[t*8+j]=clamp(Math.round(255+30*Math.log10(p[j]+1e-12)),0,255);
      result[t*8+7]=Math.round(255*clamp(confidence/(p[6]+1e-10),0,1));
    }
    return result;
  }
  // Keep only compact intermediate estimates until the entire song is ready. A
  // brief vocal double can be wide enough to resemble accompaniment in isolation.
  // Four to five seconds of neighbouring evidence protects sustained phrases, and
  // the mask stays closed on instrumental sections. No second model evaluation.
  analyze.song=function(total){
    const data=new Uint8Array(total*8);
    const cues=new Float32Array(total*3);
    let written=0;
    return function(l,r,rate,origin,first,frames,pos,end){
      if(pos!==written||first>pos||end>first+frames||end>total)throw Error('stage order');
      const block=analyze(l,r,rate,origin,first,frames,cues,first,pos,end);
      data.set(block.subarray((pos-first)*8,(end-first)*8),pos*8);
      written=end;
      if(end!==total)return null;
      const energy=new Float64Array(total+1),vocal=new Float64Array(total+1);
      const gate=x=>{const v=clamp(x,0,1);return v*v*(3-2*v);};
      for(let i=0;i<total;i++){
        energy[i+1]=energy[i]+cues[i*3+2];
        vocal[i+1]=vocal[i]+cues[i*3]*cues[i*3];
      }
      const supported=gate((Math.sqrt(vocal[total]/Math.max(1e-7,energy[total]))-.055)/.135);
      for(let i=0;i<total;i++){
        const a=Math.max(0,i-125),b=Math.min(total,i+125);
        const share=Math.sqrt((vocal[b]-vocal[a])/Math.max(1e-7,energy[b]-energy[a]));
        const active=gate((share-.115)/.2);
        const lead=cues[i*3],form=cues[i*3+1],amp=Math.sqrt(cues[i*3+2]);
        const voiced=clamp((lead/(amp+.00003)-.006)/.115,0,1);
        const cue=.56*lead+.44*form*Math.max(voiced,active)*Math.max(active,supported);
        data[i*8+3]=clamp(Math.round(255+60*Math.log10(cue+1e-10)),0,255);
      }
      return data;
    };
  };
  analyze.kernel=fast?'simd':'js';
  return analyze;
}
if(typeof module!=='undefined'&&module.exports)module.exports=SongStageEstimator;
