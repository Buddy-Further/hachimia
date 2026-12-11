# Hachimia Formal Verification Suite (`formal/`)

> **English Overview** — Machine-checked formal verification suite for Hachimia's security boundaries, gateway protocols, scheduler arithmetic, and Android native state machines, written in **Lean 4.36.0** using **pure core `Init` only** (zero Mathlib, zero external packages). Across **8 models (15,254 lines)**, **391 kernel-checked theorems** (**358** public top-level theorems + **33** `private` helper theorems, **0 `sorry`**, **0 custom axioms**) prove positive safety/liveness invariants, construct **68 machine-checked counterexample theorems** exposing real defects reproduced on Node.js / JVM, and verify **72 fixed-model theorems** backed by automated Node & Java regression suites.

**中文定位**：本目录沉淀 Hachimia 在鉴权防线、文件系统路径隔离、SSE 事件总线与重放背压、任务队列与状态修复、定时调度器、Android 聊天分页滑窗、权限作用域追踪以及隔离 WebView Surface 策略等 8 大核心模块上的 **Lean 4.36.0** 形式化模型与机器证明。所有模型均采用「真实生产代码 1-to-1 建模 → 机器证明正向不变量 → 机器反例精准定位真实漏洞 → 修复版通用证明 + Node/Java 自动化回归」四步闭环。

- 相关工程复盘与红队模式总览：[正确性工程、红队复盘与形式化验证闭环](../docs/engineering/correctness-and-redteam.md)
- 项目安全边界与信任假设：[SECURITY.md](../SECURITY.md)
- 原生性能调优与测量体系：[性能工程与 120/144Hz 调优实录](../docs/engineering/performance-engineering.md)

---

## Quickstart / 快速验证

### 1. 运行全量 Lean 4 内核校验（推荐）

要求本机已安装 Lean 4.36.0（位于 `PATH` 或 `~/.hachimia/bin/lean`）：

```sh
sh formal/verify.sh
```

[verify.sh](./verify.sh) 会逐一用 `lean` 编译检查 `formal/*.lean` 中的全部 8 个模型，输出每条 `#print axioms` 审计结果，并在发现任意编译错误、警告或 `sorryAx` 时立刻以非零退出码终止。

### 2. 校验单个模型

```sh
lean formal/AccessAuth.lean
lean formal/PathGuard.lean
```

### 3. 运行对应的 Node.js / Java 自动化回归测试

```sh
# 后端 4 份 Lean 4 专项回归套件（24 个测试用例）
node --test gateway/tests/lean4-p0p1-security-bus.test.mjs \
            gateway/tests/lean4-p0p1-queue-reconcile.test.mjs \
            gateway/tests/lean4-p0p1-sched.test.mjs \
            gateway/tests/lean4-p2-fixes.test.mjs

# Android 纯 JVM 回归测试（含 PageWindowReducer / PermModeScopeTracker / SurfacePolicies 契约）
sh scripts/java-tests.sh
```

---

## Suite Statistics / 套件精确统计

以下统计直接核对自 `formal/*.lean` 源码与 `sh formal/verify.sh` 实测输出：

| 指标 | 实测值 | 说明 |
|---|---:|---|
| 校验工具链 | **Lean 4.36.0** | `aarch64-unknown-linux-gnu` Release 内核实测全绿 |
| 外部依赖 | **0（纯 `Init`）** | 零 `import`、零 Mathlib、零第三方包，单文件独立编译 |
| 模型文件数 | **8** | 后端网关 5 个 + Android 原生模型 3 个 |
| 总代码行数 | **15,254** | 含 1-to-1 生产代码行号映射、模型定义、证明与公理审计 |
| 定理总数（`theorem`） | **391** | **358** 条公开顶层定理 + **33** 条 `private theorem` 辅助引理（0 条 `lemma`） |
| 反例定理数 | **68** | 逐一在 Lean 内核中构造具体见证并经 Node.js / JVM 独立复现 |
| 修复验证定理数 | **72** | 在修复版转换/策略模型上证明对任意可达状态/输入的通用安全或活性 |
| `#print axioms` 审计条数 | **243** | 仅允许标准内核公理 `propext` / `Classical.choice` / `Quot.sound`（或无公理） |
| `sorry` / `sorryAx` / 自定义 `axiom` | **0** | 强制门禁零容忍 |

---

## 8-Model Index / 8 大形式化模型完整索引表

> 注：表中「定理数」记为 `总计 (公开 + 私有)`；「已落地回归」区分已完成生产修复并入自动化测试的套件，以及作为契约/后续加固蓝图的模块。

