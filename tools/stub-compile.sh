#!/bin/sh
# 无需 Android SDK 的语法 / 类型验证：
# 造最小 android.* + rikka.shizuku.* stub，用真实 javac 编译 4 个源文件。
# 只验证 Java 层，不替代 aapt2 / d8 / 真机运行。
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/src/android/app" "$TMP/src/android/content/pm" \
         "$TMP/src/android/content/res" "$TMP/src/android/content" \
         "$TMP/src/android/os" "$TMP/src/android/view" \
         "$TMP/src/android/widget" "$TMP/src/android/util" \
         "$TMP/src/rikka/shizuku" "$TMP/src/com/brq/rootassist" "$TMP/out"
S="$TMP/src"

cat > "$S/android/view/View.java" <<'EOF'
package android.view;
public class View {
  public static final int FOCUS_DOWN = 130;
  public interface OnClickListener { void onClick(View v); }
  public interface OnLongClickListener { boolean onLongClick(View v); }
  public void setOnClickListener(OnClickListener l) {}
  public void setOnLongClickListener(OnLongClickListener l) {}
  public boolean post(Runnable r) { return true; }
  public boolean fullScroll(int d) { return true; }
}
EOF

cat > "$S/android/widget/TextView.java" <<'EOF'
package android.widget;
import android.view.View;
public class TextView extends View {
  public void setText(CharSequence s) {}
  public CharSequence getText() { return ""; }
}
EOF
cat > "$S/android/widget/Button.java" <<'EOF'
package android.widget;
public class Button extends TextView {}
EOF
cat > "$S/android/widget/CheckBox.java" <<'EOF'
package android.widget;
public class CheckBox extends TextView { public boolean isChecked() { return true; } }
EOF
cat > "$S/android/widget/ScrollView.java" <<'EOF'
package android.widget;
public class ScrollView extends android.view.View {}
EOF
cat > "$S/android/widget/Toast.java" <<'EOF'
package android.widget;
import android.content.Context;
public class Toast {
  public static final int LENGTH_SHORT = 0;
  public static Toast makeText(Context c, CharSequence s, int d) { return new Toast(); }
  public void show() {}
}
EOF

cat > "$S/android/os/Bundle.java" <<'EOF'
package android.os;
public class Bundle {}
EOF
cat > "$S/android/content/Context.java" <<'EOF'
package android.content;
import android.content.res.AssetManager;
import java.io.File;
public class Context {
  public static final String CLIPBOARD_SERVICE = "clipboard";
  public Context getApplicationContext() { return this; }
  public Object getSystemService(String n) { return null; }
  public AssetManager getAssets() { return null; }
  public File getFilesDir() { return new File("/tmp"); }
}
EOF
cat > "$S/android/content/ClipData.java" <<'EOF'
package android.content;
public class ClipData {
  public static ClipData newPlainText(CharSequence l, CharSequence t) { return new ClipData(); }
}
EOF
cat > "$S/android/content/ClipboardManager.java" <<'EOF'
package android.content;
public class ClipboardManager { public void setPrimaryClip(ClipData d) {} }
EOF
cat > "$S/android/content/pm/PackageManager.java" <<'EOF'
package android.content.pm;
public class PackageManager { public static final int PERMISSION_GRANTED = 0; }
EOF
cat > "$S/android/content/res/AssetManager.java" <<'EOF'
package android.content.res;
import java.io.IOException;
import java.io.InputStream;
public class AssetManager {
  public String[] list(String p) throws IOException { return new String[0]; }
  public InputStream open(String p) throws IOException { return null; }
}
EOF
cat > "$S/android/app/Activity.java" <<'EOF'
package android.app;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
public class Activity extends Context {
  protected void onCreate(Bundle b) {}
  protected void onResume() {}
  public void setContentView(int id) {}
  public <T extends View> T findViewById(int id) { return null; }
  public void runOnUiThread(Runnable r) { r.run(); }
}
EOF
cat > "$S/android/util/Log.java" <<'EOF'
package android.util;
public class Log {
  public static int w(String t, String m) { return 0; }
  public static int w(String t, String m, Throwable e) { return 0; }
  public static int e(String t, String m, Throwable e) { return 0; }
  public static int d(String t, String m) { return 0; }
}
EOF

