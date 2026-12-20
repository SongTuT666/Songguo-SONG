(function () {
  "use strict";

  // These shaders retain the reference's plastic reflections and optical-disc diffraction.
  const vertexSource = `
    attribute vec3 position;
    attribute vec3 normal;
    attribute vec2 texcoord;
    uniform mat4 rotation;
    uniform mat4 projection;
    uniform float distanceToCamera;
    uniform float positionScale;
    varying vec3 localPoint;
    varying vec3 worldPoint;
    varying vec3 worldNormal;
    varying vec2 uv;
  
    void main() {
      localPoint = position * positionScale;
      worldPoint = (rotation * vec4(localPoint, 1.0)).xyz;
      worldNormal = (rotation * vec4(normal, 0.0)).xyz;
      uv = texcoord;
      gl_Position = projection * vec4(worldPoint - vec3(0.0, 0.0, distanceToCamera), 1.0);
    }
  `;
  
  const fragmentSource = `
    precision highp float;
    uniform sampler2D colorTexture;
    uniform vec4 baseColor;
    uniform float hasTexture;
    uniform int material;
    uniform float opacity;
    uniform mat4 rotation;
    uniform float distanceToCamera;
    uniform vec4 selectionLightRegion;
    uniform vec3 selectionLightState;
    uniform vec4 touchLightRegion;
    uniform vec3 touchLightColor;
    varying vec3 localPoint;
    varying vec3 worldPoint;
    varying vec3 worldNormal;
    varying vec2 uv;
  
    float lobe(vec3 ray, vec3 center, float sharpness) {
      return pow(max(0.0, dot(ray, normalize(center))), sharpness);
    }
  
    void main() {
      vec3 n = normalize(worldNormal);
      vec3 v = normalize(vec3(0.0, 0.0, distanceToCamera) - worldPoint);
      vec3 reflected = reflect(-v, n);
      float facing = max(0.0, dot(n, v));
      float fresnel = pow(1.0 - facing, 3.0);
      float softbox = lobe(reflected, vec3(-0.55, 0.64, 0.74), 12.0);
      float panel = lobe(reflected, vec3(0.57, -0.36, 0.83), 20.0);
      float ambient = lobe(reflected, vec3(-0.10, 0.53, 1.0), 3.0);
      float radius = length(localPoint.xy);
      vec4 texel = mix(vec4(1.0), texture2D(colorTexture, uv), hasTexture);
      vec3 albedo = texel.rgb * pow(baseColor.rgb, vec3(0.4545));
      vec3 color;
      float alpha = 1.0;
  
      if (material == 0) {
        float diffuse = max(0.0, dot(n, normalize(vec3(-0.36, -0.25, 1.0))));
        color = albedo * (0.75 + diffuse * 0.24);
        color += vec3(0.80, 0.84, 0.87) * (softbox * 0.11 + panel * 0.05 + fresnel * 0.17);
      } else if (material == 1) {
        vec2 radial = localPoint.xy / max(radius, 1.0);
        vec3 radialWorld = normalize((rotation * vec4(radial, 0.0, 0.0)).xyz);
        vec3 light = normalize(vec3(-0.46, 0.29, 1.0));
        float diffraction = dot(radialWorld, light + v);
        float phase = 6.0 * diffraction + 0.12 * sin(radius * 0.10);
        vec3 spectrum = 0.52 + 0.48 * cos(phase + vec3(0.0, 2.0944, 4.1888));
        float fan = pow(max(0.0, 1.0 - abs(diffraction - 0.25) * 1.25), 2.2);
        fan += 0.8 * pow(max(0.0, 1.0 - abs(diffraction + 0.43) * 1.22), 2.6);
        float key = lobe(reflected, vec3(-0.28, 0.91, 0.30), 11.0);
        float sheen = 0.67 + 0.10 * ambient + 0.16 * softbox + 0.07 * panel + 0.24 * key;
        float tracks = 0.0;
        #ifdef FILTER_TRACKS
          float phaseTrack = radius * 26.0;
          tracks = sin(phaseTrack) * 0.009 * (1.0 - smoothstep(0.62, 2.4, fwidth(phaseTrack)));
        #endif
        color = vec3(sheen) * vec3(0.99, 1.005, 1.017) + (spectrum - 0.5) * min(fan, 1.0) * 0.28;
        color += tracks + fresnel * 0.065 + smoothstep(52.5, 53.1, radius) * 0.015;
        color *= mix(vec3(1.0), texel.rgb, 0.12 * hasTexture);
      } else if (material == 2) {
        float reflectance = 0.73 + 0.16 * ambient + 0.21 * softbox + 0.10 * panel + fresnel * 0.14;
        color = vec3(0.98, 0.99, 1.01) * reflectance * texel.rgb;
      } else if (material == 3 || material == 4) {
        float detail = 0.31 * softbox + 0.15 * panel + 0.37 * fresnel;
        color = vec3(0.78, 0.81, 0.82) * texel.rgb + detail;
        alpha = clamp((material == 3 ? 0.12 : 0.24) + 0.56 * fresnel + detail * 0.6 +
          0.52 * (1.0 - min(texel.r, min(texel.g, texel.b))), 0.0, 0.92);
      } else if (material == 6 || material == 7 || material == 8 || material == 13) {
        float stripe = lobe(reflected, vec3(-0.26, 0.87, 0.42), 13.0);
        float glint = max(softbox, max(panel, stripe * 0.77));
        if (material == 6 || material == 13) {
          float tint = material == 13 ? 0.041 : 0.012;
          alpha = tint + 0.17 * fresnel + 0.09 * glint;
          color = mix(vec3(0.80, 0.82, 0.82), vec3(1.0), glint);
        } else {
          alpha = baseColor.a + 0.24 * fresnel + 0.11 * glint;
          float dark = 0.47 + 0.26 * ambient;
          color = mix(vec3(dark), vec3(1.0, 1.0, 0.98), max(glint, fresnel));
        }
      } else if (material == 9) {
        float diffuse = max(0.0, dot(n, normalize(vec3(-0.42, -0.28, 1.0))));
        float glint = lobe(reflected, vec3(-0.27, 0.85, 0.43), 8.0);
        float grain = fract(sin(dot(floor(localPoint.xy * 9.0), vec2(12.9898, 78.233))) * 43758.5453) - 0.5;
        color = albedo * (0.47 + 0.42 * diffuse) + vec3(0.049 * glint + 0.060 * fresnel + grain * 0.024);
      } else if (material == 10) {
        float diffuse = max(0.0, dot(n, normalize(vec3(-0.40, -0.29, 1.0))));
        color = albedo * (0.81 + 0.16 * diffuse);
      } else if (material == 11 || material == 12) {
        vec2 edgeDistance = abs(uv * 2.0 - 1.0);
        float border = material == 11 ? max(edgeDistance.x, edgeDistance.y) : length(edgeDistance);
        alpha = baseColor.a * (1.0 - smoothstep(material == 11 ? 0.74 : 0.11, 1.0, border));
        color = vec3(0.12, 0.12, 0.10);
      } else {
        float gloss = 0.23 * softbox + 0.19 * panel + 0.31 * fresnel;
        color = albedo * (0.64 + ambient * 0.28) + vec3(gloss);
      }
      float contactBrightness = max(touchLightColor.r, max(touchLightColor.g, touchLightColor.b));
      vec3 contactHue = contactBrightness > 0.001 ? touchLightColor / contactBrightness : vec3(1.0);
      vec3 contactTint = mix(vec3(1.0), contactHue, 0.55);
      float receiver = selectionLightState.y * selectionLightState.z;
      if (receiver > 0.0 && (material == 6 || material == 7 || material == 8 ||
          material == 10 || material == 13)) {
        vec2 screenPoint = vec2(gl_FragCoord.x, selectionLightState.x - gl_FragCoord.y);
        float edge = min((selectionLightRegion.z - selectionLightRegion.y) * 0.13,
          max(2.0, selectionLightRegion.w * 0.22));
        float vertical = smoothstep(selectionLightRegion.y, selectionLightRegion.y + edge, screenPoint.y) *
          (1.0 - smoothstep(selectionLightRegion.z - edge, selectionLightRegion.z, screenPoint.y));
        float horizontal = (screenPoint.x - selectionLightRegion.x) / selectionLightRegion.w;
        float beam = exp(-2.0 * horizontal * horizontal) * vertical;
        vec3 primaryLightTint = mix(vec3(1.0, 0.963, 0.892), contactTint, touchLightRegion.w);
        float incidence = 0.72 + 0.28 * max(0.0, dot(n, normalize(vec3(-0.12, 0.65, 1.0))));
        color *= 1.0 - 0.09 * receiver;
        if (material == 10) {
          color += albedo * primaryLightTint * beam * receiver * incidence * 0.31;
        } else {
          color += primaryLightTint * beam * receiver * (0.12 + 0.21 * fresnel);
          alpha += beam * receiver * (0.035 + 0.075 * fresnel);
        }
      }
      if (touchLightRegion.w > 0.0 && (material == 6 || material == 7 || material == 8 ||
          material == 9 || material == 10 || material == 13)) {
        vec2 screenPoint = vec2(gl_FragCoord.x, selectionLightState.x - gl_FragCoord.y);
        vec2 contactDelta = (screenPoint - touchLightRegion.xy) / max(1.0, touchLightRegion.z);
        float contactBeam = exp(-2.0 * dot(contactDelta, contactDelta)) * touchLightRegion.w;
        if (material == 9 || material == 10) {
          vec3 litPaper = min(color + contactTint * 0.20, vec3(1.0)) *
            mix(vec3(1.0), contactTint, 0.06);
          color = mix(color, litPaper, contactBeam * (material == 10 ? 0.70 : 0.55));
        } else {
          vec3 litPlastic = color + contactTint * (0.14 + 0.18 * fresnel);
          color = mix(color, litPlastic, contactBeam * 0.66);
          alpha = min(1.0, alpha + contactBeam * (0.05 + 0.09 * fresnel));
        }
      }
      gl_FragColor = vec4(clamp(color, 0.0, 1.0), alpha * opacity);
    }
  `;

  const canvas = document.getElementById("viewport");
  const cameraDistance = 1000;
  const focus = 2.95;
  const textureLimit = 64;
  let gl;
  let renderer;
  let modelData;
  let latestScene;
  let animationFrame = 0;
  let renderedFrame = 0;
  let paused = false;
  let disposed = false;
  let contextLost = false;
  let error = null;
  let generation = 0;
  let textureSerial = 0;
  let lastInstances = [];
  let presented = {
    renderedRevision: -1, position: 0, selectedIndex: -1, selectedKey: null, touchLight: null, items: []
  };

  function notify(method, value) {
    const host = window.SongDailyCdHost;
    if (!host || typeof host[method] !== "function") return;
    try {
      if (value === undefined) host[method]();
      else host[method](value);
    } catch (_) {
      // A detached native host can finish releasing while a submitted frame completes.
    }
  }

  function fail(stage) {
    error = stage;
    notify("onError", stage);
  }

  function finite(value, fallback) {
    return Number.isFinite(value) ? value : fallback;
  }

  function clamp(value, minimum, maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  function drawLatestScene() {
    if (paused || disposed || contextLost || !renderer || !latestScene) return;
    if (animationFrame) cancelAnimationFrame(animationFrame);
    animationFrame = 0;
    try {
      renderer.render(visibleRackFrame(latestScene));
    } catch (_) {
      fail("draw");
    }
  }

  // A retained WebView can be resized after the native pose was calculated.
  // Keep the selected item in the actual target on that frame. Both the CD and
  // photo entrances wait for a real onPresented before advancing their clocks.
  function visibleRackFrame(scene) {
    if ((scene.displayShelf && !scene.photoCards) || !(scene.width > 0)) return scene;
    const hero = scene.items.find(item => item.key === scene.selectedKey);
    if (!hero || !(hero.x >= scene.width) || hero.extraction > 0) return scene;
    const shift = hero.x - scene.width * .84;
    return Object.assign({}, scene, {
      items: scene.items.map(item => Object.assign({}, item, {
        x: item.x - shift, rackSlotXPx: finite(item.rackSlotXPx, item.x) - shift
      })),
      selectionLight: scene.selectionLight && Object.assign({}, scene.selectionLight, {
        xPx: scene.selectionLight.xPx - shift
      })
    });
  }

  function requestDraw() {
    if (animationFrame || paused || disposed || contextLost || !renderer || !latestScene) return;
    animationFrame = requestAnimationFrame(function () {
      animationFrame = 0;
      drawLatestScene();
    });
  }

  function rotationMatrix(yaw, pitch, roll) {
    const a = Math.cos(yaw), b = Math.sin(yaw);
    const c = Math.cos(pitch), d = Math.sin(pitch);
    const e = Math.cos(roll), f = Math.sin(roll);
    return [
      e * a, f * a, -b, 0,
      e * b * d - f * c, f * b * d + e * c, a * d, 0,
      e * b * c + f * d, f * b * c - e * d, a * c, 0,
      0, 0, 0, 1
    ];
  }

  function place(parent, angle, translation) {
    const matrix = rotationMatrix(angle, 0, 0);
    matrix.splice(12, 3, translation[0], translation[1], translation[2]);
    return matrix.map(function (_, index) {
      const column = index - index % 4;
      const row = index % 4;
      return parent[row] * matrix[column] + parent[row + 4] * matrix[column + 1] +
        parent[row + 8] * matrix[column + 2] + parent[row + 12] * matrix[column + 3];
    });
  }

  function transformPoint(matrix, point) {
    return [
      matrix[0] * point[0] + matrix[4] * point[1] + matrix[8] * point[2] + matrix[12],
      matrix[1] * point[0] + matrix[5] * point[1] + matrix[9] * point[2] + matrix[13],
      matrix[2] * point[0] + matrix[6] * point[1] + matrix[10] * point[2] + matrix[14]
    ];
  }

  function projectPoint(matrix, point, width, height, fit) {
    const world = transformPoint(matrix, point);
    const distance = cameraDistance - world[2];
    if (distance <= 5) return null;
    const projected = [
      width * 0.5 + world[0] * focus * height * 0.5 / distance,
      height * 0.5 - world[1] * focus * height * 0.5 / distance
    ];
    return fit ? [
      width * 0.5 + fit.scale * (projected[0] - width * 0.5) + fit.offsetX,
      height * 0.5 + fit.scale * (projected[1] - height * 0.5) + fit.offsetY
    ] : projected;
  }

  function projectedHull(matrix, corners, width, height, fit) {
    const points = corners.map(function (point) { return projectPoint(matrix, point, width, height, fit); });
    const origin = transformPoint(matrix, corners[0]);
    const first = transformPoint(matrix, corners[1]).map(function (value, axis) { return value - origin[axis]; });
    const second = transformPoint(matrix, corners[2]).map(function (value, axis) { return value - origin[axis]; });
    return points.every(Boolean) ? {
      points: points, origin: origin, fit: fit,
      normal: [first[1] * second[2] - first[2] * second[1],
        first[2] * second[0] - first[0] * second[2], first[0] * second[1] - first[1] * second[0]],
      centerDepth: corners.reduce(function (sum, corner) { return sum + transformPoint(matrix, corner)[2]; }, 0) / corners.length
    } : null;
  }

  function boxHulls(matrix, minimum, maximum, width, height, fit) {
    const corners = boxCorners(minimum, maximum);
    return [[0, 1, 2, 3], [4, 7, 6, 5], [0, 3, 7, 4],
      [1, 5, 6, 2], [0, 4, 5, 1], [3, 2, 6, 7]].map(function (indices) {
      return projectedHull(matrix, indices.map(function (index) { return corners[index]; }), width, height, fit);
    }).filter(Boolean);
  }

  function insideHull(points, x, y) {
    let direction = 0;
    let area = 0;
    for (let index = 0; index < points.length; index++) {
      const first = points[index];
      const second = points[(index + 1) % points.length];
      const cross = (second[0] - first[0]) * (y - first[1]) - (second[1] - first[1]) * (x - first[0]);
      area += first[0] * second[1] - second[0] * first[1];
      if (Math.abs(cross) < 0.001) continue;
      const nextDirection = Math.sign(cross);
      if (direction && nextDirection !== direction) return false;
      direction = nextDirection;
    }
    return Math.abs(area) > 1;
  }

  function hitDepth(hull, x, y, width, height) {
    if (!hull || !insideHull(hull.points, x, y)) return -Infinity;
    if (hull.fit) {
      x = width * 0.5 + (x - width * 0.5 - hull.fit.offsetX) / hull.fit.scale;
      y = height * 0.5 + (y - height * 0.5 - hull.fit.offsetY) / hull.fit.scale;
    }
    const rayX = (x * 2 / width - 1) * width / height / focus;
    const rayY = (1 - y * 2 / height) / focus;
    const normal = hull.normal;
    const denominator = rayX * normal[0] + rayY * normal[1] - normal[2];
    if (Math.abs(denominator) < 0.000001) return -Infinity;
    const origin = hull.origin;
    const distance = (origin[0] * normal[0] + origin[1] * normal[1] +
      (origin[2] - cameraDistance) * normal[2]) / denominator;
    return distance > 0 ? cameraDistance - distance : -Infinity;
  }

  function pick(x, y) {
    if (!Number.isFinite(x) || !Number.isFinite(y) || paused || contextLost || disposed) return null;
    if (presented.photoCards) {
      // Hit test the frontmost *presented* surface, even if another scene is queued.
      for (let i = lastInstances.length - 1; i >= 0; i--) {
        const it = lastInstances[i];
        if (it.seal > .48 && Math.hypot(x - it.center[0], y - it.center[1]) <= it.hitRadius) {
          return "@inlay:" + it.item.key;
        }
        if (insideHull(it.corners, x, y)) return it.item.key;
      }
      return null;
    }
    let nearestKey = null;
    let nearestDepth = -Infinity;
    for (const instance of lastInstances) {
      for (const hull of instanceHulls(instance)) {
        const depth = hitDepth(hull, x, y, canvas.width, canvas.height);
        if (depth > nearestDepth) {
          nearestDepth = depth;
          nearestKey = instance.item.key;
        }
      }
    }
    return nearestKey;
  }

  function instanceHulls(instance) {
    if (!instance.hulls) {
      instance.hulls = boxHulls(instance.matrices.base, [-71, -62.5, -5.2], [71, 62.5, 3.84],
        instance.viewportWidth, instance.viewportHeight, instance.fit)
        .concat(boxHulls(instance.matrices.lid, [-1.1, -62.5, -1.13], [140.85, 62.5, 4.5],
          instance.viewportWidth, instance.viewportHeight, instance.fit));
    }
    return instance.hulls;
  }

  function boxCorners(minimum, maximum) {
    return [
      [minimum[0], minimum[1], minimum[2]], [maximum[0], minimum[1], minimum[2]],
      [maximum[0], maximum[1], minimum[2]], [minimum[0], maximum[1], minimum[2]],
      [minimum[0], minimum[1], maximum[2]], [maximum[0], minimum[1], maximum[2]],
      [maximum[0], maximum[1], maximum[2]], [minimum[0], maximum[1], maximum[2]]
    ];
  }

  function pointBounds(points) {
    return {
      left: Math.min.apply(null, points.map(function (point) { return point[0]; })),
      top: Math.min.apply(null, points.map(function (point) { return point[1]; })),
      right: Math.max.apply(null, points.map(function (point) { return point[0]; })),
      bottom: Math.max.apply(null, points.map(function (point) { return point[1]; }))
    };
  }

  function readModel(bytes) {
    const header = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    if (header.byteLength < 28 || header.getUint32(0, true) !== 0x46546c67 ||
        header.getUint32(4, true) !== 2 || header.getUint32(8, true) !== bytes.byteLength) {
      throw new Error("model_header");
    }
    const jsonLength = header.getUint32(12, true);
    const binaryStart = 28 + jsonLength;
    if (binaryStart > bytes.byteLength || header.getUint32(16, true) !== 0x4e4f534a ||
        header.getUint32(24 + jsonLength, true) !== 0x004e4942) throw new Error("model_chunks");
    return {
      model: JSON.parse(new TextDecoder().decode(bytes.subarray(20, 20 + jsonLength))),
      bytes: bytes,
      binaryStart: binaryStart
    };
  }

  function makeProgram(vertexText = vertexSource, fragmentText = fragmentSource) {
    function compile(type, source) {
      const shader = gl.createShader(type);
      gl.shaderSource(shader, source);
      gl.compileShader(shader);
      if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) throw new Error("shader_compile");
      return shader;
    }
    const program = gl.createProgram();
    const vertex = compile(gl.VERTEX_SHADER, vertexText);
    const derivatives = gl.getExtension("OES_standard_derivatives");
    const prefix = derivatives ? "#extension GL_OES_standard_derivatives : enable\n#define FILTER_TRACKS\n" : "";
    const fragment = compile(gl.FRAGMENT_SHADER, prefix + fragmentText);
    gl.attachShader(program, vertex);
    gl.attachShader(program, fragment);
    gl.linkProgram(program);
    gl.deleteShader(vertex);
    gl.deleteShader(fragment);
    if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw new Error("shader_link");
    return program;
  }

  // 3:4 photographic prints. All surfaces, including the inlaid transport, live in
  // the same camera space. Native owns animation progress, playback and gestures.
  function createPhotoPass(uploadTexture) {
    const vertex = `
      attribute vec3 shape;
      attribute vec3 normal;
      uniform vec2 screen;
      uniform vec4 pose;
      uniform mat3 axes;
      uniform float pass;
      varying vec3 n;
      varying vec2 uv;
      void main(){
        n = axes * normal;
        uv = vec2(shape.x + .5, shape.y * .75 + .5);
        vec3 local=shape;
        if (pass < 0.) {
          local=vec3(shape.xy*vec2(.71,.92),0.);
          uv=local.xy;
        }
        vec3 v = axes * local * pose.z;
        float q = 1. - v.z / pose.w;
        vec2 p = pose.xy * q + v.xy;
        gl_Position = vec4((2.*p / screen - q)*vec2(1.,-1.), -v.z/pose.w, q);
      }`;
    const fragment = `
      precision highp float;
      uniform vec2 screen;
      uniform vec4 pose, states, light, finish;
      uniform vec3 tint;
      uniform sampler2D art, labelMap, tailMap, playMap, pauseMap;
      uniform float glyphsReady;
      uniform vec2 marquee;
      uniform float pass, unit, clockTime;
      uniform vec2 coating;
      uniform vec3 paperLight[4], rimLight;
      varying vec3 n;
      varying vec2 uv;
      float bell(float x){ return exp(-x*x); }
      float grain(vec2 p){
        vec3 v=fract(vec3(p.xyx)*.1031);
        v+=dot(v,v.yzx+33.33);
        return fract((v.x+v.y)*v.z)-.5;
      }
      float edgeAt(vec2 p, vec2 size, float radius){
        vec2 d=abs(p)-size+radius;
        return radius-length(max(d,0.))-min(max(d.x,d.y),0.);
      }
      void main(){
        // Both shadow and fibre texture travel with the print, not with the viewport.
        if(pass < 0.){
          float h=finish.y;
          float offset=.027+.033*h;
          float edge=edgeAt(uv-vec2(0.,offset),vec2(.477,.642),.035);
          float soft=1.-smoothstep(-.138-.028*h,.082,-edge);
          float contact=edgeAt(uv-vec2(0.,.014),vec2(.495,.66),.019);
          float alpha=.29*soft+.23*smoothstep(-.032,.012,contact);
          gl_FragColor=vec4(.049,.044,.032,alpha*finish.x);
          return;
        }
        vec2 paper=vec2(uv.x,uv.y*1.33333333);
        vec2 rel=paper-vec2(.5,.66666667);
        float edge=edgeAt(rel,vec2(.5,.66666667),.015);
        float px=.72/max(1.,pose.z);
        vec3 N=normalize(n);
        float live=states.x, waiting=states.y, seal=states.z;
        float pulse=.5+.5*sin(clockTime*1.58);
        float play=states.w;
        float highlight=bell((.805*uv.x+.44*uv.y-light.z)*6.7);
        float fiber=grain(floor(paper*833.))*.037+grain(floor(paper*1531.))*.019;
        vec3 sheet=mix(vec3(1.,.994,.97),vec3(.956,.936,.894),.63*uv.y+.37*uv.x);
        vec3 base=sheet+fiber;
        float inset=edgeAt(paper-vec2(.5),vec2(.46666667),.004);
        float foil=coating.x;
        // Reflected light falls only on the surrounding matte stock. White
        // uniforms are neutral when the actual cover has not arrived.
        if(foil<1. && inset<px){
          vec2 f=smoothstep(vec2(.05),vec2(.95),paper);
          vec3 bounce=mix(mix(paperLight[0],paperLight[1],f.x),
                          mix(paperLight[2],paperLight[3],f.x),f.y);
          float spill=.086+.29*exp(9.*min(inset,0.));
          base-=spill*(1.-bounce);
        }
        vec3 spectral=vec3(0.);
        float gloss=0., glint=0., travel=0.;
        if(foil>.001){
          // The diffraction field is fixed to the print. It moves only with the
          // actual view angle, even when the finger reverses at a card handoff.
          float tilt=coating.y;
          float axis=rel.x+(.36+.085*clamp(tilt,-1.,1.))*rel.y;
          float drift=rimLight.z*(.096*sin(clockTime*.698)+.022*sin(clockTime*1.396));
          float view=axis+tilt+.064*rel.y*rel.y+.028*rel.x*rel.y+drift;
          float band=1.17*(fract((view-.035)/1.17+.5)-.5);
          float aqua=bell((band+.15)*7.2);
          float violet=bell((band-.083)*8.6);
          float gold=bell((band-.318)*6.7);
          spectral=vec3(.91,.858,.814)+aqua*vec3(-.55,.12,.135)
              +violet*vec3(-.20,-.32,.21)+gold*vec3(.10,.008,-.313);
          // A narrow specular ribbon and its faint diffracted image. The etched
          // lines stay anchored in paper space and fade below the sampling limit.
          float ruling=sin(436.*(rel.x+.302*rel.y+.085*rel.y*rel.y));
          float grooves=(1.-smoothstep(.002,.004,px))*ruling;
          float lobe=bell(band*5.25);
          glint=bell((band+.013)*32.)+.34*bell((band+.074)*102.);
          gloss=.035+.15*aqua+.165*violet+.062*gold+.064*lobe;
          gloss*=1.+.095*grooves+fiber*3.;
          travel=bell((.805*uv.x+.44*uv.y+.24-1.74*foil)*6.5)*sin(foil*3.14159265);
          vec3 film=mix(vec3(.97,.957,.947),spectral,.51)
                    +.19*glint+.057*lobe+grooves*(.008+.012*lobe)+fiber*1.33;
          // Keep the fine champagne metal edge distinct from the foil stock.
          float cut=.5+.5*cos(17.*view+.7);
          vec3 metal=mix(vec3(.57,.361,.222),vec3(1.,.946,.764),cut);
          metal+=.28*bell((edge-.010)*460.)+.28*glint;
          float rim=1.-smoothstep(.008,.020,edge);
          float pin=bell((edge-.021)*620.);
          base=mix(base,mix(film,metal,rim+.79*pin)+.14*travel,foil);
          if(rimLight.z>0. && edge<.034){
            // The glint follows the rolled edge, never the centre of the photograph.
            vec2 d=rel-rimLight.xy;
            float corona=exp(-dot(d,d)*26.);
            float spark=exp(-dot(d,d)*220.);
            base+=foil*rimLight.z*vec3(1.,.965,.88)*(1.-smoothstep(.016,.034,edge))*
                  (.21*corona+.54*spark+.16*pin*corona);
          }
        }
        if(inset>-2.*px){
          vec2 cover=(paper-vec2(.03333333))/.93333333;
          vec3 pigment=texture2D(art,clamp(cover,0.,1.)).rgb;
          pigment=mix(pigment,vec3(1.,.975,.92),.011)+fiber*.42;
          base=mix(base,pigment,smoothstep(-px,px,inset)*light.w);
          base-=vec3(.108,.115,.125)*bell(inset*435.);
          vec3 printInk=base;
          if(foil>.001){
            // A face-on print catches the diffraction only at the lip. Use
            // the same signed pose as the ribbon, with no second easing clock.
            float tilt=smoothstep(0.,.26,abs(coating.y));
            float reflectance=mix(.38*(1.-smoothstep(0.,.04,inset)),1.,tilt);
            vec3 lightInk=mix(printInk,spectral,gloss*(.84+.30*dot(printInk,vec3(.299,.587,.114))));
            lightInk+=glint*.151*(1.-.48*printInk);
            vec3 coated=mix(printInk,lightInk,reflectance);
            coated=mix(coated,vec3(1.,.85,.64),.87*bell(inset*500.));
            base=mix(base,coated,foil)+travel*.165*vec3(1.,.94,.85)*(1.-.55*printInk);
          }
        } else if(paper.y>.96666667){
          vec4 ink=texture2D(labelMap,vec2(uv.x,(paper.y-.96666667)/.36666667));
          // The credit, seal and first line stay printed. Only the overlong second line moves.
          vec2 line=paper*300.-vec2(17.,341.);
          if(marquee.x>0. && line.x>=0. && line.x<195. && line.y>0. && line.y<24.){
            float u=fract((line.x+marquee.y)/marquee.x);
            ink=texture2D(tailMap,vec2(u,line.y/24.));
            ink.a*=smoothstep(0.,5.,195.-line.x)*smoothstep(0.,min(4.,marquee.y)+.01,line.x);
          }
          if(paper.y<1.058){
            float gild=bell((uv.x-.5-.63*sin(clockTime*1.24))*7.5);
            ink.rgb+=vec3(.26,.19,.085)*highlight+vec3(.49,.36,.16)*gild*live;
            ink.a=mix(ink.a,min(1.,ink.a*1.85),gild*live);
            if(foil>.001){
              // Clear a hairline-width opening in the rule for a stamped gold star.
              vec2 q=abs(paper*300.-vec2(158.,308.4));
              ink.a*=1.-foil*(1.-smoothstep(12.5,13.5,q.x));
              vec2 a=q/vec2(5.,6.6);
              float d=a.x+a.y+3.6*a.x*a.y;
              float side=abs(q.x-9.)/1.46+q.y/1.95;
              float star=1.-smoothstep(.83,1.17,min(d,side));
              vec3 stamp=mix(vec3(.56,.267,.115),vec3(.94,.69,.31),
                             bell((paper.y*300.-308.+.38*(paper.x*300.-158.))*.43));
              base=mix(base,stamp+gild*live*.21,star*foil*finish.z);
            }
          }
          base=mix(base,ink.rgb,ink.a*finish.z);
        }
        // A shallow relief in the same fibre stock. The larger native hit area stays unchanged.
        vec2 key=paper-vec2(.86,1.19);
        float r=length(key);
        if(seal>.001 && r<.112){
          float change=4.*play*(1.-play);
          float press=clamp(finish.w+.24*change,0.,1.);
          vec2 z=key*(1.+.060*press);
          r=length(z);
          float ang=atan(z.y,z.x+.00001);
          float radius=.071667;
          float lamp=dot(z,vec2(-.57,-.82));
          float lit=clamp(.5+.5*lamp/max(r,.001),0.,1.);
          float d=length(z-vec2(.004,.0065)*(1.-.82*press))-radius;
          float shade=.155*bell(max(d,0.)*67.)+.105*bell(max(d,0.)*185.);
          vec3 surround=base-vec3(.91,.94,.98)*shade*(1.-.66*press);
          surround+=vec3(.11,.105,.09)*lit*bell((r-radius-.003)*285.);
          vec3 disk=mix(vec3(.865,.808,.764),vec3(1.,.991,.965),clamp(.57+lamp*7.8,0.,1.));
          disk+=fiber*.42+.027*highlight-.055*press;
          disk+=.053*lit*bell((r-radius+.009)*155.);
          disk+=vec3(.091,.088,.077)*(1.-lit)*bell((r-radius+.005)*350.);
          vec3 edgeInk=mix(vec3(.785,.693,.586),vec3(1.,1.,.984),lit);
          float gleam=pow(.5+.5*cos(ang+clockTime*1.43),12.);
          edgeInk+=vec3(.32,.27,.18)*(gleam*live+.4*change);
          disk=mix(disk,edgeInk,smoothstep(radius-.002-px,radius-.002+px,r));
          float icon;
          vec3 inkColor=vec3(.145,.235,.220);
          if(glyphsReady>.5) {
            // Register each half of the Soft Liquid triangle to its matching pause stroke.
            // Stretch the tip up as the split opens, keeping the two outer edges aligned.
            // At rest these maps reduce to the original unmodified artwork coordinates.
            vec2 q=z-vec2(.00045,.001);
            float side=q.x<0.?-1.:1.;
            float startWidth=side<0.?.024:.0329;
            float endWidth=side<0.?.024:.02354;
            float slot=side<0.?.00593:.00524;
            float gap=slot*smoothstep(.14,.93,play);
            float u=(abs(q.x)-gap)/(mix(startWidth,endWidth,play)-gap);
            float fromX=side*startWidth*u;
            float toX=side*mix(slot,endWidth,u);
            // The original triangle has a rounded tip and both strokes have rounded ends.
            float x=clamp(u,0.,1.), cap=4.*x*(1.-x), x4=x*x*x*x;
            float fromH=side<0.?.02845+.005*cap-.003*x4
              :max(.004,.02845-.0213*x-.004*x4*x4*x4);
            float toH=.020+.009*sqrt(cap);
            float y=q.y/mix(fromH,toH,play);
            vec2 uvPlay=.5+vec2(fromX-.00435,y*fromH)/.077;
            vec2 uvPause=.5+vec2(toX,y*toH)/.067;
            vec4 start=texture2D(playMap,clamp(uvPlay,0.,1.));
            vec4 stop=texture2D(pauseMap,clamp(uvPause,0.,1.));
            float blend=smoothstep(0.,1.,play);
            float weight=mix(start.a,stop.a,blend);
            icon=weight*smoothstep(gap-2.*px,gap,abs(q.x));
            vec3 pearl=mix(start.rgb*start.a,stop.rgb*stop.a,blend)/max(.001,weight);
            float lightness=dot(pearl,vec3(.30,.59,.11));
            inkColor=vec3(.085,.159,.157)+vec3(.33,.347,.354)*smoothstep(.76,1.,lightness);
            inkColor+=.09*bell((q.y+.017)*85.)*smoothstep(.83,.98,lightness);
          } else {
            // Round all three corners before separating the two strokes.
            vec2 v=vec2(abs(z.y)-.025,z.x-.002+.025/1.73205);
            if(v.x+1.73205*v.y>0.)v=.5*vec2(v.x-1.73205*v.y,-1.73205*v.x-v.y);
            v.x-=clamp(v.x,-.05,0.);
            float triangle=-length(v)*sign(v.y)-.0055;
            float bars=length(vec2(abs(z.x)-.0125,max(0.,abs(z.y)-.018)))-.0065;
            float gap=.006*play-.003*(1.-play)-abs(z.x);
            icon=1.-smoothstep(-px,px,max(gap,mix(triangle,bars,play)));
          }
          // A pending request keeps its glyph. The fine ring recedes when audio starts.
          float ring=bell((r-.051)*395.)*(.58+.42*cos(ang-clockTime*6.));
          disk=mix(disk,vec3(.145,.235,.220),ring*waiting*.86);
          disk=mix(disk,inkColor,icon*(1.-.35*waiting));
          base=mix(base,mix(disk,surround,smoothstep(radius-px,radius+px,r)),seal);
        }
        float shine=.008+.115*finish.y+.062*light.y+.046*live*(.35+.65*pulse);
        base+=highlight*shine+(.009*live*pulse+.008*light.y)*tint;
        if(edge<.016){
          float bevel=1.-smoothstep(.001,.007,edge);
          float side=clamp(.54-.32*N.x-.54*N.y,0.,1.);
          base=mix(base,mix(vec3(.627,.584,.498),vec3(1.,.99,.94),side),bevel);
          base+=.043*bell((edge-.004)*530.);
        }
        gl_FragColor=vec4(base*light.x,finish.x);
      }`;
    const program = makeProgram(vertex, fragment);
    const locations = {};
    locations.paperLight=gl.getUniformLocation(program,"paperLight[0]");
    locations.rimLight=gl.getUniformLocation(program,"rimLight");
    for (const name of ["screen","pose","axes","states","light","finish","coating","tint","clockTime","unit","art","labelMap","tailMap","playMap","pauseMap","glyphsReady","marquee","pass"]) {
      locations[name] = gl.getUniformLocation(program, name);
    }
    const attributes = ["shape","normal"].map(name => gl.getAttribLocation(program,name));
    // Front, rolled edge and wall share one mesh. Separate depth bands preserve fan ordering.
    const vertices = [-1,-1,0,0,0,1, 3,-1,0,0,0,1, -1,3,0,0,0,1];
    function ring(inset, z, angle){
      const points = [];
      for(let j=0;j<4;j++) for(let i=0;i<=6;i++){
        const t=(j-1+i/6)*Math.PI/2, c=Math.cos(t), s=Math.sin(t);
        points.push([(j<2?1:-1)*.485+c*(.015-inset),
          (j===0||j===3?-1:1)*(.66666667-.015)+s*(.015-inset),
          z,c*Math.sin(angle),s*Math.sin(angle),Math.cos(angle)]);
      }
      return points;
    }
    const rings = [ring(.006,.0095,0),ring(.0015,.008,.88),ring(0,.005,1.47),ring(0,-.006,1.57),ring(.004,-.009,2.65)];
    for(let i=0;i<rings[0].length;i++){
      const j=(i+1)%rings[0].length;
      vertices.push(0,0,.0095,0,0,1,...rings[0][i],...rings[0][j]);
      for(let k=1;k<rings.length;k++){
        const a=rings[k-1], b=rings[k];
        vertices.push(...a[i],...b[i],...b[j],...a[i],...b[j],...a[j]);
      }
    }
    const buffer=gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER,buffer);
    gl.bufferData(gl.ARRAY_BUFFER,new Float32Array(vertices),gl.STATIC_DRAW);
    // Only the small caption strip is typeset here. Album pixels stay in the native cover cache.
    const labels=new Map(), paper=document.createElement("canvas");
    paper.width=1024;paper.height=376;
    const ctx=paper.getContext("2d");
    const strip=document.createElement("canvas");
    const maxStrip=Math.min(8192,gl.getParameter(gl.MAX_TEXTURE_SIZE));
    const segmenter=typeof Intl.Segmenter==="function" ? new Intl.Segmenter(undefined,{granularity:"grapheme"}) : null;
    function disposeLabel(label){
      gl.deleteTexture(label.texture);
      if(label.tail)gl.deleteTexture(label.tail);
    }
    const stamp=new Image();
    stamp.onload=requestDraw;
    stamp.src="pinecone.png";
    const sourceIcons=new Map();
    function localImage(path){
      if(!sourceIcons.has(path)){
        const image=new Image();
        image.onload=requestDraw;
        image.src=path;
        sourceIcons.set(path,image);
      }
      const image=sourceIcons.get(path);
      return image.complete && image.naturalWidth>0 ? image : null;
    }
    let playGlyph=null,pauseGlyph=null;
    localImage("play.webp");
    localImage("pause.webp");
    function label(item, motion){
      const logo=stamp.complete && stamp.naturalWidth>0;
      const markPath=/^mark\/[a-z_]+\.png$/.test(item.sourceMark) ? item.sourceMark : "";
      const mark=markPath && localImage(markPath);
      const id=JSON.stringify([item.key,item.index,item.name,item.artist,item.seconds,item.vip,item.locked,markPath,!!mark,logo,motion]);
      const hit=labels.get(id);
      if(hit){labels.delete(id);labels.set(id,hit);return hit;}
      ctx.setTransform(1,0,0,1,0,0);
      ctx.clearRect(0,0,paper.width,paper.height);
      // Work in the reference print's 300-unit design coordinates.
      ctx.scale(paper.width/300,paper.height/110);
      ctx.translate(0,-290);
      if(logo){
        ctx.drawImage(stamp,16,301,15,15);
        const foil=ctx.createLinearGradient(17,304,32,313);
        foil.addColorStop(0,"#784a20");foil.addColorStop(.53,"#dbb268");foil.addColorStop(1,"#805020");
        ctx.globalCompositeOperation="source-in";
        ctx.fillStyle=foil;ctx.fillRect(15,299,19,19);
        ctx.globalCompositeOperation="source-over";
      }
      ctx.textAlign="left";
      ctx.fillStyle="#866337";ctx.font="bold 8.8px sans-serif";
      let pos=logo?38:17;
      for(const letter of "SONG"){
        ctx.fillText(letter,pos,311.7);pos+=ctx.measureText(letter).width+2.1;
      }
      const number="No "+String(item.index+1).padStart(2,"0");
      ctx.font="10.4px serif";
      const right=282-ctx.measureText(number).width;
      ctx.fillText(number,right,312);
      ctx.fillStyle="rgba(165,120,57,.58)";
      ctx.fillRect(pos+8,308.1,right-pos-18,.62);
      function clean(v){return String(v||"").slice(0,240).replace(/\s+/g," ").trim();}
      function length(v){return ctx.measureText(v).width;}
      function trim(v,max){
        if(length(v)<=max)return v;
        const chars=Array.from(v);
        let lo=0,hi=chars.length;
        while(hi-lo>1){
          const mid=(lo+hi)>>1;
          if(length(chars.slice(0,mid).join("")+"…")<=max)lo=mid;else hi=mid;
        }
        return chars.slice(0,lo).join("")+"…";
      }
      const name=String(item.name||"").replace(/\s+/g," ").trim();
      let tail=null, period=0;
      const limit=195;
      ctx.fillStyle="#1c2624";
      ctx.font="25px serif";
      const fitted=Math.min(25,25*limit/Math.max(1,length(name)) * 1.075);
      if(fitted>=19.6){
        ctx.font=fitted+"px serif";
        ctx.fillText(name,17,350,limit);
      }else{
        // Try whole words at readable sizes before interrupting a word or scrolling.
        const chars=segmenter ? Array.from(segmenter.segment(name),s=>s.segment) : Array.from(name);
        let first,second,overflow=false;
        for(let size=20;size>=17;size--){
          ctx.font=size+"px serif";
          let best=Infinity;
          const total=length(name);
          for(let j=1;j<chars.length;j++){
            const left=chars.slice(0,j).join("").trim(), w=length(left);
            if(w>limit)break;
            const join=/[A-Za-z0-9]/.test(chars[j-1]) && /[A-Za-z0-9]/.test(chars[j]);
            if(join && size>17)continue;
            const right=chars.slice(j).join("").trim();
            const rest=total>limit*2.2 ? total-w : length(right);
            if(rest>limit && size>17)continue;
            const cost=Math.abs(rest-w)+(join?500:0)+(rest>limit?1000:0);
            if(cost<best){best=cost;first=left;second=right;}
          }
          if(first){overflow=length(second)>limit;break;}
        }
        if(overflow && !motion){
          // Without movement, use the full height of the title area for three or four lines.
          const rows=length(name)*14/17<limit*3 ? 3 : 4;
          const step=46/rows;
          ctx.font=(step-1)+"px serif";
          for(let row=0;row<rows && chars.length;row++){
            const remaining=rows-row;
            let end=chars.length;
            if(remaining>1){
              const goal=length(chars.join(""))/remaining;
              let best=Infinity;
              for(let j=1;j<chars.length;j++){
                const w=length(chars.slice(0,j).join(""));
                const cut=/[A-Za-z0-9]/.test(chars[j-1]) && /[A-Za-z0-9]/.test(chars[j]);
                const cost=Math.abs(w-goal)+(cut?24:0);
                if(cost<best){best=cost;end=j;}
                if(w>goal+25)break;
              }
            }
            ctx.fillText(chars.splice(0,end).join("").trim(),17,316+step*(row+1),limit);
          }
        }else{
          ctx.fillText(first,17,337,limit);
          if(!overflow)ctx.fillText(second,17,358,limit);
          else{
            // Upload once, then scroll in texture space without repainting the caption.
            period=Math.ceil(length(second))+32;
            strip.width=Math.min(maxStrip,Math.ceil(period*paper.width/300));
            strip.height=82;
            const pen=strip.getContext("2d");
            pen.scale(strip.width/period,strip.height/24);
            pen.font=ctx.font;pen.fillStyle=ctx.fillStyle;
            pen.fillText(second,0,17);
            tail=uploadTexture(strip);
          }
        }
      }
      ctx.fillStyle="#666861";ctx.font="13px sans-serif";
      const time=item.seconds>0?"  ·  "+Math.floor(item.seconds/60)+":"+("0"+(item.seconds%60)).slice(-2):"";
      const available=limit-length(time)-(item.vip?30:0)-(item.locked?16:0)-(markPath?21:0);
      const line=trim(clean(item.artist),available)+time;
      const baseline=fitted>=19.6?374:381;
      ctx.fillText(line,17,baseline);
      let x=17+length(line)+6;
      if(markPath){
        if(mark)ctx.drawImage(mark,x,baseline-12.5,15,15);
        x+=21;
      }
      if(item.vip){
        ctx.lineWidth=.68;ctx.strokeStyle="#c6a879";ctx.fillStyle="#925e30";
        ctx.strokeRect(x,baseline-10.2,21.5,11.8);
        ctx.font="bold 8.2px sans-serif";ctx.fillText("VIP",x+4,baseline-1.4);
        x+=28;
      }
      if(item.locked){
        ctx.fillStyle="#766851";ctx.strokeStyle="#766851";ctx.lineWidth=1.3;
        ctx.beginPath();ctx.arc(x+5,baseline-7,3,Math.PI,Math.PI*2);ctx.stroke();
        ctx.fillRect(x,baseline-7,10,7);
      }
      const caption={texture:uploadTexture(paper),tail,period};
      labels.set(id,caption);
      if(labels.size>18){const oldest=labels.keys().next().value;disposeLabel(labels.get(oldest));labels.delete(oldest);}
      return caption;
    }

    // A critically damped response keeps both value and velocity on a quick play/pause reversal.
    function respond(state,target,rate,dt){
      const delta=state.value-target, v=state.speed+rate*delta, decay=Math.exp(-rate*dt);
      state.value=target+(delta+v*dt)*decay;
      state.speed=(state.speed-rate*v*dt)*decay;
      if(Math.abs(state.value-target)<.001 && Math.abs(state.speed)<.018){
        state.value=target;state.speed=0;
      }
      return state.value;
    }
    // Reduce the already decoded image once. Four bright, local samples keep
    // neighbouring covers independent and avoid reading any pixels during a swipe.
    const neutral=new Float32Array(12).fill(1);
    const probe=document.createElement("canvas");
    probe.width=probe.height=16;
    const sampler=probe.getContext("2d",{willReadFrequently:true});
    function samplePaperLight(image){
      if(!sampler)return neutral;
      sampler.clearRect(0,0,16,16);
      sampler.imageSmoothingQuality="high";
      sampler.drawImage(image,0,0,16,16);
      const data=sampler.getImageData(0,0,16,16).data;
      const light=new Float32Array(12);
      for(let q=0;q<4;q++){
        let r=0,g=0,b=0,weight=0;
        for(let y=0;y<11;y++)for(let x=0;x<12;x++){
          const i=4*((q&1?15-x:x)+16*(q&2?15-y:y));
          const red=data[i]/255,green=data[i+1]/255,blue=data[i+2]/255;
          const value=Math.max(red,green,blue);
          const chroma=value-Math.min(red,green,blue);
          const w=data[i+3]*(.25+value)*(1.+3.*chroma)*(12-x)*(11-y);
          r+=w*red;g+=w*green;b+=w*blue;weight+=w;
        }
        const peak=Math.max(r,g,b);
        const scale=1.38/Math.max(peak,.21*weight,1);
        const white=.92+.08*peak/Math.max(weight,1);
        for(const [i,c] of [r,g,b].entries())light[q*3+i]=Math.max(.12,white-(peak-c)*scale);
      }
      return light;
    }
    let transport=null, reading=null;
    const blank={texture:null,tail:null,period:0};
    function draw(scene, width, height, records, fallback) {
      const unit=scene.unit || 1, camera=width*(1450/390);
      const time=scene.motion ? performance.now()*.001 : 0;
      const lift=clamp(finite(scene.paperLift,scene.showcase||0),0,1);
      const selected=scene.items.find(item=>item.key===scene.selectedKey);
      const target=selected && selected.playing ? 1 : 0;
      const pending=!!(selected && selected.connecting && !target);
      if(!transport || transport.key!==scene.selectedKey || !scene.motion){
        transport={key:scene.selectedKey,at:time,target,icon:{value:target,speed:0},paper:{value:target,speed:0},
          waitAt:null,ring:{value:pending && !scene.motion?1:0,speed:0}};
      }
      const dt=Math.max(0,time-transport.at);
      transport.at=time;
      // Integrate the interval before the event against the previous target, even after a long idle.
      const icon=respond(transport.icon,transport.target,16,dt);
      const breath=respond(transport.paper,transport.target,10,dt);
      // Do not flash a spinner for an already buffered track. Advance against the
      // preceding state so a long idle never consumes the beginning of a transition.
      const waitAt=transport.waitAt;
      const show=waitAt!==null && time>=waitAt;
      const ring=scene.motion ? respond(transport.ring,show?1:0,show?23:32,
        show?Math.min(dt,time-waitAt):dt) : transport.ring.value;
      transport.waitAt=pending ? (waitAt===null ? time+.105 : waitAt) : null;
      transport.target=target;
      const instances=[];
      for(const item of scene.items){
        const w=item.width;
        if(w<1 || item.x < -.76*w || item.x > width+.76*w)continue;
        const distance=Math.abs(item.index-scene.position);
        if(distance>=2.83)continue;
        const f=clamp((.50-distance)/.36,0,1);
        const seal=item.key===scene.selectedKey ? f*f*(3-2*f):0;
        const live=scene.motion ? seal*breath : 0;
        const sway=lift*live;
        const centerY=item.y-w*sway*(.0048+.0038*Math.sin(time*1.58));
        const yaw=(item.yaw+.61*sway*Math.sin(time*1.24))*Math.PI/180;
        const pitch=(item.pitch-.38*sway*Math.cos(time*1.58))*Math.PI/180;
        const roll=item.roll*Math.PI/180;
        const c=Math.cos(yaw),s=Math.sin(yaw),a=Math.cos(pitch),b=Math.sin(pitch);
        const r=Math.cos(roll),t=Math.sin(roll);
        const m=[r*c,t*c,-s,r*s*b-t*a,t*s*b+r*a,c*b,r*s*a+t*b,t*s*a-r*b,c*a];
        function point(x,y){
          const z=.0095;
          const k=w/(1.-(m[2]*x+m[5]*y+m[8]*z)*w/camera);
          return [item.x+k*(m[0]*x+m[3]*y+m[6]*z), centerY+k*(m[1]*x+m[4]*y+m[7]*z)];
        }
        const corners=[point(-.5,-2/3),point(.5,-2/3),point(.5,2/3),point(-.5,2/3)];
        const bounds=pointBounds(corners);
        if(bounds.right<0 || bounds.left>width)continue;
        const cover=records.get(item.key);
        instances.push({item, centerY, corners, bounds, axes:m, live, seal, distance, center:point(.36,.52333333),
          hitRadius:Math.max(27*unit,w*.115), cover:cover && cover.ready ? cover:fallback});
      }
      instances.sort((a,b)=>a.item.depth-b.item.depth);
      const focus=instances.find(it=>it.item.key===scene.selectedKey);
      if(!focus)return instances;
      const turn=Math.sin(lift*Math.PI);
      gl.useProgram(program);
      gl.activeTexture(gl.TEXTURE0);
      gl.bindBuffer(gl.ARRAY_BUFFER,buffer);
      attributes.forEach((at,i)=>{
        gl.enableVertexAttribArray(at);
        gl.vertexAttribPointer(at,3,gl.FLOAT,false,24,i*12);
      });
      gl.uniform2f(locations.screen,width,height);
      gl.uniform1f(locations.unit,unit);

      gl.uniform3fv(locations.tint,scene.accent);
      gl.uniform1f(locations.clockTime,time);

      gl.uniform1i(locations.art,0);
      gl.uniform1i(locations.labelMap,1);
      gl.uniform1i(locations.tailMap,2);
      if(!playGlyph && localImage("play.webp"))playGlyph=uploadTexture(localImage("play.webp"));
      if(!pauseGlyph && localImage("pause.webp"))pauseGlyph=uploadTexture(localImage("pause.webp"));
      gl.uniform1f(locations.glyphsReady,playGlyph && pauseGlyph ? 1:0);
      gl.uniform1i(locations.playMap,3);
      gl.uniform1i(locations.pauseMap,4);
      gl.activeTexture(gl.TEXTURE3);
      gl.bindTexture(gl.TEXTURE_2D,playGlyph||fallback.texture);
      gl.activeTexture(gl.TEXTURE4);
      gl.bindTexture(gl.TEXTURE_2D,pauseGlyph||fallback.texture);
      gl.activeTexture(gl.TEXTURE0);
      gl.bindTexture(gl.TEXTURE_2D,fallback.texture);
      gl.activeTexture(gl.TEXTURE1);
      gl.bindTexture(gl.TEXTURE_2D,fallback.texture);
      gl.disable(gl.CULL_FACE);
      gl.disable(gl.DEPTH_TEST);
      gl.enable(gl.BLEND);
      gl.blendFuncSeparate(gl.SRC_ALPHA,gl.ONE_MINUS_SRC_ALPHA,gl.ONE,gl.ONE_MINUS_SRC_ALPHA);

      for(const it of instances) it.caption=it.distance<=1.1 ? label(it.item,scene.motion) : blank;
      const period=focus.caption.period;
      if(period && scene.motion){
        if(!reading || reading.caption!==focus.caption)reading={caption:focus.caption,at:time,elapsed:0};
        if(scene.settled!==false && reading.at!==null)reading.elapsed+=time-reading.at;
        reading.at=scene.settled===false ? null : time;
        const travel=period/29, ramp=.42;
        const elapsed=Math.max(0,reading.elapsed%(1.45+travel+ramp)-1.45);
        const t=Math.min(elapsed,travel+ramp-elapsed);
        const x=29*(t<ramp ? t*t/(2*ramp) : t-ramp*.5);
        focus.offset=elapsed<=travel*.5+ramp*.5 ? x : period-x;
      }else reading=null;
      focus.fast=icon!==target || (pending ? show && ring!==1 : ring!==0);
      const iridescent=scene.motion && focus.item.favorite;
      focus.animate=focus.fast || breath!==target || target || pending || !!reading || iridescent;
      const angle=time*(2*Math.PI/9);
      const dx=Math.cos(angle),dy=Math.sin(angle),extent=Math.max(Math.abs(dx),Math.abs(dy));
      // The depth bands keep each raised print independent from its neighbours.
      gl.enable(gl.DEPTH_TEST);
      gl.depthFunc(gl.LEQUAL);
      function ease(x){x=clamp(x,0,1);return x*x*(3-2*x);}
      for(let i=0;i<instances.length;i++){
        const it=instances[i],p=it.item;
        const opacity=1-ease((it.distance-2.03)/.8);
        const printed=1-ease((it.distance-.41)/.51);
        const tap=it.seal*finite(scene.keyPressure,0);
        gl.uniform4f(locations.pose,p.x,it.centerY,p.width,camera);
        gl.uniformMatrix3fv(locations.axes,false,it.axes);
        gl.uniform4f(locations.states,it.live,ring,it.seal,icon);
        const phase=-.37+1.49*lift+(p.index-scene.position)*1.21+it.live*(.46*Math.sin(time*1.24)+.56-1.49*lift);
        gl.uniform4f(locations.light,p.light,scene.touch,phase,it.cover.ready?1:0);
        gl.uniform4f(locations.finish,opacity,turn,printed,tap);
        const amount=clamp(finite(p.favoriteAmount,p.favorite?1:0),0,1),tilt=finite(p.foilTilt,0);
        const idle=scene.motion && it===focus ? (1-ease(Math.abs(tilt)/.18))*amount:0;
        gl.uniform2f(locations.coating,amount,tilt);
        gl.uniform3f(locations.rimLight,.49*dx/extent,.6567*dy/extent,idle);
        gl.uniform3fv(locations.paperLight,it.cover.paperLight||neutral);
        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D,it.cover.texture);
        gl.activeTexture(gl.TEXTURE1);
        gl.bindTexture(gl.TEXTURE_2D,it.caption.texture||fallback.texture);
        gl.activeTexture(gl.TEXTURE2);
        gl.bindTexture(gl.TEXTURE_2D,it.caption.tail||fallback.texture);
        gl.uniform2f(locations.marquee,it.caption.period,it.offset||0);
        gl.depthRange(1-(i+1)/instances.length,1-i/instances.length);
        gl.depthMask(false);
        gl.uniform1f(locations.pass,-1);
        gl.drawArrays(gl.TRIANGLES,0,3);
        gl.depthMask(true);
        gl.uniform1f(locations.pass,0);
        gl.drawArrays(gl.TRIANGLES,3,vertices.length/6-3);
      }
      gl.disable(gl.BLEND);
      gl.depthRange(0,1);
      gl.depthFunc(gl.LESS);
      gl.enable(gl.CULL_FACE);
      gl.activeTexture(gl.TEXTURE0);
      for(const at of attributes)gl.disableVertexAttribArray(at);
      return instances;
    }
    return {draw,samplePaperLight,dispose:function(){
      stamp.onload=null;
      sourceIcons.forEach(image=>image.onload=null);
      sourceIcons.clear();
      if(playGlyph)gl.deleteTexture(playGlyph);
      if(pauseGlyph)gl.deleteTexture(pauseGlyph);
      labels.forEach(disposeLabel);
      labels.clear();
      gl.deleteBuffer(buffer);
      gl.deleteProgram(program);
    }};
  }

  function createRenderer(data) {
    const resourceGeneration = ++generation;
    const program = makeProgram();
    const model = data.model;
    const locations = {};
    const buffers = new Map();
    const textures = new Map();
    let prewarmedArtwork = [];
    let uploadedThisFrame = 0;
    let selectionLight = null;
    let touchLight = null;
    let initialRackPresented = false;
    let initialRackDeadline = 0;
    let initialRackTimer = 0;
    let photos = null;
    let photoTimer = 0;
    let acknowledgedPhotoRevision = -1;
    const attributes = {};
    const attributeNames = { POSITION: "position", NORMAL: "normal", TEXCOORD_0: "texcoord" };
    const sizes = { SCALAR: 1, VEC2: 2, VEC3: 3 };
    const anisotropy = gl.getExtension("EXT_texture_filter_anisotropic");
    gl.useProgram(program);
    for (const name of ["rotation", "projection", "distanceToCamera", "positionScale", "colorTexture", "baseColor", "hasTexture", "material", "opacity", "selectionLightRegion", "selectionLightState", "touchLightRegion", "touchLightColor"]) {
      locations[name] = gl.getUniformLocation(program, name);
    }
    for (const name of Object.keys(attributeNames)) attributes[name] = gl.getAttribLocation(program, attributeNames[name]);
    const drawAttributeNames = Object.keys(attributes);
    gl.uniform1i(locations.colorTexture, 0);
    gl.activeTexture(gl.TEXTURE0);

    function uploadTexture(image) {
      const texture = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, texture);
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
      gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
      if (image) gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, image);
      else gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([255, 255, 255, 255]));
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
      const powerOfTwo = function (value) { return value > 0 && (value & (value - 1)) === 0; };
      if (image && powerOfTwo(image.width) && powerOfTwo(image.height)) {
        gl.generateMipmap(gl.TEXTURE_2D);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
        if (anisotropy) gl.texParameterf(gl.TEXTURE_2D, anisotropy.TEXTURE_MAX_ANISOTROPY_EXT,
          Math.min(8, gl.getParameter(anisotropy.MAX_TEXTURE_MAX_ANISOTROPY_EXT)));
      } else gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
      return texture;
    }

    const fallback = {
      texture: uploadTexture(), id: 0, key: null, revision: -1,
      url: null, width: 1, height: 1, ready: false, kind: "pending"
    };

    function textureRecordFor(item, spine, priority) {
      const source = spine ? {
        key: item.spineKey, url: item.spineUrl, revision: item.spineRevision,
        ready: item.spineReady === true, kind: item.spineKind, title: item.spineTitle
      } : {
        key: item.coverKey, url: item.coverUrl, revision: item.textureRevision,
        ready: item.textureReady === true, kind: item.textureKind, title: null
      };
      // Pending paper is already drawn by the material. Allocate image and GL resources
      // only after Native has published the real artwork or a genuine missing-image fallback.
      if (!source.url || !source.ready) return null;
      let url;
      try { url = new URL(source.url, document.baseURI); } catch (_) { return null; }
      const allowedPath = spine ? /^\/daily_cd\/spine\/[^/]+\/[a-f0-9]{64}\.png$/ :
        /^\/daily_cd\/cover\/[^/]+\/[^/]+\.(?:png|webp|jpg)$/;
      if (url.origin !== window.location.origin || url.protocol !== "https:" || !allowedPath.test(url.pathname)) return null;
      const identity = JSON.stringify([spine ? "spine" : "cover", item.key, source.key, source.url,
        source.revision, source.ready, source.kind, source.title]);
      const existing = textures.get(identity);
      if (existing) {
        if (existing.failed) {
          const nowMs = performance.now();
          if (existing.retryCount < 3 && nowMs >= existing.retryAfter) {
            textures.delete(identity);
          } else {
            return existing;
          }
        } else {
          existing.priority = existing.lastUsed === renderedFrame ? Math.min(existing.priority, priority) : priority;
          existing.lastUsed = renderedFrame;
          return existing;
        }
      }
      const prevRetries = existing && existing.failed ? (existing.retryCount || 0) : 0;
      const record = {
        texture: null, id: ++textureSerial,
        key: item.key, coverKey: source.key || null, revision: finite(source.revision, -1),
        url: url.href, width: 0, height: 0, ready: false, kind: source.kind || "pending",
        title: source.title || null, lastUsed: renderedFrame, priority: priority, decoded: null,
        failed: false, retryCount: prevRetries, retryAfter: 0
      };
      textures.set(identity, record);
      const image = new Image();
      image.onload = function () {
        if (disposed || contextLost || generation !== resourceGeneration || textures.get(identity) !== record) return;
        record.width = image.naturalWidth || image.width;
        record.height = image.naturalHeight || image.height;
        record.decoded = image;
        requestDraw();
      };
      image.onerror = function () {
        if (generation !== resourceGeneration || textures.get(identity) !== record) return;
        record.failed = true;
        record.retryCount = prevRetries + 1;
        record.retryAfter = performance.now() + 1800 * record.retryCount;
      };
      image.src = url.href;
      return record;
    }

    function uploadDecodedTextures(photoPass) {
      uploadedThisFrame = 0;
      const decoded = Array.from(textures.entries()).filter(function (entry) { return entry[1].decoded; });
      decoded.sort(function (first, second) {
        const firstPriority = first[1].lastUsed === renderedFrame ? first[1].priority : Infinity;
        const secondPriority = second[1].lastUsed === renderedFrame ? second[1].priority : Infinity;
        return firstPriority - secondPriority || second[1].lastUsed - first[1].lastUsed;
      });
      for (const entry of decoded) {
        const record = entry[1];
        if (record.lastUsed < renderedFrame - 2) {
          record.decoded = null;
          textures.delete(entry[0]);
          continue;
        }
        if (uploadedThisFrame >= 2) break;
        record.texture = uploadTexture(record.decoded);
        if(photoPass && record.kind==="artwork"){
          try { record.paperLight=photoPass.samplePaperLight(record.decoded); }
          catch (_) { record.paperLight=null; }
        }
        record.decoded = null;
        record.ready = true;
        record.uploadedFrame = renderedFrame;
        uploadedThisFrame++;
      }
      if (Array.from(textures.values()).some(function (record) { return record.decoded; })) requestDraw();
    }

    function bindAccessor(index, target) {
      const accessor = model.accessors[index];
      const view = model.bufferViews[accessor.bufferView];
      if (!buffers.has(accessor.bufferView)) {
        const buffer = gl.createBuffer();
        gl.bindBuffer(target, buffer);
        const start = data.binaryStart + (view.byteOffset || 0);
        gl.bufferData(target, data.bytes.subarray(start, start + view.byteLength), gl.STATIC_DRAW);
        buffers.set(accessor.bufferView, buffer);
      }
      return {
        buffer: buffers.get(accessor.bufferView), count: accessor.count,
        type: accessor.componentType, size: sizes[accessor.type],
        normalized: !!accessor.normalized,
        stride: view.byteStride || 0, offset: accessor.byteOffset || 0
      };
    }
    const modelPositionScale = (model.extras && Number.isFinite(model.extras.positionScale) ? model.extras.positionScale : 1) * 1000;

    const materialIds = {
      label: 1, read: 1, mirror: 2, hub: 3, hub_back: 3, rim: 4,
      caseClear: 6, caseEdge: 7, caseDetail: 8,
      tray: 13, trayHighlight: 8, trayHub: 8,
      cover: 10, bookletBack: 10, paper: 10, paperEdge: 10,
      inlayBack: 10, inlayInside: 10, inlayLeft: 10, inlayRight: 10
    };
    const primitives = [];
    const translations = {};
    const nodeCorners = {};
    for (const nodeIndex of model.scenes[model.scene || 0].nodes) {
      const node = model.nodes[nodeIndex];
      const minimum = [Infinity, Infinity, Infinity];
      const maximum = [-Infinity, -Infinity, -Infinity];
      translations[node.name] = (node.translation || [0, 0, 0]).map(function (value) { return value * 1000; });
      for (const primitive of model.meshes[node.mesh].primitives) {
        const material = model.materials[primitive.material];
        const bounds = model.accessors[primitive.attributes.POSITION];
        for (let axis = 0; axis < 3; axis++) {
          minimum[axis] = Math.min(minimum[axis], bounds.min[axis] * 1000);
          maximum[axis] = Math.max(maximum[axis], bounds.max[axis] * 1000);
        }
        const attrs = {};
        for (const name of Object.keys(attributes)) attrs[name] = primitive.attributes[name] === undefined ?
          null : bindAccessor(primitive.attributes[name], gl.ARRAY_BUFFER);
        primitives.push({
          node: node.name, kind: materialIds[material.name], role: material.name,
          transparent: material.alphaMode === "BLEND", attrs: attrs,
          positionScale: modelPositionScale,
          center: bounds.min.map(function (value, index) { return (value + bounds.max[index]) * 500; }),
          base: material.pbrMetallicRoughness.baseColorFactor || [1, 1, 1, 1],
          index: bindAccessor(primitive.indices, gl.ELEMENT_ARRAY_BUFFER)
        });
      }
      nodeCorners[node.name] = boxCorners(minimum, maximum);
    }

    function upload(values, target, size, type) {
      const buffer = gl.createBuffer();
      gl.bindBuffer(target, buffer);
      gl.bufferData(target, values, gl.STATIC_DRAW);
      buffers.set("generated-" + buffers.size, buffer);
      return { buffer: buffer, count: values.length, size: size, type: type, stride: 0, offset: 0 };
    }

    const shadow = {
      kind: 11, base: [1, 1, 1, 0.51], role: "shadow",
      positionScale: 1000,
      attrs: {
        POSITION: upload(new Float32Array([-0.077, -0.070, 0, 0.077, -0.070, 0, 0.077, 0.070, 0, -0.077, 0.070, 0]), gl.ARRAY_BUFFER, 3, gl.FLOAT),
        NORMAL: upload(new Float32Array([0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1]), gl.ARRAY_BUFFER, 3, gl.FLOAT),
        TEXCOORD_0: upload(new Float32Array([0, 0, 1, 0, 1, 1, 0, 1]), gl.ARRAY_BUFFER, 2, gl.FLOAT)
      },
      index: upload(new Uint16Array([0, 1, 2, 0, 2, 3]), gl.ELEMENT_ARRAY_BUFFER, 1, gl.UNSIGNED_SHORT)
    };
    const opaque = primitives.filter(function (primitive) { return !primitive.transparent; });
    const transparent = primitives.filter(function (primitive) { return primitive.transparent; });
    gl.enable(gl.DEPTH_TEST);
    gl.enable(gl.CULL_FACE);
    gl.cullFace(gl.BACK);
    gl.blendFuncSeparate(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA, gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
    gl.clearColor(0, 0, 0, 0);

    function draw(primitive, matrix, instance) {
      const isSpine = primitive.role === "inlayLeft" || primitive.role === "inlayRight";
      const textured = primitive.role === "cover" || isSpine;
      const texture = primitive.role === "cover" ? instance.cover : isSpine ? instance.spine : fallback;
      gl.uniformMatrix4fv(locations.rotation, false, matrix);
      gl.uniform1f(locations.positionScale, primitive.positionScale || 1000);
      gl.uniform1i(locations.material, primitive.kind);
      gl.uniform4fv(locations.baseColor, primitive.base);
      gl.uniform1f(locations.hasTexture, textured && texture.ready ? 1 : 0);
      gl.uniform1f(locations.opacity, instance.alpha);
      gl.uniform3f(locations.selectionLightState, canvas.height, selectionLight ? selectionLight.intensity : 0,
        1 - instance.pull);
      gl.bindTexture(gl.TEXTURE_2D, texture.texture);
      if (primitive.role === "cover") instance.boundCover = texture;
      if (isSpine) instance.boundSpine = texture;
      for (const name of drawAttributeNames) {
        const location = attributes[name];
        if (location < 0) continue;
        const attribute = primitive.attrs[name];
        if (attribute) {
          gl.bindBuffer(gl.ARRAY_BUFFER, attribute.buffer);
          gl.enableVertexAttribArray(location);
          gl.vertexAttribPointer(location, attribute.size, attribute.type, !!attribute.normalized, attribute.stride, attribute.offset);
        } else {
          gl.disableVertexAttribArray(location);
          gl.vertexAttrib2f(location, 0, 0);
        }
      }
      gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, primitive.index.buffer);
      gl.drawElements(gl.TRIANGLES, primitive.index.count, primitive.index.type, primitive.index.offset);
    }

    function geometryPoints(matrices, width, height, fit) {
      const points = [];
      for (const node of Object.keys(nodeCorners)) for (const corner of nodeCorners[node]) {
        const point = projectPoint(matrices[node], corner, width, height, fit);
        if (point) points.push(point);
      }
      return points;
    }

    function displayBounds(value, width, height) {
      if (!value || ![value.left, value.top, value.right, value.bottom].every(Number.isFinite)) return null;
      const bounds = {
        left: clamp(value.left, 0, width), top: clamp(value.top, 0, height),
        right: clamp(value.right, 0, width), bottom: clamp(value.bottom, 0, height)
      };
      return bounds.right > bounds.left && bounds.bottom > bounds.top ? bounds : null;
    }

    function openingFit(matrices, closedBody, opening, width, height, displayShelf, requestedBounds, requestedWeight) {
      const currentBounds = pointBounds(geometryPoints(matrices, width, height));
      const closedMatrices = { base: closedBody, tray: closedBody,
        lid: place(closedBody, 0, translations.lid), disc: place(closedBody, 0, translations.disc) };
      const closedBounds = pointBounds(geometryPoints(closedMatrices, width, height));
      // Preserve any native browsing offset already present with the lid closed. Only the
      // additional open-lid extent is fitted inside the shelf's unfaded viewport region.
      const separatedBounds = displayBounds(requestedBounds, width, height);
      const allowed = separatedBounds || {
        left: Math.min(width * 0.03, closedBounds.left), top: Math.min(height * 0.11, closedBounds.top),
        right: Math.max(width * 0.97, closedBounds.right), bottom: Math.max(height * 0.89, closedBounds.bottom)
      };
      const fitWeight = separatedBounds ? clamp(finite(requestedWeight, 1), 0, 1) : 0;
      const fit = { scale: 1, offsetX: 0, offsetY: 0, allowed: allowed, closedBounds: closedBounds,
        fitBoundsApplied: fitWeight > 0, fitWeight: fitWeight };
      if (opening <= 0 && !separatedBounds) return fit;
      if (displayShelf && !separatedBounds) {
        const supportPoints = [];
        for (const node of ["base", "tray"]) for (const corner of nodeCorners[node]) {
          const point = projectPoint(matrices[node], corner, width, height);
          if (point) supportPoints.push(point);
        }
        const supportY = pointBounds(supportPoints).bottom;
        const anchorX = projectPoint(matrices.base, [0, 0, 0], width, height)[0];
        fit.scale = Math.min(1,
          (supportY - allowed.top) / Math.max(1, supportY - currentBounds.top),
          (anchorX - allowed.left) / Math.max(1, anchorX - currentBounds.left),
          (allowed.right - anchorX) / Math.max(1, currentBounds.right - anchorX));
        if (currentBounds.bottom > supportY) {
          fit.scale = Math.min(fit.scale,
            (allowed.bottom - supportY) / Math.max(1, currentBounds.bottom - supportY));
        }
        fit.scale = clamp(fit.scale, 0.01, 1);
        fit.offsetX = (1 - fit.scale) * (anchorX - width * 0.5);
        fit.offsetY = (1 - fit.scale) * (supportY - height * 0.5);
        return fit;
      }
      fit.scale = Math.min(1,
        (allowed.right - allowed.left) / Math.max(1, currentBounds.right - currentBounds.left),
        (allowed.bottom - allowed.top) / Math.max(1, currentBounds.bottom - currentBounds.top));
      const anchor = projectPoint(matrices.base, [0, 0, 0], width, height);
      const scaledLeft = anchor[0] + fit.scale * (currentBounds.left - anchor[0]);
      const scaledRight = anchor[0] + fit.scale * (currentBounds.right - anchor[0]);
      const scaledTop = anchor[1] + fit.scale * (currentBounds.top - anchor[1]);
      const scaledBottom = anchor[1] + fit.scale * (currentBounds.bottom - anchor[1]);
      const shiftX = clamp(0, allowed.left - scaledLeft, allowed.right - scaledRight);
      const shiftY = clamp(0, allowed.top - scaledTop, allowed.bottom - scaledBottom);
      fit.offsetX = (1 - fit.scale) * (anchor[0] - width * 0.5) + shiftX;
      fit.offsetY = (1 - fit.scale) * (anchor[1] - height * 0.5) + shiftY;
      if (separatedBounds) {
        // The native pull supplies this weight. Turning starts after the case has fully
        // reached its lower display area, and the same projection is used for picking.
        fit.scale = 1 + (fit.scale - 1) * fitWeight;
        fit.offsetX *= fitWeight;
        fit.offsetY *= fitWeight;
      }
      return fit;
    }

    function projectionFor(fit, width, height) {
      const near = 5, far = 10000;
      return [
        fit.scale * focus * height / width, 0, 0, 0, 0, fit.scale * focus, 0, 0,
        -2 * fit.offsetX / width, 2 * fit.offsetY / height, (far + near) / (near - far), -1,
        0, 0, 2 * far * near / (near - far), 0
      ];
    }

    // These bounds keep the established CD framing stable while the row moves.
    function makeRackLayout(scene, width, height) {
      const spec = scene.rackLayout;
      if (!spec || !Number.isFinite(spec.leftPx) ||
          !Number.isFinite(spec.rightPx) || spec.rightPx <= spec.leftPx || spec.caseWidthPx <= 0) return null;
      const millimetresPerPixel = 2 * cameraDistance / (focus * height);
      const scaleAtRest = spec.caseWidthPx * millimetresPerPixel / 142;
      if (spec.caseOrientation === "front") {
        const caseScale = scaleAtRest;
        const frontDepth = 16 * caseScale;
        const frontFactor = (cameraDistance - frontDepth) / cameraDistance;
        const left = (spec.leftPx - width * 0.5) * millimetresPerPixel * frontFactor;
        const right = (spec.rightPx - width * 0.5) * millimetresPerPixel * frontFactor;
        const bottom = (height * 0.5 - finite(spec.bottomPx, height * 0.75)) * millimetresPerPixel;
        const heightMillimetres = Math.max(2, finite(spec.heightPx, 6)) * millimetresPerPixel;
        const backHeight = Math.max(heightMillimetres, finite(spec.sideHeightPx, 24) * millimetresPerPixel);
        function displayPart(y, z, partHeight, depth) {
          return {
            matrix: [right - left, 0, 0, 0, 0, partHeight, 0, 0, 0, 0, depth, 0,
              (left + right) * 0.5, y, z, 1],
            corners: boxCorners([-0.5, -0.5, -0.5], [0.5, 0.5, 0.5])
          };
        }
        const parts = [
          displayPart(bottom - heightMillimetres * 0.5, 3.5 * caseScale, heightMillimetres, 25 * caseScale),
          displayPart(bottom + heightMillimetres * 0.22, 14.5 * caseScale,
            heightMillimetres * 0.44, 3 * caseScale),
          displayPart(bottom + backHeight * 0.5, -10.5 * caseScale, backHeight, 3 * caseScale)
        ];
        const points = [];
        for (const entry of parts) for (const corner of entry.corners) {
          const point = projectPoint(entry.matrix, corner, width, height);
          if (point) points.push(point);
        }
        return {
          kind: "layout-reference", visible: false, partCount: 0, bounds: pointBounds(points)
        };
      }
      const caseScale = scaleAtRest / (1 + 69.6 * scaleAtRest / cameraDistance);
      const frontDepth = 69.6 * caseScale;
      const anchorFactor = (cameraDistance - frontDepth) / cameraDistance;
      const millimetresAtFront = millimetresPerPixel * anchorFactor;
      const left = (spec.leftPx - width * 0.5) * millimetresAtFront;
      const right = (spec.rightPx - width * 0.5) * millimetresAtFront;
      const bottom = (height * 0.5 - finite(spec.bottomPx, height * 0.75)) * millimetresAtFront;
      const beamHeight = Math.max(2, finite(spec.heightPx, 6)) * millimetresAtFront;
      const sideHeight = Math.max(beamHeight, finite(spec.sideHeightPx, 24) * millimetresAtFront);
      const sideWidth = Math.max(3 * millimetresAtFront, 2.2 * caseScale);
      const depth = 154 * caseScale;
      function part(x, y, partWidth, partHeight) {
        const matrix = [partWidth, 0, 0, 0, 0, partHeight, 0, 0, 0, 0, depth, 0,
          x, y, frontDepth - depth * 0.5, 1];
        return {
          matrix: matrix,
          corners: boxCorners([-0.5, -0.5, -0.5], [0.5, 0.5, 0.5])
        };
      }
      const parts = [
        part((left + right) * 0.5, bottom - beamHeight * 0.5, right - left, beamHeight),
        part(left + sideWidth * 0.5, bottom + sideHeight * 0.5, sideWidth, sideHeight),
        part(right - sideWidth * 0.5, bottom + sideHeight * 0.5, sideWidth, sideHeight)
      ];
      const points = [];
      for (const entry of parts) for (const corner of entry.corners) {
        const point = projectPoint(entry.matrix, corner, width, height);
        if (point) points.push(point);
      }
      return { kind: "layout-reference", visible: false, partCount: 0, bounds: pointBounds(points) };
    }

    function makeInstance(item, width, height, displayShelf, effectiveDisplayBounds, priority) {
      const physicalWidth = finite(item.width, 0);
      const alpha = clamp(finite(item.alpha, 1), 0, 1);
      if (physicalWidth <= 0 || alpha <= 0) return null;
      const millimetresPerPixel = 2 * cameraDistance / (focus * height);
      const extraction = clamp(finite(item.extraction, 0), 0, 1);
      const pull = clamp(finite(item.pull, 0), 0, 1);
      const scaleAtRest = physicalWidth * millimetresPerPixel / 142;
      const radians = Math.PI / 180;
      const yaw = finite(item.yaw, 0) * radians;
      const frontAnchor = Number.isFinite(item.pull) ? Math.abs(Math.sin(yaw)) * 69.6 : 0;
      // The visible spine supplies the upright anchor. Solve the projection and physical
      // pull together so every rack slot retains its native center and paper height.
      const pullDepth = 200 * pull * scaleAtRest;
      const depth = Number.isFinite(item.pull) ? pullDepth / (1 + (200 * pull + frontAnchor) * scaleAtRest / cameraDistance) :
        -(1 - clamp(finite(item.z, 1), 0, 1)) * cameraDistance * 0.46;
      const scale = scaleAtRest * (cameraDistance - depth) / (cameraDistance + frontAnchor * scaleAtRest);
      const anchorFactor = (cameraDistance - depth - frontAnchor * scale) / cameraDistance;
      // The rack supplies body-center coordinates. A viewer-relative case must
      // project that same center back to the requested slot after its yaw changes.
      const centerFactor = item.viewerRelativeYaw === true ? (cameraDistance - depth) / cameraDistance : anchorFactor;
      const centerX = (finite(item.x, width * 0.5) - width * 0.5) * millimetresPerPixel * centerFactor;
      // Keep rack angles relative to the viewer as the case crosses the screen.
      // The same corrected matrices drive materials, fitting and hit detection.
      const viewYaw = item.viewerRelativeYaw === true ? -Math.atan2(centerX, cameraDistance - depth) : 0;
      const body = rotationMatrix(yaw + viewYaw,
        finite(item.pitch, 0) * radians, finite(item.roll, 0) * radians);
      for (let column = 0; column < 3; column++) for (let row = 0; row < 3; row++) body[column * 4 + row] *= scale;
      body[12] = centerX;
      body[13] = (height * 0.5 - finite(item.y, height * 0.5)) * millimetresPerPixel * centerFactor;
      body[14] = depth;
      if (Number.isFinite(item.bottomPx)) {
        const restingMatrices = { base: body, tray: body,
          lid: place(body, 0, translations.lid), disc: place(body, 0, translations.disc) };
        const targetSlope = (height * 0.5 - item.bottomPx) * millimetresPerPixel / cameraDistance;
        let restingY = -Infinity;
        for (const node of Object.keys(nodeCorners)) for (const corner of nodeCorners[node]) {
          const point = transformPoint(restingMatrices[node], corner);
          restingY = Math.max(restingY, targetSlope * (cameraDistance - point[2]) - point[1] + body[13]);
        }
        if (Number.isFinite(restingY)) body[13] = restingY;
      }
      const closedBody = rotationMatrix(finite(item.closedYaw, finite(item.yaw, 0)) * radians + viewYaw,
        finite(item.closedPitch, finite(item.pitch, 0)) * radians,
        finite(item.closedRoll, finite(item.roll, 0)) * radians);
      for (let column = 0; column < 3; column++) for (let row = 0; row < 3; row++) closedBody[column * 4 + row] *= scale;
      closedBody[12] = body[12]; closedBody[13] = body[13]; closedBody[14] = body[14];
      const opening = clamp(finite(item.opening, 0), 0, 1);
      const lid = place(body, -68 * opening * radians, translations.lid);
      const matrices = { base: body, tray: body, lid: lid, disc: place(body, 0, translations.disc) };
      const requestedBounds = displayBounds(item.fitBounds, width, height);
      if (requestedBounds && effectiveDisplayBounds) {
        requestedBounds.top = Math.max(requestedBounds.top, effectiveDisplayBounds.top);
      }
      const fit = openingFit(matrices, closedBody, opening, width, height, displayShelf,
        requestedBounds, item.fitWeight);
      const points = geometryPoints(matrices, width, height, fit);
      if (!points.length || points.every(function (point) { return point[0] < -physicalWidth * 0.1; }) ||
          points.every(function (point) { return point[0] > width + physicalWidth * 0.1; }) ||
          points.every(function (point) { return point[1] < -physicalWidth * 0.1; }) ||
          points.every(function (point) { return point[1] > height + physicalWidth * 0.1; })) return null;
      return {
        item: item, alpha: alpha, opening: opening, extraction: extraction, pull: pull, hulls: null,
        viewportWidth: width, viewportHeight: height,
        matrices: matrices, fit: fit, bounds: pointBounds(points), projection: projectionFor(fit, width, height),
        cover: textureRecordFor(item, false, priority) || fallback, boundCover: fallback,
        spine: displayShelf ? fallback : (textureRecordFor(item, true, item.key === latestScene.selectedKey ? 0.5 : 1.5) || fallback),
        boundSpine: fallback
      };
    }

    function visiblePickPoint(instance) {
      const hulls = instanceHulls(instance).slice().sort(function (first, second) { return second.centerDepth - first.centerDepth; });
      for (const hull of hulls) {
        const center = hull.points.reduce(function (point, corner) {
          return [point[0] + corner[0] / hull.points.length, point[1] + corner[1] / hull.points.length];
        }, [0, 0]);
        const candidates = [center].concat(hull.points.map(function (corner) {
          return [center[0] * 0.6 + corner[0] * 0.4, center[1] * 0.6 + corner[1] * 0.4];
        }));
        for (const point of candidates) {
          if (point[0] < 1 || point[0] >= canvas.width - 1 || point[1] < 1 || point[1] >= canvas.height - 1) continue;
          if (pick(point[0], point[1]) === instance.item.key) return { x: point[0], y: point[1] };
        }
      }
      return null;
    }

    function trimTextures() {
      if (textures.size <= textureLimit) return;
      const unused = Array.from(textures.entries()).filter(function (entry) { return entry[1].lastUsed < renderedFrame; });
      unused.sort(function (first, second) { return first[1].lastUsed - second[1].lastUsed; });
      for (const entry of unused) {
        if (textures.size <= textureLimit) break;
        if (entry[1].texture) gl.deleteTexture(entry[1].texture);
        textures.delete(entry[0]);
      }
    }

    return {
      render: function (scene) {
        const width = Math.max(1, Math.round(finite(scene.width, canvas.clientWidth * (window.devicePixelRatio || 1))));
        const height = Math.max(1, Math.round(finite(scene.height, canvas.clientHeight * (window.devicePixelRatio || 1))));
        if (canvas.width !== width || canvas.height !== height) { canvas.width = width; canvas.height = height; }
        gl.useProgram(program);
        gl.viewport(0, 0, width, height);
        gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
        gl.uniform1f(locations.distanceToCamera, cameraDistance);
        renderedFrame++;
        const artworkPriorities = new Map();
        prewarmedArtwork = (scene.artworkTextures || []).map(function (item) {
          const priority = finite(item.priority, 8);
          artworkPriorities.set(item.key, priority);
          return { input: item, record: textureRecordFor(item, false, priority) };
        });
        if (scene.photoCards) {
          if (!photos) photos = createPhotoPass(uploadTexture);
          const records = new Map(prewarmedArtwork.map(entry => [entry.input.key, entry.record]));
          for (const item of scene.items) {
            if (!records.has(item.key)) {
              records.set(item.key, textureRecordFor(item, false, 100 + Math.abs(item.index - scene.position)));
            }
          }
          uploadDecodedTextures(photos);
          lastInstances = photos.draw(scene, width, height, records, fallback);
          presented = {
            photoCards: true, renderedRevision: scene.revision, position: scene.position,
            selectedIndex: scene.selectedIndex, selectedKey: scene.selectedKey,
            rackMode: scene.rackMode, showcase: scene.showcase,
            items: lastInstances.map(it => ({
              index: it.item.index, key: it.item.key, bounds: it.bounds, extraction: it.item.extraction,
              textureKey: it.cover.key, textureLoaded: it.cover.ready, textureKind: it.cover.kind,
              textureRevision: it.cover.revision, pickPoint: { x: it.item.x, y: it.item.y },
              playPoint: it.seal > .48 ? { x: it.center[0], y: it.center[1] } : null
            }))
          };
          trimTextures();
          const selected = lastInstances.find(it => it.item.key === scene.selectedKey);
          if (!selected) return;
          if (!initialRackPresented) {
            // Photo cards have no CD spines. Never gate the first frame on a spine texture.
            if (!initialRackDeadline) {
              initialRackDeadline = performance.now() + 135;
              initialRackTimer = setTimeout(requestDraw, 140);
            }
            if (lastInstances.some(it => !it.cover.ready) && performance.now() < initialRackDeadline) return;
            initialRackPresented = true;
            clearTimeout(initialRackTimer);
          }
          if (acknowledgedPhotoRevision !== scene.revision) {
            acknowledgedPhotoRevision = scene.revision;
            notify("onPresented", scene.revision);
          }
          if (scene.motion && selected.animate && (selected.fast || scene.settled !== false)) {
            if (selected.fast) requestDraw();
            else if (!photoTimer) photoTimer = setTimeout(() => { photoTimer = 0; requestDraw(); }, 22);
          }
          return;
        }
        const rack = makeRackLayout(scene, width, height);
        const light = scene.selectionLight;
        selectionLight = null;
        if (rack && light && [light.xPx, light.topPx, light.bottomPx, light.widthPx].every(Number.isFinite) &&
            light.widthPx > 0 && light.bottomPx > light.topPx) {
          const top = clamp(light.topPx, 0, height - 1);
          const bottom = clamp(Math.max(light.bottomPx, rack.bounds.bottom + 2), top + 1, height);
          const centerX = clamp(light.xPx, 0, width);
          const halfWidth = Math.max(1, light.widthPx * 0.5);
          selectionLight = {
            xPx: centerX, topPx: top, bottomPx: bottom, widthPx: halfWidth * 2,
            intensity: clamp(finite(light.intensity, 1), 0, 1),
            requestedBounds: { left: light.xPx - light.widthPx * 0.5, top: light.topPx,
              right: light.xPx + light.widthPx * 0.5, bottom: light.bottomPx },
            renderedCenter: { x: centerX, y: (top + bottom) * 0.5 },
            bounds: { left: Math.max(0, centerX - halfWidth), top: top,
              right: Math.min(width, centerX + halfWidth), bottom: bottom },
            materialResponse: "warm-white-local-paper-plastic"
          };
          gl.uniform4f(locations.selectionLightRegion, centerX, top, bottom, halfWidth);
        }
        touchLight = null;
        gl.uniform4f(locations.touchLightRegion, 0, 0, 1, 0);
        gl.uniform3f(locations.touchLightColor, 1, 1, 1);
        const contact = scene.touchLight;
        if (contact && [contact.xPx, contact.yPx, contact.radiusPx].every(Number.isFinite) &&
            contact.radiusPx > 0 && finite(contact.intensity, 0) > 0) {
          const colorValid = Array.isArray(contact.colorRGB) && contact.colorRGB.length === 3 &&
            contact.colorRGB.every(Number.isFinite);
          const color = colorValid ? contact.colorRGB.map(function (value) { return clamp(value, 0, 1); }) : [1, 1, 1];
          touchLight = {
            xPx: clamp(contact.xPx, 0, width), yPx: clamp(contact.yPx, 0, height),
            radiusPx: clamp(contact.radiusPx, 1, Math.max(width, height)),
            intensity: clamp(contact.intensity, 0, 1), colorRGB: color,
            sourceColorReady: contact.sourceColorReady === true && colorValid,
            sourceKey: typeof contact.sourceKey === "string" ? contact.sourceKey : "",
            source: "selection",
            materialResponse: "cover-color-local-paper-plastic"
          };
          gl.uniform4f(locations.touchLightRegion, touchLight.xPx, touchLight.yPx,
            touchLight.radiusPx, touchLight.intensity);
          gl.uniform3f(locations.touchLightColor, color[0], color[1], color[2]);
        }
        if (selectionLight) {
          selectionLight.touchMix = touchLight ? touchLight.intensity : 0;
          selectionLight.source = "selection";
          selectionLight.materialResponse = selectionLight.touchMix > 0 ?
            "artwork-tint-local-paper-plastic" : "warm-white-local-paper-plastic";
        }
        const requestedDisplayBounds = displayBounds(scene.displayBounds, width, height);
        const effectiveDisplayBounds = requestedDisplayBounds && Object.assign({}, requestedDisplayBounds);
        if (effectiveDisplayBounds && rack) {
          effectiveDisplayBounds.top = Math.max(effectiveDisplayBounds.top,
            rack.bounds.bottom + Math.max(0, finite(scene.rackGapPx, 0)));
        }
        const instances = (scene.items || []).map(function (item) {
          const priority = artworkPriorities.has(item.key) ? artworkPriorities.get(item.key) :
            item.key === scene.selectedKey ? 0 : 100 + Math.abs(finite(item.index, 0) - finite(scene.selectedIndex, 0));
          return makeInstance(item, width, height, scene.displayShelf === true, effectiveDisplayBounds, priority);
        }).filter(Boolean);
        uploadDecodedTextures();
        // Upload updates the retained texture records synchronously before binding.
        for (const instance of instances) {
          if (!instance.cover.texture) instance.cover = fallback;
          if (scene.displayShelf !== true && !instance.spine.texture) instance.spine = fallback;
        }
        instances.sort(function (first, second) {
          return finite(first.item.z, 1) - finite(second.item.z, 1) ||
            finite(first.item.index, 0) - finite(second.item.index, 0);
        });
        if (!rack) {
          gl.enable(gl.BLEND);
          gl.depthMask(false);
          for (const instance of instances) {
            gl.uniformMatrix4fv(locations.projection, false, instance.projection);
            draw(shadow, place(instance.matrices.base, 0, [2, -3, -6.6]), instance);
          }
        }
        gl.depthMask(true);
        for (const instance of instances) {
          gl.uniformMatrix4fv(locations.projection, false, instance.projection);
          if (instance.alpha < 1) gl.enable(gl.BLEND);
          else gl.disable(gl.BLEND);
          for (const primitive of opaque) draw(primitive, instance.matrices[primitive.node], instance);
        }
        const clear = [];
        for (const instance of instances) for (const primitive of transparent) {
          const matrix = instance.matrices[primitive.node];
          clear.push({ primitive: primitive, matrix: matrix, instance: instance,
            depth: transformPoint(matrix, primitive.center)[2] });
        }
        clear.sort(function (first, second) { return first.depth - second.depth; });
        gl.enable(gl.BLEND);
        gl.depthMask(false);
        for (const entry of clear) {
          gl.uniformMatrix4fv(locations.projection, false, entry.instance.projection);
          draw(entry.primitive, entry.matrix, entry.instance);
        }
        gl.depthMask(true);
        gl.disable(gl.BLEND);
        gl.flush();
        lastInstances = instances;
        const rowPoints = [];
        for (const instance of instances) if (instance.extraction <= 0.001) {
          rowPoints.push([instance.bounds.left, instance.bounds.top], [instance.bounds.right, instance.bounds.bottom]);
        }
        const rowBounds = rowPoints.length ? pointBounds(rowPoints) : null;
        presented = {
          renderedRevision: finite(scene.revision, 0), position: finite(scene.position, 0),
          selectedIndex: finite(scene.selectedIndex, -1), selectedKey: scene.selectedKey || null,
          showcase: clamp(finite(scene.showcase, 1), 0, 1), rackMode: scene.rackMode || null,
          selectionLight: selectionLight,
          touchLight: touchLight,
          rack: rack,
          rowBounds: rowBounds,
          requestedDisplayBounds: requestedDisplayBounds,
          displayBounds: effectiveDisplayBounds,
          rackGapPx: Math.max(0, finite(scene.rackGapPx, 0)),
          items: instances.map(function (instance) {
            const texture = instance.boundCover;
            const spine = instance.boundSpine;
            return {
              index: instance.item.index, key: instance.item.key, lidAngleDeg: instance.opening * 68,
              bodyYawDeg: finite(instance.item.yaw, 0), bodyPitchDeg: finite(instance.item.pitch, 0),
              poseX: finite(instance.item.x, width * 0.5), poseY: finite(instance.item.y, height * 0.5),
              rackSlotXPx: finite(instance.item.rackSlotXPx, finite(instance.item.x, width * 0.5)),
              pull: instance.pull, extraction: instance.extraction,
              selectionIllumination: selectionLight ? selectionLight.intensity * (1 - instance.pull) *
                Math.exp(-2 * Math.pow((finite(instance.item.x, width * 0.5) - selectionLight.xPx) /
                  (selectionLight.widthPx * 0.5), 2)) : 0,
              expectedTextureRevision: finite(instance.item.textureRevision, -1),
              expectedTextureKey: instance.item.coverKey || null,
              textureKey: texture.key, textureCoverKey: texture.coverKey || null, textureRevision: texture.revision,
              textureUrl: texture.url, textureId: texture.id, textureWidth: texture.width,
              textureHeight: texture.height, textureLoaded: texture.ready, textureKind: texture.kind,
              expectedSpineKey: instance.item.spineKey || null,
              expectedSpineRevision: finite(instance.item.spineRevision, -1),
              spineTextureKey: spine.key, spineLabelKey: spine.coverKey || null,
              actualSpineRevision: spine.revision, actualSpineUrl: spine.url,
              actualSpineId: spine.id, actualSpineWidth: spine.width, actualSpineHeight: spine.height,
              actualSpineLoaded: spine.ready, actualSpineKind: spine.kind, actualSpineTitle: spine.title || null,
              fitScale: instance.fit.scale, fitOffsetX: instance.fit.offsetX, fitOffsetY: instance.fit.offsetY,
              fitBoundsApplied: instance.fit.fitBoundsApplied, fitWeight: instance.fit.fitWeight,
              bounds: instance.bounds, allowedBounds: instance.fit.allowed, closedBounds: instance.fit.closedBounds,
              paperSource: "neutral-paper", discSource: "generic-silver"
            };
          })
        };
        trimTextures();
        const selected = presented.items.find(function (item) { return item.key === presented.selectedKey; });
        const rackBottom = Math.max(rowBounds ? rowBounds.bottom : -Infinity, rack ? rack.bounds.bottom : -Infinity);
        presented.selectedToRackGapPx = selected && selected.fitBoundsApplied && Number.isFinite(rackBottom) ?
          selected.bounds.top - rackBottom : null;
        const selectedReady = selected && (scene.displayShelf === true || !rack || selected.extraction > 0.9 ?
          selected.textureLoaded : selected.actualSpineLoaded);
        if (!initialRackPresented && selected && rack && scene.displayShelf !== true) {
          // Keep the first visible rack together while cached textures reach the GPU.
          // On a cache miss, let slow or unavailable artwork fill in after the short deadline.
          if (!initialRackDeadline) {
            const waitMs = 120;
            initialRackDeadline = performance.now() + waitMs;
            initialRackTimer = setTimeout(requestDraw, waitMs + 10);
          }
          const visibleTexturesReady = presented.items.every(function (item) {
            const bounds = item.bounds;
            return bounds.right <= 0 || bounds.left >= width || bounds.bottom <= 0 || bounds.top >= height ||
              (item.textureLoaded && item.actualSpineLoaded);
          });
          if (!visibleTexturesReady && performance.now() < initialRackDeadline) return;
          initialRackPresented = selectedReady || performance.now() >= initialRackDeadline;
          if (initialRackPresented) clearTimeout(initialRackTimer);
        }
        // A painted CD rack can accept a late spine texture after the grace period.
        if (selectedReady || (initialRackPresented && selected && rack && scene.displayShelf !== true)) {
          notify("onPresented", presented.renderedRevision);
        }
      },
      snapshot: function () {
        return Object.assign({}, presented, {
          artworkPrewarm: {
            requested: prewarmedArtwork.length,
            ready: prewarmedArtwork.filter(function (entry) { return entry.record && entry.record.ready; }).length,
            decoding: Array.from(textures.values()).filter(function (record) { return !record.texture && !record.decoded && !record.failed; }).length,
            queuedUploads: Array.from(textures.values()).filter(function (record) { return record.decoded; }).length,
            uploadedThisFrame: uploadedThisFrame,
            textureCount: textures.size,
            textures: prewarmedArtwork.map(function (entry) {
              const record = entry.record;
              return {
                key: entry.input.key, expectedCoverKey: entry.input.coverKey,
                expectedRevision: finite(entry.input.textureRevision, -1),
                coverKey: record ? record.coverKey : null, revision: record ? record.revision : -1,
                ready: !!record && record.ready, textureId: record && record.texture ? record.id : 0,
                width: record ? record.width : 0, height: record ? record.height : 0,
                kind: record ? record.kind : "pending", uploadedFrame: record ? record.uploadedFrame : null
              };
            })
          },
          items: presented.photoCards ? presented.items : presented.items.map(function (item, index) {
            const instance = lastInstances[index];
            return Object.assign({}, item, {
              pickPoint: instance && instance.item.key === item.key ? visiblePickPoint(instance) : null
            });
          })
        });
      },
      dispose: function () {
        clearTimeout(initialRackTimer);
        clearTimeout(photoTimer);
        if (photos) photos.dispose();
        for (const buffer of buffers.values()) gl.deleteBuffer(buffer);
        for (const record of textures.values()) if (record.texture) gl.deleteTexture(record.texture);
        gl.deleteTexture(fallback.texture);
        gl.deleteProgram(program);
        textures.clear();
        buffers.clear();
      }
    };
  }

  window.SongDailyCD = {
    setScene: function (scene, displayFrame) {
      if (disposed || !scene || !Array.isArray(scene.items)) return;
      latestScene = scene;
      if (displayFrame === true) drawLatestScene();
      else requestDraw();
    },
    pause: function () {
      paused = true;
      if (animationFrame) cancelAnimationFrame(animationFrame);
      animationFrame = 0;
    },
    resume: function () { if (!disposed) { paused = false; requestDraw(); } },
    dispose: function () {
      if (disposed) return;
      window.SongDailyCD.pause();
      disposed = true;
      generation++;
      if (renderer && !contextLost) renderer.dispose();
      renderer = null;
      latestScene = null;
      lastInstances = [];
      presented = Object.assign({}, presented, { touchLight: null });
    },
    snapshot: function () {
      return JSON.parse(JSON.stringify(Object.assign({
        ready: !!renderer && !disposed && !contextLost,
        renderedFrame: renderedFrame, contextLost: contextLost, error: error
      }, renderer ? renderer.snapshot() : presented)));
    },
    pick: pick
  };

  canvas.addEventListener("webglcontextlost", function (event) {
    event.preventDefault();
    if (disposed) return;
    contextLost = true;
    generation++;
    renderer = null;
    lastInstances = [];
    presented = Object.assign({}, presented, { renderedRevision: -1, items: [], rack: null, selectionLight: null, touchLight: null });
    if (animationFrame) cancelAnimationFrame(animationFrame);
    animationFrame = 0;
    notify("onError", "context_lost");
  });
  canvas.addEventListener("webglcontextrestored", function () {
    if (disposed || !modelData) return;
    contextLost = false;
    try {
      renderer = createRenderer(modelData);
      error = null;
      notify("onReady");
      requestDraw();
    } catch (_) { fail("context_restore"); }
  });
  window.addEventListener("resize", requestDraw);

  async function start() {
    try {
      gl = canvas.getContext("webgl", { alpha: true, antialias: true, preserveDrawingBuffer: false });
      if (!gl) { fail("webgl_unavailable"); return; }
      const response = await fetch("model.glb", { credentials: "omit" });
      if (!response.ok) { fail("model_load"); return; }
      modelData = readModel(new Uint8Array(await response.arrayBuffer()));
      if (disposed) return;
      renderer = createRenderer(modelData);
      notify("onReady");
      requestDraw();
    } catch (_) { fail("initialize"); }
  }
  start();
})();
