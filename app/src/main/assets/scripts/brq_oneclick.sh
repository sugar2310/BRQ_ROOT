#!/system/bin/sh
# =====================================================================
# BRQ-AN00 一键编排：提权(若需要) → Magisk live → Zygisk / LSPosed
#
# 用法 A（手机「运行命令」，shell 域）：
#   sh /sdcard/Download/brq_oneclick.sh
# 用法 B（App 内）：由 brq_launch.sh 设好 ASSET_DIR 后调用本脚本
# 用法 C（内部）：sh brq_oneclick.sh stage2   ← 只由 stage1 经 hu 调用，别手敲
#
# 设计要点（都来自真机踩坑）：
#  1) 幂等：已达标就 SKIP。★ 已 live root 时绝不重跑 go —— brq_v5b3.txt
#     的 do_check 会 kill -9 匹配 cve43499-hold 的进程，那就是 keeper。
#  2) stage2 经 hu 在 relay 侧执行：up / fix 会停 zygote，终端 App 会被杀，
#     但 relay 独立常驻，脚本能跑完。这与 device.sh up 的既有做法一致。
#  3) 所有输出 tee -a 到 /data/local/tmp/brq_oneclick.log + 每步 sync；
#     stage2 是同一脚本被 hu 二次执行，只在 stage1 截断日志，避免丢现场；
#     黑屏/被杀后重开仍能 cat 到完整现场（run8 全 0 的教训）。
#  4) 载荷统一补齐到 /sdcard/Download/ 下，三份既有脚本的路径常量原样不动。
#  5) Zygisk 两条路线都支持：装了 Zygisk Next 就走 zn（standalone 隐藏），
#     没装就走 fix（内置）。zygisk_ready() 对两者都判达标，绝不误删 ZN。
# =====================================================================

LOG=/data/local/tmp/brq_oneclick.log
D=/sdcard/Download
ASSET_DIR=${ASSET_DIR:-$D}
HU=/dev/.hagisk_dev/hu
BIN=$D/V5/cve-2026-43499
ZIP=$D/BRQ-Magisk-live.zip
V5=$D/brq_v5b3.txt
MAG=$D/brq_magisk.txt
ZYG=$D/brq_zygisk.txt
SHA=4f637f884625c563676e77fd7d71d4e97e25a86f979f675f3cd5cba5c8ea6f8f

