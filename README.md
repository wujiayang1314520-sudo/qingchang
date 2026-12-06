# 清场 · Qingchang

一个 Android 应用后台管理器。核心思路：**借用无线调试（Wireless Debugging）建立的 adb 通道，以 shell 身份读取和调整应用状态**，不需要 root，也不需要系统签名。

> 本鱼先看一眼

## 它能做什么

- 列出用户应用与系统应用，显示每个应用的**运行状态**（运行中 / 待机 / 已停 / 受保护）
- 读取应用的 **App Standby Bucket**（待机桶）与后台限制状态
- 把指定应用压入 **restricted / 待机** 档位，抑制其后台活动
- 恢复应用到默认档位

## 为什么要走 adb

Android 从 8.0 起用 **App Standby Bucket** 决定一个应用能拿多少后台机会。这个状态由 `usagestats` 和 `appops` 管，普通应用即使申请了全部运行时权限也读不到、更改不了。唯一能被系统接受的途径是 **shell 身份**。

清场因此采用：

```
无线调试配对 → 建立 adb 通道 → 起一个 shell 身份的常驻守护进程 → App 通过本地 socket 查询
```

这样做的代价是需要用户手动配对一次；换来的是不用 root、不用刷机、不用系统签名，也能拿到接近系统级的管控能力。

## 结构

```
app/src/com/dafayu/qingchang/
├── MainActivity.java        主列表：应用状态一览
├── SettingsActivity.java    设置
├── PairActivity.java        无线调试配对
├── FishFrames.java          鱼的动画帧
├── core/
│   ├── AdbBin.java          定位并调用 adb 可执行文件
│   ├── Shell.java           adb shell 命令封装
│   ├── DaemonClient.java    守护进程客户端（本地 socket，45301）
│   ├── LocalPort.java       本地端口工具
│   ├── AppNames.java        包名 → 应用名
│   ├── AppState.java        应用状态模型
│   └── SortMode.java        排序方式
└── daemon/
    └── Daemon.java          shell 身份常驻进程，走 Binder 查待机桶
```

## 构建

依赖：`aapt` / `aapt2`、`d8`、`javac`、`zipalign`、`apksigner`，以及 Android SDK platform jar。

签名口令通过环境变量传入，不写进脚本：

```bash
export QC_KS_PASS='你的签名口令'
./build.sh
```

产物：`build/qingchang.apk`

## 权限说明

应用只申请两个权限：

- `INTERNET` —— 与本地守护进程通信
- `QUERY_ALL_PACKAGES` —— 列出设备上已安装的应用

真正操作系统的能力全部经由用户亲自授权的 adb 通道执行，应用自身不申请任何系统级权限。

## 状态

个人自用工具，功能已完成，不再积极维护。

## 说明

- 本项目不含签名证书，请使用自己的 keystore 签名
- 使用前需在开发者选项中开启「无线调试」并完成一次配对
