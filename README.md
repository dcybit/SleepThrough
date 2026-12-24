# 睡觉通（SleepThrough）

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

基于 Kotlin + Jetpack Compose 开发的 Android 学习通课程/群聊自动签到应用，采用深色 Material 3 界面设计，支持多账号免登录切换、每周自动签到计划、独立签退策略与百度地图选点。

## 核心特点

- **多账号隔离与免登录切换**：支持保存多个账号，在顶部栏一键切换；账号与 Cookie 按账号隔离并仅保存在本机（DataStore 持久化）。
- **多种签到与签退类型**：支持普通签到、位置签到、拍照签到（含拍照+位置）、二维码签到（离线 ZXing 图片识别）、手势签到、签到码签到，以及普通/位置/拍照签退与下课签退。
- **每周计划与细粒度配置**：按周一至周日编排自动签到时间段；每个时间段既可复用全局默认配置，也可独立覆盖课程/群聊的地点、照片、范围与轮询策略。
- **独立计时 + 随机延迟轮询**：课程签到、群聊签到与签退策略各自独立计时，支持 30 秒 ~ 15 分钟刷新间隔，每次刷新额外附加 1~15 秒随机延迟；前台服务保活运行。
- **本地记录与隐私优先**：使用 Room 本地数据库留存最近 200 条签到记录；敏感凭据/Cookie 经 Android Keystore（AES-256-GCM）加密后写入 DataStore；百度地图 AK 由用户在软件内自填，同样经 Keystore 加密后仅保存于本机。

## 界面预览

> 以下示例图已移除状态栏，所有账号、群聊、课程、地点与图库图片均为脱敏示例数据。

### 1. 核心界面

深色极简底部四栏布局，支持左上角快速切换已保存账号；课程与群聊分开管理，签到记录与每周自动计划一目了然。

<table>
  <tr>
    <td align="center" valign="top">
      <img src="docs/screenshots/01-course-tab.jpg" width="180" alt="课程签到主界面" /><br />
      <sub><b>课程签到</b><br />汇总进行中课程签到，手动刷新获取</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/02-group-tab.jpg" width="180" alt="群聊签到主界面" /><br />
      <sub><b>群聊签到</b><br />群列表排序隐藏、批量管理与手动填写</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/03-records-tab.jpg" width="180" alt="签到记录" /><br />
      <sub><b>签到记录</b><br />本地留存签到记录，结果状态清晰可查</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/04-auto-schedule.jpg" width="180" alt="自动签到每周计划" /><br />
      <sub><b>自动签到</b><br />每周计划总览、配置导入导出与运行开关</sub>
    </td>
  </tr>
</table>

### 2. 编辑时间段 · 基础与课程签到

每个时间段可独立设置或复用默认配置，支持滚轮选择起止时间、自定义课程刷新间隔、签到处理方式、位置坐标与拍照照片。

<table>
  <tr>
    <td align="center" valign="top">
      <img src="docs/screenshots/06-slot-basic.jpg" width="180" alt="时间段基础设置" /><br />
      <sub><b>基础设置</b><br />滚轮选择起止时间，独立控制本段开关</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/07-course-settings.jpg" width="180" alt="课程签到运行设置" /><br />
      <sub><b>课程运行设置</b><br />独立刷新间隔与普通/位置/拍照处理方式</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/12-course-location.jpg" width="180" alt="课程位置签到地点" /><br />
      <sub><b>课程位置地点</b><br />地图选点、已保存地点与 BD-09 输入</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/08-course-photo.jpg" width="180" alt="拍照签到照片" /><br />
      <sub><b>拍照签到照片</b><br />从本地图库选图或填写 objectId</sub>
    </td>
  </tr>
</table>

### 3. 签退策略与群聊独立配置

签退策略与群聊签到均独立计时（附带 1~15 秒随机延迟），支持按时间段筛选目标群聊并单独配置群位置签到地点。

<table>
  <tr>
    <td align="center" valign="top">
      <img src="docs/screenshots/09-signout-strategy.jpg" width="180" alt="签退策略与轮询" /><br />
      <sub><b>签退策略</b><br />独立签退轮询间隔与可选补充签退时段</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/10-group-settings.jpg" width="180" alt="群聊签到运行设置" /><br />
      <sub><b>群聊运行设置</b><br />独立刷新间隔与群签处理方式开关</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/11-group-location.jpg" width="180" alt="群位置签到地点" /><br />
      <sub><b>目标群聊与位置</b><br />筛选目标群聊，配置群独立 BD-09 地点</sub>
    </td>
  </tr>
