#!/usr/bin/env bash
# 校验 .so 的 ELF LOAD 段对齐是否满足 16KB 页大小（Android 15+ / 16KB 设备）。
#
# 为什么要查：NDK r27 默认链接对齐不是 16KB，gomobile 产出的 libgojni.so
# 段对齐可能还是 4KB —— 在 16KB 页设备上装不上或直接崩。升 r28 + 链接参数
# 之后用这个脚本兜底，不达标 CI 直接红，别等发版后用户反馈。
#
# 用法: check-16kb.sh <file.so> [更多 .so ...]
# 无参数必须失败：CI 里 find 没找到 .so 时 xargs 会以无参数调用本脚本，
# 静默 exit 0 等于校验门假绿（AAR/APK 里一个 .so 都没有也过）。
set -u

if [ "$#" -eq 0 ]; then
  echo "FAIL: 没有传入任何 .so（用法: check-16kb.sh <file.so> [...]）" >&2
  exit 1
fi

fail=0
for so in "$@"; do
  # 先单独捕获 readelf 输出并查退出码：损坏 ELF 时 readelf 可能已打印部分
  # LOAD 行再报错，管道里只看最后一截会把残缺结果当正常。
  if ! phdr=$(readelf -lW "$so" 2>/dev/null); then
    echo "FAIL $so: readelf 读取失败（不是有效的 ELF？）"
    fail=1
    continue
  fi
  # readelf -lW 输出 LOAD 行最后一列是段对齐（十六进制，如 0x4000）
  aligns=$(printf '%s\n' "$phdr" | awk '$1=="LOAD"{print $NF}' | sort -u | tr '\n' ' ')
  if [ -z "$aligns" ]; then
    echo "FAIL $so: 读不到 LOAD 段（不是有效的 ELF？）"
    fail=1
    continue
  fi
  bad=0
  for a in $aligns; do
    # 先校验格式再进算术求值，避免异常 token 被 bash 当变量/表达式。
    case "$a" in
      0x[0-9a-fA-F]*) ;;
      *) bad=1; continue ;;
    esac
    # 对齐值必须 >=16384 且是 16384（0x4000）的整数倍；
    # 只查 % 会放过 align=0（0 % 16384 == 0），与官方判据不一致。
    if [ "$((a))" -lt 16384 ] || [ $((a % 16384)) -ne 0 ]; then
      bad=1
    fi
  done
  if [ "$bad" -ne 0 ]; then
    echo "FAIL $so: LOAD 对齐 $aligns 不是 16KB 对齐"
    fail=1
  else
    echo "OK   $so: LOAD 对齐 $aligns"
  fi
done
exit $fail
