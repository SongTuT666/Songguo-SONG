'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

test('two independent active layouts preserve native wraps, glow, translation and karaoke', () => {
    const ctx = vm.createContext({
        requestAnimationFrame(){}, cancelAnimationFrame(){}, setTimeout, clearTimeout,
        clampRange:(x,lo,hi)=>Math.min(hi, Math.max(lo,x)), performance:{now:()=>100},
        fx:{particleLyrics:true, lyricMotionStyle:'float', lyricDisplayMode:'cinema',
            lyricTranslationScale:.74, lyricTranslationGap:.52},
        emilyContainer:{clientWidth:412,clientHeight:900},
        uniforms:{uTime:{value:0}}, innerWidth:412, innerHeight:900,
        document:{createElement(){return {getContext(){return {measureText(s){return {width:s.length*20};}};}};}},
    });
    ctx.window = ctx;
    for (const file of ['vendor/three.r128.min', 'lyrics', 'song-layout']) {
        vm.runInContext(fs.readFileSync(path.join(__dirname,'../../main/assets/emily',file+'.js'),'utf8'),ctx);
    }
    const T = ctx.THREE, layout = ctx.EmilySongLayout;
    ctx.scene = new T.Scene();
    ctx.camera = new T.PerspectiveCamera(45,1,.1,100);
    ctx.renderer = {domElement:{style:{}}, setSize(){}};
    const group = ctx.stageLyrics.group = new T.Group();
    ctx.scene.add(group);
    const wraps = [{start:0,end:10,centerYOffsetPx:-36},{start:10,end:20,centerYOffsetPx:36}];
    const first = {lineIndex:77,primaryFontPx:60,primaryCenterX:412,primaryCenterY:508,
        primaryBlockHeightPx:144,primaryVisualLines:wraps,translationVisible:true,translationFontPx:32,
        translationCenterX:412,translationCenterY:628,translationBlockHeightPx:80,
        translationVisualLines:wraps.map(w=>({...w,centerYOffsetPx:w.centerYOffsetPx/1.8}))};
    const next = {...first,lineIndex:4,primaryBlockHeightPx:72,primaryVisualLines:[],translationVisible:false};
    layout.configure({viewportWidth:824,viewportHeight:1800,coverSide:776,coverCenterY:508,
        lyricCenterY:508,lyricBottom:1380,activeIndex:37,rows:[]});
    function lane(progress) {
        const branch = new T.Group();
        branch.position.set(0,.20,1.48);
        branch.scale.setScalar(1.015);
        group.add(branch);
        function layer(translation) {
            const plane = material => new T.Mesh(new T.PlaneGeometry(3,.6),material);
            const material = ctx.makeLyricShaderMaterial({texture:null,textMin:.05,textMax:.95},
                {primary:'#c6ddff',highlight:'#ffc58f'});
            material.uniforms.uProgress.value = progress;
            const mesh = plane(material);
            const halo = () => plane(ctx.makeLyricBackfaceReadableMaterial({opacity:.9}));
            const readability = halo(), glow = halo();
            branch.add(mesh, readability, glow);
            return {lineIndex:0,parentIndex:0,virtualIndex:0,text:'abcdefghijklmnopqrst',
                isPrimary:!translation,isTranslation:translation,songDuet:true,mesh,readability,glow,
                renderWindowActive:true,lineMask:{width:1024,height:256,fontSize:64}};
        }
        branch.userData.lyric = {usesTrack:true,displayMode:'cinema',trackPresentationLineIndex:0,
            trackTargetLineIndex:0,rowLayers:[layer(false),layer(true)]};
        return branch;
    }
    const a = lane(.25), b = lane(.8);
    let from = first;
    ctx.SongDuet = {forEachMesh(visit) { visit(a,from,'from'); visit(b,next,'to'); }};
    layout.apply();
    const rows = layout.state().rows;
    assert.equal(rows.length,3);
    assert.equal(rows[0].targetFontPx,30);
    assert.equal(rows[1].targetFontPx,16);
    assert.equal(rows[1].targetY - rows[0].targetY,60);
    assert.ok(rows[1].targetY + 20 < 254 && rows[2].targetY - 18 > 254);
    assert.equal(layout.state().visualWrap.planes,12);
    assert.equal(layout.state().visualWrap.failures,0);
    const fragments = [];
    ctx.scene.traverseVisible(o=>{if (o.name==='SONG source-UV visual line') fragments.push(o);});
    assert.equal(fragments.length,12);
    const live = a.userData.lyric.rowLayers[0].mesh.material.uniforms.uProgress;
    assert.equal(fragments.filter(o=>o.material.uniforms.uProgress===live).length,2);
    assert.equal(b.userData.lyric.rowLayers[0].mesh.material.uniforms.uProgress.value,.8);
    assert.equal(b.userData.lyric.rowLayers[1].mesh.visible,false);
    layout.restore();
    assert.equal(b.userData.lyric.rowLayers[1].mesh.visible,true);
    from = {...next,primaryFontPx:52};
    layout.apply();
    assert.equal(layout.state().rows[0].targetFontPx,26);
    assert.equal(layout.state().rows[1].targetY,rows[2].targetY);
    assert.ok(fragments.every(mesh=>!mesh.parent));
    layout.restore();
    group.remove(a,b);
    ctx.SongDuet = null;
    layout.apply();
    assert.equal(layout.state().rows.length,0);
});
