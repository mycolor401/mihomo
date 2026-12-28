#!/usr/bin/env bash
# 校验 .so 的 ELF LOAD 段对齐是否满足 16KB 页大小（Android 15+ / 16KB 设备）。
#
# 为什么要查：NDK r27 默认链接对齐不是 16KB，gomobile 产出的 libgojni.so
# 段对齐可能还是 4KB —— 在 16KB 页设备上装不上或直接崩。升 r28 + 链接参数
# 之后用这个脚本兜底，不达标 CI 直接红，别等发版后用户反馈。
#
# 用法: check-16kb.sh <file.so> [更多 .so ...]
set -u

fail=0
for so in "$@"; do
  # readelf -lW 输出 LOAD 行最后一列是段对齐（十六进制，如 0x4000）
  aligns=$(readelf -lW "$so" 2>/dev/null | awk '$1=="LOAD"{print $NF}' | sort -u | tr '\n' ' ' )
  if [ -z "$aligns" ]; then
    echo "FAIL $so: 读不到 LOAD 段（不是有效的 ELF？）"
    fail=1
    continue
  fi
  bad=0
  for a in $aligns; do
    # 对齐值必须是 16384（0x4000）的整数倍
    if [ $((a % 16384)) -ne 0 ]; then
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
