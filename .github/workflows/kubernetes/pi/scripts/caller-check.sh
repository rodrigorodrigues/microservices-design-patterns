#!/bin/bash
# Dry-run results of the allowed-callers policies (istio-allowed-callers.yml): per service, requests the policy would
# allow / would deny since the pod started. would-deny > 0 means a caller is missing from the policy (or is unwanted);
# the sidecar access log shows who: kubectl logs deploy/<app> -c istio-proxy | grep shadow   (or check Kiali).
printf "%-16s %12s %12s\n" service would-allow would-deny
for a in kotlin-service user-service person-service go-service python-service quarkus-service rust-service dotnet-service php-service; do
  s=$(kubectl exec deploy/$a -c istio-proxy -- pilot-agent request GET stats 2>/dev/null)
  printf "%-16s %12s %12s\n" $a $(echo "$s" | grep "istio_dry_run_allow_.shadow_allowed" | awk -F": " "{t+=\$2} END {print t+0}") $(echo "$s" | grep "istio_dry_run_allow_.shadow_denied" | awk -F": " "{t+=\$2} END {print t+0}")
done
