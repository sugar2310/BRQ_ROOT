# BRQ-RootAssist · Shizuku 版（V5b3 基线）

以 **V5b3**（单链 + stability keeper，`sha 4f637f88…`）为提权基线的 Android App 工程。
把之前分散在「运行命令」App 里的四条流程收进一个界面：

| 按钮 | 实际执行（全在 Shizuku shell 侧） |
|---|---|
| 连接 / 自检 | 读 `id` / boot / relay / magiskd / Zygisk 路线 / 关键文件 |
| ① 一键提权 | `brq_v5b3.txt check && go`（已 root 自动 SKIP） |
| ② 加载 Magisk | `brq_root_magisk.txt`（幂等：已 root 跳过 go，已 live 跳过 up） |
| ③ 新刷入模块 / LSP 生效 | **独立按键**，`brq_apply.txt` → `lsp_svc_apply.txt`（可加 `lsp_apply.txt`）；按需手动点 |
| ④ 一键（①+②） | **只**串行 ①→②，带检查点；模块随 `device.sh up` 自动加载，**不跑 ③**；冷启动恢复用 |

> **为什么 ④ 不带 ③**：冷启动时 `brq_root_magisk.txt` 走的是完整 `device.sh up`
> —— `[1/7]` 重建 magiskd、`[6/7]` post-fs-data 合并 `modules_update → modules`、
> 重启 zygote 让 Zygisk 重新注入。**已装模块在这一步就生效了**，再跑一次
> `brq_apply.txt` / `lsp_svc_apply.txt` 等于白停两次框架。③ 的价值在于「Magisk
> 已经 live 之后又新刷了模块」或「LSP 模块提示系统服务未运行」时单独手动触发。

> **这次和旧版 BRQ-RootAssist 的根本区别**：旧版我写过「首次内核提权塞不进普通 App，
> LD_PRELOAD 起点要 `u:r:shell:s0`，三方 App 是 untrusted_app 域」——所以旧版只能
> 降级到剪贴板。**Shizuku 正好补上这块拼图**：它把 App 的执行后端变成 adb/无线调试
> 起的 shell 身份，于是 `go` 能直接在 App 里跑，整条链第一次真正闭环。

---

## 一、三个工程决策

**1｜不需要存储权限**
脚本和二进制不是由 App 写进 sdcard 的，而是 `Shizuku.newProcess()` 起一个
`sh -c "cat > <路径>"`，App 把 assets 字节流灌进进程 stdin。**写入由 shell 完成**，
所以 manifest 里没有 `MANAGE_EXTERNAL_STORAGE`，Android 12 的分区存储限制绕开了。

**2｜stop zygote 杀 App，但杀不掉 Shizuku 侧进程**
`brq_magisk.txt up` / `brq_apply.txt` / `lsp_svc_apply.txt` 都会 `stop → start`。
本 App 是 zygote 子进程会被杀、屏黑一下；**Shizuku 进程不归 zygote 管**，脚本继续跑完，
且脚本自身把日志落在 `/sdcard/Download/brq_logs/`、`/data/local/tmp/`、`lsp_logs/`。
重开 App 点「续读日志」即可，不会出现本地终端那种「输出断掉就没了」。

**3｜不重写任何 exploit / 模块逻辑**
App 只是调度器。所有脚本都是之前真机验证过的原件，assets 里逐份带 SHA 清单；
`Actions.java` 只拼命令，**不改 settings、不碰 SELinux 策略、不切 Zygisk 路线**。

---

## 二、出 APK

环境里没有 Android SDK / aapt2 / d8，所以交付的是**可直接编译的工程**，不是装得上的 APK。

- **GitHub Actions（唯一 CI）**：把本目录推到 GitHub 仓库 → Actions →
  `build-apk` → Artifacts 下载 `BRQ-RootAssist-Shizuku-debug`。网页零安装路线
  见下方章节；`.github/workflows/build-apk.yml` 会先硬校验两枚载荷再编译。
