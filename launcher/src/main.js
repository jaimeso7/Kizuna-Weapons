// Kizuna Launcher: sign in once with Microsoft, pick one of our servers, press Play.
const { app, BrowserWindow, ipcMain, shell, Notification, dialog } = require('electron');
const path = require('path');
const crypto = require('crypto');
const fs = require('fs');
const auth = require('./auth');
const game = require('./game');
const net = require('./net');
const store = require('./store');
const status = require('./status');
const host = require('./host');
const party = require('./party');

// Parties and friends' presence: who you are to the party service (a signed-in Microsoft account, or
// the remembered test login), and its news passed to the window.
party.configure({
  identity: async () => {
    const acct = store.account.get();
    if (acct && acct.name) return { name: acct.name, token: acct.access };
    const s = store.settings.get();
    const name = String(s.testName || '').replace(/[^A-Za-z0-9_]/g, '').slice(0, 16);
    return config.testMode && s.testLogin && name.length >= 3 ? { name } : null;
  },
  onEvent: (m) => send('party', m),
  // Friends are added (and removed) in game; the launcher keeps the list and tells the service.
  onFriend: (op, name) => {
    const s = store.settings.get();
    const mine = (s.friends || []).filter((n) => n.toLowerCase() !== name.toLowerCase());
    if (op === 'add') mine.push(name);
    store.settings.set({ friends: mine.slice(0, 200) });
    // The service watches everyone you're friends with: these, and friends made in our other games.
    const all = [...mine];
    for (const f of gameFriends().values()) if (!all.some((n) => n.toLowerCase() === f.name.toLowerCase())) all.push(f.name);
    party.setWatch(all);
    send('party', { t: 'friends' });
  },
  onFatal: async (m) => {
    // A stale Minecraft token: refresh it once and try again.
    const acct = store.account.get();
    if (!acct || !/Minecraft account/.test(m.msg || '') || !config.msClientId) return false;
    try {
      const r = await auth.refresh(acct, config.msClientId);
      if (r.account) store.account.set(r.account);
      return true;
    } catch {
      return false;
    }
  },
});

const config = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'config.json'), 'utf8'));
let win = null;
let playing = null, playingName = '';

/** Waits until the game has closed (or the time runs out). */
function waitForExit(ms) {
  return new Promise((res) => {
    const t0 = Date.now();
    const iv = setInterval(() => {
      if (!playing || Date.now() - t0 > ms) {
        clearInterval(iv);
        res(!playing);
      }
    }, 200);
  });
}

if (!app.requestSingleInstanceLock()) app.quit();
app.on('second-instance', () => {
  if (win) {
    if (win.isMinimized()) win.restore();
    win.show();
    win.focus();
  }
});

/** A desktop notification; clicking it brings the launcher to the front. */
function notify(title, body) {
  try {
    if (!Notification.isSupported()) return;
    const n = new Notification({ title, body, icon: path.join(__dirname, '..', 'build', 'icon.png') });
    n.on('click', () => {
      if (win) {
        if (win.isMinimized()) win.restore();
        win.show();
        win.focus();
      }
    });
    n.show();
  } catch {}
}

ipcMain.handle('notify', (_e, title, body) => notify(String(title).slice(0, 80), String(body).slice(0, 200)));

const consoles = new Map(); // host key -> its console window

function send(ch, data) {
  if (win && !win.isDestroyed()) win.webContents.send(ch, data);
  if (ch === 'host' && data && consoles.has(data.key)) {
    const c = consoles.get(data.key);
    if (!c.isDestroyed()) c.webContents.send(ch, data);
  }
}

// A server's log, gathered and sent along every 80 ms as one batch (a busy server writes thousands of
// lines: one message each was what made the consoles crawl).
const hostPending = new Map(); // key -> lines waiting
function hostLine(k, l) {
  let q = hostPending.get(k);
  if (!q) {
    q = [];
    hostPending.set(k, q);
    setTimeout(() => flushHostLines(k), 80);
  }
  q.push(l);
}
function flushHostLines(k) {
  const q = hostPending.get(k);
  if (!q) return;
  hostPending.delete(k);
  if (q.length) send('host', { key: k, lines: q.length > 2000 ? q.slice(-2000) : q });
}

