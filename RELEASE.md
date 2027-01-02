# LiquidTab 发版流程

日常开发只维护一份代码。测试和正式渠道共用应用 ID、签名证书、适配清单和优化过的 Release 构建。渠道只影响版本标记和发布条件。日常开发仍可用 assembleDebug，不将调试包作为分发包。

## 只检查，不打包

~~~powershell
py -3 -B tools/release.py check
~~~

默认命令只检查本地适配范围和版本表，不连接手机、不上传。版本与渠道在 app/distribution.properties 中维护。应用来源是 TargetSpecRegistry 和 AppCatalog 的归档状态。LSPosed 通用推荐和 HyperOS 动态作用域分别校验。两个渠道都包含小米相册和智能助理。超级小爱暂停，代码仅保留在本地 app/src/paused 下。移动交大已移除。

## 准备本地候选包

准备环境见 [README](README.md)。设置 ANDROID_HOME、ANDROID_NDK_HOME 和 FLUTTER_SHADER_TOOLS，后者包含 impellerc.exe 和 shader_lib。使用无中文的短路径作为工作目录，必要时指定 LIQUIDTAB_TEMP。首次构建前准备好 Gradle 缓存。Excel 导出需要 openpyxl。

签名环境变量使用 LIQUIDTAB_KEYSTORE、LIQUIDTAB_KEY_ALIAS、LIQUIDTAB_STORE_PASS 和 LIQUIDTAB_KEY_PASS。仅在本地注入，不写入仓库。工具会比对既有证书指纹，缺少密钥时停止。

测试渠道无需手机。正式渠道使用当前已连接手机的已安装应用版本，同步模块提示和[版本表](docs/APP_VERSIONS.md)，并生成 Excel。未安装的应用保留旧记录，无记录的项目显示为「—」。连接多个设备时指定 --serial。使用手机前遵守工作区的 ADB 连接排查说明。

~~~powershell
py -3 -B tools/release.py prepare --channel beta
py -3 -B tools/release.py prepare --channel stable --version X.Y.Z --zh zh.md --en en.md --cover cover.jpg
~~~

以上命令任选一条。省略 --version 时读取当前基础版本。正式渠道需要中英文说明，封面可选。工具会刷新作用域、生成白名单源码快照、在独立目录编译这份快照、签名、审计并分配递增的 versionCode。重复准备会产生新编号，保留上一份候选包。准备完成后，工作目录继续使用 beta 渠道。

归档位于 dist/candidates/编号/。public 下仅放 APK、源码 ZIP、版本表、中英文说明、可选封面与校验文件。设备版本快照、混淆映射和本地验收记录保存在 public 外，不能上传。不要直接从工作目录打包源码。

## 装机验收

~~~powershell
py -3 -B tools/release.py install 编号
~~~

安装前重新核对签名、版本、清单、原生库、适配作用域和禁用组件。安装后读取手机的 base.apk 并核对 SHA-256。哈希一致只说明装入了指定文件。界面与性能由用户另行验收。若需修改，重新准备和安装新候选包。

## 明确批准后才发布

需要 Git、已认证的 GitHub CLI 和目标仓库的推送权限。仅在用户确认该正式候选包可以发布后执行下列命令。

~~~powershell
py -3 -B tools/release.py publish 编号 --accepted-sha256 已验收APK的完整SHA256
~~~

发布命令检查正式渠道、安装记录、全部文件校验值和用户验收的哈希。使用独立检出目录，将同一份源码同步到 big-dictator/LiquidTab 的默认分支并创建版本标签。上传已验收的原包与附件到草稿，检查远端文件和双语说明后公开。此步骤不重新编译或签名。冲突时停止，不强制覆盖远端。若上传中断，先核对已推送的源码、标签和草稿，使用同一候选包恢复。

发布成功后更新本地已发布版本记录，默认进入下一补丁版本的 beta。需要回退时保留原归档，按新的递增编号重新准备并验收修复包。
