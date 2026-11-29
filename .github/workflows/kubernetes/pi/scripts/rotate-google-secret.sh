#!/bin/bash
# Put a new Google OAuth client secret into authentication-service (its ConfigMap application.yaml, the only place it lives),
# without the value ever being printed. Run it yourself:  bash ~/rotate-google-secret.sh
set -euo pipefail
read -r -s -p "New Google client secret: " NEW; echo
[ -n "$NEW" ] || { echo "empty value, nothing changed"; exit 1; }
umask 077
B=~/k8s-files/backup-cm-authentication-service-$(date +%Y%m%d%H%M%S).yml
kubectl get cm authentication-service -o yaml > "$B"
echo "ConfigMap backed up to $B (contains the old secret; delete it once the new one works)"
NEW="$NEW" python3 - <<"PY"
import json, os, re, subprocess
new = os.environ["NEW"]
cm = json.loads(subprocess.check_output(["kubectl", "get", "cm", "authentication-service", "-o", "json"]))
y = cm["data"]["application.yaml"]
y2, n = re.subn(r"(client-secret:\s*)(\S+)", lambda m: m.group(1) + new, y)
if n == 0:
    raise SystemExit("no client-secret line found, nothing changed")
cm["data"]["application.yaml"] = y2
for k in ("resourceVersion", "uid", "creationTimestamp", "managedFields"):
    cm["metadata"].pop(k, None)
cm["metadata"].get("annotations", {}).pop("kubectl.kubernetes.io/last-applied-configuration", None)
subprocess.run(["kubectl", "replace", "-f", "-"], input=json.dumps(cm), text=True, check=True, stdout=subprocess.DEVNULL)
print(f"ConfigMap: replaced {n} client-secret value(s)")
PY
unset NEW
echo "restarting authentication-service..."
kubectl rollout restart deploy/authentication-service >/dev/null
kubectl rollout status deploy/authentication-service --timeout=8m | tail -1
echo "Now test Sign in with Google on spendingbetter.com. If it works, delete the old secret(s) in Google Cloud Console."
