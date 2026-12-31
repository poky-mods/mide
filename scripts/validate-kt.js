const fs = require('fs'), path = require('path');
const drawables = new Set(fs.readdirSync('/workspace/app/src/main/res/drawable').map(f => f.replace(/\.xml$/, '')));
const ktRoot = '/workspace/app/src/main/kotlin';
let missing = [], checked = 0;
function walk(dir) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p);
    else if (e.name.endsWith('.kt')) {
      const txt = fs.readFileSync(p, 'utf8');
      for (const m of txt.matchAll(/R\.drawable\.(\w+)/g)) {
        checked++;
        if (!drawables.has(m[1])) missing.push(path.relative(ktRoot, p) + ': ' + m[1]);
      }
      let depth = 0, str = null, esc = false, lc = false, bc = false;
      for (let i = 0; i < txt.length; i++) {
        const c = txt[i], n = txt[i + 1] || '';
        if (lc) { if (c === '\n') lc = false; continue; }
        if (bc) { if (c === '*' && n === '/') { bc = false; i++; } continue; }
        if (str) { if (esc) esc = false; else if (c === '\\') esc = true; else if (c === str) str = null; continue; }
        if (c === '/' && n === '/') { lc = true; i++; continue; }
        if (c === '/' && n === '*') { bc = true; i++; continue; }
        if (c === '"' || c === "'") { str = c; continue; }
        if (c === '{') depth++;
        else if (c === '}') { depth--; if (depth < 0) { missing.push(path.relative(ktRoot, p) + ': extra }'); depth = 0; } }
      }
      if (depth) missing.push(path.relative(ktRoot, p) + ': unbalanced braces ' + depth);
    }
  }
}
walk(ktRoot);
console.log('drawable refs checked', checked, 'issues', missing.length);
console.log(missing.join('\n'));
