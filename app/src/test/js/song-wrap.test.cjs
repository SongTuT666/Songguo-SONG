'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const assets = path.resolve(__dirname, '../../main/assets/emily');
const THREE = require(path.join(assets, 'vendor/three.r128.min.js'));

// Use the shipped Three meshes, shader uniforms, builder and frame loop. Only
// DOM canvas rasterisation and GPU upload are replaced by deterministic stubs.
function fixture() {
  let clock = 0;
  const noop = () => {};
  function canvas() {
    const context = new Proxy({
      measureText: s => ({ width: s.length * 60 }),
      getImageData: () => ({data:new Uint8ClampedArray(4)}),
      createLinearGradient: () => ({addColorStop:noop}),
      createRadialGradient: () => ({addColorStop:noop})
    }, { get:(obj,k) => k in obj ? obj[k] : noop });
    return {width:1,height:1,getContext:()=>context};
  }
  const ctx = vm.createContext({
    THREE, particles:null, console, performance: {now:()=>clock}, setTimeout:noop, clearTimeout:noop,
    requestAnimationFrame:noop, cancelAnimationFrame:noop, addEventListener:noop,
    document: {createElement:canvas,hidden:false}, scene:new THREE.Scene(),
    camera:new THREE.PerspectiveCamera(45, .5, .1, 100),
    uniforms:{uTime:{value:1},uPixel:{value:1}}, dotTexture:new THREE.Texture(),
    emilyContainer:{clientWidth:412,clientHeight:900}, renderer:{initTexture:noop,domElement:{style:{}},setSize:noop}, syncSkullParticleColors:noop,
    audio:{currentTime:1,duration:200,paused:false}, beatPulse:0, bass:0, lyricSunEnergy:0,
    beatCam:{thetaKick:0,phiKick:0,rollKick:0,punch:0,radiusKick:0},
  });
  ctx.window=ctx;
  for (const name of ['base','lyrics','song-layout'])
    vm.runInContext(fs.readFileSync(path.join(assets,name+'.js'),'utf8'),ctx,{filename:name+'.js'});
  Object.assign(ctx.fx,require(path.join(assets,'upstream-defaults.json')).snapshot,
    {particleLyrics:true,lyricGlow:true,lyricTranslationMode:'multi',lyricDisplayMode:'cinema'});
  ctx.EmilyLyrics.init();
  return {ctx, frame() {
    clock += 16;
    ctx.EmilySongLayout.restore();
    ctx.updateStageLyrics3D(.016);
    ctx.EmilySongLayout.apply();
  }};
}

// Mimic two StaticLayout lines: UTF-16 offsets belong to the text supplied
// by Android, including every invisible separator between the words.
function measured(a, b, gap, offset) {
  const text = a + gap + b;
  const second = a.length + gap.length;
  return {text, cuts:[
    {start:0, end:second, visibleEnd:a.length, centerYOffsetPx:-offset},
    {start:second, end:text.length, visibleEnd:text.length, centerYOffsetPx:offset},
  ]};
}

