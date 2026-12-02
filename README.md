# 表情口袋

Android 8.0 及以上的原件表情收藏夹。文件保存在本机，GIF 的帧、透明度和播放速度随原文件保留。

**[下载表情口袋 1.5.0 APK（GitHub）](https://raw.githubusercontent.com/rickcen01/sticker-pocket-android/main/dist/1.5.0/StickerPocket.apk)** · **[GitLab 备用下载](https://gitlab.com/rickcen01/sticker-pocket-android/-/raw/main/dist/1.5.0/StickerPocket.apk)**

在新手机上打开任一下载链接，安装后即可从相册、授权文件夹或系统分享菜单收藏原件。已有 1.4.0 的手机可在「帮助 → 软件更新」中升级。

## 找到刚看过的 GIF

1. 在聊天里打开表情，等动画加载。在首页点「查找聊天 GIF」，或从悬浮球「收」进入「查找 GIF」。
2. 保存到相册的表情，点「本机共享图片」。Android 14 及以上可以仅授权部分图片，随后用「调整可见图片」增减。已知存放位置时点「选择文件夹」，应用会连同子目录一起查找，在这里也能识别没有扩展名的 GIF。文件夹授权可以更换或撤回。
3. 勾选「只看动图」，选择「最近10分钟」。筛选依据是原文件的 GIF 帧结构和写入、修改时间。已缓存多日的表情可以改选最近 24 小时、7 天或时间不限。
4. 按缩略图、更新时间和相对路径核对原件。勾选所需项目，或点「全选本页」，翻页后可继续选。每页 20 项。点「收藏所选」可看到新增、重复和失败各有多少，失败项会保留勾选以便重试。

**只在聊天里看过、没有存到相册的表情**，可以展开「更多来源（Shizuku）」。在手机上安装并启动官方管理器，授权表情口袋后选择微信、QQ 或抖音。应用检查当前 Android 用户可由该服务读取的外部缓存。结果取决于聊天软件如何保存原件。内部私有目录、加密缓存或视频形式的表情可能找不到。单个 GIF 上限为 40 MiB。[Shizuku 官方管理器 13.5.4](https://raw.githubusercontent.com/rickcen01/sticker-pocket-android/main/third_party/shizuku/Shizuku-13.5.4.apk) · [启动指南](https://shizuku.rikka.app/zh-hans/guide/setup/)

## 导入、浏览与分享

- 来源应用有系统分享菜单时，选「收藏到表情口袋」。已经下载的图片或 GIF 可以在「导入」中多选，也支持从文件附件用表情口袋打开。系统单次分享最多接收 50 项。
- 点收藏缩略图播放原件，可分享或导出文件。收藏按 SHA-256 去重。卸载会清除本应用私有目录中的收藏，重要表情可以先导出。
- 要在聊天里使用收藏夹，在首页开启「表情口袋悬浮收藏」。按住「收」可以拖动。Android 13 起，可将图片粘贴至支持的聊天输入框；Android 8 起也可启用表情口袋图片键盘。粘贴会替换剪贴板，接收端决定是否进入预览。长按表情可以打开普通分享或保存原件到相册。
- 另保留一个可选的抖音 38.6.0 附件发送实验。真机验证原生相册可以发送会动的 GIF，自动路径在切换到相册时可能停止。基础收藏无需开启它。

## 手机上的软件更新

打开「帮助 → 软件更新」，点「检查更新」。有新版时可以下载并验证，再打开系统安装确认。更新器核对 APK 的 SHA-256、包名、签名和递增版本号。首次安装或更新时，Android 可能要求允许当前来源安装应用。

默认使用 GitHub 更新清单。GitHub 访问慢时，把 GitLab 清单地址填入更新页，点「保存更新源」。两站提供相同的签名 APK。[GitHub 清单](https://raw.githubusercontent.com/rickcen01/sticker-pocket-android/main/dist/android-update.json) · [GitLab 清单](https://gitlab.com/rickcen01/sticker-pocket-android/-/raw/main/dist/android-update.json)

## Shizuku 源码和依赖

Gradle 从仓库内的 Shizuku 13.1.5 客户端源码构建 Android 库，并将它编入表情口袋的 APK。应用自有的只读文件服务、目录访问检查、AIDL、导入界面和收藏逻辑在 app/src/main。共享图片与授权文件夹使用 Android 自己的存储接口。读取受保护的外部缓存时，内置客户端连接另行启动、获得授权的 Shizuku 服务。仓库还提供官方管理器 13.5.4 的原版 APK 和对应源码。[内置客户端源码](shizuku-client) · [第三方组件及许可证](third_party/shizuku/README.md)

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

另在没有安装 Shizuku 的 Android 15 模拟器验证了系统照片授权。仅授权一张时查到一张，增加一张后查到两张。授权全部照片后，用「只看动图」和「最近24小时」筛出 23 项，跨两页收藏得到新增 2、重复 21、失败 0。一个系统标为 GIF 的假 PNG 被文件头检查排除。授权文件夹扫描找到了子目录里没有 GIF 扩展名的原件，导入后逐份核对 SHA-256 均一致。重启应用仍可使用已授权的文件夹，撤回后系统授权记录已移除。
