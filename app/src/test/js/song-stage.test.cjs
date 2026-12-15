'use strict';
const assert=require('node:assert/strict');
const test=require('node:test');
const vm=require('node:vm');
const fs=require('node:fs');
const path=require('node:path');
const dir=path.join(__dirname,'../../main/assets/emily');
const source=name=>fs.readFileSync(path.join(dir,'song-stage'+name+'.js'),'utf8');
const net=require(path.join(dir,'song-stage-estimator.js'));
const plan=require(path.join(dir,'song-stage-plan.js'));
const key=JSON.stringify(['algo','id',16000,'a'.repeat(64)]);
const playing={key:'id',generation:13,analysisEpoch:2,playing:true,seekRevision:0};
function fixture(){
    const blobs=new Map(),pending=[],writes=[];
    let now=10,workerCount=0,cached=null,workerMs=0,reads=0;
    const context={
        atob,btoa,performance:{now:()=>now},
        Blob:class {constructor(parts){this.source=parts.join('');}},
        URL:{createObjectURL(blob){const name='blob:'+workerCount++;blobs.set(name,blob.source);return name;},
             revokeObjectURL(name){blobs.delete(name);}},
        Worker:class {
            constructor(id){
                const clock={now:()=>{if(++reads===2)now+=workerMs;return now;}};
                this.self={atob,performance:clock,postMessage:data=>this.onmessage({data})};
                this.self.self=this.self;
                vm.runInNewContext(blobs.get(id),this.self);
            }
            postMessage(data){pending.push(()=>this.self.onmessage({data}));}
            terminate(){this.terminated=true;}
        },
        Android:{saveStage:(epoch,token,s)=>writes.push({epoch,token,data:Buffer.from(s,'base64')})},
        fetch:async()=>({ok:!!cached,arrayBuffer:async()=>cached})
    };
    context.window=context;
    vm.createContext(context);
    for(const part of ['-model','-estimator','-plan',''])vm.runInContext(source(part),context);
    const stage=context.SongStage;
    stage.settings({stageMode:'arrange'});
    stage.transport(playing,true);
    return {stage,pending,writes,data:context.SongStageWeights,context,
        setDisk(bytes){cached=bytes;},
        computation(ms){workerMs=ms;},
        advance(){assert.ok(pending.length);reads=0;pending.shift()();},
        workers:()=>workerCount};
}
function pcm(seconds,rate=16000){
    const a=new Float32Array(Math.round(seconds*rate));
    for(let i=0;i<a.length;i++)a[i]=.23*Math.sin(437*i/rate)+.18*Math.sin(3000*i/rate);
    return {numberOfChannels:1,length:a.length,sampleRate:rate,getChannelData:()=>a};
}
function drive(stage,time){
    for(let i=0;i<40;i++)stage.sample(time,1/50,true);
}
test('over 10% still completes the whole song and replays without inference',async()=>{
    const f=fixture(),s=f.stage,d=pcm(37.023),count=Math.ceil(d.length/320);
    assert.equal(await s.restore(key),false);
    s.decoded(d,key,playing.generation,98);
    let blocks=0;
    while(f.pending.length){
        f.computation(2200);
        f.advance();blocks++;
        if(f.pending.length)assert.equal(f.writes.length,0);
    }
    assert.equal(blocks,4);
    const result=s.state();
    assert.equal(result.phase,'ready');
    assert.equal(result.analysis.elapsed,8800);
    assert.equal(result.analysis.ms,8800);
    assert.ok(result.analysis.ratio>.23);
    assert.ok(result.analysis.wallRatio>.23);
    assert.equal(result.analysis.complete,true);
    assert.equal(result.analysis.frames,count);
    assert.equal(f.writes.length,1);
    assert.equal(f.writes[0].data.length,count*8);
    assert.equal(f.writes[0].epoch,'2');
    drive(s,37.01);
    assert.equal(s.controls.source,'song');
    assert.ok(s.controls.amount>.3);
    s.transport({...playing,generation:14},true);
    assert.equal(await s.restore(key),true);
    f.advance();
    assert.equal(s.state().phase,'memory');
    assert.equal(s.state().analysis.ms,0);
    assert.equal(f.writes.length,1);
    const cold=fixture();
    cold.setDisk(f.writes[0].data);
    assert.equal(await cold.stage.restore(key),true);
    cold.advance();
    assert.equal(cold.stage.state().phase,'disk');
    assert.equal(cold.stage.state().analysis.frames,count);
    assert.equal(cold.stage.state().analysis.ms,0);
    assert.equal(cold.writes.length,0);
});
test('title, analysis grant and seek changes prevent stale frame publication',()=>{
    for(const invalidate of [
        (s)=>s.transport({...playing,key:'other'},true),
        (s)=>s.transport({...playing,analysisEpoch:3},true),
        (s)=>s.settings({stageMode:'original'}),
        (s)=>s.suspend(),(s)=>s.clear()
    ]){
        const f=fixture(),s=f.stage;
        s.decoded(pcm(1),key,playing.generation);
        invalidate(s);f.advance();
        assert.equal(f.writes.length,0);
        assert.equal(s.state().bytes,0);
        assert.equal(s.controls.amount,0);
    }
    const f=fixture(),s=f.stage;
    s.decoded(pcm(3),key,playing.generation);
    f.advance();drive(s,.8);
    assert.ok(s.controls.amount>.3);
    s.transport({...playing,seekRevision:1},true);
    assert.equal(s.controls.amount,0);
    assert.equal(s.state().phase,'ready');
    drive(s,2.7);
    assert.ok(s.controls.amount>.3);
    for(let i=0;i<60;i++)s.sample(2.7,.02,false);
    assert.equal(s.controls.amount,0);
    assert.equal(f.workers(),1);
});
test('original and reduced motion never start inference and switching AI modes shares the plan',()=>{
    const f=fixture(),s=f.stage,d=pcm(2);
    s.settings({stageMode:'original'});s.decoded(d,key,13);
    s.settings({stageMode:'arrange',motionEnabled:false});s.decoded(d,key,13);
    assert.equal(f.workers(),0);
    assert.equal(s.settings({stageMode:'parts'}),true);
    assert.equal(s.needsAnalysis(),true);
    s.decoded(d,key,12);
    assert.equal(f.workers(),0);
    s.decoded(d,key,13);f.advance();drive(s,.8);
    assert.equal(s.controls.lift,0);
    assert.equal(s.controls.build,0);
    assert.equal(s.controls.section,'');
    assert.equal(s.settings({stageMode:'arrange'}),false);
    drive(s,.9);
    assert.ok(s.controls.section);
    assert.ok(s.controls.parts>0);
    const beat={time:.9,strength:.8};
    assert.equal(s.settings({stageMode:'sections'}),false);
    drive(s,.9);
    assert.equal(s.controls.parts,0);
    assert.ok(s.controls.section);
    assert.equal(s.camera(beat),beat);
    assert.equal(s.phase(),'ready');
    assert.equal(s.settings({stageMode:'parts'}),false);
    drive(s,.9);
    assert.equal(s.controls.section,'');
    assert.ok(s.controls.parts>0);
    assert.notEqual(s.camera(beat),beat);
    assert.equal(s.settings({stageMode:'original'}),false);
    drive(s,.9);
    assert.equal(s.phase(),'off');
    assert.equal(s.controls.amount,0);
    assert.equal(s.settings({stageMode:'sections'}),false);
    assert.equal(s.phase(),'ready');
    assert.equal(f.workers(),1);
});
test('holding Original affects the picture only, with no extra worker, cache write or clock reset',()=>{
    const f=fixture(),s=f.stage;
    vm.runInContext(fs.readFileSync(path.join(dir,'song-tuning.js'),'utf8'),f.context);
    const demo=f.context.SongTuning;
    s.decoded(pcm(8),key,playing.generation);
    f.advance();
    drive(s,.8);
    assert.ok(s.controls.parts>0);
    demo.show('original',0);demo.frame(5000);
    drive(s,1.1);
    assert.equal(s.phase(),'ready');
    assert.equal(s.controls.parts,0);
    assert.equal(s.controls.amount,0);
    assert.equal(s.needsAnalysis(),false);
    demo.clear();drive(s,1.5);
    assert.ok(s.controls.parts>0);
    assert.equal(f.workers(),1);
    assert.equal(f.writes.length,1);
});
test('overlap uses the audible printed trace even after the title changes',()=>{
    const f=fixture(),s=f.stage;
    const frames=Buffer.alloc(8*120);
    for(let i=0;i<120;i++){
        frames[i*8+(i<60?0:3)]=214;frames[i*8+6]=214;frames[i*8+7]=255;
    }
    const cut={id:5,first:1000,ms:1500,data:frames.toString('base64')};
    s.transport({...playing,stageMix:cut},true);
    drive(s,154.3);
    assert.equal(s.controls.source,'mix');
    assert.ok(s.controls.drum>.8&&s.controls.voice<.1);
    const before=s.controls.amount;
    s.transport({...playing,key:'next',generation:15,stageMix:{id:5,ms:1540}},true);
    s.sample(.04,.02,true);
    assert.ok(s.controls.amount>=before-.01);
    s.transport({...playing,key:'next',generation:15,stageMix:{id:5,ms:3000}},true);
    drive(s,8.1);
    assert.ok(s.controls.voice>.8&&s.controls.drum<.1);
    s.transport({...playing,stageMix:{id:6,ms:2000}},true);
    drive(s,.8);
    assert.equal(s.controls.amount,0);
    assert.equal(f.workers(),0);
});
test('silence, a sustained bass and isolated hats do not cause camera impulses',()=>{
    for(const lane of [-1,1,5]){
        const bytes=new Uint8Array(8*800);
        if(lane>=0)for(let i=0;i<800;i++){
            bytes[i*8+lane]=205;bytes[i*8+6]=206;bytes[i*8+7]=251;
            if(lane===5 && i%10===0)bytes[i*8]=205;
        }
        const p=plan(bytes);
        assert.ok(p.hit.every(x=>x===0));
        assert.ok(p.build.every(x=>x===0));
        assert.ok(p.voice.every(x=>x===0));
        if(lane===1)assert.ok(p.bass[200]>.9);
        if(lane===5)assert.ok(p.air[200]>.1);
    }
    assert.throws(()=>plan(new Uint8Array(13)));
});
test('silence has a zero curve including the last partial frame',()=>{
    const fn=net(fixture().data),zero=new Float32Array(32020);
    const raw=fn(zero,zero,16000,0,0,101);
    assert.equal(raw.length,808);
    assert.ok(raw.every(x=>x===0));
});

