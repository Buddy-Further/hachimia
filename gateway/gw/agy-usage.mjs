import fs from "node:fs";
import path from "node:path";
import { CFG, LIVE, PATHS, SID_RE, log } from "./config.mjs";
import { isObj, loadState, writeAtomic } from "./statefile.mjs";
import { onShutdown } from "./crashguard.mjs";
import { RUNS } from "./runs.mjs";
import { ACP_LIVE_CLIENTS, ACP_POOL } from "./acp-pool.mjs";
import { BILL, PROVIDER, flushBill, noteTokenDelta } from "./providers.mjs";
import { sessModel } from "./sessmodel.mjs";
import { USAGE, flushUsage, usageAdd } from "./usage.mjs";

const AGY_STATE_FILE = path.join(CFG.home, ".cache", "ccapp-agy-usage-state.json");
const BACKFILL_STATE_FILE = path.join(CFG.home, ".cache", "ccapp-backfill-applied.json");
const MODEL_SUFFIX_RE = /-(?:tiered-)?(?:xhigh|high|medium|low)$/;
const UUID_GLOBAL_RE = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi;
const ENVELOPE_SENDER_RE = /\[Message\][\s\S]*?\bsender=([A-Za-z0-9._-]+)\b/i;

const READ_CHUNK = 512 * 1024;
const MAX_SINGLE_LINE = 16 << 20;
const FOLLOWUP_DELAY_MS = 350;
const PERIODIC_SCAN_MS = 20_000;

export function normAgyModel(model) {
  const s = String(model || "").trim();
  if (!s) return "antigravity";
  return s.replace(MODEL_SUFFIX_RE, "") || s;
}

function defaultBrainDir() {
  return path.join(CFG.home, ".gemini", "antigravity-cli", "brain");
}

function getBrainDir(brainDirOverride) {
  return brainDirOverride || defaultBrainDir();
}

function defaultConvState() {
  return {
    offset: 0,
    clearedOffset: 0,
    size: 0,
    mtimeMs: 0,
    firstTs: 0,
    firstType: null,
    hasUser: false,
    parentConv: null,
    envelopeParent: null,
    refs: [],
    lastModel: "",
    maxStep: -1,
    extraSteps: [],
    extraStepKeys: [],
    maxBillStep: -1,
    extraBillSteps: [],
    extraBillKeys: [],
  };
}

function cleanIntSteps(arr) {
  if (!Array.isArray(arr)) return [];
  const out = [];
  const seen = new Set();
  for (const x of arr) {
    const n = Number(x);
    if (Number.isInteger(n) && n >= 0 && !seen.has(n)) {
      seen.add(n);
      out.push(n);
    }
  }
  out.sort((a, b) => a - b);
  return out;
}

function cleanStrKeys(arr, cap = 5000) {
  if (!Array.isArray(arr)) return [];
  const out = [];
  const seen = new Set();
  for (const x of arr) {
    if (typeof x !== "string" || !x || seen.has(x)) continue;
    seen.add(x);
    out.push(x);
    if (out.length >= cap) break;
  }
  return out;
}

function cleanConvState(raw) {
  if (!isObj(raw)) return null;
  const c = defaultConvState();
  c.offset = Number.isFinite(+raw.offset) && +raw.offset >= 0 ? Math.floor(+raw.offset) : 0;
  c.clearedOffset = Number.isFinite(+raw.clearedOffset) && +raw.clearedOffset >= 0 ? Math.floor(+raw.clearedOffset) : 0;
  c.size = Number.isFinite(+raw.size) && +raw.size >= 0 ? Math.floor(+raw.size) : 0;
  c.mtimeMs = Number.isFinite(+raw.mtimeMs) && +raw.mtimeMs >= 0 ? +raw.mtimeMs : 0;
  c.firstTs = Number.isFinite(+raw.firstTs) && +raw.firstTs >= 0 ? Math.floor(+raw.firstTs) : 0;
  c.firstType = typeof raw.firstType === "string" && raw.firstType ? raw.firstType : null;
  c.hasUser = !!raw.hasUser;
  c.parentConv = typeof raw.parentConv === "string" && raw.parentConv ? raw.parentConv : null;
  c.envelopeParent = typeof raw.envelopeParent === "string" && raw.envelopeParent ? raw.envelopeParent : null;
  c.refs = cleanStrKeys(raw.refs, 300);
  c.lastModel = typeof raw.lastModel === "string" ? raw.lastModel : "";
  c.maxStep = Number.isInteger(raw.maxStep) && raw.maxStep >= -1 ? raw.maxStep : -1;
  c.extraSteps = cleanIntSteps(raw.extraSteps);
  c.extraStepKeys = cleanStrKeys(raw.extraStepKeys);
  c.maxBillStep = Number.isInteger(raw.maxBillStep) && raw.maxBillStep >= -1 ? raw.maxBillStep : -1;
  c.extraBillSteps = cleanIntSteps(raw.extraBillSteps);
  c.extraBillKeys = cleanStrKeys(raw.extraBillKeys);
  return c;
}

const agyStateDefault = () => ({
  v: 1,
  bootstrapped: false,
  clearedAt: 0,
  clearIsolated: false,
  convs: Object.create(null),
  claudeTurns: Object.create(null),
});

function agyStateShape(j) {
  if (!isObj(j)) return undefined;
  const out = agyStateDefault();
  out.v = +j.v || 1;
  out.bootstrapped = !!j.bootstrapped;
  out.clearedAt = Number.isFinite(+j.clearedAt) && +j.clearedAt >= 0 ? Math.floor(+j.clearedAt) : 0;
  out.clearIsolated = !!j.clearIsolated;
  if (isObj(j.convs)) {
    for (const [cid, raw] of Object.entries(j.convs)) {
      if (!cid || cid === "__proto__" || cid === "constructor" || cid === "prototype") continue;
      const clean = cleanConvState(raw);
      if (clean) out.convs[cid] = clean;
    }
  }
  if (isObj(j.claudeTurns)) {
    for (const [sid, arr] of Object.entries(j.claudeTurns)) {
      if (!sid || sid === "__proto__" || sid === "constructor" || sid === "prototype") continue;
      const keys = cleanStrKeys(arr, 50000);
      if (keys.length) out.claudeTurns[sid] = keys;
    }
  }
  return out;
}

const STATE = (() => {
  const loaded = loadState(AGY_STATE_FILE, { shape: agyStateShape, fallback: agyStateDefault, max: 16 << 20 });
  return loaded.data;
})();

let stateDirty = false;
let agyGen = 0;
let bootstrapPromise = null;
let followupTimer = null;
const pendingFollowupConvs = new Set();
let pendingFollowupProviders = null;
let pendingFollowupBrainDir = null;
let quotaRefreshHook = null;

function markStateDirty() {
  stateDirty = true;
}

function ensureConv(convId) {
  if (!Object.hasOwn(STATE.convs, convId)) {
    STATE.convs[convId] = defaultConvState();
  }
  return STATE.convs[convId];
}

function hasStep(maxStep, extraSteps, sidx) {
  if (sidx <= maxStep) return true;
  if (!Array.isArray(extraSteps) || !extraSteps.length) return false;
  // extraSteps is kept sorted
  let lo = 0, hi = extraSteps.length - 1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    const v = extraSteps[mid];
    if (v === sidx) return true;
    if (v < sidx) lo = mid + 1;
    else hi = mid - 1;
  }
  return false;
}

function addIntStep(conv, maxField, extraField, sidx) {
  if (!Number.isInteger(sidx) || sidx < 0) return false;
  let maxStep = Number.isInteger(conv[maxField]) ? conv[maxField] : -1;
  const extra = Array.isArray(conv[extraField]) ? conv[extraField] : (conv[extraField] = []);
  if (hasStep(maxStep, extra, sidx)) return false;
  if (sidx === maxStep + 1) {
    maxStep = sidx;
    if (extra.length) {
      let i = 0;
      while (i < extra.length && extra[i] === maxStep + 1) {
        maxStep++;
        i++;
      }
      if (i > 0) extra.splice(0, i);
    }
    conv[maxField] = maxStep;
    return true;
  }
  // Sorted insert
  let lo = 0, hi = extra.length;
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if (extra[mid] < sidx) lo = mid + 1;
    else hi = mid;
  }
  extra.splice(lo, 0, sidx);
  return true;
}

function hasStepKey(conv, maxField, extraField, keyField, key) {
  if (typeof key === "number") return hasStep(conv[maxField], conv[extraField], key);
  return Array.isArray(conv[keyField]) && conv[keyField].includes(key);
}

