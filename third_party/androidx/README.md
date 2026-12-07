# AndroidX 纯 Java 最小闭包（RecyclerView 1.2.1）

来源：Google Maven (`https://dl.google.com/dl/android/maven2/`) 原样下载并校验 SHA-256（见 `MANIFEST.json`），零 `kotlin-stdlib` 运行时依赖。

包含构件：
- `androidx.recyclerview:recyclerview:1.2.1`（AAR：`classes.jar` + `res/`）
- `androidx.core:core:1.8.0`（AAR：`classes.jar` + `res/`）
- `androidx.customview:customview:1.1.0`（AAR：`classes.jar`）
- `androidx.collection:collection:1.2.0`（JAR）
- `androidx.annotation:annotation:1.3.0`（JAR）
- `androidx.annotation:annotation-experimental:1.1.0`（AAR：`classes.jar` + `res/`）
- `androidx.lifecycle:lifecycle-runtime:2.3.1`（AAR：`classes.jar` + `res/`）
- `androidx.lifecycle:lifecycle-common:2.3.1`（JAR）
- `androidx.versionedparcelable:versionedparcelable:1.1.1`（AAR：`classes.jar`）
- `androidx.arch.core:core-common:2.1.0`（JAR，`lifecycle-runtime` 传递依赖）
- `androidx.arch.core:core-runtime:2.1.0`（AAR，`lifecycle-runtime` 传递依赖）

- 许可：Apache License 2.0（见 `LICENSE`）
- 上游项目：https://developer.android.com/jetpack/androidx
