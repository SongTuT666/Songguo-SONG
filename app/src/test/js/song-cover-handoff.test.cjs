const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const runtime = fs.readFileSync(path.resolve(__dirname, '../../main/assets/emily/song-cover-handoff.js'), 'utf8');

function host() {
  const events = [];
  const scene = {
    setCover(url,options) {
      events.push('prepare:'+url);
      options.onPrepared(() => { events.push('commit'); return true; });
    },
    coverEndpoint:()=> 'source',
    restoreEndpoint:old=>events.push('restore:'+old),
    beginCoverFlow() { events.push('start'); return true; },
    endCoverFlow(done) { events.push(done?'finish':'freeze'); },
    onCoverReady() { events.push('palette'); }
  };
  const window = {};
  const uniforms = {uCoverFlow:{},uLoading:{},uColorMixT:{}};
  vm.runInNewContext(runtime,{window,uniforms,EmilyScene:scene});
  const h=window.SongCoverHandoff;
  let key='A';
  function send(next,progress) {
    const mix=progress==null?null:{from:'A',to:'B',url:'local',progress};
    const result=h.transport({key:next,visualMix:mix},key!==next,true);
    key=next;
    return result;
  }
  function frames(count=64) {for(let i=0;i<count;i++)h.step(.016);}
  return {h,events,send,frames,uniforms};
}

test('prefetch stays invisible, only the audible clock advances particles across the split',()=>{
  const {h,events,send,frames,uniforms}=host();
  send('A',0);frames();
  assert.deepEqual(events,['prepare:local']);
  send('A',.41);frames();
  assert.equal(uniforms.uColorMixT.value,.41);
  assert.equal(uniforms.uCoverFlow.value,2);
  frames(150);
  assert.equal(uniforms.uColorMixT.value,.41);
  assert.equal(send('B',.45),true);
  assert.equal(h.ownsPreview('B'),true);
  assert.equal(h.state().progress,.41);
  send('B',.93);frames();send('B');frames();
  assert.deepEqual(events,['prepare:local','start','commit','palette','finish']);
  assert.equal(h.state(),null);
});

test('seeking out of an active bridge restores A, even if the scene goes to sleep',()=>{
  for(const hide of [true,false]){
    const {h,events,send,frames}=host();
    send('A',.38);frames();
    if(hide)h.reset();else {send('A');frames();}
    assert.deepEqual(events.slice(-2),['restore:source','finish']);
    assert.equal(h.state(),null);
  }
});

test('manual skip freezes an interrupted field then takes the short path to the real cover',()=>{
  const {h,events,send,frames}=host();
  send('A',.23);frames();send('C');
  assert.equal(events.at(-1),'freeze');
  assert.equal(h.commitCurrent('B',()=>true),false);
  assert.equal(h.commitCurrent('C',()=>true),true);
  frames(30);assert.ok(h.state().progress>.4&&h.state().progress<.6);
  frames();assert.equal(h.state(),null);
});

test('late ordinary B packet can join an overlap without a preview URL',()=>{
  const {h,frames}=host();
  h.transport({key:'B',visualMix:{from:'A',to:'B',progress:.16}},true,true);
  assert.ok(h.commitCurrent('B',()=>true));
  frames();assert.equal(h.state().progress,.16);
});