| 模型文件 | 行数 | 定理数 | 对应生产代码模块 | 机器证明核心反例清单（精选） | 修复验证定理（精选） | 对应 Node / Java 回归测试 |
|---|---:|---:|---|---|---|---|
| [AccessAuth.lean](./AccessAuth.lean) | 2,265 | 49 (28+21) | [access.mjs](../gateway/gw/access.mjs)、[server.mjs](../gateway/server.mjs)、[http.mjs](../gateway/gw/http.mjs)、[devside.mjs](../gateway/gw/devside.mjs) | 7 条反例：`counterexample_1_devside_app_get_method_confusion`（`/api/app/*` 允许 GET 触发特权写操作）、`counterexample_2_cookie_post_without_origin_or_fetch_metadata`、`counterexample_3_unauth_non_api_mutates_last_lang`（未鉴权非 API 请求篡改全局 `LAST_LANG`）、`counterexample_4_sigOk_fifo_eviction_enables_replay_universal` 及 `counterexample_4_production_cap_8000_replay`（FIFO 满容驱逐致签名重放）、`counterexample_5_cookie_shadowing_at_9th_match`（第 9 个同名 Cookie 遮蔽）、`counterexample_6_query_token_mints_cookie_in_prefix_mode` | 6 条：`fixed_devside_mutating_ops_require_post`、`fixed_unauth_request_preserves_lastLang`、`fixed_sigOk_unconditional_replay_immunity`、`fixed_cookie_write_requires_origin_and_same_origin_site`、`fixed_prefix_mode_never_sets_query_cookie` | [lean4-p0p1-security-bus.test.mjs](../gateway/tests/lean4-p0p1-security-bus.test.mjs)、[lean4-p2-fixes.test.mjs](../gateway/tests/lean4-p2-fixes.test.mjs) |
| [BusReplay.lean](./BusReplay.lean) | 1,667 | 41 (41+0) | [bus.mjs](../gateway/gw/bus.mjs)、[native.mjs](../gateway/gw/native.mjs)、[queue.mjs](../gateway/gw/queue.mjs) | 11 条反例：`counterexample_resume_perm_mode_time_travel`（`resume=true` 重放旧全局 `perm_mode` 覆写受限轮次）、`counterexample_nonresume_generator_splice_corruption`（重放期间 `splice` 裁剪致丢帧/重复/`data: undefined`）、`counterexample_drain_zeroes_qb_bypass_2x_cap` & `counterexample_direct_write_oversize_bypass`（背压 2× 超限）、`counterexample_cid_base36_collision_829` & `counterexample_cid_collision_orphans_native_ping`（WebView 第 829 号与 Native 第 1 号 base-36 `cid` 冲突）、`counterexample_native_replay_killed_by_live_max`（>8 MiB 重放被 `LIVE_MAX` 误杀）、`counterexample_ping_lies_attached_after_destroy`、`counterexample_reentrant_subscriber_inverts_seq`、`counterexample_stringify_throw_creates_ring_gap` | 7 条：`fixed_resume_perm_mode_no_time_travel`、`fixed_nonresume_shallow_slice_exact`、`fixedConn_preserves_inv`、`fixed_native_replay_survives_within_replay_max`、`fixed_cid_globally_injective`、`fixed_ping_attached_exact`、`fixed_publish_safe_and_ordered` | [lean4-p0p1-security-bus.test.mjs](../gateway/tests/lean4-p0p1-security-bus.test.mjs) |
| [PathGuard.lean](./PathGuard.lean) | 1,891 | 48 (48+0) | [pathguard.mjs](../gateway/gw/pathguard.mjs) | 8 条反例：`counterexample_1a_holdsPrivate_misses_symlinked_workspace_parent`（软链工作区真实物理父目录逃逸保护）、`counterexample_1b_workspaceIds_fails_on_symlinked_private_root_inside_ws`、`counterexample_2_zoneOf_symlink_in_private_to_workspace`、`counterexample_3_zoneOf_dangling_symlink_to_private`、`counterexample_4_isBrainArtifact_accepts_symlink_hardlink_dir_ghost`、`counterexample_5a_isExportArtifact_enoent_fail_open` & `counterexample_5b_isExportArtifact_submount_split_brain`、`counterexample_6_isProtectedRoot_ignores_raw_private_symlink` | 8 条：`fixed_holdsPrivate_protects_real_ancestors`、`fixed_workspaceIds_revoked_when_private_realpath_inside_ws`、`fixed_zoneOf_private_parent_blocks_symlink_to_ws`、`fixed_zoneOf_dangling_symlink_to_private`、`fixed_isBrainArtifact_soundness`、`fixed_isExportArtifact_soundness`、`fixed_isProtectedRoot_protects_private_and_holding`、`fixed_eliminates_all_counterexamples` | [lean4-p0p1-security-bus.test.mjs](../gateway/tests/lean4-p0p1-security-bus.test.mjs) |
| [QueueReconcile.lean](./QueueReconcile.lean) | 2,202 | 57 (57+0) | [queue.mjs](../gateway/gw/queue.mjs)、[reconcile.mjs](../gateway/gw/reconcile.mjs)、[runs.mjs](../gateway/gw/runs.mjs)、[run.mjs](../gateway/gw/run.mjs) | 11 条反例：`ce1_follow_chain_lane_split_dual_runs_and_hold_bypass`（`follow` 链拆车道致同会话双并发 + `holdLane` 漏拦）、`ce2_tryInject_allows_normal_msg_into_sched_run`（普通消息误注入受限 `sched/unattended` 轮次）、`ce3_reconcile_fixRun_coalesces_stale_scan`（修复后合并到修复前脏扫描）、`ce4_trimRunLog_destroys_init_after_phase`（`phase` 阻断 `keepHead` 致裁掉 `init`）、`ce5_clearInterrupted_rollback_desyncs_runMark`、`ce6a_concurrent_reconcileNow_wipes_global_owned`、`ce6b_reconcile_cache_load_accepts_nonarray_samples`、`ce7a_idem_cross_session_swallows_message` & `ce7b_idem_cap_off_by_one`、`ce8_pump_pre_runs_set_rejection_stalls_lane`、`ce9_runFlag_flips_leak_retry_timers` | 17 条：`fixed1_pump_single_session_mutex`、`fixed1_holdLane_holds_all_same_sid`、`fixed1_noteInit_preserves_follow_chain`、`fixed2_tryInject_never_injects_into_restricted`、`fixed3_post_fix_reconcile_observes_post_repair_disk`、`fixed4_trimRunLog_preserves_all_pinned`、`fixed5_clearInterrupted_no_split_brain`、`fixed6a_local_owned_immune_to_interleaving`、`fixed7a_idem_different_session_conflicts`、`fixed8_pre_runs_set_rejection_schedules_pump`、`fixed9_runFlag_preserves_timer_inv` | [lean4-p0p1-queue-reconcile.test.mjs](../gateway/tests/lean4-p0p1-queue-reconcile.test.mjs)、[lean4-p2-fixes.test.mjs](../gateway/tests/lean4-p2-fixes.test.mjs) |
| [Sched.lean](./Sched.lean) | 2,028 | 36 (36+0) | [sched.mjs](../gateway/gw/sched.mjs)（及 Android 闹钟契约） | 11 条反例：`counterexample_endHook_swallows_due_periodic_run`（上一轮收尾吞掉已到点周期任务）、`counterexample_endHook_kills_future_and_rescheduled_once`（手动跑/改期中的 `once` 被旧收尾永久关停）、`counterexample_tick_allows_concurrent_same_task_double_run`（同任务并发叠跑）、`counterexample_pause_skip_binds_stale_nextAt`、`counterexample_cron_null_on_leap_year_dst_fallback` & `counterexample_cron_null_on_leap_day_feb29` & `counterexample_cron_double_fires_on_dst_fallback`（闰年/2月29日/夏令时回拨缺陷）、`counterexample_pushNext_ignores_persisted_retries`（漏报持久化重试致取消系统闹钟）、`counterexample_restoreRetries_32bit_timeout_overflow`（>24.85 天 32-bit `setTimeout` 溢出）、`counterexample_startup_rollback_pulls_nextAt_backward`（NTP 回拨重排拉回今天重跑）、`counterexample_clean_invalid_dates`（接受 `2026-99-99` / `2099-02-31`） | 9 条：`fixed_endHook_preserves_periodic_nextAt`、`fixed_endHook_preserves_future_once`、`fixed_tick_no_concurrent_same_task`、`fixed_pause_skip_binds_exact_nextAt`、`fixed_cron_strictly_gt_from`、`fixed_cron_resolves_dst_and_leap_day`、`fixed_pushNextAt_covers_tasks_and_retries`、`fixed_retry_never_overflows_setTimeout`、`fixed_startup_never_pulls_before_lastFiredAt` | [lean4-p0p1-sched.test.mjs](../gateway/tests/lean4-p0p1-sched.test.mjs)、[lean4-p2-fixes.test.mjs](../gateway/tests/lean4-p2-fixes.test.mjs) |
| [PageWindowReducer.lean](./PageWindowReducer.lean) | 2,081 | 74 (74+0) | [PageWindowReducer.java](../android/java/ha/chi/mia/ui/model/PageWindowReducer.java)、[BlockReducer.java](../android/java/ha/chi/mia/ui/model/BlockReducer.java)、[ChatState.java](../android/java/ha/chi/mia/ui/model/ChatState.java) | 10 条反例：`counterexample_1a_noncontiguous_append_splices_and_clobbers_cursor` & `counterexample_1b_two_step_silent_gap_erasure`（非连续续页强行拼接并抹除缺口信号）、`counterexample_2_compound_cursor_append_mislabels_slice`（复合游标 `4096:120` 续页错标 `4096:0` 致顶裁丢块）、`counterexample_3_refreshTailPage_gap_leaks_live_and_breaks_conservation`（断层路径泄漏 `live:*` 僵尸块破坏计数守恒）、`counterexample_4a_trimPagesFromTop_overdrops_kept_page` & `counterexample_4b_trimBottom_and_resetLive_drift`、`counterexample_5_refreshTailPage_single_page_cursor_mismatch`、`counterexample_6_cursorsContiguous_false_positives`、`counterexample_7_trimPagesFromTop_zero_slice_fabricates_hasMoreOlder`、`counterexample_8_stale_blocksSeq_and_prepend_dup` | 14 条：`fixed_cursorsContiguous_empty_false`、`fixed_cursorsContiguous_sound`、`fixed_appendNewerPage_noncontiguous_noop`、`trimPagesFromTopFixed_conserves_count`、`fixed_appendNewerPage_preserves_invariants`、`fixed_appendNewerPage_compound_cursor_preserved`、`fixed_refreshTailPage_gap_clean`、`fixed_refreshTailPage_conserves_count_all_paths`、`fixed_refreshTailPage_single_page_head_cursor_sync`、`fixed_trimPagesFromTop_zero_drop_preserves_hasMoreOlder` | [NativeBlockCodecTest.java](../android/tests/ha/chi/mia/NativeBlockCodecTest.java)（含 `PageWindow-CE1..CE3` 回归） |
| [PermModeScopeTracker.lean](./PermModeScopeTracker.lean) | 896 | 20 (20+0) | [PermModeScopeTracker.java](../android/java/ha/chi/mia/ui/model/PermModeScopeTracker.java) | 4 条反例：`counterexample_stale_snapshot_corrupts_pending_sync`（本地切全局期间旧 `StateSnapshot` 提前清除同步压制，导致受限 `sched` 轮次被错显为 `bypassPermissions`）、`counterexample_reselect_confirmed_global_leaves_session_override`（重复选择已确认全局模式被跳过导致残留会话覆写）、`counterexample_empty_local_global_wipes_caches`（空白入参误清空作用域缓存）、`counterexample_hello_full_reset_retains_runIdToSid`（`fullReset` 漏清 `runIdToSid` 致已死 run 复活） | 3 条：`fixed_stale_snapshots_are_noop`、`fixed_recovers_after_k_stale_snapshots`、`fixed_empty_local_global_is_noop` | [P2NativeChatAndDrawerTest.java](../android/tests/ha/chi/mia/P2NativeChatAndDrawerTest.java)（含 `PermMode-CX1..CX4` 全量回归） |
| [SurfacePolicies.lean](./SurfacePolicies.lean) | 2,224 | 66 (54+12) | [SurfaceRoutePolicy.java](../android/java/ha/chi/mia/ui/model/SurfaceRoutePolicy.java)、[SurfaceCachePolicy.java](../android/java/ha/chi/mia/ui/model/SurfaceCachePolicy.java) | 6 条反例（经独立 Java 17 字节码复现，部分作为后续安全纵深加固蓝图）：`counterexample_1_resolveWebAsset_double_slash_bypass`（`//index.html` 绕过单斜杠拒绝表）、`counterexample_2_tab_whatwg_traversal_bypass`（WHATWG URL 忽略 Tab 致 `.\t.` 绕过路径遍历检查）、`counterexample_3_detectFontMime_short_buffer_oob`（短数组 + `len=4` 越界异常）、`counterexample_4_immutable_bare_dir_and_dotfile_inconsistency`、`counterexample_5_parseReadyPingSeq_path_and_dup_hpp`、`counterexample_6_mimeForPath_fragment_spoof_and_stripQuery_null` | 8 条：`fixed_unsafe_blocks_whatwg_tab_nl_and_ctl`、`fixed_api_immune_to_whatwg_tab_bypass`、`fixed_resolveWebAsset_strictly_relative_and_safe`、`fixed_detectFontMime_total_and_agrees`、`fixed_immutable_rejects_bare_dirs_dotfiles_and_tabs`、`fixed_immutable_universally_blocks_dotfiles_and_double_slash`、`fixed_parseReadyPingSeq_sound`、`fixed_mimeForPath_fragment_invariant` | [SurfaceRoutePolicyTest.java](../android/tests/ha/chi/mia/ui/model/SurfaceRoutePolicyTest.java)（正向策略、热待机与握手状态机契约回归） |

