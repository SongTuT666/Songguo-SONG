/* Mineradio Emily rendering port, GPL-3.0-only.
 * Upstream: XxHuberrr/Mineradio-paused, copyright (C) 2026 XxHuberrr.
 * Source commit: d43de565acabfdc1a9c9820a27e81a98ccbebcef.
 * Original shader/geometry/ripple/depth coefficients are retained.
 * Android adapter: deferred initialization, square logical viewport and native audio bridge.
 * 2026-11-16: display-independent response retains the authored 60 Hz coefficients.
 */
var scene, camera, renderer, uniforms, particles;
var PLANE_SIZE = 4.8, RIPPLE_MAX = 12;
var GRID_X = 149, GRID_Y = 149, PCOUNT = GRID_X * GRID_Y;
var positions = null, uvs = null, aRand = null, geo = null;
var coverTex, coverEdgeTex, prevCoverTex, prevCoverEdgeTex, dotTexture, material;
var rippleData, rippleTex, ripples = [];
var BACKGROUND_STAR_RIVER_COUNT = 900;
var backgroundStarRiverUniforms, backgroundStarRiverMaterial, backgroundStarRiverParticles;
var emilyContainer, emilyCoverToken = 0, emilyMotionEnabled = true;
var emilyUniformsDirty = true;
// The demo may create music-onset circles. SONG owns presentation circles at
// its play/track boundary; this flag changes only that automatic entry point.
var emilyMusicRipplesEnabled = true;
var emilyColorMixAge = 1, emilyDepthAge = 1, emilyDepthFrom = 0, emilyAiFrom = 0;
var emilyInitialized = false;
var emilyCoverFlow = null, emilyCoverFlowActive = false;
// Render the original-size composition, then scale the entire canvas uniformly for phones.
// This keeps point diameter / 183x183 spacing consistent without multiplying by device DPR 4.
var EMILY_LOGICAL_SIDE = 768;
function normalizeCoverResolution(value) { return Math.max(.75, Math.min(1.55, Number(value) || 1)); }
function coverParticleGridForResolution(value) {
  // 149x149 (22,201 particles) preserves full visual silk density on phone viewports
  // while cutting vertex and fragment overdraw by ~34% versus 183x183.
  var grid = Math.round(96 * normalizeCoverResolution(value));
  grid = Math.max(88, Math.min(149, grid));
  return grid % 2 ? grid : grid + 1;
}
function makeDotTexture() {
  var cv = document.createElement('canvas'); cv.width = cv.height = 64;
  var ctx = cv.getContext('2d');
  var g = ctx.createRadialGradient(32, 32, 0, 32, 32, 31);
  g.addColorStop(0.00, 'rgba(255,255,255,0.96)');
  g.addColorStop(0.42, 'rgba(255,255,255,0.78)');
  g.addColorStop(0.72, 'rgba(255,255,255,0.22)');
  g.addColorStop(1.00, 'rgba(255,255,255,0)');
  ctx.fillStyle = g;
  ctx.fillRect(0, 0, 64, 64);
  var tex = new THREE.CanvasTexture(cv);
  tex.minFilter = THREE.LinearFilter; tex.magFilter = THREE.LinearFilter;
  return tex;
}
function buildCoverParticleGeometry(grid) {
  grid = coverParticleGridForResolution(grid / 118);
  var count = grid * grid;
  var nextGeo = new THREE.BufferGeometry();
  var nextPositions = new Float32Array(count * 3);
  var nextUvs = new Float32Array(count * 2);
  var nextRand = new Float32Array(count);
  var texelStep = 1 / grid;
  for (var i = 0; i < count; i++) {
    var gx = i % grid, gy = Math.floor(i / grid);
    var u = (gx + 0.5) * texelStep, v = (gy + 0.5) * texelStep;
    var px = gx / (grid - 1), py = gy / (grid - 1);
    nextPositions[i * 3] = (px - 0.5) * PLANE_SIZE;
    nextPositions[i * 3 + 1] = (py - 0.5) * PLANE_SIZE;
    nextPositions[i * 3 + 2] = 0;
    nextUvs[i * 2] = u;
    nextUvs[i * 2 + 1] = v;
    nextRand[i] = Math.random();
  }
  nextGeo.setAttribute('position', new THREE.BufferAttribute(nextPositions, 3));
  nextGeo.setAttribute('aUv', new THREE.BufferAttribute(nextUvs, 2));
  nextGeo.setAttribute('aRand', new THREE.BufferAttribute(nextRand, 1));
  nextGeo.userData.grid = grid;
  nextGeo.userData.count = count;
  positions = nextPositions;
  uvs = nextUvs;
  aRand = nextRand;
  return nextGeo;
}
// ============================================================
var rippleIdx = 0;
var lastRippleAt = 0;
var lastBassRising = false;
var rippleActiveCount = 0;
var BASS_THRESHOLD = 0.30;
var RIPPLE_COOLDOWN = 0.32;

var regions = [];
for (var ry = 0; ry < 3; ry++) for (var rx = 0; rx < 3; rx++) {
  regions.push({
    x: (rx / 2 - 0.5) * PLANE_SIZE * 0.72,
    y: (ry / 2 - 0.5) * PLANE_SIZE * 0.72,
  });
}

