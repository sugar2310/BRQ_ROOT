package com.brq.rootassist;

/**
 * 命令拼装层：只调用 /sdcard/Download 下已经验证过的脚本，不在这里重写 exploit
 * 或模块逻辑。所有命令都以 V5b3（单链 + keeper）为基线。
 *
 * 最重要的一条守卫：已 live root 时【绝不】重跑 brq_v5b3.txt check/go。
 * do_check 会 kill -9 匹配 cve43499-hold 的进程，那正是 stability keeper。
 */
public final class Actions {

    public static final String D = "/sdcard/Download";
    public static final String SHA_V5B =
            "4f637f884625c563676e77fd7d71d4e97e25a86f979f675f3cd5cba5c8ea6f8f";
    public static final String HU = "/dev/.hagisk_dev/hu";

    private Actions() {}

    // ---------- 只读体检 ----------

    public static final String PROBE =
            "cd " + D + "; "
            + "echo '== Shizuku shell =='; id; "
            + "echo '== boot =='; getprop sys.boot_completed; cat /proc/uptime; "
            + "echo '== relay / root =='; " + HU + " -c id 2>/dev/null || echo 'hu: none (未提权)'; "
            + "echo '== magisk =='; /debug_ramdisk/magisk -v 2>/dev/null || echo 'magiskd: none'; "
            + "pidof magiskd lspd 2>/dev/null; "
            + "echo '== Zygisk 路线 =='; /debug_ramdisk/magisk --sqlite \"SELECT key,value FROM settings WHERE key='zygisk'\" 2>/dev/null; "
            + "echo '== 关键文件 =='; ls -l " + D + "/V5/cve-2026-43499 "
            + D + "/BRQ-Magisk-live.zip " + D + "/brq_v5b3.txt "
            + D + "/brq_root_magisk.txt " + D + "/brq_apply.txt "
            + D + "/lsp_svc_apply.txt 2>&1; "
            + "echo '== 模块（需 root）=='; " + HU + " -c 'ls -A /data/adb/modules' 2>/dev/null; "
            + "echo '== 待生效 =='; " + HU + " -c 'ls -A /data/adb/modules_update' 2>/dev/null || true";

    public static final String ROOT_ID = HU + " -c id 2>/dev/null";

    public static final String STATUS =
            "cd " + D + " && sh brq_apply.txt status && sh lsp_svc_apply.txt probe";

    public static final String BOOT_OK = "getprop sys.boot_completed";

    // ---------- 四个动作 ----------

    /** ① 一键提权：V5b3 check → go（已 root 时由 Java 守卫跳过）。 */
    public static String root() {
        return "cd " + D + " && sh brq_v5b3.txt check && sh brq_v5b3.txt go";
    }

    /** ② 加载 Magisk：幂等脚本，已 root 跳过 go、已 live 跳过 up。 */
    public static String magisk() {
        return "cd " + D + " && sh brq_root_magisk.txt";
    }

    /** ③-a 新刷入的 Magisk 模块生效：完整 up 重建 daemon 并合并 modules_update。 */
    public static String modulesMagisk() {
        return "cd " + D + " && sh brq_apply.txt";
    }

    /** ③-b LSP 模块生效：stop/start 重启框架，让 system_server 重新注册服务。 */
    public static String modulesLsp(String managerPkg) {
        String env = (managerPkg == null || managerPkg.isEmpty())
                ? "" : "LSP_MANAGER_PKG=" + managerPkg + " ";
        return "cd " + D + " && " + env + "sh lsp_svc_apply.txt";
    }

    /** 跨机型备用：模块未合并时 lsp_apply.txt 会自动转完整 up。 */
    public static String modulesGeneric() {
        return "cd " + D + " && sh lsp_apply.txt";
    }

    // ---------- 判据 ----------

    public static boolean looksRooted(String probeOut) {
        return probeOut != null && probeOut.contains("uid=0(root)");
    }

    public static boolean looksMagiskLive(String probeOut) {
        return probeOut != null
                && (probeOut.contains("31.1:MAGISK:R") || probeOut.contains("MAGISK:R"));
    }

    /** 从一段执行输出里抽人话结论。 */
    public static String verdict(String out) {
        if (out == null) return "";
        StringBuilder b = new StringBuilder("---- 判读 ----\n");
        if (out.contains("EXPLOIT END rc=0") || out.contains("hu_rc=0")) {
            b.append("✅ 提权成功：rc=0 / uid=0(root) / hu 已部署\n");
        } else if (out.contains("EXPLOIT END rc=255") || out.contains("cfi misc_fops mismatch")) {
            b.append("⚠ CFI 概率 miss（ret=-1 ENOTTY）：本 boot 窗口没撞上，正常。\n")
             .append("  等 10~15 分钟冷却后重启再试；别同 boot 重跑、别调 EXPLOIT_ATTEMPTS。\n");
        }
        if (out.contains("stability keeper pid=") && !out.contains("pid=-1")) {
            b.append("✅ keeper 正数：payload 页被持有，不会 20 秒自动重启\n");
        }
        if (out.contains("31.1:MAGISK:R") || out.contains("magiskd   : 运行中")) {
            b.append("✅ Magisk 31.1 live 已起\n");
        }
        if (out.contains("FRAMEWORK_RESTART_DONE=1") || out.contains("SYSTEM_SERVER_CHANGED=1")) {
            b.append("✅ system_server 已重建：LSP 模块可重新注册系统服务\n");
        }
        if (out.contains("ZYGISK_UNCHANGED=1")) {
            b.append("✅ Zygisk 路线未被改写（ZN=0 / 内置=1 保持原样）\n");
        }
        if (out.contains("modules_update") && out.contains("No such file")) {
            b.append("✅ modules_update 已合并\n");
        }
        if (b.toString().equals("---- 判读 ----\n")) {
            b.append("（未命中特征行，看上方原始输出与脚本落盘日志）\n");
        }
        b.append("⚠ 屏黑 / 本 App 被杀属 stop zygote 正常现象；等 40~90 秒重开，\n")
         .append("  绝对别长按电源强制重启（live root 全丢）。\n");
        return b.toString();
    }

    /** 长按按钮时的降级命令（复制到「运行命令」类 App 手工贴）。 */
    public static String clipboardFallback(int which) {
        switch (which) {
            case 1: return "sh " + D + "/brq_v5b3.txt check\nsh " + D + "/brq_v5b3.txt go";
            case 2: return "sh " + D + "/brq_root_magisk.txt";
            case 3: return "sh " + D + "/brq_apply.txt\nsh " + D + "/lsp_svc_apply.txt";
            // ④ = ① + ②，不含 ③（模块随 Magisk 的 up 自动加载）
            case 4: return "sh " + D + "/brq_v5b3.txt check\n"
                    + "sh " + D + "/brq_v5b3.txt go\n"
                    + "sh " + D + "/brq_root_magisk.txt";
            default: return PROBE;
        }
    }
}