- **电脑**：Android Studio 打开本目录（首次会自动补 `gradle-wrapper.jar`），
  Build → Build APK(s)。Gradle 7.6.4 / AGP 7.4.2 / JDK 17 / compileSdk 31。

依赖只有 `dev.rikka.shizuku:api:13.1.5` + `provider:13.1.5`（含极小的
`androidx.annotation` 传递依赖）。**不用 AppCompat / Material / 任何 UI 库**，
布局与主题全是系统原生控件。

`tools/stub-compile.sh` 用 stub 类对 4 个 Java 源文件跑真实 `javac`，可在没有
Android SDK 的机器上复现语法/类型校验。

### 推送到 GitHub（云编译前置）

**推的是解压后的工程目录，不是那个 `.zip`**。GitHub 网页把 zip 当单个二进制文件，
`.github/workflows/build-apk.yml` 在仓库根目录才生效，所以必须先展开：

```sh
unzip BRQ-RootAssist-Shizuku.zip
cd BRQ-RootAssist-Shizuku
git init -b main
git add .
git commit -m "BRQ-RootAssist Shizuku v5b3"
git remote add origin https://github.com/<你的用户名>/BRQ-RootAssist-Shizuku.git
git push -u origin main
```

仓库建议 **Private**（含 V5b exploit 二进制与 Magisk 组件；私有仓库 Actions 有免费额度）。分支 `main` 或 `master`
都会触发 workflow。推完 → 仓库页 **Actions** → `build-apk` → **Run workflow** →
跑完在 Artifacts 下载 `BRQ-RootAssist-Shizuku-debug`。

`.gitignore` 已就位：忽略 `build/`、`.gradle/`、`*.apk`、设备日志与
`gradle-wrapper.jar`（workflow 用 `setup-gradle` 提供 gradle 命令，不需要提交 jar；
本地 Android Studio 打开时会自动补一个，不必推）。

⚠️ 别把 `/sdcard/Download/brq_logs/`、pstore、`run*.log`、设备序列号或 boot.img
放进仓库 —— 这些含真机 KASLR 地址与 boot_id。

### GitHub Actions 云编译（唯一 CI）

工程只保留一份流水线：**`.github/workflows/build-apk.yml`**。Gitee Go 的
`.workflow/` 已整体移除，两套语法不通用，别混传。GitHub Actions 原生提供
JDK / Android SDK / Gradle，不需要国内镜像、不需要自备 SDK、不需要分片。

`BRQ-Magisk-live.zip` 是 **11.56 MiB**，GitHub 网页单文件上限 100 MB、
`git push` 无此限制 —— **直接完整传**。流水线第一步 `sha256sum -c` 硬校验两枚
载荷（V5b `4f637f88…` / Magisk live `249bd0bd…`）：网页拖拽漏传或传成旧版本
会当场失败，不会产出缺资产的 APK。

**网页零安装（手机/电脑都行）**

1. GitHub 建仓库。走 `git push` 就**别勾** Add a README（避免冲突）；走网页上传
   且看不到上传按钮时，先勾 Readme 初始化，把界面切成文件列表模式
2. 解压 `BRQ-RootAssist-Shizuku.zip` → 仓库页 **Add file → Upload files**，
   把解压目录**里面的内容全选**拖进去（`app/`、`.github/`、`gradle/`、`tools/`、
   `build.gradle`、`settings.gradle`、`.gitignore`、`README.md`…），提交。
   **11.56 MiB 的大包也要一起传**
3. 隐藏目录 `.github/` 拖拽容易漏：用 **Add file → Create new file**，文件名栏
   直接填 `.github/workflows/build-apk.yml`，把随包的
   `github-workflow.yml.txt` 全文粘进去提交
4. **Actions → build-apk → Run workflow**（推 `main` / `master` 也会自动触发）
5. 跑完在 Artifacts 下载 `BRQ-RootAssist-Shizuku-debug`