MYSELF=$0
case "$MYSELF" in
  /*) ;;
  *)  MYSELF=$(readlink -f "$MYSELF" 2>/dev/null) || MYSELF=$0 ;;
esac

# 只在 stage1 截断；stage2 是同一脚本被 hu 再次执行，绝不能清空已写内容
if [ "${1:-}" != "stage2" ]; then
  : > "$LOG" 2>/dev/null || true
fi

out()  { printf '%s\n' "$*" | tee -a "$LOG" 2>/dev/null; sync 2>/dev/null; }
step() { out ""; out "=== [$(date '+%H:%M:%S')] $* ==="; }
ok()   { out "[OK]   $*"; }
warn() { out "[WARN] $*"; }
fail() { out "[FAIL] $*"; out "日志: $LOG"; exit 1; }

have_root() {
  [ -x "$HU" ] || return 1
  "$HU" -c id 2>/dev/null | grep -q 'uid=0'
}

magisk_ready() {
  [ -x /debug_ramdisk/magisk ] || return 1
  /debug_ramdisk/magisk -v 2>/dev/null | grep -q '31.1' || return 1
  [ -n "$(pidof magiskd 2>/dev/null)" ]
}

# 两条路线都算达标：内置(zygisk=1) 或 Zygisk Next(zygisk=0 + ZN 模块在)。
# 不能只认 value=1 —— 那样 App 一键会把用户选的 ZN 误判为未就绪、跑 fix 删掉它。
zygisk_ready() {
  magisk_ready || return 1
  [ -f /data/adb/lspd/config ] || return 1
  # 模块合并完成后 modules_update 整个目录消失
  [ ! -d /data/adb/modules_update ] || return 1
  _z=$(/debug_ramdisk/magisk --sqlite \
    "SELECT key,value FROM settings WHERE key='zygisk'" 2>/dev/null)
  case "$_z" in
    *value=1*) return 0 ;;
    *value=0*)
      for _d in /data/adb/modules/*; do
        [ -f "$_d/module.prop" ] || continue
        grep -qi 'Zygisk Next\|ZygiskSU\|id=zygisksu\|id=zygisk_next' \
          "$_d/module.prop" && return 0
      done
      return 1 ;;
  esac
  return 1
}

need_file() {
  _src=$1; _dst=$2
  [ -f "$_dst" ] && return 0
  [ -f "$_src" ] || fail "缺载荷 $_src"
  [ "$_src" = "$_dst" ] && fail "载荷缺失且源=目标: $_dst"
  cp "$_src" "$_dst" || fail "cp $_src -> $_dst 失败"
  ok "补齐 $_dst"
}

ensure_assets() {
  mkdir -p "$D" "$D/V5" "$D/brq_logs" || fail "无法创建 $D"
  need_file "$ASSET_DIR/brq_v5b3.txt"          "$V5"
  need_file "$ASSET_DIR/brq_magisk.txt"        "$MAG"
  need_file "$ASSET_DIR/brq_zygisk.txt"        "$ZYG"
  need_file "$ASSET_DIR/cve-2026-43499"        "$BIN"
  need_file "$ASSET_DIR/BRQ-Magisk-live.zip"   "$ZIP"
  _h=$(sha256sum "$BIN" 2>/dev/null | cut -d' ' -f1)
  [ "$_h" = "$SHA" ] || fail "cve.so sha 不匹配（拿到旧包？）: ${_h:-无sha256sum}"
  ok "载荷校验通过 (V5b)"
}

# ---------------------------------------------------------------------
# stage2：只在 relay 侧执行。up / fix 会停 zygote，但 relay 不受影响。
# ---------------------------------------------------------------------
stage2() {
  step "3/4  Magisk 31.1 live 安装"
  if magisk_ready; then
    ok "Magisk 已 live（跳过 up，避免重复停 zygote）"
  else
    out "---- prepare ----"
    sh "$MAG" prepare 2>&1 | tee -a "$LOG"
    out "---- up（会停 zygote，终端被杀属正常）----"
    sh "$MAG" up 2>&1 | tee -a "$LOG"
    sleep 3
    magisk_ready || fail "Magisk 未就绪，看 $LOG"
    ok "Magisk live 就绪"
  fi

  step "4/4  Zygisk / LSPosed"
  if zygisk_ready; then
    ok "Zygisk + LSPosed 已就绪（跳过 fix）"
  else
    _zn=0
    for _d in /data/adb/modules/* /data/adb/modules_update/*; do
      [ -f "$_d/module.prop" ] || continue
      grep -qi 'Zygisk Next\|ZygiskSU\|id=zygisksu\|id=zygisk_next' \
        "$_d/module.prop" && _zn=1
    done
    if [ "$_zn" = 1 ]; then
      out "---- 检测到 Zygisk Next -> 走 zn（standalone，不切内置）----"
      sh "$ZYG" zn 2>&1 | tee -a "$LOG"
    else
      out "---- inspect ----"
      sh "$ZYG" inspect 2>&1 | tee -a "$LOG"
      out "---- fix（内置 Zygisk：完整重建 magiskd）----"
      sh "$ZYG" fix 2>&1 | tee -a "$LOG"
    fi
    # lspd 要等 zygisk 注入 zygote 后才起，最多等 60 秒
    _i=0
    while [ "$_i" -lt 12 ]; do
      zygisk_ready && break
      sleep 5
      _i=$((_i + 1))
    done
    if zygisk_ready; then
      ok "Zygisk + LSPosed 就绪"
    else
      warn "fix 后仍未全部达标（lspd 可能延迟）；重开 App 后跑『状态』再看，别强制重启"
    fi
  fi

  step "状态速览"
  sh "$MAG" status 2>&1 | tee -a "$LOG"
  sh "$ZYG" probe  2>&1 | tee -a "$LOG"
  out ""
  out "==================== DONE ===================="
  out "内核 uptime: $(cut -d' ' -f1 /proc/uptime)（递增 = 没硬重启）"
  out "完整日志: $LOG"
}

# ---------------------------------------------------------------------
# stage1：前台（shell 域 / App 的 root 后端），负责补齐 + 必要时提权
# ---------------------------------------------------------------------
stage1() {
  step "0/4  载荷补齐  (ASSET_DIR=$ASSET_DIR)"
  ensure_assets

  step "1/4  提权状态检查"
  out "★ 已 live root 时绝不重跑 go：do_check 会 kill keeper(cve43499-hold)"
  if have_root; then
    ok "已 live root -> 跳过提权"
  else
    warn "无 live root -> 执行 brq_v5b3.txt go（必须在 shell 域前台）"
    sh "$V5" go 2>&1 | tee -a "$LOG"
    sleep 2
    have_root || fail "提权未成功：看 /data/local/tmp/runN.log。CFI 概率 miss 就重启后重试，别同 boot 重跑"
    ok "提权成功，hu 可用"
  fi

  step "2/4  把后续阶段交给 relay 侧（抗 zygote 重启）"
  out "stage2 的输出实时写入 $LOG，App 会自动轮询显示"
  # 丢弃 hu 回传：stage2 内部已 tee -a 落盘，再 tee 一次会重复
  "$HU" sh "$MYSELF" stage2 > /dev/null 2>&1
  RC=$?
  [ "$RC" -eq 0 ] || fail "stage2 rc=$RC（看 $LOG 里的 [FAIL] 行）"
  out ""
  out "stage1 结束。若中途终端被杀，重开后: cat $LOG"
}

case "${1:-}" in
  stage2) stage2 ;;
  *)      stage1 ;;
esac
