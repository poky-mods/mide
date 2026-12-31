const js = await (await fetch('https://allsvgicons.com/_astro/SiteSearch.astro_astro_type_script_index_0_lang.Bm0re9nY.js', { signal: AbortSignal.timeout(15000) })).text();
console.log('len', js.length);
console.log(js.slice(0, 4000));
