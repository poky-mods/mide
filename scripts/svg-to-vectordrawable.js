#!/usr/bin/env node
/**
 * Converts the scraped allsvgicons SVGs (scratch/svg/*.svg) into Android
 * VectorDrawable XML resources (app/src/main/res/drawable/ic_file_type_*.xml).
 *
 * Handles: viewBox, inherited styles, defs/id lookup, <use> expansion,
 * affine transforms (matrix/translate/scale/rotate), SVG path commands
 * including arcs (converted to cubics), gradients (flattened to average stop
 * color), clipPath and mask (flattened to a clip-path), and basic shapes.
 *
 * Usage: node scripts/svg-to-vectordrawable.js
 */
const fs = require('fs');
const path = require('path');

const IN_DIR = path.join(__dirname, '..', 'scratch', 'svg');
const OUT_DIR = path.join(__dirname, '..', 'app', 'src', 'main', 'res', 'drawable');

/* ---------- minimal XML parser ---------- */
function decodeEntities(s) {
  return s.replace(/&(quot|apos|amp|lt|gt|#\d+|#x[0-9a-fA-F]+);/g, (_, e) => {
    if (e === 'quot') return '"';
    if (e === 'apos') return "'";
    if (e === 'amp') return '&';
    if (e === 'lt') return '<';
    if (e === 'gt') return '>';
    if (e.startsWith('#x')) return String.fromCodePoint(parseInt(e.slice(2), 16));
    return String.fromCodePoint(parseInt(e.slice(1), 10));
  });
}

function parseXml(text) {
  const root = { tag: '#root', attrs: {}, children: [] };
  const stack = [root];
  for (const m of text.matchAll(/<[^>]+>/g)) {
    const raw = m[0].slice(1, -1).trim();
    if (!raw || raw.startsWith('?') || raw.startsWith('!')) continue;
    if (raw.startsWith('/')) {
      if (stack.length > 1) stack.pop();
      continue;
    }
    const selfClose = raw.endsWith('/');
    const body = selfClose ? raw.slice(0, -1).trim() : raw;
    const sp = body.search(/\s/);
    const tag = sp < 0 ? body : body.slice(0, sp);
    const attrStr = sp < 0 ? '' : body.slice(sp);
    const attrs = {};
    for (const a of attrStr.matchAll(/([a-zA-Z_:][\w:.-]*)\s*=\s*("([^"]*)"|'([^']*)')/g)) {
      attrs[a[1]] = decodeEntities(a[3] ?? a[4]);
    }
    const node = { tag, attrs, children: [] };
    stack[stack.length - 1].children.push(node);
    if (!selfClose && !text.slice(m.index + m[0].length).startsWith(`</${tag}`)) stack.push(node);
  }
  return root;
}

/* ---------- affine matrices: [a,b,c,d,e,f] ---------- */
const IDENTITY = [1, 0, 0, 1, 0, 0];
function compose(p, c) {
  return [
    p[0] * c[0] + p[2] * c[1],
    p[1] * c[0] + p[3] * c[1],
    p[0] * c[2] + p[2] * c[3],
    p[1] * c[2] + p[3] * c[3],
    p[0] * c[4] + p[2] * c[5] + p[4],
    p[1] * c[4] + p[3] * c[5] + p[5],
  ];
}
function applyPt(m, x, y) {
  return [m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5]];
}
function parseTransform(str) {
  let m = IDENTITY;
  if (!str) return m;
  for (const call of str.matchAll(/([a-zA-Z]+)\s*\(([^)]*)\)/g)) {
    const fn = call[1];
    const v = call[2].trim().split(/[\s,]+/).map(Number).filter(n => !Number.isNaN(n));
    let op = IDENTITY;
    if (fn === 'translate') op = [1, 0, 0, 1, v[0] || 0, v[1] || 0];
    else if (fn === 'scale') {
      const sx = v[0] ?? 1, sy = v[1] ?? sx;
      op = [sx, 0, 0, sy, 0, 0];
    } else if (fn === 'rotate') {
      const rad = (v[0] || 0) * Math.PI / 180;
      const cos = Math.cos(rad), sin = Math.sin(rad);
      const rot = [cos, sin, -sin, cos, 0, 0];
      const cx = v[1] || 0, cy = v[2] || 0;
      if (cx || cy) op = compose(compose([1, 0, 0, 1, cx, cy], rot), [1, 0, 0, 1, -cx, -cy]);
      else op = rot;
    } else if (fn === 'matrix' && v.length >= 6) op = v.slice(0, 6);
    m = compose(m, op);
  }
  return m;
}

