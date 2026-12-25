# 开发、真机验证与发布

## 目录布局

- 根目录保留两分支共用 README、许可证、开发约定和 Gradle 入口；多语言 README 在 `docs/readme/`，数据结构与开发说明在 `docs/`。
- `app/src/main/java/com/zsz/studyassistant/` 保留应用与主状态入口。`data/` 按 `ai`、`backup`、`capture`、`conversation`、`database`、`notebook`、`review`、`tags`、`update`、`storage`、`diagnostics`、`notifications` 归类。
- `ui/` 按 `capture`、`conversation`、`notebook`、`settings`、`appearance`、`components`、`navigation`、`localization`、`home` 归类；统一路由入口仍为 `ui/AppNav.kt`。
- 这些源码子目录仅用于按功能定位文件，Kotlin 包名仍为原来的 `com.zsz.studyassistant.data` / `.ui`，不改变类名、数据库标识、组件注册或序列化身份。`test`、`androidTest`、`integration` 中的相关用例与夹具按相同功能归类，测试类名和调用方式不变。
- `app/schemas/` 保存 Room 结构 JSON；`app/src/main/assets/` 保存运行时离线资源；`app/src/main/res/` 保持 Android 标准资源目录，不混入开发文档。
- `tools/` 保留现有本地检查、发布、签名和可选设备诊断入口，`tools/tests/` 为按需工具用例。`verification.py` 中的历史路径规则只用于旧发布证据读取，不随当前目录改写。
- `.local-notes/` 保存不入库的本机记录及退役文件归档，`history_apk/` 保存已下载核验的发布包。构建缓存、签名配置和用户数据不参与源码目录整理。

`MainViewModel` 负责页面状态与会话业务协调；`data/review/StudyStatistics` 从轻量投影一次汇总统计，按自然日边界分桶；`data/conversation/ConversationDraftPersistence` 负责草稿调度和磁盘访问，`ui/capture/CaptureFlowController` 管理拍摄框选状态、检测任务及恢复检查点。控制器沿用 ViewModel 生命周期和既有界面入口，框选恢复不会自动请求解题；完整内容保存的冲突与恢复逻辑继续由 `PendingSaveRepository` 负责。

会话保存与恢复由 `data/conversation/ConversationPersistence` 统一协调历史和错题本写入、失败重试及已完成草稿的落盘确认，继续共用写入锁和原有日志。生成完成的快照在任何后续挂起前入队，后来的编辑不会被旧完成回调覆盖。`ConversationGeneration` 管理流式请求的准备、接收节流、完成/中断和通知收尾；旧请求只能结算自身用量与服务，不修改新会话。`ConversationLoader` 读取会话及图片，`PreparedConversation` 在主线程一次性应用已读内容；错题本、历史和草稿共享 `ConversationOpenRequests` 的打开顺序，读取失败保留当前内容。

问答的可选图片上传、发送、响应头和首段有效进度共用 55 秒时限。独立显示进度的文档解析在这个计时之前。开始生成后，连续 120 秒没有正文、思考或工具进度时会中断等待，单独的心跳不会延长时限。收到结束状态后，客户端最多再等待 2 秒接收用量等尾部数据。默认网络变化和手动「继续生成」会清理空闲连接。只有传输层确认连接已失败且未开始发送请求头时才自动重试一次。调试构建的 `AiTransport` 日志仅记录耗时和连接是否复用。问答 JSON 发送前检查 48 MiB 上限，超限时可在满足条件的会话里仅携带原题和本轮的附图重试，旧附图仍保留在会话中。

备份目录摘要使用挂起接口，在 IO 调度器扫描；调用方取消会传递到扫描检查点，不能吞掉取消并记录为备份失败。设置页仅复用同次读取所得摘要，并校验目录与配置世代，避免显示旧目录结果。系统 Provider 的同步 IO 不保证可即时打断。

## 日常开发

