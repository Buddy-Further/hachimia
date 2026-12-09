import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { isObj, writeAtomic } from "./statefile.mjs";

const MAX_JOURNAL_BYTES = 16 << 20;

export function makeBrainBatchId() {
  return `${Date.now().toString(36)}-${crypto.randomBytes(6).toString("hex")}`;
}

export function readPendingBrainJournal(journalFile) {
  try {
    const st = fs.lstatSync(journalFile);
    if (st.isSymbolicLink() || !st.isFile() || st.size <= 0 || st.size > MAX_JOURNAL_BYTES) return null;
    const raw = fs.readFileSync(journalFile, "utf8");
    const j = JSON.parse(raw);
    if (!isObj(j) || j.v !== 1 || typeof j.batchId !== "string" || !j.batchId) return null;
    if (!Array.isArray(j.usageOps) || !Array.isArray(j.billOps) || !isObj(j.stateMarks)) return null;
    return j;
  } catch {
    return null;
  }
}

export function writePendingBrainJournal(journalFile, batch) {
  const payload = JSON.stringify(batch);
  if (Buffer.byteLength(payload, "utf8") > MAX_JOURNAL_BYTES) return false;
  return writeAtomic(journalFile, payload, { mode: 0o600 });
}

export function clearPendingBrainJournal(journalFile) {
  try {
    fs.rmSync(journalFile, { force: true });
  } catch {}
}

/**
 * 可崩溃恢复的三文件（USAGE / BILL / STATE）幂等提交协议（B6-03）：
 * 1. 先原子落盘带 batchId 的提交日志（journal）；
 * 2. USAGE 尚未应用该 batchId 时同步写入增量并记录 lastBrainBatchId 后立刻落盘；
 * 3. BILL 尚未应用该 batchId 时同步写入增量并记录 lastBrainBatchId 后立刻落盘；
 * 4. 幂等写入 STATE 去重键/游标/收据并落盘；
 * 5. 清理提交日志。
 * 任意相邻两步之间进程退出，重启恢复均按各账本的 lastBrainBatchId 跳过已落盘部分，零重复记账。
 */
export function executeBrainCommitBatch(journalFile, batch, hooks, opts = {}) {
  if (!batch || !batch.batchId) return { ok: false, phase: "invalid" };
  const crashAfter = opts.crashAfter || null;

  if (!opts.skipJournalWrite) {
    if (!writePendingBrainJournal(journalFile, batch)) {
      return { ok: false, phase: "journal" };
    }
    if (crashAfter === "journal") return { ok: false, crashedAt: "journal", batchId: batch.batchId };
  }

  if (batch.usageOps.length > 0 && hooks.getUsageBatchId() !== batch.batchId) {
    for (const op of batch.usageOps) hooks.applyUsageOp(op);
    hooks.setUsageBatchId(batch.batchId);
    if (!hooks.flushUsage()) return { ok: false, phase: "usage" };
    if (crashAfter === "usage") return { ok: false, crashedAt: "usage", batchId: batch.batchId };
  }

  if (batch.billOps.length > 0 && hooks.getBillBatchId() !== batch.batchId) {
    for (const op of batch.billOps) hooks.applyBillOp(op);
    hooks.setBillBatchId(batch.batchId);
    if (!hooks.flushBill()) return { ok: false, phase: "bill" };
    if (crashAfter === "bill") return { ok: false, crashedAt: "bill", batchId: batch.batchId };
  }

  hooks.applyStateMarks(batch.stateMarks);
  if (!hooks.flushState()) return { ok: false, phase: "state" };
  if (crashAfter === "state") return { ok: false, crashedAt: "state", batchId: batch.batchId };

  clearPendingBrainJournal(journalFile);
  return { ok: true, batchId: batch.batchId };
}
