# 旧聊TV（旧聊 Next 电视端）

旧聊 Next 的第三方 Android TV 客户端，包名 `com.oldchat.tv`，完全基于 [api-docs.md](api-docs.md) 描述的旧聊开放网关（`POST https://oc.mcl0.cn/open/api/rpc`）实现。

面向遥控器与低版本电视设计：全部界面以 D-Pad 焦点操作为主，同时内置手机扫码登录与扫码打字，避免在电视上输入长文本。数据与媒体全部落盘本地并优先复用，不重复向服务器拉取已有内容。

> 本项目不包含小程序能力（小程序卡片只读展示，不可打开），也不支持账号注册/找回、修改资料、删除好友、群管理（禁言/踢人/群邀请）、拆红包、搜索消息、主题市场与举报等网关未放行的操作。

## 功能范围

### 登录与账号

- 账号密码登录（`auth.login`），登录成功立即把 `token`、当前用户资料、`pts` 写入本地，冷启动直接复用，不会重复登录。
- 手机扫码登录：电视屏幕展示二维码，手机与电视处于同一 Wi-Fi 时扫码填写账号密码，提交后电视自动完成登录。
- 「我的」页展示昵称、用户名、USR 号、ID、头衔、简介、金币与签到信息（来自本地缓存的 `users.me`，启动时静默刷新一次）。
- 退出登录（`auth.logout`）会清空本地数据库与媒体缓存。
- `token` 失效（`UNAUTHORIZED`）时自动清理本地登录态并回到登录页。

### 聊天

- 会话列表：置顶排序、免打扰状态、未读数与 @ 提醒、最后一条消息预览；长按会话可设置/取消免打扰、标记已读、进入群资料或对方资料。
- 消息类型：文本、图片、语音、文件、红包（只读展示）、系统提示、名片（可读可发，用户名片与群名片）、小程序卡片（只读展示）。
- 文本消息支持引用回复、复制、编辑（`messages.edit`）与撤回（`messages.delete`）；图片支持引用；文件支持「下载并打开」（通过 `FileProvider` 交给系统查看器）。
- 历史消息分页：进入会话先渲染本地库，只对缺失的 `seq` 区间调用 `messages.getHistory`（携带 `known` 版本表）；向上滚动或点「更早」按 `anchor_seq + dir: before` 补拉。
- 发送消息使用 `random_id` 幂等重试，发送成功后立即写入本地缓存并更新会话摘要。
- 群聊显示群公告、成员数、在线人数（`chat.onlineCount`），群头像与成员昵称来自本地缓存。
- 已读上报（`messages.read`）在同一 `max_seq` 上不重复提交。

### 通讯录与好友

- 好友列表（在线状态、用户名、USR 号）与群聊列表双 Tab，数据全部来自本地缓存，切换 Tab 不发请求。
- 搜索用户并添加好友（`users.find` + `friends.request`），可直接发起私聊。
- 好友申请列表（`friends.requests`）支持同意/拒绝（`friends.respond`）。
- 好友备注（`friends.remark`）修改后同步更新本地好友缓存。
- 创建群聊（`chats.createGroup`，多选好友）。
- 用户资料页（`users.profile`）：资料展示、加好友、发消息、设置备注、查看 TA 的朋友圈、把名片发送到任意会话。

### 群聊资料

- 群资料页：群名、群头像、成员数、在线人数、我在群内的身份（群主/管理员）。
- 成员列表按角色排序，显示群昵称、用户名与禁言状态；群成员通过 `chat.members.diff`（`since_ver` 增量）缓存。
- 加入群聊（`chats.join`，含审核中状态）、免打扰/折叠（`dialogs.setSettings`）、退出群聊（`chats.leave`，同时清理本地会话）。
- 分享群名片到任意会话。

### 朋友圈

- 广场 / 好友双范围切换（`moments.feed` 的 `scope`），首页先展示本地缓存，只有下拉刷新按钮或「加载更多」才发请求。
- 发布动态（`moments.create`）：正文、最多 9 张图片、位置、可见范围（公开 / 仅好友 / 仅自己），图片走自研相册选择与分片上传。
- 点赞/取消点赞（`moments.like`）、评论与回复（`moments.comment`）、删除自己的动态（`moments.delete`），全部就地更新本地缓存，不整页重拉。
- 查看指定用户的朋友圈（`moments.user`），点作者头像进入其资料页或朋友圈。

