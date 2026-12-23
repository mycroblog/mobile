#!/usr/bin/env bash
# A local my for the integration and UI-flow tests (ADR-0006 §1): `scripts/my.sh up` starts my's demo server, the test
# build of bin/my with its fakes (my ADR-0015 §6) on a fresh SQLite database, seeded with its scenario (§5), and prints
# its URL; `scripts/my.sh down` stops it; `scripts/my.sh url` prints the URL of the one running. `scripts/my.sh binary`
# builds bin/my alone and prints its path, for tools/shots, which starts servers with content of its own.
#
# It runs the my commit of shared/api/my-commit, so that the server speaks the API the clients were generated from: a
# detached worktree of the my checkout (MY, default ../my next to the main checkout) in the main checkout's .tmp/my,
# shared by every worktree of this repository. MY_PORT (default 8790) is its port.
#
# `scripts/my.sh up-https` starts a second local my, independent of the first, at https://my.localhost:<MY_HTTPS_PORT,
# default 8791>, for signing in through the browser on the iOS Simulator, whose browser sends my's Secure cookies over
# HTTPS alone. It takes the steps of my's demo server (web/e2e/src/server/demo.ts) with my's own commands, my serving
# HTTPS itself (tls = files) under a certificate of mkcert for my.localhost, made once and kept in the main checkout's
# .tmp/my-https/certs with the CA that signed it. `down-https` stops it, `url-https` prints its URL, and `ca-https`
# prints the file of that CA, which a simulator must trust.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The main checkout, also from a linked worktree: ../my sits next to it, and every worktree shares one local my.
MAIN="$(dirname "$(git -C "$ROOT" rev-parse --path-format=absolute --git-common-dir)")"
MY="${MY:-$MAIN/../my}"
PORT="${MY_PORT:-8790}"
STATE="$MAIN/.tmp"
TREE="$STATE/my"
PIDFILE="$STATE/my.pid"
COMMIT="$(tr -d '[:space:]' <"$ROOT/shared/api/my-commit")"
[[ "$COMMIT" =~ ^[0-9a-f]{40}$ ]] || { echo "my: invalid shared/api/my-commit" >&2; exit 1; }
BINARY="$STATE/demo/$(uname -s)-$(uname -m)/$COMMIT/my"
LOG="$STATE/my.log"
READY_TIMEOUT=900 # seconds; the first start builds bin/my and the web client
HTTPS_PORT="${MY_HTTPS_PORT:-8791}"
HTTPS="$STATE/my-https"
HTTPS_DATA="$HTTPS/data" # made anew on every start, as the demo's: the fake payments keep their side in memory alone
CERTS="$HTTPS/certs"
HTTPS_PIDFILE="$HTTPS/my.pid"
HTTPS_LOG="$HTTPS/my.log"

fail() { printf 'my: %s\n' "$*" >&2; exit 1; }

url() { printf 'http://localhost:%s\n' "$PORT"; }

running() { [[ -f "$PIDFILE" ]] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; }

answers() { curl -fsS -o /dev/null --max-time 5 "$(url)/api/v1/instance" 2>/dev/null; }

# The worktree of my at the recorded commit, made or moved there.
prepare_tree() {
  local commit="$COMMIT"
  git -C "$MY" rev-parse --git-dir >/dev/null 2>&1 ||
    fail "$MY is not a checkout of mycroblog/my: git clone https://github.com/mycroblog/my next to this repository, or set MY to one."
  git -C "$MY" cat-file -e "$commit^{commit}" 2>/dev/null || git -C "$MY" fetch -q origin ||
    fail "could not fetch $commit into $MY: fetch it there by hand, then try again."
  git -C "$MY" cat-file -e "$commit^{commit}" 2>/dev/null ||
    fail "$MY has no commit $commit (shared/api/my-commit): it is not a commit of mycroblog/my, or $MY's origin is another repository."
  mkdir -p "$STATE"
  if [[ -e "$TREE/.git" ]]; then
    git -C "$TREE" checkout -q --detach "$commit"
  else
    git -C "$MY" worktree add -q --detach "$TREE" "$commit"
  fi
  need bun "install the tools of $TREE/.tool-versions with asdf install (in $TREE)"
  need go "install the tools of $TREE/.tool-versions with asdf install (in $TREE)"
  (cd "$TREE" && bun install --frozen-lockfile >/dev/null) ||
    fail "bun install failed in $TREE: run it there to see why."
}