应用公告与不稳定版本提示通过 `config/app-notices.json` 维护，初始为空；版本范围、时间编号、多语言及撤回规则见 [公告维护说明](app-notices.md)。前台每15分钟刷新，读取同时复用现有更新检查机会，不增加后台任务或 CI 门禁。

设置首页为 AI 与解题、外观与语言、通知与后台、备份与数据、应用更新、关于与反馈六个入口。AI 回答语言和界面语言各归其对应页面；附件存储独立于备份，清空数据位于备份与数据首页，原始崩溃日志管理折叠于精简报告下方。旧设置路由保留用于恢复兼容；错题本的标签整理快捷入口使用独立导航节点，返回错题本。设置首页按通用、个性化分组，备份与数据独立分组，应用更新与关于与反馈同组显示。更新历史默认显示当前正式版本系列；Beta 另显示本轮开发记录，更早历史仅在展开后排版。

构建环境固定为 JDK 25、Gradle wrapper 9.9.4、AGP 9.5.3、Kotlin 2.4.21；本地使用 `tools/codex-env.ps1`，CI 使用 Temurin 25。Android Studio 的 Gradle JDK 也应选择 JDK 25。Gradle 分发使用官方地址及 SHA256 校验，无需安装全局 Gradle。

项目使用 Android SDK Platform 37.1 编译。通过 Android Studio 的 SDK Manager 安装，或执行 `sdkmanager "platforms;android-37.1"`。CI 安装相同的编译平台。

AGP 9 使用内置 Kotlin，Compose/serialization 编译器插件与 Kotlin 同版本；Room 3.0.3 使用 KSP 2.3.16 生成 Kotlin DAO，通过 AndroidSQLiteDriver 使用系统 SQLite，不改变数据库格式。少量分段读取和备份 SQL 使用官方 room3-sqlite-wrapper 兼容接口；写操作仍在 Room 的 withWriteTransaction 内执行。Java/Kotlin 字节码目标仍为 17，主线 minSdk 36、兼容版 minSdk 28（分发上限35），compileSdk 37.1 / targetSdk 37、Build Tools 36.0.0。构建、签名和 APK 身份检查统一读取版本目录的 `androidBuildTools`，不自动选择本机最高版本。

Room 结构快照由正常 KSP 编译导出至 `app/schemas/com.zsz.studyassistant.data.AppDatabase/<数据库版本>.json`，随源码提交，从 DB v10 开始保留（当前 DB v11）。各构建变体共用相同结构；目录不加入应用资源，不打入正式 APK。以后变更表结构时新增对应版本快照并保留旧文件，不手工编造历史版本；无需为导出单独增加测试或 CI 门禁。

Release APK 显式压缩 DEX（`packaging.dex.useLegacyPackaging`），降低完整包下载量；R8、原生库 ABI/对齐和公式字体保持原配置。代价是安装时解压及额外的安装存储占用，不能把下载体积减少等同于运行内存减少。首次切换压缩方式可能降低与旧包的差分收益，仍按实际补丁大小选择差分或完整包。

流式对话渲染复用未变更的 DOM 子树，并以 2 MiB / 128 项上限缓存公式与图形的 HTML。Markdown 结构改变时仍以完整解析结果校正节点，避免增量追加破坏表格、代码块或未完成公式。PDF 表格只重复明确的表头，超高行按完整文字/公式行分片，每个单元格每页绘制一段边框；这些运行时优化不增加默认测试或发布门禁。

交互会话图片由每个 WebView 独立的 `ConversationImageStore` 提供短地址，原件按需流式读取，点击放大也只传地址。普通文件、网络地址仍被 WebView 拦截；退出或重建后释放地址映射。数据库、备份与独立导出继续保留原图片格式。`SolveSessionState` 集中管理当前会话显示与图片引用，生成任务由 `ConversationGeneration` 管理流接收、节流、归属检查及通知清理，`ConversationPersistence` 管理冻结快照写入与恢复；ViewModel 应用业务结果。