### 实时同步

- 使用 `sync.poll`（HTTP 长轮询，`timeout = 25` 秒）接收私聊新消息、已读回执、@ 提醒、会话变更与好友/群务事件；不使用任何短间隔定时全量轮询接口。
- 离线过久（`too_long`）时用 `sync.getDifference` 按 `pts` 逐页补齐事件。
- 会话列表使用带 `since_ms` 的 `dialogs.get` 增量合并，并对缺少 `seq` 的会话用 `messages.getHistory(dir: after)` 补拉。
- 遇到 `429`、`FLOOD_WAIT_<N>` 或网络异常时指数退避（2s → 4s → 8s → 30s）。

### 媒体收发

- 上传：先 `media.check` 按 `sha256` 去重秒传，未命中则 `media.uploadInit`（`transport: proxy`）→ 512 KiB 分片 `media.uploadChunk` → `media.uploadComplete`。
- 上传成功后把原文件与生成的缩略图直接写入本地媒体缓存，避免刚发完又从服务器下载自己的图。
- 下载：列表、头像、朋友圈九宫格一律 `kind: thumb`；只有点开大图、播放语音、下载文件时才请求 `kind: orig`。
- 语音录制使用 `MediaRecorder`（AAC/MP4，麦克风权限），发送后本地临时文件立即清理。

## 遥控器 100% 适配

- 所有可交互控件（列表项、按钮、Tab、表情、图片格子）均为可聚焦项，聚焦时统一走 `focusScale()` 放大动画，焦点清晰可见。
- 主界面 Tab 获得焦点即切换面板，并通过 `nextFocusRightId` 显式指定左右焦点链路；返回键在非「消息」Tab 时先回到「消息」Tab，再按才退出。
- 会话列表长按（遥控器长按确认键）打开操作菜单；消息长按打开消息操作菜单；使用对话框/按钮完成所有操作，不依赖触摸滑动。
- 聊天页：图片、文件、表情、语音、扫码、发送按钮均可直接聚焦；输入框按确认键或遥控器 `KEYCODE_ENTER` 发送。
- 图片大图页为全屏，确认键或返回键退出；相册、文件浏览器、成员列表、朋友圈图片均为可聚焦网格/列表。
- 登录页、发布朋友圈页等文本输入场景提供手机扫码回填，避免用遥控器逐字输入。

## 自研相册与文件选择器

发送图片、视频或文件时不调用系统文件选择器（代码中没有任何 `ACTION_GET_CONTENT` / `ACTION_OPEN_DOCUMENT` / `ACTION_PICK`），全部由应用内页面完成：

- **相册 `GalleryActivity`**：通过 `MediaStore.Images` 读取系统图片（最多 1000 张），5 列网格展示，支持单选与多选（最多 9 张），带「已选 n/9」计数与完成按钮。选中后把图片复制到 `cacheDir/pick`，上传完成后自动删除临时文件。Android 13+ 申请 `READ_MEDIA_IMAGES`，更低版本申请 `READ_EXTERNAL_STORAGE`；拒绝授权时可直接改用文件浏览器选择图片。
- **文件浏览器 `FileBrowserActivity`**：从外部存储根目录开始浏览，提供 Download / Pictures / DCIM / Movies / Music 快捷入口与「上级目录」，目录优先、按名称排序，单目录最多展示 1000 项；图片模式下只显示图片扩展名，否则可浏览任意文件。选中的图片按图片消息发送，视频与其他文件按文件消息发送（当前不内置视频播放器）。
- 相册与文件浏览器均支持遥控器方向键逐项聚焦，选中项有放大高亮反馈。

## 手机扫码登录与扫码打字

电视内置一个极小的局域网 HTTP 服务（NanoHTTPD，端口由系统分配），不依赖任何第三方中转服务器：