function addStepKey(conv, maxField, extraField, keyField, key) {
  if (typeof key === "number") return addIntStep(conv, maxField, extraField, key);
  const s = String(key);
  const arr = Array.isArray(conv[keyField]) ? conv[keyField] : (conv[keyField] = []);
  if (arr.includes(s)) return false;
  arr.push(s);
  return true;
}

const hasUsageStep = (conv, key) => hasStepKey(conv, "maxStep", "extraSteps", "extraStepKeys", key);
const addUsageStep = (conv, key) => addStepKey(conv, "maxStep", "extraSteps", "extraStepKeys", key);
const hasBillStep = (conv, key) => hasStepKey(conv, "maxBillStep", "extraBillSteps", "extraBillKeys", key);
const addBillStep = (conv, key) => addStepKey(conv, "maxBillStep", "extraBillSteps", "extraBillKeys", key);

function lstatNonSymlinkDir(dirPath) {
  try {
    const st = fs.lstatSync(dirPath);
    return !st.isSymbolicLink() && st.isDirectory();
  } catch {
    return false;
  }
}

function lstatTranscriptPath(convId, brainDir) {
  if (!convId || typeof convId !== "string" || !SID_RE.test(convId)) return null;
  if (!lstatNonSymlinkDir(brainDir)) return null;
  const convDir = path.join(brainDir, convId);
  if (!lstatNonSymlinkDir(convDir)) return null;
  const sysDir = path.join(convDir, ".system_generated");
  if (!lstatNonSymlinkDir(sysDir)) return null;
  const logsDir = path.join(sysDir, "logs");
  if (!lstatNonSymlinkDir(logsDir)) return null;
  const tpath = path.join(logsDir, "transcript.jsonl");
  try {
    const st = fs.lstatSync(tpath);
    if (st.isSymbolicLink() || !st.isFile()) return null;
    return { tpath, st };
  } catch {
    return null;
  }
}

export function hasBrainTranscript(convId, brainDirOverride = null) {
  return !!lstatTranscriptPath(convId, getBrainDir(brainDirOverride));
}

export function registerBrainParent(childConvId, parentConvId) {
  if (!childConvId || !parentConvId) return false;
  const cid = String(childConvId).trim();
  const pid = String(parentConvId).trim();
  if (!cid || !pid || cid.toLowerCase() === pid.toLowerCase() || !SID_RE.test(cid)) return false;
  const conv = ensureConv(cid);
  if (conv.parentConv === pid) return false;
  conv.parentConv = pid;
  markStateDirty();
  return true;
}

function parseBrainLine(lineStr, lineStartOffset, convId, conv, st) {
  const convLower = convId.toLowerCase();
  UUID_GLOBAL_RE.lastIndex = 0;
  let um;
  while ((um = UUID_GLOBAL_RE.exec(lineStr)) !== null) {
    const u = um[0].toLowerCase();
    if (u !== convLower && conv.refs.length < 300 && !conv.refs.includes(u)) {
      conv.refs.push(u);
    }
  }
  let obj;
  try {
    obj = JSON.parse(lineStr);
  } catch {
    return null;
  }
  if (!obj || typeof obj !== "object" || Array.isArray(obj)) return null;
  const t = typeof obj.type === "string" ? obj.type : "";
  const tsRaw = obj.created_at || obj.timestamp || "";
  const parsedTs = tsRaw ? Date.parse(tsRaw) : NaN;
  const tsMs = Number.isFinite(parsedTs) && parsedTs > 0 ? Math.floor(parsedTs) : 0;
  if (!conv.firstTs && tsMs > 0) conv.firstTs = tsMs;
  if (lineStartOffset === 0 && !conv.firstType && t) conv.firstType = t;
  if (t === "USER_INPUT") conv.hasUser = true;
  if (obj.model) conv.lastModel = String(obj.model);

  if ((t === "SYSTEM_MESSAGE" || obj.source === "SYSTEM" || obj.source === "SYSTEM_MESSAGE") && !conv.envelopeParent) {
    const txt = typeof obj.content === "string" ? obj.content : lineStr;
    const em = ENVELOPE_SENDER_RE.exec(txt);
    if (em && em[1] && em[1].toLowerCase() !== convLower) {
      conv.envelopeParent = em[1].toLowerCase();
    }
  }

  if (t !== "PLANNER_RESPONSE" && t !== "CHECKPOINT") return null;
  const inRaw = Math.max(0, Math.floor(Number(obj.input_tokens) || 0));
  const cacheR = Math.max(0, Math.floor(Number(obj.cache_read_tokens) || 0));
  const outT = Math.max(0, Math.floor(Number(obj.output_tokens) || 0));
  if (inRaw + cacheR + outT <= 0) return null;

  const rawIdx = obj.step_index;
  const hasNumIdx = rawIdx !== undefined && rawIdx !== null && rawIdx !== ""
    && Number.isInteger(Number(rawIdx)) && Number(rawIdx) >= 0;
  const stepKey = hasNumIdx ? Number(rawIdx) : `off:${lineStartOffset}`;
  const effTs = tsMs > 0 ? tsMs : (conv.firstTs || Math.floor(st.birthtimeMs || st.mtimeMs || Date.now()));
  const model = normAgyModel(obj.model || conv.lastModel || "antigravity");
  return {
    stepIndex: hasNumIdx ? Number(rawIdx) : null,
    stepKey,
    lineStartOffset,
    type: t,
    tsMs: effTs,
    model,
    in: inRaw,
    cache: cacheR,
    out: outT,
  };
}

function readTranscriptRange(tpath, st, startOffset, onLine) {
  let fd = null;
  let pos = startOffset;
  try {
    fd = fs.openSync(tpath, "r");
    while (pos < st.size) {
      const len = Math.min(READ_CHUNK, st.size - pos);
      const buf = Buffer.allocUnsafe(len);
      const n = fs.readSync(fd, buf, 0, len, pos);
      if (n <= 0) break;
      const lastNl = buf.lastIndexOf(0x0a, n - 1);
      if (lastNl >= 0) {
        let lineStart = 0;
        while (lineStart <= lastNl) {
          const nl = buf.indexOf(0x0a, lineStart);
          if (nl < 0 || nl > lastNl) break;
          const lineEnd = nl > lineStart && buf[nl - 1] === 0x0d ? nl - 1 : nl;
          if (lineEnd > lineStart) {
            onLine(buf.subarray(lineStart, lineEnd).toString("utf8"), pos + lineStart);
          }
          lineStart = nl + 1;
        }
        pos += lastNl + 1;
        continue;
      }
      // No newline in chunk: either partial trailing line at EOF, or a single line > READ_CHUNK
      if (pos + n >= st.size && n < READ_CHUNK) {
        break;
      }
      const lineStartOffset = pos;
      const parts = [buf.subarray(0, n)];
      let total = n;
      let cursor = pos + n;
      let foundNl = false;
      let tooBig = false;
      while (cursor < st.size) {
        const nextLen = Math.min(READ_CHUNK, st.size - cursor);
        const nb = Buffer.allocUnsafe(nextLen);
        const nn = fs.readSync(fd, nb, 0, nextLen, cursor);
        if (nn <= 0) break;
        const nl = nb.indexOf(0x0a, 0);
        if (nl >= 0 && nl < nn) {
          if (!tooBig && total + nl <= MAX_SINGLE_LINE) {
            parts.push(nb.subarray(0, nl));
            let lineStr = Buffer.concat(parts).toString("utf8");
            if (lineStr.endsWith("\r")) lineStr = lineStr.slice(0, -1);
            if (lineStr) onLine(lineStr, lineStartOffset);
          }
          pos = cursor + nl + 1;
          foundNl = true;
          break;
        }
        total += nn;
        cursor += nn;
        if (total <= MAX_SINGLE_LINE) parts.push(nb.subarray(0, nn));
        else tooBig = true;
      }
      if (!foundNl) {
        // Reached EOF without finding newline -> incomplete trailing line
        break;
      }
    }
  } finally {
    if (fd !== null) try { fs.closeSync(fd); } catch {}
  }
  return pos;
}

