package ai.skydive.agent.holo

/**
 * Self-contained Iron-Man / Stark-style see-through glassmorphic HTML5 HUD engine.
 *
 * Includes:
 * - True transparent background (`0x00000000`) with chamfered neon-cyan glass cards & scanlines
 * - Pinch-to-zoom (0.65x..5.0x) + 2D pan matrix & tap-to-inspect crosshair readout
 * - 3 live SVG telemetry chart modes: BARS (glowing grid bars), WAVE (impulse line), RADAR (arc matrix)
 * - Live in-HUD data editor drawer + standalone `.html` export
 * - Dual-mode HTML5 Canvas photo-to-hologram shaders: Sobel Cyan Wireframe & Stark Scanline Dossier
 */
object HoloHudTemplate {

    val HTML_ENGINE: String = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=no" />
<style>
  :root {
    --cyan: #00F0FF;
    --cyan-dim: rgba(0, 240, 255, 0.24);
    --amber: #FF9E00;
    --red: #FF3B5C;
    --glass: rgba(3, 16, 28, 0.44);
    --glass-strong: rgba(4, 22, 38, 0.66);
    --text: #E8FFFF;
  }
  * { box-sizing: border-box; user-select: none; -webkit-tap-highlight-color: transparent; }
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%;
    background: transparent !important;
    overflow: hidden;
    font-family: 'Rajdhani', sans-serif;
    color: var(--text);
  }

  #hud-shell {
    position: absolute;
    inset: 8px;
    background: var(--glass);
    backdrop-filter: blur(8px);
    -webkit-backdrop-filter: blur(8px);
    border: 1px solid rgba(0, 240, 255, 0.58);
    clip-path: polygon(0 18px, 18px 0, calc(100% - 18px) 0, 100% 18px, 100% calc(100% - 18px), calc(100% - 18px) 100%, 18px 100%, 0 calc(100% - 18px));
    box-shadow: 0 0 28px rgba(0, 240, 255, 0.22), inset 0 0 24px rgba(0, 240, 255, 0.10);
    display: flex;
    flex-direction: column;
    overflow: hidden;
  }

  #hud-shell::before {
    content: "";
    position: absolute; inset: 0;
    background: repeating-linear-gradient(
      to bottom,
      rgba(0, 240, 255, 0.03) 0px,
      rgba(0, 240, 255, 0.03) 1px,
      transparent 2px,
      transparent 4px
    );
    pointer-events: none;
    z-index: 2;
  }
  .scan-beam {
    position: absolute; left: 0; right: 0; height: 2px;
    background: linear-gradient(90deg, transparent, var(--cyan), transparent);
    box-shadow: 0 0 12px var(--cyan);
    opacity: 0.45;
    animation: sweep 5s linear infinite;
    pointer-events: none;
    z-index: 3;
  }
  @keyframes sweep { 0% { top: 0%; } 100% { top: 100%; } }

  .hud-header {
    display: flex; align-items: center; justify-content: space-between;
    padding: 10px 14px 8px;
    border-bottom: 1px solid var(--cyan-dim);
    background: linear-gradient(90deg, rgba(0,240,255,0.14), transparent 70%);
    z-index: 5;
  }
  .code-tag {
    font-family: 'Share Tech Mono', monospace;
    font-size: 11px;
    color: var(--amber);
    letter-spacing: 1.4px;
    text-shadow: 0 0 8px rgba(255, 158, 0, 0.7);
  }
  .hud-title {
    font-family: 'Orbitron', sans-serif;
    font-size: 14px;
    font-weight: 800;
    letter-spacing: 1.3px;
    color: #FFFFFF;
    text-transform: uppercase;
    text-shadow: 0 0 12px var(--cyan);
  }
  .top-actions { display: flex; gap: 6px; align-items: center; }
  .holo-btn {
    background: rgba(0, 240, 255, 0.10);
    border: 1px solid rgba(0, 240, 255, 0.55);
    color: var(--cyan);
    font-family: 'Share Tech Mono', monospace;
    font-size: 10.5px;
    padding: 4px 8px;
    cursor: pointer;
    clip-path: polygon(6px 0, 100% 0, 100% calc(100% - 6px), calc(100% - 6px) 100%, 0 100%, 0 6px);
    text-shadow: 0 0 6px var(--cyan);
  }
  .holo-btn.active, .holo-btn:active {
    background: rgba(0, 240, 255, 0.34);
    color: #FFF;
  }
  .holo-btn.amber {
    border-color: var(--amber);
    color: var(--amber);
    text-shadow: 0 0 6px var(--amber);
  }

  .hero-strip {
    display: flex; align-items: center; justify-content: space-between;
    padding: 8px 14px;
    border-bottom: 1px dashed rgba(0, 240, 255, 0.22);
    z-index: 5;
  }
  .hero-num {
    font-family: 'Orbitron', sans-serif;
    font-size: 24px;
    font-weight: 900;
    color: var(--cyan);
    text-shadow: 0 0 16px rgba(0, 240, 255, 0.85);
    line-height: 1.05;
  }
  .hero-unit {
    font-family: 'Share Tech Mono', monospace;
    font-size: 10.5px;
    color: var(--amber);
    letter-spacing: 1.1px;
  }
  .arc-ring {
    width: 38px; height: 38px;
    border: 2px dashed var(--cyan);
    border-radius: 50%;
    box-shadow: 0 0 12px var(--cyan), inset 0 0 8px var(--cyan);
    animation: spin 9s linear infinite;
    position: relative;
  }
  .arc-ring::after {
    content: ""; position: absolute; inset: 7px;
    border: 1.5px solid var(--amber); border-radius: 50%;
  }
  @keyframes spin { 100% { transform: rotate(360deg); } }

  #viewport {
    position: relative;
    flex: 1;
    overflow: hidden;
    touch-action: none;
    z-index: 4;
  }
  #zoom-stage {
    width: 100%; height: 100%;
    transform-origin: 0 0;
    will-change: transform;
    padding: 10px 14px;
  }

  .grid-backdrop {
    background-image:
      linear-gradient(rgba(0, 240, 255, 0.10) 1px, transparent 1px),
      linear-gradient(90deg, rgba(0, 240, 255, 0.10) 1px, transparent 1px);
    background-size: 22px 22px;
    border: 1px solid rgba(0, 240, 255, 0.24);
    padding: 10px;
    position: relative;
  }

  #point-inspector {
    font-family: 'Share Tech Mono', monospace;
    font-size: 11.5px;
    padding: 6px 10px;
    margin-bottom: 8px;
    background: rgba(0, 240, 255, 0.12);
    border-left: 3px solid var(--amber);
    color: #FFF;
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
  }

  .intel-list {
    margin: 8px 0 0; padding: 0; list-style: none;
    font-size: 13px; line-height: 1.35;
  }
  .intel-list li {
    padding: 4px 0 4px 12px;
    position: relative;
    color: #D9FCFF;
    text-shadow: 0 1px 3px rgba(0,0,0,0.85);
  }
  .intel-list li::before {
    content: "▹"; position: absolute; left: 0; color: var(--amber);
  }

  .hud-footer {
    display: flex; flex-wrap: wrap; gap: 6px;
    align-items: center; justify-content: space-between;
    padding: 8px 12px;
    border-top: 1px solid var(--cyan-dim);
    background: var(--glass-strong);
    z-index: 6;
  }
  .zoom-readout {
    font-family: 'Share Tech Mono', monospace;
    font-size: 11px;
    color: var(--cyan);
  }

  #editor-drawer {
    display: none;
    position: absolute; left: 12px; right: 12px; bottom: 48px;
    background: rgba(3, 18, 32, 0.94);
    border: 1px solid var(--amber);
    padding: 10px;
    z-index: 20;
  }
  #editor-drawer input {
    background: rgba(0, 240, 255, 0.1);
    border: 1px solid var(--cyan);
    color: #FFF;
    font-family: 'Share Tech Mono', monospace;
    padding: 4px 6px;
    width: 28%;
    font-size: 12px;
  }

  #holo-image-wrap {
    display: none;
    text-align: center;
    position: relative;
  }
  #holo-canvas {
    max-width: 100%;
    max-height: 270px;
    border: 1px solid var(--cyan);
    box-shadow: 0 0 18px rgba(0, 240, 255, 0.35);
  }
