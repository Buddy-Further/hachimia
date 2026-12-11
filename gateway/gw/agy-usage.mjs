import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { CFG, LIVE, PATHS, SID_RE, log } from "./config.mjs";
import { isObj, loadState, writeAtomic } from "./statefile.mjs";
import { onShutdown } from "./crashguard.mjs";
import { RUNS } from "./runs.mjs";
import { ACP_LIVE_CLIENTS, ACP_POOL } from "./acp-pool.mjs";
import {
  BILL, PROVIDER, flushBill, getBillLastBrainBatchId, noteTokenDelta, providerById, setBillLastBrainBatchId,
} from "./providers.mjs";
import { sessModel } from "./sessmodel.mjs";
import { USAGE, flushUsage, usageAdd } from "./usage.mjs";
import {
  clearPendingBrainJournal, executeBrainCommitBatch, makeBrainBatchId, readPendingBrainJournal,
} from "./agy-journal.mjs";

const AGY_STATE_FILE = path.join(CFG.home, ".cache", "ccapp-agy-usage-state.json");
const AGY_JOURNAL_FILE = path.join(CFG.home, ".cache", "ccapp-agy-usage-journal.json");
const AGY_SHARD_DIR = path.join(CFG.home, ".cache", "ccapp-agy-usage-shards");
const BACKFILL_STATE_FILE = path.join(CFG.home, ".cache", "ccapp-backfill-applied.json");
const MODEL_SUFFIX_RE = /-(?:tiered-)?(?:xhigh|high|medium|low)$/;
const UUID_GLOBAL_RE = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi;
const ENVELOPE_SENDER_RE = /\[Message\][\s\S]*?\bsender=([A-Za-z0-9._-]+)\b/i;

const READ_CHUNK = 512 * 1024;
const MAX_SINGLE_LINE = 16 << 20;
const FOLLOWUP_DELAY_MS = 350;
const PERIODIC_SCAN_MS = 20_000;
const INLINE_EXTRA_KEY_CAP = 5000;
const INLINE_CLAUDE_TURN_CAP = 50000;
const MAX_SHARD_KEYS = 500_000;
const MAX_STATE_BYTES = 16 << 20;
const MAX_RECEIPTS_PER_CONV = 200;
const RECEIPT_TTL_MS = 7 * 86400e3;
const ASYNC_YIELD_BYTES = 1 << 20;

export function normAgyModel(model) {
  const s = String(model || "").trim();
  if (!s) return "antigravity";
  return s.replace(MODEL_SUFFIX_RE, "") || s;
}

/** 结合接口协议解析实际记账模型：OpenAI 兼容接口始终由本机转发层替换为上游配置模型，
 *  不采信 agy 写入 brain 转录本的 gemini-3.1-pro 占位名。 */
export function resolveUsageModel(rawModel, providerId = "", explicitModel = "") {
  const pid = typeof providerId === "string" ? providerId.trim() : "";
  const prov = pid ? providerById(pid) : null;
  if (prov?.protocol === "openai") {
    const real = String(explicitModel || prov.defaultModel || "").trim();
    if (real) return real;
  }
  return normAgyModel(rawModel || explicitModel || "antigravity");
}

function defaultBrainDir() {
  return path.join(CFG.home, ".gemini", "antigravity-cli", "brain");
}

function getBrainDir(brainDirOverride) {
  return brainDirOverride || defaultBrainDir();
}

function shardFileFor(kind, id) {
  const h = crypto.createHash("sha256").update(String(id)).digest("hex").slice(0, 24);
  return path.join(AGY_SHARD_DIR, `${kind}-${h}.json`);
}

function readShardJson(file) {
  try {
    const st = fs.lstatSync(file);
    if (st.isSymbolicLink() || !st.isFile() || st.size <= 0 || st.size > MAX_STATE_BYTES) return null;
    return JSON.parse(fs.readFileSync(file, "utf8"));
  } catch {
    return null;
  }
}

function removeShardFile(file) {
  try { fs.rmSync(file, { force: true }); } catch {}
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
    providerId: "",
    upstreamModel: "",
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
    if (Array.isArray(x) && x.length === 2) {
      const a = Number(x[0]), b = Number(x[1]);
      if (Number.isInteger(a) && Number.isInteger(b) && a >= 0 && b >= a && (b - a) <= MAX_SHARD_KEYS) {
        for (let v = a; v <= b && out.length < MAX_SHARD_KEYS; v++) {
          if (!seen.has(v)) { seen.add(v); out.push(v); }
        }
      }
      continue;
    }
    const n = Number(x);
    if (Number.isInteger(n) && n >= 0 && !seen.has(n) && out.length < MAX_SHARD_KEYS) {
      seen.add(n);
      out.push(n);
    }
  }
  out.sort((a, b) => a - b);
  return out;
}

function compressIntSteps(arr) {
  if (!Array.isArray(arr) || arr.length < 3) return Array.isArray(arr) ? arr : [];
  const out = [];
  let i = 0;
  while (i < arr.length) {
    let j = i;
    while (j + 1 < arr.length && arr[j + 1] === arr[j] + 1) j++;
    if (j - i >= 2) out.push([arr[i], arr[j]]);
    else {
      for (let k = i; k <= j; k++) out.push(arr[k]);
    }
    i = j + 1;
  }
  return out;
}

function cleanStrKeys(arr, cap = MAX_SHARD_KEYS) {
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

function mergeStrKeys(base, extra, cap = MAX_SHARD_KEYS) {
  if (!Array.isArray(extra) || !extra.length) return base;
  const seen = new Set(base);
  for (const x of extra) {
    if (typeof x !== "string" || !x || seen.has(x)) continue;
    if (base.length >= cap) break;
    seen.add(x);
    base.push(x);
  }
  return base;
}

function cleanReceiptsList(arr) {
  if (!Array.isArray(arr)) return [];
  const out = [];
  const seen = new Set();
  const minTs = Date.now() - RECEIPT_TTL_MS;
  for (const r of arr) {
    if (!isObj(r) || typeof r.id !== "string" || !r.id || seen.has(r.id)) continue;
    const tsMs = Number.isFinite(+r.tsMs) && +r.tsMs > 0 ? Math.floor(+r.tsMs) : 0;
    if (tsMs > 0 && tsMs < minTs) continue;
    const inT = Math.max(0, Math.floor(Number(r.in) || 0));
    const cacheT = Math.max(0, Math.floor(Number(r.cache) || 0));
    const outT = Math.max(0, Math.floor(Number(r.out) || 0));
    if (inT + cacheT + outT <= 0) continue;
    seen.add(r.id);
    out.push({ id: r.id, tsMs, in: inT, cache: cacheT, out: outT });
  }
  return out.slice(-MAX_RECEIPTS_PER_CONV);
}

function cleanConvState(raw, cid = null) {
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
  c.providerId = typeof raw.providerId === "string" ? raw.providerId : "";
  c.upstreamModel = typeof raw.upstreamModel === "string" ? raw.upstreamModel : "";
  c.maxStep = Number.isInteger(raw.maxStep) && raw.maxStep >= -1 ? raw.maxStep : -1;
  c.extraSteps = cleanIntSteps(raw.extraSteps);
  c.extraStepKeys = cleanStrKeys(raw.extraStepKeys, MAX_SHARD_KEYS);
  c.maxBillStep = Number.isInteger(raw.maxBillStep) && raw.maxBillStep >= -1 ? raw.maxBillStep : -1;
  c.extraBillSteps = cleanIntSteps(raw.extraBillSteps);
  c.extraBillKeys = cleanStrKeys(raw.extraBillKeys, MAX_SHARD_KEYS);
  if (cid && raw.keyShard) {
    const sh = readShardJson(shardFileFor("conv", cid));
    if (isObj(sh)) {
      mergeStrKeys(c.extraStepKeys, sh.u, MAX_SHARD_KEYS);
      mergeStrKeys(c.extraBillKeys, sh.b, MAX_SHARD_KEYS);
    }
  }
  return c;
}

const agyStateDefault = () => ({
  v: 1,
  bootstrapped: false,
  clearedAt: 0,
  clearIsolated: false,
  convs: Object.create(null),
  claudeTurns: Object.create(null),
  fallbackReceipts: Object.create(null),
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
      const clean = cleanConvState(raw, cid);
      if (clean) out.convs[cid] = clean;
    }
  }
  const ctShards = isObj(j.claudeTurnShards) ? j.claudeTurnShards : null;
  if (isObj(j.claudeTurns)) {
    for (const [sid, arr] of Object.entries(j.claudeTurns)) {
      if (!sid || sid === "__proto__" || sid === "constructor" || sid === "prototype") continue;
      const keys = cleanStrKeys(arr, MAX_SHARD_KEYS);
      if (ctShards && ctShards[sid]) {
        const sh = readShardJson(shardFileFor("ct", sid));
        if (Array.isArray(sh)) mergeStrKeys(keys, sh, MAX_SHARD_KEYS);
      }
      if (keys.length) out.claudeTurns[sid] = keys;
    }
  }
  if (isObj(j.fallbackReceipts)) {
    for (const [cid, arr] of Object.entries(j.fallbackReceipts)) {
      if (!cid || cid === "__proto__" || cid === "constructor" || cid === "prototype") continue;
      const list = cleanReceiptsList(arr);
      if (list.length) out.fallbackReceipts[cid] = list;
    }
  }
  return out;
}