> 手机浏览器：Chrome 右上 ⋮ → 勾「请求桌面网站」。网页拖文件夹可能只传平铺
> 文件，传完核对三项：`app/src/main/java/...`、
> `.github/workflows/build-apk.yml`、
> `app/src/main/assets/payload/BRQ-Magisk-live.zip`。

**已知坑**

- 公开仓库标准 runner 不计费；私有仓库约 2000 分钟/月。工程含 V5b exploit
  二进制与 Magisk 组件，**建议私有**（私有同样能跑 Actions）
- 首次构建要装 platform/build-tools 31 并拉 Shizuku 依赖，约 5~10 分钟
- `gradle-wrapper.jar` 不用提交（`.gitignore` 已忽略），workflow 用
  `gradle/actions/setup-gradle` 提供 gradle 命令；本地 Android Studio 会自动补
- 「校验内置载荷完整」这一步失败 = 载荷没传全或哈希不对，**别删校验步骤**，
  重新上传对应文件即可

---

## 三、Shizuku 怎么起

必须 **v11+**（`newProcess` 是 v11 才有的），推荐用 **adb / 无线调试启动的 shell 身份**，
最贴合 V5b3 的 `u:r:shell:s0` 起手条件：

```
电脑：adb shell sh /sdcard/Download/start.sh     # Shizuku 的 adb 启动方式
或：  开发者选项 → 无线调试 → Shizuku 里点「通过无线调试启动」
```

装好 App 后点「连接 / 自检」→ 弹出授权框点**允许** → 状态卡变成
`Shizuku v13 已授权`。若显示「未运行」，先去 Shizuku App 里启动服务。

> Shizuku 以 root 模式启动时也能跑，但 shell 身份是 V5b3 验证过的基线，优先用 shell。

---

## 四、首次使用 SOP

```
1. 装 APK、启动 Shizuku 并授权
2. 点「部署载荷」  → assets 全部写到 /sdcard/Download/
                     V5b 二进制 → /sdcard/Download/V5/cve-2026-43499
                     Magisk live → /sdcard/Download/BRQ-Magisk-live.zip
                     18 个脚本   → /sdcard/Download/*.txt
                     末尾会核对 sha 是否 4f637f88…
3. 点「连接 / 自检」→ 确认 root=❌ / Magisk=❌ / 文件齐全
4. 飞行模式、清后台、插电、亮度调低别熄屏、进桌面 90~120 秒
5. 点「① 一键提权」 或 直接「④ 一键：①提权 + ②Magisk」
   → 模块随 Magisk 的 up 自动加载，**不用点 ③**
```

**硬重启后**：live root 全丢，但 `/sdcard/Download` 的文件都在 → 打开 App 点
「④ 一键」即可（只跑 ①+②），不用再部署、不用电脑、不用点 ③。

**只有这种情况才点 ③**：Magisk 已经 live 之后又刷了新模块 zip，或 LSPosed 里
HMA 类模块卡片显示「系统服务未运行」需要 `system_server` 重新注入。

---

## 五、四个动作的细节与判据

### ① 一键提权（守卫最要紧）

```java
if (hu -c id 含 uid=0(root)) → SKIP
```
**已 live root 时绝不重跑 `check`/`go`**：`brq_v5b3.txt` 的 `do_check` 会
`kill -9` 匹配 `cve43499-hold` 的进程，那正是 stability keeper；杀了就回到
run9 的「20 秒自动重启」。

成功判据：`EXPLOIT END rc=0` / `uid=0(root)` / `hu deploy ok=1` /
`stability keeper pid=<正数>` / `hvc3 state.policy -> fake`（不是 +8）。

失败判据：`cfi misc_fops mismatch ret=-1 ... errno=25` → `rc=255`。
这是 CFI 概率窗口 miss（单轮约 30~50%），**不是脚本坏**：正常关机、拔线冷却
10~15 分钟、开机后再试；别同 boot 重跑、别调 `EXPLOIT_ATTEMPTS`、别删 poison。

