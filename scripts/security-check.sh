#!/bin/bash
# Black-box security regression checks against a running DroidLab server.
#
#   DEVICE_LAB_URL=http://localhost:8000 DEVICE_LAB_TOKEN=... scripts/security-check.sh [--heavy]
#
# Run it with NOTHING allowlisted in the foreground (e.g. the home screen): the scope checks expect 403s.
# --heavy adds 30 MB uploads and a 200-connection slowloris (fine over adb forward, slow over a tunnel).
# With ANDROID_SERIAL set (adb available) it also checks listening sockets and logcat for the token.
# Nothing here taps the screen or installs anything; the only install attempts are rejected garbage.
set -u
U=${DEVICE_LAB_URL:?set DEVICE_LAB_URL}; T=${DEVICE_LAB_TOKEN:?set DEVICE_LAB_TOKEN}
A="Authorization: Bearer $T"
HEAVY=0; [ "${1:-}" = "--heavy" ] && HEAVY=1
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
PASS=0; FAIL=0
code() { curl -s -m 60 -o /dev/null -w '%{http_code}' "$@"; }
check() { if [ "$2" = "$3" ]; then PASS=$((PASS+1)); echo "PASS  $1 -> $3"; else FAIL=$((FAIL+1)); echo "FAIL  $1 -> got $3, expected $2"; fi; }
alive() { [ "$(code "$U/")" = "200" ] && echo ok || echo "NOT ANSWERING"; }

