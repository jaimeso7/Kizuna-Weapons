// The launcher's line to the party service: one WebSocket that says who you are and what you're doing
// (in the launcher, or playing which game where), keeps your friends list there, and passes party
// actions through. Everything the service sends comes back to the window as 'party' events.
// While a game is running, everything is also written to <game>/config/kizuna/party.json so the game
// can show it (friends, who added you, the party, invites; the Paradis mod puts the same people in your
// in-game party), and the game's own actions come back through <game>/config/kizuna/party-actions.jsonl
// (one JSON action a line): friends are added in game only.
const fs = require('fs');
const path = require('path');

const ACTIONS = new Set(['watch', 'invite', 'accept', 'decline', 'leave', 'kick', 'promote']);

let url = '';
let ws = null;
let identity = async () => null; // -> { name, token? } or null when signed out
let onEvent = () => {};
let onFatal = async () => false; // a chance to refresh the sign-in; true = try again
let onFriend = () => {}; // (op 'add' | 'remove', name): the game changed the friends list
let status = { state: 'launcher' };
let watch = [];
let gameDir = null;
let last = null;
let retry = 0;
let timer = null;
let pinger = null;
let gen = 0;

function configure(opts) {
  if (opts.identity) identity = opts.identity;
  if (opts.onEvent) onEvent = opts.onEvent;
  if (opts.onFatal) onFatal = opts.onFatal;
  if (opts.onFriend) onFriend = opts.onFriend;
  if (opts.url !== undefined && opts.url !== url) {
    url = opts.url || '';
    restart();
  }
}

function raw(m) {
  if (ws && ws.readyState === 1) ws.send(JSON.stringify(m));
}

/** Reconnect from scratch (signed in or out, the service moved, ...). */
function restart() {
  const my = ++gen;
  clearTimeout(timer);
  clearInterval(pinger);
  if (ws) {
    try {
      ws.close();
    } catch {}
    ws = null;
  }
  last = null;
  onEvent({ t: 'connection', up: false });
  if (!url) return;
  connect(my);
}

async function connect(my) {
  const who = await identity();
  if (my !== gen) return;
  if (!who) return; // not signed in: nothing to say
  let sock;
  try {
    sock = new WebSocket(url);
  } catch {
    return later(my);
  }
  ws = sock;
  let fatal = false;
  sock.onopen = () => {
    retry = 0;
    raw({ t: 'hello', name: who.name, token: who.token || undefined });
    raw({ t: 'status', ...status });
    raw({ t: 'watch', names: watch });
    onEvent({ t: 'connection', up: true });
    clearInterval(pinger);
    pinger = setInterval(() => raw({ t: 'ping' }), 45000);
  };
  sock.onmessage = async (e) => {
    let m;
    try {
      m = JSON.parse(e.data);
    } catch {
      return;
    }
    if (m.t === 'pong' || m.t === 'welcome') return;
    if (m.t === 'state') {
      last = m;
      writeGameFile();
    }
    if (m.t === 'error' && m.fatal) {
      fatal = true;
      if (await onFatal(m)) return restart();
    }
    onEvent(m);
  };
  sock.onclose = () => {
    clearInterval(pinger);
    if (my !== gen) return;
    ws = null;
    onEvent({ t: 'connection', up: false });
    if (!fatal) later(my);
  };
  sock.onerror = () => {};
}

function later(my) {
  clearTimeout(timer);
  const wait = Math.min(30000, 2000 * 2 ** Math.min(4, retry++));
  timer = setTimeout(() => my === gen && connect(my), wait);
}

function setStatus(s) {
  status = s && s.state === 'playing' ? s : { state: 'launcher' };
  raw({ t: 'status', ...status });
}

function setWatch(names) {
  watch = (names || []).slice(0, 300);
  raw({ t: 'watch', names: watch });
}

function act(m) {
  if (!m || !ACTIONS.has(m.t)) return false;
  if (m.t === 'watch') return setWatch(m.names), true;
  raw(m);
  return !!(ws && ws.readyState === 1);
}

/** The running game's folder (null when it closes): the party is mirrored there. */
function setGameDir(dir) {
  gameDir = dir;
  writeGameFile();
}

// The game's actions: picked up every second while it runs.
const pickup = setInterval(() => {
  if (!gameDir) return;
  const dir = path.join(gameDir, 'config', 'kizuna');
  const f = path.join(dir, 'party-actions.jsonl'), taken = f + '.taking';
  let text = '';
  try {
    if (!fs.existsSync(f)) return;
    fs.renameSync(f, taken);
    text = fs.readFileSync(taken, 'utf8');
    fs.unlinkSync(taken);
  } catch {
    return;
  }
  for (const line of text.split('\n')) {
    let m;
    try {
      m = JSON.parse(line);
    } catch {
      continue;
    }
    if (!m || typeof m.t !== 'string') continue;
    if ((m.t === 'add' || m.t === 'remove') && /^[A-Za-z0-9_]{3,16}$/.test(m.name || '')) onFriend(m.t, m.name);
    else if (m.t !== 'watch') act(m);
  }
}, 1000);
if (pickup.unref) pickup.unref();

function writeGameFile() {
  if (!gameDir) return;
  const p = last && last.party;
  const member = (x) => ({ name: x.name, online: !!x.online, state: x.state || 'offline', game: x.gameName || '', leader: !!x.leader, you: !!x.you });
  const data = {
    at: Date.now(),
    connected: !!(ws && ws.readyState === 1),
    you: last ? last.you : '',
    // (top-level leader and members: what the Paradis mod reads)
    leader: p ? p.leader : '',
    members: p ? p.members.map(member) : [],
    invited: p ? p.invited || [] : [],
    friends: last ? (last.friends || []).map((f) => ({ name: f.name, online: !!f.online, pending: !!f.pending, state: f.state || 'offline', game: f.gameName || '' })) : [],
    requests: last ? last.requests || [] : [],
    invites: last ? last.invites || [] : [],
  };
  try {
    const dir = path.join(gameDir, 'config', 'kizuna');
    fs.mkdirSync(dir, { recursive: true });
    fs.writeFileSync(path.join(dir, 'party.json.tmp'), JSON.stringify(data));
    fs.renameSync(path.join(dir, 'party.json.tmp'), path.join(dir, 'party.json'));
  } catch {}
}

module.exports = { configure, restart, setStatus, setWatch, act, setGameDir, state: () => last };
