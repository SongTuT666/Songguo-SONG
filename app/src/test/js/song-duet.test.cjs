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
  for (const name of ['base','lyrics','song-layout','song-duet'])
    vm.runInContext(fs.readFileSync(path.join(assets,name+'.js'),'utf8'),ctx,{filename:name+'.js'});
  Object.assign(ctx.fx,require(path.join(assets,'upstream-defaults.json')).snapshot,
    {particleLyrics:true,lyricGlow:true,lyricTranslationMode:'multi',lyricDisplayMode:'cinema'});
  ctx.EmilyLyrics.init();
  const palettes={a:{primary:'#ff9900',highlight:'#aaf099'},b:{primary:'#9cbbff',highlight:'#ddfbff'}};
  ctx.SongDuetPalette={get:key=>palettes[key]};
  const duet=ctx.SongDuet;
  const frame=(n=1)=>{
    while(n-->0){clock+=16;ctx.EmilySongLayout.restore();duet.step(.016);ctx.EmilyLyrics.step(.016);ctx.EmilySongLayout.apply();}
    const result=[];
    duet.forEachMesh((mesh,layout,lane)=>result.push({mesh,layout,lane}));
    return result;
  };
  return {ctx,duet,frame};
}
function side(t,text,positionMs){
  return {positionMs, layout:{lineIndex:0,primaryFontPx:72}, line:{t,text,translation:'translation',duration:2,
    words:[{t,d:2,text,c0:0,c1:text.length}],charCount:text.length}};
}
function sample(key='a',from=side(160,'first',161000),to=side(12,'second',12500)){
  return {key,playing:false,visualMix:{from:'a',to:'b',duet:{from,to}}};
}

test('both real Emily materials retain their own word clock, translation, bloom and fade across the media split',()=>{
  const {ctx,duet,frame}=fixture();
  const solo=ctx.emilyLyricHandoffOpacity, palette=ctx.stageLyrics.palette;
  duet.transport(sample());
  assert.equal(frame(1).length,0);
  assert.equal(solo.value,1);
  const first=frame(32);
  assert.equal(first.length,2);
  assert.equal(solo.value,0);
  assert.equal(ctx.stageLyrics.palette,palette);
  assert.equal(ctx.emilyLyricHandoffOpacity,solo);
  const materials=first.map(({mesh})=>{
    const [primary,translation]=mesh.userData.lyric.rowLayers;
    assert.ok(primary.songDuet && translation.songDuet && translation.isTranslation);
    assert.equal(primary.lineIndex,translation.parentIndex);
    const fade=primary.mat.uniforms.uLyricFade;
    assert.notEqual(fade,solo);
    assert.equal(fade.value,1);
    for(const row of [primary,translation]){
      for(const layer of [row.mesh,row.glow,row.readability]){
        assert.ok(layer.visible && layer.material.isShaderMaterial);
        assert.equal(layer.material.uniforms.uLyricFade,fade);
        assert.ok(layer.material.uniforms.uOpacity.value>0);
      }
    }
    return primary.mat.uniforms;
  });
  assert.notEqual(materials[0].uLyricFade,materials[1].uLyricFade);
  assert.notEqual(materials[0].uBaseColor.value.getHex(),materials[1].uBaseColor.value.getHex());
  assert.deepEqual(materials.map(m=>m.uProgress.value),[.5,.25]);
  ctx.EmilyLyrics.clear();
  ctx.stageLyrics.group.remove(first[0].mesh);
  duet.transport(sample('b'));
  const next=frame(20);
  for(let i=0;i<2;i++) {
    assert.equal(first[i].mesh,next[i].mesh);
    assert.equal(next[i].mesh.parent,ctx.stageLyrics.group);
  }
  assert.deepEqual(materials.map(m=>m.uProgress.value),[.5,.25]);
});
test('a cue change on one lane keeps the other intact; exit restores solo and disposes all transient meshes',()=>{
  const {ctx,duet,frame}=fixture();
  duet.transport(sample());
  const [a,b]=frame(40);
  duet.transport(sample('b',side(162,'following',162500)));
  const during=frame(8);
  assert.deepEqual(during.map(m=>m.lane),['from','from','to']);
  assert.equal(during[0].mesh,a.mesh);
  assert.equal(during[2].mesh,b.mesh);
  const after=frame(20);
  assert.equal(after.length,2);
  assert.equal(a.mesh.parent,null);
  assert.equal(after[1].mesh,b.mesh);
  duet.transport({key:'b',visualMix:{from:'a',to:'b',duet:null}});
  frame(6);
  assert.ok(duet.opacity()>0 && duet.opacity()<1);
  assert.equal(frame(20).length,0);
  assert.equal(ctx.emilyLyricHandoffOpacity.value,1);
  for(const {mesh} of after) assert.equal(mesh.parent,null);
  duet.transport(sample());
  assert.equal(frame(30).length,2);
  duet.dispose();
  duet.dispose();
  assert.equal(frame().length,0);
});
test('the two clocks observe playback speed and pause; invalid packets never take over',()=>{
  const {duet,frame}=fixture();
  duet.transport({...sample(),key:'different'});
  assert.equal(frame(20).length,0);
  duet.transport({...sample(),playing:true,playbackSpeed:2});
  const first=frame(35);
  const progress=()=>first.map(({mesh})=>mesh.userData.shownLyricProgress);
  assert.deepEqual(progress(),[.75,.5]);
  duet.transport(sample());
  frame(40);
  assert.deepEqual(progress(),[.5,.25]);
});
test('real duet rows use measured primary and translation sizes on their own side of the centre',()=>{
  const {ctx,duet,frame}=fixture();
  const packet=sample();
  const layout=ctx.EmilySongLayout;
  layout.configure({viewportWidth:824,viewportHeight:1800,coverSide:776,coverCenterY:508,lyricCenterY:508,lyricBottom:1380,activeIndex:37,rows:[]});
  const primary={lineIndex:0,primaryFontPx:60,primaryCenterX:412,primaryCenterY:508,primaryBlockHeightPx:144,
    primaryVisualLines:[{start:0,end:2,centerYOffsetPx:-36},{start:2,end:5,centerYOffsetPx:36}],
    translationVisible:true,translationFontPx:32,translationCenterX:412,translationCenterY:628,translationBlockHeightPx:80};
  packet.visualMix.duet.from.layout=primary;
  packet.visualMix.duet.to.layout={...primary,primaryFontPx:65,primaryVisualLines:[],primaryBlockHeightPx:72,translationCenterY:592};
  duet.transport(packet);
  const meshes=frame(44);
  const rows=layout.state().rows;
  assert.deepEqual(Array.from(rows,r=>r.targetFontPx),[30,16,32.5,16]);
  assert.ok(rows[0].targetY<rows[1].targetY && rows[1].targetY<254);
  assert.ok(254<rows[2].targetY && rows[2].targetY<rows[3].targetY);
  assert.equal(layout.state().visualWrap.planes,6);
  assert.equal(layout.state().visualWrap.failures,0);
  const fragments=[];
  ctx.scene.traverseVisible(o=>{if (o.name==='SONG source-UV visual line') fragments.push(o);});
  const fade=meshes[0].mesh.userData.lyric.textMat.uniforms.uLyricFade;
  assert.equal(fragments.length,6);
  assert.ok(fragments.every(m=>m.material.uniforms.uLyricFade===fade));
  duet.dispose();
  frame();
  assert.ok(fragments.every(m=>m.parent===null));
});
