#!/bin/sh
# Tests the publish egress proxy stack against a real Docker daemon (DOCKER_HOST selects it).
# Starts the stack under a unique compose project, runs throw-away clients on emitkit-publish
# only, and tears everything down on exit. Nothing under this repo is written.
set -u
DIR=$(cd "$(dirname "$0")" && pwd)
PROJECT=pubegress-test-$$
TMP=$(mktemp -d)
CLIENT=curlimages/curl:8.11.1
PROXY_IMAGE=$(docker compose -f "$DIR/docker-compose.yml" config --images) || exit 1 # the pinned image, from the compose file
MOCK=busybox:1.37
P=http://emitkit-publish-proxy:3128
EXTRA=""
FAILS=0

die() { echo "FAIL  $*"; exit 1; }
ok() { n=$1; shift; if "$@"; then echo "ok    $n"; else echo "FAIL  $n"; FAILS=$((FAILS + 1)); fi; }
dc() { docker compose -p "$PROJECT" -f "$DIR/docker-compose.yml" $EXTRA "$@"; }
client() { docker run --rm --network emitkit-publish --entrypoint curl "$CLIENT" "$@"; }
# Status code: the proxy's answer to a refused CONNECT (http_connect) or the final response (http_code).
code() {
  out=$(client -s -o /dev/null -w '%{http_code} %{http_connect}' --max-time 20 "$@" 2>/dev/null) || true
  set -- $out
  if [ "${1:-000}" = 000 ] && [ "${2:-000}" != 000 ]; then echo "$2"; else echo "${1:-000}"; fi
}
mock() { # NAME ALIAS: plain-HTTP server on 8080, reachable on emitkit-publish as ALIAS
  docker run -d --name "$1" --network emitkit-publish --network-alias "$2" "$MOCK" \
    sh -c 'mkdir -p /www && echo ok > /www/index.html && exec httpd -f -p 8080 -h /www' >/dev/null
}
teardown() {
  docker rm -f "$PROJECT-mock" "$PROJECT-extra" >/dev/null 2>&1
  dc down -v --remove-orphans >/dev/null 2>&1
}
cleanup() { teardown; rm -rf "$TMP"; }
trap cleanup EXIT INT TERM

render() { # renderer alone, with the proxy image: exit status is the result
  docker run --rm -e SQUID_DIR=/out "$@" -v "$DIR/render-allowlist.sh:/r.sh:ro" -v "$TMP:/out" \
    --entrypoint sh "$PROXY_IMAGE" /r.sh >/dev/null 2>&1
}

wait_proxy() {
  i=0
  while [ "$(code -x "$P" https://example.org)" != 403 ]; do
    i=$((i + 1)); [ "$i" -ge 30 ] && die "proxy did not come up"; sleep 1
  done
}

