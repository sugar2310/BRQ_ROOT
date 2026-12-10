package com.brq.rootassist;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * BRQ-RootAssist · Shizuku 版
 *
 * 以 V5b3（单链 + stability keeper）为提权基线：
 *   连接 Shizuku → 一键提权 → 加载 Magisk → 一键让新刷入的 Magisk/LSP 模块生效。
 *
 * 不内置任何 exploit 逻辑，只调用 /sdcard/Download 下已验证的脚本。
 */
public class MainActivity extends Activity {

    private TextView tvStatus, tvLog;
    private ScrollView scrollLog;
    private CheckBox cbSvc, cbGeneric;
    private LogStore log;
    private volatile boolean busy = false;

    private static final String MGR_PKG = "com.tsng.hidemyapplist";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvStatus   = findViewById(R.id.tv_status);
        tvLog      = findViewById(R.id.tv_log);
        scrollLog  = findViewById(R.id.scroll_log);
        cbSvc      = findViewById(R.id.cb_svc);
        cbGeneric  = findViewById(R.id.cb_generic);
        log = new LogStore(this);

        bind(R.id.btn_connect, 0);
        bind(R.id.btn_deploy,  -1);
        bind(R.id.btn_root,    1);
        bind(R.id.btn_magisk,  2);
        bind(R.id.btn_modules, 3);
        bind(R.id.btn_all,     4);
        bind(R.id.btn_status,  5);
        bind(R.id.btn_resume,  6);
        bind(R.id.btn_clear,   7);

