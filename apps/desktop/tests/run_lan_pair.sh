#!/usr/bin/env bash
# 只在两个临时网络命名空间中运行，测试数据和密钥随进程退出清理。
set -euo pipefail
umask 077
seconds=${QIANLIMU_TEST_SECONDS-4}
[[ "$seconds" =~ ^[1-9][0-9]{0,2}$ ]] && ((seconds >= 4 && seconds <= 600)) ||
  { echo "QIANLIMU_TEST_SECONDS 仅支持 4 到 600 的整数" >&2; exit 2; }
rounds=${QIANLIMU_TEST_ROUNDS-1}
file_kib=${QIANLIMU_TEST_FILE_KIB-128}
[[ "$rounds" =~ ^[1-9][0-9]?$ ]] && ((rounds <= 60)) ||
  { echo "QIANLIMU_TEST_ROUNDS 仅支持 1 到 60 的整数" >&2; exit 2; }
[[ "$file_kib" =~ ^[1-9][0-9]{2,4}$ ]] && ((file_kib >= 128 && file_kib <= 32768)) ||
  { echo "QIANLIMU_TEST_FILE_KIB 仅支持 128 到 32768 的整数" >&2; exit 2; }
((rounds * file_kib <= 128 * 1024)) ||
  { echo "联测文件总量上限为 128 MiB，另计每轮尾块" >&2; exit 2; }
[[ ${QIANLIMU_TEST_DELAY-0} =~ ^[01]$ && ${QIANLIMU_TEST_LOSS-0} =~ ^[01]$ ]] ||
  { echo "延迟和丢包开关仅支持 0 或 1" >&2; exit 2; }
[[ ${QIANLIMU_TEST_IPV6-0} =~ ^[01]$ ]] ||
  { echo "QIANLIMU_TEST_IPV6 仅支持 0 或 1" >&2; exit 2; }
exe=$(realpath "${1:-build/linux/x86_64/release/lan_pair_test}")
[[ -x "$exe" ]] || { echo "请先构建 lan_pair_test" >&2; exit 1; }
dir=$(mktemp -d /tmp/qianlimu-pair.XXXXXXXX)
trap '[[ "$dir" == /tmp/qianlimu-pair.???????? ]] && rm -rf -- "$dir"' EXIT
cd "$dir"
timeout --kill-after=5 "$((seconds + 56))" unshare --net bash -euo pipefail -s -- "$exe" <<'HOST'
ip link set lo up
ip link add qlm-host type veth peer name qlm-client
ip link set qlm-host up
if [[ "${QIANLIMU_TEST_IPV6:-0}" == 1 ]]; then
  ip -6 addr add 2001:db8:514c:4d::1/64 dev qlm-host nodad
else
  ip -4 addr add 192.0.2.1/30 dev qlm-host
fi
# 只在本次创建的虚拟网卡上模拟延迟和丢包，不改宿主机网卡。
netem=()
if [[ "${QIANLIMU_TEST_DELAY:-0}" == 1 ]]; then netem+=(delay 10ms 2ms); fi
if [[ "${QIANLIMU_TEST_LOSS:-0}" == 1 ]]; then netem+=(loss 0.5%); fi
if ((${#netem[@]})); then tc qdisc add dev qlm-host root netem "${netem[@]}"; fi

# 等对端完成隔离再移动网卡，避免将其错误地接入其他网络。
unshare --net bash -euo pipefail -c '
  ip link set lo up
  touch isolated
  until ip link show qlm-client &>/dev/null; do sleep 0.02; done
  ip link set qlm-client up
  if [[ "${QIANLIMU_TEST_IPV6:-0}" == 1 ]]; then
    ip -6 addr add 2001:db8:514c:4d::2/64 dev qlm-client nodad
  else
    ip -4 addr add 192.0.2.2/30 dev qlm-client
  fi
  if (($# > 1)); then tc qdisc add dev qlm-client root netem "${@:2}"; fi
  exec "$1" client
' client "$1" "${netem[@]}" &
client=$!
trap 'kill "$client" 2>/dev/null || true; wait "$client" 2>/dev/null || true' EXIT
until [[ -e isolated ]]; do kill -0 "$client"; sleep 0.02; done
ip link set qlm-client netns "$client"
"$1" host
wait "$client"
trap - EXIT
HOST
