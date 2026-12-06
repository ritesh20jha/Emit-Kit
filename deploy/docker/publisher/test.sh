#!/bin/sh
# PUB-03 publisher image test. IMAGE picks a built image; unset, this builds emitkit/publisher:test from this directory
# first (cached when nothing changed). CI builds in its own step and sets IMAGE, so CI does not rebuild.
# Each check runs as user 10001 with no network and a read-only rootfs. Only the /work tmpfs is writable.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
if [ -z "${IMAGE:-}" ]; then
  IMAGE=emitkit/publisher:test
  docker build -t "$IMAGE" "$here"
fi

run() {
  docker run --rm --read-only --user 10001 --network none --tmpfs /work:rw,exec,size=512m,uid=10001 \
    --entrypoint sh "$IMAGE" -c "$1"
}

for cmd in 'npm --version' 'python -m build --version' "python -c 'import hatchling, setuptools'" \
  'twine --version' 'java -version' 'jar --version' 'gradle --version' 'gpg --version' 'zip -v' \
  'curl --version' 'sha256sum --version' 'sha1sum --version' 'md5sum --version' 'tar --version'; do
  if ! out=$(run "$cmd" 2>&1); then
    echo "FAIL: $cmd" >&2
    echo "$out" >&2
    exit 1
  fi
  echo "ok: $cmd"
done

# /work must run binaries (the build runs tsc and gradlew from it), so its tmpfs carries exec as the runner's does.
run "printf '#!/bin/sh\\necho exec-ok\\n' > /work/t.sh && chmod +x /work/t.sh && /work/t.sh" | grep -x exec-ok >/dev/null \
  || { echo "FAIL: /work tmpfs is noexec" >&2; exit 1; }
# JDK_JAVA_OPTIONS makes java print a NOTE line on stderr. grep reads all of it, so java never writes to a closed pipe.
run 'java -XshowSettings:properties -version 2>&1' | grep 'java.io.tmpdir = /work' >/dev/null \
  || { echo "FAIL: java.io.tmpdir is not /work" >&2; exit 1; }
test "$(docker image inspect --format '{{.Config.User}}' "$IMAGE")" = 10001 || { echo "FAIL: image user is not 10001" >&2; exit 1; }
test "$(run 'id -u')" = 10001 || { echo "FAIL: not user 10001" >&2; exit 1; }
# The loop prints a path for each tool that is still present. "|| exit" catches a docker failure, which would look empty.
pm=$(run 'for c in apt-get pip dpkg; do command -v "$c"; done; true') || { echo "FAIL: docker run failed" >&2; exit 1; }
test -z "$pm" || { echo "FAIL: package manager still present: $pm" >&2; exit 1; }
run '! python -m pip --version' >/dev/null 2>&1 || { echo "FAIL: python -m pip still works" >&2; exit 1; }
echo "PASS"