</style>
</head>
<body>
<div id="hud-shell">
  <div class="scan-beam"></div>

  <div class="hud-header">
    <div>
      <div class="code-tag" id="hud-code">SYS.JRV // LIVE</div>
      <div class="hud-title" id="hud-title">HOLOGRAPHIC INTEL</div>
    </div>
    <div class="top-actions">
      <button class="holo-btn amber" onclick="enablePassThrough()" id="btn-pass">PASS-THRU</button>
      <button class="holo-btn" onclick="exportHtml()">.HTML</button>
      <button class="holo-btn amber" onclick="closeHud()">✕</button>
    </div>
  </div>

  <div class="hero-strip">
    <div>
      <div class="hero-num" id="hero-metric">--</div>
      <div class="hero-unit" id="hero-unit">AWAITING LIVE DATA</div>
    </div>
    <div style="display:flex; gap:6px; align-items:center;">
      <button class="holo-btn active" id="mode-bar" onclick="switchChartMode('BAR')">BARS</button>
      <button class="holo-btn" id="mode-line" onclick="switchChartMode('LINE')">WAVE</button>
      <button class="holo-btn" id="mode-radar" onclick="switchChartMode('RADAR')">RADAR</button>
      <div class="arc-ring"></div>
    </div>
  </div>

  <div id="viewport">
    <div id="zoom-stage">
      <div id="point-inspector">
        <span id="insp-label">TAP ANY NODE/BAR TO INSPECT</span>
        <span id="insp-val" style="color:var(--amber);font-weight:bold;">PINCH TO ZOOM</span>
      </div>

      <img id="source-hero" alt="" hidden style="width:100%;max-height:26vh;object-fit:contain;border-radius:10px;margin-bottom:10px">
      <div class="grid-backdrop" id="chart-box">
        <svg id="holo-svg" width="100%" height="215" viewBox="0 0 360 215"></svg>
      </div>

      <div id="holo-image-wrap" class="grid-backdrop">
        <div style="display:flex;justify-content:space-between;margin-bottom:6px;gap:4px;">
          <button class="holo-btn active" id="sh-wire" onclick="setPhotoShader('WIREFRAME')">CYAN WIREFRAME</button>
          <button class="holo-btn" id="sh-dos" onclick="setPhotoShader('DOSSIER')">STARK DOSSIER</button>
          <button class="holo-btn amber" onclick="requestAiHologram()">AI 3D HOLO</button>
        </div>
        <canvas id="holo-canvas"></canvas>
      </div>

      <ul class="intel-list" id="intel-bullets"></ul>
      <p id="grounded-sources" style="font:12px/1.5 system-ui;color:#bddee3;overflow-wrap:anywhere"></p>
    </div>
  </div>

  <div id="editor-drawer">
    <div class="code-tag" style="margin-bottom:6px;">LIVE TELEMETRY MODIFIER</div>
    <div style="display:flex; gap:6px; align-items:center;">
      <input id="ed-label" placeholder="Label" />
      <input id="ed-val" type="number" step="0.1" placeholder="Value" />
      <input id="ed-note" placeholder="Unit/Note" />
      <button class="holo-btn amber" onclick="applyManualPoint()">SET</button>
    </div>
  </div>

  <div class="hud-footer">
    <div style="display:flex; gap:5px;">
      <button class="holo-btn" onclick="stepZoom(1.25)">＋ ZOOM</button>
      <button class="holo-btn" onclick="stepZoom(0.8)">－</button>
      <button class="holo-btn" onclick="resetView()">1:1</button>
      <button class="holo-btn amber" onclick="toggleEditor()">MODIFY</button>
    </div>
    <div class="zoom-readout" id="zoom-txt">ZOOM: 1.00x</div>
  </div>
