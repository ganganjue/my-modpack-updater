# Updatepack

面向整合包作者的**自更新模组**：玩家在游戏内就能检查并下载整合包里的模组更新，重启后由早期服务自动完成替换。

- Minecraft **1.21.1** / NeoForge **21.1.267**（仅客户端）
- mod id `updatepack`
- 语言：简体中文 / English

## 两个 jar，缺一不可

| 文件 | 作用 |
| --- | --- |
| `updatepack-<version>.jar` | 客户端界面：拉取清单、比较版本、下载与校验 |
| `updatepack-earlyservice-<version>.jar` | FancyModLoader 早期服务（SPI），在模组加载前把上次下载的更新应用进 `mods/` |

两个都要放进 `mods/`。

`earlyservice` **不是模组**：它没有 `neoforge.mods.toml`，而是通过 `META-INF/services` 被 FancyModLoader 在启动早期加载。也正因如此，**不要把它写进 `manifest.json`** —— 它是“应用更新的那只手”，不能把自己当更新目标（否则会陷入“要更新它得先有它”的死循环）。

## 功能

- **启动时检查一次**：主菜单「整合包更新」按钮下方直接显示结果 —— 发现 N 个模组更新 / 已下载 N 个，重启游戏生效 / 正在后台下载 / 所有模组已是最新 / 检查失败
- **清单缓存**：结果写入 `updatepack-manifest-cache.json`，界面秒开；只有点「刷新」才会重新请求
- **本地版本识别**：读 `mods/*.jar` 里的 `META-INF/neoforge.mods.toml`，优先按 `modId` 匹配，清单没写 `modId` 时退回按文件名匹配
- **版本比较**：`1.10.0 > 1.9.0`、`1.0.0-rc1 < 1.0.0`、`1.0.0 == 1.0`，忽略 `+build` 元数据
- **多连接下载**：单个文件 ≥ 512 KB 时拆成最多 4 个 HTTP Range 分块并行拉取，最多 3 个文件同时下载；服务器不支持 Range 或任一分片出错会自动回退单连接
- **进度与速度**：每行显示进度条 + `下载中 42% · 1.2 MB/s`；**关掉界面不会中断下载**，直到游戏退出
- **镜像测速**：自动测直连与 3 个 GitHub 镜像（`ghfast.top` / `gh-proxy.com` / `hub.gitmirror.com`）的延迟，用最快的那个下载；也可手动点「测速」
- **完整性校验**：每个文件下载后比对 SHA-256，不一致直接判失败，不会安装
- **安全落盘**：下载进 `modpack-update-staging/` 并写入 `update-plan.json`；下次启动由早期服务替换到 `mods/`，旧文件备份到 `modpack-update-backup/`

## 玩家怎么用

1. 把两个 jar 放进 `.minecraft/mods/`
2. 启动游戏，主菜单出现「整合包更新」按钮，按钮下方会提示是否有更新
3. 有更新时点进去 → 单行「更新」或「全部更新」
4. 下载完成后退出游戏再启动，更新即生效（界面里会显示“需要重启游戏才能生效”）

## 发布一次更新（作者）

1. **上传 jar**：把新 jar 传到 GitHub Release。文件名必须与清单里的 `fileName` **完全一致**。

   > 跨版本不要改文件名。若同一 modId 换了文件名，旧 jar 不会被替换掉，`mods/` 里会出现两个同 id 的模组，游戏会因 “Found duplicate mods” 直接启动失败。

2. **算哈希**：

   ```bash
   sha256sum mymod-1.2.0.jar                    # Linux / macOS
   certutil -hashfile mymod-1.2.0.jar SHA256    # Windows
   ```

3. **写 `manifest.json`**，作为 asset 一起上传；asset 名必须正好是 `manifest.json`（模组会在 Release 的 assets 里按这个名字找）：

   ```json
   {
     "modpackVersion": "1.2.0",
     "mods": [
       {
         "fileName": "create-6.0.6.jar",
         "modId": "create",
         "remoteVersion": "6.0.6",
         "downloadUrl": "https://github.com/ganganjue/Updatepack/releases/download/v1.2.0/create-6.0.6.jar",
         "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
       }
     ]
   }
   ```

   | 字段 | 必填 | 说明 |
   | --- | --- | --- |
   | `modpackVersion` | 否 | 整合包版本号，仅作标识 |
   | `fileName` | 是 | 落地到 `mods/` 的文件名，不能含路径分隔符 |
   | `modId` | 建议 | 模组的注册 id，用于精确匹配本地版本；缺失时退回按文件名匹配 |
   | `remoteVersion` | 是 | 新版本号 |
   | `downloadUrl` | 是 | Release asset 的直链 |
   | `sha256` | 是 | 该 jar 的 SHA-256（64 位十六进制，大小写不敏感） |

   仓库根目录的 `manifest.sample.json` 可直接照抄格式。

4. **配置仓库**：`src/main/java/com/example/updatepack/client/UpdateCheck.java` 顶部的 `OWNER` / `REPO`（当前默认 `ganganjue` / `Updatepack`）。

## 游戏目录里的数据文件

| 路径 | 说明 |
| --- | --- |
| `updatepack-manifest-cache.json` | 上次成功抓到的清单 + 时间戳（换仓库后自动失效） |
| `modpack-update-staging/` | 已下载待应用的 jar，应用后清空并删除目录 |
| `modpack-update-backup/` | 被替换掉的旧 jar，可手工回滚 |
| `update-plan.json` | 待应用的替换计划，早期服务读完即删 |

## 从旧版本升级

本项目早期使用的 mod id 是 `modpackupdater`。如果 `mods/` 里还留着 `modpackupdater-*.jar`，**请手动删除**，否则新旧两个模组会同时加载。

## 构建

```bash
./gradlew build        # 需要 JDK 21；产物在 build/libs 与 earlyservice/build/libs
```

推送到 `main` 会触发 GitHub Actions，产出两个 artifact：`updatepack-jar`、`updatepack-earlyservice-jar`。

## 已知限制

- 清单只从 `api.github.com` 拉取，镜像不代理 GitHub API；断网时只能用缓存
- `earlyservice` 不能自我更新，只能随版本手动分发
- 更新一律在下次启动生效，必须重启
- 下载中途退出游戏，未完成的 `*.tmp` 会留在 staging，下次重新下载

## 许可

All Rights Reserved（见 `gradle.properties` 的 `mod_license`）。
