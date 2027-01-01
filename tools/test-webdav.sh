#!/usr/bin/env bash
# Exercise the Android backup implementation against an in-memory HTTPS server on loopback.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$PWD"
umask 077
COVE_DAV_TEST=$(mktemp -d)
export COVE_DAV_TEST
server=""
cleanup() {
    if [[ -n "$server" ]]; then
        kill "$server" 2>/dev/null || true
        wait "$server" 2>/dev/null || true
    fi
    rm -rf -- "$COVE_DAV_TEST"
}
trap cleanup EXIT
cd "$COVE_DAV_TEST"
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -keyout tls.key -out tls.crt \
    -subj /CN=localhost -addext 'subjectAltName=IP:127.0.0.1,DNS:localhost' 2>ssl.log
keytool -importcert -alias local -file tls.crt -keystore trust.p12 -storetype PKCS12 \
    -storepass fixture -noprompt
python3 "$root/tests/webdav/fixture.py" &
server=$!
for i in {1..40}; do
    if [[ -s port ]]; then break; fi
    sleep 0.25
done
test -s port
cd "$root"
"${GRADLE:-./gradlew}" -I tests/webdav/fixture.init.gradle :app:testDebugUnitTest \
    --tests app.cove.WebDavRoundTrip
