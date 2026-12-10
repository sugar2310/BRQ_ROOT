package com.brq.rootassist;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import rikka.shizuku.Shizuku;

/**
 * Shizuku 执行层。
 *
 * 为什么必须用 Shizuku：V5b3 的 LD_PRELOAD 起点要求 u:r:shell:s0，三方 App 是
 * untrusted_app 域，直接跑 exploit 过不去。Shizuku 以 adb/无线调试起的 shell
 * 身份提供进程执行通道，正好把 App 补成「有 shell 域的执行后端」。
 * 13.1.5 起 newProcess 为 private，这里用反射调用 App 自己 dex 里的该方法。
 * 手机上的 Shizuku App 13.6.0 是【服务端】，与编译用的 Maven 库 13.1.5 是两套
 * 编号；服务端对旧 client 有兼容层，13.6.0 仍实现 newProcess 的 binder 事务。
 *
 * 三个设计点：
 *  1) 脚本和二进制【不落 App 私有目录】——经 Shizuku 进程 stdin 写到
 *     /sdcard/Download，因此不需要 MANAGE_EXTERNAL_STORAGE。
 *  2) 命令跑在 Shizuku 侧独立进程；stop/start 杀 zygote 时 App 会被杀，
 *     但脚本继续跑，脚本自身落盘的日志重开 App 后可续读。
 *  3) 全程只读 settings，不改写 Zygisk 路线、不碰 SELinux 策略。
 */
public final class ShizukuShell {

    public static final int REQ_CODE = 0x5A31;
    public static final String WORKDIR = "/sdcard/Download";

    private static final String TAG = "BrqShizuku";
    private static final byte[] BUF = new byte[65536];

    private ShizukuShell() {}

    public interface Callback { void onLine(String line); }

    public static final class Result {
        public int code = -1;
        public boolean timedOut = false;
        public String out = "";
        public String err = "";

        public String text() {
            StringBuilder b = new StringBuilder();
            if (!out.isEmpty()) b.append(out);
            if (!err.isEmpty()) {
                if (b.length() > 0) b.append('\n');
                b.append("[stderr] ").append(err);
            }
            if (timedOut) b.append("\n[TIMEOUT] 已终止 Shizuku 侧进程");
            b.append("\n[rc=").append(code).append(']');
            return b.toString();
        }
        public boolean ok() { return code == 0; }
    }

    // ---------- 连接状态 ----------

    public static boolean binderAlive() {
        try { return Shizuku.pingBinder(); }
        catch (Throwable t) { Log.w(TAG, "pingBinder", t); return false; }
    }

    public static boolean preV11() {
        try { return Shizuku.isPreV11(); }
        catch (Throwable t) { return false; }
    }

    public static int version() {
        // 注意：这是【服务端 API 协议版本】（常见值 13），不是 Shizuku App 的
        // 显示版本（如 13.6.0.r1086）。两者是两套编号，不要拿它比大小。
        try { return Shizuku.getVersion(); }
        catch (Throwable t) { return -1; }
    }

    /** 特权来源：0=root 后端，2000=shell/ADB 后端，其它/异常=-1。 */
    public static int uid() {
        try { return Shizuku.getUid(); }
        catch (Throwable t) { return -1; }
    }

    public static String backend() {
        int u = uid();
        if (u == 0)    return "ROOT (uid=0)";
        if (u == 2000) return "ADB/SHELL (uid=2000)";
        return "未知 (uid=" + u + ")";
    }

    public static boolean granted() {
        // Shizuku API 13.x 没有 checkPermission(int)；公开的是无参 checkSelfPermission()。
        try { return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; }
        catch (Throwable t) { return false; }
    }

    public static void request() {
        try { Shizuku.requestPermission(REQ_CODE); }
        catch (Throwable t) { Log.w(TAG, "requestPermission", t); }
    }