- 电视端生成二维码，内容形如 `http://<电视局域网IP>:<随机端口>/login?k=<20位随机key>` 或 `/chat?k=<20位随机key>`。
- 手机连同一 Wi-Fi 后用相机或浏览器扫码即可打开表单：
  - 登录页：填写账号/邮箱与密码，提交后电视端自动执行登录。
  - 聊天页：直接输入文字（最多 2000 字），提交后回填到电视当前会话的输入框，**不会自动发送**，仍需在电视上按确认键发送。
- 每个二维码携带独立随机 key，只对当次弹窗有效；关闭二维码弹窗或退出页面立即停止服务并注销 key。提交体超过 64 KiB 会被拒绝，页面禁用缓存并设置 `nosniff`。
- 房间内网络不可达、未连 Wi-Fi 或端口启动失败时，会在电视上给出明确提示。

## Android 5.1+ 电视兼容

- `minSdk 22`（Android 5.1）、`targetSdk 34`、`compileSdk 34`，Java 17 编译；同时声明 Leanback 启动入口与普通 Launcher 入口，并提供电视 banner。
- 权限按系统版本切换：Android 13+ 使用 `READ_MEDIA_IMAGES`，`READ_EXTERNAL_STORAGE` 仅声明到 API 32；文件浏览依赖 `requestLegacyExternalStorage`。
- 老电视可能缺少新根证书或未启用 TLS 1.2：`Api` 在 HTTPS 握手抛 `SSLException` 时自动回退到文档同样支持的 HTTP 网关，其他网络错误不做重复请求。
- Coil 图片解码按 `SDK_INT >= 28` 选择 `ImageDecoderDecoder` 或 `GifDecoder`；EmojiCompat 使用 bundled 字体保证旧系统表情显示；`usesCleartextTraffic` 与 `network_security_config` 兼容明文网关。
- 触摸屏与麦克风均声明为非必需特性，无触摸、无麦克风的电视盒子也能安装；未接麦克风时录音会提示失败而不是崩溃。

## 数据与媒体本地持久化

### SQLite（`oldchat.db`）

| 表 | 作用 |
| --- | --- |
| `kv` | `token`、`me_full`、`pts`、`dialogs_since_ms`、群资料缓存等 |
| `users` | `PublicUser` + `profile_ver`，供 `users.get` / `messages.getHistory` 的 `known` 版本表复用 |
| `dialogs` | 会话 JSON + `local_max_seq`，只做 `since_ms` 增量合并 |
| `messages` | 以 `(chat_id, seq)` 为主键的完整消息 |
| `friends` / `friend_requests` | 好友与好友申请 |
| `group_members` | 群成员 + `member_ver`，配合 `since_ver` 增量 |
| `moments` / `moment_feed` | 朋友圈内容与各范围（广场/好友/某用户）的排序索引 |
| `media` | `(media_id, kind)` → 本地文件路径、大小、状态、最近使用时间 |

### 媒体缓存

- 媒体二进制存放在 `filesDir/media/<media_id>_<kind>`，以 `(media_id, kind)` 为稳定缓存键，命中后不再调用 `media.getUrls`、也不再重复下载。
- 同一 key 的并发请求共享同一个 `Deferred`（In-Flight 去重）；同屏未命中的媒体会按 `chat_id` 分组、单批最多 20 项合并成一次 `media.getUrls`。
- `FILE_EXPIRED` / `MEDIA_NOT_FOUND` / `PERMISSION_DENIED` 做负缓存，不再重试。
- 磁盘上限约 95 MB：超过后按最近使用时间（LRU）清理到约 78 MB，整体控制在 100 MB 内。「我的 → 缓存管理」可查看当前占用并手动清理。
- Coil 自带磁盘缓存已关闭（`diskCache(null)`），避免与自建媒体缓存重复占用空间。
- 启动时清理 `cacheDir/pick`、`cacheDir/record` 的临时文件；退出登录时清空数据库与媒体目录。

## 接口覆盖

已接入 `api-docs.md` 中除小程序相关能力外的全部业务接口：