更新断点下载由执行中的 WorkManager 任务维护前台进度，网络等待／重试退避期间仅留普通通知；完成胶囊最多显示两分钟，点击进入或安装后移除。历史 DownloadManager 任务仍沿用旧监控以兼容升级中的下载。通知卡片使用 SA 大图标，胶囊保留语义线条小图标，最终位置由系统决定。

解题及同类题在后台成功完成后，停止运行中的前台服务并保留普通“思考已完成”通知，使用气泡对勾线条图标；不设自动过期时间。点击该通知或解题/同类题页面恢复到前台时清除，回到其他页面不清除。取消、失败和被替换的请求不发布完成通知，前台完成也不额外提醒。

主导航按当前窗口可用宽高选择底栏或侧栏，内容保留同一组合位置；短横屏相机将拍摄操作移到侧边，普通手机竖屏保持现有布局。

当前使用 Compose BOM 2026.12.00、Activity Compose 1.13.1、Core KTX 1.20.0、Lifecycle 2.11.1、Navigation Compose 2.10.2、CameraX 1.7.0、Retrofit 3.0.0、OkHttp 5.5.1、kotlinx.serialization 1.13.0、WorkManager 2.12.0（备份与6小时周期更新通知）。离线 KaTeX 0.19.1 的来源与打包说明见 [third-party-assets.md](third-party-assets.md)。版本声明以 `gradle/libs.versions.toml` 为准。

GitHub Actions 直接使用官方 Google Maven、Maven Central 与 Gradle Plugin Portal；国内本地开发保留原镜像优先配置。定向 JVM 的实际任务为 `testModernIntegrationUnitTest`（AGP 9 对应 `testBuildType = integration`），仍由 `-TestClass` 显式选择，不启动设备。

默认在 Develop 开发（独立功能分支需按当次安排） → 本地最小必要检查 → 必要时 Beta 真机/ADB → 相关修正与补验 → 规范合并 main → 一次 CI 构建 → 本地签名、Release、下载校验。

每次先说明具体风险及最小验证范围。不要给每项功能增加新测试、流程或门禁；没有必要就不测。保留对可靠性的要求，但不以全套测试替代判断。同输入结果复用；改动只补相关部分。失败不扩大范围、不默认重跑、不改断言求绿色。测试失败、应用错误、环境问题和未确定原因分别报告。

## 本地入口

```powershell
# 默认仅diff/staged diff/敏感内容扫描；不会加载Android环境
./tools/check-project.ps1
# 先查看范围，不执行
./tools/check-project.ps1 -Plan
# 仅确有必要时选择其中一种；单测本身包含所需编译
./tools/check-project.ps1 -Compile
./tools/check-project.ps1 -TestClass 'com.zsz.studyassistant.data.UpdateCompatibilityTest'
```

无 Full 模式、无自动选全套。已有JVM方法按需调用；不要在本地跑后又在CI跑。Gradle沿用自身增量结果，日志留`.local-notes/verification/local`，不新建跨环境证据状态机。

验证选择：纯文案/布局通常差异检查及必要人工查看；纯计算或版本/解析等高风险逻辑选相关JVM方法；数据库/备份变动选相关数据回归或SQLite专项，不每次调用全部数据测试。工具变动只运行相关离线工具用例，不触发应用测试。现有app/src/test、androidTest是可选诊断资料，不是发布必跑清单。

## 真机与Beta

相机缩放、厂商通知胶囊、触摸振动、返回动画、后台行为优先用户真机。开发者提供安装包、构建/源码身份、3—5条操作和预期结果；用户反馈后再定位，避免自行搭建长UI自动化。

