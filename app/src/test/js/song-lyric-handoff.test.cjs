'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
function load(ctx, name) {
    const file = path.join(__dirname, '../../main/assets/emily', name + '.js');
    vm.runInContext(fs.readFileSync(file, 'utf8'), ctx, {filename: name});
}
function fixture() {
    const events = [];
    const ctx = vm.createContext({
        EmilyLyrics: {
            setLyrics(doc) { events.push(doc.lines[0].text); },
            clear() { events.push('clear'); },
        },
    });
    ctx.window = ctx;
    load(ctx, 'song-lyric-handoff');
    const h = ctx.SongLyricHandoff;
    const send = (key, ms, options) => h.transport({
        key, playing: true, generation: 1, seekRevision: 0,
        visualMix: ms == null ? null : { from: 'A', to: 'B', splitMs: 8000, lengthMs: 20000, progress: ms/20000 },
        ...options,
    });
    const doc = key => h.lyrics({key, document: {title: 'same', lines: [{text: key}]}});
    const settle = () => { for (let i=0;i<30;i++) h.opacity(.016); return h.opacity(.016); };
    return {ctx, events, h, send, doc, settle};
}

test('boot and early B document wait for their own clock without clearing A', () => {
    const {events, h, send, doc} = fixture();
    doc('A');
    assert.deepEqual(events, []);
    send('A');
    doc('B');
    send('A', 7300);
    assert.equal(h.matches('A'), true);
    assert.deepEqual(events, ['A']);
    send('B', 8000, {generation: 2, seekRevision: 1, positionMs: 22300});
    send('B', 8080, {generation: 2, seekRevision: 1});
    assert.equal(h.matches('B'), true);
    assert.deepEqual(events, ['A','B']);
});

test('early clock, stale packet, no lyrics and an interrupted transition cannot pair A with B or C', () => {
    const {events, h, send, doc} = fixture();
    send('A'); doc('A');
    send('B', 8050);
    doc('A');
    h.lyrics({key: 'B', document: null});
    assert.equal(h.opacity(.016), 0);
    assert.equal(h.matches('B'), false);
    send('C'); doc('C');
    doc('B'); send('C');
    assert.equal(h.matches('C'), true);
    assert.equal(h.opacity(.016), 1);
    assert.deepEqual(events, ['A','clear','C']);
});

test('lyric fade follows the actual asymmetric split and eases in even when B arrives late', () => {
    const {h, send, doc, settle} = fixture();
    send('A'); doc('A');
    send('A', 3000); assert.equal(settle(), 1);
    send('A', 7530); assert.ok(Math.abs(settle()-.5)<.01);
    send('A', 7970); assert.equal(settle(), 0);
    send('B', 8010);
    send('B', 9400); assert.equal(settle(), 0);
    doc('B');
    let alpha = h.opacity(.016);
    assert.ok(alpha >= 0 && alpha < .05);
    for (let i=0;i<25;i++) {
        const next = h.opacity(.016);
        assert.ok(next >= alpha && next <= 1);
        alpha = next;
    }
    assert.equal(alpha, 1);
});

test('small rate corrections hold the cue only while mixing and never override pause or a seek', () => {
    const {h, send, doc, settle} = fixture();
    send('A'); doc('A');
    send('A', 7700);
    assert.equal(h.seconds(147.51), 147.51);
    assert.equal(h.seconds(147.481), 147.51);
    send('A', 7700, {playing: false});
    assert.equal(h.seconds(147.47), 147.47);
    send('A', 7700); h.seconds(147.51);
    send('A', 7700, {seekRevision: 1});
    assert.equal(h.seconds(147.444), 147.444);
    send('A'); assert.equal(settle(), 1);
    assert.equal(h.seconds(147.42), 147.42);
});

test('arming cannot alter A and a two-deck fade starts at the B clock change', () => {
    const {events, h, send, doc, settle} = fixture();
    send('A', 0); doc('A');
    assert.equal(h.opacity(.016), 1);
    h.seconds(61.54);
    assert.equal(h.seconds(61.52), 61.52);
    const visualMix = {from:'A', to:'B', splitMs:0, lengthMs:3500, progress:0};
    doc('B'); send('B', 0, {visualMix});
    assert.equal(settle(), 0);
    send('B', 0, {visualMix:{...visualMix,progress:.1}});
    assert.ok(Math.abs(settle()-.5)<.01);
    send('B', 0, {visualMix:{...visualMix,progress:.9}});
    assert.equal(settle(), 1);
    assert.deepEqual(events, ['A','B']);
});