/** A server's console in a window of its own: stays up while the launcher hides for the game. */
function openConsole(id, channel, k, name) {
  const old = consoles.get(k);
  if (old && !old.isDestroyed()) {
    old.show();
    old.focus();
    return;
  }
  const c = new BrowserWindow({
    width: 1040,
    height: 640,
    minWidth: 640,
    minHeight: 360,
    title: `Server console · ${name}`,
    backgroundColor: '#0d0d10',
    icon: path.join(__dirname, '..', 'build', 'icon.png'),
    autoHideMenuBar: true,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: true, nodeIntegration: false },
  });
  c.removeMenu();
  c.loadFile(path.join(__dirname, 'ui', 'console.html'), { query: { id, channel } });
  c.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  c.webContents.on('will-navigate', (e) => e.preventDefault());
  consoles.set(k, c);
  c.on('closed', () => consoles.delete(k));
}

function create() {
  win = new BrowserWindow({
    width: 1180,
    height: 720,
    minWidth: 960,
    minHeight: 600,
    frame: false,
    titleBarStyle: process.platform === 'darwin' ? 'hiddenInset' : undefined,
    backgroundColor: '#070908',
    show: false,
    icon: path.join(__dirname, '..', 'build', 'icon.png'),
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: true, nodeIntegration: false },
  });
  win.removeMenu();
  win.loadFile(path.join(__dirname, 'ui', 'index.html'));
  win.once('ready-to-show', () => win.show());
  // Links open in the real browser, never inside the launcher.
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https:\/\//.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });
  win.webContents.on('will-navigate', (e) => e.preventDefault());
}

// Play asks this first: is there a newer launcher? (At most a few seconds; offline just says no.)
let updater = null;
const newer = (a, b) => {
  const x = String(a).split(/[.-]/).map(Number), y = String(b).split(/[.-]/).map(Number);
  for (let i = 0; i < 3; i++) if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0);
  return false;
};
ipcMain.handle('update-check', async () => {
  if (!updater) return null;
  try {
    const r = await Promise.race([updater.checkForUpdates(), new Promise((res) => setTimeout(() => res(null), 6000))]);
    const v = r && r.updateInfo && r.updateInfo.version;
    return v && v !== app.getVersion() && (newer(v, app.getVersion()) || /^0\./.test(v)) ? { version: v } : null;
  } catch (e) {
    logLine('update check before play failed:', e && e.message);
    return null;
  }
});

app.whenReady().then(() => {
  if (process.platform === 'win32') app.setAppUserModelId('net.pglol.kizuna');
  create();
  if (app.isPackaged) {
    // Launcher updates: check now and every 30 minutes; ask the player, then download and restart.
    try {
      const { autoUpdater } = require('electron-updater');
      autoUpdater.autoDownload = false;
      // The latest release is always the one to have, even if its number is lower (moving to 0.x numbering).
      autoUpdater.allowDowngrade = true;
      autoUpdater.autoInstallOnAppQuit = true;
      let told = '';
      autoUpdater.on('update-available', (i) => {
        send('update', { state: 'available', version: i.version });
        // A desktop notification too, so people hear about it even with the launcher minimised.
        if (told !== i.version) {
          told = i.version;
          notify('Kizuna update', `Version ${i.version} is ready. Click to update.`);
        }
      });
      autoUpdater.on('download-progress', (p) => send('update', { state: 'downloading', percent: Math.round(p.percent || 0) }));
      autoUpdater.on('update-downloaded', (i) => send('update', { state: 'ready', version: i.version }));
      autoUpdater.on('error', (e) => logLine('update error:', e && e.message));
      const check = () => autoUpdater.checkForUpdates().catch(() => {});
      check();
      setInterval(check, 10 * 60 * 1000);
      let last = Date.now();
      win.on('focus', () => {
        if (Date.now() - last > 60 * 1000) {
          last = Date.now();
          check();
        }
      });
      updater = autoUpdater;
      ipcMain.handle('update-download', () => autoUpdater.downloadUpdate().catch((e) => logLine('update download failed:', e && e.message)));
      ipcMain.handle('update-install', async (_e, closeGame) => {
        // A game open: the launcher asks first; with the go-ahead, close it, then restart into the update.
        if (playing) {
          if (!closeGame) return { ok: false, playing: playingName };
          game.stop();
          await waitForExit(20000);
        }
        autoUpdater.quitAndInstall(false, true);
        return { ok: true };
      });
    } catch {}
  }
});
app.on('window-all-closed', () => {
  if (!playing) app.quit();
});
// Hosting: quitting the launcher stops the servers properly (they save the world first).
let quitting = false;
app.on('before-quit', (e) => {
  if (quitting || !host.anyRunning()) return;
  e.preventDefault();
  quitting = true;
  host.stopAll();
  const t0 = Date.now();
  const wait = setInterval(() => {
    if (!host.anyRunning() || Date.now() - t0 > 30000) {
      clearInterval(wait);
      app.exit(0);
    }
  }, 300);
});