Beta可从开发分支本地按需构建一次：`./gradlew.bat assembleModernRelease --console=plain`，再用现有`tools/sign-release.ps1 -InApk app/build/outputs/apk/modern/release/app-modern-release-unsigned.apk`签名。这只生成可交付测试包，不自动发GitHub Release、不安装手机。版本号/versionCode、渠道与分发方式按当次安排：覆盖安装要原证书，正式后继versionCode不得低于已交付Beta；公开测试版须明确标prerelease且不得latest。公开Beta发布若需离开main的独立路径，应当次明确安排，不能悄悄合并实验分支。

后续公开 Beta 按目标正式版依次编号，例如 `X.Y.Z_beta1`、`X.Y.Z_beta2`。每轮使用独立标签和递增的 versionCode，正式版使用无后缀的 `X.Y.Z` 及更高的 versionCode。APK 的 versionName、文件名和 Git 标签均保留完整编号；应用内显示和跳过也区分各轮。更新清单继续写数值基础版本和 beta 渠道，兼容旧客户端。历史 `_beta` 包和标签继续可读。

用户明确要求从 Develop 公开 Beta 时，在已推送的干净 Develop 执行 `./tools/release.ps1 start --version X.Y.Z_beta1 --channel beta`，随后按同一 run 执行 status/publish。该 Release 标为 prerelease 并保持现有 latest。已发布的正式标签固定在原提交。历史同版本附件替换仅用于用户明确安排的例外，通过 `start --replace`、`status`、`replace --run` 核对来源与下载摘要，并保留原标签和渠道。

用户允许后使用指定设备的有线/无线ADB；配对/连接参数由用户实际设备提供。不自动选择USB手机。定位只取相关日志、进程/通知状态；不清数据、不卸载、不导出真实题库、Key或全量日志。手机反馈是该包该设备的证据，不夸大到全部机型。Beta之后修改相关代码，需要相关补验；纯打包签名不重跑行为测试。

## 可选模拟器诊断

模拟器不参与默认本地/在线/发布流程。确需可重复的Android系统边界验证且真机不合适时，说明理由并选最少类/方法：

```powershell
./tools/run-android-tests.ps1 -Serial emulator-5554 -TestClass '完整类名#方法名' -UseExistingApks
```

必须指定已确认的模拟器；测试只用隔离包和合成数据。不因新增功能或未知文件自动全量；`-All`仅用户明确要求的专项。失败后复用成功构件，定位失败方法，不重新执行不相关用例。

## 合并与构建

应用内版本记录分别位于 `app/src/distributions/{main,compat}/assets/changelog/{zh,en,ja,ko}.txt`（UTF-8）。发版时在各文件顶部添加新版本块，并与旧记录留一行空行。繁体中文在读取简体记录时转换。

本地必要验证/用户反馈完成后再合并main。提交含feat:/fix:/build:/ci:等前缀；合并冲突改变运行代码时只验证受影响部分。

```powershell
git switch main
git merge --no-ff Develop -m 'feat: describe the completed change'
git push origin main
./tools/release.ps1 start --version VERSION
./tools/release.ps1 status --version VERSION --run RUN_ID
./tools/release.ps1 publish --run RUN_ID
```

也可快进到已有规范提交。正式版 start 只接受已推送的干净 main；显式 `--channel beta` 也接受已推送的干净 Develop，不执行测试或隐式合并。GitHub Actions仅手动触发、一个build job；Develop 可在用户要求时构建一次 development-build，成功后规范合并 main，合并不自动重跑。正式发布候选仍只能由 main 生成：核对请求SHA/main与敏感文件 → JDK/Gradle → assembleModernRelease → APK身份与摘要 → 上传候选。无Windows工具job、JVM/SQLite/设备job、预门禁、晋级等待或最终测试gate。push/PR/tag不重复触发，标题使用版本与用途。构建失败先定位，不盲派发第二轮。

schema3候选清单记录包名、版本、minSdk/targetSdk、commit、构建时间、SHA、签名后保持的代码资源摘要与预期证书，不含JVM/设备通过结论。旧schema1/2仅保留历史读取兼容；不要求为新版本下载旧测试证据，不对新流程回退全量。

