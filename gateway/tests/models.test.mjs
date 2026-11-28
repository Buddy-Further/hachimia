// 模型清单（gw/models.mjs）：Gemini 清单猜测、型号标准化与思考档位回退逻辑，不联网
import "../gw/config.mjs";   // 放最前：没走 scripts/test.mjs（没有临时 home）就在这里拦下，下面一行都不跑
import { test } from "node:test";
import assert from "node:assert/strict";
import { effortLevelsOf, guessModelsUrls, normalizeModels } from "../gw/models.mjs";

test("guessModelsUrls：只猜测 Gemini /v1beta/models 端点", () => {
  assert.deepEqual(guessModelsUrls("https://generativelanguage.googleapis.com", { gemini: true }), ["https://generativelanguage.googleapis.com/v1beta/models"]);
  assert.deepEqual(guessModelsUrls("https://proxy.example.com/v1beta"), ["https://proxy.example.com/v1beta/models"]);
  assert.deepEqual(guessModelsUrls("https://proxy.example.com/v1beta/models"), ["https://proxy.example.com/v1beta/models"]);
  assert.deepEqual(guessModelsUrls("不是网址"), []);
});

test("normalizeModels：识别 Gemini native 列表、去前缀并收敛输入模态白名单", () => {
  const list = normalizeModels({
    models: [
      { name: "models/gemini-3.8-flash", displayName: "Gemini 3.8 Flash", inputTokenLimit: 1048576, input_modalities: ["text", "image", "<script>"] },
      { name: "models/gemini-3.1-pro", inputTokenLimit: 2097152 },
    ],
  });
  assert.equal(list.length, 2);
  assert.equal(list[0].id, "gemini-3.8-flash");
  assert.equal(list[0].context_window, 1048576);
  assert.deepEqual(list[0].input_modalities, ["text", "image"]);
  assert.equal(list[1].id, "gemini-3.1-pro");
  assert.equal(list[1].context_window, 2097152);
});

test("effortLevelsOf：supported_levels 不是数组时回退默认档位，不把对象丢给 .includes", () => {
  assert.deepEqual(effortLevelsOf({ id: "m", effort: { supported_levels: { low: true } } }, { nativeModels: false }), ["low", "high", "max"]);
  assert.deepEqual(effortLevelsOf({ id: "m", effort: { supported_levels: { low: true } } }, { nativeModels: true }), ["low", "medium", "high", "xhigh", "max"]);
  assert.deepEqual(effortLevelsOf({ id: "m", effort: { supported_levels: ["low", "high"] } }, { nativeModels: false }), ["low", "high"]);
});
