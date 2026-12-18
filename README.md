# Updatepack

面向整合包作者的**自更新模组**：玩家在游戏内检查并下载整合包更新，重启后由早期服务自动完成替换。

- 版本 **1.1.0**
- Minecraft **1.21.1** / NeoForge **21.1.267**（仅客户端）
- mod id `updatepack`
- 更新来源：GitHub Release 里的 **`.mrpack`**（Modrinth 格式整合包）
- 语言：简体中文 / English

## 两个 jar，缺一不可

| 文件 | 作用 |
| --- | --- |
| `updatepack-<version>.jar` | 客户端界面：拉取 `.mrpack`、解析索引、比较与下载（模组 / 资源包 / 光影 / 配置） |
| `updatepack-earlyservice-<version>.jar` | FancyModLoader 早期服务（SPI），在模组加载前把上次下载的更新应用进 `mods/` |

两个都要放进 `mods/`。

`earlyservice` **不是模组**：它没有 `neoforge.mods.toml`，通过 `META-INF/services` 被 FancyModLoader 在启动早期加载。它只认 `update-plan.json`，不需要也不应该出现在整合包索引里。

## 工作原理

1. 加载模组时（`FMLClientSetupEvent`）先解析最新 release 的 `*.mrpack` asset 地址，用它给直连与两个 GitHub 镜像测一次速，结果记住 30 分钟；随后请求 `https://api.github.com/repos/{owner}/{repo}/releases/latest`，取第一个 `*.mrpack` asset 下载到临时文件（直接走测出来的源，界面顶部显示包的下载百分比与速度）
2. 用 `ZipInputStream` 读取包内的 `modrinth.index.json`，保留**所有** `env.client != "unsupported"` 的条目；再用 `ZipFile` 扫描包内的 `overrides/` 与 `client-overrides/`，把它们作为「随包文件」一并纳入，最后按路径分成模组 / 资源包 / 光影 / 配置四类
   - 去重优先级：`files[]` > `client-overrides/` > `overrides/`
   - 同目录同名文件，`client-overrides/` 的内容胜出
3. 与本地游戏目录逐条比对：文件不存在 → **新增**；SHA-512 不一致 → **替换**；一致 → 已是最新
4. 写入 `modpack-update-staging/<原路径>`（保留目录结构）：`files[]` 条目从 `downloads[]` 下载，`overrides` 条目直接从 `.mrpack` 解出；两者都校验 SHA-512，然后写入 `update-plan.json`
5. 下次启动，早期服务按计划替换文件：旧文件进 `modpack-update-backup/<原路径>`

`.mrpack` 里没有单个模组的版本号，所以**判断依据是文件哈希**，界面显示“新增 / 替换 + 文件大小”，不显示版本号。

### 默认排除的原版文件

整合包的 `files[]` 或 `overrides/` 里偶尔会混入游戏自己的文件。这些一律忽略，不进列表也不下载：

| 类型 | 清单 |
| --- | --- |
| 根目录文件 | `options.txt`、`optionsof.txt`、`optionsshaders.txt`、`servers.dat`、`servers.dat_old`、`usercache.json`、`usernamecache.json`、`realms_persistence.json`、`command_history.txt`、`hotbar.nbt`、`debug-profile.json`、`launcher_profiles.json`、`launcher_accounts.json` |
| 目录 | `saves/`、`logs/`、`crash-reports/`、`screenshots/`、`backups/`、`downloads/`、`.mixin.out/` |

判定只看**相对游戏目录的路径**、大小写不敏感。想强制分发这些文件，只能随整合包本体一起发，不能靠更新流程。

## 功能

