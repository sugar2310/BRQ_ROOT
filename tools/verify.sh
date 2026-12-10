#!/bin/sh
# 交付前自检：不依赖 Android SDK。
#   sh tools/verify.sh
set -u
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT" || exit 1
pass=0; fail=0
chk(){ if [ "$1" = "$2" ]; then echo "  PASS $3"; pass=$((pass+1));
       else echo "  FAIL $3 (got=[$1] want=[$2])"; fail=$((fail+1)); fi; }

echo "==== ① assets 脚本 sh -n ===="
for f in app/src/main/assets/scripts/*.txt app/src/main/assets/scripts/*.sh; do
  [ -f "$f" ] || continue
  if sh -n "$f" 2>/dev/null; then echo "  PASS $(basename "$f")"; pass=$((pass+1));
  else echo "  FAIL $(basename "$f") 语法"; fail=$((fail+1)); fi
done

echo "==== ② 载荷 sha 与 V5b3 基线 ===="
SHA=$(python3 - <<'PY'
import hashlib
print(hashlib.sha256(open('app/src/main/assets/payload/cve-2026-43499','rb').read()).hexdigest())
PY
)
chk "$SHA" "4f637f884625c563676e77fd7d71d4e97e25a86f979f675f3cd5cba5c8ea6f8f" "V5b 二进制 sha"
chk "$(grep -c "$SHA" app/src/main/assets/scripts/brq_v5b3.txt)" 1 "V5b3 脚本内 SHA_V5B 一致"
chk "$(grep -c "$SHA" app/src/main/assets/scripts/brq_root_magisk.txt)" 1 "root_magisk 内 V5SHA 一致"
ZIP=$(python3 -c "import zipfile;z=zipfile.ZipFile('app/src/main/assets/payload/BRQ-Magisk-live.zip');print(len(z.namelist()))")
chk "$([ "$ZIP" -ge 7 ] && echo 1 || echo 0)" 1 "Magisk live zip 完整（$ZIP 项）"

echo "==== ③ XML 可解析 / Manifest 关键声明 ===="
python3 - <<'PY'
import xml.etree.ElementTree as ET, glob
for f in glob.glob('app/src/main/res/**/*.xml',recursive=True)+['app/src/main/AndroidManifest.xml']:
    ET.parse(f)
print('XML_ALL_OK')
PY
chk "$?" 0 "全部 XML 解析"
chk "$(grep -c 'rikka.shizuku.ShizukuProvider' app/src/main/AndroidManifest.xml)" 1 "ShizukuProvider 已声明"
chk "$(grep -c '\${applicationId}.shizuku' app/src/main/AndroidManifest.xml)" 1 "authorities 用 applicationId 占位"
chk "$(grep -c 'android.permission.MANAGE_EXTERNAL_STORAGE' app/src/main/AndroidManifest.xml)" 0 "无外部存储权限"

echo "==== ④ Java 引用的 R.id 都在布局里 ===="
python3 - <<'PY' > /tmp/rids_check
import re, glob
java=''.join(open(f).read() for f in glob.glob('app/src/main/java/**/*.java',recursive=True))
used=set(re.findall(r'R\.id\.(\w+)',java))
layout=open('app/src/main/res/layout/activity_main.xml').read()
defined=set(re.findall(r'android:id="@\+id/(\w+)"',layout))
missing=sorted(used-defined)
print('MISSING='+','.join(missing) if missing else 'MISSING=none')
print('USED=%d DEFINED=%d'%(len(used),len(defined)))
PY
chk "$(grep -c 'MISSING=none' /tmp/rids_check)" 1 "R.id 引用全部有定义"
cat /tmp/rids_check | sed 's/^/       /'

echo "==== ⑤ 命令映射 + ④ 边界（只 ①②，③ 独立）===="
for s in 'brq_v5b3.txt check' 'brq_root_magisk.txt' 'brq_apply.txt' 'lsp_svc_apply.txt' 'lsp_apply.txt'; do
  chk "$([ "$(grep -c "$s" app/src/main/java/com/brq/rootassist/Actions.java)" -ge 1 ] && echo 1 || echo 0)" 1 "映射 $s"