### R8 映射归档

在 GitHub 仓库的 Settings → Secrets and variables → Actions → Variables 配置 `SA_MAPPING_RECIPIENT_CERT`，内容是一张专用于诊断归档的 RSA 公共 PEM 证书。对应私钥由维护者留在本机，独立于 APK 签名。未配置时，CI 提示并继续构建。

配置后，CI 从当前变体的 `outputs/mapping/<变体>Release/mapping.txt` 读取 R8 映射，用 OpenSSL CMS 加密，并在候选清单中记录加密文件和原始内容的 SHA-256。Actions 产物中只带加密文件。发布工具校验后将它和包含 Git 提交、运行编号及签名 APK 摘要的 `identity.json` 一起归档到 `history_apk/mappings/<APK 名去扩展名>-<运行编号>/`。GitHub Release 的附件布局保持原样。

排查崩溃时，用报告中的发行线、版本及构建时间找到对应目录。在该目录用 `openssl cms -decrypt -binary -inform DER -in mapping.txt.cms -recip <公开证书路径> -inkey <本机私钥路径> -out mapping.txt` 解密。核对 `mappingPlainSha256` 后再把 `mapping.txt` 交给 R8 Retrace。

## 签名与发布底线

只使用原自有证书/lineage；CI不读取签名材料。候选必须非debuggable且未签名，运行成功、对应发布分支与本地源码吻合；签名后重新核对身份、原证书及代码资源摘要。发布保留不可变tag、正式/beta渠道与最低系统要求、versionCode、更新清单、最终公开附件真实下载SHA和history_apk归档。普通发版start→status→publish，verify只是按需诊断，不固定多执行一次。签名、发布、归档不触发测试。

同版本替换仍须用户明确安排，使用start --replace与replace --run，保留原标签；不默认替换既有Release。历史精确来源检查仅用于此类替换和历史恢复，不作为每次新版本前置。

普通正式更新仍是默认值。只有用户明确指定强制更新时，才在首次 `start` 加 `--mandatory`；该选项只允许 stable，写入更新清单的 JSON 布尔 `mandatory: true`，并将新主线最终 APK 命名为 `SA-ENF-<版本>-<构建时间>.apk`（普通版为 `SA-<版本>-<构建时间>.apk`，v0.7.5 起使用；历史包名保留），不改 applicationId、versionName 或签名字节。Release 最后一条在最低系统要求与正式版属性之后追加“本次更新极其重要，是强制更新”。决定保存在本地发布状态中；恢复同一 run 时沿用，不能给既有发布状态补改强制属性。旧清单缺省为普通更新，Beta 不强制。

