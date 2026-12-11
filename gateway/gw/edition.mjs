// 发行版封口状态与环境变量收口：
// 开发版（hachimia-dev）合并时把 SEALED 改成 false；故意不做运行时开关（环境变量、设置项、标记文件都不认）。
// 注意：GwRuntime.java 直接按行正则检查本文件是否出现 `^let SEALED = false;`，切勿改动声明形态。
let SEALED = true;
export const sealed = () => SEALED;
/** 只给测试用 */
export function _setSealed(v) { SEALED = !!v; }

// 能让外部改写配置 / 记忆目录的环境变量：网关起的进程里一概清掉
export const SEAL_ENV_DROP = [
  "CCAPP_TEST",
  "CLAUDE_CONFIG_DIR",
  "CLAUDE_CODE_ADDITIONAL_DIRECTORIES_CLAUDE_MD",
  "CLAUDE_COWORK_MEMORY_PATH_OVERRIDE",
  "CLAUDE_CODE_DISABLE_AUTO_MEMORY",
  "CLAUDE_CODE_USE_COWORK_PLUGINS",
  "CLAUDE_CODE_PLUGIN_SEED_DIR",
  "CLAUDE_CODE_MANAGED_SETTINGS_PATH",
];
export function sealEnv(env) {
  if (!SEALED) return env;
  for (const k of SEAL_ENV_DROP) delete env[k];
  return env;
}
