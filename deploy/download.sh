#!/usr/bin/env bash
# 留光 · 下载安装脚本
#
# 作用：把仓库里最新的 `deploy/lumo.sh` 下载到 /srv/lumo/lumo.sh（首次下载到 ~/lumo.sh），省得每次去翻那条 curl 命令。
#
# 用法：
#   ./下载lumo安装脚本               # 下到 /srv/lumo/lumo.sh
#   ./下载lumo安装脚本 /tmp/x.sh      # 下到指定位置
#   ./下载lumo安装脚本 --check        # 只比较本地与远端是否一致，不覆盖
#
# 为什么不是一个简单的 curl：raw.githubusercontent.com 在国内经常连不上
# （报 Connection reset / 000），所以这里按「GitHub API → raw → 加速镜像」的顺序逐个试，
# 拿到文件后还会校验它确实是个 bash 脚本，不是某个镜像返回的错误页。

set -uo pipefail

REPO="RyanOhhhhhh/Lumo"
BRANCH="main"
REMOTE_PATH="deploy/lumo.sh"
DEST="${HOME}/lumo.sh"
if [[ -f /srv/lumo/lumo.sh ]]; then DEST=/srv/lumo/lumo.sh; fi
CHECK_ONLY=0

case "${1:-}" in
  --check) CHECK_ONLY=1;;
  "" ) ;;
  * ) DEST="$1";;
esac

green() { printf '\033[1;32m  ok\033[0m %s\n' "$*"; }
warn()  { printf '\033[1;33m  !\033[0m %s\n' "$*"; }
err()   { printf '\033[1;31m  x\033[0m %s\n' "$*" >&2; }

md5of() { md5sum "$1" 2>/dev/null | awk '{print $1}'; }

SOURCES_LABEL=(
  "GitHub API"
  "raw.githubusercontent.com"
  "gh-proxy 加速"
  "jsDelivr CDN"
)
SOURCES_URL=(
  "https://api.github.com/repos/${REPO}/contents/${REMOTE_PATH}?ref=${BRANCH}"
  "https://raw.githubusercontent.com/${REPO}/${BRANCH}/${REMOTE_PATH}"
  "https://gh-proxy.com/https://raw.githubusercontent.com/${REPO}/${BRANCH}/${REMOTE_PATH}"
  "https://cdn.jsdelivr.net/gh/${REPO}@${BRANCH}/${REMOTE_PATH}"
)

fetch() {  # $1=url  $2=outfile
  local url="$1" out="$2"
  curl -fsSL --connect-timeout 8 --max-time 40 \
    -H 'Accept: application/vnd.github.raw' \
    -H 'Cache-Control: no-cache' \
    "$url" -o "$out"
}

looks_like_script() {
  [ -s "$1" ] && head -n 1 "$1" | grep -q 'bash' && grep -q -- '--mode install' "$1"
}

TMP="$(mktemp /tmp/lumo-dl.XXXXXX)"
trap 'rm -f "$TMP"' EXIT

echo
echo "  下载留光安装脚本（${REPO}@${BRANCH}/${REMOTE_PATH}）"
echo

GOT=""
for i in "${!SOURCES_URL[@]}"; do
  printf '  试 %-24s ... ' "${SOURCES_LABEL[$i]}"
  : > "$TMP"
  if fetch "${SOURCES_URL[$i]}" "$TMP" && looks_like_script "$TMP"; then
    echo "成功（$(wc -c < "$TMP" | tr -d ' ') 字节）"
    GOT="${SOURCES_LABEL[$i]}"
    break
  fi
  echo "不行"
done

if [ -z "$GOT" ]; then
  echo
  err "四个来源都没拿到文件。常见原因："
  echo "    · 机器完全连不上 GitHub（公司网/防火墙）→ 换手机热点，或从本机 scp 一份过来"
  echo "    · 仓库被改回私有 → 需要带 token 才能下载"
  echo
  echo "  手动办法（在本机 Windows 上）："
  echo "    scp -i C:\\Users\\96470\\.ssh\\id_ed25519_n100 D:\\留光\\deploy\\lumo.sh lumo@192.168.31.26:/srv/lumo/lumo.sh"
  exit 1
fi

NEW_MD5="$(md5of "$TMP")"

if [ "$CHECK_ONLY" -eq 1 ]; then
  if [ -f "$DEST" ]; then
    OLD_MD5="$(md5of "$DEST")"
    echo
    echo "  本地：$DEST"
    echo "    md5 $OLD_MD5"
    echo "  远端：$GOT"
    echo "    md5 $NEW_MD5"
    [ "$OLD_MD5" = "$NEW_MD5" ] && green "两边一致，不用更新" || warn "不一致，可以再跑一次（不带 --check）覆盖"
  else
    warn "本地还没有 $DEST，直接跑一次（不带 --check）就会下下来"
  fi
  exit 0
fi

mv -f "$TMP" "$DEST"
chmod 755 "$DEST"
trap - EXIT

echo
green "已保存到 $DEST"
echo "    md5  $NEW_MD5"
echo "    来源 $GOT"
echo
echo "  接着可以做："
echo "    ./下载lumo安装脚本            # 以后想再拿最新版，直接跑这个"
echo "    LUMO_NO_SUDO=1 bash $DEST --mode update          # 升级到最新镜像"
echo "    LUMO_NO_SUDO=1 bash $DEST                        # 打开菜单（安装/升级/备份/恢复/卸载）"
echo