/* ---------- SVG path parsing, absolute conversion, arc -> cubic ---------- */
const NUM = '[-+]?(?:\\d*\\.\\d+|\\d+\\.?)(?:[eE][-+]?\\d+)?';
const TOKEN = new RegExp(`[MmLlHhVvCcSsQqTtAaZz]|${NUM}`, 'g');
const fmt = n => {
  const v = Number(n.toFixed(3));
  return Object.is(v, -0) ? '0' : String(v);
};

function arcToCubics(x1, y1, rx, ry, phiDeg, large, sweep, x2, y2) {
  if (rx === 0 || ry === 0 || (x1 === x2 && y1 === y2)) return [[x2, y2, x2, y2, x2, y2]];
  rx = Math.abs(rx); ry = Math.abs(ry);
  const phi = phiDeg * Math.PI / 180;
  const cos = Math.cos(phi), sin = Math.sin(phi);
  const dx2 = (x1 - x2) / 2, dy2 = (y1 - y2) / 2;
  const x1p = cos * dx2 + sin * dy2;
  const y1p = -sin * dx2 + cos * dy2;
  const lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry);
  if (lambda > 1) { const s = Math.sqrt(lambda); rx *= s; ry *= s; }
  const num = Math.max(0, rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p);
  const den = rx * rx * y1p * y1p + ry * ry * x1p * x1p;
  const coef = (large === sweep ? -1 : 1) * Math.sqrt(den ? num / den : 0);
  const cxp = coef * (rx * y1p) / ry;
  const cyp = coef * (-ry * x1p) / rx;
  const cx = cos * cxp - sin * cyp + (x1 + x2) / 2;
  const cy = sin * cxp + cos * cyp + (y1 + y2) / 2;
  const ux = (x1p - cxp) / rx, uy = (y1p - cyp) / ry;
  const vx = (-x1p - cxp) / rx, vy = (-y1p - cyp) / ry;
  const ang = (ax, ay, bx, by) => {
    let d = Math.acos(Math.max(-1, Math.min(1, (ax * bx + ay * by) / (Math.hypot(ax, ay) * Math.hypot(bx, by) || 1))));
    if (ax * by - ay * bx < 0) d = -d;
    return d;
  };
  let dTheta = ang(ux, uy, vx, vy);
  if (!sweep && dTheta > 0) dTheta -= 2 * Math.PI;
  if (sweep && dTheta < 0) dTheta += 2 * Math.PI;
  const segs = Math.max(1, Math.ceil(Math.abs(dTheta) / (Math.PI / 2)));
  const step = dTheta / segs;
  const alpha = (4 / 3) * Math.tan(step / 4);
  const out = [];
  let t1 = ang(1, 0, ux, uy);
  for (let i = 0; i < segs; i++) {
    const t2 = t1 + step;
    const p = t => [
      cx + cos * rx * Math.cos(t) - sin * ry * Math.sin(t),
      cy + sin * rx * Math.cos(t) + cos * ry * Math.sin(t),
    ];
    const dp = t => [
      -cos * rx * Math.sin(t) - sin * ry * Math.cos(t),
      -sin * rx * Math.sin(t) + cos * ry * Math.cos(t),
    ];
    const [px, py] = p(t1), [qx, qy] = p(t2);
    const [dpx, dpy] = dp(t1), [dqx, dqy] = dp(t2);
    out.push([
      px + alpha * dpx, py + alpha * dpy,
      qx - alpha * dqx, qy - alpha * dqy,
      qx, qy,
    ]);
    t1 = t2;
  }
  return out;
}