const STATE = (() => {
  const loaded = loadState(AGY_STATE_FILE, { shape: agyStateShape, fallback: agyStateDefault, max: MAX_STATE_BYTES });
  return loaded.data;
})();

let stateDirty = false;
let stateCapacityBlocked = false;
let agyGen = 0;
let bootstrapPromise = null;
let followupTimer = null;
const pendingFollowupConvs = new Set();
let pendingFollowupProviders = null;
let pendingFollowupModels = null;
let pendingFollowupBrainDir = null;
let quotaRefreshHook = null;
const strKeySetCache = new WeakMap();

function getStrKeySet(arr) {
  let set = strKeySetCache.get(arr);
  if (!set) {
    set = new Set(arr);
    strKeySetCache.set(arr, set);
  }
  return set;
}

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
  const arr = conv[keyField];
  if (!Array.isArray(arr) || !arr.length) return false;
  return getStrKeySet(arr).has(String(key));
}

function addStepKey(conv, maxField, extraField, keyField, key) {
  if (typeof key === "number") return addIntStep(conv, maxField, extraField, key);
  const s = String(key);
  const arr = Array.isArray(conv[keyField]) ? conv[keyField] : (conv[keyField] = []);
  const set = getStrKeySet(arr);
  if (set.has(s)) return false;
  if (arr.length >= MAX_SHARD_KEYS) {
    stateCapacityBlocked = true;
    log(`[agy-usage] 去重键容量触达硬上限（${MAX_SHARD_KEYS}），停止提交以防静默截断`);
    return false;
  }
  set.add(s);
  arr.push(s);
  return true;
}

const hasUsageStep = (conv, key) => hasStepKey(conv, "maxStep", "extraSteps", "extraStepKeys", key);
const addUsageStep = (conv, key) => addStepKey(conv, "maxStep", "extraSteps", "extraStepKeys", key);
const hasBillStep = (conv, key) => hasStepKey(conv, "maxBillStep", "extraBillSteps", "extraBillKeys", key);
const addBillStep = (conv, key) => addStepKey(conv, "maxBillStep", "extraBillSteps", "extraBillKeys", key);

function addFallbackReceipt(convId, receipt) {
  if (!convId || !receipt || !receipt.id) return false;
  if (!Object.hasOwn(STATE.fallbackReceipts, convId)) STATE.fallbackReceipts[convId] = [];
  const list = STATE.fallbackReceipts[convId];
  if (list.some((r) => r.id === receipt.id)) return false;
  list.push(receipt);
  if (list.length > MAX_RECEIPTS_PER_CONV) list.splice(0, list.length - MAX_RECEIPTS_PER_CONV);
  markStateDirty();
  return true;
}

function consumeFallbackReceipt(convId, receiptId) {
  if (!convId || !receiptId || !Object.hasOwn(STATE.fallbackReceipts, convId)) return false;
  const list = STATE.fallbackReceipts[convId];
  const idx = list.findIndex((r) => r.id === receiptId);
  if (idx < 0) return false;
  list.splice(idx, 1);
  if (!list.length) delete STATE.fallbackReceipts[convId];
  markStateDirty();
  return true;
}

function flushStateOnly(force = false) {
  if (!force && !stateDirty) return true;
  if (stateCapacityBlocked) return false;
  const convOut = Object.create(null);
  const shardWrites = [];
  const shardRemovals = [];
  for (const [cid, conv] of Object.entries(STATE.convs)) {
    const uKeys = Array.isArray(conv.extraStepKeys) ? conv.extraStepKeys : [];
    const bKeys = Array.isArray(conv.extraBillKeys) ? conv.extraBillKeys : [];
    if (uKeys.length > MAX_SHARD_KEYS || bKeys.length > MAX_SHARD_KEYS) {
      stateCapacityBlocked = true;
      log(`[agy-usage] 会话 ${cid} 去重键超硬上限，停止写盘`);
      return false;
    }
    const needShard = uKeys.length > INLINE_EXTRA_KEY_CAP || bKeys.length > INLINE_EXTRA_KEY_CAP;
    const diskConv = {
      ...conv,
      extraSteps: compressIntSteps(conv.extraSteps),
      extraBillSteps: compressIntSteps(conv.extraBillSteps),
      extraStepKeys: needShard ? uKeys.slice(0, INLINE_EXTRA_KEY_CAP) : uKeys,
      extraBillKeys: needShard ? bKeys.slice(0, INLINE_EXTRA_KEY_CAP) : bKeys,
      ...(needShard ? { keyShard: true } : {}),
    };
    const sf = shardFileFor("conv", cid);
    if (needShard) {
      const sp = JSON.stringify({
        u: uKeys.slice(INLINE_EXTRA_KEY_CAP),
        b: bKeys.slice(INLINE_EXTRA_KEY_CAP),
      });
      if (Buffer.byteLength(sp, "utf8") > MAX_STATE_BYTES) {
        stateCapacityBlocked = true;
        log(`[agy-usage] 会话 ${cid} 分片超 16MiB 上限，停止写盘`);
        return false;
      }
      shardWrites.push([sf, sp]);
    } else {
      shardRemovals.push(sf);
    }
    convOut[cid] = diskConv;
  }

  const ctOut = Object.create(null);
  const ctShards = Object.create(null);
  let hasCtShard = false;
  for (const [sid, arr] of Object.entries(STATE.claudeTurns)) {
    const keys = Array.isArray(arr) ? arr : [];
    if (keys.length > MAX_SHARD_KEYS) {
      stateCapacityBlocked = true;
      log(`[agy-usage] 会话 ${sid} claudeTurns 超硬上限，停止写盘`);
      return false;
    }
    const sf = shardFileFor("ct", sid);
    if (keys.length > INLINE_CLAUDE_TURN_CAP) {
      const sp = JSON.stringify(keys.slice(INLINE_CLAUDE_TURN_CAP));
      if (Buffer.byteLength(sp, "utf8") > MAX_STATE_BYTES) {
        stateCapacityBlocked = true;
        log(`[agy-usage] 会话 ${sid} claudeTurns 分片超 16MiB 上限，停止写盘`);
        return false;
      }
      shardWrites.push([sf, sp]);
      ctOut[sid] = keys.slice(0, INLINE_CLAUDE_TURN_CAP);
      ctShards[sid] = true;
      hasCtShard = true;
    } else {
      ctOut[sid] = keys;
      shardRemovals.push(sf);
    }
  }

  const diskState = {
    v: STATE.v || 1,
    bootstrapped: !!STATE.bootstrapped,
    clearedAt: STATE.clearedAt || 0,
    clearIsolated: !!STATE.clearIsolated,
    convs: convOut,
    claudeTurns: ctOut,
    ...(hasCtShard ? { claudeTurnShards: ctShards } : {}),
    ...(Object.keys(STATE.fallbackReceipts || {}).length ? { fallbackReceipts: STATE.fallbackReceipts } : {}),
  };
  const json = JSON.stringify(diskState);
  if (Buffer.byteLength(json, "utf8") > MAX_STATE_BYTES) {
    stateCapacityBlocked = true;
    log("[agy-usage] 状态文件超 16MiB 上限，停止写盘以防重启损坏");
    return false;
  }
  for (const [sf, sp] of shardWrites) {
    if (!writeAtomic(sf, sp, { mode: 0o600 })) return false;
  }
  const ok = writeAtomic(AGY_STATE_FILE, json, { mode: 0o600 });
  if (ok) {
    stateDirty = false;
    for (const sf of shardRemovals) removeShardFile(sf);
  }
  return ok;
}

