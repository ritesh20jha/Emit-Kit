#!/bin/sh
# Renders /etc/squid/allowlist.conf and /etc/squid/plain.conf from the PUBLISH_* environment.
# Run by the proxy entrypoint before squid starts. Refuses any character that could inject into squid.conf
# (newlines and tabs included: they are word separators to the shell, so they are checked on the whole value).
set -eu
out=${SQUID_DIR:-/etc/squid}
# dstdomain -n: no reverse lookup. Otherwise CONNECT to an allowlisted name's IP passes via its PTR name.
die() { echo "render-allowlist: $*" >&2; exit 1; }
hosts() { # WORDS: space-separated DNS names only
  case $1 in *[!A-Za-z0-9.\ -]*) die "invalid host list: $1" ;; esac
  printf '%s' "$1"
}
allow=$(hosts "${PUBLISH_ALLOWLIST:-registry.npmjs.org upload.pypi.org pypi.org files.pythonhosted.org central.sonatype.com repo1.maven.org}")
plain=$(hosts "${PUBLISH_PLAIN_HTTP_HOSTS:-}")
ports=${PUBLISH_PLAIN_HTTP_PORTS:-80 4873 8080}
case $ports in *[!0-9\ ]*) die "invalid port list: $ports" ;; esac
[ -n "$allow" ] || die "PUBLISH_ALLOWLIST is empty"
printf 'acl allowed_hosts dstdomain -n %s\n' "$allow" > "$out/allowlist.conf"
if [ -n "$plain" ]; then
  printf 'acl plain_hosts dstdomain -n %s\n' "$plain" > "$out/plain.conf"
else
  printf 'acl plain_hosts dstdomain -n .invalid\n' > "$out/plain.conf"
fi
printf 'acl plain_ports port %s\n' "$ports" >> "$out/plain.conf"
