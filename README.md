# PANDAMP

PANDAMP 是一个面向车机横屏场景的 Android 音乐播放器实现，包名为 `com.pandamp.music`。

当前版本：**v1.9.146**（`versionCode=179`）。

## 主要功能

- 沉浸式播放页：黑胶封面、唱臂与轴孔脉冲、派生色模糊背景。
- 逐行歌词：LRC 外部/内嵌读取、UTF-8/GBK 解码、卡拉OK逐字高亮。
- 无歌词区：显示本地日期时间，左缘与标题栏对齐，整分自动刷新。
- 媒体库：目录授权扫描、去重、分组、搜索、流缓存、长按删除、喜欢/不喜欢跳转。
- 播放列表抽屉、菜单、媒体按键、循环模式、后台扫描与缓存恢复。
- 音频可视化数据源：优先 Visualizer 真实 FFT，权限受限时静默降级。

## 目录结构

```text
AndroidManifest.xml   应用清单与版本
build.sh              本地构建脚本
src/com/pandamp/music Java 源码
res/                  图标与布局资源
UI_AUDIT_CHECKLIST.md 界面审计检查表
AUDIT_RESULT_20261213.md 审计结果记录
```

## 构建

`build.sh` 使用本机 Android SDK Build Tools 与内置 JRE，编译资源、Java 源码、生成 DEX、打包并对齐签名。

```bash
bash build.sh
```

输出：`pandamp.apk`

脚本内的 SDK / JRE 路径为本地环境，换机使用时按需修改。若缺少 `debug.jks`，构建脚本会自动生成。

## 验证

- 构建后可用 `aapt dump badging pandamp.apk` 核对版本。
- MuMu 模拟器完成冒烟：有歌词显示、无歌词时钟、整分刷新、切歌、菜单/返回。
- 车机实测由使用者自行安装验证。

## 版本记录

- v1.9.146：无歌词区改为日期时钟；清理 EQ/信息卡/波形等悬空死代码。
- v1.9.145：无歌词区纯留白。
- v1.9.143/144：无歌词区曲目信息卡。
- v1.9.142：无歌词区极简波形线。
- v1.9.138：媒体库长按跳转、删除、流派缓存与 tab 图标缓存。
- v1.9.137：EQ 背景只作对比参考、accent 主导配色。