const pub = (a) => (a ? { name: a.name, uuid: a.uuid } : null);

ipcMain.handle('ping', (_e, address) => (address && !String(address).includes('CHANGE_ME') ? status.ping(address) : null));

/** Friends made inside our games: each game saves its list to config/kizuna/friends.json in its folder. */
function gameFriends() {
  const out = new Map();
  const dir = path.join(store.dir(), 'instances');
  let names = [];
  try {
    names = fs.readdirSync(dir);
  } catch {}
  for (const n of names) {
    try {
      const j = JSON.parse(fs.readFileSync(path.join(dir, n, 'config', 'kizuna', 'friends.json'), 'utf8'));
      for (const f of j.friends || []) if (/^[A-Za-z0-9_]{3,16}$/.test(f) && !out.has(f.toLowerCase())) out.set(f.toLowerCase(), { name: f, from: j.server || n });
    } catch {}
  }
  return out;
}

ipcMain.handle('friends', (_e, list) => {
  if (Array.isArray(list)) store.settings.set({ friends: list.filter((n) => /^[A-Za-z0-9_]{3,16}$/.test(n)).slice(0, 200) });
  const mine = store.settings.get().friends || [];
  const game = gameFriends();
  const rows = mine.map((name) => ({ name, from: '' }));
  for (const [k, f] of game) if (!mine.some((m) => m.toLowerCase() === k)) rows.push(f);
  return rows;
});

ipcMain.handle('open-logs', () => shell.openPath(store.dir()));

ipcMain.handle('init', () => ({ mark: config.mark || '', testMode: !!config.testMode, brand: config.brand || 'KIZUNA', name: config.name || 'Kizuna', version: app.getVersion(), account: pub(store.account.get()), settings: store.settings.get(), platform: process.platform }));

ipcMain.handle('hub', async () => {
  let hub;
  try {
    hub = await net.json(config.hubUrl + (config.hubUrl.includes('?') ? '&' : '?') + 't=' + Date.now());
    store.write('hub-cache.json', hub);
    removeDropped(hub);
  } catch (e) {
    hub = store.read('hub-cache.json', null);
    if (!hub) return { servers: [], offline: true, error: String(e.message || e) };
    hub.offline = true;
  }
  const unlocked = new Set(store.settings.get().unlocked || []);
  // Server hosting stays hidden unless this computer has entered the host code.
  hub.host = !!hub.hostCodeHash && store.settings.get().host === hub.hostCodeHash;
  party.configure({ url: hub.partyUrl || config.partyUrl || '' });
  delete hub.hostCodeHash;
  hub.servers = (hub.servers || []).filter((s) => s.status !== 'private' || unlocked.has(s.codeHash));
  // Build channels: a coded one stays locked until its code has been entered on this computer.
  for (const s of hub.servers) {
    s.channels = (s.channels && s.channels.length ? s.channels : [{ id: 'public', name: 'Public', pack: s.pack, address: s.address }]).map((c) => ({
      ...c,
      locked: !!c.codeHash && !unlocked.has(c.codeHash),
    }));
    // A server that's still "coming soon" opens for the team: only its coded builds they've unlocked.
    // The other builds stay in the picker, marked as not open yet, so every game shows the same choices.
    if (s.status === 'soon') {
      const team = s.channels.filter((c) => c.codeHash && !c.locked);
      if (team.length) {
        s.channels = s.channels.map((c) => (team.includes(c) ? c : { ...c, soon: true }));
        s.status = 'testing';
      }
    }
  }
  return hub;
});

