# 睡觉通（SleepThrough）

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

基于 Kotlin + Jetpack Compose 开发的 Android 学习通课程/群聊自动签到应用，采用深色 Material 3 界面设计，支持签到位置与图片自选提交、多账号免登录切换、每周自动签到设置。

## 核心特点

- **多种签到与签退类型**：支持普通签到、位置签到（自选位置）、拍照签到（自选照片）、二维码签到（需提供二维码）、手势签到（需提供手势）、签到码签到（需提供签到码），以及各类型签退。
- **每周计划与细粒度配置**：按周一至周日详细化编排自动签到时间段（实现安全可控的自动化，让你在睡眠中即可完成签到）。
- **多账号隔离与免登录切换**：支持保存多个账号，同时采用主副账号区分；副帐号有更严格的操作限制，保障本人账号在其他人手机登录时的安全；多个账号可以在顶部栏一键切换（可通过多人协作完成当前无法破解的带防作弊的自动刷新二维码指定地点签到）。
- **本地图库与新版拍照上传**：支持从本地图库快速选图；适配学习通 7.1.0，签到提交前基于本地原图现场生成扰动副本并上传换取全新凭证，不再提前预上传或复用旧 `objectId`，避免触发「签到环境异常」。
- **人脸校验参考照**：可在设置内按账号保存 1~5 张本人正脸参考照，签到时随机裁剪、旋转、调色并强压缩后上传，降低重复人脸触发环境异常的概率。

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

设置页集中管理本地图库、人脸校验参考照、百度地图 AK、帮助与检查更新；本地图库支持图集拖拽排序、按图集筛选与批量管理。

<table>
  <tr>
    <td align="center" valign="top">
      <img src="docs/screenshots/05-settings.jpg" width="180" alt="应用设置" /><br />
      <sub><b>应用设置</b><br />图库入口、AK 配置状态、帮助与检查更新</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/13-local-gallery-albums.jpg" width="180" alt="本地图库图集" /><br />
      <sub><b>本地图库 · 图集</b><br />图集拖拽排序与图集管理</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/screenshots/14-local-gallery-photos.jpg" width="180" alt="本地图库图片" /><br />
      <sub><b>本地图库 · 图片</b><br />按图集筛选、批量管理与图片管理</sub>
    </td>
  </tr>
</table>

## 下载安装

前往本仓库的 [Releases](https://github.com/dcybit/SleepThrough/releases) 页面下载最新版本的 APK 安装使用。仓库保留历史版本（如 `v1.3`、`v1.4`），方便按需选择。

- **当前版本**：`v1.5`（`versionCode = 11`）
- **历史版本**：`v1.3`、`v1.4`（仍在 Releases 中保留）
- **最低系统**：Android 8.0（API 26）
- **支持架构**：`arm64-v8a`

## v1.5 更新内容

- **适配学习通 7.1.0 签到协议**：客户端版本与 UA 同步至 7.1.0；活动列表保留 `data.ext`，`preSign` 兼容新版 `data-xxt` POST 路由并在异常时回退旧路由。
- **拍照签到现场上传新凭证**：取消图库提前预上传与旧 `objectId` 复用，改为预检完成后再从本地原图生成扰动副本（JPEG COM / PNG tEXt / 随机尾部字节），现场上传 `upload/v2` 签名接口（失败回退旧 `/upload`）并立即提交；首次遇到「签到环境异常」或照片凭证失效时自动换新照片重试一次。
- **人脸校验参考照**：设置新增「人脸校验参考照」，按账号隔离保存 1~5 张本人正脸照；人脸校验时随机裁剪、旋转、调色并叠加强噪声后压缩至 ≤40KB，再追加随机尾部字节上传，减少重复相似人脸触发环境异常。
- **二维码扫描优化**：扫码优先选择 1080p 内 16:9 分辨率并缩短解码间隔；识别改为中央取景区域优先 + 整帧兜底，依次尝试局部二值化、全局直方图二值化与反色识别，兼顾低对比度、反光和反色二维码；相册图片与剪贴板解码兼容性同步提升。
- **群聊签到识别修复**：统一群签类型解析（兼容 `otherId` / `ifPhoto` 大小写与 `data` 包裹），修复拍照群签被误判为普通签到的问题；群聊手势签到回退为手动绘制/输入，不再复用缓存手势码。
- **本地图库与上传前校验**：统一校验签到照片尺寸、方向与体积（≤50KB、最长边 ≤1280），已合规的小图不再重复有损压缩；移除图库预上传入口及相关旧版映射/缓存死代码，历史配置仍可兼容读取。

## 使用说明

- **本项目群聊以及课程拉取页采用 *手动刷新* ，建议在 *课程/群聊签到* 发布后再点击 *刷新按钮* ，同时短时间内尽量避免多次点击 *刷新按钮* ，以此避免触发平台风控**
- **本项目提供细致化自定义自动签到，可以通过用户的合理配置实现以极低轮询次数实现自动化签到，防止轮询次数过多触发风控**
- **本项目自动化设置中可以间接实现用户自定义控制轮询次数，建议轮询次数不宜过大，尽量保持每小时轮询次数在个位数内，否则易触发平台风控导致账号签到被限制24h**
- **目前自动化签到仅支持 *普通/拍照/位置签到* ，群聊/课程中 *二维码/手势/签到码签到* 只能手动输入签到，暂不支持自动签到**
- **百度地图AK不强制配置，未配置AK仅影响应用内百度地图坐标拾取的功能，用户仍然可以自行从其他途径获取位置信息，并手动输入经纬度以及地点全称完成地点配置**

> 愿世间再无早八，愿大家安睡整晚

## 百度地图 AK 配置说明

本应用**不内置**任何百度地图 AK：

- 用户仅需自行在百度地图开放平台中认证个人开发者；
- 在百度地图开放平台创建 `Android SDK` 应用（包名 `com.cx.sign` 与签名 SHA1 可在软件引导页一键复制）；
- 仅需勾选**地图 SDK**、**地点检索**与**逆地理编码**三项必需服务，无需勾选定位、导航、路线规划等服务以减少配额消耗；
- 获取到AK后复制粘贴到本应用后即可正常启用百度地图坐标拾取功能；
- AK 使用 Android Keystore 中的 AES-256-GCM 密钥加密后仅保存在本机应用私有存储中，不会随包分发或上传服务器；
- 卸载重装或更换签名后若无法解密，应用会视为未配置并提示重新填写。


## 技术栈与构建

- Kotlin `2.0.20` + Jetpack Compose（BOM `2024.09.03`）+ Material 3
- AGP `8.7.3` / Gradle `8.9+` / JDK `17`~`21`
- `compileSdk = 36` / `targetSdk = 36` / `minSdk = 26`
- OkHttp `4.12.0`、Jsoup `1.17.2`、kotlinx-serialization-json `1.7.3`
- Room `2.6.1`（KSP）、DataStore Preferences `1.1.1`、Kotlin Coroutines `1.8.1`
- ZXing Core `3.5.3`（本地 jar，`app/libs/zxing-core-3.5.3.jar`）
- Baidu Map Android SDK `7.6.4.1`（Map / Search / Util）

> 说明：当前源码目录仅包含 `gradle/wrapper/gradle-wrapper.properties`（未包含 `gradlew` 脚本），可使用 Android Studio 打开工程或使用本机 Gradle 8.9+ 与 JDK 17~21 构建（v1.5 使用 Gradle 8.14.7 构建）。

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