    /** 返回人话状态；null = 可以执行。 */
    public static String blocker() {
        if (!binderAlive()) return "Shizuku 未运行：用 adb / 无线调试启动 Shizuku（需 v11+）";
        if (preV11())      return "Shizuku 版本过低：newProcess 需要 v11+，请升级";
        if (!granted())    return "Shizuku 未授权：点「连接 / 自检」后在弹出的授权框点允许";
        return null;
    }

    // ---------- 执行 ----------

    /**
     * Shizuku API 13.1.5 把 newProcess(String[],String[],String) 收成 private
     * （官方建议迁 UserService）。但该 class 在 App 自己的 dex 里，反射私有成员
     * 不受 Android hidden-API 限制；返回类型仍是 Process 子类，可直接当 Process 用。
     * 这样无需新增 AIDL 依赖、无需降级、无需改写整个执行层。
     */
    private static Process openProcess(String[] cmd, String[] env, String dir) throws Exception {
        Method m = Shizuku.class.getDeclaredMethod("newProcess",
                String[].class, String[].class, String.class);
        m.setAccessible(true);
        Process p = (Process) m.invoke(null, new Object[]{cmd, env, dir});
        // 服务端可能因授权状态 / 版本回归而返回 null；不显式拦会变成 NPE，
        // 日志里只看得到空输出，极难定位。
        if (p == null) {
            throw new IllegalStateException(
                    "Shizuku 服务端返回 null remote process（newProcess 未启动命令）"
                    + "；请重启 Shizuku 服务并重新授权本应用");
        }
        return p;
    }

    public static Result run(String cmd, long timeoutMs) {
        return run(cmd, null, timeoutMs);
    }