- **启动时检查一次**：主菜单「整合包更新」按钮下方显示 —— 发现 N 个模组更新 / 已下载 N 个，重启游戏生效 / 正在后台下载 / 所有模组已是最新 / 检查失败
- **分类 Tab**：模组 / 资源包 / 光影 / 配置，四类都是真实数据；Tab 上显示该分类可更新条目数，「更新此分类」只作用于当前 Tab
- **配置安全**：`config/` 等配置文件的旧版本是**复制**到备份目录（不是移走），替换失败也不会丢玩家的本地设置
- **屏蔽更新**：每行可「屏蔽」，屏蔽项不下载、不计数、不参与批量；屏蔽列表存在游戏目录，随时可「恢复」
- **删除本地文件**：每行右侧的 `×` 把该文件排入 plan，下次启动移到备份目录（可回滚）
- **默认不碰原版文件**：`options.txt`、`servers.dat`、`saves/`、`logs/`、`screenshots/` 这类属于游戏或启动器的文件，即使出现在 `files[]` 或 `overrides/` 里也会被忽略，不会覆盖玩家的设置、按键与世界
- **overrides 支持**：整合包里的 `overrides/`、`client-overrides/` 不需要出现在 `files[]`，会按同样规则暂存与应用（提取时优先取 `client-overrides/`）
- **加载器检查**：读取整合包的 `dependencies.neoforge` 并与当前加载器比较，低于要求时在标题下方显示橙色提示，但**不禁用**更新
- **索引缓存**：解析结果写入 `updatepack-pack-cache.json`，界面秒开；只有点「刷新」才重新请求
- **多连接下载**：单个文件 ≥ 512 KB 时拆成最多 4 个 HTTP Range 分块并行拉取，最多 3 个文件同时下载；服务器不支持 Range 会自动回退单连接
- **总进度与分项速度**：标题下方有一条整批进度条与 `正在下载更新… 45% · 3.4 MB/s`（所有在传文件的速度之和）；每行右侧显示该文件自己的实时速度，行内进度条显示该文件的百分比；**关掉界面不会中断下载**，直到游戏退出
- **完整性校验**：每个文件下载后比对 SHA-512，不一致直接判失败，不会安装
- **镜像自动测速**：进游戏加载模组时就在后台测好，探测直连与 `gh-proxy.com`、`gh-proxy.org` 三个源（每个只请求真实 asset 的前两个字节，4 秒超时，并行），用最快的那个拉包与下载 `github.com` 上的文件；结果缓存 30 分钟，点「刷新」不会重新测。测试目标就是这次要下载的 asset URL，所以测出来的速度有参考价值；Modrinth CDN 等非 `github.com` 地址始终直连。界面没有单独按钮，测速没完成时底部显示「测速中...」，完成后显示「下载源：gh-proxy.org · 132 ms」
- **包体进度**：整合包本体下载时顶部显示「正在下载整合包… 45% · 1.2 MB/s」，不会在几 MB 的传输中长时间无反馈；超时上限 10 分钟，失败会回退直连

## 玩家怎么用

1. 把两个 jar 放进 `.minecraft/mods/`
2. 启动游戏，主菜单出现「整合包更新」按钮，按钮下方提示是否有更新
3. 有更新时点进去 → 单行「更新」，或按分类点「更新此分类」
4. 下载完成后退出游戏再启动，更新即生效（界面里会显示“需要重启游戏才能生效”）

## 配置 mrpack 下载地址

下载地址是**编译期常量**，没有独立配置文件，全项目只有一处：

`src/main/java/com/example/updatepack/client/UpdateCheck.java`

```java
public final class UpdateCheck {
    // Configure the modpack repository here before distributing the mod.
    public static final String OWNER = "ganganjue";
    public static final String REPO = "Updatepack";
```

- `OWNER`：GitHub 用户名或组织名
- `REPO`：存放 Release 的仓库名
- 运行时会请求 `https://api.github.com/repos/{OWNER}/{REPO}/releases/latest`，再从该 Release 的 assets 中取**第一个文件名以 `.mrpack` 结尾**的附件

因为常量被编译进 `updatepack-*.jar`，所以这是“改代码 → 重新构建 → 换 jar”的流程，**不是**改游戏目录里的文件。玩家手里的旧 jar 不会自己改地址。

### 三步配好

1. 打开 `UpdateCheck.java`，把 `OWNER` / `REPO` 改成你的仓库，保存。
2. 重新构建，得到 `updatepack-<ver>.jar` 与 `updatepack-earlyservice-<ver>.jar`（CI 产物名 `updatepack-jar` / `updatepack-earlyservice-jar`），替换玩家 `mods/` 里的旧 jar。
3. 在该仓库建一个 Release，把 `.mrpack` 作为 asset 上传。

### 上传 Release（任选一种）

网页：仓库 → **Releases** → **Draft a new release** → 填 tag（如 `v1.0.0`）→ 把 `pack.mrpack` 拖进 assets → **Publish release**。

命令行：

```bash
gh release create v1.0.0 ./pack.mrpack \
  --repo <OWNER>/<REPO> \
  --title "v1.0.0" \
  --notes "整合包更新"
```

> `releases/latest` 只认**已发布**的 latest release：草稿不算，标记为 Pre-release 的默认也不算。上传后一定要点 Publish。

### 怎么确认配对了

1. 进游戏，主菜单「整合包更新」按钮下方出现「发现 N 个更新」或「所有内容已是最新」→ 地址已通。
2. 日志（`.minecraft/logs/latest.log`）里搜 `Using pack asset`，应能看到：
   ```
   [..] [updatepack-pack-fetch/INFO] [updatepack/]: Using pack asset pack.mrpack
   [..] [updatepack-pack-fetch/INFO] [updatepack/]: Read pack index <versionId> with N client entr(ies)
   ```
   （方括号里是时间、线程与 logger 名，版本不同会略有差别，认后面的英文即可。）
