# AutoSwipe 自动刷视频

一款极简的 Android 自动刷短视频工具。基于系统无障碍服务实现全局悬浮球，**无需 Root、无需悬浮窗权限**，开启无障碍服务后即可在任意应用中自动上滑刷视频。

> 下载最新版：[Releases](https://github.com/927133951/AutoSwipe/releases/latest) —— 直接安装 `AutoSwipe.apk`

## 功能特性

- **全局悬浮球**：TYPE_ACCESSIBILITY_OVERLAY 实现，任何应用界面都能显示和使用
- **一键启停**：单击悬浮球开始/停止自动上滑
- **深度拟人化**：S 形曲线滑动轨迹、手势时长 ±30% 抖动、停留时间正态分布、约 5% 概率回看上一个视频
- **智能识别**：自动识别广告/直播/推广内容快划跳过；关键词命中多停留（自定义）
- **弹窗自动关闭**：自动点掉「签到」「青少年模式」「不再提醒」等提示弹窗
- **定时挂机**：设定时段自动启停（支持跨天）、单次/每日运行时长上限
- **设置面板**：长按悬浮球打开，停留秒数区间、手势时长、滑动起止高度、随机偏移均可调
- **息屏自动停止**：检测到息屏立即停止，不会在黑屏时空刷
- **自动检测更新**：启动时通过 GitHub Releases 检查新版本，发现更新弹窗提示下载（API 限流时自动降级为页面重定向检测）
- **悬浮球位置记忆**：拖动后自动保存位置
- **极小体积**：APK 约 33KB，纯系统 API，零第三方依赖

## 使用方法

1. 安装 APK，打开应用
2. 点「① 开启无障碍服务」，在列表中找到「自动刷视频」并开启
3. 回到桌面（点「② 回到桌面…」或手动），打开任意想刷的短视频应用
4. **单击悬浮球** → 开始自动刷视频；再点一次停止
5. **长按悬浮球** → 打开设置面板；**按住拖动** → 移动悬浮球

### 默认参数

| 参数 | 默认值 |
|---|---|
| 每个视频停留 | 6 ~ 12 秒（正态分布） |
| 上滑手势时长 | 350 ms ±30% |
| 滑动起点高度 | 屏幕的 75% |
| 滑动终点高度 | 屏幕的 22% |
| 随机横向偏移 | 开启（中线 ±60px） |
| 回看概率 | 约 5% |
| 广告快划停留 | 1.5 ~ 3 秒 |

## 项目结构

```
├── AndroidManifest.xml            # 清单（版本号、权限、服务声明）
├── src/com/autoswipe/
│   ├── MainActivity.java          # 主界面 + 版本更新检测
│   └── AutoSwipeService.java      # 核心无障碍服务（悬浮球/滑动/设置面板）
├── res/
│   ├── values/strings.xml         # 应用名与无障碍服务描述
│   ├── xml/accessibility_service_config.xml
│   └── mipmap-xxxhdpi/ic_launcher.png
├── build_apk.ps1                  # 一键构建（自动下载 SDK）
├── publish_release.ps1            # 一键发布 GitHub Release
└── out/AutoSwipe.apk              # 构建产物（不入库）
```

## 构建

无需安装 Android Studio，脚本自动下载构建工具（首次约 250MB）：

```powershell
# 仅构建
powershell -ExecutionPolicy Bypass -File build_apk.ps1

# 构建并安装到 MuMu 模拟器
powershell -ExecutionPolicy Bypass -File build_apk.ps1 -Install

# 构建 + 安装 + 启动
powershell -ExecutionPolicy Bypass -File build_apk.ps1 -Install -Launch
```

技术栈：aapt2 + javac + d8 + apksigner（build-tools 34 / platform 34 / JDK 21），目标 minSdk 24 / targetSdk 34。

## 发布新版本

1. 修改 `AndroidManifest.xml` 中的 `versionCode` / `versionName`
2. 运行发布脚本（自动构建、打 tag、创建 Release 并上传 APK）：

```powershell
powershell -ExecutionPolicy Bypass -File publish_release.ps1 -Version 1.2.0 -Notes "更新内容…"
```

## 版本更新机制

- 应用启动及手动点「检查更新」时，请求 GitHub Releases API
- 最新版本号大于本地版本时弹窗提示，可跳转下载
- GitHub API 匿名限流（60 次/小时/IP）时，自动降级为解析 `releases/latest` 页面重定向获取版本号
- 检测失败静默跳过，不影响正常使用

## 常见问题

### 无法开启无障碍，提示「系统已拒绝应用获取敏感权限，以保护您的隐私及设备安全」

这是系统对**非应用商店安装的应用**的敏感权限管控（纯净模式 / 应用管控中心 / 应用行为记录），不是应用故障。解决方法（App 内也内置了该指南：主界面蓝色文字「无法开启无障碍…点此查看解决方法」）：

| 品牌 | 操作 |
|---|---|
| 华为 / 鸿蒙 | 关闭「纯净模式」（设置 → 安全 → 更多安全设置）；或右下角下滑打开「应用管控中心」→ 找到本应用 → 解除管控；弹窗选「仍要开启」 |
| 小米 / 红米 | 应用管理 → 自动刷视频 → 权限管理 → 允许无障碍；安装时选「继续安装」 |
| OPPO / 一加 / realme | 权限管理中允许相关权限；弹窗选「仍要开启」 |
| vivo / iQOO | i管家 → 权限管理 → 信任本应用；设置 → 快捷与辅助 → 无障碍 → 已下载的应用 |
| 三星 | 设置 → 辅助功能 → 已安装的服务 |

通用兜底：从官方 [Release](https://github.com/927133951/AutoSwipe/releases/latest) 重新下载安装、系统设置中手动开启、重启手机。

## 风险提示

自动滑动工具可能违反部分平台的用户协议，存在限流/封号风险。请自行评估并合理使用：建议停留时间不少于 3 秒，避免长时间无人值守挂机。

## 许可

仅供个人学习交流使用（MIT）。