function listClaudeProjectFiles() {
  const files = new Map(); // lowerSid -> { sid, filePath }
  let dirs = [];
  try { dirs = fs.readdirSync(PATHS.projects); } catch { return files; }
  for (const d of dirs) {
    let entries = [];
    const projDir = path.join(PATHS.projects, d);
    try { entries = fs.readdirSync(projDir); } catch { continue; }
    for (const f of entries) {
      if (!f.endsWith(".jsonl")) continue;
      const sid = f.slice(0, -6);
      if (sid) files.set(sid.toLowerCase(), { sid, filePath: path.join(projDir, f) });
    }
  }
  return files;
}

function collectUsageSessionStats(usageObj = USAGE) {
  const usageStBySid = new Map();
  const mainUsageSids = new Set();
  const allUsageSids = new Set();
  for (const name of ["hours", "quarters"]) {
    for (const b of Object.values(usageObj?.[name] || {})) {
      if (!isObj(b)) continue;
      const isMainBucket = !!(b.m || b.t || b.tl || name === "hours");
      for (const sid of b.s || []) {
        allUsageSids.add(sid);
        if (isMainBucket) mainUsageSids.add(sid);
      }
      for (const [sid, v] of Object.entries(b.st || {})) {
        allUsageSids.add(sid);
        if (isMainBucket) mainUsageSids.add(sid);
        usageStBySid.set(sid, (usageStBySid.get(sid) || 0) + (Number(v) || 0));
      }
    }
  }
  return { usageStBySid, mainUsageSids, allUsageSids };
}

function createRootResolver({ brainDir, claudeFiles, mainUsageSids, extraConvs = null } = {}) {
  const activeSids = new Map();
  for (const r of RUNS.values()) {
    if (r?.sessionId) activeSids.set(String(r.sessionId).toLowerCase(), String(r.sessionId));
  }
  for (const e of ACP_POOL.values()) {
    if (e?.sessionId) activeSids.set(String(e.sessionId).toLowerCase(), String(e.sessionId));
  }
  const cFiles = claudeFiles || listClaudeProjectFiles();
  const cFilesLower = new Map();
  if (cFiles instanceof Map) {
    for (const [k, v] of cFiles) cFilesLower.set(k.toLowerCase(), typeof v === "string" ? v : v.sid);
  } else if (cFiles instanceof Set) {
    for (const s of cFiles) cFilesLower.set(String(s).toLowerCase(), String(s));
  }
  const mainUsage = mainUsageSids || collectUsageSessionStats().mainUsageSids;
  const mainUsageLower = new Map();
  for (const s of mainUsage) mainUsageLower.set(String(s).toLowerCase(), String(s));

  const convByLower = new Map();
  for (const [cid, conv] of Object.entries(STATE.convs)) {
    convByLower.set(cid.toLowerCase(), { cid, conv });
  }
  if (extraConvs) {
    for (const [cid, conv] of extraConvs) {
      convByLower.set(cid.toLowerCase(), { cid, conv });
    }
  }

  const ensureMetaLoaded = (cid) => {
    const cl = cid.toLowerCase();
    if (convByLower.has(cl)) return convByLower.get(cl);
    const hit = lstatTranscriptPath(cid, brainDir);
    if (!hit) return null;
    const tmp = defaultConvState();
    readTranscriptRange(hit.tpath, hit.st, 0, (line, off) => {
      parseBrainLine(line, off, cid, tmp, hit.st);
    });
    if (!tmp.firstTs) tmp.firstTs = Math.floor(hit.st.birthtimeMs || hit.st.mtimeMs || Date.now());
    const entry = { cid, conv: tmp };
    convByLower.set(cl, entry);
    return entry;
  };

  const parentsOf = new Map();
  for (const [pLower, { conv: pConv }] of convByLower) {
    if (!pConv.firstTs || !Array.isArray(pConv.refs)) continue;
    for (const refLower of pConv.refs) {
      const child = convByLower.get(refLower);
      if (child && child.conv.firstTs > 0 && pConv.firstTs < child.conv.firstTs) {
        let set = parentsOf.get(refLower);
        if (!set) { set = new Set(); parentsOf.set(refLower, set); }
        set.add(pLower);
      }
    }
  }

  const isMainSid = (cl) => {
    if (activeSids.has(cl)) return activeSids.get(cl);
    if (cFilesLower.has(cl)) return cFilesLower.get(cl);
    if (mainUsageLower.has(cl)) {
      const entry = convByLower.get(cl);
      const c = entry?.conv;
      if (c && (c.parentConv || c.envelopeParent || (c.firstType === "SYSTEM_MESSAGE" && !c.hasUser))) {
        return null;
      }
      return mainUsageLower.get(cl);
    }
    return null;
  };

  const resolve = (cid, seen = new Set(), fromExplicitParent = false) => {
    const cl = String(cid || "").toLowerCase();
    if (!cl) return null;
    const direct = isMainSid(cl);
    if (direct) return direct;
    if (seen.has(cl)) return null;
    seen.add(cl);
    const entry = convByLower.get(cl) || ensureMetaLoaded(cid);
    const c = entry?.conv;
    if (c?.parentConv) {
      const r = resolve(c.parentConv, seen, true);
      if (r) return r;
    }
    if (c?.envelopeParent) {
      const ep = c.envelopeParent.toLowerCase();
      const pEntry = convByLower.get(ep) || ensureMetaLoaded(c.envelopeParent);
      const pConv = pEntry?.conv;
      const tsOk = !!isMainSid(ep) || !pConv || !pConv.firstTs || !c.firstTs || pConv.firstTs < c.firstTs;
      if (tsOk) {
        const r = resolve(c.envelopeParent, seen, fromExplicitParent);
        if (r) return r;
      }
    }
    const cands = [...(parentsOf.get(cl) || [])];
    cands.sort((a, b) => (convByLower.get(a)?.conv?.firstTs || 0) - (convByLower.get(b)?.conv?.firstTs || 0));
    for (const pLower of cands) {
      const pCid = convByLower.get(pLower)?.cid || pLower;
      const r = resolve(pCid, seen, fromExplicitParent);
      if (r) return r;
    }
    if (fromExplicitParent || (seen.size > 1 && c && (c.hasUser || c.firstType === "USER_INPUT") && !c.parentConv && !c.envelopeParent)) {
      return entry?.cid || cid;
    }
    return null;
  };

  return {
    resolve,
    resolveOrSelf: (cid) => resolve(cid) || cid,
    isMainSid: (cid) => !!isMainSid(String(cid || "").toLowerCase()),
  };
}

function resolveProviderId(convId, attrSid, activeProviderMap) {
  if (activeProviderMap) {
    const direct = activeProviderMap instanceof Map
      ? (activeProviderMap.get(convId) || activeProviderMap.get(attrSid))
      : (activeProviderMap[convId] || activeProviderMap[attrSid]);
    if (direct) return direct;
  }
  for (const r of RUNS.values()) {
    if (!r.ended && (r.sessionId === attrSid || r.sessionId === convId)) {
      const p = r.exec?.provider || r.provider;
      if (p) return p;
    }
  }
  const pooled = ACP_POOL.get(attrSid) || ACP_POOL.get(convId);
  if (pooled?.providerId) return pooled.providerId;
  try {
    const sm = sessModel(attrSid);
    if (sm?.provider) return sm.provider;
  } catch {}
  return (PROVIDER?.login ? PROVIDER.id : null) || "antigravity";
}

export function matchRecordedSteps(brainSteps, jsonlTurns) {
  const matched = new Set();
  const unmatchedTurns = [];
  const matches = [];
  const n = brainSteps.length;
  let cursor = 0;
  for (const turn of jsonlTurns || []) {
    const ti = turn.in || 0, tc = turn.cache || 0, to = turn.out || 0;
    if (ti === 0 && tc === 0 && to === 0) continue;
    let found = null;
    for (let start = cursor; start < n; start++) {
      let si = 0, sc = 0, so = 0;
      for (let end = start; end < n; end++) {
        const st = brainSteps[end];
        si += st.in;
        sc += st.cache;
        so += st.out;
        if (si === ti && sc === tc && so === to) {
          found = [start, end];
          break;
        }
        if (si > ti || sc > tc || so > to) break;
      }
      if (found) break;
    }
    if (found) {
      const [s0, s1] = found;
      const stepKeys = [];
      for (let idx = s0; idx <= s1; idx++) {
        matched.add(brainSteps[idx].stepKey);
        stepKeys.push(brainSteps[idx].stepKey);
      }
      matches.push({ turn, stepKeys });
      cursor = s1 + 1;
    } else {
      unmatchedTurns.push(turn);
    }
  }
  return { matched, unmatchedTurns, matches };
}