- 登录与资料：`auth.login`、`auth.logout`、`users.me`、`users.get`、`users.find`、`users.profile`
- 好友：`friends.list`、`friends.requests`、`friends.request`、`friends.respond`、`friends.remark`
- 会话与群：`dialogs.get`、`dialogs.setSettings`、`chats.openDirect`、`chats.getInfo`、`chats.createGroup`、`chats.join`、`chats.leave`、`chat.members.diff`、`chat.onlineCount`
- 消息：`messages.getHistory`、`messages.send`、`messages.read`、`messages.edit`、`messages.delete`
- 增量同步：`sync.poll`、`sync.getDifference`
- 媒体：`media.getUrls`、`media.check`、`media.uploadInit`、`media.uploadChunk`、`media.uploadComplete`
- 朋友圈：`moments.feed`、`moments.user`、`moments.create`、`moments.like`、`moments.comment`、`moments.delete`

协议细节：所有调用都走 `POST /open/api/rpc` 的 JSON 信封，`token` 放在 JSON 顶层字段，不添加任何自定义请求头；单次响应解析前先判断 HTTP 状态码，避免把 `429` 纯文本 `FLOOD_WAIT_<N>` 当 JSON 解析。

## 目录结构

```
app/src/main/java/com/oldchat/tv/
├── App.kt                  # Application：初始化 Db / Session / MediaRepo / 同步引擎
├── data/
│   ├── Api.kt              # 开放网关客户端与错误归一化
│   ├── ChatRepo.kt         # 会话、消息、群成员、发送/已读/编辑/撤回
│   ├── Db.kt               # SQLite 持久化缓存
│   ├── MediaRepo.kt        # (media_id, kind) 媒体缓存、批量取址、LRU 清理
│   ├── MediaUploader.kt    # sha256 秒传 + 512KiB 分片上传
│   ├── MomentsRepo.kt      # 朋友圈缓存与乐观更新
│   ├── FriendRepo.kt       # 好友与申请
│   ├── SyncEngine.kt       # sync.poll 长轮询与指数退避
│   ├── Session.kt          # 登录态与 pts 持久化
│   ├── SyncBus.kt / Json.kt
├── qr/                     # 局域网扫码桥（NanoHTTPD）与二维码生成
└── ui/                     # 登录、主界面、聊天、群资料、朋友圈、相册、文件浏览器等
```

## 构建与运行

### 环境要求

- JDK 17
- Android SDK Platform 34 + Build-Tools（`local.properties` 中配置 `sdk.dir`）
- Gradle 8.4（仓库内 `gradle/wrapper/gradle-wrapper.properties` 已固定该版本；`gradlew` / `gradlew.bat` 脚本未随仓库提供，Android Studio 打开工程会自动使用对应 Gradle，命令行则需本机安装 Gradle 8.4）
- AGP 8.2.2、Kotlin 1.9.22

### 命令行构建

```bash
# 调试包
gradle assembleDebug

# 发布包（release 当前复用 debug 签名，便于电视/盒子直接安装；未开启混淆）
gradle assembleRelease
```

产物路径：

- 调试包：`app/build/outputs/apk/debug/app-debug.apk`
- 发布包：`app/build/outputs/apk/release/app-release.apk`

仓库中的 `app/release/app-release.apk` 是随 GitHub Releases 分发的安装包。

### 电视 / 盒子安装与调试

```bash
# 电视与电脑同一局域网，电视开启开发者模式与网络调试后：
adb connect <电视IP>:5555
adb install -r app/build/outputs/apk/release/app-release.apk

# 查看日志
adb logcat -s OldChatTV AndroidRuntime
```

也可以用 U 盘拷贝 APK 到电视上安装。首次启动进入登录页，可直接用遥控器输入账号密码，或点「手机扫码登录」用手机填写。

### 调试建议

- 用 Android Studio 打开工程根目录，选择 `app` 运行配置即可安装调试包并附加调试器。
- 登录态、会话、消息、朋友圈都在本地库：清数据（`adb shell pm clear com.oldchat.tv`）等价于重新登录。
- 媒体缓存目录为应用私有 `files/media`，占用异常时可在「我的 → 缓存管理」中清理。

## 版本

- 当前版本：`0.1.0`（`versionCode 1`）
- 应用名：旧聊TV；包名：`com.oldchat.tv`
- 许可证：[MIT](LICENSE)
