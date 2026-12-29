#!/usr/bin/env bash
# 把旁边的主仓切到本次发版要用的核心版本（release.yml 用；会动主仓工作区，本地别随手跑）。
#
# 版本取仓库根的 core-ref 文件：主仓的一个提交号或 tag。两仓发版节奏不同，所以由本仓自己钉，
# 不跟随主仓的发布。提交必须已在主仓 main 上——安装包按 GPL 分发，对应源码要能公开取到。
#
# 用法：scripts/checkout-core.sh <主仓目录> [ref]
#   给了 ref 就用它（手动构建验证别的分支 / 提交），不要求在 main 上。
# 成功时最后一行输出版本描述，如 `v0.137.0-beta.3-5-g1a2b3c4d`。
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
core="${1:?用法: $0 <主仓目录> [ref]}"
override="${2:-}"

if [[ -n "$override" ]]; then
    want="$override"
else
    [[ -f "$root/core-ref" ]] || { echo "::error::缺 core-ref 文件" >&2; exit 1; }
    want="$(sed -e 's/#.*//' -e 's/[[:space:]]//g' "$root/core-ref" | grep -m1 . || true)"
    [[ -n "$want" ]] || { echo "::error::core-ref 里没有写版本" >&2; exit 1; }
fi

sha=""
for r in "$want" "origin/$want"; do
    sha="$(git -C "$core" rev-parse --verify --quiet "$r^{commit}")" && break
done
[[ -n "$sha" ]] || { echo "::error::主仓里找不到 $want（提交还没推送？）" >&2; exit 1; }

if [[ -z "$override" ]] && ! git -C "$core" merge-base --is-ancestor "$sha" origin/main; then
    echo "::error::core-ref 指定的 $want 不在主仓 main 上" >&2
    exit 1
fi

git -C "$core" checkout --quiet --detach "$sha"
git -C "$core" describe --tags --always --abbrev=8 --match 'v*' "$sha"
