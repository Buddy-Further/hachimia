# ui/model 接手须知

## 1. 职责
- 纯 JVM 不可变数据模型（record）与纯 Java MiniJson 解码器（单文件 ≤ 300 行）。

## 2. 禁碰项
- 禁止依赖任何 android.*、androidx.*、org.json.* 及其他 ui/* 包。

## 3. 新增积木注册入口
- 新增块/状态 record 并同步在网关黄金快照与 NativeBlockCodecTest 登记。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
