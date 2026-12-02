# 表情口袋

Android 8.0 及以上的原件表情收藏夹。文件保存在本机，GIF 的帧、透明度和播放速度随原文件保留。

**[下载 Android 安装包（GitHub）](https://raw.githubusercontent.com/rickcen01/sticker-pocket-android/main/dist/1.4.0/StickerPocket.apk)** · **[GitLab 下载](https://gitlab.com/rickcen01/sticker-pocket-android/-/raw/main/dist/1.4.0/StickerPocket.apk)** · [Shizuku 官方管理器 13.5.4](https://raw.githubusercontent.com/rickcen01/sticker-pocket-android/main/third_party/shizuku/Shizuku-13.5.4.apk)

## 找到刚看过的 GIF

1. 在聊天里打开表情，等动画加载。在首页点「查找聊天 GIF」，或从悬浮球「收」进入「查找 GIF」。
2. 对微信、QQ 和抖音的外部缓存，先启动 Shizuku，再在查找页授权。选择来源，勾选「只看动图」，把时间设为「最近10分钟」。也可以选最近 24 小时、7 天或时间不限。[Shizuku 启动指南](https://shizuku.rikka.app/zh-hans/guide/setup/)
3. 按缩略图、文件更新时间和相对路径核对原件。勾选所需项目，或点「全选本页」，翻页后可继续选。每页 20 项。点「收藏所选」，结果会分别显示新增、重复和失败数。失败项保留勾选，可单独重试。
4. 结果按文件更新时间排列。时间指缓存写入或修改的时间。较早缓存的图片可以放宽时间再查。动图筛选会检查实际帧结构，也能识别无扩展名的 GIF。界面素材也是可能的候选。

Shizuku 后端只读当前 Android 用户的微信、QQ、抖音外部目录，以及共享的 Download 和 Pictures。应用若使用内部私有目录、加密缓存、视频或其他图片格式，此查找可能找不到对应 GIF。单个原件上限为 40 MiB。[Shizuku 权限说明](https://github.com/RikkaApps/Shizuku-API#differences-of-the-privilege-between-adb-and-root)

## 导入、浏览与分享

- 来源应用有系统分享菜单时，选「收藏到表情口袋」。已经下载的图片或 GIF 可以在「导入」中多选，也支持从文件附件用表情口袋打开。系统单次分享最多接收 50 项。
- 点收藏缩略图播放原件，可分享或导出文件。收藏按 SHA-256 去重。卸载会清除本应用私有目录中的收藏，重要表情可以先导出。
- 要在聊天里使用收藏夹，在首页开启「表情口袋悬浮收藏」。按住「收」可以拖动。Android 13 起，可将图片粘贴至支持的聊天输入框；Android 8 起也可启用表情口袋图片键盘。粘贴会替换剪贴板，接收端决定是否进入预览。长按表情可以打开普通分享或保存原件到相册。
- 另保留一个可选的抖音 38.6.0 附件发送实验。真机验证原生相册可以发送会动的 GIF，自动路径在切换到相册时可能停止。基础收藏无需开启它。

## 手机上的软件更新

打开「帮助 → 软件更新」，点「检查更新」。有新版时可以下载并验证，再打开系统安装确认。更新器核对 APK 的 SHA-256、包名、签名和递增版本号。首次安装或更新时，Android 可能要求允许当前来源安装应用。

默认使用 GitHub 更新清单。GitHub 访问慢时，把 GitLab 清单地址填入更新页，点「保存更新源」。两站提供相同的签名 APK。[GitHub 清单](https://raw.githubusercontent.com/rickcen01/sticker-pocket-android/main/dist/android-update.json) · [GitLab 清单](https://gitlab.com/rickcen01/sticker-pocket-android/-/raw/main/dist/android-update.json)

## Shizuku 源码和依赖

应用集成 Shizuku API 和 Provider 13.1.5。自己的只读文件服务、访问检查、AIDL、导入界面和收藏逻辑均在 app/src/main。仓库另附官方管理器 13.5.4 原版 APK、该版本源码及对应的 API 源码。管理器作为独立 Android 应用运行。[第三方组件说明](third_party/shizuku/README.md)

## 构建与发布

用 Android Studio 打开仓库，或准备 JDK 17/21、Android SDK 36 并设置 ANDROID_HOME。Windows 可从英文路径构建。开发构建使用项目自带的 Gradle Wrapper。

~~~shell
./gradlew :app:assembleDebug
python tools/test_gif_frames.py
~~~

维护者发布时在 app/build.gradle 递增 versionCode 和 versionName，设置 STICKER_KEYSTORE、STICKER_KEY_ALIAS、STICKER_STORE_PASSWORD、STICKER_KEY_PASSWORD，使用与已发布 APK 相同的签名文件。签名私钥由维护者本地保管。下面的发布工具需要 Python 3.11+。

~~~shell
./gradlew :app:assembleRelease
python tools/publish.py package app/build/outputs/apk/release/app-release.apk --notes "本次版本说明"
~~~

提交源码和生成的 dist 文件后运行下面的命令。origin 指向 GitHub，gitlab 指向 GitLab。命令将 main 和版本标签推到两站。如果第二站网络中断，恢复后可以重跑同一命令。

~~~shell
python tools/publish.py push
~~~

## 验证记录

Android 15 独立模拟器通过 Shizuku 扫描无扩展名多帧 GIF、时间边界和跨页选择。一次选中 42 项，移动其中一个文件后得到新增 2、重复 39、失败 1。恢复文件再导入，结果为新增 0、重复 42、失败 0。接收的二帧、三帧 GIF 均与原件字节一致。更新校验覆盖同签新版、错误哈希、异包、异签和降级包。
