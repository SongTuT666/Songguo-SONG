'use strict';
const assert = require('node:assert/strict');
const test = require('node:test');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const dir = path.join(__dirname, '../../main/assets/emily');
function load(context, name) {
    vm.runInContext(fs.readFileSync(path.join(dir, name + '.js'), 'utf8'), context, {filename:name});
}
function fixture() {
    const ctx = vm.createContext({fx:{stageJumpStrength:2}, performance:{now:()=>100}});
    ctx.window = ctx;
    load(ctx, 'song-tuning');
    return ctx;
}
function close(a,b,tolerance=1e-6) {
    assert.ok(Math.abs(a-b)<tolerance, a+' should be close to '+b);
}

test('auditions have disjoint controls, no player dependency and expire on their own',()=>{
    const { SongTuning:s }=fixture();
    const p=s.preview;
    for (const kind of ['wave','speed','jump','sway']) {
        s.show(kind,100);
        s.frame(300);
        assert.equal(p.kind,kind);
        assert.equal(p.wave>0,kind==='wave'||kind==='speed');
        assert.equal(p.zoom>0,kind==='jump');
        assert.equal(p.sway>0,kind==='sway');
        const first={...p};
        s.show(kind,300);
        s.frame(300);
        assert.deepEqual({...p},first);
        s.frame(2500);
        assert.deepEqual({...p},{kind:'',wave:0,zoom:0,sway:0,nod:0});
    }
    s.show('speed',2800);s.frame(3200);s.show('close',3200);
    assert.equal(p.kind,'');
    assert.equal(p.wave,0);
});

test('a preset demonstrates the combined effect, and speed has a steady pulse-free reference',()=>{
    const {SongTuning:s}=fixture();
    s.show('speed',0);s.frame(240);
    const a=s.preview.wave;
    s.frame(720);close(s.preview.wave,a);
    s.show('wave',0);s.frame(240);
    const b=s.preview.wave;
    s.frame(720);assert.notEqual(s.preview.wave,b);
    s.show('look',0);s.frame(200);
    assert.ok(s.preview.zoom>0 && s.preview.sway>0 && s.preview.wave>0);
    s.show('lyric',0);s.frame(420);
    close(s.lyricTime,.42);assert.equal(s.preview.wave+s.preview.zoom+s.preview.sway,0);
    s.clear();assert.equal(s.lyricTime,-1);
});

test('a paused lyric audition starts only once the cue has finished preparing',()=>{
    const {SongTuning:s}=fixture();
    s.show('lyric',100);
    s.frame(320,false);s.frame(3800,false);
    close(s.lyricTime,0);
    s.frame(4020,true);close(s.lyricTime,.22);
    s.frame(6300,true);close(s.lyricTime,-1);
    s.show('wave',7010);s.frame(7480,false);assert.ok(s.preview.wave>0);
    s.show('lyric',8100);s.reset();s.frame(8600,true);close(s.lyricTime,-1);
});

test('a paused jump pivots around the offset cover, restores projection and never fabricates beats',()=>{
    const ctx=fixture();
    const original=[2,0,0,0,0,2,0,0,0,-.45,-1,-1,0,0,-.2,0];
    const elements=original.slice();
    ctx.camera={projectionMatrix:{elements}};
    ctx.audio=Object.freeze({paused:true,currentTime:26,ended:false});
    load(ctx,'stage-motion');
    const {SongTuning:s,EmilyStageMotion:m}=ctx;
    s.show('jump',0);s.frame(200);m.step(.02);
    close(m.state().scale,1.10);
    close(elements[9]/elements[11],.45+.022);
    assert.equal(m.state().hits,0);
    m.restore();assert.deepEqual(elements,original);
    m.setStrength(0);m.step(.02);
    assert.deepEqual(elements,original);
    s.clear();m.setStrength(2);m.step(.02);
    assert.equal(m.state().hits,0);
    assert.equal(ctx.audio.currentTime,26);
});

test('camera sway cannot add a forward punch and jump cannot add a tilt',()=>{
    const ctx=fixture();
    ctx.orbit={focus:{active:false},rotating:false};
    ctx.fx.cinema=true;
    ctx.cinemaT=0;
    ctx.beatCam={radiusKick:.13,punch:.32};
    ctx.camPunch=.15;ctx.BASE_FOV=45;
    ctx.camera={fov:45,position:{set(){},toArray(){return []}},lookAt(){},rotation:{z:0},
        quaternion:{toArray(){return []}}, updateMatrixWorld(){},updateProjectionMatrix(){}};
    ctx.emilyFrameBlend=e=>e;
    ctx.updateCinema=()=>{ctx.orbit.cineTheta=.1*ctx.fx.cinemaShake;
        ctx.orbit.cinePhi=Math.sin(1)*.01*ctx.fx.cinemaShake;};
    ctx.updateCamera=()=>{ctx.camera.fov=40;};
    load(ctx,'song-pose');
    ctx.EmilySongPose.init();
    function read(jump,sway){
        ctx.fx.songStageJumpStrength=jump;ctx.fx.cinemaShake=sway;
        ctx.camera.fov=45;
        ctx.updateCinema(.016);ctx.updateCamera(.016);
        return [ctx.orbit.cineTheta,ctx.orbit.cineRadius,ctx.camera.fov];
    }
    const a=read(0,1.8),b=read(2,0),c=read(2,1.8);
    close(a[2],45);close(a[1],0);close(a[0],c[0]);
    close(b[0],0);close(b[1],c[1]);close(b[2],c[2]);
    assert.ok(c[1]<0 && c[2]<45 && c[0]>0);
    close(ctx.SongTuning.lensGain(.2),.1);
});