/**
 * A server taken off the list: delete its downloaded game folder (mods, configs, its own saves).
 * Only after a fresh, successful read of the list, never while offline, and never while that game
 * is running. Servers paused as "soon" or hidden as "private" are still on the list, so they stay.
 */
function removeDropped(hub) {
  const listed = new Set();
  for (const s of hub.servers || []) for (const c of s.channels && s.channels.length ? s.channels : [{ id: 'public' }]) listed.add(dirName(s.id, c.id));
  if (!listed.size) return;
  const dir = path.join(store.dir(), 'instances');
  let names = [];
  try {
    names = fs.readdirSync(dir);
  } catch {
    return;
  }
  for (const n of names) {
    if (listed.has(n) || n === playing) continue;
    try {
      fs.rmSync(path.join(dir, n), { recursive: true, force: true });
    } catch {}
  }
  const s = store.settings.get();
  if (s.selected && !listed.has(s.selected)) store.settings.set({ selected: null });
}

/** Where a server's channel keeps its game files: instances/aot, instances/aot-dev, ... */
function dirName(id, channel) {
  const safe = (x) => String(x).replace(/[^a-z0-9_-]/gi, '');
  return !channel || channel === 'public' ? safe(id) : `${safe(id)}-${safe(channel)}`;
}

ipcMain.handle('unlock', async (_e, code) => {
  const h = crypto.createHash('sha256').update(String(code || '').trim().toUpperCase()).digest('hex');
  const hub = store.read('hub-cache.json', { servers: [] });
  const s = store.settings.get();
  const save = (patch) => store.settings.set({ unlocked: [...new Set([...(s.unlocked || []), h])], ...patch });
  if (hub.hostCodeHash && hub.hostCodeHash === h) {
    store.settings.set({ host: h });
    return { ok: true, host: true, name: 'Server hosting' };
  }
  const server = (hub.servers || []).find((x) => x.codeHash === h);
  if (server) {
    save({ selected: server.id });
    return { ok: true, id: server.id, name: server.name };
  }
  for (const x of hub.servers || []) {
    const c = (x.channels || []).find((ch) => ch.codeHash === h);
    if (c) {
      save({ selected: x.id, channels: { ...(s.channels || {}), [x.id]: c.id } });
      return { ok: true, id: x.id, channel: c.id, name: `${x.name}: ${c.name}` };
    }
  }
  return { ok: false };
});

ipcMain.handle('login', async () => {
  try {
    const r = await auth.login(win, config.msClientId);
    store.account.set(r.account);
    setTimeout(() => party.restart(), 50);
    return { ok: true, account: pub(r.account) };
  } catch (e) {
    return { ok: false, error: e.message, code: e.code };
  }
});

ipcMain.handle('party', (_e, m) => party.act(m));
ipcMain.handle('party-restart', () => party.restart());

ipcMain.handle('logout', () => {
  store.account.set(null);
  setTimeout(() => party.restart(), 50);
  return true;
});

ipcMain.handle('settings', (_e, patch) => {
  const { host: _h, ...rest } = patch || {}; // hosting is only ever turned on by its code
  return store.settings.set(rest);
});

ipcMain.handle('open-folder', (_e, id, channel) => {
  const dir = path.join(store.dir(), 'instances', dirName(id, channel));
  fs.mkdirSync(dir, { recursive: true });
  shell.openPath(dir);
});

