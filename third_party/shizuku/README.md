# Shizuku

此目录收录上游原始文件。表情口袋的安装包与 Shizuku 官方管理器分别签名。小米 Android 13 上验证过 13.5.4 的文件服务。

从表情口袋 1.6.0 起，公开媒体读取还包含一个单 APK 服务端。它使用下表锁定版本的 UserService 创建方式与 ServiceStarter 的 Binder 交接流程，固定宿主包名和服务类型。启动代码、修改说明和随包许可证均可在仓库中查看。[服务端实现](../../app/src/main/java/com/stickerpocket/app/EmbeddedPublicServer.java) · [随包声明](../../app/src/main/assets/licenses/embedded-public-user-service.txt)

| 文件 | 内容与来源 |
| --- | --- |
| Shizuku-13.5.4.apk | 官方原版管理器。SHA-256 为 a05832ce3716afb1fcccf46f348006d2a296ca777e1ff3d223797dc74d06b31f。[官方发布](https://github.com/RikkaApps/Shizuku/releases/tag/v13.5.4) |
| Shizuku-13.5.4-source.tar.gz | 管理器在标签 v13.5.4 的源码，提交 0e53409bca51eab06fdc73104ac28afe7a7de0d4。[源码和上游分发说明](https://github.com/RikkaApps/Shizuku/tree/0e53409bca51eab06fdc73104ac28afe7a7de0d4#license) |
| Shizuku-manager-api-source.tar.gz | 管理器仓库的 api 子模块，提交 01e08879d58a5cb11a333535c6ddce9f7b7c88ff。展开时将归档根目录内容放入管理器源码的 api/。[对应源码](https://github.com/RikkaApps/Shizuku-API/tree/01e08879d58a5cb11a333535c6ddce9f7b7c88ff) |
| 四个 13.1.5-sources.jar | API、Provider、Shared 和 AIDL 的官方源码归档。项目内的 shizuku-client 模块使用其中的 Java 源码，由 Gradle 构建并编入表情口袋。[内置库源码](../../shizuku-client) · [Maven Central](https://repo.maven.apache.org/maven2/dev/rikka/shizuku/) |

管理器保留上游 Apache 许可证与 README 中的图标、分发说明。客户端库使用 MIT 许可证。原版管理器 APK、归档内版权声明及原作者署名保持完整。[管理器许可证](LICENSE-manager) · [API 许可证](LICENSE-api)