function applyStateMarks(marks) {
  if (!isObj(marks)) return;
  if (marks.bootstrapped) STATE.bootstrapped = true;
  if (Array.isArray(marks.convMeta)) {
    for (const m of marks.convMeta) {
      if (!m || !m.cid) continue;
      const conv = ensureConv(m.cid);
      if (!conv.firstTs && m.firstTs) conv.firstTs = m.firstTs;
      if (!conv.firstType && m.firstType) conv.firstType = m.firstType;
      if (m.hasUser) conv.hasUser = true;
      if (m.parentConv && !conv.parentConv) conv.parentConv = m.parentConv;
      if (m.envelopeParent && !conv.envelopeParent) conv.envelopeParent = m.envelopeParent;
      if (m.lastModel) conv.lastModel = m.lastModel;
      if (m.providerId) conv.providerId = m.providerId;
      if (m.upstreamModel) conv.upstreamModel = m.upstreamModel;
      if (Array.isArray(m.refs)) {
        for (const r of m.refs) if (conv.refs.length < 300 && !conv.refs.includes(r)) conv.refs.push(r);
      }
      if (Number.isInteger(m.offset) && m.offset >= 0) conv.offset = m.offset;
      if (Number.isInteger(m.size) && m.size >= 0) conv.size = m.size;
      if (Number.isFinite(m.mtimeMs) && m.mtimeMs >= 0) conv.mtimeMs = m.mtimeMs;
    }
  }
  if (Array.isArray(marks.usageKeys)) {
    for (const [cid, k] of marks.usageKeys) addUsageStep(ensureConv(cid), k);
  }
  if (Array.isArray(marks.billKeys)) {
    for (const [cid, k] of marks.billKeys) addBillStep(ensureConv(cid), k);
  }
  if (Array.isArray(marks.addReceipts)) {
    for (const [cid, receipt] of marks.addReceipts) addFallbackReceipt(cid, receipt);
  }
  if (Array.isArray(marks.consumeReceipts)) {
    for (const [cid, rid] of marks.consumeReceipts) consumeFallbackReceipt(cid, rid);
  }
  markStateDirty();
}

function getCommitHooks() {
  return {
    getUsageBatchId: () => USAGE.lastBrainBatchId || "",
    setUsageBatchId: (id) => { USAGE.lastBrainBatchId = id; },
    applyUsageOp: (op) => { usageAdd(op.d, op.sid, op.model, op.ts); },
    flushUsage: () => flushUsage(false),
    getBillBatchId: () => getBillLastBrainBatchId(),
    setBillBatchId: (id) => setBillLastBrainBatchId(id),
    applyBillOp: (op) => { noteTokenDelta(op.pid, op.d, op.ts); },
    flushBill: () => flushBill(true),
    applyStateMarks,
    flushState: () => flushStateOnly(true),
  };
}

let journalRecovered = false;

export function recoverPendingBrainJournal() {
  if (journalRecovered) return false;
  journalRecovered = true;
  const pending = readPendingBrainJournal(AGY_JOURNAL_FILE);
  if (!pending) return false;
  const res = executeBrainCommitBatch(AGY_JOURNAL_FILE, pending, getCommitHooks(), { skipJournalWrite: true });
  if (!res.ok) {
    journalRecovered = false;
    log(`[agy-usage] 启动恢复未完成记账批次 ${pending.batchId} 失败（phase=${res.phase}）`);
  }
  return res.ok;
}

// 在 ESM 循环模块图全部初始化完成后立即于微任务恢复未完成记账批次，避免顶层 TDZ（B6-03）
queueMicrotask(() => {
  try { recoverPendingBrainJournal(); } catch {}
});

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

function readLinesChunkedSync(tpath, st, startOffset, onLine, { includeTrailingEof = false } = {}) {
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
            onLine(buf.subarray(lineStart, lineEnd).toString("utf8"), pos + lineStart, false);
          }
          lineStart = nl + 1;
        }
        pos += lastNl + 1;
        continue;
      }
      // 无换行：可能是文件末尾未换行末行，或单行超 READ_CHUNK
      if (pos + n >= st.size && n < READ_CHUNK) {
        if (includeTrailingEof) {
          const lineEnd = n > 0 && buf[n - 1] === 0x0d ? n - 1 : n;
          if (lineEnd > 0) onLine(buf.subarray(0, lineEnd).toString("utf8"), pos, false);
          pos += n;
        }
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
            if (lineStr) onLine(lineStr, lineStartOffset, false);
          } else {
            onLine(null, lineStartOffset, true);
          }
          pos = cursor + nl + 1;
          foundNl = true;
          break;
        }
        total += nn;
        cursor += nn;
        if (!tooBig && total <= MAX_SINGLE_LINE) parts.push(nb.subarray(0, nn));
        else { tooBig = true; parts.length = 0; }
      }
      if (!foundNl) {
        if (includeTrailingEof) {
          if (!tooBig && total <= MAX_SINGLE_LINE) {
            let lineStr = Buffer.concat(parts).toString("utf8");
            if (lineStr.endsWith("\r")) lineStr = lineStr.slice(0, -1);
            if (lineStr) onLine(lineStr, lineStartOffset, false);
          } else {
            onLine(null, lineStartOffset, true);
          }
          pos = cursor;
        }
        break;
      }
    }
  } finally {
    if (fd !== null) try { fs.closeSync(fd); } catch {}
  }
  return pos;
}