---

## Proof Discipline / 形式化证明工程纪律

本套件不是学术玩具，而是面向真实 Android + Node.js 生产代码的工程验证资产，严格遵守以下 5 条铁律：

1. **纯 `Init` 零外部依赖**：全部 8 个文件均不引入 Mathlib 或任何第三方 Lake 依赖，使用 `List Char`、Hinnant 格里高利历双射、参数化 `CryptoOps` 与可验证有限文件系统表 `TableFS` 构建完全在 Lean 4 内核中规约的模型，确保在移动设备 ARM64 容器内也能直接用单二进制 `lean` 完成全量校验。
2. **零 `sorryAx`、零自定义公理**：每个模型末尾都包含完整的 `#print axioms` 审计段（全套共 243 条）；`verify.sh` 明确拦截任何 `sorryAx`，并确保所有定理仅依赖 Lean 4 内核自带标准公理（`propext`、`Classical.choice`、`Quot.sound`）或不依赖任何公理。
3. **先 1-to-1 忠实建模真实代码，再谈修复**：每个模型的 Section 1/2 严格按生产源码行号 1-to-1 建模当前实现（包括 Java `null` vs `""` 的 `Option String` 区分、Node.js 32-bit `TIMEOUT_MAX = 2^31 - 1` 溢出语义、POSIX `lstat`/`stat`/`realpath`/`(st_dev, st_ino)` 绑定挂载与悬空软链），绝不在建模阶段“悄悄修掉原代码里的坑”。
4. **反例必须双证：内核证明 + 实机/运行时复现**：每条反例定理不仅在 Lean 4 内核中给出机器检查的构造性见证，且在对应的真实 Node.js 网关模块或 Java 17 字节码上独立复现，区分 P0/P1 真实可达缺陷与防御纵深缺口（defensive gap）。
5. **修复必须闭环：通用不变量证明 + 自动化回归**：修复版模型证明的不是“某一个反例不成立”，而是对**任意可达状态、任意合法文件系统、任意时间序列**成立的通用安全/活性不变量（如 `fixed_sigOk_unconditional_replay_immunity`、`fixed_eliminates_all_counterexamples`、`fixed_recovers_after_k_stale_snapshots`），并将对应场景固化进 `gateway/tests/lean4-*.test.mjs` 与 `android/tests/`，确保后续迭代永不回退。

