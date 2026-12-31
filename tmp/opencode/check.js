const fs = require('fs'), path = require('path');
const root = '/workspace/app/src/main/kotlin';
const files = {};
function walk(dir) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p);
    else if (e.name.endsWith('.kt')) files[p] = fs.readFileSync(p, 'utf8');
  }
}
walk(root);
const symbols = new Set();
for (const [p, txt] of Object.entries(files)) {
  const pm = txt.match(/^package\s+([\w.]+)/m);
  if (!pm) continue;
  const re = /^(?:class|object|interface|data class|sealed interface|sealed class|enum class|typealias|fun|val|const val)\s+(\w+)/gm;
  let m;
  while ((m = re.exec(txt))) { symbols.add(pm[1] + '.' + m[1]); symbols.add(m[1]); }
}
const bad = [];
for (const [p, txt] of Object.entries(files)) {
  let m, impRe = /^import\s+([\w.]+)/gm;
  while ((m = impRe.exec(txt))) {
    const imp = m[1];
    if (/^(java|javax|kotlin|kotlinx|android|androidx|com|io|net|org)\./.test(imp) || imp.endsWith('.*')) continue;
    if (!symbols.has(imp) && !symbols.has(imp.split('.').pop())) bad.push([path.relative(root, p), 'UNRESOLVED IMPORT ' + imp]);
  }
  let depth = 0, instr = null, esc = false, lineComment = false, block = false;
  for (let i = 0; i < txt.length; i++) {
    const c = txt[i], n = txt[i + 1] || '';
    if (lineComment) { if (c === '\n') lineComment = false; continue; }
    if (block) { if (c === '*' && n === '/') { block = false; i++; } continue; }
    if (instr) { if (esc) esc = false; else if (c === '\\') esc = true; else if (c === instr) instr = null; continue; }
    if (c === '/' && n === '/') { lineComment = true; i++; continue; }
    if (c === '/' && n === '*') { block = true; i++; continue; }
    if (c === '"' || c === "'") { instr = c; continue; }
    if (c === '{') depth++;
    else if (c === '}') { depth--; if (depth < 0) { bad.push([path.relative(root, p), 'EXTRA CLOSING BRACE']); depth = 0; } }
  }
  if (depth !== 0) bad.push([path.relative(root, p), 'UNBALANCED BRACES ' + depth]);
}
console.log('Kotlin files:', Object.keys(files).length);
for (const b of bad) console.log('ISSUE', b[0], b[1]);
if (!bad.length) console.log('OK: all project imports resolve and braces balanced');
