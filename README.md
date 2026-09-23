# 猫影（Maoying）Android 投屏壳开发、部署与打包文档

> 适用项目：猫影 Android App  
> 当前正式包名：`com.xinye.maoying`  
> 当前网站地址：`http://123.57.21.41:3200/`  
> 当前架构：Android WebView + DLNA 原生投屏 + MoonTV 网页播放器  
> 当前用途：私人使用 / 朋友使用  
>
> 本文档用于后续维护、换域名、重新打包、升级版本和排查常见问题。

---

# 本版新增功能（1.1.0）

- 网页投屏时可接收完整剧集队列
- DLNA 播放结束后自动投送下一集
- 支持设备原生 `SetNextAVTransportURI` 预载，失败时自动降级
- 自动切集后同步网页当前集数
- 启动时检查云端版本
- 点击更新后自动下载 APK、校验 SHA-256 并打开安装页面

第一次升级到包含更新功能的 `1.1.0` 仍需手动安装。安装完成后，后续版本才能通过应用内更新。

自动续播还要求 MoonTV 网页端同步部署新版：

```text
src/lib/cast.client.ts
src/app/play/page.tsx
```

网页点击投屏时需要在 `startCast.media` 中额外传递：

```json
{
  "playlist": [
    { "url": "第一集地址", "episode": "第1集" },
    { "url": "第二集地址", "episode": "第2集" }
  ],
  "currentIndex": 0,
  "autoPlayNext": true
}
```

Android 自动切集后会向网页发送：

```json
{
  "event": "castEpisodeChanged",
  "episodeIndex": 1
}
```

---

# 云端更新部署

Android 当前检查地址位于：

```text
app/src/main/java/com/xinye/maoying/AppConfig.kt
```

默认配置：

```text
http://123.57.21.41:3200/app/latest.json
```

服务器需要能访问：

```text
/app/latest.json
/app/maoying-v1.2.0.apk
```

配置模板在：

```text
server/latest.json.example
```

每次发布新版本必须同时执行：

1. 增加 `app/build.gradle.kts` 中的 `versionCode`。
2. 修改 `versionName`。
3. 使用原来的 `maoying-release.jks` 正式签名。
4. 将正式 APK 上传到服务器。
5. 计算 APK 的 SHA-256。
6. 修改并上传 `latest.json`，最后再让用户检查更新。

Windows PowerShell 计算 SHA-256：

```powershell
Get-FileHash .\maoying-v1.2.0.apk -Algorithm SHA256
```

Linux 计算 SHA-256：

```bash
sha256sum maoying-v1.2.0.apk
```

云端 `versionCode` 必须大于手机中已安装版本，否则不会显示更新弹窗。

Android 不允许普通应用完全静默安装。猫影可以自动下载安装包并打开系统安装页面，但用户仍需在系统页面点击一次“安装”。

---

# 1. 项目整体架构

猫影不是一个完整重写的原生影视 App，而是：

```text
Android App
│
├─ WebView
│  └─ 打开 MoonTV 网站
│
├─ CineCastBridge
│  └─ 网页与 Android 原生代码通信
│
└─ DLNA 模块
   ├─ SSDP 搜索设备
   ├─ 发现电视 / 投影仪
   ├─ 推送 m3u8 / mp4
   └─ 播放 / 暂停 / Seek / Stop
```

实际播放链路：

```text
手机网页
   ↓
点击「投屏」
   ↓
Android 原生 DLNA
   ↓
电视 / 投影仪
   ↓
电视 / 投影仪自己请求视频源
```

不是屏幕镜像，因此手机不会持续转码、压缩并传输整个画面。

---

# 2. 当前项目关键配置

## 2.1 应用名称

```text
猫影
```

通常位于：

```text
app/src/main/res/values/strings.xml
```

类似：

```xml
<string name="app_name">猫影</string>
```

---

## 2.2 正式包名

```text
com.xinye.maoying
```

需要保持以下位置一致：

```text
applicationId = "com.xinye.maoying"
namespace = "com.xinye.maoying"
Kotlin package = com.xinye.maoying
```

以后不要随便修改正式包名。

Android 会把不同 `applicationId` 当成不同 App。

---

## 2.3 网页与 Android 通信名称

继续保持：

```text
CineCastBridge
```

即使软件已经改名为「猫影」，也不建议修改这个名字。