function triggerRipple(x, y, strength) {
  var r = ripples[rippleIdx];
  r.x = x; r.y = y; r.age = 0; r.str = strength;
  rippleIdx = (rippleIdx + 1) % RIPPLE_MAX;
}

function updateRipples(dt) {
  var isBassHit = bass > BASS_THRESHOLD && !lastBassRising;
  lastBassRising = bass > BASS_THRESHOLD * 0.75;
  var now = uniforms.uTime.value;
  var hadActive = rippleActiveCount > 0;
  if (!hadActive && !isBassHit) {
    if (uniforms.uRippleCount.value !== 0) uniforms.uRippleCount.value = 0;
    return;
  }
  if (isBassHit && (now - lastRippleAt) > RIPPLE_COOLDOWN) {
    lastRippleAt = now;
    var count = 2 + (Math.random() < 0.5 ? 0 : 1);
    var used = {};
    for (var k = 0; k < count; k++) {
      var idx, tries = 0;
      do { idx = Math.floor(Math.random() * 9); tries++; } while (used[idx] && tries < 12);
      used[idx] = true;
      var reg = regions[idx];
      var jx = reg.x + (Math.random() - 0.5) * 0.7;
      var jy = reg.y + (Math.random() - 0.5) * 0.7;
      var str = 0.65 + bass * 1.4 + Math.random() * 0.25;
      triggerRipple(jx, jy, str);
    }
  }

  for (var i = 0; i < RIPPLE_MAX; i++) {
    var r = ripples[i];
    if (r.str > 0.005) {
      r.age += dt;
      if (r.age > 2.0) { r.str = 0; r.age = -10; }
    }
    var off = i * 4;
    rippleData[off] = r.x;
    rippleData[off + 1] = r.y;
    rippleData[off + 2] = r.age;
    rippleData[off + 3] = r.str;
  }
  var active = 0;
  for (var i = 0; i < RIPPLE_MAX; i++) if (ripples[i].str > 0.005) active++;
  rippleActiveCount = active;
  if (active || hadActive || isBassHit) rippleTex.needsUpdate = true;
  uniforms.uRippleCount.value = active;
}
var _edgeDepthScratch = null;
function buildEdgeAndDepth(srcCanvas) {
  // Particle grid is at most 149x149 sampled via LinearFilter on a smoothed field.
  // 128x128 with blur radius 2 keeps identical spatial relief while cutting GPU->CPU
  // readback, JS loops, and texImage2D upload cost by 4x on track/mix handoffs.
  var W = 128, H = 128, N = W * H;
  if (!_edgeDepthScratch) {
    var normCanvas = document.createElement('canvas');
    normCanvas.width = W;
    normCanvas.height = H;
    var centerBiasLut = new Float32Array(N);
    for (var cyi = 0; cyi < H; cyi++) {
      var cy = (cyi / (H - 1) - 0.5) * 2.0;
      for (var cxi = 0; cxi < W; cxi++) {
        var cx = (cxi / (W - 1) - 0.5) * 2.0;
        var rr = Math.sqrt(cx * cx + cy * cy);
        centerBiasLut[cyi * W + cxi] = (1.0 - Math.min(1, rr * 0.75)) * 0.55;
      }
    }
    _edgeDepthScratch = {
      normCtx: normCanvas.getContext('2d', { willReadFrequently: true }),
      lum: new Float32Array(N),
      blur: new Float32Array(N),
      tmp: new Float32Array(N),
      edge: new Float32Array(N),
      depth: new Float32Array(N),
      fg: new Float32Array(N),
      centerBiasLut: centerBiasLut,
    };
  }
  var sctx = _edgeDepthScratch.normCtx;
  sctx.clearRect(0, 0, W, H);
  sctx.drawImage(srcCanvas, 0, 0, W, H);
  var src = sctx.getImageData(0, 0, W, H).data;
  var lum = _edgeDepthScratch.lum, blur = _edgeDepthScratch.blur, tmp = _edgeDepthScratch.tmp;
  // 1) Luminance
  for (var i = 0; i < N; i++) {
    var di = i * 4;
    lum[i] = (src[di] * 0.299 + src[di + 1] * 0.587 + src[di + 2] * 0.114) * (1 / 255);
  }
  // 2) Box blur (深度基础)
  function blurH(s, d, r) {
    var inv = 1 / (2 * r + 1);
    for (var y = 0; y < H; y++) {
      var row = y * W, sum = 0;
      for (var x = -r; x <= r; x++) sum += s[row + Math.max(0, Math.min(W - 1, x))];
      for (var x = 0; x < W; x++) {
        d[row + x] = sum * inv;
        var xR = x + r + 1 < W ? x + r + 1 : W - 1;
        var xL = x - r > 0 ? x - r : 0;
        sum += s[row + xR] - s[row + xL];
      }
    }
  }
  function blurV(s, d, r) {
    var inv = 1 / (2 * r + 1);
    for (var x = 0; x < W; x++) {
      var sum = 0;
      for (var y = -r; y <= r; y++) sum += s[Math.max(0, Math.min(H - 1, y)) * W + x];
      for (var y = 0; y < H; y++) {
        d[y * W + x] = sum * inv;
        var yD = y + r + 1 < H ? y + r + 1 : H - 1;
        var yU = y - r > 0 ? y - r : 0;
        sum += s[yD * W + x] - s[yU * W + x];
      }
    }
  }
  blurH(lum, tmp, 2); blurV(tmp, blur, 2);

  // 3) Sobel 边缘 (在 blur 上做 - 减少噪声)
  var edge = _edgeDepthScratch.edge;
  edge.fill(0);
  for (var y = 1; y < H - 1; y++) {
    var rPrev = (y - 1) * W, rCur = y * W, rNext = (y + 1) * W;
    for (var x = 1; x < W - 1; x++) {
      var gx = -blur[rPrev + x - 1] - 2 * blur[rCur + x - 1] - blur[rNext + x - 1]
        + blur[rPrev + x + 1] + 2 * blur[rCur + x + 1] + blur[rNext + x + 1];
      var gy = -blur[rPrev + x - 1] - 2 * blur[rPrev + x] - blur[rPrev + x + 1]
        + blur[rNext + x - 1] + 2 * blur[rNext + x] + blur[rNext + x + 1];
      var e = Math.sqrt(gx * gx + gy * gy) * 1.4;
      edge[rCur + x] = e < 1.0 ? e : 1.0;
    }
  }
  // 4) 启发式深度 + 5) fg-mask + 输出 128×128 RGBA (单次合流写回)
  var centerBiasLut = _edgeDepthScratch.centerBiasLut;
  var out = document.createElement('canvas'); out.width = W; out.height = H;
  var octx = out.getContext('2d'), imgOut = octx.createImageData(W, H), outData = imgOut.data;
  for (var i = 0; i < N; i++) {
    var d = blur[i] * 0.45 + centerBiasLut[i];
    if (d > 1.0) d = 1.0;
    var e = edge[i];
    var fg = d * 0.6 + e * 0.5;
    if (fg > 1.0) fg = 1.0;
    var di = i * 4;
    outData[di] = (d * 255 + 0.5) | 0;
    outData[di + 1] = (e * 255 + 0.5) | 0;
    outData[di + 2] = (fg * 255 + 0.5) | 0;
    // Alpha was unused in the material. Opaque storage keeps low-luminance
    // relief from vanishing through Canvas' premultiplied colour round trip.
    outData[di + 3] = 255;
  }
  octx.putImageData(imgOut, 0, 0);
  return out;
}
function buildBackgroundStarRiverGeometry(count) {
  var bgGeo = new THREE.BufferGeometry();
  var seeds = new Float32Array(count);
  var lanes = new Float32Array(count);
  var depths = new Float32Array(count);
  for (var i = 0; i < count; i++) {
    seeds[i] = Math.random() * 1000 + i * 0.37;
    lanes[i] = Math.random();
    depths[i] = Math.random();
  }
  bgGeo.setAttribute('aSeed', new THREE.BufferAttribute(seeds, 1));
  bgGeo.setAttribute('aLane', new THREE.BufferAttribute(lanes, 1));
  bgGeo.setAttribute('aDepthSeed', new THREE.BufferAttribute(depths, 1));
  return bgGeo;
}
function backgroundStarRiverTargetAlpha() {
  if (!fx || fx.backgroundStarRiver === false) return 0;
  if (Number(fx.preset) === 5) return 0;
  if (typeof SONIC_PRESET_INDEX !== 'undefined' && Number(fx.preset) === SONIC_PRESET_INDEX) return 0;
  if (typeof SONIC_WORKSHOP_PRESET_INDEX !== 'undefined' && Number(fx.preset) === SONIC_WORKSHOP_PRESET_INDEX) return 0.28;
  if (typeof SKULL_PRESET_INDEX !== 'undefined' && Number(fx.preset) === SKULL_PRESET_INDEX) return 0.38;
  if (Number(fx.preset) === 9) return 0.12;
  if (Number(fx.preset) === 10) return 0.18;
  if (Number(fx.preset) === 11) return 0.10;
  if (Number(fx.preset) === 12) return 0.16;
  return 0.34;
}