done
python3 - <<'PY' > /tmp/all_boundary
import re
m=open('app/src/main/java/com/brq/rootassist/MainActivity.java').read()
i=m.index('private void doAll()'); body=m[i:m.index('\n    }',i)]
a=open('app/src/main/java/com/brq/rootassist/Actions.java').read()
j=a.index('case 4:'); case4=a[j:a.index('case 5:',j) if 'case 5:' in a[j:] else j+400]
s=open('app/src/main/res/values/strings.xml').read()
r=open('README.md').read()
checks={
 'doAll 含 doRoot':'doRoot()' in body,
 'doAll 含 doMagisk':'doMagisk()' in body,
 'doAll 不含 doModules':'doModules()' not in body,
 'case4 含 go':'brq_v5b3.txt go' in case4,
 'case4 含 root_magisk':'brq_root_magisk.txt' in case4,
 'case4 不含 apply':'brq_apply.txt' not in case4,
 'case4 不含 svc':'lsp_svc_apply.txt' not in case4,
 'btn_all 文案正确':'①提权 + ②Magisk' in s and '全部一键' not in s,
 'btn_modules 标独立':'（独立）' in s,
 'README ④ 不含 ③':'①→②→③ 串行' not in r and '④ 全部一键' not in r,
 'README 说明自动加载':'模块随 `device.sh up` 自动加载' in r,
}
for k,v in checks.items(): print(('PASS ' if v else 'FAIL ')+k)
print('FAILCOUNT=%d'%sum(1 for v in checks.values() if not v))
PY
cat /tmp/all_boundary | sed 's/^/       /'
chk "$(grep -c '^FAILCOUNT=0' /tmp/all_boundary)" 1 "④ 只串行 ①② / ③ 独立按键（11 项）"

echo "==== ⑥ README 提到的脚本都在 assets（V5c 属外部可选，已注明）===="
EXTERNAL='brq_v5c.txt'
python3 - "$EXTERNAL" <<'PY'
import re, os, sys
md=open('README.md').read()
names=set(re.findall(r'\b(brq_[a-z0-9_]+\.txt|lsp_[a-z_]+\.txt|brq_oneclick\.sh)\b',md))
ext=set(sys.argv[1].split(','))
have=set(os.listdir('app/src/main/assets/scripts'))
miss=sorted(names-have-ext)
print('MISSING='+','.join(miss) if miss else 'MISSING=none')
print('EXTERNAL_OK='+','.join(sorted(names&ext)))
print('MENTIONED=%d'%(len(names)))
PY
chk "$(python3 - "$EXTERNAL" <<'PY'
import re,os,sys
md=open('README.md').read()
n=set(re.findall(r'\b(brq_[a-z0-9_]+\.txt|lsp_[a-z_]+\.txt|brq_oneclick\.sh)\b',md))
h=set(os.listdir('app/src/main/assets/scripts')); e=set(sys.argv[1].split(','))
print(1 if not (n-h-e) else 0)
PY
)" 1 "README 脚本名全部有实物或已标注外部"
chk "$(grep -c '本工程 assets 故意不含 V5c' README.md)" 1 "V5c 外部依赖已写明"

