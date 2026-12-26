# 发布流程与安全门禁（Release Process）

发版前，把候选版本、提交 SHA、测试链接、真机记录、沉淀起止时间及 P0/P1 状态写在发版 PR 或对应发布说明里。**推标签就是发版**：标签一推，CI 全部通过后自动签名发布，不需要再点批准，所以没核对完不要推。

## 1. 分级沉淀期

| 级别 | 典型变更 | 最低沉淀要求 |
| --- | --- | --- |
| 高风险 | 公网 MCP / OAuth 2.1 / 通道代理、强确认与权限表、Gate / Shizuku / Root、请求签名与认证 | 至少 2 个 beta，且至少 7 天实测无 P0/P1 回归后才能发正式版 |
| 常规 | 新增命令、界面交互、识别/手势优化 | 至少 1 个 beta，且至少 3 天验证后才能发正式版 |
| 紧急安全热修 | 针对已确认漏洞的最小范围修复 | 维护者可缩短沉淀期，不得跳过 CI 和模拟器安全矩阵；记录例外理由 |

公网 MCP 默认关闭，版本更新自动重置。真机回归核对远程发起配对后手机弹出确认卡（显示配对码与来源地址），须锁屏生物识别/PIN 验证；另测严格配对窗口及连续 24 小时无已认证请求自动关闭。

## 2. 候选版本检查清单

1. 更新 `app/build.gradle.kts` 的 `versionCode`（按 [ADR-011](decisions/ADR-011-local-queries-private-queries-and-version-codes.md)：2.1.0 从 110 起，96–98 已被本地 alpha 用过不再复用，99 已由 2.0.5 使用，100–109 留给后续 2.0.x 热修）、`versionName`、`integrations/operit/manifest.json` 的 `version`（与 `versionName` 一致，`release-tag.yml` 会查）和 `Changes.kt` 顶部的中英 `Release` 条目。运行 `AVS_REGEN=1 ./gradlew --no-daemon :app:testDebugUnitTest`（构建机用 `./build.sh regen`）。确认 `README.md`、`README.zh-CN.md`、`README.ja.md`、`README.es.md`、`API.md`、`docs/REFERENCE.md` 和 `integrations/operit/dist/packages/agent_vscreen.js` 已同步，二次运行不产生额外 diff，且 `python3 tools/ci/check_aoci_coverage.py` 通过。更新中英 `docs/CHANGELOG*.md` 和非空的 `docs/release-notes/v<version>.md`。
2. 核对候选提交 CI：`android` 的单元测试、regen、AOCI 覆盖率、ABI、debug hook 和 OCR 资产检查，`operit` 打包以及 `secrets` 全历史扫描都须通过。模拟器矩阵含 `agent-e2e`、`root-e2e`、`shizuku`、`gate`、`confirm-attack`、`public-local` 和 `eval`，每个模拟器任务失败时换新模拟器自动重试一次（`eval` 除外），重试才通过的会留警告注解。只改文档（`docs/**`、`app/`/`torture/` 以外的 `*.md`、`LICENSE`）的 PR 和推送跳过模拟器矩阵（`tools/ci/changes.py`）。推 `v*` 标签时，CI 先等同一提交在 main 上的 push 运行结束：CI 通过且留有未签名 release APK、Device 矩阵覆盖了这份代码（同一提交，或之后只改了文档的祖先提交）就直接复用，只做签名发布；否则为该标签提交再跑整套构建和矩阵（`tools/ci/release_reuse.py`）。
3. 在真机按 [TASKS.md](TASKS.md) 验受影响功能和基础任务，记下版本、设备、日期及通过/失败情况。有 P0/P1、缺测试证据或沉淀期不足时，不批准正式版。
4. 核对以上证据后推 `v<version>`，预发布用带 `-` 后缀的标签。CI 通过后自动签名发布。发布后对照官方证书与 `SHA256SUMS.txt`，确认 APK 和 Operit ToolPkg 都挂在对应 Release 上。

## 3. GitHub Environment：`release`

在 **Settings → Environments → release**：

- **Required reviewers**：不勾选（发版不需要手动批准）。环境的作用是把签名密钥只交给打了 `v*` 标签的 `release` Job。
- **Deployment branches and tags**：选 *Selected branches and tags*，只添加 **Tag** 规则 `v*`，不添加 Branch 规则。
- **Environment secrets**：设置 `AVS_KEYSTORE_BASE64`、`AVS_KEYSTORE_PASSWORD`、`AVS_KEY_ALIAS`、`AVS_KEY_PASSWORD`，再删除普通 Repository secrets 中同名的四项。GitHub 不返回已保存的值，迁移必须使用维护者保管的原始 keystore 和配套凭据；不要把它们写进仓库、PR、日志或临时构建产物。

`android` 用 `-PavsUnsignedRelease=true` 产出未签名 APK，不读取签名密钥。`release` 必须等 `operit`、`secrets` 通过，并且要么复用同一提交在 main 上已通过的 CI 与模拟器矩阵（`plan`），要么同标签的 `android` 和模拟器矩阵（`release-device`）通过。签名 Job 不 checkout、不执行仓库脚本，也不运行 Gradle / Go / pip / Node；只下载 APK（该次 run 的，或复用时同一提交 main push CI run 的）、ToolPkg 和说明文件，拒绝已签名输入，用 Runner 预装的 `zipalign`（16 KB 对齐）/ `apksigner` 签名，并核对证书 SHA-256 `56b14824549e698017eba907cbc3347ee3a4ba30907efbd6068ea51ff4495756`。随后生成校验清单并创建 GitHub Release，不覆盖已有发布资产。

已发版本不会因这套流程被重打或改写。不要用旧提交的标签验证迁移；旧发布工作流不认识 Environment，应从新提交打后续发布标签。