function readClaudeJsonlSync(filePath, { cutoff = 0, collectOldKeys = false } = {}) {
  const seen = new Map();
  const order = [];
  const oldKeys = collectOldKeys ? [] : null;
  let fd = null;
  let st = null;
  try {
    st = fs.lstatSync(filePath);
    if (st.isSymbolicLink() || !st.isFile() || st.size <= 0) return { turns: [], oldKeys: [] };
    fd = fs.openSync(filePath, "r");
    let pos = 0;
    let lineNo = 0;
    while (pos < st.size) {
      const len = Math.min(READ_CHUNK, st.size - pos);
      const buf = Buffer.allocUnsafe(len);
      const n = fs.readSync(fd, buf, 0, len, pos);
      if (n <= 0) break;
      const lastNl = buf.lastIndexOf(0x0a, n - 1);
      const limit = lastNl >= 0 ? lastNl : (pos + n >= st.size ? n - 1 : -1);
      if (limit < 0) break;
      let start = 0;
      while (start <= limit) {
        let nl = buf.indexOf(0x0a, start);
        if (nl < 0 || nl > limit) nl = limit + 1;
        const end = nl > start && buf[nl - 1] === 0x0d ? nl - 1 : nl;
        if (end > start) {
          const line = buf.subarray(start, end).toString("utf8");
          lineNo++;
          if (line.length >= 20 && /"type"\s*:\s*"(user|assistant)"/.test(line)) {
            let e;
            try { e = JSON.parse(line); } catch { e = null; }
            if (e && !e.isSidechain && e.timestamp) {
              const ts = Date.parse(e.timestamp);
              if (Number.isFinite(ts)) {
                const m = e.message || {};
                if (e.type === "assistant" && m.usage && m.model !== "<synthetic>") {
                  const mid = m.id || e.uuid;
                  if (mid) {
                    if (!seen.has(mid)) order.push(mid);
                    seen.set(mid, {
                      id: mid,
                      tsMs: ts,
                      model: normAgyModel(m.model || ""),
                      in: (Number(m.usage.input_tokens) || 0) + (Number(m.usage.cache_creation_input_tokens) || 0),
                      cache: Number(m.usage.cache_read_input_tokens) || 0,
                      out: Number(m.usage.output_tokens) || 0,
                    });
                    if (oldKeys && ts < cutoff) oldKeys.push("a:" + mid);
                  }
                  if (oldKeys && ts < cutoff && Array.isArray(m.content)) {
                    for (const c of m.content) if (c && c.type === "tool_use" && c.id) oldKeys.push("tl:" + c.id);
                  }
                } else if (oldKeys && ts < cutoff && e.type === "user" && m.role === "user" && !e.isMeta && !e.isCompactSummary) {
                  oldKeys.push("u:" + (e.uuid || `${ts}:${lineNo}`));
                }
              }
            }
          }
        }
        start = nl + 1;
      }
      pos += lastNl >= 0 ? lastNl + 1 : n;
    }
  } catch {
    return { turns: [], oldKeys: [] };
  } finally {
    if (fd !== null) try { fs.closeSync(fd); } catch {}
  }
  return { turns: order.map((k) => seen.get(k)), oldKeys: oldKeys || [] };
}

function hasExistingLedger() {
  if (Object.keys(USAGE.quarters || {}).length > 0) return true;
  if (Object.keys(USAGE.hours || {}).length > 0) return true;
  if (Object.keys(BILL || {}).length > 0) return true;
  return false;
}

function importBackfillAppliedSync() {
  let j;
  try {
    const st = fs.lstatSync(BACKFILL_STATE_FILE);
    if (st.isSymbolicLink() || !st.isFile() || st.size > (16 << 20)) return;
    j = JSON.parse(fs.readFileSync(BACKFILL_STATE_FILE, "utf8"));
  } catch {
    return;
  }
  if (!isObj(j)) return;
  if (isObj(j.usage)) {
    for (const [cid, arr] of Object.entries(j.usage)) {
      if (!Array.isArray(arr) || !SID_RE.test(cid)) continue;
      const conv = ensureConv(cid);
      for (const item of arr) {
        if (typeof item === "number" && Number.isInteger(item) && item >= 0) addUsageStep(conv, item);
        else if (typeof item === "string" && /^\d+$/.test(item)) addUsageStep(conv, Number(item));
        else if (item != null) addUsageStep(conv, String(item));
      }
    }
  }
  if (isObj(j.billing)) {
    for (const [cid, arr] of Object.entries(j.billing)) {
      if (!Array.isArray(arr) || !SID_RE.test(cid)) continue;
      const conv = ensureConv(cid);
      for (const item of arr) {
        if (typeof item === "number" && Number.isInteger(item) && item >= 0) addBillStep(conv, item);
        else if (typeof item === "string" && /^\d+$/.test(item)) addBillStep(conv, Number(item));
        else if (item != null) addBillStep(conv, String(item));
      }
    }
  }
}

function isDeletedMainSession(cid, conv, allUsageSids, usageStBySid) {
  if (!allUsageSids.has(cid)) return false;
  if (usageStBySid && !(usageStBySid.get(cid) > 0)) return false;
  if (conv && (conv.parentConv || conv.envelopeParent)) return false;
  if (conv && conv.firstType === "SYSTEM_MESSAGE" && !conv.hasUser) return false;
  return true;
}

function listBrainConvIds(brainDir) {
  if (!lstatNonSymlinkDir(brainDir)) return [];
  let entries = [];
  try { entries = fs.readdirSync(brainDir); } catch { return []; }
  return entries.filter((cid) => SID_RE.test(cid) && lstatTranscriptPath(cid, brainDir)).sort();
}

function ensureBootstrappedQuickIfEmpty() {
  if (STATE.bootstrapped) return true;
  if (hasExistingLedger()) return false;
  STATE.bootstrapped = true;
  markStateDirty();
  return true;
}