ipcMain.handle('stop-game', async () => {
  if (!playing) return true;
  game.stop();
  return waitForExit(20000);
});

ipcMain.handle('win', (_e, what) => {
  if (!win) return;
  if (what === 'min') win.minimize();
  else if (what === 'max') win.isMaximized() ? win.unmaximize() : win.maximize();
  else if (what === 'close') win.close();
});

// ---- Hosting (only with the host code) ----

function hostAllowed() {
  const hub = store.read('hub-cache.json', {});
  return !!hub.hostCodeHash && store.settings.get().host === hub.hostCodeHash;
}

/** The server and build being hosted, with its folder. */
function hostTarget(id, channelId) {
  const hub = store.read('hub-cache.json', { servers: [] });
  const s = (hub.servers || []).find((x) => x.id === id);
  if (!s) return null;
  const chans = s.channels && s.channels.length ? s.channels : [{ id: 'public', name: 'Public', pack: s.pack }];
  const ch = chans.find((c) => c.id === channelId) || chans[0];
  const k = host.key(s.id, ch.id);
  const dirs = store.settings.get().hostDirs || {};
  // The port this build's players connect to (e.g. Hamachi :25566), so two hosted servers don't clash.
  const addr = [ch.address, ...(ch.addresses || []).map((a) => a.address), s.address].find((a) => a && /:\d+$/.test(a) && !a.includes('CHANGE_ME'));
  return {
    k, name: `${s.name} (${ch.name || ch.id})`, title: s.name, pack: ch.pack || s.pack, mainMod: s.mainMod || null, hostMode: s.hostMode || 'pack',
    port: addr ? addr.split(':').pop() : '25565',
    folder: dirs[k] || path.join(store.dir(), 'servers', dirName(s.id, ch.id)),
  };
}