3. 失败时按日志对照：

| 日志 / 现象 | 原因 |
|---|---|
| `GitHub release request for OWNER/REPO returned HTTP 404` | 仓库名写错，或仓库是**私有**的（未登录的 API 读不到） |
| `Latest release of OWNER/REPO has no .mrpack asset` | Release 里没有以 `.mrpack` 结尾的附件，或该 Release 还是草稿 / pre-release |
| `Could not fetch the pack index from OWNER/REPO` / `is not a valid modpack: modrinth.index.json missing` | 上传的不是 mrpack（比如把 `.zip` 改了后缀），或下载被网络中断 |
| 界面一直“检查更新失败”，但仓库看着没问题 | 客户端装的还是旧 jar（没换 `updatepack-*.jar`），或 GitHub API 被网络拦截 |
| 界面顶部停在“正在下载整合包 12%”，很久不动 | 包体较大且线路慢；新版本会显示百分比与速度，并在失败时回退直连。可确认 `%TEMP%/updatepack-*.mrpack` 是否在增大 |

> 目前不支持运行时切换地址（没有配置文件）。如果确实需要“玩家自己填地址”，那要另做功能，不是改文档能解决的。

## 发布一次更新（作者）

1. **打包 `.mrpack`**：用 Modrinth 的整合包格式（Modrinth 网页导出、`packwiz mr export`、`mrpack` 相关工具均可）。关键要求：
   - 根目录有 `modrinth.index.json`
   - `files[]` 里每个条目要有 `path`（如 `mods/create-6.0.6.jar`、`config/foo.toml`）、`hashes.sha512`、`downloads[]`
   - 需要客户端安装的条目 `env.client` 填 `required`（或省略），服务器专用填 `unsupported`（这类会被跳过）
   - 路径决定分类：`mods/`、`resourcepacks/`、`shaderpacks/` 以外的都进「配置」Tab，并按配置策略备份
   - 不想手写 `files[]` 的静态文件（配置、小资源包）可以直接放进 `overrides/`；只给客户端的放 `client-overrides/`。同一路径在两处都有时以 `client-overrides/` 为准，若 `files[]` 里已声明则忽略这两处
2. **上传到 GitHub Release**：把 `.mrpack` 作为 asset 上传。模组会取 release 里**第一个以 `.mrpack` 结尾**的 asset。文件名建议固定（如 `pack.mrpack`），方便排查。
3. **配置仓库地址**：改 `UpdateCheck.java` 的 `OWNER` / `REPO` 并重新构建，见上一节「配置 mrpack 下载地址」。

> 不再需要 `manifest.json`：旧的自定义清单方案已在本阶段移除。

## 游戏目录里的数据文件

| 路径 | 说明 |
| --- | --- |
| `updatepack-pack-cache.json` | 上次成功解析的包索引 + 时间戳（换仓库后自动失效，不保存临时包路径） |
| `updatepack-blacklist.json` | 屏蔽列表：`{ "entries": [ { "path": "mods/xxx.jar", "fileName": "…", "addedAt": 1797… } ] }` |
| `modpack-update-staging/` | 已下载待应用的文件，按包的目录结构存放（`mods/…`、`config/…`）；全部应用后连同空目录一起删除 |
| `modpack-update-backup/` | 被替换掉的旧文件，同样保留目录结构，可手工回滚 |
| `update-plan.json` | 待应用的替换计划，早期服务读完即删 |

`update-plan.json` 的单条记录：

```json
{
  "path": "config/foo.toml",
  "oldFile": "foo.toml",
  "newFile": "foo.toml",
  "kind": "CONFIG",
  "source": "OVERRIDE",
  "backupBeforeReplace": true,
  "action": "REPLACE"
}
```

- `path` 相对游戏目录，永远是 `/` 分隔，不含 `..`；早期服务会再做一次 `normalize()` + `startsWith(gamedir)` 校验
- `kind`：`MOD` / `RESOURCE_PACK` / `SHADER` / `CONFIG`
- `source`：`REMOTE`（从网上下载）或 `OVERRIDE`（从 `.mrpack` 里解出）；缺省视为 `REMOTE`
- `backupBeforeReplace`：`true` 表示先**复制**旧文件到备份再覆盖（配置类），`false` 表示先**移动**旧文件（模组 / 资源包 / 光影）
- `action`：`REPLACE`（放入暂存文件）或 `DELETE`（把本地文件移进备份目录，不需要暂存文件）；缺省视为 `REPLACE`，旧 plan 照常可用

顶层可选 `tempMrpackPath`：本次更新用到的临时 `.mrpack` 绝对路径。早期服务在全部条目应用成功后删除它；只有文件名形如 `updatepack-*.mrpack` 且确实位于系统临时目录时才会删除，避免被恶意 plan 利用。