export function ensureBootstrapped(opts = {}) {
  if (STATE.bootstrapped) return Promise.resolve(true);
  if (ensureBootstrappedQuickIfEmpty()) return Promise.resolve(true);
  if (bootstrapPromise) return bootstrapPromise;

  const gen = agyGen;
  const bdir = getBrainDir(opts.brainDir);

  bootstrapPromise = (async () => {
    if (STATE.bootstrapped || gen !== agyGen) return true;
    importBackfillAppliedSync();
    const { mainUsageSids, allUsageSids } = collectUsageSessionStats();
    const claudeFiles = listClaudeProjectFiles();
    const claudeTurnsBySid = new Map();
    const collectPreImported = !!USAGE.imported;
    for (const [, info] of claudeFiles) {
      if (gen !== agyGen) return false;
      const shouldMarkOld = collectPreImported && allUsageSids.has(info.sid);
      const parsed = readClaudeJsonlSync(info.filePath, { cutoff: USAGE.since, collectOldKeys: shouldMarkOld });
      if (parsed.turns.length) claudeTurnsBySid.set(info.sid, parsed.turns);
      if (shouldMarkOld && parsed.oldKeys.length) {
        recordAgyClaudeTurns(new Map([[info.sid, parsed.oldKeys]]));
      }
      await new Promise((r) => setImmediate(r));
    }
    if (collectPreImported) {
      for (const b of Object.values(USAGE.quarters || {})) {
        if (isObj(b) && b.xi) delete b.xi;
      }
    }
    if (gen !== agyGen) return false;

    const cids = listBrainConvIds(bdir);
    const brainData = new Map();
    for (const cid of cids) {
      if (gen !== agyGen) return false;
      const hit = lstatTranscriptPath(cid, bdir);
      if (!hit) continue;
      const tmp = cleanConvState(STATE.convs[cid]) || defaultConvState();
      const steps = [];
      const completeOffset = readTranscriptRange(hit.tpath, hit.st, 0, (line, off) => {
        const st = parseBrainLine(line, off, cid, tmp, hit.st);
        if (st) steps.push(st);
      });
      if (!tmp.firstTs) tmp.firstTs = Math.floor(hit.st.birthtimeMs || hit.st.mtimeMs || Date.now());
      brainData.set(cid, { conv: tmp, steps, completeOffset, st: hit.st });
      await new Promise((r) => setImmediate(r));
    }
    if (gen !== agyGen) return false;

    const extraConvs = new Map();
    for (const [cid, d] of brainData) extraConvs.set(cid, d.conv);
    const resolver = createRootResolver({ brainDir: bdir, claudeFiles, mainUsageSids, extraConvs });

    const subagentParentsLower = new Set();
    for (const cid of brainData.keys()) {
      const rootSid = resolver.resolveOrSelf(cid);
      if (rootSid && rootSid.toLowerCase() !== cid.toLowerCase()) {
        subagentParentsLower.add(rootSid.toLowerCase());
      }
    }
    const { usageStBySid } = collectUsageSessionStats();

    const activeRuns = new Map();
    for (const r of RUNS.values()) {
      if (!r.ended && r.sessionId) activeRuns.set(r.sessionId, r.startedAt || 0);
    }

    const nowMs = Date.now();
    const usageSince = Number(USAGE.since) || 0;
    const isPreSinceImported = !!USAGE.imported;
    let addedUsage = 0, addedBill = 0;
    for (const [cid, data] of brainData) {
      const conv = ensureConv(cid);
      const liveParentConv = conv.parentConv;
      Object.assign(conv, data.conv);
      if (liveParentConv) conv.parentConv = liveParentConv;
      const convHadPriorBrainSteps = conv.maxStep >= 0 || conv.extraSteps.length > 0
        || conv.extraStepKeys.some((k) => !k.startsWith("jsonl-debounce:"));
      const steps = data.steps;
      const cidLower = cid.toLowerCase();
      const hasClaude = claudeFiles.has(cidLower);
      let skippedActiveOffset = Infinity;

      if (hasClaude) {
        const canonicalSid = claudeFiles.get(cidLower)?.sid || cid;
        const jTurns = claudeTurnsBySid.get(canonicalSid) || claudeTurnsBySid.get(cid) || [];
        const uTotal = usageStBySid.get(canonicalSid) || usageStBySid.get(cid) || 0;
        const jPreTotal = jTurns.reduce((acc, t) => acc + (usageSince > 0 && t.tsMs < usageSince ? t.in + t.cache + t.out : 0), 0);
        const jPostTotal = jTurns.reduce((acc, t) => acc + (!(usageSince > 0 && t.tsMs < usageSince) ? t.in + t.cache + t.out : 0), 0);
        const preRecordedInUsage = uTotal > 0 && (isPreSinceImported || uTotal >= jPreTotal + jPostTotal);
        const { matches } = matchRecordedSteps(steps, jTurns);
        const recordedMatched = new Set();
        const unimportedMatched = new Set();
        const recordedTurns = [];
        for (const { turn, stepKeys } of matches) {
          const isPre = usageSince > 0 && turn.tsMs < usageSince;
          if (!isPre || preRecordedInUsage) {
            recordedTurns.push(turn);
            for (const k of stepKeys) {
              recordedMatched.add(k);
              addUsageStep(conv, k);
              addBillStep(conv, k);
            }
          } else {
            for (const k of stepKeys) unimportedMatched.add(k);
          }
        }
        if (!convHadPriorBrainSteps && !subagentParentsLower.has(cidLower) && recordedTurns.length) {
          let jTotal = 0;
          for (const t of recordedTurns) jTotal += t.in + t.cache + t.out;
          const missing = jTotal - uTotal;
          if (missing > 0) {
            const foundTurn = recordedTurns.find((t) => (t.in + t.cache + t.out) === missing);
            if (foundTurn && nowMs - foundTurn.tsMs > 30_000 && foundTurn.tsMs >= (STATE.clearedAt || 0)) {
              const synKey = `jsonl-debounce:${foundTurn.id}`;
              if (!hasUsageStep(conv, synKey)) {
                usageAdd(
                  { i: foundTurn.in + foundTurn.cache, o: foundTurn.out, ...(foundTurn.cache > 0 ? { c: foundTurn.cache } : {}) },
                  canonicalSid,
                  normAgyModel(foundTurn.model),
                  foundTurn.tsMs,
                );
                addUsageStep(conv, synKey);
                addedUsage++;
              }
            }
          }
        }
        const activeSince = activeRuns.get(canonicalSid) || activeRuns.get(cid);
        const isUnimportedHistoricalPreSince = usageSince > 0 && !preRecordedInUsage && jPreTotal > 0 && jPostTotal === 0 && !activeSince;
        for (const st of steps) {
          if (recordedMatched.has(st.stepKey) || unimportedMatched.has(st.stepKey)) continue;
          // 仅对纯历史未补算会话（全部 jsonl 轮次均早于 since）留待 /api/usage/import；不得误伤当前/跨 since 回合
          if (isUnimportedHistoricalPreSince && st.tsMs < usageSince) continue;
          if (activeSince && st.tsMs >= activeSince - 5000) {
            if (st.lineStartOffset < skippedActiveOffset) skippedActiveOffset = st.lineStartOffset;
            continue;
          }
          if (st.tsMs < (STATE.clearedAt || 0)) continue;
          const iTok = st.in + st.cache;
          if (!hasUsageStep(conv, st.stepKey)) {
            usageAdd({ i: iTok, o: st.out, ...(st.cache > 0 ? { c: st.cache } : {}) }, canonicalSid, st.model, st.tsMs);
            addUsageStep(conv, st.stepKey);
            addedUsage++;
          }
          if (!hasBillStep(conv, st.stepKey)) {
            const pid = resolveProviderId(cid, canonicalSid);
            noteTokenDelta(pid, { i: iTok, o: st.out, c: st.cache }, st.tsMs);
            addBillStep(conv, st.stepKey);
            addedBill++;
          }
        }
      } else if (isDeletedMainSession(cid, conv, allUsageSids, usageStBySid)) {
        for (const st of steps) {
          addUsageStep(conv, st.stepKey);
          addBillStep(conv, st.stepKey);
        }
      } else {
        const rootSid = resolver.resolveOrSelf(cid);
        const activeSince = activeRuns.get(rootSid) || activeRuns.get(cid);
        for (const st of steps) {
          if (activeSince && st.tsMs >= activeSince - 5000) {
            if (st.lineStartOffset < skippedActiveOffset) skippedActiveOffset = st.lineStartOffset;
            continue;
          }
          if (st.tsMs < (STATE.clearedAt || 0)) continue;
          const iTok = st.in + st.cache;
          if (!hasUsageStep(conv, st.stepKey)) {
            usageAdd({ i: iTok, o: st.out, ...(st.cache > 0 ? { c: st.cache } : {}) }, rootSid, st.model, st.tsMs);
            addUsageStep(conv, st.stepKey);
            addedUsage++;
          }
          if (!hasBillStep(conv, st.stepKey)) {
            const pid = resolveProviderId(cid, rootSid);
            noteTokenDelta(pid, { i: iTok, o: st.out, c: st.cache }, st.tsMs);
            addBillStep(conv, st.stepKey);
            addedBill++;
          }
        }
      }
      conv.offset = skippedActiveOffset < data.completeOffset ? skippedActiveOffset : data.completeOffset;
      conv.size = skippedActiveOffset < data.completeOffset ? conv.offset : data.st.size;
      conv.mtimeMs = skippedActiveOffset < data.completeOffset ? 0 : data.st.mtimeMs;
    }

    if (gen !== agyGen) return false;
    STATE.bootstrapped = true;
    markStateDirty();
    if (addedUsage > 0 || addedBill > 0) {
      log(`[agy-usage] 冷启引导完成：补入 usage ${addedUsage} 步，billing ${addedBill} 步`);
    }
    flushUsage();
    flushBill(true);
    flushAgyUsageState(true);
    return true;
  })().finally(() => {
    bootstrapPromise = null;
  });

  return bootstrapPromise;
}