function stage() {
    const {ctx} = fixture();
    Object.assign(ctx, {
        requestAnimationFrame(){}, cancelAnimationFrame(){}, setTimeout, clearTimeout,
        clampRange:(x,lo,hi)=>Math.min(hi,Math.max(lo,x)),
        fx:{particleLyrics:true, lyricMotionStyle:'float', lyricDisplayMode:'cinema'},
        performance:{now:()=>100},
        uniforms:{uTime:{value:0}},
    });
    load(ctx,'vendor/three.r128.min');
    load(ctx,'lyrics');
    return ctx;
}

test('actual karaoke and glow materials share only the final fade and preserve word progress', () => {
    const ctx = stage();
    const line = ctx.makeLyricShaderMaterial({texture:null,textMin:0,textMax:1}, {primary:'#c6ddff',highlight:'#ffc58f'});
    const glow = ctx.makeLyricBackfaceReadableMaterial({opacity:.22});
    line.uniforms.uProgress.value = .47;
    line.uniforms.uLyricFade.value = .35;
    assert.equal(glow.uniforms.uLyricFade.value, .35);
    assert.equal(glow.uniforms.uOpacity.value, .22);
    assert.equal(line.uniforms.uProgress.value, .47);
    assert.ok(glow.fragmentShader.includes('gl_FragColor = vec4(uColor, tex.a * uOpacity);'));
});

test('texture prewarm cannot reveal an old credit with residual opacity', () => {
    const ctx = stage();
    const texture = new ctx.THREE.Texture();
    const material = ctx.makeLyricBackfaceReadableMaterial({map:texture, opacity:.83});
    const mesh = new ctx.THREE.Mesh(new ctx.THREE.PlaneGeometry(), material);
    const row = {mesh, renderWindowActive:false};
    const uploads = [];
    ctx.renderer = {initTexture(tex){ uploads.push(tex); }};
    ctx.uploadLyricLayer({row, mesh, flag:'renderLineUploaded', transparentPrewarm:true});
    assert.deepEqual(uploads, [texture]);
    assert.equal(row.renderLineUploaded, true);
    assert.equal(mesh.visible, false);
    assert.equal(material.uniforms.uOpacity.value, .83);
    row.renderWindowActive = true;
    ctx.uploadLyricLayer({row, mesh, flag:'renderLineUploaded'});
    assert.equal(mesh.visible, true);
    assert.equal(uploads.length, 1);
});

test('an off-window row cannot leak its raw plane next to the two measured lines', () => {
    const ctx = stage(), T = ctx.THREE;
    ctx.scene = new T.Scene();
    ctx.camera = new T.PerspectiveCamera(45,1,.1,100);
    ctx.renderer = {domElement:{style:{}},setSize(){}};
    ctx.innerWidth = 412; ctx.innerHeight = 900;
    ctx.document = {createElement(){ return {getContext(){return {measureText(s){return {width:s.length*32};}};}}; }};
    ctx.lyricPrimaryVirtualIndex = n=>n;
    load(ctx, 'song-layout');
    const group = ctx.stageLyrics.group = new T.Group();
    const branch = ctx.stageLyrics.current = new T.Group();
    group.add(branch); ctx.scene.add(group);
    function row(i) {
        const text = 'Long credit line with more names';
        const plane = () => new T.Mesh(new T.PlaneGeometry(3,.6), ctx.makeLyricBackfaceReadableMaterial({opacity:.9}));
        const mesh = plane(), readability = plane(), glow = plane();
        branch.add(mesh, readability, glow);
        return {lineIndex:i, virtualIndex:i, text, isPrimary:true, mesh, readability, glow,
            renderWindowActive:true, lineMask:{width:1024,height:256,fontSize:64}};
    }
    const old = row(0), visible = row(1);
    branch.userData.lyric = {usesTrack:true, displayMode:'cinema', trackPresentationLineIndex:2,
        trackTargetLineIndex:2, rowLayers:[old, visible]};
    const layout = ctx.EmilySongLayout;
    layout.configure({viewportWidth:824,viewportHeight:1800,coverSide:776,coverCenterY:508,activeIndex:2,
        rows:[{lineIndex:1,primaryFontPx:54,primaryCenterX:412,primaryCenterY:400,
            primaryVisualLines:[{start:0,end:12,centerYOffsetPx:-35},{start:12,end:26,centerYOffsetPx:35}]}]});
    for (let i=0;i<10;i++) {
        layout.restore();
        old.renderWindowActive = i%2 === 0;
        layout.apply();
        assert.equal(old.mesh.visible || old.readability.visible || old.glow.visible, false);
        assert.equal(visible.mesh.visible, false);
        assert.equal(layout.state().visualWrap.planes, 6);
        const shown = [];
        ctx.scene.traverseVisible(m=>{ if(m.isMesh) shown.push(m); });
        assert.equal(shown.length, 6);
        assert.ok(shown.every(m=>m.name==='SONG source-UV visual line'));
    }
    layout.restore();
    assert.equal(visible.mesh.visible, true);
});