/** Converts an SVG d attribute into transformed Android pathData (M/L/C/Q/Z). */
function convertPath(d, m) {
  if (!d) return '';
  const tokens = d.match(TOKEN) || [];
  const out = [];
  let i = 0, cmd = '', cx = 0, cy = 0, sx = 0, sy = 0, lastCtrl = null, prevCmd = '';
  const push = (kind, pts) => {
    const t = pts.map(([x, y]) => applyPt(m, x, y));
    out.push(kind + t.map(([x, y]) => `${fmt(x)} ${fmt(y)}`).join(' '));
  };
  const num = () => Number(tokens[i++]);
  while (i < tokens.length) {
    if (/^[A-Za-z]$/.test(tokens[i])) cmd = tokens[i++];
    else if (!cmd) break;
    const rel = cmd === cmd.toLowerCase();
    const C = cmd.toUpperCase();
    if (C === 'Z') {
      push('Z', []); cx = sx; cy = sy; lastCtrl = null; prevCmd = C;
      cmd = rel ? 'l' : 'L';
      continue;
    }
    if (C === 'M') {
      let x = num(), y = num();
      if (rel) { x += cx; y += cy; }
      push('M', [[x, y]]);
      cx = x; cy = y; sx = x; sy = y; lastCtrl = null;
      cmd = rel ? 'l' : 'L'; prevCmd = C; continue;
    }
    if (C === 'L' || C === 'H' || C === 'V') {
      let x = cx, y = cy;
      if (C === 'H') { x = num(); if (rel) x += cx; }
      else if (C === 'V') { y = num(); if (rel) y += cy; }
      else { x = num(); y = num(); if (rel) { x += cx; y += cy; } }
      push('L', [[x, y]]);
      cx = x; cy = y; lastCtrl = null; prevCmd = C; continue;
    }
    if (C === 'C' || C === 'S') {
      let x1, y1, x2, y2, x, y;
      if (C === 'C') {
        x1 = num(); y1 = num(); x2 = num(); y2 = num(); x = num(); y = num();
        if (rel) { x1 += cx; y1 += cy; x2 += cx; y2 += cy; x += cx; y += cy; }
      } else {
        x1 = (prevCmd === 'C' || prevCmd === 'S') && lastCtrl ? 2 * cx - lastCtrl[0] : cx;
        y1 = (prevCmd === 'C' || prevCmd === 'S') && lastCtrl ? 2 * cy - lastCtrl[1] : cy;
        x2 = num(); y2 = num(); x = num(); y = num();
        if (rel) { x2 += cx; y2 += cy; x += cx; y += cy; }
      }
      push('C', [[x1, y1], [x2, y2], [x, y]]);
      lastCtrl = [x2, y2]; cx = x; cy = y; prevCmd = C; continue;
    }
    if (C === 'Q' || C === 'T') {
      let x1, y1, x, y;
      if (C === 'Q') {
        x1 = num(); y1 = num(); x = num(); y = num();
        if (rel) { x1 += cx; y1 += cy; x += cx; y += cy; }
      } else {
        x1 = (prevCmd === 'Q' || prevCmd === 'T') && lastCtrl ? 2 * cx - lastCtrl[0] : cx;
        y1 = (prevCmd === 'Q' || prevCmd === 'T') && lastCtrl ? 2 * cy - lastCtrl[1] : cy;
        x = num(); y = num();
        if (rel) { x += cx; y += cy; }
      }
      push('Q', [[x1, y1], [x, y]]);
      lastCtrl = [x1, y1]; cx = x; cy = y; prevCmd = C; continue;
    }
    if (C === 'A') {
      const rx = num(), ry = num(), rot = num(), large = num(), sweep = num();
      let x = num(), y = num();
      if (rel) { x += cx; y += cy; }
      for (const c of arcToCubics(cx, cy, rx, ry, rot, !!large, !!sweep, x, y)) {
        push('C', [[c[0], c[1]], [c[2], c[3]], [c[4], c[5]]]);
      }
      cx = x; cy = y; lastCtrl = null; prevCmd = C; continue;
    }
    break;
  }
  return out.join(' ');
}