它只是内部接口名称，用户看不到。

网页目前会通过：

```javascript
window.CineCastBridge
```

判断是否运行在猫影 Android App 中。

修改它会导致网站端投屏按钮失效，因此除非同时修改 MoonTV 网站代码，否则不要更名。

---

# 3. 当前网站地址

当前：

```text
http://123.57.21.41:3200/
```

由于现在还是公网 IP + HTTP，因此 Android 项目中允许了明文 HTTP 访问。

主要需要查找的配置位置通常包括：

```text
AppConfig.kt
MainActivity.kt
network_security_config.xml
AndroidManifest.xml
```

实际项目可能略有差异。

最推荐的做法是让网址只在一个统一配置文件中维护，例如：

```kotlin
object AppConfig {
    const val WEB_BASE_URL = "http://123.57.21.41:3200/"
}
```

以后换域名时只修改这里。

---

# 4. 域名下来以后怎么修改

假设以后正式域名是：

```text
https://tv.example.com/
```

建议按下面顺序处理。

---

## 4.1 第一步：先确认网站域名可访问

先不要急着改 APK。

先在电脑和手机浏览器测试：

```text
https://tv.example.com/
```

确认：

- 首页能打开
- 登录正常
- 播放页正常
- 视频能播放
- 接口无跨域错误
- HTTPS 证书正常
- 没有浏览器安全警告

确认网站稳定后，再改 Android。

---

## 4.2 第二步：修改 Android 网站地址

全局搜索：

```text
http://123.57.21.41:3200
```

优先检查：

```text
AppConfig.kt
MainActivity.kt
```

如果项目已经统一配置，只需要修改：

```kotlin
const val WEB_BASE_URL = "https://tv.example.com/"
```

不要忘记最后的 `/`，避免部分相对路径处理出现问题。

---

## 4.3 第三步：修改 WebView 允许来源

如果项目使用：

```text
WebViewCompat.addWebMessageListener
```

通常会限制允许访问原生桥的网页来源。

当前可能允许：

```text
http://123.57.21.41:3200
```

域名上线后要改为：

```text
https://tv.example.com
```

注意：

允许来源一般不写结尾 `/`。

示例：

```kotlin
setOf("https://tv.example.com")
```

如果这里忘记修改，常见现象是：

```text
网页正常打开
但是投屏按钮不显示
```

因为：

```text
CineCastBridge
```

没有成功注入到新域名页面。

---

## 4.4 第四步：检查 Network Security Config

目前为了：

```text
http://123.57.21.41:3200/
```

正常访问，项目很可能存在 HTTP 明文访问配置。

例如：

```xml
<domain-config cleartextTrafficPermitted="true">
    ...
</domain-config>
```

或者 Manifest 中存在：

```xml
android:usesCleartextTraffic="true"
```

正式域名使用 HTTPS 后，建议关闭不必要的 HTTP 明文访问。

目标：

```text
HTTPS 网站
↓
不再需要 cleartextTrafficPermitted=true
```

这样安全性更好。

如果项目还有其他必须使用 HTTP 的服务，再保留对应最小范围配置。

不要无脑全局允许所有 HTTP。

---

## 4.5 第五步：MoonTV 网页端一般不用改投屏代码

当前网页投屏功能主要在：

```text
src/lib/cast.client.ts
src/app/play/page.tsx
```

它负责：

```text
判断 CineCastBridge
获取真实 videoUrl
发送 startCast
```

域名更换本身通常不影响这套代码。

只要：

```text
Android 的 WebView Bridge 允许新域名
```

就可以继续使用。

---

# 5. MoonTV 网站端投屏逻辑

目前网站端主要有两处改动。

## 5.1 `src/lib/cast.client.ts`

作用：

- 判断是否在 Android WebView 中
- 调用 `CineCastBridge`
- 发送投屏信息
- 接收原生投屏状态

普通浏览器：

```text
CineCastBridge 不存在
↓
不显示投屏按钮
```

猫影 App：

```text
CineCastBridge 存在
↓
显示投屏按钮
```

---

## 5.2 `src/app/play/page.tsx`

作用：

- 在 ArtPlayer 控制栏增加投屏按钮
- 获取当前真实视频地址
- 获取影片标题
- 获取集数
- 获取当前进度
- 调用原生 Android

关键原则：