    /** 执行一条 shell 命令；out/err 流式读回，带超时保护。 */
    public static Result run(String cmd, InputStream stdin, long timeoutMs) {
        Result r = new Result();
        ExecutorService ex = Executors.newFixedThreadPool(3);
        Process p = null;
        try {
            p = openProcess(new String[]{"/system/bin/sh", "-c", cmd}, null, WORKDIR);
            final Process fp = p;

            if (stdin != null) {
                OutputStream os = fp.getOutputStream();
                int n;
                while ((n = stdin.read(BUF)) > 0) os.write(BUF, 0, n);
                os.flush();
                os.close();
            }

            Future<String> fo = ex.submit(new Callable<String>() {
                @Override public String call() throws Exception { return readAll(fp.getInputStream()); }
            });
            Future<String> fe = ex.submit(new Callable<String>() {
                @Override public String call() throws Exception { return readAll(fp.getErrorStream()); }
            });
            Future<Integer> fc = ex.submit(new Callable<Integer>() {
                @Override public Integer call() throws Exception { return fp.waitFor(); }
            });

            try {
                r.code = fc.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                r.timedOut = true;
                r.code = -99;
                try { fp.destroy(); } catch (Throwable ignored) {}
            }
            r.out = getQuiet(fo);
            r.err = getQuiet(fe);
        } catch (Throwable t) {
            r.code = -1;
            r.err = "Shizuku 执行失败: " + t;
            Log.e(TAG, "run failed", t);
        } finally {
            ex.shutdownNow();
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) {} }
        }
        return r;
    }

    /** 把 App assets 里的一份文件，经 shell stdin 写到设备路径（无需存储权限）。 */
    public static Result put(String path, InputStream in) {
        Result r = new Result();
        Process p = null;
        try {
            p = openProcess(
                    new String[]{"/system/bin/sh", "-c", "cat > '" + path + "'"},
                    null, WORKDIR);
            OutputStream os = p.getOutputStream();
            long total = 0;
            int n;
            while ((n = in.read(BUF)) > 0) { os.write(BUF, 0, n); total += n; }
            os.flush();
            os.close();
            r.code = p.waitFor();
            r.out = "written=" + total;
            // cat 无输出；仍排空以免管道阻塞
            readAll(p.getInputStream());
            readAll(p.getErrorStream());
        } catch (Throwable t) {
            r.code = -1;
            r.err = "写 " + path + " 失败: " + t;
        } finally {
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) {} }
        }
        return r;
    }

    // ---------- 首次部署 ----------

    /** 把 assets/scripts/* 与 assets/payload/* 全部推到 /sdcard/Download。 */
    public static void deployAll(Context ctx, Callback cb) {
        cb.onLine("==== 部署内置载荷 / 脚本 ====");
        cb.onLine(run("mkdir -p /sdcard/Download/V5 /sdcard/Download/brq_logs", 20000).text().trim());

        AssetManager am = ctx.getAssets();
        String[] scripts;
        try { scripts = am.list("scripts"); }
        catch (IOException e) { cb.onLine("[FAIL] 读 assets/scripts: " + e); return; }
        Arrays.sort(scripts);

        int ok = 0, bad = 0;
        for (String name : scripts) {
            if (name.equals("SHA256SUMS.txt") || name.endsWith("/")) continue;
            try (InputStream in = am.open("scripts/" + name)) {
                Result r = put(WORKDIR + "/" + name, in);
                if (r.ok()) { ok++; cb.onLine("  [OK]   " + name); }
                else { bad++; cb.onLine("  [FAIL] " + name + " " + r.err); }
            } catch (IOException e) { bad++; cb.onLine("  [FAIL] " + name + " " + e); }
        }

        String[][] payload = {
                {"payload/cve-2026-43499", WORKDIR + "/V5/cve-2026-43499"},
                {"payload/BRQ-Magisk-live.zip", WORKDIR + "/BRQ-Magisk-live.zip"}
        };
        for (String[] e : payload) {
            cb.onLine("  部署 " + e[1] + " ...");
            try (InputStream in = am.open(e[0])) {
                Result r = put(e[1], in);
                if (r.ok()) { ok++; cb.onLine("  [OK]   " + r.out); }
                else { bad++; cb.onLine("  [FAIL] " + r.err); }
            } catch (IOException ex2) { bad++; cb.onLine("  [FAIL] " + ex2); }
        }

        Result v = run("toybox sha256sum /sdcard/Download/V5/cve-2026-43499 2>/dev/null "
                + "|| sha256sum /sdcard/Download/V5/cve-2026-43499 2>/dev/null", 30000);
        cb.onLine("-- V5b 二进制 sha --");
        cb.onLine(v.text().trim());
        if (v.out.contains(Actions.SHA_V5B)) cb.onLine("[OK] sha 与 V5b3 基线逐位一致");
        else cb.onLine("[WARN] sha 未匹配 4f637f88…：请确认拿到的是 V5b，不是 V5c/fix2");

        cb.onLine("==== 部署完 scripts=" + ok + " 失败=" + bad + " ====");
        cb.onLine("提示：以后只改脚本时无需重部署二进制；硬重启后直接点「④ 一键（①+②）」，模块随 Magisk 自动加载。");
    }

    /** 重开 App 后续读设备侧落盘日志（App 被 stop 杀掉时靠这个）。 */
    public static String tailDeviceLogs() {
        String cmd = "for f in /sdcard/Download/brq_logs/*.log "
                + "/sdcard/Download/lsp_logs/*_run.log "
                + "/sdcard/Download/lsp_logs/*apply.log "
                + "/data/local/tmp/brq_apply_up.log "
                + "/data/local/tmp/brq_root_magisk_up.log "
                + "/data/local/tmp/zygisk_zn.log "
                + "/data/local/tmp/soft_reboot.log; do "
                + "[ -f \"$f\" ] || continue; "
                + "echo \"==== $f ====\"; tail -n 25 \"$f\"; done";
        return run(cmd, 25000).text();
    }

    // ---------- 内部 ----------

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        StringBuilder b = new StringBuilder();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            if (b.length() > 400000) { b.append("\n...[日志截断 400KB]"); break; }
        }
        try { in.close(); } catch (IOException ignored) {}
        return b.toString();
    }

    private static String getQuiet(Future<String> f) {
        try { return f.get(3, TimeUnit.SECONDS); }
        catch (Exception e) {
            try { return f.isDone() ? f.get() : ""; }
            catch (Exception e2) { return ""; }
        }
    }
}