const PROPS = 'server.properties';
function readProps(folder) {
  const out = {};
  try {
    for (const l of fs.readFileSync(path.join(folder, PROPS), 'utf8').split(/\r?\n/)) {
      const m = /^([^#=\s][^=]*)=(.*)$/.exec(l);
      if (m) out[m[1].trim()] = m[2];
    }
  } catch {}
  return out;
}
function writeProps(folder, values) {
  const file = path.join(folder, PROPS);
  let lines = [];
  try {
    lines = fs.readFileSync(file, 'utf8').split(/\r?\n/);
  } catch {}
  const left = { ...values };
  lines = lines.map((l) => {
    const m = /^([^#=\s][^=]*)=(.*)$/.exec(l);
    if (!m || !(m[1].trim() in left)) return l;
    const v = left[m[1].trim()];
    delete left[m[1].trim()];
    return `${m[1].trim()}=${v}`;
  });
  for (const [k, v] of Object.entries(left)) lines.push(`${k}=${v}`);
  fs.mkdirSync(folder, { recursive: true });
  fs.writeFileSync(file, lines.join('\n').replace(/\n*$/, '\n'));
}

/** A new server's starting settings: its own port, flight allowed (parkour and gear), test accounts allowed in test builds. */
function defaultProps(t) {
  return { motd: t.title, 'server-port': t.port, 'allow-flight': 'true', 'spawn-protection': '0', difficulty: 'normal', 'online-mode': config.testMode ? 'false' : 'true' };
}
function propsOf(t) {
  return fs.existsSync(path.join(t.folder, PROPS)) ? readProps(t.folder) : defaultProps(t);
}

ipcMain.handle('host-info', (_e, id, channel) => {
  if (!hostAllowed()) return null;
  const t = hostTarget(id, channel);
  if (!t) return null;
  const s = store.settings.get();
  return { key: t.k, name: t.name, folder: t.folder, ram: (s.hostRam || {})[t.k] || 6, mode: t.mainMod ? (s.hostMode || {})[t.k] || t.hostMode : 'pack', mainMod: t.mainMod, eula: !!s.hostEula, props: propsOf(t), ...host.info(t.k) };
});
ipcMain.handle('host-folder', async (_e, id, channel) => {
  if (!hostAllowed()) return null;
  const t = hostTarget(id, channel);
  const r = await dialog.showOpenDialog(win, { title: 'Server folder (pick your existing server to keep its world)', defaultPath: t.folder, properties: ['openDirectory', 'createDirectory'] });
  if (r.canceled || !r.filePaths[0]) return t.folder;
  const s = store.settings.get();
  store.settings.set({ hostDirs: { ...(s.hostDirs || {}), [t.k]: r.filePaths[0] } });
  return r.filePaths[0];
});
ipcMain.handle('host-open', (_e, id, channel) => {
  if (!hostAllowed()) return;
  const t = hostTarget(id, channel);
  fs.mkdirSync(t.folder, { recursive: true });
  shell.openPath(t.folder);
});
ipcMain.handle('host-set', (_e, id, channel, patch) => {
  if (!hostAllowed()) return;
  const t = hostTarget(id, channel);
  const s = store.settings.get();
  const p = {};
  if (patch.ram) p.hostRam = { ...(s.hostRam || {}), [t.k]: Math.max(2, Math.min(32, Number(patch.ram) || 6)) };
  if ('eula' in patch) p.hostEula = !!patch.eula;
  if (patch.mode) p.hostMode = { ...(s.hostMode || {}), [t.k]: patch.mode === 'pack' ? 'pack' : 'mod' };
  store.settings.set(p);
  if (patch.props && typeof patch.props === 'object') {
    const clean = {};
    for (const [k, v] of Object.entries(patch.props)) if (/^[a-z0-9.\-_]+$/i.test(k)) clean[k] = String(v).replace(/[\r\n]/g, ' ');
    writeProps(t.folder, clean);
  }
  return true;
});
ipcMain.handle('host-console', (_e, id, channel) => {
  if (!hostAllowed()) return;
  const t = hostTarget(id, channel);
  openConsole(id, channel, t.k, t.name);
});
ipcMain.handle('host-start', (_e, id, channel) => {
  if (!hostAllowed()) return false;
  const t = hostTarget(id, channel);
  openConsole(id, channel, t.k, t.name);
  const s = store.settings.get();
  if (!fs.existsSync(path.join(t.folder, PROPS))) writeProps(t.folder, defaultProps(t));
  host.start(t.k, { packUrl: t.pack, folder: t.folder, root: path.join(store.dir(), 'minecraft'), ram: (s.hostRam || {})[t.k] || 6, mode: (s.hostMode || {})[t.k] || t.hostMode, mainMod: t.mainMod, eula: !!s.hostEula, hubUrl: config.hubUrl }, {
    line: (l) => hostLine(t.k, l),
    state: (st) => {
      flushHostLines(t.k); // (lines before a state change arrive before it)
      send('host', { key: t.k, state: st });
    },
  });
  return true;
});
ipcMain.handle('host-props-file', (_e, id, channel) => {
  if (!hostAllowed()) return;
  const t = hostTarget(id, channel);
  const f = path.join(t.folder, PROPS);
  if (!fs.existsSync(f)) writeProps(t.folder, defaultProps(t));
  shell.openPath(f);
});
ipcMain.handle('host-stop', (_e, id, channel) => hostAllowed() && host.stop(hostTarget(id, channel).k));
ipcMain.handle('host-cmd', (_e, id, channel, text) => hostAllowed() && host.command(hostTarget(id, channel).k, text));

/** Test builds only: an offline profile, so the whole install-and-start path can be tried before Microsoft approves the app. */
function testSession() {
  const name = (store.settings.get().testName || 'Tester').replace(/[^A-Za-z0-9_]/g, '').slice(0, 16) || 'Tester';
  const h = crypto.createHash('md5').update('OfflinePlayer:' + name).digest();
  h[6] = (h[6] & 0x0f) | 0x30;
  h[8] = (h[8] & 0x3f) | 0x80;
  return { name, uuid: h.toString('hex'), access: '0', xuid: '', offline: true };
}

/** Everything the launcher did, for testers to send back. */
function logLine(...a) {
  try {
    const f = path.join(store.dir(), 'launcher.log');
    fs.mkdirSync(store.dir(), { recursive: true });
    fs.appendFileSync(f, `[${new Date().toISOString()}] ${a.join(' ')}\n`);
  } catch {}
}

ipcMain.handle('play', async (_e, id, test, channelId, hostLabel) => {
  if (playing) return { ok: false, code: 'running', running: playingName, error: `${playingName || 'A game'} is already running.` };
  // Always the newest build: pin to the latest commit and re-read the server list before anything else.
  send('status', { text: 'Checking for updates', fraction: 0.01 });
  const sha = await net.pinLatest(config.hubUrl);
  try {
    const latest = await net.json(config.hubUrl + (sha ? '' : (config.hubUrl.includes('?') ? '&' : '?') + 't=' + Date.now()));
    store.write('hub-cache.json', latest);
  } catch (e) {
    logLine('could not refresh the server list before playing:', e.message || e);
  }
  logLine('build check:', sha ? 'latest commit ' + sha.slice(0, 8) : 'commit lookup failed, using branch links');
  const hub = store.read('hub-cache.json', { servers: [] });
  const found = (hub.servers || []).find((s) => s.id === id);
  if (!found) return { ok: false, error: 'That server is not available right now.' };
  const chans = found.channels && found.channels.length ? found.channels : [{ id: 'public', pack: found.pack, address: found.address }];
  const ch = chans.find((c) => c.id === channelId) || chans[0];
  if (found.status === 'soon' && !(ch.codeHash && (store.settings.get().unlocked || []).includes(ch.codeHash))) return { ok: false, error: `${found.name} isn't open yet.` };
  if (ch.codeHash && !(store.settings.get().unlocked || []).includes(ch.codeHash)) return { ok: false, error: `${ch.name} needs an access code.`, code: 'locked' };
  const host = (ch.addresses || []).find((a) => a.label === hostLabel);
  const server = { ...found, pack: ch.pack || found.pack, address: (host && host.address) || ch.address || found.address, dir: dirName(found.id, ch.id), channel: ch.id };
  const acct = store.account.get();
  const testing = !!(test && config.testMode);
  if (!acct && !testing) return { ok: false, error: 'Sign in first.', code: 'signin' };
  playing = id;
  playingName = found.name;
  logLine('play', id, testing ? '(test mode)' : '');
  try {
    send('status', { text: 'Signing in', fraction: 0.02 });
    let r;
    if (testing) r = { account: acct, session: testSession() };
    else try {
      r = await auth.refresh(acct, config.msClientId);
    } catch (e) {
      if (e.code === 'invalid_grant' || e.status === 400) {
        store.account.set(null);
        throw Object.assign(new Error('Your sign-in expired. Sign in again.'), { code: 'signin' });
      }
      throw e;
    }
    if (r.account) store.account.set(r.account);
    const settings = store.settings.get();
    await game.play(store.dir(), server, r.session, settings, {
      status: (text, fraction) => {
        logLine(text);
        send('status', { text, fraction });
      },
      started: () => {
        send('status', { text: 'Playing', fraction: 1, playing: true });
        party.setStatus({ state: 'playing', game: found.id, gameName: found.name, channel: ch.id, address: server.address || '' });
        party.setGameDir(path.join(store.dir(), 'instances', server.dir));
        if (settings.closeOnPlay && win) win.hide();
      },
      exited: (code, log) => {
        playing = null;
        party.setStatus({ state: 'launcher' });
        party.setGameDir(null);
        logLine('game exited with code', code);
        if (code) logLine(log);
        if (win) {
          win.show();
          win.focus();
        }
        send('exited', { code, log: code ? log : '' });
      },
    });
    return { ok: true };
  } catch (e) {
    playing = null;
    logLine('error:', e.stack || e.message || String(e));
    return { ok: false, error: e.message || String(e), code: e.code };
  }
});