function scanAgyBrainSync(opts = {}) {
  const bdir = getBrainDir(opts.brainDir);
  if (!lstatNonSymlinkDir(bdir)) return { scanned: 0, addedUsageSteps: 0, addedBillSteps: 0 };

  let targetIds;
  if (opts.focusConvs) {
    targetIds = [];
    const seen = new Set();
    for (const id of opts.focusConvs) {
      if (!id) continue;
      const s = String(id).trim();
      if (!s || seen.has(s)) continue;
      seen.add(s);
      targetIds.push(s);
    }
  } else {
    targetIds = listBrainConvIds(bdir);
  }

  const parsedByConv = new Map();
  const stagedMeta = [];
  const extraConvs = new Map();

  for (const cid of targetIds) {
    const hit = lstatTranscriptPath(cid, bdir);
    if (!hit) continue;
    const conv = ensureConv(cid);
    const { tpath, st } = hit;
    if (st.size === conv.size && st.mtimeMs === conv.mtimeMs) continue;
    const startOffset = st.size < conv.offset ? 0 : conv.offset;
    if (startOffset >= st.size && st.size === conv.size) {
      stagedMeta.push({ conv, nextOffset: startOffset, nextSize: st.size, nextMtimeMs: st.mtimeMs, tmp: null });
      continue;
    }
    const tmp = cleanConvState(conv);
    const newSteps = [];
    let nextOffset;
    try {
      nextOffset = readTranscriptRange(tpath, st, startOffset, (line, off) => {
        const step = parseBrainLine(line, off, cid, tmp, st);
        if (step) newSteps.push(step);
      });
    } catch (e) {
      // 日志轮换导致文件在 lstat 后瞬间消失：保留旧游标待下轮重试，不阻塞同批其余会话
      if (e && (e.code === "ENOENT" || e.code === "ESTALE")) continue;
      throw e;
    }
    if (!tmp.firstTs) tmp.firstTs = Math.floor(st.birthtimeMs || st.mtimeMs || Date.now());
    extraConvs.set(cid, tmp);
    const entry = { conv, tmp, steps: newSteps, nextOffset, nextSize: st.size, nextMtimeMs: st.mtimeMs };
    if (newSteps.length) parsedByConv.set(cid, entry);
    else stagedMeta.push(entry);
  }

  let metaChanged = false;
  const commitConvMeta = (entry) => {
    const { conv, tmp, nextOffset, nextSize, nextMtimeMs } = entry;
    if (tmp) {
      if (!conv.firstTs && tmp.firstTs) conv.firstTs = tmp.firstTs;
      if (!conv.firstType && tmp.firstType) conv.firstType = tmp.firstType;
      if (tmp.hasUser) conv.hasUser = true;
      if (tmp.envelopeParent && !conv.envelopeParent) conv.envelopeParent = tmp.envelopeParent;
      if (tmp.lastModel) conv.lastModel = tmp.lastModel;
      for (const r of tmp.refs) {
        if (conv.refs.length < 300 && !conv.refs.includes(r)) conv.refs.push(r);
      }
    }
    if (nextOffset !== conv.offset || nextSize !== conv.size || nextMtimeMs !== conv.mtimeMs) {
      conv.offset = nextOffset;
      conv.size = nextSize;
      conv.mtimeMs = nextMtimeMs;
      metaChanged = true;
    }
  };

  if (!parsedByConv.size) {
    for (const entry of stagedMeta) commitConvMeta(entry);
    if (metaChanged) markStateDirty();
    return { scanned: targetIds.length, addedUsageSteps: 0, addedBillSteps: 0 };
  }

  const resolver = createRootResolver({ brainDir: bdir, extraConvs });
  const clearedAt = STATE.clearedAt || 0;
  let addedUsageSteps = 0;
  let addedBillSteps = 0;

  for (const [cid, entry] of parsedByConv) {
    const { conv, steps } = entry;
    const attrSid = resolver.resolveOrSelf(cid);
    const pid = resolveProviderId(cid, attrSid, opts.activeProviderMap);
    const clearedOff = conv.clearedOffset || 0;
    for (const st of steps) {
      if (clearedAt > 0 && (st.tsMs < clearedAt || st.lineStartOffset < clearedOff)) {
        // 清空边界前的旧步骤绝不混入实时 usage 去重键，留待手动历史补算准确恢复
        continue;
      }
      const iTok = st.in + st.cache;
      if (!hasUsageStep(conv, st.stepKey)) {
        usageAdd({ i: iTok, o: st.out, ...(st.cache > 0 ? { c: st.cache } : {}) }, attrSid, st.model, st.tsMs);
        addUsageStep(conv, st.stepKey);
        addedUsageSteps++;
      }
      if (!hasBillStep(conv, st.stepKey)) {
        noteTokenDelta(pid, { i: iTok, o: st.out, c: st.cache }, st.tsMs);
        addBillStep(conv, st.stepKey);
        addedBillSteps++;
      }
    }
    commitConvMeta(entry);
  }
  for (const entry of stagedMeta) commitConvMeta(entry);

  markStateDirty();
  if (!opts.noFlush && (addedUsageSteps > 0 || addedBillSteps > 0)) {
    flushUsage();
    flushBill(true);
    flushAgyUsageState(true);
  }
  return { scanned: targetIds.length, addedUsageSteps, addedBillSteps };
}

export async function scanAgyBrain(opts = {}) {
  if (!STATE.bootstrapped && !ensureBootstrappedQuickIfEmpty()) {
    await ensureBootstrapped(opts);
  }
  return scanAgyBrainSync(opts);
}

export function scanAgyBrainConv(convId, opts = {}) {
  if (!convId) return Promise.resolve({ scanned: 0, addedUsageSteps: 0, addedBillSteps: 0 });
  if (opts.rootSid && opts.rootSid !== convId) {
    registerBrainParent(convId, opts.rootSid);
  }
  const activeProviderMap = opts.activeProviderMap || (opts.providerId
    ? { [convId]: opts.providerId, ...(opts.rootSid ? { [opts.rootSid]: opts.providerId } : {}) }
    : undefined);
  return scanAgyBrain({
    ...opts,
    focusConvs: [convId],
    ...(activeProviderMap ? { activeProviderMap } : {}),
  });
}

export function scheduleAgyBrainFollowup(convIds = null, opts = {}) {
  if (typeof convIds === "string") {
    pendingFollowupConvs.add(convIds);
  } else if (convIds && typeof convIds[Symbol.iterator] === "function") {
    for (const id of convIds) if (id) pendingFollowupConvs.add(String(id));
  }
  if (opts.brainDir) pendingFollowupBrainDir = opts.brainDir;
  if (opts.activeProviderMap) {
    pendingFollowupProviders ||= new Map();
    const entries = opts.activeProviderMap instanceof Map
      ? opts.activeProviderMap.entries()
      : Object.entries(opts.activeProviderMap);
    for (const [k, v] of entries) if (k && v) pendingFollowupProviders.set(k, v);
  }
  if (followupTimer) clearTimeout(followupTimer);
  followupTimer = setTimeout(() => {
    followupTimer = null;
    const focus = pendingFollowupConvs.size ? [...pendingFollowupConvs] : null;
    const apm = pendingFollowupProviders;
    const bdir = pendingFollowupBrainDir;
    pendingFollowupConvs.clear();
    pendingFollowupProviders = null;
    pendingFollowupBrainDir = null;
    scanAgyBrain({
      ...(focus ? { focusConvs: focus } : {}),
      ...(apm ? { activeProviderMap: apm } : {}),
      ...(bdir ? { brainDir: bdir } : {}),
    }).catch(() => {});
  }, FOLLOWUP_DELAY_MS);
  followupTimer.unref?.();
}

function populateBillingBaselineSync(bdir, prevUsage = null) {
  importBackfillAppliedSync();
  const { allUsageSids } = collectUsageSessionStats(prevUsage || USAGE);
  const claudeFiles = listClaudeProjectFiles();
  const claudeTurnsBySid = new Map();
  for (const [, info] of claudeFiles) {
    const parsed = readClaudeJsonlSync(info.filePath);
    if (parsed.turns.length) claudeTurnsBySid.set(info.sid, parsed.turns);
  }
  const cids = listBrainConvIds(bdir);
  for (const cid of cids) {
    const hit = lstatTranscriptPath(cid, bdir);
    if (!hit) continue;
    const conv = ensureConv(cid);
    const steps = [];
    readTranscriptRange(hit.tpath, hit.st, 0, (line, off) => {
      const step = parseBrainLine(line, off, cid, conv, hit.st);
      if (step) steps.push(step);
    });
    if (!conv.firstTs) conv.firstTs = Math.floor(hit.st.birthtimeMs || hit.st.mtimeMs || Date.now());
    const cidLower = cid.toLowerCase();
    if (claudeFiles.has(cidLower)) {
      const canonicalSid = claudeFiles.get(cidLower)?.sid || cid;
      const jTurns = claudeTurnsBySid.get(canonicalSid) || claudeTurnsBySid.get(cid) || [];
      const { matched } = matchRecordedSteps(steps, jTurns);
      for (const k of matched) addBillStep(conv, k);
    } else if (isDeletedMainSession(cid, conv, allUsageSids)) {
      for (const st of steps) addBillStep(conv, st.stepKey);
    }
  }
}

