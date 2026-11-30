// 对话视图源码（v0.2.3 起从 02-chat-view.js 按原顺序拆成 02 / 02a / 02b / 02c 四段，网关下发时仍拼成同一个 app.js）。
// 测试按标记切片时可能跨段，所以这里按文件名顺序把 02*.js 拼回去，和拆之前的切片结果逐字相同（只多两行段首注释）。
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const APP = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../../web/app");
let cache = null;
export function chatViewSrc() {
  if (cache == null) {
    cache = fs.readdirSync(APP).filter((f) => /^02[a-z]?-.*\.js$/.test(f)).sort()
      .map((f) => fs.readFileSync(path.join(APP, f), "utf8")).join("");
  }
  return cache;
}