test('real sway follows isolated body hits, alternates direction and settles at rest',()=>{
    const s=fixture().SongTuning;
    const hit={hit:3,amp:.67,body:.4,low:.38,snap:.22};
    for (const ev of [{...hit,dj:true},{...hit,amp:.16},{...hit,low:.08,snap:.8},{...hit,hit:3.4}]) {
        s.acceptBeat(ev,3.02);
        close(s.swayAt(3.15),0);
    }
    s.acceptBeat(hit,3.02);
    close(s.swayAt(3),0);
    close(s.swayAt(3.15),.136);
    s.acceptBeat(hit,3.03);
    s.acceptBeat({...hit,hit:3.12},3.12);
    close(s.swayAt(3.15),.136);
    const mid=s.swayAt(3.38);
    s.acceptBeat({...hit,hit:3.38},3.39);
    close(s.swayAt(3.38),mid);
    assert.ok(s.swayAt(3.53)<-.13);
    for(let i=0;i<1000;i++)assert.ok(Math.abs(s.swayAt(3+i/1000))<=.136);
    close(s.swayAt(4),0);
    s.reset();
    s.acceptBeat({...hit,hit:1},1.02);
    close(s.swayAt(1.15),.136);
    s.clear();close(s.swayAt(1.15),.136);
    s.resetSway();close(s.swayAt(1.15),0);
});

test('normal playback uses the same lateral orbit curve once and respects touch priority',()=>{
    const ctx=fixture();
    ctx.orbit={focus:{active:false},rotating:false,recentering:false};
    ctx.fx.cinema=true;
    ctx.cinemaT=0;
    ctx.audio={paused:false,currentTime:2.15};
    ctx.beatCam={radiusKick:0};
    ctx.updateCinema=()=>{ctx.orbit.cineTheta=0;ctx.orbit.cinePhi=0;};
    load(ctx,'song-pose');
    ctx.EmilySongPose.init();
    const s=ctx.SongTuning;
    s.acceptBeat({hit:2,amp:.67,low:.4,body:.45,snap:.15},2.01);
    function turn(level){
        ctx.fx.cinemaShake=level;ctx.updateCinema(.016);
        close(ctx.orbit.cineRadius,0);return ctx.orbit.cineTheta;
    }
    close(turn(0),0);
    close(turn(.2),.136*.2);
    close(turn(1.8),.136*1.8);
    ctx.orbit.rotating=true;close(turn(1),0);
    ctx.orbit.rotating=false;ctx.orbit.focus.active=true;close(turn(1),0);
    ctx.orbit.focus.active=false;ctx.audio.paused=true;close(turn(1),0);
    s.show('sway',0);s.frame(310);close(turn(1),.136);
    ctx.orbit.recentering=true;close(turn(1),0);
});

test('changing surface speed does not rewind the texture or change the beat clock',()=>{
    const ctx=fixture();
    load(ctx,'render');
    const uniforms={};
    for (const k of ['uTime','uSurfaceTime','uSpeed','uBass','uMid','uTreble','uBeat','uEnergy','uLoading','uBurstAmt','uIntensity']) {
        uniforms[k]={value:0};
    }
    const surface=uniforms.uSongSurface={value:{set(...v){this.lanes=v;}}};
    Object.assign(ctx,{emilyInitialized:true,emilyUniformsDirty:false,uniforms,
        emilyMusicRipplesEnabled:false, updateRipples(){},updateBackgroundStarRiverState(){},
        bass:.26,mid:.18,treble:.08,beatPulse:.6,audioEnergy:.35});
    uniforms.uTime.value=uniforms.uSurfaceTime.value=194;
    uniforms.uSpeed.value=.3;
    ctx.EmilyScene.step(.04);
    close(uniforms.uSurfaceTime.value,194.012);
    uniforms.uSpeed.value=2;
    ctx.EmilyScene.step(.04);
    close(uniforms.uSurfaceTime.value,194.092);
    close(uniforms.uTime.value,194.08);close(uniforms.uBeat.value,.6);
    ctx.SongStage={controls:{amount:1,parts:0,age:.3,bass:.8,hit:.7,bed:.6,voice:.2,air:.3,drum:.4,lift:.9,build:0}};
    uniforms.uIntensity.value=1;
    ctx.EmilyScene.step(.02);
    assert.deepEqual(surface.value.lanes,[.3,0,0,.9]);
    close(uniforms.uBass.value,.26);close(uniforms.uBeat.value,.6);
    ctx.SongStage.controls.parts=1;ctx.SongStage.controls.lift=0;
    ctx.EmilyScene.step(.02);
    assert.deepEqual(surface.value.lanes,[.3,.7,.3,0]);
    close(ctx.bass,.26);
    uniforms.uIntensity.value=0;
    ctx.EmilyScene.step(.02);
    assert.deepEqual(surface.value.lanes,[.3,0,0,0]);
    ctx.EmilyScene.setMotionEnabled(false);
    const t=uniforms.uSurfaceTime.value;
    ctx.EmilyScene.step(.04);
    close(uniforms.uSurfaceTime.value,t);
});

