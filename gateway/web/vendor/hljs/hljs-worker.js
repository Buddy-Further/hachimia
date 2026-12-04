// 同源经典 Worker：长代码块语法高亮只在这里跑，不占主线程；符合 script-src 'self' CSP。
"use strict";
importScripts("/vendor/hljs/highlight.min.js");

const MAX_CHARS = 48000;
const MAX_LINES = 600;

function withinBudget(text) {
  if (typeof text !== "string" || !text || text.length > MAX_CHARS) return false;
  let lines = 1, at = -1;
  while ((at = text.indexOf("\n", at + 1)) >= 0) if (++lines > MAX_LINES) return false;
  return true;
}

self.onmessage = ({ data }) => {
  if (!data || !Number.isSafeInteger(data.id) || data.id < 1) return;
  const { id, lang, text } = data;
  let html = null, unknown = false;
  try {
    const H = self.hljs;
    if (H && typeof lang === "string" && lang) {
      if (!H.getLanguage(lang)) unknown = true;
      else if (withinBudget(text)) html = H.highlight(text, { language: lang, ignoreIllegals: true }).value;
    }
  } catch {}
  self.postMessage(unknown ? { id, html: null, unknown: true } : { id, html });
};
