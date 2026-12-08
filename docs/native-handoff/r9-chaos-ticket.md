### 🚨 hachimia 地狱压测故障诊断工单
- **压测档位 & 随机种子**：全开炼狱模式 (14 关) | Seed: `4575192`
- **构建类型与设备环境**：Release/Profileable | Android 17 (SDK 37) | 刷新率 120Hz | 峰值电池温度 29.9°C
- **红/黄灯越界指标汇总**：
  1. 🔴 `cold_scroll_dense` (高密度长对话 144Hz 连续滚动)：劣化掉帧占比 18.6% > 10% [p95=16.56ms max=23.71ms anim=5.70 meas=11.68 draw=8.09 issue=3.40 gpu=7.07 views=63->95]
  2. 🔴 `tool_group_expand_50` (虚拟化展开 50 步工具组 + 滚动)：P95 帧耗时 21.67ms 突破红线（标准 <8.33ms） [p95=21.67ms max=29.38ms anim=18.33 meas=2.18 draw=7.90 issue=3.17 gpu=4.88 views=95->112]
  3. 🔴 `tool_group_expand_50` (虚拟化展开 50 步工具组 + 滚动)：劣化掉帧占比 26.3% > 10% [p95=21.67ms max=29.38ms anim=18.33 meas=2.18 draw=7.90 issue=3.17 gpu=4.88 views=95->112]
  4. 🔴 `tool_group_collapse` (折叠 200 步工具组验证 View 回收)：P95 帧耗时 24.64ms 突破红线（标准 <8.33ms） [p95=24.64ms max=24.64ms anim=6.57 meas=1.11 draw=11.65 issue=3.72 gpu=3.43 views=192->95]
  5. 🔴 `l1_stream_chaos` (L1 极速混合流 + Fling ±25000 + Abort 竞态)：劣化掉帧占比 12.9% > 10% [p95=14.67ms max=21.67ms anim=5.21 meas=1.81 draw=9.23 issue=5.03 gpu=6.79 views=95->27]
  6. 🔴 `l3_huge_diff_switch` (L3-P2 1.2万行 Diff + 60次秒切 + GC 泄漏检)：P95 帧耗时 83.57ms 突破红线（标准 <8.33ms） [p95=83.57ms max=94.44ms anim=38.58 meas=1.19 draw=49.74 issue=7.30 gpu=3.75 views=24->63]
  7. 🔴 `l3_huge_diff_switch` (L3-P2 1.2万行 Diff + 60次秒切 + GC 泄漏检)：劣化掉帧占比 79.4% > 10% [p95=83.57ms max=94.44ms anim=38.58 meas=1.19 draw=49.74 issue=7.30 gpu=3.75 views=24->63]
  8. 🔴 `l4_layout_theme_shred` (L4 布局粉碎 + 5皮肤明暗连翻 + 40次重连幂等)：P95 帧耗时 38.90ms 突破红线（标准 <8.33ms） [p95=38.90ms max=42.26ms anim=14.18 meas=11.69 draw=9.55 issue=20.03 gpu=4.49 views=82->63]
  9. 🔴 `l4_layout_theme_shred` (L4 布局粉碎 + 5皮肤明暗连翻 + 40次重连幂等)：劣化掉帧占比 100.0% > 10% [p95=38.90ms max=42.26ms anim=14.18 meas=11.69 draw=9.55 issue=20.03 gpu=4.49 views=82->63]
  10. 🔴 `l7_byte_split_poison` (L7 劈裂字节 + 30万字单行 + Zalgo/RTL/NUL 毒丸)：P95 帧耗时 26.61ms 突破红线（标准 <8.33ms） [p95=26.61ms max=26.61ms anim=16.17 meas=1.90 draw=2.29 issue=5.52 gpu=4.02 views=63->30]
  11. 🔴 `idle_zero_redraw` (纯静置 1.5s 零空转重绘审计)：静置窗口仍发生 29 帧空转重绘（标准 0 帧） [p95=8.27ms max=9.60ms anim=0.01 meas=0.10 draw=0.38 issue=3.54 gpu=4.96 views=63->63]
  12. 🟡 `tool_group_expand_200` (极限虚拟化展开 200 步工具组 + 狂滑)：P95 帧耗时 9.74ms 需削峰（绿灯 <8.33ms）
  13. 🟡 `tool_group_expand_200` (极限虚拟化展开 200 步工具组 + 狂滑)：劣化掉帧占比 8.1%（4.5%~10%）
- **主线程高频卡顿火焰采样 Top 3（最慢关卡 `l3_huge_diff_switch`）**：
  1. `14.4% -> MeasuredText$Builder.nBuildMeasuredText <- ha.chi.mia.ui.widgets.ParagraphTextView.onDraw(ParagraphTextView.java:354) (18)`
  2. `8.8% -> Paint.nGetFontMetricsInt <- ha.chi.mia.ui.widgets.ParagraphTextView.onDraw(ParagraphTextView.java:354) (11)`
  3. `7.2% -> MeasuredText$Builder.nAddStyleRun <- ha.chi.mia.ui.widgets.ParagraphTextView.onDraw(ParagraphTextView.java:354) (9)`
- **内存快照对比**：
  - App PSS：`422.2 MB (基线)` -> `555.6 MB (峰值)` -> `516.6 MB (GC 后，净变 +94.4 MB 🔴)`
- **黑匣子最后 5 条异常 / 毒丸现场记录**：
  - L7 inject: 400-nest + 50-Zalgo + 300k-single-line
  - idle diag: fm=29 vtoDraws=29 inv=[TrackScrollView,TrackScrollView,TrackScrollView,TrackScrollView,TrackScrollView,TrackScrollView,TrackScrollView,TrackScrollView,TrackScrollView,TrackScrollView]

---
**给 Agent 的修复约束指令**：
请仅针对上方排名第 1 的红灯瓶颈给出**最小侵入式修复方案**（严禁顺手重构无关业务逻辑）。修改完成后，请指导我使用相同 Seed `4575192` 重跑本关卡做前后数字对比；若指标未显著下降则立即回滚本轮改动。