export function advanceAgyBrainToEof({ clearedAt = Date.now(), brainDir = null, prevUsage = null } = {}) {
  agyGen++;
  const bdir = getBrainDir(brainDir);
  if (!STATE.bootstrapped && (hasExistingLedger() || prevUsage)) {
    populateBillingBaselineSync(bdir, prevUsage);
  }
  STATE.bootstrapped = true;
  STATE.clearedAt = Number.isFinite(Number(clearedAt)) ? Math.floor(Number(clearedAt)) : Date.now();
  STATE.clearIsolated = true;
  STATE.claudeTurns = Object.create(null);

  // 用量已清空：在清空时刻把各会话已提交 usage 去重键归零，此后仅记录清空后新产生的实时步骤，
  // 手动历史补算时无需再全表清空，避免把清空后的新回合重复计两次（bill 去重键严格保留）。
  for (const conv of Object.values(STATE.convs)) {
    conv.maxStep = -1;
    conv.extraSteps = [];
    conv.extraStepKeys = [];
    conv.clearedOffset = conv.offset || 0;
  }

  const cids = listBrainConvIds(bdir);
  for (const cid of cids) {
    const hit = lstatTranscriptPath(cid, bdir);
    if (!hit) continue;
    const conv = ensureConv(cid);
    const completeOffset = readTranscriptRange(hit.tpath, hit.st, 0, (line, off) => {
      parseBrainLine(line, off, cid, conv, hit.st);
    });
    if (!conv.firstTs) conv.firstTs = Math.floor(hit.st.birthtimeMs || hit.st.mtimeMs || Date.now());
    conv.offset = completeOffset;
    conv.clearedOffset = completeOffset;
    conv.size = hit.st.size;
    conv.mtimeMs = hit.st.mtimeMs;
  }
  markStateDirty();
  return { convs: cids.length, clearedAt: STATE.clearedAt };
}

export const clearAgyUsageBaseline = advanceAgyBrainToEof;

export function getAgyClaudeTurns(sid) {
  const arr = sid && Object.hasOwn(STATE.claudeTurns, sid) ? STATE.claudeTurns[sid] : null;
  return new Set(Array.isArray(arr) ? arr : []);
}

export function recordAgyClaudeTurns(newKeysMap) {
  if (!newKeysMap) return;
  const entries = newKeysMap instanceof Map ? newKeysMap.entries() : Object.entries(newKeysMap);
  for (const [sid, keys] of entries) {
    if (!sid || !keys || !keys.length) continue;
    if (!Object.hasOwn(STATE.claudeTurns, sid)) STATE.claudeTurns[sid] = [];
    const arr = STATE.claudeTurns[sid];
    const seen = new Set(arr);
    for (const k of keys) {
      if (typeof k === "string" && k && !seen.has(k)) {
        seen.add(k);
        arr.push(k);
      }
    }
    markStateDirty();
  }
}

export async function prepareBrainImport(opts = {}) {
  await ensureBootstrapped(opts);
  const wasCleared = (STATE.clearedAt || 0) > 0;
  if (wasCleared) {
    STATE.clearedAt = 0;
    const legacyMixed = !STATE.clearIsolated;
    STATE.clearIsolated = false;
    if (legacyMixed) {
      STATE.claudeTurns = Object.create(null);
      for (const conv of Object.values(STATE.convs)) {
        conv.maxStep = -1;
        conv.extraSteps = [];
        conv.extraStepKeys = [];
        conv.clearedOffset = 0;
        // Strictly preserve maxBillStep, extraBillSteps, extraBillKeys!
      }
    } else {
      // 保留清空后已实时入账的 usage 步骤键，仅解除清空边界屏蔽让清空前历史可被恢复
      for (const conv of Object.values(STATE.convs)) {
        conv.clearedOffset = 0;
      }
    }
    markStateDirty();
  }
  return { wasCleared };
}