不要直接使用：

```javascript
document.querySelector("video").src
```

因为 HLS.js / ArtPlayer 可能得到：

```text
blob:https://...
```

DLNA 电视无法访问 blob URL。

必须继续使用网站真实的：

```text
m3u8
mp4
```

地址。

---

# 6. 网站代码修改后如何重新部署

MoonTV 当前通过 Docker 部署。

项目目录：

```bash
cd "/www/docker/moontv"
```

网站源码修改后重新构建：

```bash
docker compose up -d --build
```

该命令会：

```text
读取新源码
↓
重新 npm/pnpm build
↓
创建新 Docker 镜像
↓
替换运行容器
```

查看状态：

```bash
docker compose ps
```

查看日志：

```bash
docker compose logs -f --tail=100
```

退出日志：

```text
Ctrl + C
```

不会停止容器。

---

## 6.1 构建失败时注意

如果：

```bash
docker compose up -d --build
```

构建失败，不要立刻执行：

```bash
docker compose down
```

因为旧容器通常还可以继续运行。

推荐：

```text
build 失败
↓
修复代码
↓
重新 docker compose up -d --build
```

避免网站不必要停机。

---

# 7. Android Studio 项目开发环境

推荐：

```text
Android Studio
Kotlin
Gradle Kotlin DSL
```

不需要手工安装独立 Gradle。

项目自带：

```text
gradlew
gradlew.bat
```

Windows 下主要使用：

```bash
gradlew.bat
```

---

# 8. 编译命令

## 8.1 Debug 测试包

```bash
gradlew.bat assembleDebug
```

输出一般在：

```text
app/build/outputs/apk/debug/app-debug.apk
```

Debug 适合：

- 开发测试
- 临时安装
- 排查问题

---

## 8.2 Release 正式包

```bash
gradlew.bat clean assembleRelease
```

输出一般在：

```text
app/build/outputs/apk/release/app-release.apk
```

正式长期使用推荐 Release。

---

# 9. 正式签名

正式签名文件：

```text
maoying-release.jks
```

Alias：

```text
maoying
```

正式签名密码请查看你自己保存的私密备份文件。

不要把密码写进公开文档。

---

## 9.1 必须长期保留

以下文件非常重要：

```text
maoying-release.jks
keystore.properties
签名密码备份
```

特别是：

```text
maoying-release.jks
```

以后所有正式版本必须继续使用同一个签名。

否则新版 APK 可能无法覆盖安装旧版。

---

## 9.2 建议备份

至少两份：

```text
本地电脑
+
U盘 / 移动硬盘 / 私人加密云盘
```

不要提交到公开 Git。

`.gitignore` 建议包含：

```gitignore
maoying-release.jks
keystore.properties
```

---

# 10. Release 推荐配置

第一版优先稳定：

```text
minifyEnabled = false
shrinkResources = false
```

暂时不开：

```text
R8
ProGuard
代码混淆
资源压缩
```

原因：

项目包含：

```text
WebView
AndroidX WebKit
DLNA
SSDP
XML
SOAP
反射或网络解析
```

如果后续需要优化体积，再单独测试混淆规则。

---

# 11. 版本号管理

Android 有两套版本概念。

例如：

```text
versionCode = 1
versionName = "1.0.0"
```

## versionCode

必须是整数。

每次发布新版都必须增加。

例如：

```text
1.0.0 → versionCode 1
1.0.1 → versionCode 2
1.1.0 → versionCode 3
```

不能发布新版本时还保持旧的 `versionCode`。

---

## versionName

用户看到的版本号。

可以使用：

```text
1.0.0
1.0.1
1.1.0
2.0.0
```

---

# 12. 推荐版本发布流程

以后更新猫影推荐按这个步骤：

```text
修改代码
↓
确认功能
↓
增加 versionCode
↓
修改 versionName
↓
gradlew.bat clean assembleRelease
↓
安装到手机
↓
覆盖旧版
↓
真机验证
↓
再发给朋友
```

---

# 13. App 图标

当前 App 图标为猫咪火焰 Logo。

Android Launcher Icon 一般位于：

```text
app/src/main/res/mipmap-mdpi/
app/src/main/res/mipmap-hdpi/
app/src/main/res/mipmap-xhdpi/
app/src/main/res/mipmap-xxhdpi/
app/src/main/res/mipmap-xxxhdpi/
app/src/main/res/mipmap-anydpi-v26/
```

