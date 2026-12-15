'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const source = name=>fs.readFileSync(path.resolve(__dirname, '../../main/assets/emily/'+name+'.js'), 'utf8');

function fixture() {
  const ctx = vm.createContext({fx:{},stageLyrics:{},clampRange:(x,a,b)=>Math.max(a,Math.min(b,x))});
  ctx.window=ctx;
  const lyrics = source('lyrics');
  // Load the production colour functions without the font and WebGL engines.
  vm.runInContext(lyrics.slice(lyrics.indexOf('function rgbToHsl('),lyrics.indexOf('function shouldUseWallpaperLyricCameraLock('))
    +lyrics.slice(lyrics.indexOf('function hexToRgb('),lyrics.indexOf('function wrapLyricText(')),ctx);
  vm.runInContext(source('song-duet-palette'),ctx);
  vm.runInContext(source('song-cover-handoff'),ctx);
  function cover(r,g,b) {
    return {width:1,height:1,reads:0,getContext(){return {getImageData:()=>{
      this.reads++;return {data:[r,g,b,255]};
    }}}};
  }
  const a=cover(240,110,60),b=cover(30,180,235);
  ctx.stageLyrics.coverPalette=ctx.updateLyricPaletteFromCover(a,true);
  ctx.uniforms={uCoverFlow:{},uLoading:{},uColorMixT:{}};
  ctx.EmilyScene={setCover(url,opts){ctx.ready=()=>opts.onPrepared(()=>true,1,b);},
    coverEndpoint:()=>a,restoreEndpoint(){},beginCoverFlow:()=>true,endCoverFlow(){},
    onCoverReady(){ctx.stageLyrics.coverPalette=ctx.updateLyricPaletteFromCover(b,true);}};
  return {ctx,b,h:ctx.SongCoverHandoff,p:ctx.SongDuetPalette};
}
const mix={from:'A',to:'B',url:'preview',progress:.30};

test('duet lines keep independent cover colours, shared styling and stable references across title change',()=>{
  const {ctx,b,h,p}=fixture();
  const original=ctx.stageLyrics.coverPalette;
  h.transport({key:'A',visualMix:mix},false,true);
  ctx.ready();
  const first=p.get('A'),second=p.get('B');
  assert.equal(original,ctx.stageLyrics.coverPalette);
  assert.notEqual(first.primary,second.primary);
  assert.equal(p.get('B'),second);
  assert.equal(b.reads,1);
  h.transport({key:'B',visualMix:{...mix,progress:.55}},true,true);
  assert.equal(p.get('A'),first);
  assert.equal(p.get('B'),second);
  assert.equal(ctx.stageLyrics.coverPalette.primary,second.primary);
  ctx.fx.lyricHighlightMode='custom';ctx.fx.lyricHighlightColor='#20e760';
  assert.notEqual(p.get('B'),second);
  assert.equal(p.get('B').highlight,p.get('A').highlight);
  h.reset();
  assert.equal(p.get('A'),null);
  assert.equal(p.get('B'),null);
});

test('late artwork cannot recolour a different pair and normal B commits reuse the host palette',()=>{
  const {ctx,b,h,p}=fixture();
  h.transport({key:'A',visualMix:mix},false,true);
  h.reset();
  ctx.ready();
  assert.equal(b.reads,0);
  assert.equal(p.get('B'),null);
  h.transport({key:'B',visualMix:{...mix,url:''}},true,true);
  h.commitCurrent('B',()=>{ctx.EmilyScene.onCoverReady();return true;});
  assert.equal(p.get('B').primary,ctx.stageLyrics.coverPalette.primary);
  assert.notEqual(p.get('B').primary,p.get('A').primary);
  assert.equal(b.reads,1);
});
