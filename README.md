# 睡觉通（SleepThough）

基于 Kotlin + Jetpack Compose 开发的 Android 课程/群聊签到辅助应用。

## 功能概览

- **多账号管理**：支持保存多个账号并免登录切换，按账号隔离 Cookie 与配置（DataStore 持久化）。
- **多种签到类型**：支持普通签到、位置签到、拍照签到（含拍照+位置）、二维码签到（离线 ZXing 图片识别）、手势签到、签到码签到，以及独立签退 / 下课签退。
- **课程与群聊签到**：支持课程签到与群聊签到（课程群聊与普通群聊分别走对应流程）。
- **自动签到计划**：支持按每周（周一至周日）配置自动签到时间段，支持全局默认设置与时间段独立配置、课程签退策略、前台服务保活与自动轮询（30 秒 ~ 15 分钟间隔并附加随机延迟）。
- **签到记录**：使用 Room 本地数据库记录签到日志。
- **百度地图选点**：集成百度地图 Android SDK（仅引入地图、检索与基础工具模块，仅保留 `arm64-v8a`）。

## 百度地图 AK 配置说明

本应用**不内置**任何百度地图 AK：

- 用户需自行在百度地图开放平台申请 Android 端 AK，并在软件内填写配置；
- AK 使用 Android Keystore 中的 AES-256-GCM 密钥加密后仅保存在本机应用私有存储中，不会随包分发或上传服务器；
- 卸载重装或更换签名后若无法解密，应用会视为未配置并提示重新填写。

## 下载安装

前往本仓库的 [Releases](https://github.com/dcybit/SleepThough/releases) 页面下载最新版本的 `SleepThough.apk` 安装使用。

- **当前版本**：`v1.3`（`versionCode = 4`）
- **最低系统**：Android 8.0（API 26）
- **支持架构**：`arm64-v8a`

## 技术栈与构建

- Kotlin `2.0.20` + Jetpack Compose（BOM `2024.09.03`）+ Material 3
- AGP `8.7.3` / Gradle `8.7` / JDK `17`
- `compileSdk = 36` / `targetSdk = 36` / `minSdk = 26`
- OkHttp `4.12.0`、Jsoup `1.17.2`、kotlinx-serialization-json `1.7.3`
- Room `2.6.1`（KSP）、DataStore Preferences `1.1.1`、Kotlin Coroutines `1.8.1`
- ZXing Core `3.5.3`（本地 jar，`app/libs/zxing-core-3.5.3.jar`）
- Baidu Map Android SDK `7.6.4.1`（Map / Search / Util）

> 说明：当前源码目录仅包含 `gradle/wrapper/gradle-wrapper.properties`（未包含 `gradlew` 脚本），可使用 Android Studio 打开工程或使用本机 Gradle 8.7 + JDK 17 构建。

## 权限说明

- `INTERNET` / `ACCESS_NETWORK_STATE`：网络请求与状态检测
- `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`：位置签到选点与定位
- `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` / `POST_NOTIFICATIONS` / `WAKE_LOCK` / `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` / `DISABLE_KEYGUARD`：自动签到前台服务、通知与保活

## 免责声明

本项目仅供学习与技术交流使用，请遵守所在学校与相关平台的使用规范，由此产生的任何后果由使用者自行承担。
