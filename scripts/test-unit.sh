#!/bin/bash
# Unit tests for the libraries plus the public API check. JVM conformance is skipped here;
# run scripts/test-host.sh for it.
source "$(dirname "$0")/lib.sh"
cd "$ROOT"
./gradlew testDebugUnitTest apiCheck "$@"
# The local identity token maker for the example's in-app screen.
python3 scripts/test-mint-identity-token.py
# FCM sender script: JWT/request construction against a local stub (no network).
node --test scripts/send-fcm-push.test.mjs
# Mock server for the conformance suite, including its identity-token support.
node --test conformance/server/server.test.cjs conformance/server/identity.test.cjs