need() { (cd "$TREE" && command -v "$1" >/dev/null 2>&1) || fail "$1 is not installed: $2."; }

# Only the binary (which embeds the web client) is reusable. Each launch seeds a fresh database.
prepare_demo() {
  prepare_tree
  mkdir -p "$TREE/bin" "$(dirname "$BINARY")"
  if [[ ! -x "$BINARY" ]]; then
    "$ROOT/scripts/check/slot.sh" take compile "$$" "building the my demo"
    local status=0
    (cd "$TREE" && scripts/task.sh go:bin GO_TAGS=e2e_fakes) >"$STATE/my-build.log" 2>&1 || status=$?
    "$ROOT/scripts/check/slot.sh" release compile "$$"
    if (( status )); then
      tail -n 30 "$STATE/my-build.log" >&2
      fail "could not build the my demo for $COMMIT"
    fi
    cp "$TREE/bin/my" "$BINARY.$$"
    mv "$BINARY.$$" "$BINARY"
  else
    # Replace by rename, even if another process is executing the old binary.
    cp "$BINARY" "$TREE/bin/my.$$"
    mv "$TREE/bin/my.$$" "$TREE/bin/my"
  fi
}

current_demo() {
  running && answers && [[ "$(cat "$PIDFILE.commit" 2>/dev/null)" == "$COMMIT" ]]
}

up() {
  if current_demo; then
    url
    return
  fi
  running && down
  answers && fail "something else answers on port $PORT: stop it, or set MY_PORT to a free port."
  prepare_demo
  : >"$LOG"
  # Job control gives the server its own process group, which down signals as a whole.
  set -m
  (cd "$TREE" && DEMO_PORT="$PORT" exec nohup bun --conditions=@mycroblog/source web/e2e/src/server/main.ts) >>"$LOG" 2>&1 &
  echo $! >"$PIDFILE"
  echo "$COMMIT" >"$PIDFILE.commit"
  set +m
  local waited=0
  until grep -q 'demo: ready at' "$LOG"; do
    if ! running; then
      tail -n 30 "$LOG" >&2
      fail "my stopped before it was ready: read $LOG."
    fi
    (( waited >= READY_TIMEOUT )) && { down; fail "my was not ready in $((READY_TIMEOUT / 60)) minutes: read $LOG."; }
    sleep 2
    waited=$((waited + 2))
  done
  url
}

down() {
  if running; then
    local pid
    pid="$(cat "$PIDFILE")"
    # The demo stops the server and its fakes on SIGTERM; signal its whole process group.
    kill -TERM -- "-$pid" 2>/dev/null || kill -TERM "$pid" 2>/dev/null || true
    for _ in $(seq 1 30); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
    if kill -0 "$pid" 2>/dev/null; then kill -KILL -- "-$pid" 2>/dev/null || true; fi
  fi
  rm -f "$PIDFILE" "$PIDFILE.commit"
}

https_url() { printf 'https://my.localhost:%s\n' "$HTTPS_PORT"; }

https_running() { [[ -f "$HTTPS_PIDFILE" ]] && kill -0 "$(cat "$HTTPS_PIDFILE")" 2>/dev/null; }

https_get() { curl -fsS -o /dev/null --max-time 5 --cacert "$CERTS/ca.pem" "$(https_url)$1" 2>/dev/null; }

https_answers() { [[ -f "$CERTS/ca.pem" ]] && https_get /api/v1/instance; }

# The certificate of my.localhost and the CA of mkcert that signed it, made once and kept while it is valid.
https_cert() {
  mkdir -p "$CERTS"
  if [[ -f "$CERTS/ca.pem" && -f "$CERTS/my.localhost-key.pem" ]] &&
    openssl x509 -checkend $((30 * 86400)) -noout -in "$CERTS/my.localhost.pem" >/dev/null 2>&1; then
    return
  fi
  command -v mkcert >/dev/null 2>&1 || fail "mkcert is not installed: brew install mkcert, then try again."
  local caroot
  caroot="$(mkcert -CAROOT)"
  # Without -install: mkcert makes its CA in CAROOT when missing, and only the simulators are told to trust it.
  mkcert -cert-file "$CERTS/my.localhost.pem" -key-file "$CERTS/my.localhost-key.pem" my.localhost >/dev/null 2>&1 ||
    fail "mkcert could not make a certificate for my.localhost: run mkcert my.localhost to see why."
  cp "$caroot/rootCA.pem" "$CERTS/ca.pem"
}