async function readLinesChunkedAsync(tpath, st, startOffset, onLine, {
  includeTrailingEof = false, isAborted = null, yieldEveryBytes = ASYNC_YIELD_BYTES,
} = {}) {
  let fh = null;
  let pos = startOffset;
  let sinceYield = 0;
  const maybeYield = async (bytes) => {
    sinceYield += bytes;
    if (sinceYield >= yieldEveryBytes) {
      sinceYield = 0;
      await new Promise((r) => setImmediate(r));
    }
  };
  try {
    fh = await fs.promises.open(tpath, "r");
    while (pos < st.size) {
      if (isAborted?.()) return pos;
      const len = Math.min(READ_CHUNK, st.size - pos);
      const buf = Buffer.allocUnsafe(len);
      const { bytesRead: n } = await fh.read(buf, 0, len, pos);
      if (n <= 0) break;
      const lastNl = buf.lastIndexOf(0x0a, n - 1);
      if (lastNl >= 0) {
        let lineStart = 0;
        while (lineStart <= lastNl) {
          const nl = buf.indexOf(0x0a, lineStart);
          if (nl < 0 || nl > lastNl) break;
          const lineEnd = nl > lineStart && buf[nl - 1] === 0x0d ? nl - 1 : nl;
          if (lineEnd > lineStart) {
            onLine(buf.subarray(lineStart, lineEnd).toString("utf8"), pos + lineStart, false);
          }
          lineStart = nl + 1;
        }
        pos += lastNl + 1;
        await maybeYield(n);
        continue;
      }
      if (pos + n >= st.size && n < READ_CHUNK) {
        if (includeTrailingEof) {
          const lineEnd = n > 0 && buf[n - 1] === 0x0d ? n - 1 : n;
          if (lineEnd > 0) onLine(buf.subarray(0, lineEnd).toString("utf8"), pos, false);
          pos += n;
        }
        break;
      }
      const lineStartOffset = pos;
      const parts = [buf.subarray(0, n)];
      let total = n;
      let cursor = pos + n;
      let foundNl = false;
      let tooBig = false;
      await maybeYield(n);
      while (cursor < st.size) {
        if (isAborted?.()) return pos;
        const nextLen = Math.min(READ_CHUNK, st.size - cursor);
        const nb = Buffer.allocUnsafe(nextLen);
        const { bytesRead: nn } = await fh.read(nb, 0, nextLen, cursor);
        if (nn <= 0) break;
        const nl = nb.indexOf(0x0a, 0);
        if (nl >= 0 && nl < nn) {
          if (!tooBig && total + nl <= MAX_SINGLE_LINE) {
            parts.push(nb.subarray(0, nl));
            let lineStr = Buffer.concat(parts).toString("utf8");
            if (lineStr.endsWith("\r")) lineStr = lineStr.slice(0, -1);
            if (lineStr) onLine(lineStr, lineStartOffset, false);
          } else {
            onLine(null, lineStartOffset, true);
          }
          pos = cursor + nl + 1;
          foundNl = true;
          await maybeYield(nn);
          break;
        }
        total += nn;
        cursor += nn;
        if (!tooBig && total <= MAX_SINGLE_LINE) parts.push(nb.subarray(0, nn));
        else { tooBig = true; parts.length = 0; }
        await maybeYield(nn);
      }
      if (!foundNl) {
        if (includeTrailingEof) {
          if (!tooBig && total <= MAX_SINGLE_LINE) {
            let lineStr = Buffer.concat(parts).toString("utf8");
            if (lineStr.endsWith("\r")) lineStr = lineStr.slice(0, -1);
            if (lineStr) onLine(lineStr, lineStartOffset, false);
          } else {
            onLine(null, lineStartOffset, true);
          }
          pos = cursor;
        }
        break;
      }
    }
  } finally {
    if (fh !== null) try { await fh.close(); } catch {}
  }
  return pos;
}

function readTranscriptRange(tpath, st, startOffset, onLine) {
  return readLinesChunkedSync(tpath, st, startOffset, (line, off) => {
    if (line !== null) onLine(line, off);
  }, { includeTrailingEof: false });
}