function scroll(primaryGap, translationGap, count = 2) {
  const {ctx, frame} = fixture();
  const layout = ctx.EmilySongLayout;
  const lines = [], native = [];
  for (let i = 0; i < 4; i++) {
    const a = measured('Paper satellites ' + i, 'circle a tiny moon', i ? primaryGap : ' ', 36);
    const b = measured('The orbit number ' + i, 'is painted silver', i ? translationGap : ' ', 20);
    for (let n = 2; n < count; n++) {
      const start = a.text.length;
      a.text += '星轨和月亮🎵的倒影';
      a.cuts.push({start, end:a.text.length, visibleEnd:a.text.length, centerYOffsetPx:(2*n-1)*36});
    }
    const text = a.text, t = i * 4;
    lines.push({t, text, translation:b.text, charCount:text.length, duration:4,
      words:[{t,d:4,text,c0:0,c1:text.length}]});
    native.push({
      lineIndex:i, primaryFontPx:60, primaryCenterX:412,
      primaryBlockHeightPx:144, primaryVisualLines:a.cuts,
      translationVisible:true, translationFontPx:32, translationCenterX:412,
      translationBlockHeightPx:80, translationVisualLines:b.cuts,
    });
  }
  ctx.EmilyLyrics.setLyrics(lines,'json');
  function configure(activeIndex) {
    const rows = native.map((row,i) => ({
      ...row, primaryCenterY:508+(i-activeIndex)*270, translationCenterY:628+(i-activeIndex)*270,
    }));
    layout.configure({viewportWidth:824, viewportHeight:1800, coverSide:776,
      coverCenterY:508, lyricCenterY:508, lyricBottom:1580, activeIndex, rows});
  }
  configure(0);
  const mesh = ctx.buildLyricMesh(ctx.buildStageLyricDisplayPayload(0));
  ctx.stageLyrics.group.add(mesh);
  ctx.stageLyrics.current = mesh;
  const data = mesh.userData.lyric;
  const preview = data.rowLayers.find(row=>row.lineIndex===1 && row.isPrimary);
  for (let index = 0; index <= 1; index++) {
    configure(index);
    ctx.stageLyrics.currentIdx = index;
    assert.equal(ctx.setLyricTrackTarget(mesh,ctx.buildStageLyricDisplayPayload(index)),true);
    const cue = ctx.lyricsLines[index];
    for (let f = 0; f < 36; f++) {
      const progress = ctx.getLyricLineProgress(cue,null,cue.t + f / 10);
      ctx.updateLyricMeshProgress(mesh,progress,{nativeKaraoke:true});
      frame();
      for (const row of data.rowLayers) {
        // No partial uploads may expose a single wide source plane, even
        // during the preview -> current transition.
        const role = row.isTranslation ? 'translation' : 'primary';
        for (const plane of [row.mesh,row.readability,row.glow]) {
          assert.equal(plane.visible,false,`unwrapped ${role} ${row.lineIndex} at cue ${index}, frame ${f}`);
        }
      }
      if (f < 30) continue;
      const diagnostics = layout.state();
      assert.equal(diagnostics.rows.length, data.rowLayers.length);
      for (const row of diagnostics.rows) {
        assert.equal(row.targetFontPx, row.translation ? 16 : 30);
      }
      const visible = [];
      ctx.scene.traverseVisible(o=>{ if (o.name==='SONG source-UV visual line') visible.push(o); });
      for (const row of data.rowLayers) {
        for (const plane of [row.mesh,row.readability,row.glow]) {
          const ink = plane.material.uniforms.uOpacity;
          assert.equal(visible.filter(part=>part.material.uniforms.uOpacity===ink).length,row.isTranslation ? 2 : count);
        }
      }
      const active = data.rowLayers.find(row=>row.lineIndex===index && row.isPrimary);
      if (index===1) assert.equal(active,preview);
      const uniform = active.mat.uniforms.uProgress;
      assert.equal(visible.filter(part=>part.material.uniforms.uProgress===uniform).length,count);
      assert.equal(uniform.value,progress);
      assert.ok(active.glowMat.uniforms.uOpacity.value>0);
      assert.equal(diagnostics.visualWrap.failures,0);
    }
  }
}

test('normal two-line previews keep their glow and word fronts through a scroll',()=>scroll(' ',' '));
test('repeated spaces in a primary cue never expose the long unsplit source',()=>scroll('   ',' '));
test('mixed separators in a translation never expose the long unsplit source',()=>scroll(' ',' \t\u00a0 '));

test('intro keeps the first cue ready, without inventing a title while playing or paused', () => {
  const {ctx} = fixture();
  const title = 'An extremely long title (album version, with guests)';
  const text = 'The actual first line';
  ctx.audio.src = 'test';
  ctx.playing = true;
  ctx.EmilyLyrics.setLyrics({title,lines:[{t:8,text},{t:11,text:'Next line'}]},'json');
  const payload = ctx.buildStageLyricPlaybackPayload(0);
  const ready = ctx.buildLyricMesh(payload);
  ctx.stageLyricPrewarm.mesh = ready;
  ctx.stageLyricPrewarm.key = ctx.stageLyricPreparedKey(payload);
  for (const paused of [false, true, false]) {
    ctx.audio.paused = paused;
    ctx.playing = !paused;
    ctx.EmilyLyrics.previewSeek(1,false);
    for (let f=0;f<12;f++) ctx.EmilyLyrics.step(.016);
    assert.equal(ctx.EmilyLyrics.state().visible,false);
    assert.equal(ctx.stageLyricPrewarm.mesh, ready);
    assert.equal(ctx.stageLyricProgressSeekVisualReady(1),true);
  }
  ctx.audio.currentTime=8.1;
  ctx.EmilyLyrics.step(.016);
  assert.equal(ctx.stageLyrics.current,ready);
  assert.equal(ctx.EmilyLyrics.state().text,text);
  ctx.audio.currentTime=1;
  ctx.audio.paused=true;
  ctx.playing=false;
  ctx.EmilyLyrics.previewSeek(1,false);
  ctx.EmilyLyrics.step(.016);
  assert.equal(ctx.EmilyLyrics.state().visible,false);
  assert.equal(ctx.stageLyrics.outgoing.length,0);
});

test('a real timestamped first cue can contain the title', () => {
  const {ctx} = fixture();
  const title='Lights at dawn';
  ctx.EmilyLyrics.setLyrics({title, lines:[{t:0,text:title}]},'json');
  const payload=ctx.buildStageLyricPlaybackPayload(0);
  ctx.stageLyricPrewarm.mesh = ctx.buildLyricMesh(payload);
  ctx.stageLyricPrewarm.key = ctx.stageLyricPreparedKey(payload);
  ctx.playing=true;
  ctx.EmilyLyrics.step(.016);
  assert.equal(ctx.EmilyLyrics.state().index,0);
  assert.equal(ctx.EmilyLyrics.state().text,title);
});

test('three and four lines retain a shared word front with CJK and supplementary characters',()=>{
  scroll(' ', ' ', 3);
  scroll(' ', ' ', 4);
});