function updateBackgroundStarRiverState(dt, immediate) {
  if (!backgroundStarRiverParticles || !backgroundStarRiverUniforms) return;
  if (!backgroundStarRiverParticles.geometry || !backgroundStarRiverParticles.geometry.attributes ||
      !backgroundStarRiverParticles.geometry.attributes.position) {
    backgroundStarRiverParticles.visible = false;
    return;
  }
  var target = backgroundStarRiverTargetAlpha();
  if (immediate) {
    backgroundStarRiverUniforms.uAlpha.value = target;
  } else {
    var ease = target > backgroundStarRiverUniforms.uAlpha.value ? 0.085 : 0.16;
    backgroundStarRiverUniforms.uAlpha.value += (target - backgroundStarRiverUniforms.uAlpha.value) * emilyFrameBlend(ease, dt);
  }
  backgroundStarRiverParticles.visible = backgroundStarRiverUniforms.uAlpha.value > 0.006;
}
function emilyFxNumber(name, fallback) {
  var value = typeof fx !== 'undefined' && fx ? Number(fx[name]) : NaN;
  return isFinite(value) ? value : fallback;
}
var emilyCoverResolutionInput, emilyCoverResolutionValue;
var emilyTintInput, emilyTintParsed = null;
function emilyUniformCoverResolution(value) {
  if (value !== emilyCoverResolutionInput) {
    emilyCoverResolutionInput = value;
    emilyCoverResolutionValue = normalizeCoverResolution(value);
  }
  return emilyCoverResolutionValue;
}
function emilyUniformTint(value) {
  var target = uniforms.uTintColor.value;
  if (emilyTintParsed && value === emilyTintInput) {
    target.copy(emilyTintParsed);
  } else if (typeof value === 'number' ||
      typeof value === 'string' && /^#(?:[0-9a-f]{3}|[0-9a-f]{6})$/i.test(value)) {
    // Cache only inputs whose set() fully defines RGB. Invalid/other CSS styles
    // and mutable Color objects retain Three's original per-call behaviour.
    target.set(value);
    if (!emilyTintParsed) emilyTintParsed = new THREE.Color();
    emilyTintParsed.copy(target);
    emilyTintInput = value;
  } else {
    target.set(value);
  }
}
function emilySyncUniforms() {
  if (!uniforms) return;
  emilyUniformsDirty = false;
  uniforms.uPreset.value = 0;
  uniforms.uIntensity.value = emilyFxNumber('intensity', .85);
  uniforms.uDepth.value = emilyFxNumber('depth', .2);
  // Gently compensate dot coverage for the optimized 149x149 grid so visual fullness matches 183x183.
  uniforms.uPointScale.value = emilyFxNumber('point', 1) * 1.12;
  uniforms.uSpeed.value = emilyFxNumber('speed', 1);
  uniforms.uTwist.value = emilyFxNumber('twist', 0);
  uniforms.uColorBoost.value = emilyFxNumber('color', 1.1);
  uniforms.uScatter.value = emilyFxNumber('scatter', 0);
  uniforms.uCoverRes.value = emilyUniformCoverResolution(emilyFxNumber('coverResolution', 1.55));
  uniforms.uBgFade.value = emilyFxNumber('bgFade', .2);
  uniforms.uBloomStrength.value = 0;
  uniforms.uEdgeEnabled.value = typeof fx !== 'undefined' && fx.edge ? 1 : 0;
  uniforms.uBackdropAdapt.value = typeof fx !== 'undefined' && fx.coverBackdropAdapt === false ? 0 : emilyFxNumber('lyricBackgroundAdapt', .72);
  uniforms.uTintStrength.value = typeof fx !== 'undefined' && fx.visualTintMode === 'custom' ? .42 : 0;
  // Reapply when settings or cover state change.
  emilyUniformTint(typeof fx !== 'undefined' && fx.visualTintColor ? fx.visualTintColor : '#9db8cf');
}
function emilyRenderPixelRatio() {
  var quality = typeof fx !== 'undefined' && fx.performanceQuality ? fx.performanceQuality : 'eco';
  var profile = quality === 'eco' ? {cap:.95,min:.52,budget:2400000}
      : quality === 'balanced' ? {cap:1.12,min:.62,budget:3800000}
      : quality === 'ultra' ? {cap:1.75,min:.85,budget:7800000}
      : {cap:1.35,min:.72,budget:5200000};
  var budgetCap = Math.sqrt(profile.budget / (EMILY_LOGICAL_SIDE * EMILY_LOGICAL_SIDE));
  return Math.max(profile.min, Math.min(window.devicePixelRatio || 1, profile.cap, budgetCap));
}
function emilyResize() {
  if (!renderer || !camera || !emilyContainer) return;
  var width = emilyContainer.clientWidth || innerWidth;
  var height = emilyContainer.clientHeight || innerHeight;
  var side = Math.max(1, Math.min(width, height));
  renderer.setPixelRatio(emilyRenderPixelRatio());
  renderer.setSize(EMILY_LOGICAL_SIDE, EMILY_LOGICAL_SIDE, false);
  var canvas = renderer.domElement;
  canvas.style.position = 'absolute';
  canvas.style.width = side + 'px'; canvas.style.height = side + 'px';
  canvas.style.left = ((width - side) * .5) + 'px';
  canvas.style.top = ((height - side) * .5) + 'px';
  camera.aspect = 1;
  camera.updateProjectionMatrix();
  if (uniforms) uniforms.uPixel.value = renderer.getPixelRatio();
}
function emilyInit(container) {
  if (emilyInitialized) return window.EmilyScene;
  if (typeof THREE === 'undefined' || typeof EmilySourceShaders === 'undefined') throw new Error('Emily requires local Three r128 and shaders.js');
  if (typeof fx === 'undefined' || !fx) window.fx = {};
  if (typeof bass === 'undefined') window.bass = 0;
  if (typeof mid === 'undefined') window.mid = 0;
  if (typeof treble === 'undefined') window.treble = 0;
  if (typeof beatPulse === 'undefined') window.beatPulse = 0;
  if (typeof audioEnergy === 'undefined') window.audioEnergy = 0;
  emilyContainer = typeof container === 'string' ? document.getElementById(container) : container;
  emilyContainer = emilyContainer || document.getElementById('stage') || document.body;
  scene = new THREE.Scene();
  scene.background = null;
  camera = new THREE.PerspectiveCamera(45, 1, .1, 100);
  camera.position.set(0, 6.6 * Math.sin(.08), 6.6 * Math.cos(.08));
  camera.lookAt(0, 0, 0);
  renderer = new THREE.WebGLRenderer({antialias:false,alpha:true,powerPreference:'high-performance'});
  renderer.setClearColor(0x000000, 0);
  renderer.setPixelRatio(emilyRenderPixelRatio());
  renderer.domElement.style.background = 'transparent';
  renderer.domElement.style.display = 'block';
  emilyContainer.appendChild(renderer.domElement);
  dotTexture = makeDotTexture();
  GRID_X = GRID_Y = coverParticleGridForResolution(emilyFxNumber('coverResolution',1.55));
  PCOUNT = GRID_X * GRID_Y;
  geo = buildCoverParticleGeometry(GRID_X);
  rippleData = new Float32Array(RIPPLE_MAX * 4);
  rippleTex = new THREE.DataTexture(rippleData, 1, RIPPLE_MAX, THREE.RGBAFormat, THREE.FloatType);
  rippleTex.magFilter = THREE.NearestFilter; rippleTex.minFilter = THREE.NearestFilter;
  for (var ri=0;ri<RIPPLE_MAX;ri++) ripples.push({x:0,y:0,age:-10,str:0});
  coverTex = new THREE.Texture();
coverTex.minFilter = THREE.LinearFilter; coverTex.magFilter = THREE.LinearFilter;
coverTex.wrapS = THREE.ClampToEdgeWrapping; coverTex.wrapT = THREE.ClampToEdgeWrapping;

coverEdgeTex = new THREE.Texture();  // R=depth, G=edge, B=fg-mask, A=lum
coverEdgeTex.minFilter = THREE.LinearFilter; coverEdgeTex.magFilter = THREE.LinearFilter;

// 初始 1×1 像素
(function () {
  var c = document.createElement('canvas'); c.width = c.height = 4;
  var x = c.getContext('2d'); x.fillStyle = '#1c1c28'; x.fillRect(0, 0, 4, 4);
  coverTex.image = c; coverTex.needsUpdate = true;
  var d = document.createElement('canvas'); d.width = d.height = 4;
  var dx = d.getContext('2d'); dx.fillStyle = 'rgba(128,0,0,255)'; dx.fillRect(0, 0, 4, 4);
  coverEdgeTex.image = d; coverEdgeTex.needsUpdate = true;
})();

// 前一首封面纹理 (用于切歌渐变)
prevCoverTex = new THREE.Texture();
prevCoverTex.minFilter = THREE.LinearFilter; prevCoverTex.magFilter = THREE.LinearFilter;
(function () {
  var c = document.createElement('canvas'); c.width = c.height = 4;
  var x = c.getContext('2d'); x.fillStyle = '#1c1c28'; x.fillRect(0, 0, 4, 4);
  prevCoverTex.image = c; prevCoverTex.needsUpdate = true;
})();
prevCoverEdgeTex = new THREE.Texture();
prevCoverEdgeTex.minFilter = THREE.LinearFilter; prevCoverEdgeTex.magFilter = THREE.LinearFilter;
prevCoverEdgeTex.image = coverEdgeTex.image; prevCoverEdgeTex.needsUpdate = true;
  uniforms = {
  uTime: { value: 0 },
  uSurfaceTime: { value: 0 },
  uBass: { value: 0 },
  uSongSurface: { value: new THREE.Vector4(0,0,0,0) },
  uMid: { value: 0 },
  uTreble: { value: 0 },
  uBeat: { value: 0 },
  uEnergy: { value: 0 },
  uBurstAmt: { value: 0 },          // 通用预设切换脉冲 0..1
  uVinylSpin: { value: 0 },
  uPreset: { value: 0 },
  uIntensity: { value: 0.85 },
  uDepth: { value: 1.0 },
  uPointScale: { value: 1.0 },
  uSpeed: { value: 1.0 },
  uTwist: { value: 0 },
  uColorBoost: { value: 1.1 },
  uScatter: { value: 0 },
  uCoverRes: { value: 1.0 },
  uBgFade: { value: 0.20 },
  uBloomStrength: { value: 0.62 },
  uBloomSize: { value: 2.65 },
  uTintColor: { value: new THREE.Color('#9db8cf') },
  uTintStrength: { value: 0 },
  uCoverTex: { value: coverTex },
  uPrevCoverTex: { value: prevCoverTex },
  uPrevEdgeTex: { value: prevCoverEdgeTex },
  uCoverFlow: { value: 0 },
  uColorMixT: { value: 1.0 },        // 0=显示旧封面 → 1=显示新封面
  uEdgeTex: { value: coverEdgeTex },
  uRippleTex: { value: rippleTex },
  uRippleCount: { value: 0 },
  uDotTex: { value: dotTexture },
  uHasCover: { value: 0 },
  uHasDepth: { value: 0 },
  uEdgeEnabled: { value: 1 },
  uAiBoost: { value: 0 },          // AI 深度增益, 当 AI 接管时升至 1
  uMouseXY: { value: new THREE.Vector2(-999, -999) },
  uMouseActive: { value: 0 },
  uHandXY: { value: new THREE.Vector2(-999, -999) },
  uHandActive: { value: 0 },
  uGestureGrip: { value: 0 },
  uPixel: { value: renderer.getPixelRatio() },
  uAlpha: { value: 0 },          // 整体粒子透明度 (启动 fade-in)
  uParticleDim: { value: 1 },          // 覆盖层打开时只压低粒子背景, 不影响 3D 卡片
  uBackdropAdapt: { value: 0.72 },     // 与歌词共用亮底避光强度
  uFloatAlpha: { value: 0 },          // 空场/浮空粒子透明度
  uLoading: { value: 0 },          // 加载动画混合度 0..1 (1 = 完全聚成圆环)
};
  uniforms.uAlpha.value = 1;
  emilySyncUniforms();
  material = new THREE.ShaderMaterial({
    uniforms:uniforms, vertexShader:EmilySourceShaders.vertex, fragmentShader:EmilySourceShaders.fragment,
    transparent:true, depthWrite:false, blending:THREE.NormalBlending
  });
  particles = new THREE.Points(geo,material);
  particles.frustumCulled = false;
  particles.renderOrder = 1;
  scene.add(particles);
  backgroundStarRiverUniforms = {
  uDotTex: uniforms.uDotTex,
  uTime: uniforms.uTime,
  uBass: uniforms.uBass,
  uTreble: uniforms.uTreble,
  uBeat: uniforms.uBeat,
  uEnergy: uniforms.uEnergy,
  uPixel: uniforms.uPixel,
  uPointScale: uniforms.uPointScale,
  uParticleDim: uniforms.uParticleDim,
  uTintColor: uniforms.uTintColor,
  uAlpha: { value: 0 }
};
  backgroundStarRiverMaterial = new THREE.ShaderMaterial({
    uniforms:backgroundStarRiverUniforms,
    vertexShader:EmilySourceShaders.backgroundVertex,
    fragmentShader:EmilySourceShaders.backgroundFragment,
    transparent:true, depthWrite:false, depthTest:false, blending:THREE.AdditiveBlending
  });
  backgroundStarRiverParticles = new THREE.Points(buildBackgroundStarRiverGeometry(BACKGROUND_STAR_RIVER_COUNT),backgroundStarRiverMaterial);
  // Keep the upstream r128 background geometry unchanged, including its absent
  // position attribute. Adding one would make a previously undrawn layer visible.
  backgroundStarRiverParticles.frustumCulled = false;
  backgroundStarRiverParticles.renderOrder = -2;
  scene.add(backgroundStarRiverParticles);
  updateBackgroundStarRiverState(0,true);
  emilyInitialized = true;
  emilyResize();
  return window.EmilyScene;
}
function emilyCaptureCoverField() {
  if (!emilyCoverFlow) emilyCoverFlow = EmilyCoverFlow.create(renderer, (geo && geo.userData.grid) || GRID_X);
  var field = emilyCoverFlow.capture(uniforms);
  // Swap already GPU-resident coverTex <-> prevCoverTex instead of copying image & re-uploading
  // the outgoing artwork via gl.texImage2D on every AutoMix/track transition.
  if (field.color === coverTex) {
    var swapColor = prevCoverTex;
    prevCoverTex = coverTex;
    coverTex = swapColor;
    field.color = prevCoverTex;
  }
  if (field.edge === coverEdgeTex) {
    var swapEdge = prevCoverEdgeTex;
    prevCoverEdgeTex = coverEdgeTex;
    coverEdgeTex = swapEdge;
    field.edge = prevCoverEdgeTex;
  }
  uniforms.uPrevCoverTex.value = field.color; uniforms.uPrevEdgeTex.value = field.edge;
  uniforms.uCoverTex.value = field.color; uniforms.uEdgeTex.value = field.edge;
  return field;
}
function emilyBeginCoverFlow() {
  if (!emilyInitialized || uniforms.uHasCover.value <= .5) return false;
  emilyCaptureCoverField();
  emilyCoverFlowActive = true;
  uniforms.uCoverFlow.value = 1; uniforms.uColorMixT.value = 0;
  emilyColorMixAge = 1; emilyDepthAge = 1;
  emilyDepthFrom = uniforms.uHasDepth.value; emilyAiFrom = uniforms.uAiBoost.value;
  return true;
}
function emilyEndCoverFlow(completed) {
  if (!uniforms) return;
  if (completed) {
    // Always restore the last genuinely committed Canvas, including after a
    // hidden cancel froze a partially mixed GPU field.
    uniforms.uCoverTex.value = coverTex; uniforms.uEdgeTex.value = coverEdgeTex;
    if (emilyCoverFlow && uniforms.uHasCover.value > .5) {
      uniforms.uHasDepth.value = 1; uniforms.uAiBoost.value = .55;
    }
  } else if (emilyCoverFlowActive && uniforms.uHasCover.value > .5) {
    emilyCaptureCoverField();
  }
  emilyCoverFlowActive = false;
  uniforms.uCoverFlow.value = 0; uniforms.uColorMixT.value = 1; emilyColorMixAge = 1;
}
function emilyClearCoverFlow() {
  emilyEndCoverFlow(true);
  if (uniforms) {
    uniforms.uPrevCoverTex.value = prevCoverTex; uniforms.uPrevEdgeTex.value = prevCoverEdgeTex;
    prevCoverTex.image = coverTex.image; prevCoverTex.needsUpdate = true;
    prevCoverEdgeTex.image = coverEdgeTex.image; prevCoverEdgeTex.needsUpdate = true;
  }
  if (emilyCoverFlow) {emilyCoverFlow.dispose(); emilyCoverFlow = null;}
}
function emilySyncCoverFlow() {
  if (!emilyCoverFlowActive || !window.EmilyTransitions || !EmilyTransitions.flowState) return;
  var flow = EmilyTransitions.flowState();
  if (!flow || !flow.active) return;
  uniforms.uLoading.value = Math.max(0, Math.min(1, Number(flow.loading) || 0));
  uniforms.uColorMixT.value = flow.committed ? Math.max(0, Math.min(1, Number(flow.colorProgress) || 0)) : 0;
  if (flow.committed) {
    var depthProgress = uniforms.uColorMixT.value;
    uniforms.uHasDepth.value = emilyDepthFrom + (1 - emilyDepthFrom) * depthProgress;
    uniforms.uAiBoost.value = emilyAiFrom + (.55 - emilyAiFrom) * depthProgress;
  }
}
function emilySetCover(dataUrl, options) {
  if (!emilyInitialized || !dataUrl) return;
  options = options || {};
  var token = ++emilyCoverToken;
  var image = new Image(); image.decoding = 'async';
  image.onload = function() {
    if (token !== emilyCoverToken) return;
    var resolution = emilyFxNumber('coverResolution',1.55);
    var size = resolution >= 1.32 ? 384 : 256;
    var canvas = document.createElement('canvas'); canvas.width=canvas.height=size;
    var sourceSize = Math.min(image.naturalWidth || image.width,image.naturalHeight || image.height);
    canvas.getContext('2d').drawImage(image,((image.naturalWidth||image.width)-sourceSize)/2,((image.naturalHeight||image.height)-sourceSize)/2,sourceSize,sourceSize,0,0,size,size);
    // Production host may prepare the real image while the old cover gathers.
    // Decoding does not publish a texture until its winning transaction commits.
    var depthCanvas = buildEdgeAndDepth(canvas), committed = false;
    function commit() {
      if (committed || token !== emilyCoverToken) return false;
      committed = true;
    if (emilyCoverFlowActive) {
      uniforms.uColorMixT.value=0;emilyColorMixAge=1;
    } else if (!options.transaction && uniforms.uHasCover.value > .5 && coverTex.image) {
      var oldWidth=coverTex.image.width||256,oldHeight=coverTex.image.height||256;
      var oldScale=Math.min(1,256/Math.max(oldWidth,oldHeight,1));
      var previous=document.createElement('canvas');
      previous.width=Math.max(1,Math.round(oldWidth*oldScale));
      previous.height=Math.max(1,Math.round(oldHeight*oldScale));
      previous.getContext('2d').drawImage(coverTex.image,0,0,previous.width,previous.height);
      prevCoverTex.image=previous;prevCoverTex.needsUpdate=true;
      uniforms.uColorMixT.value=0;emilyColorMixAge=0;
    } else {
      prevCoverTex.image=canvas;prevCoverTex.needsUpdate=true;
      uniforms.uColorMixT.value=1;emilyColorMixAge=1;
    }
    coverTex.image=canvas;coverTex.needsUpdate=true;
    uniforms.uCoverTex.value=coverTex;uniforms.uEdgeTex.value=coverEdgeTex;
    uniforms.uHasCover.value=1;
    coverEdgeTex.image=depthCanvas;coverEdgeTex.needsUpdate=true;
    emilyDepthFrom=uniforms.uHasDepth.value;emilyAiFrom=uniforms.uAiBoost.value;
    emilyDepthAge=emilyCoverFlowActive?1:0;
    if (!options.preview && window.EmilyScene.onCoverReady) window.EmilyScene.onCoverReady({token:token,url:dataUrl});
    return true;
    }
    if (typeof options.onPrepared === 'function') options.onPrepared(commit,token,canvas);
    else commit();
  };
  image.onerror = function() {
    if (token !== emilyCoverToken) return;
    if (typeof options.onError === 'function') options.onError(token);
    else if (window.EmilyScene.onError) window.EmilyScene.onError('封面图像读取失败');
  };
  image.src = dataUrl;
  return token;
}
function emilyEase(value) { value=Math.max(0,Math.min(1,value));return value*value*(3-2*value); }
function emilyStep(dt) {
  if (!emilyInitialized) return;
  dt=Math.max(0,Math.min(.05,Number(dt)||0));
  if (emilyUniformsDirty) emilySyncUniforms();
  if (emilyMotionEnabled) {
    uniforms.uTime.value+=dt;
    // Integrate the rate, never multiply time-since-launch by a newly dragged speed.
    uniforms.uSurfaceTime.value+=dt*uniforms.uSpeed.value;
    if (typeof bass !== 'undefined') uniforms.uBass.value=Number(bass)||0;
    if (typeof mid !== 'undefined') uniforms.uMid.value=Number(mid)||0;
    if (typeof treble !== 'undefined') uniforms.uTreble.value=Number(treble)||0;
    if (typeof beatPulse !== 'undefined') uniforms.uBeat.value=Number(beatPulse)||0;
    if (typeof audioEnergy !== 'undefined') uniforms.uEnergy.value=Number(audioEnergy)||0;
  } else {
    var decay=Math.pow(.91,dt*60);
    uniforms.uBass.value*=decay;uniforms.uMid.value*=decay;
    uniforms.uTreble.value*=decay;uniforms.uEnergy.value*=decay;
    uniforms.uBeat.value*=Math.pow(.82,dt*60);
  }
  // Source envelopes only modulate the render inputs. The beat detector keeps its own history.
  const control=window.SongStage&&SongStage.controls;
  const surface=uniforms.uSongSurface.value;
  if (emilyMotionEnabled && control && control.amount>.001) {
    const reveal=1-Math.max(0,Math.min(1,uniforms.uLoading.value));
    const a=control.parts*reveal,drive=.85*a;
    uniforms.uBass.value=uniforms.uBass.value*(1-a*.69)+drive*(control.bass*.55+control.hit*.14);
    uniforms.uMid.value=uniforms.uMid.value*(1-a*.60)+drive*(control.bed*.32+control.voice*.08);
    uniforms.uTreble.value=uniforms.uTreble.value*(1-a*.55)+drive*control.air*.36;
    uniforms.uBeat.value*=1+a*(.50*control.hit+.23*control.drum-.40);
    const strength=uniforms.uIntensity.value;
    surface.set(control.age,a*strength*control.hit,a*strength*control.air,
      control.amount*reveal*strength*(control.lift-.55*control.build));
  } else surface.set(0,0,0,0);
  const example=window.SongTuning&&SongTuning.preview;
  if(emilyMotionEnabled&&example&&example.wave>0){
    uniforms.uBass.value=Math.max(uniforms.uBass.value,.61*example.wave);
    uniforms.uMid.value=Math.max(uniforms.uMid.value,.38*example.wave);
    uniforms.uTreble.value=Math.max(uniforms.uTreble.value,.16*example.wave);
  }
  // updateRipples reads the same post-envelope bass that the original main loop writes.
  var inputBass=bass; bass=uniforms.uBass.value;
  // A user pause fades audio for 500ms. SONG also owns each presentation circle
  // explicitly. In both cases existing waves keep their original decay, while
  // all real audio uniforms above remain available to the other music motion.
  if(!emilyMusicRipplesEnabled||(window.EmilyTransitions&&EmilyTransitions.isPlaybackActive&&!EmilyTransitions.isPlaybackActive()))bass=0;
  updateRipples(dt);
  bass=inputBass;
  updateBackgroundStarRiverState(dt,false);
  if (!emilyCoverFlowActive && emilyColorMixAge<.520) {
    emilyColorMixAge+=dt;
    uniforms.uColorMixT.value=emilyEase(emilyColorMixAge/.520);
  }
  if (emilyDepthAge<.180) {
    emilyDepthAge+=dt;var depthEase=emilyEase(emilyDepthAge/.180);
    uniforms.uHasDepth.value=emilyDepthFrom+(1-emilyDepthFrom)*depthEase;
    uniforms.uAiBoost.value=emilyAiFrom+(.55-emilyAiFrom)*depthEase;
  }
  uniforms.uBurstAmt.value*=Math.pow(.90, dt * 60);
}
window.EmilyScene={
  init:emilyInit,setCover:emilySetCover,resize:emilyResize,step:emilyStep,
  beginCoverFlow:emilyBeginCoverFlow,endCoverFlow:emilyEndCoverFlow,
  // Keep the original canvases (not GPU textures) until the audible owner changes.
  // A backwards seek can then return to A without a second image request.
  coverEndpoint:function(){return {color:coverTex.image,edge:coverEdgeTex.image};},
  restoreEndpoint:function(old){
    coverTex.image=old.color;coverTex.needsUpdate=true;
    coverEdgeTex.image=old.edge;coverEdgeTex.needsUpdate=true;
  },
  clearCoverFlow:emilyClearCoverFlow,disposeCoverFlow:emilyClearCoverFlow,
  render:function(){if(renderer&&scene&&camera){emilySyncCoverFlow();renderer.render(scene,camera);}},
  setIntensity:function(value){if(typeof fx==='undefined'||!fx)window.fx={};fx.intensity=Math.max(0,Math.min(1.6,Number(value)||0));emilySyncUniforms();},
  setMotionEnabled:function(enabled){emilyMotionEnabled=!!enabled;},
  setMusicRipplesEnabled:function(enabled){emilyMusicRipplesEnabled=!!enabled;},
  getState:function(){return{initialized:emilyInitialized,musicRipplesEnabled:emilyMusicRipplesEnabled,grid:GRID_X,count:PCOUNT,logicalSide:EMILY_LOGICAL_SIDE,pixelRatio:renderer?renderer.getPixelRatio():0,hasCover:uniforms?uniforms.uHasCover.value:0,hasDepth:uniforms?uniforms.uHasDepth.value:0,coverFlow:emilyCoverFlowActive,colorProgress:uniforms?uniforms.uColorMixT.value:1,coverField:emilyCoverFlow?emilyCoverFlow.state():null};}
};
