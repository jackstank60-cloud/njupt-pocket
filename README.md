# 南邮 Pocket（NjuptPocket）

纯本地、零第三方 SDK 的南京邮电大学校园随身助手 Android 应用（`com.njupt.pocket`），涵盖课表、空教室查询、校园卡余额读取、宿舍电费记录、考试倒计时与常用校园服务入口。

## 下载最新安装包

前往 **[Releases 页面](https://github.com/jackstank60-cloud/njupt-pocket/releases/latest)** 下载 `NjuptPocket-v2.4.1-debug.apk`（附 `SHA256SUMS.txt` 校验文件）。

## v2.4.1 修复内容（门户与教务无法打开）

- **修复默认门户错误指向不存在域名**：原 `ehall.njupt.edu.cn` 在公网 DNS 中无记录（`ERR_NAME_NOT_RESOLVED`），现统一改为南邮官方智慧校园门户 **`https://i.njupt.edu.cn/`**（校内外 5G / 校园网均可用，校外自动经官方 WebVPN 跳转统一身份认证登录）。
- **修复正方教务 `jwxt` 协议错误**：`jwxt.njupt.edu.cn` 仅开放 HTTP 80 端口，已从 `https://jwxt.njupt.edu.cn/` 修正为 **`http://jwxt.njupt.edu.cn/`**。
- **修复新教务 `jwglxt` 校外访问与协议问题**：`http://jwglxt.njupt.edu.cn/` 为纯校园网内网地址；现所有默认入口先走 `i.njupt.edu.cn` 门户，并在 `PortalWebViewActivity` 增加旧地址自动纠偏与 **非校园网点击内网域名时自动回退至门户 `i.njupt`** 的容错机制。
- **放宽 `network_security_config.xml` 明文限制**：`<base-config cleartextTrafficPermitted="true" />`，避免教务系统跳转到校内 IP HTTP 地址时被 Android 拦截；同时增强 `onCreateWindow` 对 WebVPN 多窗口 Cookie/DOM Storage 的兼容性。

## v2.4.0 主要改动

- **全新四页签清爽卡片式排版**：
  - 浅冰蓝渐变画布（支持深色模式自动适配）、纯白大圆角卡片、内联线性 SVG 图标与淡冰蓝圆方底块。
  - 底部悬浮毛玻璃 4 页签胶囊导航栏：**今日 / 课表 / 工具 / 我的**。
- **今日页**：
  - 动态问候语、校区切换胶囊与提醒铃铛。
  - 深海星空身份与系统状态主卡（`统一认证` / `教务` / `校园卡` 三状态快捷入口）。
  - 双页横向滑动 4 宫格快捷栏、今日课程卡片（含 `找自习室` 与实时上下课状态）、近期倒计时条形卡及 **校园概览** 三列指标。
- **课表页**：
  - 顶栏 `第 X 周 ⌄` 下拉快选/校准，以及导入课表、手动加课、课表设置三个圆形按钮。
  - 月日区间与 **`网格 | 今日 | 列表`** 三段式分段控制器。
  - 大圆角纯白课表容器 + 柔和马卡龙无边框课程色块，保留三页并排左右滑动切周。
- **工具页**：
  - 按 **学业 / 校园卡与支付 / 宿舍与校园生活 / 交通与数据** 分组排布南邮专属功能矩阵，倒计时图标右上角显示未过期项数角标。
- **我的页**：
  - 通栏主题头图（内置 4 套预设，支持本地相册压缩自定义头像与头图）、跨界白边圆形头像、个性签名与学籍信息卡片、学期进度条内卡及 **校园服务** 双列入口。
- **二级子页面与学期校准**：
  - 将宿舍电费与校园卡、空教室查询、考试与倒计时、学期与作息设置、校园指南收敛为带返回栏的二级子页，并响应系统返回手势。
  - 新增「当前是第几周」一键反推开学第一周周一日期。
- **原生 Android 层增强（`PortalWebViewActivity` / `NjuptBridge`）**：
  - 新增 `openPortal(url, mode)` 桥接，支持 `MODE_BROWSE`（门户/成绩/图书馆清爽浏览）与 `MODE_TIMETABLE`（登录新教务一键抓取个人课表）。
  - 状态栏与导航栏背景同步为浅冰蓝 `#EAF1FA`（深色 `#0B1120`），关闭启动调试自检 Toast。

## 架构与隐私说明

- 前端为单文件零依赖 HTML（`app/src/main/assets/index.html`），完整保留原有本地核心模块：`config` / `decode` / `weeks` / `parse` / `rooms` / `status` / `ics` / `store`。
- **不接入任何第三方统计、广告或外部 CDN 资源**，所有课表、电表读数、倒计时与个人资料仅存储在设备本地 `localStorage`（兼容旧版 `njupt-tt` 数据键）。
- 网络权限仅用于用户在内置 `PortalWebViewActivity` 内自行登录并访问南邮智慧校园门户、教务系统与图书馆。

## 安装与升级提示

- 若手机上已安装同签名版本的南邮 Pocket Debug APK，可直接覆盖安装并保留本地数据。
- 若安装时提示签名冲突，请先在旧版导出 JSON 备份后再卸载安装新版并恢复备份。
- 在 App 内读取校园卡余额或抓取空教室/课表时，请按提示完成统一身份认证登录后点击底部对应抓取按钮。
