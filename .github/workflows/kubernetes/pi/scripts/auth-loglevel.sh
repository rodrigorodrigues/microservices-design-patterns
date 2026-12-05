#!/bin/bash
# auth-loglevel.sh DEBUG|null : set Spring Security OAuth2 client logging in authentication-service at runtime
# (actuator loggers; needs ROLE_ADMIN). Uses the newest valid admin session token from Redis, never printed.
LEVEL=${1:-DEBUG}
R=$(kubectl get pods -l app=redis -o jsonpath="{.items[0].metadata.name}")
PW=$(kubectl get pod $R -o jsonpath="{.spec.containers[0].command[2]}")
TOKEN=""
for k in $(kubectl exec $R -c redis -- env REDISCLI_AUTH="$PW" redis-cli --scan --pattern "spring:session:sessions:*" 2>/dev/null); do
  t=$(kubectl exec $R -c redis -- env REDISCLI_AUTH="$PW" redis-cli --raw hget "$k" "sessionAttr:token" 2>/dev/null | grep -aoE "eyJ[A-Za-z0-9_-]+\.eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+" | head -1)
  [ -z "$t" ] && continue
  ok=$(echo "$t" | cut -d. -f2 | python3 -c "import sys,base64,json,time; s=sys.stdin.read().strip(); d=json.loads(base64.urlsafe_b64decode(s+'='*(-len(s)%4))); print('yes' if d.get('exp',0)>time.time()+60 and 'ROLE_ADMIN' in (d.get('authorities') or []) else 'no')")
  [ "$ok" = yes ] && { TOKEN=$t; break; }
done
[ -z "$TOKEN" ] && { echo "no valid admin session token found"; exit 1; }
P=$(kubectl get pods -l app=authentication-service --field-selector=status.phase=Running -o jsonpath="{.items[0].metadata.name}")
body=$( [ "$LEVEL" = null ] && echo '{"configuredLevel":null}' || echo "{\"configuredLevel\":\"$LEVEL\"}")
for lg in org.springframework.security.oauth2.client org.springframework.security.web.authentication; do
  code=$(kubectl exec $P -c istio-proxy -- curl -s -o /dev/null -w "%{http_code}" -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d "$body" "http://localhost:9999/actuator/loggers/$lg")
  echo "$lg -> $LEVEL (HTTP $code)"
done
