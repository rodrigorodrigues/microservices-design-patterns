#!/bin/bash
# own-sa-roll.sh <deployment>...: switch each to its own ServiceAccount, one at a time; stop at the first failure.
for d in "$@"; do
  echo "== $d"
  python3 ~/own-sa.py $d --apply | sed 's/^/  /' || exit 1
  start=$(date +%s)
  if ! kubectl rollout status deploy/$d --timeout=8m >/dev/null 2>&1; then
    echo "  ROLLOUT NOT FINISHED after $(( $(date +%s) - start ))s"; kubectl get pods -l app=$d -o wide --no-headers | awk '{print "   ", $1, $2, $3, $7}'; exit 1
  fi
  p=$(kubectl get pods -l app=$d --field-selector=status.phase=Running --sort-by=.metadata.creationTimestamp -o jsonpath='{.items[-1].metadata.name}')
  id=$(kubectl exec $p -c istio-proxy -- pilot-agent request GET certs 2>/dev/null | grep -oE 'spiffe://[^"]+' | sort -u | head -1)
  echo "  ready after $(( $(date +%s) - start ))s on $(kubectl get pod $p -o jsonpath='{.spec.nodeName}') as $id"
  echo "  site: $(curl -s -m 15 -o /dev/null -w '%{http_code}' https://spendingbetter.com/react-webapp/) | memory: $(kubectl top nodes --no-headers | awk '{printf "%s %s  ", $1, $5}')"
done
