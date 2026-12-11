#!/usr/bin/env bash
# 根据当前 tag 生成 Release 正文：通用模板 + CHANGELOG 里对应版本的条目。
# 由 .github/workflows/android.yml 的 “Prepare release body” 步骤调用。
#
# 输出 release-body.md 到当前工作目录（= GITHUB_WORKSPACE 根），
# 供 softprops/action-gh-release 的 body_path 读取。
#
# 设计目标：无论 CHANGELOG 是否存在、是否命中该 tag，都产出一个非空文件，
# 绝不因为取不到正文而中断发版。
set -euo pipefail

TAG="${GITHUB_REF_NAME:-}"
OUT="${RELEASE_BODY_OUT:-release-body.md}"
TPL=".github/release-template.md"
CH="CHANGELOG.md"

if [ -z "$TAG" ]; then
  echo "GITHUB_REF_NAME 为空，无法判断版本，写入占位正文" >&2
  printf '# 穿云\n\n（未取到版本号，正文请手动补）\n' > "$OUT"
  exit 0
fi

# v2.0.8-android -> 2.0.8；同时兼容不带 -android 的 tag
ALIAS="${TAG#v}"
ALIAS="${ALIAS%-android}"

SEC="$(mktemp)"
trap 'rm -f "$SEC"' EXIT

# 从 CHANGELOG 里截取 “## <tag>” 标题下的内容，直到下一个 “## ” 标题
if [ -f "$CH" ]; then
  awk -v t1="$TAG" -v t2="$ALIAS" '
    function norm(s){ gsub(/[#[:space:]]/,"",s); sub(/^v/,"",s); sub(/-android$/,"",s); return s }
    cap==0 && /^##[[:space:]]/ {
      if (norm($0)==norm(t1) || norm($0)==norm(t2)) cap=1
      next
    }
    cap==1 && /^##[[:space:]]/ { exit }
    cap==1 { print }
  ' "$CH" > "$SEC" || true
fi

# 先落通用模板；没有模板就退到只有标题
if [ -f "$TPL" ]; then
  cp "$TPL" "$OUT"
else
  printf '# 穿云 %s\n' "$TAG" > "$OUT"
fi

# 用版本条目替换占位标记；没有条目就删掉标记行，避免留下占位符
if [ -s "$SEC" ]; then
  awk -v snip="$SEC" '
    /<!--[[:space:]]*CHANGELOG[[:space:]]*-->/ {
      print "### 这一版的变化"
      print ""
      while ((getline line < snip) > 0) print line
      close(snip); next
    }
    { print }
  ' "$OUT" > "$OUT.tmp" && mv "$OUT.tmp" "$OUT"
else
  awk '!/<!--[[:space:]]*CHANGELOG[[:space:]]*-->/ { print }' "$OUT" > "$OUT.tmp" && mv "$OUT.tmp" "$OUT"
fi

[ -s "$OUT" ] || printf '# 穿云 %s\n' "$TAG" > "$OUT"
echo "release body -> $OUT ($(wc -l < "$OUT") 行)"
