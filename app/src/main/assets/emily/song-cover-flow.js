/* SONG cover-flow field snapshots, GPL-3.0-only.
 * Local host adaptation of the retained Emily renderer. No playback or CPU pixel readback.
 * A redirected handoff freezes only the currently displayed raw colour/edge field.
 */
(function () {
  'use strict';
  window.EmilyCoverFlow = {
    create: function (renderer, size) {
      var pairs = [], next = 0, material = null, scene = null, camera = null, geometry = null;
      var bakes = 0, passes = 0, disposed = false;
      var savedViewport = new THREE.Vector4(), savedScissor = new THREE.Vector4();
      var savedActualViewport = new THREE.Vector4(), savedActualScissor = new THREE.Vector4();
      function initialize() {
        if (material) return;
        if (disposed) throw new Error('CoverFlowDisposed');
        var shared = EmilySourceShaders.coverFlowGLSL;
        if (!shared) throw new Error('CoverFlowShaderMissing');
        for (var i = 0; i < 2; i++) {
          var pair = {};
          ['color', 'edge'].forEach(function (kind) {
            var target = new THREE.WebGLRenderTarget(size, size, {
              minFilter: THREE.LinearFilter, magFilter: THREE.LinearFilter,
              wrapS: THREE.ClampToEdgeWrapping, wrapT: THREE.ClampToEdgeWrapping,
              format: THREE.RGBAFormat, type: THREE.UnsignedByteType,
              depthBuffer: false, stencilBuffer: false,
            });
            target.texture.generateMipmaps = false;
            pair[kind] = target;
          });
          pairs.push(pair);
        }
        material = new THREE.ShaderMaterial({
          uniforms: {
            uNew: {value: null}, uOld: {value: null},
            uNewEdge: {value: null}, uOldEdge: {value: null},
            uProgress: {value: 1}, uFlow: {value: 0}, uEdge: {value: 0},
          },
          vertexShader: 'varying vec2 vUv; void main(){vUv=uv;gl_Position=vec4(position.xy,0.0,1.0);}',
          fragmentShader: 'precision highp float; varying vec2 vUv;\n' +
            'uniform sampler2D uNew,uOld,uNewEdge,uOldEdge;\n' +
            'uniform float uProgress,uFlow,uEdge;\n' + shared + '\n' +
            'void main(){vec2 uv=safeCoverUv(vUv);float p=clamp(uProgress,0.0,1.0);' +
            'float t=uFlow>1.5?songCoverMixField(uv,p).x:(uFlow>.5?songCoverFlowMix(uv,p):p);' +
            'if(uEdge>.5){vec4 c=texture2D(uNewEdge,uv);' +
              'if(uFlow>.5&&p<1.0)c=mix(texture2D(uOldEdge,uv),c,t);gl_FragColor=c;}' +
            'else{vec4 c=texture2D(uNew,uv);' +
              'if(p<1.0)c=mix(texture2D(uOld,uv),c,t);gl_FragColor=c;}}',
          depthTest: false, depthWrite: false, blending: THREE.NoBlending,
          transparent: false, toneMapped: false,
        });
        geometry = new THREE.PlaneBufferGeometry(2, 2);
        scene = new THREE.Scene(); scene.add(new THREE.Mesh(geometry, material));
        camera = new THREE.Camera();
      }
      function capture(uniforms) {
        var p = Math.max(0, Math.min(1, Number(uniforms.uColorMixT.value) || 0));
        var flow = uniforms.uCoverFlow.value;
        if (p >= 1) return {color: uniforms.uCoverTex.value, edge: uniforms.uEdgeTex.value};
        if (p <= 0) return {color: uniforms.uPrevCoverTex.value,
          edge: flow > .5 ? uniforms.uPrevEdgeTex.value : uniforms.uEdgeTex.value};
        initialize();
        var gl = renderer.getContext();
        if (gl.isContextLost()) throw new Error('CoverFlowContextLost');
        var pair = pairs[next];
        // Never render into an endpoint that this pass samples. A second redirect
        // alternates the two pairs; neither target is allocated per frame.
        if (pair.color.texture === uniforms.uCoverTex.value || pair.color.texture === uniforms.uPrevCoverTex.value ||
            pair.edge.texture === uniforms.uEdgeTex.value || pair.edge.texture === uniforms.uPrevEdgeTex.value) {
          next = 1 - next; pair = pairs[next];
        }
        var target = renderer.getRenderTarget();
        renderer.getViewport(savedViewport); renderer.getScissor(savedScissor);
        var scissorTest = renderer.getScissorTest(), autoClear = renderer.autoClear;
        // A freshly sized r128 canvas can retain a raw GL scissor different
        // from its logical/DPR-scaled getter. Preserve both without bypassing
        // Three's state cache. These two queries run only for an interrupted bake.
        savedActualViewport.fromArray(gl.getParameter(gl.VIEWPORT));
        savedActualScissor.fromArray(gl.getParameter(gl.SCISSOR_BOX));
        var actualScissorTest = gl.isEnabled(gl.SCISSOR_TEST);
        var u = material.uniforms;
        u.uNew.value = uniforms.uCoverTex.value; u.uOld.value = uniforms.uPrevCoverTex.value;
        u.uNewEdge.value = uniforms.uEdgeTex.value; u.uOldEdge.value = uniforms.uPrevEdgeTex.value;
        u.uProgress.value = p; u.uFlow.value = flow;
        try {
          renderer.autoClear = false; renderer.setScissorTest(false);
          u.uEdge.value = 0; renderer.setRenderTarget(pair.color); renderer.render(scene, camera); passes++;
          u.uEdge.value = 1; renderer.setRenderTarget(pair.edge); renderer.render(scene, camera); passes++;
          bakes++;
        } finally {
          renderer.setRenderTarget(target); renderer.setViewport(savedViewport); renderer.setScissor(savedScissor);
          renderer.setScissorTest(scissorTest); renderer.autoClear = autoClear;
          renderer.state.viewport(savedActualViewport); renderer.state.scissor(savedActualScissor);
          renderer.state.setScissorTest(actualScissorTest);
          u.uNew.value = u.uOld.value = u.uNewEdge.value = u.uOldEdge.value = null;
        }
        next = 1 - next;
        return {color: pair.color.texture, edge: pair.edge.texture};
      }
      return {
        capture: capture,
        state: function () {return {bakes: bakes, passes: passes, targets: pairs.length * 2, size: size};},
        dispose: function () {
          pairs.forEach(function (pair) {pair.color.dispose(); pair.edge.dispose();}); pairs.length = 0;
          if (material) material.dispose(); if (geometry) geometry.dispose();
          material = scene = camera = geometry = null; disposed = true;
        },
      };
    },
  };
})();