export async function importBrainHistory({
  claudeTurnsBySid = new Map(),
  claudeFiles = new Set(),
  cutoff = 0,
  wasCleared = false,
  isAborted = null,
  brainDir = null,
} = {}) {
  await ensureBootstrapped({ brainDir });
  if (isAborted?.()) return { aborted: true };

  const bdir = getBrainDir(brainDir);
  const cids = listBrainConvIds(bdir);
  const { usageStBySid, mainUsageSids, allUsageSids } = collectUsageSessionStats();

  const claudeFileSet = new Set();
  const claudeLowerMap = new Map();
  if (claudeFiles instanceof Set) {
    for (const s of claudeFiles) { claudeFileSet.add(s); claudeLowerMap.set(String(s).toLowerCase(), String(s)); }
  } else if (claudeFiles instanceof Map) {
    for (const [k, v] of claudeFiles) {
      const s = typeof v === "string" ? v : v.sid;
      claudeFileSet.add(s);
      claudeLowerMap.set(k.toLowerCase(), s);
    }
  }

  const brainData = new Map();
  const extraConvs = new Map();
  for (const cid of cids) {
    if (isAborted?.()) return { aborted: true };
    const hit = lstatTranscriptPath(cid, bdir);
    if (!hit) continue;
    const prevConv = Object.hasOwn(STATE.convs, cid) ? STATE.convs[cid] : null;
    const tmp = prevConv ? cleanConvState(prevConv) : defaultConvState();
    const steps = [];
    const completeOffset = readTranscriptRange(hit.tpath, hit.st, 0, (line, off) => {
      const step = parseBrainLine(line, off, cid, tmp, hit.st);
      if (step) steps.push(step);
    });
    if (!tmp.firstTs) tmp.firstTs = Math.floor(hit.st.birthtimeMs || hit.st.mtimeMs || Date.now());
    brainData.set(cid, { conv: tmp, steps, completeOffset, st: hit.st });
    extraConvs.set(cid, tmp);
  }

  const resolver = createRootResolver({ brainDir: bdir, claudeFiles: claudeFileSet, mainUsageSids, extraConvs });

  // Identify parents that have any subagent/child conversation attributed to them
  const subagentParentsLower = new Set();
  for (const cid of brainData.keys()) {
    const rootSid = resolver.resolveOrSelf(cid);
    if (rootSid && rootSid.toLowerCase() !== cid.toLowerCase()) {
      subagentParentsLower.add(rootSid.toLowerCase());
    }
  }

  const activeRuns = new Map();
  for (const r of RUNS.values()) {
    if (!r.ended && r.sessionId) activeRuns.set(r.sessionId, r.startedAt || 0);
  }

  const toAddUsage = [];
  const toAddBill = [];
  const seenUsage = new Set();
  const seenBill = new Set();
  const batchKey = (cid, key) => `${cid}\0${typeof key}:${key}`;
  const enqueueUsage = (cid, conv, key, tsMs, inRaw, cacheR, outT, model, attrSid) => {
    const bk = batchKey(cid, key);
    if (seenUsage.has(bk) || hasUsageStep(conv, key)) return;
    seenUsage.add(bk);
    toAddUsage.push([cid, key, tsMs, inRaw, cacheR, outT, model, attrSid]);
  };
  const enqueueBill = (cid, conv, key, tsMs, inRaw, cacheR, outT, attrSid) => {
    const bk = batchKey(cid, key);
    if (seenBill.has(bk) || hasBillStep(conv, key)) return;
    seenBill.add(bk);
    toAddBill.push([cid, key, tsMs, inRaw, cacheR, outT, attrSid]);
  };
  const markUsageKeys = []; // [cid, stepKey]
  const markBillKeys = [];  // [cid, stepKey]
  const skippedOffsets = new Map(); // cid -> min lineStartOffset skipped

  const nowMs = Date.now();
  for (const [cid, data] of brainData) {
    const { conv, steps } = data;
    const cidLower = cid.toLowerCase();
    const hasClaude = claudeLowerMap.has(cidLower);
    const convHadPriorBrainSteps = conv.maxStep >= 0 || conv.extraSteps.length > 0
      || conv.extraStepKeys.some((k) => !k.startsWith("jsonl-debounce:"));

    if (hasClaude) {
      const canonicalSid = claudeLowerMap.get(cidLower);
      const jTurns = claudeTurnsBySid.get(canonicalSid) || claudeTurnsBySid.get(cid) || [];
      const { matched, unmatchedTurns, matches } = matchRecordedSteps(steps, jTurns);

      if (wasCleared) {
        const activeSince = activeRuns.get(canonicalSid) || activeRuns.get(cid);
        for (const st of steps) {
          if (activeSince && st.tsMs >= activeSince - 5000) {
            const prev = skippedOffsets.get(cid) ?? Infinity;
            if (st.lineStartOffset < prev) skippedOffsets.set(cid, st.lineStartOffset);
            continue;
          }
          enqueueUsage(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, st.model, canonicalSid);
          enqueueBill(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, canonicalSid);
        }
        for (const ut of unmatchedTurns) {
          if (cutoff > 0 && !(ut.tsMs < cutoff)) continue;
          const synKey = `jsonl-turn:${ut.id}`;
          enqueueUsage(cid, conv, synKey, ut.tsMs, ut.in, ut.cache, ut.out, normAgyModel(ut.model), canonicalSid);
        }
      } else {
        const uTotal = usageStBySid.get(canonicalSid) || usageStBySid.get(cid) || 0;
        const hasTokensInUsage = uTotal > 0;
        const jPreTotal = jTurns.reduce((acc, t) => acc + (cutoff > 0 && t.tsMs < cutoff ? t.in + t.cache + t.out : 0), 0);
        const jPostTotal = jTurns.reduce((acc, t) => acc + (!(cutoff > 0 && t.tsMs < cutoff) ? t.in + t.cache + t.out : 0), 0);
        const preRecordedInUsage = convHadPriorBrainSteps
          || (hasTokensInUsage && (!!USAGE.imported || uTotal >= jPreTotal + jPostTotal));
        const recordedMatched = new Set();
        const recordedPostTurns = [];
        for (const { turn, stepKeys } of matches) {
          const isPre = cutoff > 0 && turn.tsMs < cutoff;
          if (!isPre) recordedPostTurns.push(turn);
          if (!isPre || preRecordedInUsage) {
            for (const k of stepKeys) {
              recordedMatched.add(k);
              markUsageKeys.push([cid, k]);
              markBillKeys.push([cid, k]);
            }
          }
        }

        // Strict main_debounce_lost guard: only when cid had no prior real-time brain accounting
        // and no subagents are attributed to cid
        const debouncePool = preRecordedInUsage ? jTurns : recordedPostTurns;
        if (!convHadPriorBrainSteps && !subagentParentsLower.has(cidLower) && debouncePool.length) {
          let jTotal = 0;
          for (const t of debouncePool) jTotal += t.in + t.cache + t.out;
          const missing = jTotal - uTotal;
          if (missing > 0) {
            const foundTurn = debouncePool.find((t) => (t.in + t.cache + t.out) === missing);
            if (foundTurn && nowMs - foundTurn.tsMs > 30_000) {
              const synKey = `jsonl-debounce:${foundTurn.id}`;
              enqueueUsage(
                cid, conv, synKey, foundTurn.tsMs,
                foundTurn.in, foundTurn.cache, foundTurn.out,
                normAgyModel(foundTurn.model), canonicalSid,
              );
            }
          }
        }

        const activeSince = activeRuns.get(canonicalSid) || activeRuns.get(cid);
        for (const st of steps) {
          if (recordedMatched.has(st.stepKey)) continue;
          if (activeSince && st.tsMs >= activeSince - 5000) {
            const prev = skippedOffsets.get(cid) ?? Infinity;
            if (st.lineStartOffset < prev) skippedOffsets.set(cid, st.lineStartOffset);
            continue;
          }
          enqueueUsage(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, st.model, canonicalSid);
          enqueueBill(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, canonicalSid);
        }
        if (!preRecordedInUsage) {
          for (const ut of unmatchedTurns) {
            if (cutoff > 0 && !(ut.tsMs < cutoff)) continue;
            const synKey = `jsonl-turn:${ut.id}`;
            enqueueUsage(cid, conv, synKey, ut.tsMs, ut.in, ut.cache, ut.out, normAgyModel(ut.model), canonicalSid);
          }
        }
      }
    } else if (isDeletedMainSession(cid, conv, allUsageSids)) {
      if (wasCleared) {
        for (const st of steps) {
          enqueueUsage(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, st.model, cid);
          enqueueBill(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, cid);
        }
      } else {
        for (const st of steps) {
          markUsageKeys.push([cid, st.stepKey]);
          markBillKeys.push([cid, st.stepKey]);
        }
      }
    } else {
      const rootSid = resolver.resolveOrSelf(cid);
      const activeSince = activeRuns.get(rootSid) || activeRuns.get(cid);
      for (const st of steps) {
        if (activeSince && st.tsMs >= activeSince - 5000) {
          const prev = skippedOffsets.get(cid) ?? Infinity;
          if (st.lineStartOffset < prev) skippedOffsets.set(cid, st.lineStartOffset);
          continue;
        }
        enqueueUsage(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, st.model, rootSid);
        enqueueBill(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, rootSid);
      }
    }
  }

  if (isAborted?.()) return { aborted: true };

  // Apply synchronously after abort check
  for (const [cid, data] of brainData) {
    const conv = ensureConv(cid);
    conv.firstTs = data.conv.firstTs;
    conv.firstType = data.conv.firstType;
    conv.hasUser = data.conv.hasUser;
    if (data.conv.envelopeParent && !conv.envelopeParent) conv.envelopeParent = data.conv.envelopeParent;
    if (data.conv.lastModel) conv.lastModel = data.conv.lastModel;
    for (const r of data.conv.refs) {
      if (conv.refs.length < 300 && !conv.refs.includes(r)) conv.refs.push(r);
    }
    const skipOff = skippedOffsets.get(cid);
    if (skipOff !== undefined && skipOff < data.completeOffset) {
      conv.offset = skipOff;
      conv.size = skipOff;
      conv.mtimeMs = 0;
    } else {
      conv.offset = data.completeOffset;
      conv.size = data.st.size;
      conv.mtimeMs = data.st.mtimeMs;
    }
  }

  for (const [cid, key] of markUsageKeys) addUsageStep(ensureConv(cid), key);
  for (const [cid, key] of markBillKeys) addBillStep(ensureConv(cid), key);

  let addedUsageSteps = 0;
  for (const [cid, key, tsMs, inRaw, cacheR, outT, model, attrSid] of toAddUsage) {
    if (!addUsageStep(ensureConv(cid), key)) continue;
    const iTok = inRaw + cacheR;
    usageAdd({ i: iTok, o: outT, ...(cacheR > 0 ? { c: cacheR } : {}) }, attrSid, model, tsMs);
    addedUsageSteps++;
  }
  let addedBillSteps = 0;
  for (const [cid, key, tsMs, inRaw, cacheR, outT, attrSid] of toAddBill) {
    if (!addBillStep(ensureConv(cid), key)) continue;
    const iTok = inRaw + cacheR;
    const pid = resolveProviderId(cid, attrSid);
    noteTokenDelta(pid, { i: iTok, o: outT, c: cacheR }, tsMs);
    addedBillSteps++;
  }

  markStateDirty();
  return {
    convs: brainData.size,
    addedUsageSteps,
    addedBillSteps,
  };
}

export function flushAgyUsageState(force = false) {
  if (!force && !stateDirty) return true;
  if (!flushUsage()) return false;
  if (!flushBill(true)) return false;
  const ok = writeAtomic(AGY_STATE_FILE, JSON.stringify(STATE), { mode: 0o600 });
  if (ok) stateDirty = false;
  return ok;
}

export function hasActiveAcpWork() {
  if (ACP_LIVE_CLIENTS.size > 0) return true;
  for (const e of ACP_POOL.values()) {
    if (!e) continue;
    if (e.busy || e.idleBurstActive || e.idleRun || e.bgTasks?.size > 0) return true;
    for (const rec of e.acpAgents?.values() || []) {
      if (rec && rec.status === "running") return true;
    }
  }
  return false;
}

export function setQuotaRefreshHook(fn) {
  quotaRefreshHook = typeof fn === "function" ? fn : null;
}

export function getAgyUsageState() {
  return STATE;
}

onShutdown("agy用量状态", () => flushAgyUsageState(false));

if (LIVE) {
  setTimeout(() => {
    ensureBootstrapped().catch((e) => log(`[agy-usage] 冷启引导失败: ${e?.message || e}`));
  }, 1500).unref?.();
  setInterval(() => {
    if (RUNS.size > 0 || hasActiveAcpWork()) {
      scanAgyBrain().catch(() => {});
      if (quotaRefreshHook) {
        Promise.resolve().then(() => quotaRefreshHook()).catch(() => {});
      } else {
        import("./login.mjs").then((m) => m?.refreshAgyQuotaIfDue?.()).catch(() => {});
      }
    }
  }, PERIODIC_SCAN_MS).unref?.();
}