</div>

<script>
  var state = {
    title: "HOLOGRAPHIC INTEL",
    codeTag: "SYS.JRV // LIVE",
    heroMetric: "--",
    heroUnit: "AWAITING LIVE DATA",
    chartType: "BAR",
    series: [],
    bullets: [],
    rawPhotoImg: null,
    photoMode: "WIREFRAME"
  };

  function escHtml(s) {
    return String(s == null ? "" : s)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  var scale = 1, panX = 0, panY = 0;
  var startDist = 0, startScale = 1, lastTouchX = 0, lastTouchY = 0, isPanning = false;
  var vp = document.getElementById('viewport');
  var stage = document.getElementById('zoom-stage');

  function applyTransform() {
    stage.style.transform = 'translate(' + panX + 'px,' + panY + 'px) scale(' + scale + ')';
    document.getElementById('zoom-txt').textContent = 'ZOOM: ' + scale.toFixed(2) + 'x';
  }
  function stepZoom(factor) {
    scale = Math.min(5.0, Math.max(0.65, scale * factor));
    applyTransform();
  }
  function resetView() { scale = 1; panX = 0; panY = 0; applyTransform(); }

  vp.addEventListener('touchstart', function(e) {
    if (e.touches.length === 2) {
      var dx = e.touches[0].clientX - e.touches[1].clientX;
      var dy = e.touches[0].clientY - e.touches[1].clientY;
      startDist = Math.hypot(dx, dy);
      startScale = scale;
      isPanning = false;
    } else if (e.touches.length === 1) {
      isPanning = true;
      lastTouchX = e.touches[0].clientX;
      lastTouchY = e.touches[0].clientY;
    }
  }, { passive: true });

  vp.addEventListener('touchmove', function(e) {
    if (e.touches.length === 2 && startDist > 0) {
      var dx = e.touches[0].clientX - e.touches[1].clientX;
      var dy = e.touches[0].clientY - e.touches[1].clientY;
      var dist = Math.hypot(dx, dy);
      scale = Math.min(5.0, Math.max(0.65, startScale * (dist / startDist)));
      applyTransform();
    } else if (e.touches.length === 1 && isPanning) {
      panX += (e.touches[0].clientX - lastTouchX);
      panY += (e.touches[0].clientY - lastTouchY);
      lastTouchX = e.touches[0].clientX;
      lastTouchY = e.touches[0].clientY;
      applyTransform();
    }
  }, { passive: true });

  vp.addEventListener('touchend', function() { isPanning = false; startDist = 0; });

  function renderChart() {
    var svg = document.getElementById('holo-svg');
    var data = state.series || [];
    if (!data.length) {
      svg.innerHTML = '<text x="180" y="112" text-anchor="middle" fill="rgba(0,240,255,0.65)" font-family="Share Tech Mono" font-size="12">NO DATA POINTS YET</text>';
      return;
    }

    var vals = data.map(function(d) { return Math.abs(Number(d.value) || 0); });
    var maxVal = Math.max.apply(null, vals.concat([1])) * 1.15;

    var defs = '<defs>' +
      '<linearGradient id="cyanBar" x1="0" y1="0" x2="1" y2="0">' +
      '<stop offset="0%" stop-color="#005577" stop-opacity="0.45"/>' +
      '<stop offset="100%" stop-color="#00F0FF" stop-opacity="0.95"/>' +
      '</linearGradient>' +
      '<filter id="glow"><feGaussianBlur stdDeviation="2.5" result="b"/><feMerge><feMergeNode in="b"/><feMergeNode in="SourceGraphic"/></feMerge></filter>' +
      '</defs>';
    var html = defs;

    if (state.chartType === 'BAR') {
      var rowH = Math.min(34, 185 / data.length);
      data.forEach(function(item, i) {
        var y = 14 + i * rowH;
        var v = Number(item.value) || 0;
        var w = Math.max(8, (Math.abs(v) / maxVal) * 205);
        var code = String(Math.round(Math.abs(v) * 100)).padStart(4, '0');
        html += '<g onclick="inspectIndex(' + i + ')" style="cursor:pointer">' +
          '<text x="4" y="' + (y + 15) + '" fill="#E8FFFF" font-family="Share Tech Mono" font-size="10.5">' + escHtml(String(item.label).slice(0, 7)) + '</text>' +
          '<rect x="62" y="' + (y + 3) + '" width="215" height="' + (rowH - 10) + '" fill="rgba(0,240,255,0.06)" stroke="rgba(0,240,255,0.18)" stroke-dasharray="3,3"/>' +
          '<rect x="62" y="' + (y + 3) + '" width="' + w + '" height="' + (rowH - 10) + '" fill="url(#cyanBar)" filter="url(#glow)"/>' +
          '<text x="' + (68 + w) + '" y="' + (y + 15) + '" fill="#FF9E00" font-family="Orbitron" font-size="10.5" font-weight="700">' + escHtml(v + (item.unit || '')) + '</text>' +
          '<text x="322" y="' + (y + 14) + '" fill="rgba(0,240,255,0.45)" font-family="Share Tech Mono" font-size="9">' + code + '</text>' +
          '</g>';
      });
    } else if (state.chartType === 'LINE') {
      var stepX = data.length > 1 ? 276 / (data.length - 1) : 138;
      var pts = [];
      data.forEach(function(item, i) {
        var x = 42 + i * stepX;
        var y = 180 - ((Number(item.value) || 0) / maxVal) * 145;
        pts.push(x + ',' + y);
      });
      html += '<polyline fill="none" stroke="#00F0FF" stroke-width="2.5" filter="url(#glow)" points="' + pts.join(' ') + '"/>';
      data.forEach(function(item, i) {
        var x = 42 + i * stepX;
        var v = Number(item.value) || 0;
        var y = 180 - (v / maxVal) * 145;
        html += '<g onclick="inspectIndex(' + i + ')" style="cursor:pointer">' +
          '<line x1="' + x + '" y1="20" x2="' + x + '" y2="185" stroke="rgba(0,240,255,0.16)" stroke-dasharray="2,3"/>' +
          '<circle cx="' + x + '" cy="' + y + '" r="5" fill="#031626" stroke="#FF9E00" stroke-width="2.2" filter="url(#glow)"/>' +
          '<text x="' + x + '" y="' + (y - 10) + '" text-anchor="middle" fill="#00F0FF" font-family="Orbitron" font-size="9.5">' + escHtml(v + (item.unit || '')) + '</text>' +
          '<text x="' + x + '" y="202" text-anchor="middle" fill="#E8FFFF" font-family="Share Tech Mono" font-size="9.5">' + escHtml(String(item.label).slice(0, 7)) + '</text>' +
          '</g>';
      });
    } else {
      var cx = 180, cy = 108, rMax = 76;
      [0.35, 0.7, 1.0].forEach(function(f) {
        html += '<circle cx="' + cx + '" cy="' + cy + '" r="' + (rMax * f) + '" fill="none" stroke="rgba(0,240,255,0.25)" stroke-dasharray="3,3"/>';
      });
      var poly = [];
      data.forEach(function(item, i) {
        var ang = (Math.PI * 2 * i / data.length) - Math.PI / 2;
        var v = Number(item.value) || 0;
        var r = (Math.abs(v) / maxVal) * rMax;
        var px = cx + Math.cos(ang) * r;
        var py = cy + Math.sin(ang) * r;
        var lx = cx + Math.cos(ang) * (rMax + 20);
        var ly = cy + Math.sin(ang) * (rMax + 14);
        poly.push(px + ',' + py);
        html += '<line x1="' + cx + '" y1="' + cy + '" x2="' + (cx + Math.cos(ang) * rMax) + '" y2="' + (cy + Math.sin(ang) * rMax) + '" stroke="rgba(0,240,255,0.2)"/>';
        html += '<g onclick="inspectIndex(' + i + ')" style="cursor:pointer"><circle cx="' + px + '" cy="' + py + '" r="4.5" fill="#FF9E00"/>' +
          '<text x="' + lx + '" y="' + ly + '" text-anchor="middle" fill="#E8FFFF" font-family="Share Tech Mono" font-size="9.5">' + escHtml(String(item.label).slice(0, 6) + ':' + v) + '</text></g>';
      });
      html += '<polygon points="' + poly.join(' ') + '" fill="rgba(0,240,255,0.22)" stroke="#00F0FF" stroke-width="2" filter="url(#glow)"/>';
    }
    svg.innerHTML = html;
  }

  function inspectIndex(idx) {
    var item = state.series[idx];
    if (!item) return;
    var delta = "";
    if (idx > 0) {
      var prev = Number(state.series[idx - 1].value) || 0;
      var diff = (Number(item.value) || 0) - prev;
      delta = " (" + (diff >= 0 ? "+" : "") + diff.toFixed(1) + ")";
    }
    document.getElementById('insp-label').textContent = item.label + (item.note ? ' // ' + item.note : '');
    document.getElementById('insp-val').textContent = item.value + (item.unit || '') + delta;
  }

  function switchChartMode(mode) {
    state.chartType = mode;
    ['bar', 'line', 'radar'].forEach(function(m) {
      document.getElementById('mode-' + m).classList.toggle('active', m.toUpperCase() === mode);
    });
    document.getElementById('holo-image-wrap').style.display = 'none';
    document.getElementById('chart-box').style.display = 'block';
    renderChart();
  }

  function toggleEditor() {
    var el = document.getElementById('editor-drawer');
    el.style.display = (el.style.display === 'block') ? 'none' : 'block';
  }

  function applyManualPoint() {
    var lbl = document.getElementById('ed-label').value.trim();
    var val = parseFloat(document.getElementById('ed-val').value);
    var note = document.getElementById('ed-note').value.trim();
    if (!lbl || isNaN(val)) return;
    var existing = state.series.find(function(s) { return String(s.label).toLowerCase() === lbl.toLowerCase(); });
    if (existing) { existing.value = val; existing.note = note || existing.note; }
    else { state.series.push({ label: lbl, value: val, unit: note.length <= 3 ? note : '', note: note }); }
    renderChart();
    toggleEditor();
  }

  function processHologramCanvas() {
    if (!state.rawPhotoImg) return;
    var canvas = document.getElementById('holo-canvas');
    var ctx = canvas.getContext('2d');
    var maxW = 320;
    var ratio = Math.min(1, maxW / state.rawPhotoImg.width);
    var w = Math.max(1, Math.round(state.rawPhotoImg.width * ratio));
    var h = Math.max(1, Math.round(state.rawPhotoImg.height * ratio));
    canvas.width = w; canvas.height = h;

    ctx.drawImage(state.rawPhotoImg, 0, 0, w, h);
    var imgData = ctx.getImageData(0, 0, w, h);
    var src = imgData.data;
    var out = ctx.createImageData(w, h);
    var dst = out.data;

    if (state.photoMode === 'WIREFRAME') {
      var gray = new Float32Array(w * h);
      for (var i = 0; i < w * h; i++) {
        gray[i] = 0.299 * src[i*4] + 0.587 * src[i*4+1] + 0.114 * src[i*4+2];
      }
      for (var y = 1; y < h - 1; y++) {
        for (var x = 1; x < w - 1; x++) {
          var gx = -gray[(y-1)*w+(x-1)] + gray[(y-1)*w+(x+1)]
                   -2*gray[y*w+(x-1)]   + 2*gray[y*w+(x+1)]
                   -gray[(y+1)*w+(x-1)] + gray[(y+1)*w+(x+1)];
          var gy = -gray[(y-1)*w+(x-1)] - 2*gray[(y-1)*w+x] - gray[(y-1)*w+(x+1)]
                   +gray[(y+1)*w+(x-1)] + 2*gray[(y+1)*w+x] + gray[(y+1)*w+(x+1)];
          var mag = Math.min(255, Math.hypot(gx, gy));
          var idx = (y * w + x) * 4;
          var baseGlow = gray[y*w+x] * 0.18;
          dst[idx]     = Math.min(255, mag * 0.12);
          dst[idx + 1] = Math.min(255, mag * 0.92 + baseGlow);
          dst[idx + 2] = Math.min(255, mag * 1.15 + baseGlow * 1.4);
          dst[idx + 3] = mag > 26 ? 235 : 95;
        }
      }
    } else {
      for (var p = 0; p < w * h; p++) {
        var row = Math.floor(p / w);
        var lum = 0.3 * src[p*4] + 0.59 * src[p*4+1] + 0.11 * src[p*4+2];
        var scan = (row % 3 === 0) ? 0.62 : 1.05;
        dst[p*4]     = Math.min(255, lum * 0.18 * scan);
        dst[p*4 + 1] = Math.min(255, lum * 0.92 * scan);
        dst[p*4 + 2] = Math.min(255, (lum * 1.15 + 35) * scan);
        dst[p*4 + 3] = 215;
      }
    }
    ctx.putImageData(out, 0, 0);
  }

  function setPhotoShader(mode) {
    state.photoMode = mode;
    document.getElementById('sh-wire').classList.toggle('active', mode === 'WIREFRAME');
    document.getElementById('sh-dos').classList.toggle('active', mode === 'DOSSIER');
    processHologramCanvas();
  }

  window.JarvisHUD = {
    loadResearch: function(payload) {
      document.getElementById('holo-image-wrap').style.display = 'none';
      document.getElementById('chart-box').style.display = 'block';
      var hero = document.getElementById('source-hero');
      hero.hidden = !String(payload.image || '').startsWith('data:image/jpeg;base64,');
      if (!hero.hidden) { hero.src=payload.image; hero.alt=payload.title || ''; } else hero.removeAttribute('src');
      document.getElementById('grounded-sources').textContent = (payload.sources || []).map(function(s){return s.title;}).join(' · ');
      state.title = payload.title || state.title;
      state.codeTag = payload.codeTag || 'SYS.JRV // LIVE-INTEL';
      state.heroMetric = payload.heroMetric || '--';
      state.heroUnit = payload.heroUnit || '';
      state.chartType = (payload.chartType || 'BAR').toUpperCase();
      state.series = Array.isArray(payload.series) ? payload.series : [];
      state.bullets = Array.isArray(payload.bullets) ? payload.bullets : [];

      document.getElementById('hud-title').textContent = state.title;
      document.getElementById('hud-code').textContent = state.codeTag;
      document.getElementById('hero-metric').textContent = state.heroMetric;
      document.getElementById('hero-unit').textContent = state.heroUnit;

      var ul = document.getElementById('intel-bullets');
      ul.innerHTML = '';
      state.bullets.forEach(function(b) {
        var li = document.createElement('li');
        li.textContent = b;
        ul.appendChild(li);
      });
      resetView();
      switchChartMode(state.chartType);
      if (state.series.length > 0) inspectIndex(state.series.length - 1);
      else document.getElementById('chart-box').style.display='none';
      document.getElementById('point-inspector').style.display=state.series.length ? 'flex' : 'none';
    },

    applyPatch: function(patch) {
      if (patch.chartType) switchChartMode(String(patch.chartType).toUpperCase());
      if (patch.zoom != null) { scale = Math.min(5.0, Math.max(0.65, Number(patch.zoom))); applyTransform(); }
      if (patch.upsertPoint) {
        var pt = patch.upsertPoint;
        var found = state.series.find(function(s) { return String(s.label).toLowerCase() === String(pt.label).toLowerCase(); });
        if (found) { found.value = pt.value; found.note = pt.note || found.note; }
        else { state.series.push(pt); }
        renderChart();
      }
    },

    loadHologramPhoto: function(base64DataUri, titleText, directAiRender) {
      document.getElementById('source-hero').hidden=true;
      document.getElementById('grounded-sources').textContent='';
      document.getElementById('chart-box').style.display = 'none';
      document.getElementById('holo-image-wrap').style.display = 'block';
      document.getElementById('hud-title').textContent = titleText || 'BIOMETRIC HOLOGRAM';
      document.getElementById('hero-metric').textContent = directAiRender ? '3D AI MESH' : 'WIREFRAME';
      document.getElementById('hero-unit').textContent = 'HOLOGRAPHIC MATRIX ACTIVE';

      var img = new Image();
      img.onload = function() {
        state.rawPhotoImg = img;
        if (directAiRender) {
          var c = document.getElementById('holo-canvas');
          c.width = img.width; c.height = img.height;
          c.getContext('2d').drawImage(img, 0, 0);
        } else {
          processHologramCanvas();
        }
      };
      img.src = base64DataUri;
    }
  };

  function enablePassThrough() {
    if (window.AndroidHoloBridge) window.AndroidHoloBridge.setTouchPassThrough(true);
  }
  function exportHtml() {
    if (window.AndroidHoloBridge) {
      window.AndroidHoloBridge.saveStandaloneHtml(document.documentElement.outerHTML, state.title);
    }
  }
  function requestAiHologram() {
    if (window.AndroidHoloBridge) window.AndroidHoloBridge.triggerCloudAiHologram();
  }
  function closeHud() {
    if (window.AndroidHoloBridge) window.AndroidHoloBridge.dismissOverlay();
  }

  renderChart();
</script>
</body>
</html>
    """.trimIndent()
}