需要差分包时，在首次 `start` 显式指定 `--delta-base history_apk/StudyAssistant-<版本>-<构建时间>.apk`。脚本核对旁边的 `<APK文件名去扩展名>-update-manifest.json` 与原始完整签名 APK 的 SHA256、尺寸和正式渠道，并固定这份基线；最终候选原证书签名后生成 `.gdiff.gz`。格式采用 [GDIFF v4](https://www.w3.org/TR/NOTE-gdiff-19970901) 的复制/字面数据命令再 gzip 压缩，客户端不需要 native ABI 库。发布前本地重建并逐字节核对最终 APK；保持原始签名字节，不重新签名。差分不小于完整包时停止该步骤，不发布无收益的差分。

旧格式编码器保留原 32 字节匹配及改进的 16/32 字节匹配，用于历史冻结补丁恢复；新格式比较虚拟流的 16/32 字节匹配，按实际 gzip 后大小选最小结果。改进匹配保留重复块的首尾候选与上次复制位置，补回对齐点之前的相同字节，并使用客户端已支持的短 GDIFF 指令；新索引最多约 50 万个采样点，不并行累积索引。通常每个基准增加数秒本地生成时间，不增加 CI 或设备测试。恢复已有发布时按冻结 SHA/尺寸寻找原始编码结果，不以更小的新补丁替换旧资产；旧编码器保留。DEX 压缩可减少完整 APK，但不保证差分同比缩小。

新增 APK-aware 格式 `apk-gdiff1-gzip`：只对可精确重压缩的 DEX 压缩数据段解压后生成 GDIFF，其余 ZIP 头、资源、中央目录和签名字节原样保留。客户端用 Android 自带 Inflater/Deflater 流式还原，无新增 native 库；最终仍校验完整 APK 的 SHA、大小与原签名。设备压缩器输出不同或符合回退条件的校验失败时回退完整包；空间不足保留进度等待恢复，取消则清理任务临时文件，包括进程中断后留下的文件。

新格式 gzip 内容为 `SAZ1`、4 字节大端 JSON 长度、UTF-8 JSON 和原始 GDIFF4 流。JSON 含 `baseSize` / `targetSize`、`baseRanges` / `targetRanges`；范围采用原 APK 的 `offset` / `compressedSize` / `rawSize`，目标附 `level`。头部最多 64 KiB、每侧最多 16 段、每段原始数据最多 64 MiB、虚拟流最多 256 MiB。合成使用私有临时文件和 64 KiB 缓冲，不抽取 ZIP 路径；事先检查虚拟基准、虚拟目标和最终 APK 所需空间。

从 v0.7.2.5 之后的新发布开始，每个基准只生成 `apk-gdiff1-gzip` 差分，命名为 `<目标APK文件名去扩展名>-from-<基准versionCode>.gdiff.gz`，不再带 `zip`、不额外生成旧格式。格式由清单的 `format` 字段识别。清单最多 8 项；指定基准无法生成有收益的新格式补丁时停止并说明，不悄悄换成旧格式或遗漏基准。较老的客户端忽略不支持的格式并下载完整包。

历史公开附件、标签与冻结的发布状态保持不变；恢复旧发布仍按冻结身份、格式和原文件名精确还原，包括带 `-zip-` 的旧文件名。客户端继续读取历史两种格式及混合链，后续发布只提供新格式不等于删除历史读取能力。

更新清单的可选 `deltas` 数组记录 `format`（`gdiff4-gzip` 或 `apk-gdiff1-gzip`）、`baseSha256`、`baseSize`、`baseVersionCode`、`patchName`、`patchSha256`、`patchSize`；最终结果沿用顶层 `apkSha256` / `apkSize`，下载地址由同 Release 的完整包地址与安全的补丁文件名派生。可重复传入 `--delta-base`，为不同 versionCode 的指定基准生成直达目标的差分；每个 versionCode 只接收一个精确构建，全部基准在首次 start 时固定。新客户端仅在已安装 APK 的原始 SHA256 和尺寸完全匹配时尝试差分；失败后回退完整包，用户取消则停止。旧客户端继续使用完整 APK。完整包、清单和差分一起上传，并分别真实下载 SHA 核验和归档到 `history_apk`；恢复发布复用已验证差分，不变更基线或既有资产。

明确使用 `start --replace` 同版本替换时，差分基准可选择原构建，允许 `versionCode` 相同；普通新版本仍要求基准 `versionCode` 更低，禁止降级或生成相同字节的补丁。应用按安装包 SHA 和构建时间区分同版本的新构建，版本号不变不会绕过差分及完整包的校验。

## 网络与隐私

源码/分支用Git；状态/日志/Release优先GitHub连接器，能力不足用gh/API。网络失败先检查远端是否已成功；必要时仅一次进程级HTTP/1.1重试，不修改全局代理、不强推。测试/签名/发布状态均存.local-notes；真实题库、Key、签名材料、手机日志不得提交或上传CI。普通状态查询不高频轮询。

## 流程维护边界

开发中不自行扩大必跑测试范围。新增测试/流程必须有具体风险与收益，优先已有短用例或真机步骤；不重复覆盖，不维护为了维持复杂流程而新增的整套协议。退役自动规划和工具测试已在.local-notes/retired-files/20261030-test-flow本地归档。只保留与当前发布/本地入口直接相关的小型工具回归，按需本地运行，CI不调用。

JDK 25 的原生访问警告可能写入 stderr。本地 PowerShell 签名脚本按 apksigner 的退出码判断成功，同时保留证书、v3 与内容摘要验证，不把警告误当作签名失败。只修改文档或本地签名脚本时不重建已经核验的应用候选包。

四段正式版的默认差分覆盖上一补丁版和三段基准版；首次补丁重合时只构建一份。每个基准均使用该版本当前公开且已归档的精确签名APK，不能只凭versionCode匹配。客户端优先直补，其次按总字节数寻找最小链；链总量必须严格小于完整包。每个中间APK校验摘要/长度后用于下一步，只有最终APK执行安装校验；失败回退完整包，主动取消不回退。

PDF 导出由 `ui/conversation/ConversationPdfExport` 协调语义读取、公式资源和原生分页；同一公式在一次导出中只传递一次，后续使用资源编号。仅 APK 自带字体/CSS 缓存于进程内，不缓存用户导出内容。

`ConversationExportViewModel` 持有跨 Activity 的导出状态；完整消息和产物落在应用私有检查点目录，不塞入 SavedState Bundle。界面仅负责渲染和 SAF 选择器，保存工作由 ViewModel 协程完成。

文件选页使用 PDFBox-Android 2.0.27.0（Apache-2.0）复制 PDF 页面并保留正文文字层；Android PdfRenderer 负责预览。PDFBox 使用有限内存与本任务临时目录，选页仅移除批注/交互表单，不改原件。XLSX 使用已有 ZIP/SAX 能力本地读取，不引入完整 Office 套件，不执行公式或加载外部资源。独立的规则备份在确认后追加导入，题库备份格式不变。这些功能的定向设备用例只按需运行，不加入 CI 或日常必跑检查。

用户明确指定旧客户端基准时，可用 `--legacy-delta-base <精确APK>` 替代该基准的 `--delta-base`，与其他新格式基准并列。每个基准只选一种格式，首次 start 后冻结；默认仍全部使用新格式。v0.7.3 按用户安排，code117 使用旧格式、code122 使用新格式。

### 日常维护与差分展示

启动补图按题号分页，只读取图片及会话来源，一遍完成追加和缺失主图回填；每题独立事务，失败时保留搜题记录来源以供重试。手动数据修复仍在整体事务内复核。保存前查重分批读取完整题干，保留最佳候选后再取答案，不将列表摘要用于比较。标签合并撤销辅助库在一致事务中分块读取 JSON，主库与备份格式不变。

差分规划复用按安装时间、APK 路径/长度/修改时间失效的进程内摘要；合成前仍重新验证基准和目标文件。跨分支等不兼容下载先按任务归属撤销并清理，再清除记录；迁移自系统下载器的旧任务 ID 别名仍可恢复。链式差分显示版本路径与所有差分包总大小，直接差分显示单个文件名；下载进度区显示当前正在下载的包大小。

## 两发行线共同维护

构建变体与发布命令见 [发行线布局](distributions.md)。两种正式版均从 main 发布；兼容版用 `--distribution compat`。版本以 `config/distributions/` 为准；旧 Compatible 分支已停用并删除，历史 Release 和标签保留。默认验证 modern，必要时用 `-Distribution compat`，不重复执行。

重点新增/删除的校验与会话快照转换集中在 `ConversationBookmarks`，MainViewModel 保留忙碌状态及既有保存队列协调。`PdfSourceController` 管理解题页内查找请求与缓存生命周期；PDF 页文字使用有界 LRU 缓存，退出后释放，不缓存打开的 PDF 或图片，不改变 DB/Bak 格式。公告历史使用独立懒列表和手动刷新，正文仍只在页面内存中存在。