function readTranscriptRangeAsync(tpath, st, startOffset, onLine, opts = {}) {
  return readLinesChunkedAsync(tpath, st, startOffset, (line, off) => {
    if (line !== null) onLine(line, off);
  }, { ...opts, includeTrailingEof: false });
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

function readMapValue(mapOrObj, key1, key2) {
  if (!mapOrObj) return "";
  if (mapOrObj instanceof Map) return mapOrObj.get(key1) || mapOrObj.get(key2) || "";
  return mapOrObj[key1] || mapOrObj[key2] || "";
}

function resolveProviderInfo(convId, attrSid, activeProviderMap, conv = null) {
  const direct = readMapValue(activeProviderMap, convId, attrSid);
  if (direct) return { providerId: direct, authoritative: true };
  for (const r of RUNS.values()) {
    if (!r.ended && (r.sessionId === attrSid || r.sessionId === convId)) {
      const p = r.exec?.provider || r.provider;
      if (p) return { providerId: p, authoritative: true };
    }
  }
  const pooled = ACP_POOL.get(attrSid) || ACP_POOL.get(convId);
  if (pooled?.providerId) return { providerId: pooled.providerId, authoritative: true };
  const remembered = (conv && conv.providerId)
    || STATE.convs[convId]?.providerId
    || STATE.convs[attrSid]?.providerId;
  if (remembered) return { providerId: remembered, authoritative: true };
  try {
    const sm = sessModel(attrSid);
    if (sm?.provider) return { providerId: sm.provider, authoritative: true };
  } catch { /* 会话模型未初始化时忽略并走兜底 */ }
  return { providerId: (PROVIDER?.login ? PROVIDER.id : null) || "antigravity", authoritative: false };
}

function resolveProviderId(convId, attrSid, activeProviderMap, conv = null) {
  return resolveProviderInfo(convId, attrSid, activeProviderMap, conv).providerId;
}

function resolveExplicitModel(convId, attrSid, providerId, activeModelMap, conv = null) {
  const direct = readMapValue(activeModelMap, convId, attrSid);
  if (direct) return String(direct).trim();
  for (const r of RUNS.values()) {
    if (!r.ended && (r.sessionId === attrSid || r.sessionId === convId)) {
      const p = r.exec?.provider || r.provider;
      if ((!providerId || p === providerId) && r.exec?.model) return String(r.exec.model).trim();
    }
  }
  const pooled = ACP_POOL.get(attrSid) || ACP_POOL.get(convId);
  if (pooled?.model && (!providerId || pooled.providerId === providerId)) return String(pooled.model).trim();
  const remembered = (conv && conv.upstreamModel)
    || STATE.convs[convId]?.upstreamModel
    || STATE.convs[attrSid]?.upstreamModel;
  return remembered ? String(remembered).trim() : "";
}

/** 滑窗查找最早精确匹配区间 [start, end]，保留原 O(turns × steps²) 语义但降为 O(turns × steps)（B6-10） */
function findEarliestStepWindow(brainSteps, cursor, ti, tc, to) {
  const n = brainSteps.length;
  const targetTot = ti + tc + to;
  let end = cursor;
  let si = 0, sc = 0, so = 0;
  for (let start = cursor; start < n; start++) {
    if (end < start) { end = start; si = 0; sc = 0; so = 0; }
    while (end < n && (si + sc + so) < targetTot) {
      const st = brainSteps[end];
      si += Math.max(0, st.in || 0);
      sc += Math.max(0, st.cache || 0);
      so += Math.max(0, st.out || 0);
      end++;
    }
    if (end > start && si === ti && sc === tc && so === to) {
      return [start, end - 1];
    }
    if (end > start) {
      const st0 = brainSteps[start];
      si -= Math.max(0, st0.in || 0);
      sc -= Math.max(0, st0.cache || 0);
      so -= Math.max(0, st0.out || 0);
    }
  }
  return null;
}

export function matchRecordedSteps(brainSteps, jsonlTurns) {
  const matched = new Set();
  const unmatchedTurns = [];
  const matches = [];
  let cursor = 0;
  for (const turn of jsonlTurns || []) {
    const ti = Math.max(0, turn.in || 0), tc = Math.max(0, turn.cache || 0), to = Math.max(0, turn.out || 0);
    if (ti === 0 && tc === 0 && to === 0) continue;
    const found = findEarliestStepWindow(brainSteps, cursor, ti, tc, to);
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

async function matchRecordedStepsAsync(brainSteps, jsonlTurns, { isAborted = null, yieldEveryOps = 40000 } = {}) {
  const matched = new Set();
  const unmatchedTurns = [];
  const matches = [];
  const n = brainSteps.length;
  let cursor = 0;
  let work = 0;
  for (const turn of jsonlTurns || []) {
    if (isAborted?.()) return { matched, unmatchedTurns, matches, aborted: true };
    const ti = Math.max(0, turn.in || 0), tc = Math.max(0, turn.cache || 0), to = Math.max(0, turn.out || 0);
    if (ti === 0 && tc === 0 && to === 0) continue;
    const found = findEarliestStepWindow(brainSteps, cursor, ti, tc, to);
    work += Math.max(1, n - cursor);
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
    if (work >= yieldEveryOps) {
      work = 0;
      await new Promise((r) => setImmediate(r));
    }
  }
  return { matched, unmatchedTurns, matches, aborted: false };
}

/** 对账延迟到达的 brain transcript 与此前 RPC 兜底记账收据：命中的步骤仅补去重键、不再重复加数（B6-06） */
function reconcileFallbackReceipts(cid, steps, conv) {
  const receipts = cid && Object.hasOwn(STATE.fallbackReceipts, cid) ? STATE.fallbackReceipts[cid] : null;
  if (!Array.isArray(receipts) || !receipts.length || !Array.isArray(steps) || !steps.length) {
    return { matchedKeys: new Set(), consumedIds: [] };
  }
  const unrecorded = steps.filter((st) => !hasUsageStep(conv, st.stepKey) || !hasBillStep(conv, st.stepKey));
  if (!unrecorded.length) return { matchedKeys: new Set(), consumedIds: [] };
  const matchedKeys = new Set();
  const consumedIds = [];
  const { matches, unmatchedTurns } = matchRecordedSteps(unrecorded, receipts);
  for (const { turn, stepKeys } of matches) {
    consumedIds.push(turn.id);
    for (const k of stepKeys) matchedKeys.add(k);
  }
  // 兜底：若 RPC 将缓存折入 input_tokens 导致 (in, cache) 拆分不同但 (in+cache, out) 一致且时间相近（±10 分钟），仍精准对账
  if (unmatchedTurns.length) {
    const remaining = unrecorded.filter((st) => !matchedKeys.has(st.stepKey));
    const foldedSteps = remaining.map((st) => ({ ...st, in: st.in + st.cache, cache: 0 }));
    const foldedReceipts = unmatchedTurns.map((r) => ({ ...r, in: r.in + r.cache, cache: 0 }));
    const folded = matchRecordedSteps(foldedSteps, foldedReceipts);
    const stepByKey = new Map(remaining.map((st) => [st.stepKey, st]));
    for (const { turn, stepKeys } of folded.matches) {
      const tsOk = !turn.tsMs || stepKeys.every((k) => {
        const st = stepByKey.get(k);
        return !st?.tsMs || Math.abs(st.tsMs - turn.tsMs) <= 600_000;
      });
      if (!tsOk) continue;
      consumedIds.push(turn.id);
      for (const k of stepKeys) matchedKeys.add(k);
    }
  }
  return { matchedKeys, consumedIds };
}

function makeClaudeJsonlCollector({ cutoff = 0, collectOldKeys = false } = {}) {
  const seen = new Map();
  const order = [];
  const oldKeys = collectOldKeys ? [] : null;
  let lineNo = 0;
  const onLine = (line, _off, skipped) => {
    lineNo++;
    if (skipped || !line) return;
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
  };
  return {
    onLine,
    result: () => ({ turns: order.map((k) => seen.get(k)), oldKeys: oldKeys || [] }),
  };
}

export function readClaudeJsonlSync(filePath, opts = {}) {
  try {
    const st = fs.lstatSync(filePath);
    if (st.isSymbolicLink() || !st.isFile() || st.size <= 0) return { turns: [], oldKeys: [] };
    const col = makeClaudeJsonlCollector(opts);
    readLinesChunkedSync(filePath, st, 0, col.onLine, { includeTrailingEof: true });
    return col.result();
  } catch {
    return { turns: [], oldKeys: [] };
  }
}

async function readClaudeJsonlAsync(filePath, opts = {}) {
  try {
    const st = fs.lstatSync(filePath);
    if (st.isSymbolicLink() || !st.isFile() || st.size <= 0) return { turns: [], oldKeys: [] };
    const col = makeClaudeJsonlCollector(opts);
    await readLinesChunkedAsync(filePath, st, 0, col.onLine, {
      includeTrailingEof: true,
      isAborted: opts.isAborted || null,
    });
    return col.result();
  } catch {
    return { turns: [], oldKeys: [] };
  }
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
  recoverPendingBrainJournal();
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
      const parsed = await readClaudeJsonlAsync(info.filePath, {
        cutoff: USAGE.since,
        collectOldKeys: shouldMarkOld,
        isAborted: () => gen !== agyGen,
      });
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
      const completeOffset = await readTranscriptRangeAsync(hit.tpath, hit.st, 0, (line, off) => {
        const st = parseBrainLine(line, off, cid, tmp, hit.st);
        if (st) steps.push(st);
      }, { isAborted: () => gen !== agyGen });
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
    const usageOps = [];
    const billOps = [];
    const usageKeys = [];
    const billKeys = [];
    const convMeta = [];
    const consumeReceipts = [];
    const seenBatchUsage = new Set();
    const seenBatchBill = new Set();
    const bKey = (cid, key) => `${cid}\0${typeof key}:${key}`;
    const stageUsage = (cid, conv, key, d, sid, model, ts) => {
      const bk = bKey(cid, key);
      if (seenBatchUsage.has(bk) || hasUsageStep(conv, key)) return;
      seenBatchUsage.add(bk);
      usageOps.push({ d, sid, model, ts });
      usageKeys.push([cid, key]);
    };
    const stageBill = (cid, conv, key, pid, d, ts) => {
      const bk = bKey(cid, key);
      if (seenBatchBill.has(bk) || hasBillStep(conv, key)) return;
      seenBatchBill.add(bk);
      billOps.push({ pid, d, ts });
      billKeys.push([cid, key]);
    };

    for (const [cid, data] of brainData) {
      if (gen !== agyGen) return false;
      const liveConv = Object.hasOwn(STATE.convs, cid) ? STATE.convs[cid] : null;
      const conv = data.conv;
      if (liveConv?.parentConv) conv.parentConv = liveConv.parentConv;
      const convHadPriorBrainSteps = conv.maxStep >= 0 || conv.extraSteps.length > 0
        || conv.extraStepKeys.some((k) => !k.startsWith("jsonl-debounce:"));
      const steps = data.steps;
      const cidLower = cid.toLowerCase();
      const hasClaude = claudeFiles.has(cidLower);
      let skippedActiveOffset = Infinity;
      const fb = reconcileFallbackReceipts(cid, steps, conv);
      for (const rid of fb.consumedIds) consumeReceipts.push([cid, rid]);
      for (const k of fb.matchedKeys) {
        usageKeys.push([cid, k]);
        billKeys.push([cid, k]);
      }

      if (hasClaude) {
        const canonicalSid = claudeFiles.get(cidLower)?.sid || cid;
        const jTurns = claudeTurnsBySid.get(canonicalSid) || claudeTurnsBySid.get(cid) || [];
        const uTotal = usageStBySid.get(canonicalSid) || usageStBySid.get(cid) || 0;
        const jPreTotal = jTurns.reduce((acc, t) => acc + (usageSince > 0 && t.tsMs < usageSince ? t.in + t.cache + t.out : 0), 0);
        const jPostTotal = jTurns.reduce((acc, t) => acc + (!(usageSince > 0 && t.tsMs < usageSince) ? t.in + t.cache + t.out : 0), 0);
        const preRecordedInUsage = uTotal > 0 && (isPreSinceImported || uTotal >= jPreTotal + jPostTotal);
        const { matches, aborted } = await matchRecordedStepsAsync(steps, jTurns, { isAborted: () => gen !== agyGen });
        if (aborted) return false;
        const recordedMatched = new Set();
        const unimportedMatched = new Set();
        const recordedTurns = [];
        for (const { turn, stepKeys } of matches) {
          const isPre = usageSince > 0 && turn.tsMs < usageSince;
          if (!isPre || preRecordedInUsage) {
            recordedTurns.push(turn);
            for (const k of stepKeys) {
              recordedMatched.add(k);
              usageKeys.push([cid, k]);
              billKeys.push([cid, k]);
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
              const pid = resolveProviderId(cid, canonicalSid, null, conv);
              const expM = resolveExplicitModel(cid, canonicalSid, pid, null, conv);
              stageUsage(
                cid, conv, synKey,
                { i: foundTurn.in + foundTurn.cache, o: foundTurn.out, ...(foundTurn.cache > 0 ? { c: foundTurn.cache } : {}) },
                canonicalSid, resolveUsageModel(foundTurn.model, pid, expM), foundTurn.tsMs,
              );
            }
          }
        }
        const activeSince = activeRuns.get(canonicalSid) || activeRuns.get(cid);
        const isUnimportedHistoricalPreSince = usageSince > 0 && !preRecordedInUsage && jPreTotal > 0 && jPostTotal === 0 && !activeSince;
        const claudePid = resolveProviderId(cid, canonicalSid, null, conv);
        const claudeExpM = resolveExplicitModel(cid, canonicalSid, claudePid, null, conv);
        for (const st of steps) {
          if (recordedMatched.has(st.stepKey) || unimportedMatched.has(st.stepKey) || fb.matchedKeys.has(st.stepKey)) continue;
          // 仅对纯历史未补算会话（全部 jsonl 轮次均早于 since）留待 /api/usage/import；不得误伤当前/跨 since 回合
          if (isUnimportedHistoricalPreSince && st.tsMs < usageSince) continue;
          if (activeSince && st.tsMs >= activeSince - 5000) {
            if (st.lineStartOffset < skippedActiveOffset) skippedActiveOffset = st.lineStartOffset;
            continue;
          }
          if (st.tsMs < (STATE.clearedAt || 0)) continue;
          const iTok = st.in + st.cache;
          const effModel = resolveUsageModel(st.model, claudePid, claudeExpM);
          stageUsage(cid, conv, st.stepKey, { i: iTok, o: st.out, ...(st.cache > 0 ? { c: st.cache } : {}) }, canonicalSid, effModel, st.tsMs);
          stageBill(cid, conv, st.stepKey, claudePid, { i: iTok, o: st.out, c: st.cache }, st.tsMs);
        }
      } else if (isDeletedMainSession(cid, conv, allUsageSids, usageStBySid)) {
        for (const st of steps) {
          usageKeys.push([cid, st.stepKey]);
          billKeys.push([cid, st.stepKey]);
        }
      } else {
        const rootSid = resolver.resolveOrSelf(cid);
        const activeSince = activeRuns.get(rootSid) || activeRuns.get(cid);
        const rootPid = resolveProviderId(cid, rootSid, null, conv);
        const rootExpM = resolveExplicitModel(cid, rootSid, rootPid, null, conv);
        for (const st of steps) {
          if (fb.matchedKeys.has(st.stepKey)) continue;
          if (activeSince && st.tsMs >= activeSince - 5000) {
            if (st.lineStartOffset < skippedActiveOffset) skippedActiveOffset = st.lineStartOffset;
            continue;
          }
          if (st.tsMs < (STATE.clearedAt || 0)) continue;
          const iTok = st.in + st.cache;
          const effModel = resolveUsageModel(st.model, rootPid, rootExpM);
          stageUsage(cid, conv, st.stepKey, { i: iTok, o: st.out, ...(st.cache > 0 ? { c: st.cache } : {}) }, rootSid, effModel, st.tsMs);
          stageBill(cid, conv, st.stepKey, rootPid, { i: iTok, o: st.out, c: st.cache }, st.tsMs);
        }
      }
      const nextOffset = skippedActiveOffset < data.completeOffset ? skippedActiveOffset : data.completeOffset;
      const nextSize = skippedActiveOffset < data.completeOffset ? nextOffset : data.st.size;
      const nextMtimeMs = skippedActiveOffset < data.completeOffset ? 0 : data.st.mtimeMs;
      convMeta.push({
        cid,
        firstTs: conv.firstTs,
        firstType: conv.firstType,
        hasUser: conv.hasUser,
        parentConv: conv.parentConv,
        envelopeParent: conv.envelopeParent,
        lastModel: conv.lastModel,
        refs: conv.refs,
        offset: nextOffset,
        size: nextSize,
        mtimeMs: nextMtimeMs,
      });
      data.steps = null;
    }

    if (gen !== agyGen) return false;
    if (stateCapacityBlocked) return false;
    const stateMarks = { bootstrapped: true, convMeta, usageKeys, billKeys, consumeReceipts };
    if (usageOps.length > 0 || billOps.length > 0) {
      const batch = { v: 1, batchId: makeBrainBatchId(), usageOps, billOps, stateMarks };
      const res = executeBrainCommitBatch(AGY_JOURNAL_FILE, batch, getCommitHooks(), { crashAfter: opts.crashAfter });
      if (!res.ok) return false;
      log(`[agy-usage] 冷启引导完成：补入 usage ${usageOps.length} 步，billing ${billOps.length} 步`);
    } else {
      applyStateMarks(stateMarks);
      flushUsage();
      flushBill(true);
      flushStateOnly(true);
    }
    return true;
  })().finally(() => {
    bootstrapPromise = null;
  });

  return bootstrapPromise;
}

function scanAgyBrainSync(opts = {}) {
  recoverPendingBrainJournal();
  if (stateCapacityBlocked) return { scanned: 0, addedUsageSteps: 0, addedBillSteps: 0, capacityBlocked: true };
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
      stagedMeta.push({ cid, conv, nextOffset: startOffset, nextSize: st.size, nextMtimeMs: st.mtimeMs, tmp: null });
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
    const entry = { cid, conv, tmp, steps: newSteps, nextOffset, nextSize: st.size, nextMtimeMs: st.mtimeMs };
    if (newSteps.length) parsedByConv.set(cid, entry);
    else stagedMeta.push(entry);
  }

  const entryToMeta = (entry) => ({
    cid: entry.cid,
    firstTs: entry.tmp?.firstTs || 0,
    firstType: entry.tmp?.firstType || null,
    hasUser: !!entry.tmp?.hasUser,
    envelopeParent: entry.tmp?.envelopeParent || null,
    lastModel: entry.tmp?.lastModel || "",
    providerId: entry.tmp?.providerId || "",
    upstreamModel: entry.tmp?.upstreamModel || "",
    refs: entry.tmp?.refs || [],
    offset: entry.nextOffset,
    size: entry.nextSize,
    mtimeMs: entry.nextMtimeMs,
  });

  if (!parsedByConv.size) {
    if (stagedMeta.length) applyStateMarks({ convMeta: stagedMeta.map(entryToMeta) });
    return { scanned: targetIds.length, addedUsageSteps: 0, addedBillSteps: 0 };
  }

  const resolver = createRootResolver({ brainDir: bdir, extraConvs });
  const clearedAt = STATE.clearedAt || 0;
  const usageOps = [];
  const billOps = [];
  const usageKeys = [];
  const billKeys = [];
  const convMeta = [];
  const consumeReceipts = [];
  const seenBatchUsage = new Set();
  const seenBatchBill = new Set();
  const bKey = (cid, key) => `${cid}\0${typeof key}:${key}`;

  for (const [cid, entry] of parsedByConv) {
    const { conv, steps } = entry;
    const attrSid = resolver.resolveOrSelf(cid);
    const pidInfo = resolveProviderInfo(cid, attrSid, opts.activeProviderMap, conv);
    const pid = pidInfo.providerId;
    const explicitModel = resolveExplicitModel(cid, attrSid, pid, opts.activeModelMap, conv);
    const provObj = pid ? providerById(pid) : null;
    if (pidInfo.authoritative && entry.tmp) {
      entry.tmp.providerId = pid;
      if (provObj?.protocol === "openai") {
        const upM = String(explicitModel || provObj.defaultModel || "").trim();
        if (upM) entry.tmp.upstreamModel = upM;
      }
    }
    const clearedOff = conv.clearedOffset || 0;
    const fb = reconcileFallbackReceipts(cid, steps, conv);
    for (const rid of fb.consumedIds) consumeReceipts.push([cid, rid]);
    for (const k of fb.matchedKeys) {
      usageKeys.push([cid, k]);
      billKeys.push([cid, k]);
    }
    for (const st of steps) {
      if (fb.matchedKeys.has(st.stepKey)) continue;
      if (clearedAt > 0 && (st.tsMs < clearedAt || st.lineStartOffset < clearedOff)) {
        // 清空边界前的旧步骤绝不混入实时 usage 去重键，留待手动历史补算准确恢复
        continue;
      }
      const iTok = st.in + st.cache;
      const bk = bKey(cid, st.stepKey);
      if (!seenBatchUsage.has(bk) && !hasUsageStep(conv, st.stepKey)) {
        seenBatchUsage.add(bk);
        usageOps.push({
          d: { i: iTok, o: st.out, ...(st.cache > 0 ? { c: st.cache } : {}) },
          sid: attrSid,
          model: resolveUsageModel(st.model, pid, explicitModel),
          ts: st.tsMs,
        });
        usageKeys.push([cid, st.stepKey]);
      }
      if (!seenBatchBill.has(bk) && !hasBillStep(conv, st.stepKey)) {
        seenBatchBill.add(bk);
        billOps.push({ pid, d: { i: iTok, o: st.out, c: st.cache }, ts: st.tsMs });
        billKeys.push([cid, st.stepKey]);
      }
    }
    convMeta.push(entryToMeta(entry));
  }
  for (const entry of stagedMeta) convMeta.push(entryToMeta(entry));

  const stateMarks = { convMeta, usageKeys, billKeys, consumeReceipts };
  if (!opts.noFlush && (usageOps.length > 0 || billOps.length > 0)) {
    const batch = { v: 1, batchId: makeBrainBatchId(), usageOps, billOps, stateMarks };
    const commitRes = executeBrainCommitBatch(AGY_JOURNAL_FILE, batch, getCommitHooks(), { crashAfter: opts.crashAfter });
    if (!commitRes.ok) {
      return {
        scanned: targetIds.length,
        addedUsageSteps: 0,
        addedBillSteps: 0,
        commitFailed: true,
        ...(commitRes.crashedAt ? { crashedAt: commitRes.crashedAt } : {}),
      };
    }
  } else {
    for (const op of usageOps) usageAdd(op.d, op.sid, op.model, op.ts);
    for (const op of billOps) noteTokenDelta(op.pid, op.d, op.ts);
    applyStateMarks(stateMarks);
    if (!opts.noFlush && (usageKeys.length > 0 || billKeys.length > 0 || consumeReceipts.length > 0)) {
      flushStateOnly(true);
    }
  }
  return { scanned: targetIds.length, addedUsageSteps: usageOps.length, addedBillSteps: billOps.length };
}