echo "==== ⑦ 危险动作静态扫描（Java 层，仅实际代码）===="
# 排除：注释、提示文案（line/append/toast）、日志文件名（soft_reboot.log）
DANGER=$(grep -nE '(reboot|magiskpolicy[[:space:]]+--live|setenforce|kill[[:space:]]+-9|pkill|killall)' \
   app/src/main/java/com/brq/rootassist/*.java \
   | grep -vE '^[^:]*:[0-9]+:[[:space:]]*(\*|//)' \
   | grep -vE 'line\(|append\(|toast\(|\.log' | wc -l)
chk "$DANGER" 0 "Java 层无 reboot / kill / 策略重载实际调用"
chk "$([ "$(grep -c 'looksRooted' app/src/main/java/com/brq/rootassist/MainActivity.java)" -ge 2 ] && echo 1 || echo 0)" 1 "已 root 守卫存在（doRoot / doAll / refreshStatus）"
chk "$(grep -c 'ensureShizuku()' app/src/main/java/com/brq/rootassist/MainActivity.java)" 5 "五个入口共用 Shizuku 前置校验"

echo "==== ⑧ 构建配置 ===="
chk "$(grep -c "compileSdk 31" app/build.gradle)" 1 "compileSdk 31"
chk "$(grep -c "dev.rikka.shizuku:api" app/build.gradle)" 1 "Shizuku API 依赖"
chk "$(grep -c 'gradle-7.6.4-bin.zip' gradle/wrapper/gradle-wrapper.properties)" 1 "Gradle wrapper"
chk "$(grep -c 'assembleDebug' .github/workflows/build-apk.yml)" 1 "云编译 workflow"
chk "$([ -f .gitignore ] && echo 1 || echo 0)" 1 ".gitignore 存在"
chk "$(grep -c '^build/' .gitignore)" 1 "忽略 build/"
chk "$(grep -c '^\*.log' .gitignore)" 1 "忽略真机日志"
chk "$(grep -c 'gradle-wrapper.jar' .gitignore)" 1 "wrapper jar 不进仓库"
chk "$(grep -c 'unzip BRQ-RootAssist-Shizuku.zip' README.md)" 1 "README 写明先解压再推"

echo "==== ⑨ GitHub Actions 云编译（唯一 CI）==== "
G='.github/workflows/build-apk.yml'
chk "$(grep -c 'actions/checkout@v4' "$G")" 1 "checkout@v4"
chk "$(grep -c 'actions/setup-java@v4' "$G")" 1 "setup-java@v4"
chk "$(grep -c "java-version: '17'" "$G")" 1 "JDK 17"
chk "$(grep -c 'android-actions/setup-android@v3' "$G")" 1 "setup-android@v3"
chk "$(grep -c 'gradle/actions/setup-gradle@v3' "$G")" 1 "setup-gradle@v3"
chk "$(grep -c "gradle-version: '7.6.4'" "$G")" 1 "Gradle 7.6.4"
chk "$(grep -c 'sdkmanager --install' "$G")" 1 "安装 platform/build-tools 31"
chk "$(grep -cF 'sdk.dir=$ANDROID_HOME' "$G")" 1 "写 local.properties"
chk "$(grep -c 'assembleDebug' "$G")" 1 "编译 assembleDebug"
chk "$(grep -c 'actions/upload-artifact@v4' "$G")" 1 "上传 Artifact"
chk "$(grep -c 'workflow_dispatch' "$G")" 1 "手动触发"
chk "$(grep -cF 'branches: [ main, master ]' "$G")" 1 "main/master 双分支触发"
chk "$(grep -c 'sha256sum -c' "$G")" 2 "两枚载荷硬校验"
chk "$(grep -c '4f637f884625c563676e77fd7d71d4e97e25a86f979f675f3cd5cba5c8ea6f8f' "$G")" 1 "V5b sha 写进流水线"
chk "$(grep -c '249bd0bd1b1758cb95eb0ead5294af5a4fc51147aaa86160aba7422cbbedf324' "$G")" 1 "Magisk live sha 写进流水线"
chk "$(grep -cF 'part1' "$G")" 0 "无分片还原"
chk "$([ -f .workflow/build-apk.yml ] && echo 1 || echo 0)" 0 "Gitee 流水线已移除"
chk "$([ -f gitee-pipeline.yml.txt ] && echo 1 || echo 0)" 0 "Gitee 文案副本已移除"
chk "$([ -f github-workflow.yml.txt ] && echo 1 || echo 0)" 1 "GitHub 流水线 txt 副本"
chk "$(grep -c 'maven.aliyun.com/repository/google' build.gradle)" 2 "buildscript+allprojects 双镜像"
chk "$(grep -c "buildToolsVersion '31.0.0'" app/build.gradle)" 1 "写死 build-tools 31.0.0"
chk "$(grep -c '^\.ci-sdk/' .gitignore)" 1 "忽略 CI SDK 临时目录"
chk "$([ "$(grep -c 'GitHub Actions 云编译' README.md)" -ge 1 ] && echo 1 || echo 0)" 1 "README GitHub Actions 章节"
chk "$(grep -c '### Gitee Go 云编译' README.md)" 0 "README 已无 Gitee 章节"

echo "==== ⑩ 载荷完整进仓库（GitHub 无 10M 限制）==== "
chk "$([ -f app/src/main/assets/payload/BRQ-Magisk-live.zip ] && echo 1 || echo 0)" 1 "11.56 MiB 大包在工程内"
chk "$([ "$(wc -c < app/src/main/assets/payload/BRQ-Magisk-live.zip)" -gt 11000000 ] && echo 1 || echo 0)" 1 "大包尺寸正确"
chk "$([ -f 'BRQ-Magisk-live.zip.part1' ] || [ -f 'BRQ-Magisk-live.zip.part2' ] && echo 1 || echo 0)" 0 "工程内无分片"
chk "$([ "$(grep -c '/sdcard/Download/BRQ-Magisk-live.zip' app/src/main/assets/scripts/brq_magisk.txt)" -ge 1 ] && echo 1 || echo 0)" 1 "运行时脚本仍读设备侧已有大包"
chk "$([ "$(grep -c '直接完整传' README.md)" -ge 1 ] && echo 1 || echo 0)" 1 "README 写明大包直接传"
python3 - <<'PY' > /tmp/gh_yml_check
import yaml
d=yaml.safe_load(open('.github/workflows/build-apk.yml',encoding='utf-8'))
steps=d['jobs']['build']['steps']
uses=[s.get('uses','') for s in steps]
trig=d.get(True) or d.get('on') or {}
ok=(len(steps)>=8
    and any('checkout@v4' in u for u in uses)
    and any('setup-java@v4' in u for u in uses)
    and any('setup-gradle@v3' in u for u in uses)
    and any('upload-artifact@v4' in u for u in uses)
    and 'workflow_dispatch' in trig
    and 'push' in trig
    and any('assembleDebug' in s.get('run','') for s in steps)
    and sum('sha256sum -c' in s.get('run','') for s in steps)>=1)
print('YML_OK' if ok else 'YML_BAD')
PY
chk "$(cat /tmp/gh_yml_check)" "YML_OK" "GitHub 流水线 YAML 结构解析"

echo
echo "TOTAL pass=$pass fail=$fail"
[ "$fail" -eq 0 ]
