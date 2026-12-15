'use strict';
const assert = require('node:assert/strict');
const test = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

function scene() {
    const clock = {ms: 1000}, nodes = [];
    class AudioContext {
        state = 'running';
        sampleRate = 48000;
        get currentTime() {return clock.ms / 1000;}
        addEventListener() {}
        createAnalyser() {
            return {connect(){}, getByteFrequencyData:b=>b.fill(0), getByteTimeDomainData:b=>b.fill(128)};
        }
        createGain() {return {gain:{}, connect(){}};}
        createBuffer(n,length,sampleRate) {
            return {length, sampleRate, getChannelData:()=>new Float32Array(length), duration:length/sampleRate};
        }
        createBufferSource() {
            const node = {playbackRate:{},connect(){},disconnect(){},stop(){this.stopped=true;},
                start(when,offset){Object.assign(this,{when,offset});}};
            nodes.push(node);
            return node;
        }
        resume() {this.state='running';}
        suspend() {this.state='suspended';}
    }
    const ctx = vm.createContext({Uint8Array,AudioContext,performance:{now:()=>clock.ms},
        document:{addEventListener(){}},fx:{stageJumpStrength:1},THREE:{Vector3:class {}}});
    ctx.window = ctx;
    for (const f of ['song-clock','camera','song-rhythm','audio','stage-motion']) {
        vm.runInContext(fs.readFileSync(path.join(__dirname,'../../main/assets/emily',f+'.js'),'utf8'),ctx,{filename:f});
    }
    ctx.EmilySongClock.resume(()=>clock.ms);
    const a = ctx.EmilyAudio;
    a.bindExternal({mediaKey:'A',positionMs:154000,generation:1,sampledAtMs:clock.ms,playing:true,seekRevision:0});
    const transport = args=>a.updateExternal({sampledAtMs:clock.ms,...args});
    return {a,clock,nodes,ctx,transport};
}
const pair = {from:'A',to:'B',progress:.48,splitMs:5000,lengthMs:10000};
function packet({key='A',generation=1,at=1000,positionUs=-5000000,offset=162000000,leadUs=50000}={}) {
    const pts = offset+positionUs+leadUs;
    return {generation,mediaKey:key,positionUs,outputStreamOffsetUs:offset,positionSampledAtMs:at,
        packets:[{generation,startBytePosition:0,presentationTimeUs:pts,sampleRate:48000,channels:1,
            encoding:'pcm16',bytes:new Uint8Array(1920)}],
        rhythms:[{outputStreamOffsetUs:offset,sampleTimeUs:pts,lowImpact:.8,sourceFrame:900,confidence:.9}]};
}
const close=(x,y)=>assert.ok(Math.abs(x-y)<.00001,x+' vs '+y);

test('prefetch and dual-deck fades retain normal PCM clock correction until a bridge is audible',()=>{
    for (const visualMix of [{...pair,progress:0},{...pair,splitMs:0}]) {
        const {a,clock,transport}=scene();
        transport({positionMs:154000,visualMix});
        clock.ms+=25;
        const stats=a.feedExternalPcm(packet({at:1020,offset:0,positionUs:154017000}));
        close(stats.currentTime,154.022);
        assert.equal(stats.mixMappedBatches,0);
        assert.equal(stats.scheduledFrames,960);
    }
});

test('mixed output and real native hits use sink-relative timing without moving the title clock',()=>{
    const {a,nodes,clock,transport,ctx}=scene();
    transport({positionMs:154000,visualMix:pair});
    clock.ms+=25;
    const stats=a.feedExternalPcm(packet({at:1010}));
    close(stats.currentTime,154.025);
    assert.equal(stats.scheduledFrames,960);
    close(nodes[0].when,1.060);
    close(ctx.EmilyRhythm.sample(154.059).lowImpact,0);
    close(ctx.EmilyRhythm.sample(154.061).lowImpact,.8*Math.exp(-.001/.11));
    clock.ms=1080;
    transport({positionMs:154085,visualMix:pair});
    a.feedExternalPcm(packet({generation:2,at:1080,offset:168000000,positionUs:-10920000}));
    assert.ok(!nodes[0].stopped);
    close(nodes[1].when,1.130);
    close(a.state().currentTime,154.085);
});

test('only the same playing bridge carries scheduled mixed samples across the title boundary',()=>{
    const {a,nodes,clock,transport}=scene();
    transport({positionMs:154000,visualMix:pair});
    a.feedExternalPcm(packet());
    clock.ms=1035;
    transport({positionMs:4210,mediaKey:'B',generation:2,seekRevision:1,visualMix:{...pair,progress:.505}});
    const b=a.feedExternalPcm(packet({key:'B',generation:3,at:1035}));
    assert.ok(!nodes[0].stopped);
    assert.equal(b.mixContinues,1);
    close(b.currentTime,4.21);
    assert.equal(a.feedExternalPcm(packet({key:'A',generation:4})).scheduledFrames,1920);
    transport({mediaKey:'C',generation:3,positionMs:0,seekRevision:2});
    assert.ok(nodes.every(n=>n.stopped));
    assert.equal(a.externalState().activeSources,0);
});

test('smooth energy and a real spring decay over a playing change without replaying old beats',()=>{
    const {a,clock,ctx,transport}=scene();
    const motion=ctx.EmilyStageMotion;
    ctx.smoothBass=.7;ctx.bass=.61;ctx.beatPulse=.7;
    motion.step(.02);
    assert.equal(motion.state().hits,1);
    ctx.scheduledBeatPulse=.8;ctx.scheduledBeatFlag=true;
    transport({positionMs:0,mediaKey:'B',generation:2,seekRevision:1});
    a.feedExternalPcm(packet({key:'B',generation:2,positionUs:0,offset:0,leadUs:80000}));
    assert.equal(ctx.scheduledBeatPulse,0);
    close(ctx.smoothBass,.7);
    motion.step(.02);
    assert.ok(motion.state().envelope>.4);
    // No music from the mock FFT and no packets after changing to C.
    transport({positionMs:0,mediaKey:'C',generation:3,seekRevision:2});
    for(let i=0;i<100;i++){clock.ms+=20;a.step(.02);motion.step(.02);}
    assert.equal(motion.state().hits,1);
    assert.ok(a.state().bass<.001);
    close(motion.state().envelope,0);
});

test('a seek or pause still cuts stale packets and a stale sink timestamp cannot kick the cover',()=>{
    const {a,transport,nodes,ctx}=scene();
    transport({positionMs:154000,visualMix:pair});
    assert.equal(a.feedExternalPcm(packet({at:700})).scheduledFrames,0);
    a.feedExternalPcm(packet());
    transport({playing:false,positionMs:154000,visualMix:pair});
    assert.ok(nodes[0].stopped);
    ctx.bass=.6;
    transport({playing:true,positionMs:11500,seekRevision:1});
    assert.equal(ctx.bass,0);
    assert.equal(a.feedExternalPcm(packet()).seekPcmFence.rejectedBatches,1);
    assert.equal(a.externalState().activeSources,0);
});
