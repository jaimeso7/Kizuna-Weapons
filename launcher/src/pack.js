// Brings a server's game folder in line with its packwiz pack: downloads what's new or changed,
// checks every hash, and removes files an earlier version of the pack installed but this one dropped.
// Files the player added themselves (screenshots, options, extra resource packs) are never touched.
// Files under defaults/ in the pack (like defaults/options.txt: the pack's preset settings and keys)
// are put in place once per game folder; after that they're the player's, and changes are kept.
const fs = require('fs');
const path = require('path');
const TOML = require('smol-toml');
const net = require('./net');

const ALGO = { sha1: 'sha1', sha256: 'sha256', sha512: 'sha512', md5: 'md5' };

function inside(root, rel) {
  const p = path.resolve(root, rel);
  if (p !== root && !p.startsWith(root + path.sep)) throw new Error(`Unsafe path in pack: ${rel}`);
  return p;
}

const join = (base, rel) => new URL(rel.split('/').map(encodeURIComponent).join('/'), base.endsWith('/') ? base : base + '/').toString();

/** progress(text, fraction). opts.side: 'client' (default) or 'server' (for hosting: client-only files are left out). */
async function sync(packUrl, gameDir, progress, opts = {}) {
  const side = opts.side === 'server' ? 'server' : 'client';
  progress && progress('Checking for updates', 0);
  const packBase = packUrl.slice(0, packUrl.lastIndexOf('/') + 1);
  const pack = TOML.parse(await net.text(packUrl));
  const indexUrl = join(packBase, pack.index.file);
  const indexBase = indexUrl.slice(0, indexUrl.lastIndexOf('/') + 1);
  const index = TOML.parse(await net.text(indexUrl));
  const files = index.files || [];

  // Work out every file the pack wants, reading the metafiles for mods.
  const want = [], defaults = [];
  await net.pool(files, 8, async (f) => {
    if (f.metafile) {
      const meta = TOML.parse(await net.text(join(indexBase, f.file)));
      if (meta.side === (side === 'server' ? 'client' : 'server')) return;
      const dir = path.posix.dirname(f.file);
      const d = meta.download || {};
      if (!d.url) throw new Error(`${meta.name || f.file} has no direct download`);
      want.push({ rel: (dir === '.' ? '' : dir + '/') + meta.filename, url: d.url, hash: d.hash, algo: ALGO[d['hash-format']] });
    } else if (f.file.startsWith('defaults/')) {
      if (side === 'server') return;
      defaults.push({ rel: f.file.slice('defaults/'.length), url: join(indexBase, f.file), hash: f.hash, algo: ALGO[f['hash-format'] || index['hash-format']] });
    } else {
      want.push({ rel: f.file, url: join(indexBase, f.file), hash: f.hash, algo: ALGO[f['hash-format'] || index['hash-format']] });
    }
  });

  fs.mkdirSync(gameDir, { recursive: true });
  const ledger = path.join(gameDir, '.kizuna-pack.json');
  let before = [], applied = [];
  try {
    const l = JSON.parse(fs.readFileSync(ledger, 'utf8'));
    before = l.files || [];
    applied = l.defaults || [];
  } catch {}
  const now = new Set(want.map((w) => w.rel));
  // Files the pack says it dropped (pack.toml [kizuna] remove = [...]) go even if no ledger remembers
  // them, e.g. when an earlier update stopped partway before it could note what it had downloaded.
  const dropped = ((pack.kizuna && pack.kizuna.remove) || []).filter((r) => typeof r === 'string');
  for (const rel of [...before, ...dropped]) {
    if (!now.has(rel)) {
      try {
        fs.rmSync(inside(gameDir, rel), { force: true });
      } catch {}
    }
  }

  // Note every file before downloading, so if this update stops partway the next one still knows
  // what it put here and can clean it up.
  const keep = [...new Set([...before.filter((r) => !dropped.includes(r) && now.has(r)), ...now])];
  try { fs.writeFileSync(ledger, JSON.stringify({ version: pack.version || '', files: keep, defaults: applied }, null, 2)); } catch {}

  let done = 0, fetched = 0;
  await net.pool(want, 6, async (w) => {
    const dest = inside(gameDir, w.rel);
    if (await net.file(w.url, dest, w.hash, w.algo || 'sha256')) fetched++;
    done++;
    progress && progress(`Updating ${pack.name || 'pack'} (${done}/${want.length})`, done / Math.max(1, want.length));
  });
  for (const d of defaults) {
    if (applied.includes(d.rel)) continue;
    try {
      const dest = inside(gameDir, d.rel);
      fs.rmSync(dest, { force: true });
      await net.file(d.url, dest, d.hash, d.algo || 'sha256');
      applied.push(d.rel);
    } catch {}
  }
  fs.writeFileSync(ledger, JSON.stringify({ version: pack.version || '', files: [...now], defaults: applied }, null, 2));
  return { name: pack.name, version: pack.version, files: want.length, fetched, minecraft: pack.versions && pack.versions.minecraft, fabric: pack.versions && pack.versions.fabric };
}

module.exports = { sync };