        log.append("==== BRQ-RootAssist · V5b3 基线 / Shizuku 版 ====");
        log.append("重开 App 后先点「续读日志」，再点「连接 / 自检」。");
        tvLog.setText(log.read());
        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (log != null) {
            log.append("-- 已回到前台 --");
            tvLog.setText(log.read());
        }
    }

    private void bind(final int id, final int which) {
        Button b = findViewById(id);
        if (b == null) return;
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onAction(which); }
        });
        if (which >= 1 && which <= 4) {
            final int w = which;
            b.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    copy(Actions.clipboardFallback(w));
                    return true;
                }
            });
        }
    }

    // ---------- 动作分发 ----------

    private void onAction(final int which) {
        if (busy && which != 6 && which != 7 && which != 0) {
            toast("上一条还在跑，等它结束");
            return;
        }
        if (which == 7) { log.clear(); tvLog.setText(log.read()); return; }
        if (which == 6) { asyncResume(); return; }
        if (which == -1) { asyncDeploy(); return; }
        if (which == 0)  { asyncConnect(); return; }

        asyncRun(which);
    }

    private boolean ensureShizuku() {
        String b = ShizukuShell.blocker();
        if (b == null) return true;
        line("[BLOCK] " + b);
        if (b.contains("未授权")) {
            ShizukuShell.request();
            line("  已发出授权请求，允许后再点一次按钮");
        }
        toast(b);
        return false;
    }

    private void asyncConnect() {
        busy = true;
        line("==== 连接 / 自检 ====");
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = ensureShizuku();
                if (ok) {
                    line("Shizuku 服务端 API v" + ShizukuShell.version()
                            + "  binder=OK  授权=OK  preV11=" + ShizukuShell.preV11());
                    line("特权后端：" + ShizukuShell.backend()
                            + "   （这是服务端 API 版本，不是手机上 Shizuku App 的 13.6.0）");
                    if (ShizukuShell.uid() == 0) {
                        line("[WARN] 当前是 ROOT 后端。V5b3 的 LD_PRELOAD 起点要求 "
                                + "u:r:shell:s0；请用【ADB / 无线调试】方式启动 Shizuku，"
                                + "否则 ①提权可能过不去。");
                    }
                    ShizukuShell.Result r = ShizukuShell.run(Actions.PROBE, 30000);
                    line(r.text());
                    line(Actions.verdict(r.out));
                }
                refreshStatus();
                busy = false;
            }
        }).start();
    }

    private void asyncDeploy() {
        if (!ensureShizuku()) return;
        busy = true;
        new Thread(new Runnable() {
            @Override public void run() {
                ShizukuShell.deployAll(MainActivity.this, new ShizukuShell.Callback() {
                    @Override public void onLine(String s) { line(s); }
                });
                refreshStatus();
                busy = false;
            }
        }).start();
    }

    private void asyncResume() {
        if (!ensureShizuku()) return;
        busy = true;
        line("==== 续读设备侧日志（App 被 stop 杀掉后靠这个）====");
        new Thread(new Runnable() {
            @Override public void run() {
                String t = ShizukuShell.tailDeviceLogs();
                line(t.isEmpty() ? "（设备侧暂无日志文件）" : t);
                busy = false;
            }
        }).start();
    }

    private void asyncRun(final int which) {
        if (!ensureShizuku()) return;
        busy = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    switch (which) {
                        case 1: doRoot(); break;
                        case 2: doMagisk(); break;
                        case 3: doModules(); break;
                        case 4: doAll(); break;
                        case 5: doStatus(); break;
                    }
                } catch (Throwable t) {
                    line("[EXCEPTION] " + t);
                }
                refreshStatus();
                busy = false;
            }
        }).start();
    }

    // ---------- 四个一键 ----------

    /** ① 提权：已 root 绝不重跑 go（do_check 会杀 keeper）。 */
    private void doRoot() {
        String id = ShizukuShell.run(Actions.ROOT_ID, 15000).out;
        if (Actions.looksRooted(id)) {
            line("==== ① 一键提权 ====");
            line("[SKIP] 已是 live root（" + id.trim() + "）");
            line("  绝不重跑 check/go：do_check 会 kill -9 cve43499-hold = 杀 keeper");
            return;
        }
        line("==== ① 一键提权（V5b3 check → go）====");
        line("  单链、EXPLOIT_ATTEMPTS=1、不写 V5c 的 CFI_CLEAN_RETRIES");
        line("  飞行模式 / 清后台 / 别熄屏；CFI 概率 miss 属正常，冷却后重启再试");
        ShizukuShell.Result r = ShizukuShell.run(Actions.root(), 240000);
        line(r.text());
        line(Actions.verdict(r.out));
    }

    /** ② Magisk：脚本幂等，已 root 跳过 go、已 live 跳过 up。 */
    private void doMagisk() {
        line("==== ② 加载 Magisk（prepare + up）====");
        line("  up 会 stop/start zygote → 本 App 可能被杀、屏黑一下，属正常");
        line("  Shizuku 侧进程不受 zygote 影响，脚本会跑完并落盘");
        ShizukuShell.Result r = ShizukuShell.run(Actions.magisk(), 240000);
        line(r.text());
        line(Actions.verdict(r.out));
        waitBoot(90);
    }

    /** ③ 新刷入的 Magisk 模块 + LSP 模块一键生效。 */
    private void doModules() {
        line("==== ③ 一键生效（新刷入的 Magisk 模块 + LSP 模块）====");
        line("  第一段：brq_apply.txt 完整 up —— 重建 magiskd、合并 modules_update、");
        line("          按当前 settings zygisk 保持 ZN(0)/内置(1) 路线不改");
        ShizukuShell.Result a = ShizukuShell.run(Actions.modulesMagisk(), 300000);
        line(a.text());
        line("  -- 等框架回来（最多 90s）--");
        waitBoot(90);

        if (cbGeneric.isChecked()) {
            line("  通用备用：lsp_apply.txt（自动判 modules_update 是否转完整 up）");
            ShizukuShell.Result g = ShizukuShell.run(Actions.modulesGeneric(), 300000);
            line(g.text());
            waitBoot(60);
        }

        if (cbSvc.isChecked()) {
            line("  第二段：lsp_svc_apply.txt —— 受控 stop/start，盯 system_server PID");
            line("  判据 ★ SYSTEM_SERVER_CHANGED=1；可选强停 " + MGR_PKG);
            ShizukuShell.Result b = ShizukuShell.run(
                    Actions.modulesLsp(MGR_PKG), 300000);
            line(b.text());
            line(Actions.verdict(b.out));
        } else {
            line("  （已关闭「系统服务重启」段：普通 LSP 模块不必再停一次框架）");
        }

        line("==== ③ 完 · 脚本改不了的两步 ====");
        line("  1) LSPosed → 模块 → 作用域必须勾『系统框架』（HMA 不勾则一直提示系统服务未运行）");
        line("  2) 强停该模块管理器再打开；ZN 排除列表别放系统框架、别用 enforce 强模式");
        line("  复核：sh brq_apply.txt status / sh lsp_svc_apply.txt probe");
    }

    /**
     * ④ 一键：只串行 ①提权 + ②Magisk。
     * 完整 device.sh up 的 post-fs-data 会自动合并 modules_update、重启 zygote，
     * 已装模块随之生效 —— 所以【不跑 ③】。③ 保留为独立按键，供 Magisk 已 live
     * 之后又新刷模块 / LSP 需要 system_server 重新注入时按需手动触发。
     */
    private void doAll() {
        line("########## 一键 ①提权 + ②Magisk（模块随 up 自动加载，不跑 ③）##########");
        doRoot();
        String id = ShizukuShell.run(Actions.ROOT_ID, 15000).out;
        if (!Actions.looksRooted(id)) {
            line("[STOP] 未拿到 live root，② 不执行（避免白停 zygote）");
            line("       CFI 概率 miss：冷却 10~15 分钟、正常关机再开机后重试");
            return;
        }
        waitBoot(60);
        doMagisk();
        line("########## ①+② 完成 ##########");
        line("模块已随 device.sh up 的 post-fs-data 自动合并加载（modules_update → modules）。");
        line("之后若【新刷入模块】或 LSPosed 卡片提示『系统服务未运行』，再单独点 ③。");
        line("别退本 App、别杀 hold 类进程；静置 3~5 分钟看不自动重启再谈隐藏环境。");
    }

    private void doStatus() {
        line("==== 只读状态 ====");
        ShizukuShell.Result r = ShizukuShell.run(Actions.STATUS, 120000);
        line(r.text());
    }

    // ---------- 辅助 ----------

    private void waitBoot(int seconds) {
        int loops = seconds / 3;
        for (int i = 0; i < loops; i++) {
            ShizukuShell.Result r = ShizukuShell.run(Actions.BOOT_OK, 10000);
            if (r.out.trim().equals("1")) {
                line("  boot_completed=1（" + (i * 3) + "s）");
                return;
            }
            try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
        }
        line("  ⚠ 等不到 boot_completed=1，后续步骤可能踩到半启动状态");
    }

    private void refreshStatus() {
        if (!ShizukuShell.binderAlive()) {
            setStatus("Shizuku：未运行\n用 adb / 无线调试启动（v11+），然后点「连接 / 自检」");
            return;
        }
        final ShizukuShell.Result r = ShizukuShell.run(Actions.PROBE, 30000);
        final String s = "Shizuku v" + ShizukuShell.version()
                + (ShizukuShell.granted() ? "  已授权" : "  未授权")
                + "\n"
                + (Actions.looksRooted(r.out) ? "root：✅ live（hu=uid0）" : "root：❌ 未提权")
                + "\n"
                + (Actions.looksMagiskLive(r.out) ? "Magisk：✅ 31.1 live" : "Magisk：❌ 未加载")
                + "\n"
                + (r.out.contains("modules_update") ? "模块：见下方日志" : "模块：见下方日志");
        setStatus(s);
    }

    private void setStatus(final String s) {
        runOnUiThread(new Runnable() {
            @Override public void run() { tvStatus.setText(s); }
        });
    }

    private void line(final String s) {
        log.append(s);
        runOnUiThread(new Runnable() {
            @Override public void run() {
                tvLog.setText(log.read());
                scrollLog.post(new Runnable() {
                    @Override public void run() { scrollLog.fullScroll(View.FOCUS_DOWN); }
                });
            }
        });
    }

    private void toast(final String s) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                Toast.makeText(MainActivity.this, s, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("brq-cmd", s));
        toast("命令已复制：贴到「运行命令」App 手工执行");
        line("[降级] " + s.replace('\n', ' '));
    }
}