</table>

### 4. 设置与本地图库

设置页集中管理本地图库、百度地图 AK、帮助与检查更新；本地图库支持图集拖拽排序、按图集筛选与云盘预上传复用 `objectId`。

<table>
  <tr>
    <td align="center" valign="top">
      <img src="docs/screenshots/05-settings.jpg" width="180" alt="应用设置" /><br />
      <sub><b>应用设置</b><br />图库入口、AK 配置状态、帮助与检查更新</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/13-local-gallery-albums.jpg" width="180" alt="本地图库图集" /><br />
      <sub><b>本地图库 · 图集</b><br />图集拖拽排序与云盘预上传就绪概览</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/14-local-gallery-photos.jpg" width="180" alt="本地图库图片" /><br />
      <sub><b>本地图库 · 图片</b><br />按图集筛选、批量管理与已上传标记</sub>
    </td>
  </tr>
</table>

## 百度地图 AK 配置说明

本应用**不内置**任何百度地图 AK：

- 用户仅需自行在百度地图开放平台中认证个人开发者；
- 在百度地图开放平台创建 `Android SDK` 应用（包名 `com.cx.sign` 与签名 SHA1 可在软件引导页一键复制）；
- 仅需勾选**地图 SDK**、**地点检索**与**逆地理编码**三项必需服务，无需勾选定位、导航、路线规划等服务以减少配额消耗；
- 获取到AK后复制粘贴到本应用后即可正常启用百度地图坐标拾取功能；
- AK 使用 Android Keystore 中的 AES-256-GCM 密钥加密后仅保存在本机应用私有存储中，不会随包分发或上传服务器；
- 卸载重装或更换签名后若无法解密，应用会视为未配置并提示重新填写。

## 下载安装