cat > "$S/rikka/shizuku/ShizukuRemoteProcess.java" <<'EOF'
package rikka.shizuku;
public class ShizukuRemoteProcess extends Process {
  public java.io.OutputStream getOutputStream() { return null; }
  public java.io.InputStream getInputStream() { return null; }
  public java.io.InputStream getErrorStream() { return null; }
  public int waitFor() throws InterruptedException { return 0; }
  public int exitValue() { return 0; }
  public void destroy() {}
}
EOF
cat > "$S/rikka/shizuku/Shizuku.java" <<'EOF'
package rikka.shizuku;
public class Shizuku {
  public static boolean pingBinder() { return true; }
  public static boolean isPreV11() { return false; }
  public static int getVersion() { return 13; }
  public static int checkPermission(int c) { return 0; }
  public static void requestPermission(int c) {}
  public static ShizukuRemoteProcess newProcess(String[] cmd, String[] env, String dir) { return null; }
}
EOF

cat > "$S/com/brq/rootassist/R.java" <<'EOF'
package com.brq.rootassist;
public final class R {
  public static final class layout { public static final int activity_main = 1; }
  public static final class id {
    public static final int tv_status=1, tv_log=2, scroll_log=3, cb_svc=4, cb_generic=5,
      btn_connect=6, btn_deploy=7, btn_root=8, btn_magisk=9, btn_modules=10,
      btn_all=11, btn_status=12, btn_resume=13, btn_clear=14;
  }
  public static final class string {
    public static final int app_name=1, title=2, subtitle=3, status_init=4,
      btn_connect=5, btn_deploy=6, btn_all=7, btn_root=8, btn_magisk=9,
      btn_modules=10, btn_status=11, btn_resume=12, btn_clear=13,
      cb_svc=14, cb_generic=15, log_hint=16, redline=17;
  }
}
EOF

find "$S" -name '*.java' > "$TMP/files"
find "$ROOT/app/src/main/java" -name '*.java' >> "$TMP/files"

if command -v javac >/dev/null 2>&1; then
  if javac -source 11 -target 11 -nowarn -d "$TMP/out" @"$TMP/files" 2>"$TMP/err"; then
    echo "[OK] javac stub 编译通过 —— 含【类型检查】（4 个源文件 + stub）"
    echo "     class 数: $(find "$TMP/out" -name '*.class' | wc -l)"
  else
    echo "[FAIL] javac 报错："
    cat "$TMP/err"
    exit 1
  fi
elif python3 -c 'import javalang' >/dev/null 2>&1; then
  echo "[i] 本机只有 JRE、没有 javac → 退到 AST 语法解析（不含类型检查）"
  python3 - "$ROOT" <<'PY'
import sys, glob, os, javalang
root=sys.argv[1]
files=sorted(glob.glob(root+'/app/src/main/java/com/brq/rootassist/*.java'))
ok=0
for f in files:
    src=open(f,encoding='utf-8').read()
    try:
        t=javalang.parse.parse(src)
        print('  PASS %-22s types=%s methods=%d'%(
            os.path.basename(f), [x.name for x in t.types],
            sum(len(x.methods) for x in t.types)))
        ok+=1
    except Exception as e:
        print('  FAIL', os.path.basename(f), type(e).__name__, e)
print('TOTAL %d/%d'%(ok,len(files)))
if ok!=len(files): sys.exit(1)
PY
else
  echo "[WARN] 既无 javac 也无 javalang，本项跳过。"
  echo "       装 JDK 后重跑本脚本可做完整类型检查；或 pip install javalang。"
fi
