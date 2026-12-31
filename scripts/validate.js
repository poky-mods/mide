const fs = require('fs'), path = require('path');
const dir = '/workspace/app/src/main/res/drawable';
const files = fs.readdirSync(dir).filter(f => f.startsWith('ic_file_type_'));
let bad = [];
for (const f of files) {
  const s = fs.readFileSync(path.join(dir, f), 'utf8');
  if (/NaN|Infinity|undefined|pathData=""/.test(s)) bad.push(f + ': invalid token');
  const nums = (s.match(/-?\d+(?:\.\d+)?/g) || []).map(Number);
  const pathNums = [...s.matchAll(/pathData="([^"]+)"/g)].flatMap(m => (m[1].match(/-?\d+(?:\.\d+)?/g) || []).map(Number));
  const max = Math.max(...pathNums, 0), min = Math.min(...pathNums, 0);
  if (max > 40 || min < -8) bad.push(`${f}: coords ${min}..${max}`);
  const open = (s.match(/<vector/g) || []).length, close = (s.match(/<\/vector>/g) || []).length;
  if (open !== close) bad.push(f + ': unbalanced vector');
}
console.log('checked', files.length, 'bad', bad.length);
console.log(bad.join('\n'));