/* ---------- colors ---------- */
const NAMED = {
  none: null, transparent: null,
  white: '#FFFFFFFF', black: '#FF000000', red: '#FFFF0000', green: '#FF008000',
  blue: '#FF0000FF', yellow: '#FFFFFF00', gray: '#FF808080', grey: '#FF808080',
  silver: '#FFC0C0C0', orange: '#FFFFA500', purple: '#FF800080', cyan: '#FF00FFFF',
};
function parseColor(v) {
  if (!v) return null;
  v = v.trim().toLowerCase();
  if (v in NAMED) return NAMED[v];
  if (v.startsWith('url(') || v.startsWith('#') === false && !v.startsWith('rgb')) return null;
  if (v.startsWith('#')) {
    let h = v.slice(1);
    if (h.length === 3 || h.length === 4) h = [...h].map(c => c + c).join('');
    if (h.length === 6) h = 'ff' + h;
    else if (h.length === 8) h = h.slice(6, 8) + h.slice(0, 6); // SVG #RRGGBBAA -> Android #AARRGGBB
    return /^[0-9a-f]{8}$/.test(h) ? '#' + h.toUpperCase() : null;
  }
  const m = v.match(/^rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)\s*(?:,\s*([\d.]+))?\s*\)$/);
  if (!m) return null;
  const a = m[4] === undefined ? 255 : Math.round(Number(m[4]) * 255);
  const hex = [a, ...m.slice(1, 4).map(n => Math.round(Number(n)))].map(n => n.toString(16).padStart(2, '0')).join('');
  return '#' + hex.toUpperCase();
}
function withAlpha(argb, factor) {
  if (!argb || factor >= 0.999) return argb;
  const a = Math.round(parseInt(argb.slice(1, 3), 16) * factor);
  return '#' + a.toString(16).padStart(2, '0') + argb.slice(3);
}

/* ---------- flattening ---------- */
function collectById(root) {
  const map = new Map();
  const walk = node => {
    if (node.attrs && node.attrs.id) map.set(node.attrs.id, node);
    for (const c of node.children || []) walk(c);
  };
  walk(root);
  return map;
}

function shapePath(node) {
  const a = node.attrs;
  if (node.tag === 'path') return a.d || '';
  if (node.tag === 'rect') {
    const x = +a.x || 0, y = +a.y || 0, w = +a.width || 0, h = +a.height || 0;
    if (w <= 0 || h <= 0) return '';
    const r = Math.min(+a.rx || +a.ry || 0, w / 2, h / 2);
    if (!r) return `M${x} ${y}h${w}v${h}h${-w}Z`;
    return `M${x + r} ${y}h${w - 2 * r}a${r} ${r} 0 0 1 ${r} ${r}v${h - 2 * r}a${r} ${r} 0 0 1 ${-r} ${r}h${-(w - 2 * r)}a${r} ${r} 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a${r} ${r} 0 0 1 ${r} ${-r}Z`;
  }
  if (node.tag === 'circle') {
    const cx = +a.cx || 0, cy = +a.cy || 0, r = +a.r || 0;
    if (r <= 0) return '';
    return `M${cx - r} ${cy}a${r} ${r} 0 1 0 ${2 * r} 0a${r} ${r} 0 1 0 ${-2 * r} 0Z`;
  }
  if (node.tag === 'ellipse') {
    const cx = +a.cx || 0, cy = +a.cy || 0, rx = +a.rx || 0, ry = +a.ry || 0;
    if (rx <= 0 || ry <= 0) return '';
    return `M${cx - rx} ${cy}a${rx} ${ry} 0 1 0 ${2 * rx} 0a${rx} ${ry} 0 1 0 ${-2 * rx} 0Z`;
  }
  return '';
}