test('a measured section change builds into its drum, while a vocal rise cannot schedule an impact',()=>{
    function rise(kit){
        const bytes=new Uint8Array(900*8);
        for(let i=0;i<900;i++){
            const j=i*8,late=i>=403;
            bytes[j+2]=late?198:174;
            bytes[j+3]=late?209:0;
            bytes[j+6]=late?221:174;
            bytes[j+7]=255;
            if(kit&&late)bytes[j]=bytes[j+4]=(i-403)%21<3?218:184;
        }
        return plan(bytes);
    }
    const a=rise(true),v=rise(false);
    assert.ok(a.build[402]>.35);
    assert.equal(a.build[403],0);
    assert.ok(a.lift[403]>.35);
    assert.ok(a.kick[403]>.8);
    assert.ok(v.voice[480]>.8);
    assert.ok(v.build.every(x=>x===0));
    assert.ok(v.hit.every(x=>x===0));
});
test('SIMD kernel and portable network keep identical positions and sub-dB agreement at fractional rates',()=>{
    const w=fixture().data,fast=net(w),plain=net({...w,simd:''});
    assert.equal(plain.kernel,'js');
    assert.equal(fast.kernel,'simd');
    for(const rate of [16000,44100,48000,96000]){
        const a=pcm(1.2,rate).getChannelData();
        const b=a.map((x,i)=>x*.27+.25*Math.sin(i*2540/rate));
        const q=fast(a,b,rate,0,0,60),p=plain(a,b,rate,0,0,60);
        assert.equal(q.length,p.length);
        assert.ok(q.every((v,i)=>Math.abs(v-p[i])<=1));
    }
});

test('a song longer than the single curve cache limit still renders its last frame', {timeout:60000},()=>{
    const f=fixture(),s=f.stage;
    const n=45003;
    const audio=new Float32Array(n*320);
    const tone=pcm(.10).getChannelData();
    for(let at=audio.length-tone.length;at>audio.length-64000;at-=tone.length)audio.set(tone,at);
    s.decoded({length:audio.length,numberOfChannels:1,sampleRate:16000,getChannelData:()=>audio},key,13);
    while(f.pending.length)f.advance();
    const result=s.state();
    assert.equal(result.phase,'ready');
    assert.equal(result.analysis.frames,n);
    assert.equal(result.analysis.complete,true);
    drive(s,n/50-.02);
    assert.equal(s.controls.source,'song');
    assert.ok(s.controls.level>.5);
    assert.equal(f.writes.length,0);
    assert.equal(s.state().bytes,0);
});
