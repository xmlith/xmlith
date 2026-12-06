#!/usr/bin/env bash
# Virtualization status for the dedicated-host checks (tools/host-info.sh, tools/qualification-preflight.sh).
# Prints exactly one line and always exits 0; the printed value is the contract:
#   none               systemd-detect-virt is available and reports no virtualization by its documented contract
#                      (prints "none" and exits non-zero);
#   <technology>       it reports a virtual machine or container (exit 0 and one word, e.g. kvm, vmware, docker);
#   unknown (<reason>) anything else: detector unavailable, empty or multi-line output, "none" with exit 0, another
#                      exit status. Bare metal is never assumed (fail closed).
# The detector is taken from PATH only; there is no override.
#   tools/virt-status.sh
set -u
if ! command -v systemd-detect-virt >/dev/null 2>&1; then
  echo "unknown (systemd-detect-virt unavailable)"; exit 0
fi
out=$(systemd-detect-virt 2>/dev/null); rc=$?
case "$out" in
  *[![:alnum:]_-]*|'') echo "unknown (systemd-detect-virt exit $rc, unexpected output '${out//$'\n'/ }')"; exit 0 ;;
esac
if [ "$rc" = 0 ] && [ "$out" != none ]; then
  echo "$out"
elif [ "$rc" != 0 ] && [ "$out" = none ]; then
  echo none
else
  echo "unknown (systemd-detect-virt exit $rc, output '$out')"
fi
exit 0