/** 主回合、idle burst、自动标题共用的 RPC 兜底记账与持久化收据入口（B6-06） */
export function recordRpcFallbackUsage({
  convId = null,
  rootSid = null,
  turnId = null,
  providerId = "antigravity",
  model = "antigravity",
  iTok = 0,
  oTok = 0,
  cTok = 0,
  extraUsage = null,
  tsMs = Date.now(),
  crashAfter = null,
} = {}) {
  recoverPendingBrainJournal();
  const effTs = Number.isFinite(Number(tsMs)) && Number(tsMs) > 0 ? Math.floor(Number(tsMs)) : Date.now();
  const inTotal = Math.max(0, Math.floor(Number(iTok) || 0));
  const outTotal = Math.max(0, Math.floor(Number(oTok) || 0));
  const cacheTotal = Math.max(0, Math.floor(Number(cTok) || 0));
  const hasTokens = inTotal > 0 || outTotal > 0 || cacheTotal > 0;
  const cid = convId && SID_RE.test(String(convId)) ? String(convId) : null;
  const attrSid = rootSid || cid || null;
  const normM = resolveUsageModel(model || "antigravity", providerId);
  const rid = String(turnId || makeBrainBatchId());

  const existing = cid && Object.hasOwn(STATE.fallbackReceipts, cid)
    ? STATE.fallbackReceipts[cid].some((r) => r.id === rid)
    : false;
  const d = {};
  if (extraUsage && typeof extraUsage === "object") {
    for (const k of ["m", "t", "tl"]) if (extraUsage[k]) d[k] = extraUsage[k];
  }
  if (hasTokens && !existing) {
    if (inTotal > 0) d.i = inTotal;
    if (outTotal > 0) d.o = outTotal;
    if (cacheTotal > 0) d.c = cacheTotal;
  }

  const usageOps = Object.keys(d).length ? [{ d, sid: attrSid, model: normM, ts: effTs }] : [];
  const billOps = (hasTokens && !existing)
    ? [{ pid: providerId || "antigravity", d: { i: inTotal, o: outTotal, c: cacheTotal }, ts: effTs }]
    : [];
  const addReceipts = (cid && hasTokens && !existing)
    ? [[cid, { id: rid, tsMs: effTs, in: Math.max(0, inTotal - cacheTotal), cache: cacheTotal, out: outTotal }]]
    : [];

  if (!usageOps.length && !billOps.length && !addReceipts.length) {
    return { ok: true, recorded: false, duplicate: existing };
  }
  if (stateCapacityBlocked) return { ok: false, recorded: false, capacityBlocked: true };

  if (addReceipts.length || (usageOps.length && billOps.length)) {
    const batch = {
      v: 1,
      batchId: makeBrainBatchId(),
      usageOps,
      billOps,
      stateMarks: { addReceipts },
    };
    const res = executeBrainCommitBatch(AGY_JOURNAL_FILE, batch, getCommitHooks(), { crashAfter });
    return { ok: res.ok, recorded: res.ok, receiptId: rid, ...(res.crashedAt ? { crashedAt: res.crashedAt } : {}) };
  }
  for (const op of usageOps) usageAdd(op.d, op.sid, op.model, op.ts);
  flushUsage(false);
  return { ok: true, recorded: true, receiptId: rid };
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
  const activeModelMap = opts.activeModelMap || (opts.model
    ? { [convId]: opts.model, ...(opts.rootSid ? { [opts.rootSid]: opts.model } : {}) }
    : undefined);
  return scanAgyBrain({
    ...opts,
    focusConvs: [convId],
    ...(activeProviderMap ? { activeProviderMap } : {}),
    ...(activeModelMap ? { activeModelMap } : {}),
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
  if (opts.activeModelMap) {
    pendingFollowupModels ||= new Map();
    const entries = opts.activeModelMap instanceof Map
      ? opts.activeModelMap.entries()
      : Object.entries(opts.activeModelMap);
    for (const [k, v] of entries) if (k && v) pendingFollowupModels.set(k, v);
  }
  if (followupTimer) clearTimeout(followupTimer);
  followupTimer = setTimeout(() => {
    followupTimer = null;
    const focus = pendingFollowupConvs.size ? [...pendingFollowupConvs] : null;
    const apm = pendingFollowupProviders;
    const amm = pendingFollowupModels;
    const bdir = pendingFollowupBrainDir;
    pendingFollowupConvs.clear();
    pendingFollowupProviders = null;
    pendingFollowupModels = null;
    pendingFollowupBrainDir = null;
    scanAgyBrain({
      ...(focus ? { focusConvs: focus } : {}),
      ...(apm ? { activeProviderMap: apm } : {}),
      ...(amm ? { activeModelMap: amm } : {}),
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
  recoverPendingBrainJournal();
  agyGen++;
  clearPendingBrainJournal(AGY_JOURNAL_FILE);
  stateCapacityBlocked = false;
  const bdir = getBrainDir(brainDir);
  if (!STATE.bootstrapped && (hasExistingLedger() || prevUsage)) {
    populateBillingBaselineSync(bdir, prevUsage);
  }
  STATE.bootstrapped = true;
  STATE.clearedAt = Number.isFinite(Number(clearedAt)) ? Math.floor(Number(clearedAt)) : Date.now();
  STATE.clearIsolated = true;
  for (const sid of Object.keys(STATE.claudeTurns || {})) removeShardFile(shardFileFor("ct", sid));
  STATE.claudeTurns = Object.create(null);
  STATE.fallbackReceipts = Object.create(null);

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
    const seen = getStrKeySet(arr);
    for (const k of keys) {
      if (typeof k === "string" && k && !seen.has(k)) {
        if (arr.length >= MAX_SHARD_KEYS) {
          stateCapacityBlocked = true;
          log(`[agy-usage] claudeTurns 容量触达硬上限（${MAX_SHARD_KEYS}），停止写入`);
          return;
        }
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
      for (const sid of Object.keys(STATE.claudeTurns || {})) removeShardFile(shardFileFor("ct", sid));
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
  crashAfter = null,
} = {}) {
  await ensureBootstrapped({ brainDir });
  if (isAborted?.()) return { aborted: true };
  if (stateCapacityBlocked) return { convs: 0, addedUsageSteps: 0, addedBillSteps: 0, capacityBlocked: true };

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
    const completeOffset = await readTranscriptRangeAsync(hit.tpath, hit.st, 0, (line, off) => {
      const step = parseBrainLine(line, off, cid, tmp, hit.st);
      if (step) steps.push(step);
    }, { isAborted });
    if (isAborted?.()) return { aborted: true };
    if (!tmp.firstTs) tmp.firstTs = Math.floor(hit.st.birthtimeMs || hit.st.mtimeMs || Date.now());
    brainData.set(cid, { conv: tmp, steps, completeOffset, st: hit.st });
    extraConvs.set(cid, tmp);
    await new Promise((r) => setImmediate(r));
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

  const usageOps = [];
  const billOps = [];
  const usageKeys = [];
  const billKeys = [];
  const consumeReceipts = [];
  const seenUsage = new Set();
  const seenBill = new Set();
  const batchKey = (cid, key) => `${cid}\0${typeof key}:${key}`;
  const enqueueUsage = (cid, conv, key, tsMs, inRaw, cacheR, outT, model, attrSid) => {
    const bk = batchKey(cid, key);
    if (seenUsage.has(bk) || hasUsageStep(conv, key)) return;
    seenUsage.add(bk);
    const pid = resolveProviderId(cid, attrSid, null, conv);
    const expM = resolveExplicitModel(cid, attrSid, pid, null, conv);
    usageOps.push({
      d: { i: inRaw + cacheR, o: outT, ...(cacheR > 0 ? { c: cacheR } : {}) },
      sid: attrSid,
      model: resolveUsageModel(model, pid, expM),
      ts: tsMs,
    });
    usageKeys.push([cid, key]);
  };
  const enqueueBill = (cid, conv, key, tsMs, inRaw, cacheR, outT, attrSid) => {
    const bk = batchKey(cid, key);
    if (seenBill.has(bk) || hasBillStep(conv, key)) return;
    seenBill.add(bk);
    billOps.push({
      pid: resolveProviderId(cid, attrSid, null, conv),
      d: { i: inRaw + cacheR, o: outT, c: cacheR },
      ts: tsMs,
    });
    billKeys.push([cid, key]);
  };
  const skippedOffsets = new Map(); // cid -> min lineStartOffset skipped

  const nowMs = Date.now();
  for (const [cid, data] of brainData) {
    if (isAborted?.()) return { aborted: true };
    const { conv, steps } = data;
    const cidLower = cid.toLowerCase();
    const hasClaude = claudeLowerMap.has(cidLower);
    const convHadPriorBrainSteps = conv.maxStep >= 0 || conv.extraSteps.length > 0
      || conv.extraStepKeys.some((k) => !k.startsWith("jsonl-debounce:"));
    const fb = reconcileFallbackReceipts(cid, steps, conv);
    for (const rid of fb.consumedIds) consumeReceipts.push([cid, rid]);
    for (const k of fb.matchedKeys) {
      usageKeys.push([cid, k]);
      billKeys.push([cid, k]);
    }

    if (hasClaude) {
      const canonicalSid = claudeLowerMap.get(cidLower);
      const jTurns = claudeTurnsBySid.get(canonicalSid) || claudeTurnsBySid.get(cid) || [];
      const { unmatchedTurns, matches, aborted } = await matchRecordedStepsAsync(steps, jTurns, { isAborted });
      if (aborted) return { aborted: true };

      if (wasCleared) {
        const activeSince = activeRuns.get(canonicalSid) || activeRuns.get(cid);
        for (const st of steps) {
          if (fb.matchedKeys.has(st.stepKey)) continue;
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
              usageKeys.push([cid, k]);
              billKeys.push([cid, k]);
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
          if (recordedMatched.has(st.stepKey) || fb.matchedKeys.has(st.stepKey)) continue;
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
          if (fb.matchedKeys.has(st.stepKey)) continue;
          enqueueUsage(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, st.model, cid);
          enqueueBill(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, cid);
        }
      } else {
        for (const st of steps) {
          usageKeys.push([cid, st.stepKey]);
          billKeys.push([cid, st.stepKey]);
        }
      }
    } else {
      const rootSid = resolver.resolveOrSelf(cid);
      const activeSince = activeRuns.get(rootSid) || activeRuns.get(cid);
      for (const st of steps) {
        if (fb.matchedKeys.has(st.stepKey)) continue;
        if (activeSince && st.tsMs >= activeSince - 5000) {
          const prev = skippedOffsets.get(cid) ?? Infinity;
          if (st.lineStartOffset < prev) skippedOffsets.set(cid, st.lineStartOffset);
          continue;
        }
        enqueueUsage(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, st.model, rootSid);
        enqueueBill(cid, conv, st.stepKey, st.tsMs, st.in, st.cache, st.out, rootSid);
      }
    }
    data.steps = null;
    await new Promise((r) => setImmediate(r));
  }

  if (isAborted?.()) return { aborted: true };

  const convMeta = [];
  for (const [cid, data] of brainData) {
    const skipOff = skippedOffsets.get(cid);
    const hasSkip = skipOff !== undefined && skipOff < data.completeOffset;
    convMeta.push({
      cid,
      firstTs: data.conv.firstTs,
      firstType: data.conv.firstType,
      hasUser: data.conv.hasUser,
      envelopeParent: data.conv.envelopeParent,
      lastModel: data.conv.lastModel,
      refs: data.conv.refs,
      offset: hasSkip ? skipOff : data.completeOffset,
      size: hasSkip ? skipOff : data.st.size,
      mtimeMs: hasSkip ? 0 : data.st.mtimeMs,
    });
  }

  const stateMarks = { convMeta, usageKeys, billKeys, consumeReceipts };
  if (usageOps.length > 0 || billOps.length > 0) {
    const batch = { v: 1, batchId: makeBrainBatchId(), usageOps, billOps, stateMarks };
    const commitRes = executeBrainCommitBatch(AGY_JOURNAL_FILE, batch, getCommitHooks(), { crashAfter });
    if (!commitRes.ok) {
      return {
        convs: brainData.size,
        addedUsageSteps: 0,
        addedBillSteps: 0,
        commitFailed: true,
        ...(commitRes.crashedAt ? { crashedAt: commitRes.crashedAt } : {}),
      };
    }
  } else {
    applyStateMarks(stateMarks);
  }

  return {
    convs: brainData.size,
    addedUsageSteps: usageOps.length,
    addedBillSteps: billOps.length,
  };
}

export function flushAgyUsageState(force = false) {
  if (!force && !stateDirty) return true;
  if (!flushUsage()) return false;
  if (!flushBill(true)) return false;
  return flushStateOnly(force);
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
  recoverPendingBrainJournal();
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