前往本仓库的 [Releases](https://github.com/dcybit/SleepThrough/releases) 页面下载最新版本的 APK 安装使用。仓库保留历史版本（如 `v1.3`），方便按需选择。

- **当前版本**：`v1.4`（`versionCode = 10`）
- **历史版本**：`v1.3`（仍在 Releases 中保留）
- **最低系统**：Android 8.0（API 26）
- **支持架构**：`arm64-v8a`

## v1.4 更新内容

- **本地图库与云盘预上传**：新增本地图库管理与相册分类，导入图片自动压缩至 50KB 以内，支持预上传至云盘并复用 `objectId`，减少重复上传。
- **自动化配置导入 / 导出**：支持将每周自动签到计划、已保存地点与关联照片打包为单个 JSON 文件分享与导入；导出过程自动剥离百度 AK、手机号、密码、Cookie、人脸 `objectId` 等隐私信息，并做二次校验。
- **扫码与手势交互升级**：新增相机实时扫描二维码页面（离线 ZXing 识别）与手势签到可视化绘制面板。
- **设置页与帮助页**：新增设置页，集中管理本地图库、百度地图 AK 与「检查更新」（对接 GitHub Releases）；新增帮助页，提供经纬度与群聊 `activeId` 获取指引。
- **群聊列表个性化**：支持按账号自定义群聊排序与隐藏。
- **防风控与稳定性增强**：升级为 `RequestPacer 2.0`（对数正态拟人节流 + 偶发长间隔 + 阅读停顿 + 签到应急通道），新增进程级请求合并缓存（`SharedRequestCache`）、手动刷新防连点保护、位置签到微扰动（≤10 米）与风控事件记录面板；自动化后台执行逻辑重构为模块化 `AutoSignWorker`。
- **隐私与安全加固**：新增 `SecretVault` 使用 Android Keystore（AES-256-GCM）加密持久化本地敏感数据，Release 构建剥离日志输出，避免敏感参数残留。

## 使用说明

- **本项目群聊以及课程拉取页采用 *手动刷新* ，建议在 *课程/群聊签到* 发布后再点击 *刷新按钮* ，同时短时间内尽量避免多次点击 *刷新按钮* ，以此避免触发平台风控**
- **本项目提供细致化自定义自动签到，可以通过用户的合理配置实现以极低轮询次数实现自动化签到，防止轮询次数过多触发风控**
- **本项目自动化设置中可以间接实现用户自定义控制轮询次数，建议轮询次数不宜过大，尽量保持每小时轮询次数在个位数内，否则易触发平台风控导致账号签到被限制24h**
- **目前自动化签到仅支持 *普通/拍照/位置签到* ，群聊/课程中 *二维码/手势/签到码签到* 只能手动输入签到，暂不支持自动签到**
- **百度地图AK不强制配置，未配置AK仅影响应用内百度地图坐标拾取的功能，用户仍然可以自行从其他途径获取位置信息，并手动输入经纬度以及地点全称完成地点配置**

## 多账号防风控策略

针对「单设备多账号」场景，应用从设备指纹、请求节奏与风控信号三个层面做了隔离，平台侧每个账号都表现为独立设备上的独立用户：

- **账号级设备指纹隔离**：以仅存本机的随机派生密钥对手机号做 HMAC-SHA256，为每个账号派生稳定且互不相同的 `deviceId` / `OAID` / `deviceCode`；App UA 后缀、位置鉴权 `cdid` / `device_id`、签到表单 `deviceCode` 全链路取自同一份账号档案、前后自洽。同一账号重启 / 重新登录不变，不同账号互不关联，同时避免「同一设备已签到」造成的多账号重复签到拦截。
- **全链路请求节流（RequestPacer 2.0）**：前台页面与多个自动签到 Worker 的所有学习通请求共用一条跨账号单通道节流——同账号采用对数正态短间隔（300~1200ms，中位数约 620ms），偶发长间隔（2~4s）与阅读停顿（2~6s），切换账号留出 1.4~3.2s 空档；发现进行中签到后自动切换应急通道（120~350ms）确保及时提交，同时结合进程级请求合并缓存与手动刷新防连点避免重复请求。
- **位置坐标微扰动**：位置签到提交前仅在小数点后第 5、6 位施加随机微偏移（球面距离 ≤10 米），原保存坐标与地点全名保持不变。
- **多账号轮次串行 + 错峰启动**：自动签到同一时刻只允许一个账号执行一轮刷新（课程 / 群聊 / 签退），换号留出 1.6~3.8s 空档，每轮开始前随机延迟；多个 Worker 错峰 5~30 秒启动，避免时间段开始时同步并发。
- **本机风控联动保护与事件记录**：统一识别平台风控信号（账号被限制访问 / 签到环境异常），触发后本机全部账号联动暂停（环境异常 20~35 分钟；限制访问 90~105 分钟，反复触发按 2 倍递增、最长 6 小时），暂停状态与近期风控事件落盘保存、重启后仍生效，避免设备已被标记时其他账号继续请求导致风控扩散。

> 愿世间再无早八，愿大家安睡整晚

## 技术栈与构建

- Kotlin `2.0.20` + Jetpack Compose（BOM `2024.09.03`）+ Material 3
- AGP `8.7.3` / Gradle `8.9+` / JDK `17`~`21`
- `compileSdk = 36` / `targetSdk = 36` / `minSdk = 26`
- OkHttp `4.12.0`、Jsoup `1.17.2`、kotlinx-serialization-json `1.7.3`
- Room `2.6.1`（KSP）、DataStore Preferences `1.1.1`、Kotlin Coroutines `1.8.1`
- ZXing Core `3.5.3`（本地 jar，`app/libs/zxing-core-3.5.3.jar`）
- Baidu Map Android SDK `7.6.4.1`（Map / Search / Util）

> 说明：当前源码目录仅包含 `gradle/wrapper/gradle-wrapper.properties`（未包含 `gradlew` 脚本），可使用 Android Studio 打开工程或使用本机 Gradle 8.9+ 与 JDK 17~21 构建（v1.4 使用 Gradle 8.14.7 构建）。

## 权限说明

- `INTERNET` / `ACCESS_NETWORK_STATE`：网络请求与状态检测
- `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`：位置签到选点与定位
- `CAMERA`：二维码签到实时扫码（可选，仅在使用扫码功能时申请）
- `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` / `POST_NOTIFICATIONS` / `WAKE_LOCK` / `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` / `DISABLE_KEYGUARD`：自动签到前台服务、通知与保活

## 开源协议

本项目源代码基于 [GNU General Public License v3.0（GPL-3.0）](LICENSE) 开源。你可以在遵守该协议的前提下自由使用、修改和分发；衍生作品同样须以 GPL-3.0 开源。

第三方依赖库（如 AndroidX / Jetpack Compose、OkHttp、Jsoup、ZXing、Baidu Map Android SDK 等）遵循其各自的开源或服务协议。

## 免责声明

本项目仅供学习与技术交流使用，请遵守所在学校与相关平台的使用规范，由此产生的任何后果由使用者自行承担。
