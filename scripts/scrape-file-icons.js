#!/usr/bin/env node
/**
 * Web scraper for allsvgicons.com file-type icons (vscode-icons pack).
 * Reads the pack page's embedded icon-name catalog, then downloads each
 * https://i.allsvgicons.com/vscode-icons/<name>.svg into scratch/svg/.
 *
 * Usage: node scripts/scrape-file-icons.js
 * Then:  node scripts/svg-to-vectordrawable.js
 */
const fs = require('fs');
const path = require('path');

const PACK = 'vscode-icons';
const PACK_URL = `https://allsvgicons.com/pack/${PACK}/`;
const CDN = `https://i.allsvgicons.com/${PACK}`;
const OUT = path.join(__dirname, '..', 'scratch', 'svg');
const CONCURRENCY = 8;
const TIMEOUT_MS = 15000;

async function fetchText(url) {
  const res = await fetch(url, { signal: AbortSignal.timeout(TIMEOUT_MS) });
  if (!res.ok) throw new Error(`${res.status} ${url}`);
  return res.text();
}

function extractNames(html) {
  const m = html.match(/&quot;iconNamesByCategory&quot;:\[0,\{([\s\S]*?)\}\]/);
  if (!m) throw new Error('Could not find iconNamesByCategory in pack page');
  return [...new Set(
    m[1].replace(/&quot;/g, '"').split(',')
      .map(s => s.replace(/^"|"$/g, '').trim())
      .filter(n => /^[a-z0-9-]+$/.test(n))
  )];
}

async function main() {
  fs.mkdirSync(OUT, { recursive: true });
  const html = await fetchText(PACK_URL);
  const names = extractNames(html).filter(n => n.startsWith('file-type-'));
  console.log(`Scraped ${names.length} file-type icon names from ${PACK_URL}`);

  let ok = 0, failed = [];
  let idx = 0;
  async function worker() {
    while (idx < names.length) {
      const name = names[idx++];
      const dest = path.join(OUT, `${name}.svg`);
      if (fs.existsSync(dest) && fs.statSync(dest).size > 0) { ok++; continue; }
      try {
        const svg = await fetchText(`${CDN}/${name}.svg`);
        if (!svg.includes('<svg')) throw new Error('not an SVG');
        fs.writeFileSync(dest, svg);
        ok++;
      } catch (e) {
        failed.push(`${name}: ${e.message}`);
      }
    }
  }
  await Promise.all(Array.from({ length: CONCURRENCY }, worker));
  console.log(`Downloaded ${ok} SVGs to ${OUT}`);
  if (failed.length) console.log('Failed:\n' + failed.join('\n'));
}

main().catch(e => { console.error(e); process.exit(1); });