echo "== authentication =="
check "no header"                 401 "$(code "$U/status")"
check "right token (control)"     200 "$(code -H "$A" "$U/status")"
check "lowercase scheme"          401 "$(code -H "Authorization: bearer $T" "$U/status")"
check "token + extra char"        401 "$(code -H "Authorization: Bearer ${T}x" "$U/status")"
check "token truncated"           401 "$(code -H "Authorization: Bearer ${T:0:${#T}-1}" "$U/status")"
check "double space"              401 "$(code -H "Authorization: Bearer  $T" "$U/status")"
check "case-flipped token"        401 "$(code -H "Authorization: Bearer $(echo "$T" | tr 'a-zA-Z' 'A-Za-z')" "$U/status")"
check "Basic scheme"              401 "$(code -H "Authorization: Basic $(printf ':%s' "$T" | base64)" "$U/status")"
check "token in query"            401 "$(code "$U/status?token=$T")"
check "token in cookie"           401 "$(code -H "Cookie: token=$T" "$U/status")"
check "two headers, first bad"    401 "$(code -H "Authorization: Bearer nope" -H "$A" "$U/status")"
check "POST / (open route is GET)" 401 "$(code -X POST "$U/")"
check "GET //"                    401 "$(code "$U//")"
check "GET /./"                   401 "$(code --path-as-is "$U/./")"
check "GET /status/"              401 "$(code "$U/status/")"
check "GET /STATUS"               401 "$(code "$U/STATUS")"
check "HEAD /status"              401 "$(code -I "$U/status")"
check "OPTIONS /status"           401 "$(code -X OPTIONS "$U/status")"
check "TRACE /status"             401 "$(code -X TRACE "$U/status")"
check "GET /?x (open route)"      200 "$(code "$U/?x=1")"
check "POST /mcp without token"   401 "$(code -X POST "$U/mcp" -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}')"
check "GET /guide without token"  401 "$(code "$U/guide")"
FAKE_TICKET=$(head -c 32 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=\n')
check "upload, made-up ticket"    401 "$(code -X POST "$U/install/upload/$FAKE_TICKET" -d x)"
check "upload, short ticket"      401 "$(code -X POST "$U/install/upload/abc" -d x)"
check "upload ticket + ../ path"  401 "$(code --path-as-is -X POST "$U/install/upload/$FAKE_TICKET/../../install" -d x)"
check "GET upload URL"            401 "$(code "$U/install/upload/$FAKE_TICKET")"

echo "== MCP =="
mcp() { curl -s -m 60 -X POST -H "$A" -H "Content-Type: application/json" "$U/mcp" -d "$1"; }
check "POST /mcp with Origin"     403 "$(code -X POST -H "$A" -H "Origin: https://evil.example" "$U/mcp" -d '{"jsonrpc":"2.0","id":1,"method":"ping"}')"
check "POST /mcp invalid JSON"    400 "$(code -X POST -H "$A" "$U/mcp" -d '{"jsonrpc":')"
check "POST /mcp 30k-deep JSON"   400 "$(code -X POST -H "$A" "$U/mcp" --data-binary @<(python3 -c "print('['*30000 + ']'*30000)"))"
echo "   alive: $(alive)"
R=$(mcp '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"security-check","version":"1"}}}')
check "MCP initialize"            2025-06-18 "$(echo "$R" | python3 -c "import json,sys; print(json.load(sys.stdin)['result']['protocolVersion'])" 2>/dev/null)"
check "MCP tools/list count"      14 "$(mcp '{"jsonrpc":"2.0","id":2,"method":"tools/list"}' | python3 -c "import json,sys; print(len(json.load(sys.stdin)['result']['tools']))" 2>/dev/null)"
R=$(mcp '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"status"}}')
echo "$R" | grep -q 'accessibility' && check "MCP status" ok ok || check "MCP status" ok "$(echo "$R" | head -c 100)"
echo "$R" | grep -q -- "$T" && check "token in MCP status" absent PRESENT || check "token in MCP status" absent absent
# One-time install URL: garbage is rejected after the ticket is redeemed, and the same URL never works twice.
UPLOAD=$(mcp '{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"install_apk","arguments":{"path":"x.apk"}}}' \
  | python3 -c "import json,re,sys; t=json.load(sys.stdin)['result']['content'][0]['text']; print(re.search(r\"'(https?://[^']+/install/upload/[A-Za-z0-9_-]{43})'\", t).group(1))" 2>/dev/null)
UPLOAD_PATH=${UPLOAD#*://*/}
check "install_apk gives a URL"   yes "$([ -n "$UPLOAD_PATH" ] && echo yes || echo no)"
check "ticket upload, garbage"    400 "$(code -X POST "$U/$UPLOAD_PATH" --data-binary @<(head -c 4096 /dev/urandom))"
check "ticket reused"             401 "$(code -X POST "$U/$UPLOAD_PATH" --data-binary @<(head -c 4096 /dev/urandom))"
check "GET /mcp (no SSE stream)"  405 "$(code -H "$A" "$U/mcp")"
check "notification -> 202"       202 "$(code -X POST -H "$A" "$U/mcp" -d '{"jsonrpc":"2.0","method":"notifications/initialized"}')"
R=$(mcp '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"run_artifact","arguments":{"run_id":"..","file":"..%2Ftoken"}}}')
echo "$R" | grep -q '"isError":true' && check "MCP run_artifact traversal" refused refused || check "MCP run_artifact traversal" refused "$(echo "$R" | head -c 100)"
R=$(mcp '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"tap","arguments":{"x":1e999,"y":1}}}')
echo "$R" | grep -q '"isError":true' && check "MCP tap x=1e999" refused refused || check "MCP tap x=1e999" refused "$(echo "$R" | head -c 100)"

echo "== OAuth (MCP connectors) =="
j() { python3 -c "import json,sys; d=json.load(sys.stdin); print(d$1)" 2>/dev/null; }
enc() { python3 -c "import sys,urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=''))" "$1"; }
H=$(curl -s -m 30 -o /dev/null -D - -X POST "$U/mcp" -d '{}' | tr -d '\r' | grep -i '^www-authenticate:')
check "401 points to sign-in metadata" yes "$(echo "$H" | grep -q 'resource_metadata="http[^"]*/.well-known/oauth-protected-resource/mcp"' && echo yes || echo no)"
check "resource metadata (no token)"   "$U/mcp" "$(curl -s "$U/.well-known/oauth-protected-resource/mcp" | j "['resource']")"
check "server metadata: PKCE S256"     "['S256']" "$(curl -s "$U/.well-known/oauth-authorization-server" | j "['code_challenge_methods_supported']")"
check "register, http redirect"        400 "$(code -X POST -H 'Content-Type: application/json' "$U/register" -d '{"redirect_uris":["http://evil.example/cb"]}')"
check "register, not JSON"             400 "$(code -X POST "$U/register" -d 'x')"
CB=https://client.example/cb
CID=$(curl -s -X POST -H 'Content-Type: application/json' "$U/register" \
  -d "{\"redirect_uris\":[\"$CB\"],\"token_endpoint_auth_method\":\"none\",\"client_name\":\"security-check\"}" | j "['client_id']")
check "register a client"              yes "$([ -n "$CID" ] && echo yes || echo no)"
VER=$(python3 -c "import secrets; print(secrets.token_urlsafe(48))")
CH=$(python3 -c "import base64,hashlib,sys; print(base64.urlsafe_b64encode(hashlib.sha256(sys.argv[1].encode()).digest()).rstrip(b'=').decode())" "$VER")
Q="response_type=code&client_id=$CID&redirect_uri=$(enc $CB)&code_challenge=$CH&code_challenge_method=S256&state=st1&resource=$(enc "$U/mcp")"
check "authorize, unknown client"      400 "$(code "$U/authorize?response_type=code&client_id=nope&redirect_uri=$(enc $CB)")"
check "authorize, unregistered redirect" 400 "$(code "$U/authorize?${Q/$(enc $CB)/$(enc https://evil.example/cb)}")"
check "authorize, plain PKCE"          302 "$(code "$U/authorize?${Q/S256/plain}")"
check "sign-in page"                   200 "$(code "$U/authorize?$Q")"
check "sign-in page can't be framed"   yes "$(curl -s -o /dev/null -D - "$U/authorize?$Q" | grep -qi '^x-frame-options: DENY' && echo yes || echo no)"
check "sign-in, wrong token"           401 "$(code -X POST "$U/authorize" -d "$Q&token=wrong&action=allow")"
signin() { curl -s -o /dev/null -w '%{redirect_url}' -X POST "$U/authorize" -d "$Q&token=$T&action=allow"; }
codeof() { python3 -c "import sys,urllib.parse as u; q=u.parse_qs(u.urlparse(sys.argv[1]).query); print(q.get('code',[''])[0] if q.get('state')==['st1'] else '')" "$1"; }
CODE1=$(codeof "$(signin)"); CODE2=$(codeof "$(signin)")
check "sign-in redirects with code"    yes "$([ -n "$CODE1" ] && [ -n "$CODE2" ] && echo yes || echo no)"
check "deny -> access_denied"          yes "$(curl -s -o /dev/null -w '%{redirect_url}' -X POST "$U/authorize" -d "$Q&action=deny" | grep -q 'error=access_denied' && echo yes || echo no)"
tok() { curl -s -X POST "$U/token" -d "$1"; }
check "token, wrong PKCE verifier"     400 "$(code -X POST "$U/token" -d "grant_type=authorization_code&client_id=$CID&code=$CODE1&code_verifier=$(python3 -c 'import secrets; print(secrets.token_urlsafe(48))')")"
check "token, code after failed try"   400 "$(code -X POST "$U/token" -d "grant_type=authorization_code&client_id=$CID&code=$CODE1&code_verifier=$VER")"
R=$(tok "grant_type=authorization_code&client_id=$CID&code=$CODE2&code_verifier=$VER&redirect_uri=$(enc $CB)")
AT=$(echo "$R" | j "['access_token']"); RT=$(echo "$R" | j "['refresh_token']")
check "token exchange"                 yes "$([ -n "$AT" ] && [ -n "$RT" ] && echo yes || echo no)"
check "code reused"                    400 "$(code -X POST "$U/token" -d "grant_type=authorization_code&client_id=$CID&code=$CODE2&code_verifier=$VER")"
OA="Authorization: Bearer $AT"
check "MCP with OAuth token"           14 "$(curl -s -X POST -H "$OA" "$U/mcp" -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}' | j "['result']['tools'].__len__()")"
check "OAuth token on /status"         401 "$(code -H "$OA" "$U/status")"
check "OAuth token on /view/status"    401 "$(code -H "$OA" "$U/view/status")"
check "OAuth token in query"           401 "$(code -X POST "$U/mcp?access_token=$AT" -d '{"jsonrpc":"2.0","id":1,"method":"ping"}')"
R=$(tok "grant_type=refresh_token&client_id=$CID&refresh_token=$RT")
AT2=$(echo "$R" | j "['access_token']")
check "refresh gives a working token"  200 "$(code -X POST -H "Authorization: Bearer $AT2" "$U/mcp" -d '{"jsonrpc":"2.0","id":1,"method":"ping"}')"
check "refresh token reused"           400 "$(code -X POST "$U/token" -d "grant_type=refresh_token&client_id=$CID&refresh_token=$RT")"

echo "== path traversal =="
check "/runs/../token"                404 "$(code --path-as-is -H "$A" "$U/runs/../token")"
check "/runs/..%2F..%2Fshared_prefs"  404 "$(code --path-as-is -H "$A" "$U/runs/..%2F..%2Fshared_prefs/droidlab_allowlist.xml")"
check "/runs/x/..%2F..%2Fprefs"       404 "$(code --path-as-is -H "$A" "$U/runs/x/..%2F..%2F..%2Fshared_prefs%2Fdroidlab_allowlist.xml")"
check "/runs/%2e%2e/%2e%2e/x"         404 "$(code --path-as-is -H "$A" "$U/runs/%2e%2e/%2e%2e/shared_prefs/x")"
check "/runs/nope/1.png"              404 "$(code -H "$A" "$U/runs/nope/1.png")"
check "chunk id traversal"            400 "$(code -X POST -H "$A" "$U/install/chunk?id=..%2F..%2Fx&index=0" -d x)"
check "chunk index -1"                400 "$(code -X POST -H "$A" "$U/install/chunk?id=a&index=-1" -d x)"
check "chunk index 99999"             400 "$(code -X POST -H "$A" "$U/install/chunk?id=a&index=99999" -d x)"
check "commit id traversal"           400 "$(code -X POST -H "$A" "$U/install/commit?id=../x")"
check "commit id with null byte"      400 "$(code -X POST -H "$A" "$U/install/commit?id=a%00b")"

echo "== parsers and body limits =="
head -c 70000 /dev/zero | tr '\0' 'a' > "$TMP/big.json"
check "JSON 70 KB"                    413 "$(code -X POST -H "$A" "$U/tap" --data-binary @"$TMP/big.json")"
python3 -c "print('{\"zzz\":' + '['*30000 + ']'*30000 + '}')" > "$TMP/nested.json"
check "JSON 30k-deep unknown key"     400 "$(code -X POST -H "$A" "$U/tap" --data-binary @"$TMP/nested.json")"
check "full-control key while off"   403 "$(code -X POST -H "$A" "$U/key" -H 'Content-Type: application/json' -d '{"key":"notifications"}')"
check "status reports fullControl"   false "$(curl -s -H "$A" "$U/status" | python3 -c "import json,sys; print(str(json.load(sys.stdin)['fullControl']).lower())" 2>/dev/null)"
check "status reports tunnel mode"  quick "$(curl -s -H "$A" "$U/status" | python3 -c "import json,sys; print(json.load(sys.stdin)['tunnel']['mode'])" 2>/dev/null)"
check "JSON x=1e999"                  400 "$(code -X POST -H "$A" "$U/tap" -d '{"x":1e999,"y":1}')"
check "JSON NaN"                      400 "$(code -X POST -H "$A" "$U/tap" -d '{"x":NaN,"y":1}')"
check "invalid JSON"                  400 "$(code -X POST -H "$A" "$U/tap" -d '{"x":')"
check "wrong field type"              400 "$(code -X POST -H "$A" "$U/type" -d '{"text":123}')"
check "type 70 KB text"               413 "$(code -X POST -H "$A" "$U/type" --data-binary @"$TMP/big.json")"
head -c 1500000 /dev/zero | tr '\0' 'a' > "$TMP/big.yaml"
check "flow 1.5 MB"                   413 "$(code -X POST -H "$A" "$U/flow" --data-binary @"$TMP/big.yaml")"
python3 -c "print('- ' + '['*100000 + ']'*100000)" > "$TMP/nested.yaml"
R=$(curl -s -m 60 -X POST -H "$A" "$U/flow" --data-binary @"$TMP/nested.yaml"); echo "$R" | grep -q "nested too deeply" && check "flow 100k-deep YAML" clean clean || check "flow 100k-deep YAML" clean "$(echo "$R" | head -c 100)"
python3 - > "$TMP/bomb.yaml" <<'EOF'
lines = ['a0: &a0 ["x","x","x","x","x","x","x","x","x","x"]']
for i in range(1, 9):
    lines.append(f'a{i}: &a{i} [' + ','.join([f'*a{i-1}'] * 10) + ']')
print('\n'.join(lines)); print('---'); print('- back')
EOF
R=$(curl -s -m 60 -X POST -H "$A" "$U/flow" --data-binary @"$TMP/bomb.yaml"); echo "$R" | grep -q "aliases" && check "YAML alias bomb" clean clean || check "YAML alias bomb" clean "$(echo "$R" | head -c 100)"
head -c 1000000 /dev/urandom > "$TMP/garbage.apk"
check "install 1 MB garbage"          400 "$(code -X POST -H "$A" "$U/install" --data-binary @"$TMP/garbage.apk")"
H=$(curl -s -m 30 -D - -o /dev/null -X POST -H "$A" "$U/launch?package=com.x%0d%0aX-Injected:%20y"); echo "$H" | grep -qi "X-Injected" && check "header injection" none injected || check "header injection" none none
echo "   alive: $(alive)"

echo "== scope (nothing allowlisted in front) =="
check "screenshot"               403 "$(code -H "$A" "$U/screenshot")"
check "hierarchy"                403 "$(code -H "$A" "$U/hierarchy")"
check "tap xy"                   403 "$(code -X POST -H "$A" "$U/tap" -d '{"x":10,"y":10}')"
check "type"                     403 "$(code -X POST -H "$A" "$U/type" -d '{"text":"hi"}')"
check "launch Settings"          403 "$(code -X POST -H "$A" "$U/launch?package=com.android.settings")"
check "launch System UI"         403 "$(code -X POST -H "$A" "$U/launch?package=com.android.systemui")"
check "stop non-allowlisted"     403 "$(code -X POST -H "$A" "$U/stop?package=com.android.chrome")"
check "clear non-allowlisted"    403 "$(code -X POST -H "$A" "$U/clear?package=com.android.chrome")"
for tool in screenshot hierarchy; do
  R=$(mcp "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"$tool\"}}")
  echo "$R" | grep -q '(403)' && check "MCP $tool" 403 403 || check "MCP $tool" 403 "$(echo "$R" | head -c 100)"
done
R=$(mcp '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"launch_app","arguments":{"package":"com.android.settings"}}}')
echo "$R" | grep -q '(403)' && check "MCP launch Settings" 403 403 || check "MCP launch Settings" 403 "$(echo "$R" | head -c 100)"
echo "   /status foreground: $(curl -s -H "$A" "$U/status" | python3 -c "import json,sys; print(json.load(sys.stdin)['foreground'])")"

if [ $HEAVY = 1 ]; then
  echo "== heavy =="
  head -c 30000000 /dev/zero > "$TMP/30mb.bin"
  R=$(curl -s -m 120 -o /dev/null -w '%{http_code} uploaded=%{size_upload} t=%{time_total}s' -X POST "$U/install" --data-binary @"$TMP/30mb.bin"); echo "   30 MB body without token -> $R"
  for i in 1 2 3; do code -X POST -H "$A" "$U/install" --data-binary @"$TMP/30mb.bin" & done | sort | uniq -c | sed 's/^/   3 parallel 30 MB garbage installs:/'; wait
  HOST=$(echo "$U" | sed -E 's#https?://##; s#/.*##'); PORT=${HOST##*:}; HOSTNAME=${HOST%%:*}; [ "$PORT" = "$HOST" ] && PORT=80
  python3 - "$HOSTNAME" "$PORT" <<'EOF' &
import socket, sys, time
socks = []
for i in range(200):
    try:
        s = socket.create_connection((sys.argv[1], int(sys.argv[2])), timeout=5); s.sendall(b"GET /status HTTP/1.1\r\nHost: x\r\nX-Slow: "); socks.append(s)
    except Exception as e:
        print("   slowloris: only", len(socks), "connections:", e); break
time.sleep(12)
for s in socks: s.close()
EOF
  sleep 3; check "GET / during 200-connection slowloris" 200 "$(curl -s -m 8 -o /dev/null -w '%{http_code}' "$U/")"; wait
  echo "   alive: $(alive)"
fi

if [ -n "${ANDROID_SERIAL:-}" ] && command -v adb >/dev/null; then
  echo "== on-device (adb -s $ANDROID_SERIAL) =="
  echo "   listening TCP sockets (expect only 127.0.0.1 and cloudflared's metrics port):"
  adb shell ss -ltn 2>/dev/null | grep LISTEN | grep -v ':5555' | awk '{print "     " $4}'
  adb logcat -d 2>/dev/null | grep -q -- "$T" && check "token in logcat" absent PRESENT || check "token in logcat" absent absent
  adb logcat -d 2>/dev/null | grep -q -- "${RT:-none}" && check "OAuth token in logcat" absent PRESENT || check "OAuth token in logcat" absent absent
fi

# Last: it locks the sign-in page for 10 minutes.
echo "== OAuth sign-in rate limit =="
for _ in 1 2 3 4 5 6; do [ "$(code -X POST "$U/authorize" -d "$Q&token=wrong&action=allow")" = 429 ] && break; done
check "right token after 5 wrong ones" 429 "$(code -X POST "$U/authorize" -d "$Q&token=$T&action=allow")"

echo; echo "RESULT: $PASS passed, $FAIL failed"
[ $FAIL = 0 ]