function gradientColor(refs, url) {
  const id = (url || '').match(/^url\(#(.+)\)$/)?.[1];
  if (!id) return null;
  const grad = refs.get(id);
  if (!grad) return null;
  const stops = grad.children.filter(c => c.tag === 'stop');
  if (!stops.length) return null;
  let r = 0, g = 0, b = 0, a = 0, total = 0;
  for (const s of stops) {
    const col = parseColor(s.attrs['stop-color']);
    if (!col) continue;
    const w = s.attrs.offset ? parseFloat(s.attrs.offset) : 1;
    const weight = Math.max(0.01, w);
    r += parseInt(col.slice(3, 5), 16) * weight;
    g += parseInt(col.slice(5, 7), 16) * weight;
    b += parseInt(col.slice(7, 9), 16) * weight;
    a += parseInt(col.slice(1, 3), 16) * weight;
    total += weight;
  }
  if (!total) return null;
  const hex = [a, r, g, b].map(v => Math.round(v / total).toString(16).padStart(2, '0')).join('');
  return '#' + hex.toUpperCase();
}

function clipDataFor(refs, url, matrix) {
  const id = (url || '').match(/^url\(#(.+)\)$/)?.[1];
  if (!id) return '';
  const node = refs.get(id);
  if (!node) return '';
  const parts = [];
  const collect = (n, mat) => {
    const m = compose(mat, parseTransform(n.attrs.transform));
    if (n.tag === 'use') {
      const target = refs.get((n.attrs.href || '').replace(/^#/, ''));
      if (target) {
        const um = compose(m, [1, 0, 0, 1, +n.attrs.x || 0, +n.attrs.y || 0]);
        collect(target, um);
      }
    } else {
      const d = shapePath(n);
      if (d) parts.push(convertPath(d, m));
    }
    for (const c of n.children || []) collect(c, m);
  };
  for (const c of node.children || []) collect(c, matrix);
  return parts.filter(Boolean).join(' ');
}

function toVectorDrawable(svgText, name) {
  const root = parseXml(svgText);
  const svg = root.children.find(c => c.tag === 'svg');
  if (!svg) throw new Error('no <svg> root');
  const vb = (svg.attrs.viewBox || '0 0 32 32').trim().split(/[\s,]+/).map(Number);
  const [minX, minY, vw, vh] = vb.length === 4 ? vb : [0, 0, 32, 32];
  const refs = collectById(root);
  const rootMat = compose([1, 0, 0, 1, -minX, -minY], parseTransform(svg.attrs.transform));
  const paths = [];

  const flatten = (node, mat, style, depth) => {
    if (depth > 24) return;
    if (['defs', 'clipPath', 'mask', 'filter', 'linearGradient', 'radialGradient', 'symbol', 'metadata', 'title', 'desc'].includes(node.tag)) return;
    const a = node.attrs || {};
    const m = compose(mat, parseTransform(a.transform));
    const s = {
      fill: a.fill ?? style.fill,
      fillOpacity: a['fill-opacity'] !== undefined ? +a['fill-opacity'] : style.fillOpacity,
      fillRule: a['fill-rule'] ?? style.fillRule,
      stroke: a.stroke ?? style.stroke,
      strokeWidth: a['stroke-width'] !== undefined ? +a['stroke-width'] : style.strokeWidth,
      strokeOpacity: a['stroke-opacity'] !== undefined ? +a['stroke-opacity'] : style.strokeOpacity,
      strokeLinecap: a['stroke-linecap'] ?? style.strokeLinecap,
      strokeLinejoin: a['stroke-linejoin'] ?? style.strokeLinejoin,
      strokeMiterlimit: a['stroke-miterlimit'] ?? style.strokeMiterlimit,
      opacity: style.opacity * (a.opacity !== undefined ? +a.opacity : 1),
      clipPath: a['clip-path'] ?? style.clipPath,
      mask: a.mask ?? style.mask,
    };
    if (node.tag === 'use') {
      const target = refs.get((a.href || a['xlink:href'] || '').replace(/^#/, ''));
      if (target) {
        const um = compose(m, [1, 0, 0, 1, +a.x || 0, +a.y || 0]);
        flatten(target, um, s, depth + 1);
      }
      return;
    }
    if (['path', 'rect', 'circle', 'ellipse'].includes(node.tag)) {
      const d = shapePath(node);
      if (!d) return;
      const pd = convertPath(d, m);
      if (!pd) return;
      const fill = (a.fill || a.fill === 'none') ? s.fill : s.fill;
      let fillColor = fill && fill.startsWith('url(') ? gradientColor(refs, fill) : parseColor(fill);
      if (fillColor) fillColor = withAlpha(fillColor, s.fillOpacity * s.opacity);
      let strokeColor = s.stroke && s.stroke.startsWith('url(') ? gradientColor(refs, s.stroke) : parseColor(s.stroke);
      if (strokeColor) strokeColor = withAlpha(strokeColor, s.strokeOpacity * s.opacity);
      const clip = clipDataFor(refs, s.clipPath, m) || clipDataFor(refs, s.mask, m);
      if (!fillColor && !strokeColor) return;
      paths.push({ pd, fillColor, strokeColor, s, clip });
      return;
    }
    for (const c of node.children || []) flatten(c, m, s, depth + 1);
  };

  const baseStyle = {
    fill: '#FF000000', fillOpacity: 1, fillRule: 'nonZero',
    stroke: null, strokeWidth: 1, strokeOpacity: 1,
    strokeLinecap: 'butt', strokeLinejoin: 'miter', strokeMiterlimit: 4,
    opacity: 1, clipPath: '', mask: '',
  };
  for (const c of svg.children || []) flatten(c, rootMat, baseStyle, 0);

  const esc = v => String(v).replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;');
  const lines = [
    '<?xml version="1.0" encoding="utf-8"?>',
    '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
    `    android:width="24dp"`,
    `    android:height="24dp"`,
    `    android:viewportWidth="${fmt(vw)}"`,
    `    android:viewportHeight="${fmt(vh)}">`,
  ];
  for (const p of paths) {
    const wrap = !!p.clip;
    if (wrap) lines.push('    <group>');
    const indent = wrap ? '        ' : '    ';
    if (wrap) lines.push(`${indent}<clip-path android:pathData="${esc(p.clip)}" />`);
    const attrs = [`android:pathData="${esc(p.pd)}"`];
    if (p.fillColor) {
      attrs.push(`android:fillColor="${p.fillColor}"`);
      if (p.s.fillRule === 'evenodd') attrs.push('android:fillType="evenOdd"');
    } else attrs.push('android:fillColor="#00000000"');
    if (p.strokeColor) {
      attrs.push(`android:strokeColor="${p.strokeColor}"`);
      attrs.push(`android:strokeWidth="${fmt(Math.max(0.1, p.s.strokeWidth))}"`);
      if (p.s.strokeLinecap !== 'butt') attrs.push(`android:strokeLineCap="${p.s.strokeLinecap}"`);
      if (p.s.strokeLinejoin !== 'miter') attrs.push(`android:strokeLineJoin="${p.s.strokeLinejoin}"`);
      if (p.s.strokeMiterlimit) attrs.push(`android:strokeMiterLimit="${fmt(+p.s.strokeMiterlimit)}"`);
    }
    lines.push(`${indent}<path ${attrs.join('\n' + indent + '    ')} />`);
    if (wrap) lines.push('    </group>');
  }
  lines.push('</vector>');
  return { xml: lines.join('\n') + '\n', count: paths.length };
}

function main() {
  fs.mkdirSync(OUT_DIR, { recursive: true });
  const files = fs.readdirSync(IN_DIR).filter(f => f.endsWith('.svg')).sort();
  let ok = 0, empty = [];
  for (const f of files) {
    try {
      const { xml, count } = toVectorDrawable(fs.readFileSync(path.join(IN_DIR, f), 'utf8'), f);
      if (!count) { empty.push(f); continue; }
      const out = path.join(OUT_DIR, 'ic_' + f.replace(/\.svg$/, '').replace(/-/g, '_') + '.xml');
      fs.writeFileSync(out, xml);
      ok++;
    } catch (e) {
      console.error('ERROR', f, e.message);
    }
  }
  console.log(`Converted ${ok}/${files.length} SVGs to Android VectorDrawables in ${OUT_DIR}`);
  if (empty.length) console.log('Empty (skipped):', empty.join(', '));
}

main();