### ② 加载 Magisk

`brq_root_magisk.txt` 幂等：已 root 跳过 go，已 live 跳过 up，只做
`brq_magisk.txt prepare` + `device.sh up`。App 被杀属正常，等 40~90 秒重开。

**模块在这一步自动生效**：完整 `up` 的 post-fs-data 会合并 `modules_update`、
重启 zygote，ZN 随之重新扫描并注入 `/data/adb/modules`。所以 ④ 到 ② 就结束。

### ③ 新刷入的模块 + LSP 一键生效（独立按键，不在 ④ 里）

**只在 Magisk 已 live、之后又有新模块 / LSP 需要 framework 重新注入时手动点。**
分两段，**两次 stop/start 是刻意的**：

1. `brq_apply.txt` —— 完整 `device.sh up`（不带 zip）。真机实测 `soft / finish / full`
   都是客户端调用、magiskd PID 不变、`modules_update` 永不合并；只有完整 `up`
   才重建 daemon + 合并待生效模块 + 让 ZN 重新扫描注入。脚本会先读
   `settings zygisk`，生成 `device-apply.sh` 只改 `[4/7]` 预置值，**ZN(0) 不会被
   强行切成内置(1)**。
2. `lsp_svc_apply.txt` —— 受控 `stop/start`，专盯 `system_server` PID。
   判据 `★ SYSTEM_SERVER_CHANGED=1`、`ZYGISK_UNCHANGED=1`、`LSPD_OK=1`、
   `UPTIME_INCREASED=1`。可勾选额外跑 `lsp_apply.txt`（跨机型 / 模块未合并时）。

**脚本改不了的两步（必须 UI 做）**：
- LSPosed → 模块 → 作用域 **勾「系统框架 / System Framework」**。HMA 这类模块不勾，
  `system_server` 里永远不注册服务，卡片会一直显示「系统服务未运行」。
- 强停该模块管理器再打开；ZN 排除列表别放系统框架、别切 `enforce` 强模式。

复选框说明：
- `含系统服务重启` 默认勾（HMA 等需要 framework 注入的模块必勾）
- `额外跑通用 lsp_apply.txt` 默认不勾（只在模块未合并 / 换机型时勾）

### 长按降级

长按 ①②③④ 任一按钮 = 把等价命令复制到剪贴板，贴到「运行命令」类 App 手工执行。
Shizuku 没装或版本过低时这是兜底路径。

**④ 复制的只有两条**：`brq_v5b3.txt check && go` + `brq_root_magisk.txt`
（外加 go 本身的 check），**不含** `brq_apply.txt` / `lsp_svc_apply.txt`。
③ 的长按仍是它自己的两条。

---

## 六、⛔ 红线（UI 底部也常驻）

1. **别长按电源强制重启** —— live root / Magisk / 模块挂载全清零
2. **别点 Magisk 主页「重新安装」** —— 写 boot 分区，BL 锁 + AVB green 会起不来
3. **别跑 `magiskpolicy --live` / 任何重载 SELinux 策略的脚本** ——
   hvc3 伪 policydb 下 `avtab_destroy` panic（ALN 实机）、init SIGSEGV（LIO）
4. **已 root 别单独跑 `check` / `go`** —— 杀 keeper
5. **别手拨 Magisk 设置里的内置 Zygisk 开关** —— 会和 Zygisk Next 抢注入
6. **别启用 `{ZN Magisk Compat}`**、别开 `zygisk=1` 与 ZN 两套
7. **别删 poison 标记**（`/data/local/tmp/.cve_miscfops_poison`，随 boot_id 自动失效）
8. 命令整条一行，别按回车拆开（之前 126 的坑）
9. 别 `magisk --stop`、别退终端会话、别杀 `cve43499-hold` 类进程
10. 别在失败后的脏 fops 状态做返回手势 / 切 App
11. 别为了过检测反复 `enforce/restore`（会触发 LSPosed 的 SELinux FileObserver）
12. 别硬改 fingerprint / 补丁级别

