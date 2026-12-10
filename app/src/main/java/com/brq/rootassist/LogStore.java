package com.brq.rootassist;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** 日志：App 私有文件持久化，stop zygote 杀掉进程后重开可续读。 */
public final class LogStore {

    private static final String FILE = "assist_last.log";
    private static final int MAX = 300000;

    private final Context ctx;
    private final StringBuilder mem = new StringBuilder();

    public LogStore(Context c) { this.ctx = c.getApplicationContext(); }

    private File file() { return new File(ctx.getFilesDir(), FILE); }

    public synchronized void append(String s) {
        if (s == null || s.isEmpty()) return;
        mem.append(s);
        if (!s.endsWith("\n")) mem.append('\n');
        if (mem.length() > MAX) mem.delete(0, mem.length() - MAX);
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(file(), true);
            out.write(s.getBytes(StandardCharsets.UTF_8));
            if (!s.endsWith("\n")) out.write('\n');
        } catch (Exception ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Exception ignored) {}
        }
    }

    public synchronized String read() {
        if (mem.length() > 0) return mem.toString();
        StringBuilder b = new StringBuilder();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(file()), StandardCharsets.UTF_8));
            String l;
            while ((l = r.readLine()) != null) b.append(l).append('\n');
        } catch (Exception ignored) {
        } finally {
            if (r != null) try { r.close(); } catch (Exception ignored) {}
        }
        return b.length() == 0 ? "（暂无日志，点「连接 / 自检」开始）\n" : b.toString();
    }

    public synchronized void clear() {
        mem.setLength(0);
        try { new FileOutputStream(file(), false).close(); } catch (Exception ignored) {}
    }
}