# A port that nothing listens on now.
free_port() {
  (cd "$TREE" && bun -e 'const s = Bun.serve({ port: 0, hostname: "127.0.0.1", fetch: () => new Response() });
console.log(s.port); s.stop(true);')
}

# The settings of my's demo server on https://my.localhost:<port>, with TLS from the certificate files, and nothing of
# another my that this shell's environment may name.
https_env() {
  local name
  for name in $(compgen -e); do if [[ "$name" == MY_* ]]; then unset "$name"; fi; done
  export MY_PROFILE=development
  export MY_HOST="my.localhost:$HTTPS_PORT"
  export MY_LISTEN="127.0.0.1:$HTTPS_PORT"
  export MY_WEB_ORIGIN="https://my.localhost:$HTTPS_PORT"
  export MY_TLS=files
  export MY_TLS_CERT_FILE="$CERTS/my.localhost.pem"
  export MY_TLS_KEY_FILE="$CERTS/my.localhost-key.pem"
  export MY_TLS_HTTP_LISTEN="" # no plain HTTP port that redirects to HTTPS
  export MY_DATABASE=sqlite
  export MY_DATABASE_URL="$HTTPS_DATA/my.db"
  export MY_BLOB=fs
  export MY_BLOB_FS_DIR="$HTTPS_DATA/blobs"
  export MY_KEK_FILE="$HTTPS_DATA/kek"
  export MY_VAPID_PRIVATE_KEY_FILE="$HTTPS_DATA/vapid"
  export MY_MAIL=fake
  export MY_MAIL_FROM=noreply@demo.test
  export MY_PAYMENTS=fake
  export MY_TRANSLATOR_FAKE=true
  export MY_VOICE=p2p
  export MY_TRUSTED_PROXIES=127.0.0.1
  export MY_INSTANCE_SETTINGS_CACHE_TTL=0
  export MY_PUSH_ALLOWED_DESTINATIONS=localhost
  export MY_LOGIN_PROVIDER_ALLOWED_DESTINATIONS=localhost
  # The public roots, the CA of the fakes (my's scripts/mailpit-cert.sh) and the CA of my.localhost, for my and the seed.
  export SSL_CERT_FILE="$HTTPS_DATA/roots.pem"
  export NODE_EXTRA_CA_CERTS="$CERTS/ca.pem"
  export E2E_MY_BIN="$TREE/bin/my"
}

up_https() {
  if https_running && https_answers; then
    https_url
    return
  fi
  https_running && down_https
  if nc -z 127.0.0.1 "$HTTPS_PORT" 2>/dev/null; then
    fail "something else listens on port $HTTPS_PORT: stop it, or set MY_HTTPS_PORT to a free port."
  fi
  mkdir -p "$HTTPS"
  : >"$HTTPS_LOG"
  https_cert
  prepare_demo
  rm -rf "$HTTPS_DATA"
  mkdir -p "$HTTPS_DATA/blobs"
  local fakes="$TREE/.tmp/mailpit" push_port oidc_port client
  push_port="$(free_port)"
  oidc_port="$(free_port)"
  client="$(cd "$TREE" && bun --conditions=@mycroblog/source -e \
    'const { loginProvider: p } = await import("./web/e2e/src/scenario.ts"); console.log(p.clientId + " " + p.clientSecret);')"
  if ! (
    cd "$TREE"
    https_env
    MAILPIT_CERTS="$fakes" scripts/mailpit-cert.sh >/dev/null
    (umask 077 && openssl rand -base64 32 >"$MY_KEK_FILE")
    (umask 077 && bin/my config vapid-key | sed -n 's/^vapid_private_key *= *//p' >"$MY_VAPID_PRIVATE_KEY_FILE")
    [[ -s "$MY_VAPID_PRIVATE_KEY_FILE" ]] || fail "my config vapid-key printed no vapid_private_key."
    { bun -e 'console.log(require("node:tls").rootCertificates.join("\n"))'; cat "$fakes/ca.pem" "$CERTS/ca.pem"; } >"$SSL_CERT_FILE"
    bin/my schema apply >/dev/null
    bin/my db upgrade
  ) >>"$HTTPS_LOG" 2>&1; then
    tail -n 30 "$HTTPS_LOG" >&2
    fail "my's database could not be made: read $HTTPS_LOG."
  fi
  # Job control gives the server and its fakes one process group of their own, which down-https signals as a whole.
  set -m
  (
    set +m
    cd "$TREE"
    https_env
    bin/my dev push-service -listen "127.0.0.1:$push_port" -origin "https://localhost:$push_port" \
      -cert "$fakes/push-service.pem" -key "$fakes/push-service.key" >"$HTTPS_DATA/push-service.out" &
    bin/my dev oidc-provider -listen "127.0.0.1:$oidc_port" -issuer "https://localhost:$oidc_port" \
      -cert "$fakes/oidc-provider.pem" -key "$fakes/oidc-provider.key" \
      -client-id "${client% *}" -client-secret "${client#* }" >"$HTTPS_DATA/oidc-provider.out" &
    # Each fake prints "<name>: listening on ..." once it accepts connections; my serve starts after both.
    for _ in $(seq 1 50); do
      if grep -qs "listening on" "$HTTPS_DATA/push-service.out" && grep -qs "listening on" "$HTTPS_DATA/oidc-provider.out"; then
        exec bin/my serve
      fi
      sleep 0.2
    done
    echo "my.sh: my dev push-service or my dev oidc-provider did not start" >&2
    kill -TERM 0
  ) >>"$HTTPS_LOG" 2>&1 &
  echo $! >"$HTTPS_PIDFILE"
  set +m
  local waited=0
  until https_get /readyz; do
    if ! https_running; then
      tail -n 30 "$HTTPS_LOG" >&2
      fail "my stopped before it was ready: read $HTTPS_LOG."
    fi
    (( waited >= 60 )) && { down_https; fail "my did not answer /readyz within a minute: read $HTTPS_LOG."; }
    sleep 1
    waited=$((waited + 1))
  done
  if ! (
    cd "$TREE"
    https_env
    bun --conditions=@mycroblog/source web/e2e/src/seed/main.ts --server "$(https_url)" \
      --state "$HTTPS_DATA/seed-state.json" --oidc-issuer "https://localhost:$oidc_port"
  ) >>"$HTTPS_LOG" 2>&1; then
    tail -n 30 "$HTTPS_LOG" >&2
    down_https
    fail "the seed failed: read the lines above."
  fi
  https_url
}

down_https() {
  if https_running; then
    local pid
    pid="$(cat "$HTTPS_PIDFILE")"
    # my serve and its fakes stop on SIGTERM; signal their whole process group.
    kill -TERM -- "-$pid" 2>/dev/null || kill -TERM "$pid" 2>/dev/null || true
    for _ in $(seq 1 30); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
    if kill -0 "$pid" 2>/dev/null; then kill -KILL -- "-$pid" 2>/dev/null || true; fi
  fi
  rm -f "$HTTPS_PIDFILE"
  rm -rf "$HTTPS_DATA"
}

case "${1:-}" in
  prepare) prepare_demo ;;
  binary)
    # A machine that was given the binary needs neither the sources nor the tools of my.
    [[ -x "$BINARY" ]] || prepare_demo >&2
    printf '%s\n' "$BINARY" ;;
  up) up ;;
  down) down ;;
  url)
    if ! current_demo; then fail "no local my is running: start it with task my:up."; fi
    url ;;
  up-https) up_https ;;
  down-https) down_https ;;
  url-https | ca-https)
    if ! { https_running && https_answers; }; then
      fail "no local my over HTTPS is running: start it with scripts/my.sh up-https."
    fi
    if [[ "$1" == url-https ]]; then https_url; else printf '%s\n' "$CERTS/ca.pem"; fi ;;
  *) fail "usage: scripts/my.sh prepare | binary | up | down | url | up-https | down-https | url-https | ca-https" ;;
esac