---

## Modeling Boundaries / 建模边界与非目标

为了保持透明，以下边界明确标注在各模型头部注释中，不超出证明所覆盖的范围作过度宣称：

- **密码学原语抽象**：[AccessAuth.lean](./AccessAuth.lean) 将 `sha256` / `hmac` 抽象为满足单射/抗碰撞假设的 `CryptoOps` 参数（通用定理对任意满足该假设的实现成立，未在 Lean 内重新形式化 SHA-256 比特级实现）。
- **有界缓存抽象**：[PermModeScopeTracker.lean](./PermModeScopeTracker.lean) 将 128 项 LRU `BoundedScopeMap` 抽象为无界偏函数 `SMap`（LRU 淘汰行为由 Java 单测覆盖）。
- **并发与底层 I/O**：模型覆盖单线程事件循环交错（Node.js 异步 `await` 切点、重入回调、Android 主线程/后台快照交错）与 POSIX 文件系统元语义，不替代 OS 内核、JVM 垃圾回收或磁盘掉电原子性的硬件级验证。
- **未合入加固项透明区分**：针对 [SurfacePolicies.lean](./SurfacePolicies.lean) 暴露的 6 项边缘防御缺口（如双斜杠 `//`、WHATWG Tab 规范化、`detectFontMimeFromHeader` 短数组保护）以及 [AccessAuth.lean](./AccessAuth.lean) / [PathGuard.lean](./PathGuard.lean) 中的部分纵深加固项，修复模型与通用证明已完整就绪，作为后续安全演进的机器校验基线。