Manifest 通常引用：

```xml
android:icon="@mipmap/ic_launcher"
android:roundIcon="@mipmap/ic_launcher_round"
```

如果以后换 Logo：

推荐使用 Android Studio：

```text
res
→ New
→ Image Asset
```

生成 Adaptive + Legacy Launcher Icon。

不要直接只替换一张 PNG。

---

# 14. App 名称

用户看到的名称：

```text
猫影
```

通常位于：

```text
app/src/main/res/values/strings.xml
```

例如：

```xml
<string name="app_name">猫影</string>
```

Manifest：

```xml
android:label="@string/app_name"
```

修改应用显示名不会改变：

```text
com.xinye.maoying
```

---

# 15. 包名不要随便再改

当前正式：

```text
com.xinye.maoying
```

以后建议固定。

如果从：

```text
com.xinye.maoying
```

改成其他值，Android 会认为它是新的 App。

这意味着：

```text
不能直接覆盖旧版
旧数据不自动继承
手机上可能同时存在两个 App
```

因此后续只改：

```text
版本号
显示名称
图标
功能
```

不要再改 applicationId。

---

# 16. DLNA 投屏设备页面

当前 Android App 已经使用独立原生设备页面。

流程：

```text
点击网页投屏按钮
↓
打开 Android 原生投屏页面
↓
立即开始搜索 DLNA 设备
↓
发现设备后实时加入列表
↓
选择设备
↓
关闭投屏页
↓
开始播放
```

而不是旧版本：

```text
等待扫描完成
↓
AlertDialog 显示多个设备
```

当前方案更清晰。

---

# 17. DLNA 兼容范围

第一版主要支持：

```text
DLNA / UPnP MediaRenderer
```

例如：

- 哈趣 K3 Ultra Max
- 支持 DLNA 的智能电视
- 支持 DLNA 的电视盒子
- 支持 DLNA 的其他投影仪

不同品牌兼容性可能略有差异。

第一版不包含：

```text
Chromecast
Google Cast
AirPlay
Miracast
乐播商业 SDK
```

---

# 18. 常见投屏问题

## 18.1 搜不到设备

检查：

```text
手机和电视/投影仪是否同一 Wi-Fi
```

检查：

```text
本地网络权限
Wi-Fi 权限
Multicast 权限
```

检查设备是否开启：

```text
DLNA
无线投屏
媒体共享
```

---

## 18.2 点击投屏后设备出现很慢

DLNA 使用：

```text
SSDP / UDP Multicast
```

不同路由器响应速度不同。

当前 UI 已经采用：

```text
边搜索
边显示设备
```

不用等完整扫描结束。

---

## 18.3 设备能搜到但不能播放

可能原因：

```text
m3u8 需要 Cookie
需要 Referer
需要 Authorization
视频源限制 IP
编码电视不支持
视频地址短时失效
```

手机能播不代表电视一定能直接拉取。

第一版没有做视频代理或转码。

---

## 18.4 手机正常播放，投屏有广告 / 表现不同

MoonTV 网页端使用：

```text
HLS.js
Custom Loader
```

可能对 m3u8 做过客户端处理。

投屏后：

```text
电视直接请求原始 m3u8
```

不会经过手机上的 HLS.js。

因此手机播放表现和 DLNA 播放可能存在差异。

---

## 18.5 App 能打开网站但没有投屏按钮

重点检查：

```text
WebView 是否成功注入 CineCastBridge
```

如果刚换域名，优先检查：

```text
allowed origin
```

是否仍然是旧 IP：

```text
http://123.57.21.41:3200
```

需要改成新域名，例如：

```text
https://tv.example.com
```

---

# 19. 域名切换快速清单

以后域名下来后，可以直接照这个检查。

```text
[ ] 域名解析完成
[ ] HTTPS 证书正常
[ ] 浏览器可以打开网站
[ ] MoonTV 首页正常
[ ] MoonTV 播放正常
[ ] Android WEB_BASE_URL 改成新域名
[ ] WebView Bridge allowed origin 改成新域名
[ ] 移除不必要的 HTTP cleartext 配置
[ ] versionCode +1
[ ] versionName 更新
[ ] assembleRelease
[ ] 安装 APK
[ ] 打开播放页
[ ] 投屏按钮显示
[ ] 搜索设备
[ ] 真机投屏
```