# Default render, plus a test-only override: pypi.org resolves to a private address (case 7),
# and overlay.d is a temp copy so a file can be dropped in without touching the repo (case 6b).
run_default() {
  mkdir "$TMP/overlay.d" && cp "$DIR/overlay.d/00-none.conf" "$TMP/overlay.d/"
  cat > "$TMP/override.yml" <<EOF
services:
  proxy:
    extra_hosts: ["pypi.org:10.0.0.5", "central.sonatype.com:93.184.216.34"]
    volumes: ["$TMP/overlay.d:/etc/squid/overlay.d:ro"]
EOF
  EXTRA="-f $TMP/override.yml"
  dc up -d >/dev/null || die "compose up (default) failed"
  wait_proxy
  dc exec -T proxy squid -k parse >/dev/null 2>&1
  ok "1. squid -k parse (default render)" test $? -eq 0

  c=$(code -x "$P" https://example.org)
  ok "2. CONNECT example.org refused, got $c" test "$c" = 403
  c=$(code -x "$P" https://registry.npmjs.org)
  ok "3. CONNECT allowlisted registry.npmjs.org not refused, got $c" test "$c" -ge 200 -a "$c" != 403
  c=$(code -x "$P" https://93.184.216.34/)
  ok "3b. CONNECT to the IP of an allowlisted name refused, got $c" test "$c" = 403
  client --noproxy '*' --max-time 10 https://1.1.1.1 >/dev/null 2>&1
  ok "4. no route out of emitkit-publish (curl rc $?)" test $? -ne 0
  # The daemon may run without NAT and with a host that answers on the bridge; a client must still not reach the gateway.
  gw=$(docker network inspect emitkit-publish --format '{{range .IPAM.Config}}{{.Gateway}}{{end}}')
  client --noproxy '*' -sS --max-time 5 "http://$gw:80/" >/dev/null 2>&1; a=$?
  client --noproxy '*' -sS --max-time 5 "https://$gw:443/" >/dev/null 2>&1; b=$?
  ok "4b. no route from emitkit-publish to its gateway $gw (80 rc $a, 443 rc $b)" test "$a" -ne 0 -a "$b" -ne 0

  c=$(code -x "$P" http://registry.npmjs.org/)
  ok "6. plain http to allowlisted host refused, got $c" test "$c" = 403
  c=$(code -x "$P" https://registry.npmjs.org:8443/)
  ok "6. CONNECT registry.npmjs.org:8443 refused, got $c" test "$c" = 403

  c=$(code -x "$P" https://pypi.org/)
  ok "7. allowlisted name resolving to private address refused, got $c" test "$c" = 403

  mock "$PROJECT-extra" extramock
  c=$(code -x "$P" http://extramock:8080/)
  ok "6b. extramock refused before overlay file, got $c" test "$c" = 403
  printf '%s\n' 'acl extra_hosts dstdomain extramock' 'acl extra_ports port 8080' \
    'http_access allow extra_hosts extra_ports !CONNECT' > "$TMP/overlay.d/50-extra.conf"
  dc exec -T proxy squid -k reconfigure >/dev/null 2>&1
  sleep 2
  c=$(code -x "$P" http://extramock:8080/)
  ok "6b. extramock allowed after overlay file and reconfigure, got $c" test "$c" = 200
  c=$(code -x "$P" https://example.org)
  ok "6b. overlay file does not open CONNECT to example.org, got $c" test "$c" = 403
  ok "5b. access log is a FIFO, not a file" dc exec -T proxy test -p /var/log/squid/access.log
  docker logs emitkit-publish-proxy 2>&1 | grep -q 'example.org:443'
  ok "5b. refused request shows in docker logs" test $? -eq 0
  teardown
}

# E2E overlay: plain http to the mock registry alias verdaccio only.
run_e2e() {
  EXTRA="-f $DIR/docker-compose.e2e.yml"
  dc up -d >/dev/null || die "compose up (e2e) failed"
  wait_proxy
  dc exec -T proxy squid -k parse >/dev/null 2>&1
  ok "1. squid -k parse (e2e render)" test $? -eq 0

  mock "$PROJECT-mock" verdaccio
  c=$(code -x "$P" http://verdaccio:8080/)
  ok "5. plain http to verdaccio:8080 allowed, got $c" test "$c" = 200
  c=$(code -x "$P" http://other:8080/)
  ok "5. plain http to other:8080 refused, got $c" test "$c" = 403
  c=$(code -x "$P" https://verdaccio:443/)
  ok "5. CONNECT verdaccio:443 refused, got $c" test "$c" = 403
  teardown
}

render -e 'PUBLISH_ALLOWLIST=good.org;evil'
ok "0. renderer refuses ';' in a host" test $? -ne 0
render -e "PUBLISH_ALLOWLIST=good.org
acl x src all"
ok "0. renderer refuses a newline injection" test $? -ne 0

run_default
run_e2e

if [ "$FAILS" -eq 0 ]; then echo "all checks passed"; else echo "$FAILS check(s) failed"; exit 1; fi