条目对应的 staging 文件如果不存在（被手工删除、或来自更早版本遗留的旧 plan），该条目会被**丢弃**并汇总一条 warn：plan 只在文件暂存成功后才写入，文件不在就意味着永远无法应用，留着只会让 plan 和它的告警永久存在。

下载用到的临时 `.mrpack` 放在系统临时目录，关闭更新界面时删除。

## 屏蔽与删除

**屏蔽**（`屏蔽` / `恢复`）写入 `updatepack-blacklist.json`，立即生效：该行显示「已屏蔽」，不下载、不计入主菜单与 toast 的更新数、不参与「更新此分类」。匹配键是**包内路径**（`mods/xxx.jar`、`config/foo.toml`）——mrpack 的 `files[]` 没有 modId，所以如果整合包把文件改名，旧条目就匹配不上了。

**删除**（行右侧的 `×`）只是把该文件排入 `update-plan.json`（`action: DELETE`），下次启动由早期服务移到 `modpack-update-backup/<原路径>`，可手工回滚。它在游戏运行期不动 `mods/`，和更新走同一套机制。

删除**不会自动屏蔽**：如果整合包仍然列着这个文件，下一次检查它会显示为「新增」，一点就又装回来。不想要它就再点「屏蔽」。

## 从旧版本升级

- 旧方案用的是 `manifest.json` + 逐模组版本号，现在是 `.mrpack` + SHA-512，发布流程需要改用 mrpack。
- 更早的版本 mod id 是 `modpackupdater`；如果 `mods/` 里还留着 `modpackupdater-*.jar`，**请手动删除**。

## 构建

```bash
./gradlew build        # 需要 JDK 21；产物在 build/libs 与 earlyservice/build/libs
```

推送到 `main` 会触发 GitHub Actions，产出两个 artifact：`updatepack-jar`、`updatepack-earlyservice-jar`。

## 常见问题

### 更新后第一次启动报 `Missing or unsupported mandatory dependencies`，而且缺的是 Sodium

日志长这样，但 `mods/` 里确实有 Sodium 的 jar：

```
Missing or unsupported mandatory dependencies:
	Mod ID: 'sodium', Requested by: 'sodium_extra', Expected range: '[0.8.13+mc1.21.1,)', Actual version: '[MISSING]'
```

原因：Sodium 0.8.x 的 jar 是“服务包装”结构——清单里写着 `FMLModType: LIBRARY`，真正的 mod 在
`META-INF/jarjar/net.caffeinemc.sodium-neoforge-…-mod.jar`，靠它自带的 `IModFileCandidateLocator` 注册。
而 FancyModLoader 在**启动最早期**（早于本模组执行替换）就决定了哪些 jar 进入 SERVICE 层，所以这次刚被放进
`mods/` 的这类 jar 当次只会被当成普通 library，依赖自然找不到。

处理：**再启动一次**。jar 已经在 `mods/` 里了，第二次启动 FML 会在服务扫描阶段看到它，Sodium 正常注册。

新版 `earlyservice` 会在日志里直接提示哪些 jar 有这个问题：

```
[updatepack] mods/[钠] sodium-neoforge-0.8.13+mc1.21.1.jar provides a FancyModLoader startup service;
             it only takes effect from the next launch (restart once more if a dependency is reported missing)
```

同一条规律也适用于 `updatepack-earlyservice-*.jar` 本身：它必须在启动时就存在于 `mods/`，不能靠更新流程“装”进去。

### 日志里出现 `Skipping jar ... is a Fabric mod and cannot be loaded`

整合包里混入了 Fabric 版 jar（例如 `CustomSkinLoader_Universal`），NeoForge 会直接跳过它。要么换成 NeoForge 版，要么从整合包中移除。

## 已知限制

- 索引只从 `api.github.com` 读取 Release，然后从 asset 直链下载 `.mrpack`；断网时只能用缓存
- `earlyservice` 不能自我更新，只能随版本手动分发
- 更新一律在下次启动生效，必须重启；而“服务包装”型的模组（Sodium 0.8.x、本模组的 earlyservice）需要**再启动一次**，见「常见问题」
- 下载中途退出游戏，未完成的 `*.tmp` 会留在 staging，下次重新下载
- 临时 `.mrpack` 只有在更新被应用（下次启动）后才删除；如果本次会话只检查不更新，关闭界面时会直接删掉
- 配置被覆盖后只能从 `modpack-update-backup/config/…` 手工恢复；整合包作者若把玩家私人设置放进了 `files[]`，每次更新都会覆盖它

## 许可

All Rights Reserved（见 `gradle.properties` 的 `mod_license`）。