---

## 七、如实说的限制

- **默认用 V5b3，不是 V5c**。V5c 的「同 boot 多次 clean-retry」在 run32 拿到
  `rc=0 / uid=0 / keeper 正数`，但随后自动重启（疑点是前序链的孤儿 exp64 child
  持有的页没被 keeper 覆盖）。V5b3 单链是 run14 / run22 稳过 7 小时的形态。
  想试 V5c：需另从 `BRQ-V5c-交付.zip` **单独部署** `brq_v5c.txt` 与 V5c 二进制
  （本工程 assets 故意不含 V5c，避免把 V5c 脚本配 V5b 二进制），并相应调整
  App 里的守卫逻辑——本工程不默认它。
- **CFI 命中率不是 100%**，单轮约 30~50%，连续 miss 属已知硬约束
  （IonStack-HW README 的「stamp/trigger 固有极窗竞态」）。
- **隐藏环境有上限**：行为层全放行 permissive、`/debug_ramdisk` tmpfs、magiskd /
  hu relay / 保活进程、Play Integrity STRONG / KeyAttestation 这套方案改不了。
  Momo 的「SELinux 规则异常」、Eros 的「异常进程 / 挂载间隙」是框架设计目标，
  不是模块漏配。
- **LSPosed 的「DEX 优化器包装器」偶尔显示「崩溃」**：多半是 binder 瞬断时
  `getDex2OatWrapperCompatibility()` 抛 RemoteException 被映射成 `CRASHED`，
  不是 dex2oat 真崩。已 root 但刚自动重启 / 正在 stop-start 窗口时常见。
- **App 被 stop 杀掉期间，App 私有日志会丢**：靠脚本自身落盘 +
  「续读日志」补，不是靠 App 进程。
- 生成环境没有 Android SDK，交的是工程 + 云编译 workflow，不是现成 APK。

---

## 八、文件清单

```
app/src/main/java/com/brq/rootassist/
  MainActivity.java      UI / 四个一键 / 守卫 / 判据
  ShizukuShell.java      Binder / 授权 / newProcess / assets 经 stdin 部署
  Actions.java           命令拼装与判读
  LogStore.java          私有日志持久化、重开续读
app/src/main/assets/
  scripts/  18 个真机验证过的 .txt/.sh（含 SHA256SUMS.txt）
  payload/  cve-2026-43499 (V5b, 4f637f88…) + BRQ-Magisk-live.zip
app/src/main/AndroidManifest.xml   ShizukuProvider + launcher
.github/workflows/build-apk.yml    GitHub Actions 云编译（载荷 sha 硬校验）
github-workflow.yml.txt           流水线全文副本（手机 / 网页新建文件直接复制）
.gitignore                        推送前置（忽略 build/、wrapper jar 与真机日志）
tools/stub-compile.sh             无 SDK 下的 javac 语法/类型验证
tools/verify.sh                   交付自检
```

**脚本分工速查**：`brq_root_magisk.txt` 冷启动提权+Magisk · `brq_mod.txt` 刷新模块 zip ·
`brq_apply.txt` 已装模块一键生效 · `lsp_apply.txt` 通用 LSP 生效 ·
`lsp_svc_apply.txt` 专盯 system_server · `brq_zygisk.txt` ZN/内置路线切换 ·
`brq_lsp.txt` LSPosed 诊断与管理器安装 · `brq_hide.txt` 隐藏环境体检 ·
`brq_delmods.txt` / `brq_autodel.txt` / `brq_mtsu.txt` / `brq_swappurge.txt` 清理类。

---

仅用于自有设备的安全研究与学习测试。未经授权对他人设备提权可能违反法律法规。