---

# 20. 推荐给 Codex 的“更换域名”指令

以后域名下来，只要把下面：

```text
https://tv.example.com/
```

换成你的真实域名，然后发给 Codex：

```text
猫影 Android 项目当前已经稳定运行。

现在 MoonTV 网站已经从旧地址：

http://123.57.21.41:3200/

正式迁移到：

https://tv.example.com/

请只处理 Android App 与域名相关的配置修改。

要求：

1. 全局检查旧地址：
   http://123.57.21.41:3200

2. 将 WebView 主地址修改为：
   https://tv.example.com/

3. 检查 WebViewCompat.addWebMessageListener 或其他 WebView Bridge 的 allowed origin 配置。

   原来的：
   http://123.57.21.41:3200

   改为：
   https://tv.example.com

4. 保持：
   CineCastBridge

   名称不变。

5. 网站已经使用 HTTPS，因此检查当前 HTTP cleartext 配置。
   如果已经不再需要，请移除针对旧 IP 的明文 HTTP 放行。
   不要影响正常 HTTPS 网络访问。

6. 不要修改：
   - DLNA
   - SSDP
   - 投屏控制
   - 投屏设备页面
   - Logo
   - App 名称
   - package/applicationId
   - 网页投屏协议

7. applicationId 必须继续保持：
   com.xinye.maoying

8. 将 versionCode 增加 1。
9. 根据当前版本合理升级 versionName。

10. 不构建 Debug。

直接执行：

gradlew.bat clean assembleRelease

使用现有正式签名：

maoying-release.jks

不要重新生成签名。

完成后告诉我：
- 修改了哪些域名相关文件
- 新 WEB_BASE_URL
- WebView Bridge 允许来源
- versionCode
- versionName
- Release APK 实际路径

不要继续修改其他功能。
```

---

# 21. 推荐给 Codex 的“普通正式更新”指令

以后只改了一些功能，需要重新发正式版，可以用：

```text
猫影当前正式版本已经稳定。

请基于当前代码生成新的正式 Release APK。

要求：

1. 保持：
   applicationId = com.xinye.maoying

2. 保持应用名称：
   猫影

3. 保持原正式签名：
   maoying-release.jks

4. 不得重新生成 keystore。

5. versionCode 在当前基础上 +1。

6. versionName 按本次版本升级内容合理增加。

7. 保持：
   minifyEnabled = false
   shrinkResources = false

8. 不生成 Debug。

直接执行：

gradlew.bat clean assembleRelease

9. 如果编译失败，只修复本次代码相关问题，不要无关重构。

10. 不使用 Computer Use。
11. 不启动模拟器。
12. 不进行真机自动化测试。

完成后告诉我：
- versionCode
- versionName
- Release APK 路径
- 修改了什么
```

---

# 22. 项目重要文件建议

建议长期保存：

```text
猫影 Android 项目源码
MoonTV 网站源码
maoying-release.jks
keystore.properties
签名密码私密备份
部署文档
```

Git 可以保存：

```text
Android 源码
MoonTV 源码
README
开发文档
```

不要提交：

```text
maoying-release.jks
keystore.properties
签名密码
.env
数据库密码
服务器私钥
```

---

# 23. 最终维护原则

后续尽量保持：

```text
用户可见名称：
猫影

正式包名：
com.xinye.maoying

网页原生通信：
CineCastBridge

正式签名：
maoying-release.jks
```

网站地址可以更换。

推荐只从：

```text
http://123.57.21.41:3200/
```

升级一次到：

```text
https://你的正式域名/
```

之后长期保持 HTTPS 域名。

---

# 24. 一句话记忆版

网站改代码：

```bash
cd "/www/docker/moontv"
docker compose up -d --build
```

Android 正式打包：

```bash
gradlew.bat clean assembleRelease
```

域名更换：

```text
改 WEB_BASE_URL
+
改 WebView Bridge allowed origin
+
移除旧 HTTP 特例
+
versionCode +1
+
重新 assembleRelease
```

正式签名：

```text
永远使用同一个 maoying-release.jks
```

包名：

```text
永远保持 com.xinye.maoying
```

内部网页桥：

```text
永远保持 CineCastBridge
```

---

文档结束。
