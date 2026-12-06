#!/bin/bash
# roll.sh NS NAME BUDGET [fix-probes options...]: apply the probe fix, wait for the rollout, report placement, memory, site.
ns=$1; name=$2; budget=$3; shift 3
python3 ~/fix-probes.py $ns $name $budget --apply "$@" | sed 's/^/  /' || exit 1
start=$(date +%s)
if ! kubectl -n $ns rollout status deploy/$name --timeout=$((budget + 180))s >/dev/null 2>&1; then
  echo "  ROLLOUT NOT FINISHED after $(( $(date +%s) - start ))s"; kubectl -n $ns get pods -l app=$name -o wide --no-headers | awk '{print "   ", $1, $2, $3, $7}'; exit 1
fi
echo "  ready after $(( $(date +%s) - start ))s on: $(kubectl -n $ns get pods -l app=$name --field-selector=status.phase=Running -o jsonpath='{range .items[*]}{.spec.nodeName} {end}')"
echo "  memory: $(kubectl top nodes --no-headers | awk '{printf "%s %s  ", $1, $5}')"
echo "  site: $(curl -s -m 15 -o /dev/null -w '%{http_code}' https://spendingbetter.com/react-webapp/) $(curl -s -m 15 -o /dev/null -w '%{http_code}' https://spendingbetter.com/api/csrf)"