test('large type fits the widest visible line without shrinking the original layout',()=>{
    const {lyricLimit}=fixture().SongTuning;
    const row={primaryVisualLines:[{widthPx:480},{widthPx:205}],translationVisualLines:[{widthPx:580}]};
    close(lyricLimit(row,824),1.4);
    row.translationVisible=true;
    const both=lyricLimit(row,824);
    assert.ok(both>1 && both<1.1);
    row.primaryVisualLines[1].widthPx=670;
    assert.ok(lyricLimit(row,824)<both);
    assert.equal(lyricLimit(row,500),1);
    assert.equal(lyricLimit({},824),1.4);
});

function lyricStage(){
    const ctx=fixture();
    Object.assign(ctx,{requestAnimationFrame(){},cancelAnimationFrame(){},setTimeout,clearTimeout,
        clampRange:(x,lo,hi)=>Math.min(hi,Math.max(lo,x)),
        uniforms:{uTime:{value:0}}});
    Object.assign(ctx.fx,{particleLyrics:true,lyricMotionStyle:'float',lyricMotionSoftness:1,lyricDisplayMode:'cinema',
        lyricGlitchIntensity:1,lyricGlitchSlice:.7,lyricGlitchChroma:.6,lyricGlitchRate:1,lyricGlitchJitter:.5});
    load(ctx,'vendor/three.r128.min');
    load(ctx,'lyrics');
    return ctx;
}

test('native glyph calibration survives a drag and invalidates on changed rows and reset',()=>{
    const ctx=lyricStage();
    let restores=0;
    ctx.EmilyStageMotion={restore(){restores++}};
    ctx.renderer={domElement:{style:{}},setSize(){}};
    ctx.camera=new ctx.THREE.PerspectiveCamera(45,1,.1,100);
    ctx.innerWidth=412;ctx.innerHeight=900;
    load(ctx,'song-layout');
    const api=ctx.EmilySongLayout;
    const layout={viewportWidth:824,viewportHeight:1800,coverSide:776,coverCenterY:508,
        rows:[{lineIndex:0,translationVisible:true,primaryVisualLines:[{widthPx:600}]}]};
    api.configure(layout);
    for(let i=0;i<30;i++)api.configure(JSON.parse(JSON.stringify(layout)));
    assert.equal(restores,1);
    layout.rows[0].primaryVisualLines[0].widthPx=589;
    api.configure(layout);assert.equal(restores,2);
    layout.rows[0].translationVisible=false;
    api.configure(layout);assert.equal(restores,3);
    api.reset();api.configure(layout);assert.equal(restores,5);
});

test('six lyric motions update existing and incoming rows without changing cue or glyphs',()=>{
    const ctx=lyricStage();
    const line=()=>ctx.makeLyricShaderMaterial({texture:null,textMin:0,textMax:1},
        {primary:'#c6ddff',highlight:'#ffc58f'});
    const material=line(),u=material.uniforms;
    u.uProgress.value=.45;
    const cue=ctx.stageLyrics.current={userData:{lyric:{textMat:material}}};
    ctx.stageLyrics.currentIdx=3;
    const guard=ctx.stageLyricPrewarmBuildGuardKey();
    const sweeps=new Set();
    let builds=0;ctx.refreshCurrentLyricStyle=()=>{builds++};
    for(const style of ['glass','shine','quick','glitch','smooth','float']){
        const state=ctx.EmilyLyrics.setOptions({particleLyrics:true,lyricMotionStyle:style,lyricDisplayMode:'cinema'});
        assert.equal(ctx.stageLyricPrewarmBuildGuardKey(),guard);
        assert.equal(ctx.stageLyrics.current,cue);
        assert.equal(state.motionStyle,style);
        assert.equal(state.index,3);
        close(state.progress,.45);
        const next=line(),p=ctx.lyricMotionProfile();
        for(const [key,value] of Object.entries({uSweep:p.sweep,uShimmer:p.shimmer,uGlitch:p.glitch,
            uGlitchSlice:p.glitchSlice,uGlitchRate:p.glitchRate,uGlitchChroma:p.glitchChroma,uEdgeBoost:p.edgeBoost})){
            close(u[key].value,value);close(next.uniforms[key].value,value);
        }
        close(next.uniforms.uProgress.value,0);
        sweeps.add(u.uSweep.value);
        next.dispose();
    }
    assert.equal(sweeps.size,6);
    assert.equal(builds,0);
    ctx.EmilyLyrics.setOptions({lyricDisplayMode:'dual'});
    assert.equal(builds,1);
    material.dispose();
});
