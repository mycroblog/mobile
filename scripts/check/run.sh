#!/usr/bin/env bash
# The checks that the tasks of tasks/*.yml run: `scripts/check/run.sh <check>`. Each prints what is wrong and how to
# fix it, and exits non-zero when it fails. Run them through `task check` (or one area, `task docs:check`).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"
MARKDOWNLINT="markdownlint-cli2@0.23.2"
KNOWLEDGE_LIMIT=4096 # bytes per file of .claude/knowledge, .claude/agents and .claude/skills (ADR-0011 §5)
IOS="$ROOT/app/ios"
IOS_BUILD="$IOS/build"
IOS_SIM_DESTINATION="generic/platform=iOS Simulator"
# The seats of this Mac (ADR-0012 §2): one compile and one booted device at a time, across every check and
# scripts/drive.
SLOT="$ROOT/scripts/check/slot.sh"

fail() { printf 'check: %s\n' "$*" >&2; exit 1; }

# What the check undoes when it exits, for any reason, last added first: a booted device, a temporary directory.
CLEANUPS=()
on_exit() { CLEANUPS+=("$1"); }
run_cleanups() {
  local i
  for (( i = ${#CLEANUPS[@]} - 1; i >= 0; i-- )); do "${CLEANUPS[$i]}" || true; done
  "$SLOT" release compile $$ || true
  "$SLOT" release device $$ || true
}
trap run_cleanups EXIT

# Every check says how long it took, so that a slow one is seen where it runs.
CHECK="${1:-}"
report_time() { printf 'time: %s took %s s\n' "$CHECK" "$SECONDS" >&2; }
on_exit report_time

# Runs the rest under the compile seat, described by $1, and gives the seat back after. A check that holds the device
# seat may compile; one that holds the compile seat never waits for the device (take_device), so none wait in a circle.
compiling() {
  local what="$1" status=0 start=$SECONDS taken
  shift
  "$SLOT" take compile $$ "$what"
  taken=$SECONDS
  COMPILING=1 "$@" || status=$?
  printf 'compile: %s took %s s, after %s s of waiting for the seat\n' "$what" "$(( SECONDS - taken ))" "$(( taken - start ))" >&2
  "$SLOT" release compile $$ || true
  return "$status"
}

# Takes the device seat for $1. A check that needs both seats compiles first and gives the compile seat back, so no
# check waits for the device while it holds the compile seat (ADR-0012 §2).
take_device() {
  [[ -z "${COMPILING:-}" ]] || fail "a check waited for the device seat while it held the compile seat ($1): compile first, then take the device (ADR-0012 §2)."
  local start=$SECONDS
  "$SLOT" take device $$ "$1"
  (( SECONDS - start < 2 )) || printf 'device: %s waited %s s for the seat\n' "$1" "$(( SECONDS - start ))" >&2
}

# Records the booted device <ios:UDID|android:SERIAL> on the device seat, so a taker of a stale seat shuts it down.
seat_device() { "$SLOT" set device $$ "device=$1"; }

need() { command -v "$1" >/dev/null 2>&1 || fail "$1 is not installed: $2 (CONTRIBUTING.md says how)."; }

check_markdown() {
  need npx "install Node.js with asdf install nodejs"
  local out
  out="$(mktemp)"
  trap 'rm -f "$out"' RETURN
  (cd "$ROOT" && npx -y "$MARKDOWNLINT" "**/*.md" >/dev/null 2>"$out") || {
    cat "$out" >&2
    fail "fix each line above as its rule says (npx $MARKDOWNLINT --fix \"**/*.md\" fixes most), then check again."
  }
}

check_fullwidth_parens() {
  local hits
  hits="$(git -C "$ROOT" ls-files -z '*.md' | (cd "$ROOT" && xargs -0 grep -n -e '（' -e '）') || true)"
  if [[ -n "$hits" ]]; then
    printf '%s\n' "$hits" >&2
    fail 'full-width parentheses in Markdown: write ( and ) with a space before ( inside a sentence, and none before 、 or 。'
  fi
}

check_knowledge_size() {
  local failed=0 f size
  while IFS= read -r -d '' f; do
    size="$(wc -c <"$f")"
    if (( size > KNOWLEDGE_LIMIT )); then
      printf 'check: %s is %s bytes, over %s: split it by topic and name the new file in its index, or say it in fewer words.\n' \
        "${f#"$ROOT"/}" "$size" "$KNOWLEDGE_LIMIT" >&2
      failed=1
    fi
  done < <(find "$ROOT/.claude/knowledge" "$ROOT/.claude/agents" "$ROOT/.claude/skills" -name '*.md' -print0 2>/dev/null)
  return "$failed"
}

check_shell() {
  need shellcheck "install shellcheck with asdf install shellcheck"
  local files=("$ROOT/scripts/kit")
  shopt -s nullglob
  files+=("$ROOT"/scripts/*.sh "$ROOT"/scripts/*/*.sh)
  shopt -u nullglob
  shellcheck "${files[@]}" || fail "fix each finding above as its SC code's page on shellcheck.net says, then check again."
}

check_tools() {
  need node "install Node.js with asdf install nodejs"
  local out
  out="$(mktemp)"
  trap 'rm -f "$out"' RETURN
  (cd "$ROOT" && node --test tools/ site/ testers/ .claude/hooks/ scripts/check/ >"$out" 2>&1) || {
    grep -E '^(not ok|# fail|✖)|Error' "$out" >&2 || cat "$out" >&2
    fail 'the tests of the tools, the site, the page of the testers, the hooks or the seats failed: run node --test tools/ site/ testers/ .claude/hooks/ scripts/check/ and fix the code they name.'
  }
}

check_ios_generate() {
  need xcodegen "install XcodeGen with asdf install xcodegen"
  (cd "$IOS" && xcodegen generate --quiet) || fail "XcodeGen could not generate app/ios/project.yml: fix what it says above."
}

# The packages under app/ios/Packages, by name.
ios_packages() {
  local dir
  for dir in "$IOS"/Packages/*/; do
    [[ -f "$dir/Package.swift" ]] && basename "$dir"
  done
}

# Each package may import only the packages it declares as dependencies of the importing target (ADR-0009 §7); a
# module that comes in through another dependency still compiles, so the build alone does not refuse it.
check_ios_imports() {
  need jq "install jq with brew install jq"
  local failed=0 pkg target deps file module ours
  ours=" $(ios_packages | tr '\n' ' ') "
  for pkg in $(ios_packages); do
    while IFS=$'\t' read -r target deps; do
      while IFS= read -r -d '' file; do
        while IFS= read -r module; do
          [[ "$module" == "$target" || "$ours" != *" $module "* || " $deps " == *" $module "* ]] && continue
          printf 'check: %s imports %s, which its target %s does not declare: depend on it in %s if ADR-0009 §7 allows that direction, or move the code.\n' \
            "${file#"$ROOT"/}" "$module" "$target" "app/ios/Packages/$pkg/Package.swift" >&2
          failed=1
        done < <(sed -n -E 's/^[[:space:]]*(@[A-Za-z_]+[[:space:]]+)*((public|package|internal|fileprivate|private)[[:space:]]+)?import[[:space:]]+((typealias|struct|class|enum|protocol|let|var|func)[[:space:]]+)?([A-Za-z_][A-Za-z0-9_]*).*/\6/p' "$file")
      done < <(find "$IOS/Packages/$pkg/Sources/$target" -name '*.swift' -print0 2>/dev/null)
    done < <(cd "$IOS/Packages/$pkg" && swift package dump-package |
      jq -r '.targets[] | [.name, ([.dependencies[] | (.byName // .target // .product)[0]] | join(" "))] | @tsv')
  done
  return "$failed"
}

# The hand-written Swift of the repository, committed or not, NUL-separated: everything but the generated client
# (ADR-0003 §2) and what .gitignore leaves out, such as the build output. With an argument, only the files under it.
IOS_SWIFT_FORMAT_CONFIG="$ROOT/.swift-format"
ios_swift_files() {
  local file
  while IFS= read -r -d '' file; do
    [[ -f "$ROOT/$file" ]] && printf '%s\0' "$file"
  done < <(git -C "$ROOT" ls-files -z --cached --others --exclude-standard -- "${@:-.}" |
    grep -z '\.swift$' | grep -zv '^app/ios/Packages/API/Sources/GeneratedAPI/')
}

# swift format, from the selected Xcode's toolchain, with the configuration of .swift-format.
ios_swift_format() {
  need swift "install Xcode $(tr -d '[:space:]' <"$ROOT/.xcode-version") (CONTRIBUTING.md)"
  (cd "$ROOT" && ios_swift_files | xargs -0 swift format "$@" --configuration "$IOS_SWIFT_FORMAT_CONFIG")
}

check_ios_lint() {
  ios_swift_format lint --strict --parallel ||
    fail 'the Swift above is not formatted as .swift-format says: run task ios:format, fix by hand what it leaves, then check again.'
}

check_ios_format() {
  ios_swift_format format --in-place --parallel || fail 'swift format could not format the files above: fix what it says.'
  ios_swift_format lint --strict --parallel ||
    fail 'swift format formatted the code but cannot fix the findings above by itself: fix each by hand, then check again.'
}

# ADR-0009 §1: the screens of the app (its sources, not its tests) are laid out by the size classes and the
# container's size, never by the device idiom, the orientation, the screen's size or a fixed width.
# scripts/check/ios-layout.pl holds the rule and what it allows.
check_ios_layout() {
  need perl "perl ships with macOS"
  local files=() file
  while IFS= read -r -d '' file; do
    files+=("$file")
  done < <(ios_swift_files app/ios/App/Sources 'app/ios/Packages/*/Sources/*')
  (( ${#files[@]} )) || return 0
  (cd "$ROOT" && perl "$ROOT/scripts/check/ios-layout.pl" "${files[@]}") || return 1
  # The system starts the line under a row at its first text. AlignedList starts them all at the margin.
  local bare
  bare="$(cd "$ROOT" && grep -nE '(^|[^[:alnum:]_.])(List|Form)[[:space:]]*[({]' "${files[@]}" /dev/null |
    grep -vE '^[^:]*/(AlignedList\.swift|GeneratedAPI/[^:]*):|^[^:]*:[0-9]+:[[:space:]]*//')" || true
  [[ -z "$bare" ]] || fail "$bare
the lines between these rows start in the middle of the row: use AlignedList or AlignedForm, with a ForEach for data."
}

# The edges of the package graph that ADR-0009 §7 allows, as "<package>|<the packages it may declare>". The
# extensions use only Domain and API (ADR-0007 §1), which therefore declare no UI and not AppData; only the app and its tests
# declare AppData, the store and the sync (ADR-0008 §5); screens use the contracts in Domain
# (ADR-0008 §1); DesignSystem stands on nothing. A new package needs a line here, with the ADR that allows its edges.
IOS_PACKAGE_EDGES=(
  "Domain|"
  "DesignSystem|"
  "API|Domain"
  "AppData|Domain API"
  "Features|Domain DesignSystem"
)
# What a target of app/ios/project.yml other than the app and its tests may declare: an extension (ADR-0007 §1).
IOS_EXTENSION_PACKAGES="Domain API"

ios_allowed_edges() {
  local edge
  for edge in "${IOS_PACKAGE_EDGES[@]}"; do
    [[ "${edge%%|*}" == "$1" ]] && { printf '%s\n' "${edge#*|}"; return 0; }
  done
  return 1
}

# The declared graph against the allowed edges: the local packages each Package.swift declares, and the packages each
# target of project.yml declares. Then that the generated client stays inside the API package: its types are
# `package` (openapi-generator-config.yaml), no product of the API package holds the target GeneratedAPI, and no
# file outside the package imports it.
check_ios_dependencies() {
  need jq "install jq with brew install jq"
  need xcodegen "install XcodeGen with asdf install xcodegen"
  local failed=0 pkg allowed dep path target type deps file
  for pkg in $(ios_packages); do
    if ! allowed="$(ios_allowed_edges "$pkg")"; then
      printf 'check: the package %s has no line in IOS_PACKAGE_EDGES of scripts/check/run.sh: add the packages it may declare, as ADR-0009 §7 allows.\n' "$pkg" >&2
      failed=1
      continue
    fi
    while IFS= read -r path; do
      dep="$(basename "$path")"
      if [[ "$(dirname "$path")" != "$IOS/Packages" ]]; then
        printf 'check: app/ios/Packages/%s/Package.swift declares the local package %s outside app/ios/Packages: move it there and give it a line in IOS_PACKAGE_EDGES.\n' "$pkg" "${path#"$ROOT"/}" >&2
        failed=1
      elif [[ " $allowed " != *" $dep "* ]]; then
        printf 'check: app/ios/Packages/%s/Package.swift declares %s, against the direction of ADR-0009 §7 (%s may declare: %s): remove it and move the code that needs it into a package allowed to.\n' \
          "$pkg" "$dep" "$pkg" "${allowed:-no other package}" >&2
        failed=1
      fi
    done < <(cd "$IOS/Packages/$pkg" && swift package dump-package | jq -r '.dependencies[].fileSystem[0].path // empty')
  done
  while IFS=$'\t' read -r target type deps; do
    [[ "$type" == application || "$type" == bundle.* ]] && continue
    for dep in $deps; do
      [[ " $IOS_EXTENSION_PACKAGES " == *" $dep "* ]] && continue
      printf 'check: the target %s (%s) of app/ios/project.yml declares the package %s: an extension uses only %s (ADR-0007 §1, ADR-0009 §7); the store and the screens are the app'"'"'s.\n' \
        "$target" "$type" "$dep" "$IOS_EXTENSION_PACKAGES" >&2
      failed=1
    done
  done < <(cd "$IOS" && xcodegen dump --type json |
    jq -r '.targets | to_entries[] | [.key, .value.type, ([.value.dependencies[]? | .package // empty] | join(" "))] | @tsv')
  grep -Eq '^accessModifier:[[:space:]]*package[[:space:]]*$' "$IOS_API/openapi-generator-config.yaml" || {
    printf 'check: app/ios/Packages/API/openapi-generator-config.yaml must say accessModifier: package, so that only the API package sees the generated types (ADR-0009 §7): set it back and run task api:generate.\n' >&2
    failed=1
  }
  if (cd "$IOS_API" && swift package dump-package) | jq -e '.products[] | select(.targets | index("GeneratedAPI"))' >/dev/null; then
    printf 'check: a product of app/ios/Packages/API/Package.swift holds the target GeneratedAPI: remove it; the product API exposes hand-written types only (ADR-0009 §7).\n' >&2
    failed=1
  fi
  while IFS= read -r -d '' file; do
    [[ "$file" == app/ios/Packages/API/* ]] && continue
    grep -Eq '^[[:space:]]*(@[A-Za-z_]+[[:space:]]+)*((public|package|internal|fileprivate|private)[[:space:]]+)?import[[:space:]]+((typealias|struct|class|enum|protocol|let|var|func)[[:space:]]+)?GeneratedAPI\b' "$ROOT/$file" || continue
    printf 'check: %s imports GeneratedAPI, which only the API package may use (ADR-0009 §7): use the hand-written types of the product API, and add one there when it lacks it.\n' "$file" >&2
    failed=1
  done < <(ios_swift_files app/ios)
  return "$failed"
}

# Runs an xcodebuild build for the iOS Simulator and prints only its errors when it fails.
ios_xcodebuild() {
  local out start=$SECONDS
  out="$(mktemp)"
  if ! compiling "xcodebuild $*" xcodebuild -destination "$IOS_SIM_DESTINATION" "$@" build >"$out" 2>&1; then
    grep -Ei 'error:|fatal error' "$out" >&2 || tail -n 30 "$out" >&2
    rm -f "$out"
    return 1
  fi
  rm -f "$out"
  printf 'ios: build %s took %s s.\n' "$*" "$(( SECONDS - start ))"
}

# Each package builds on its own, with a build folder of its own that holds only what it declares; an import of a
# package outside its dependencies then fails to build, in a clean build and in an incremental one alike.
check_ios_packages() {
  local failed=0 pkg
  # IOS_PACKAGES names the packages to build, for scripts/kit check; without it, every package.
  for pkg in ${IOS_PACKAGES-$(ios_packages)}; do
    (cd "$IOS/Packages/$pkg" && ios_xcodebuild -scheme "$pkg" -derivedDataPath "$IOS_BUILD/packages/$pkg" -quiet) || {
      printf 'check: the package %s does not build on its own: fix the errors above; an unresolved module means it imports a package it does not declare (ADR-0009 §7).\n' "$pkg" >&2
      failed=1
    }
  done
  return "$failed"
}

# How the app is signed for the simulator. On this Mac, by the team of app/ios/project.yml. On CI, which has no
# identity of the team, ad hoc with no team: Xcode still embeds the simulated entitlements (the App Group, Associated
# Domains), which the Keychain and the shared container need on the simulator.
IOS_SIGNING=()
[[ -n "${CI:-}${IOS_AD_HOC:-}" ]] && IOS_SIGNING=(DEVELOPMENT_TEAM= CODE_SIGN_STYLE=Manual CODE_SIGN_IDENTITY=-)

check_ios_build() {
  [[ -d "$IOS/Mycroblog.xcodeproj" ]] || check_ios_generate
  ios_xcodebuild -project "$IOS/Mycroblog.xcodeproj" -scheme Mycroblog -derivedDataPath "$IOS_BUILD/app" -quiet \
    ${IOS_SIGNING[@]+"${IOS_SIGNING[@]}"} ||
    fail "the iOS app does not build: fix the errors above."
}

# Both generators consume the same operation subset and the components it references.
# With --open-enums, each enum also has the value that one the app does not know is read as.
mobile_api_workdir() {
  local work
  need bun "install bun at the version pinned in .tool-versions"
  work="$(mktemp -d)" || fail "could not create a temporary directory for the mobile API."
  bun "$ROOT/scripts/check/api-scope.mjs" "$@" >"$work/openapi.json" || {
    rm -rf "$work"
    fail "could not select the mobile operations from shared/api/openapi.yaml: check scripts/check/api-scope.mjs."
  }
  printf '%s\n' "$work"
}

# The Swift client of the API (ADR-0003 §2): swift-openapi-generator, pinned by the tool package APIGenerator, writes
# it from my's document into the committed target GeneratedAPI of the API package.
IOS_API="$IOS/Packages/API"
IOS_API_GENERATED="$IOS_API/Sources/GeneratedAPI"
IOS_API_GENERATOR="$IOS/Tools/APIGenerator"

# Generates the Swift client into the directory $1 (relative to the root of the repository), which it creates; prints the generator's output when it fails.
ios_api_generate_into() {
  local out="$1" work
  [[ "$out" == /* ]] || out="$ROOT/$out"
  need swift "install Swift 6.2 or later on Linux or use the selected Xcode on a Mac (CONTRIBUTING.md)"
  mkdir -p "$out"
  work="$(mobile_api_workdir --open-enums)"
  if ! (cd "$IOS_API_GENERATOR" && compiling "swift-openapi-generator" swift run -c release swift-openapi-generator generate \
    --config "$IOS_API/openapi-generator-config.yaml" --output-directory "$out" "$work/openapi.json") >"$work/log" 2>&1; then
    grep -E 'error' "$work/log" >&2 || tail -n 30 "$work/log" >&2
    rm -rf "$work"
    fail "swift-openapi-generator could not generate the Swift client from shared/api/openapi.yaml: fix what it says above in my, then import the document again (task api:import)."
  fi
  rm -rf "$work"
}

# Writes the Swift client into the API package, replacing what is there, or into the directory $1 when given.
check_ios_api_generate() {
  local tmp
  if [[ -n "${1:-}" ]]; then
    ios_api_generate_into "$1"
    return
  fi
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' RETURN
  ios_api_generate_into "$tmp"
  find "$IOS_API_GENERATED" -maxdepth 1 -name '*.swift' -delete 2>/dev/null || true
  mkdir -p "$IOS_API_GENERATED"
  cp "$tmp"/*.swift "$IOS_API_GENERATED/"
}

# The committed Swift client is what shared/api/openapi.yaml generates, file for file.
check_ios_api() {
  local tmp differences
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' RETURN
  ios_api_generate_into "$tmp"
  differences="$(diff -rq -x Support "$tmp" "$IOS_API_GENERATED" 2>&1 | sed -e "s#$tmp#(generated)#g" -e "s#$ROOT/##g" || true)"
  if [[ -n "$differences" ]]; then
    printf '%s\n' "$differences" >&2
    fail "the Swift client in ${IOS_API_GENERATED#"$ROOT"/} is not what shared/api/openapi.yaml generates: run task api:generate and commit what it changes, never edit the generated files or the document by hand (ADR-0003)."
  fi
}

# The newest installed iOS simulator runtime for the device type $1 that the SDK of the selected Xcode can build for: of
# the same major version and not newer. A Mac or an image of CI may have the SDK of a new Xcode before its runtime.
# Xcode 27.1 and 27.2 have a runtime of their own for the iPhone Duo, of the same version, with a longer identifier.
ios_sim_runtime() {
  local sdk
  sdk="$(xcrun --sdk iphonesimulator --show-sdk-version)"
  # shellcheck disable=SC2016 # the variables are of jq
  xcrun simctl list runtimes -j | jq -r --arg v "$sdk" --arg t "$1" '
    def parts: split(".") | map(tonumber);
    ($v | parts) as $sdk
    | [.runtimes[] | select(.platform == "iOS" and .isAvailable)
        | select((.version | parts) as $have | $have[0] == $sdk[0] and $have[:2] <= $sdk[:2])
        | select(.supportedDeviceTypes == null or any(.supportedDeviceTypes[]; .name == $t))]
    | sort_by([(.version | parts), -(.identifier | length)]) | last.identifier // empty'
}

# The UDID of the simulator of this name, created when it does not exist.
ios_sim_device() {
  local name="$1" type="$2" runtime udid
  udid="$(xcrun simctl list devices -j | jq -r --arg n "$name" '[.devices[][] | select(.name == $n and .isAvailable)][0].udid // empty')"
  if [[ -z "$udid" ]]; then
    runtime="$(ios_sim_runtime "$type")"
    [[ -n "$runtime" ]] || fail "no iOS Simulator runtime for the $type of the major version of the iOS SDK of the selected Xcode: install it with xcodebuild -downloadPlatform iOS."
    udid="$(xcrun simctl create "$name" "$type" "$runtime")" || fail "could not create the simulator $name ($type): install the device type with Xcode, or change IOS_TEST_DEVICE in ${BASH_SOURCE[0]#"$ROOT"/}."
  fi
  printf '%s\n' "$udid"
}

IOS_BOOTED=""
ios_shutdown() {
  [[ -n "$IOS_BOOTED" ]] && xcrun simctl shutdown "$IOS_BOOTED" >/dev/null 2>&1
  IOS_BOOTED=""
}
on_exit ios_shutdown

# The tests of the iOS app (ADR-0006 §1), on one simulator.
IOS_TEST_DEVICE="mycroblog-check-phone|iPhone 17"
IOS_TEST_RESULTS="$IOS_BUILD/test"
IOS_TEST_UDID=""

# Takes the device seat and boots the test simulator; it is shut down and the seat given back when the check exits.
ios_test_boot() {
  need jq "install jq with brew install jq"
  local name="${IOS_TEST_DEVICE%%|*}" type="${IOS_TEST_DEVICE#*|}"
  take_device "the iOS tests"
  IOS_TEST_UDID="$(ios_sim_device "$name" "$type")"
  IOS_BOOTED="$IOS_TEST_UDID"
  seat_device "ios:$IOS_TEST_UDID"
  xcrun simctl bootstatus "$IOS_TEST_UDID" -b >/dev/null || fail "the simulator $name did not boot: open Simulator and boot $name to see why."
  # While the local my over HTTPS runs (scripts/my.sh up-https), the simulator trusts the CA of its certificate.
  local ca
  if ca="$("$ROOT/scripts/my.sh" ca-https 2>/dev/null)"; then
    xcrun simctl keychain "$IOS_TEST_UDID" add-root-cert "$ca" ||
      fail "the simulator $name did not take the CA of the local my over HTTPS ($ca): read the error above."
  fi
}

# The phase of the iOS tests: build (for testing, under the compile seat, with no simulator), then run (on the booted
# test simulator, under the device seat), so the simulator never waits for a compile (ADR-0012 §2).
IOS_TEST_PHASE=build

# Builds the layer $1 for testing, or runs it on the booted test simulator, by IOS_TEST_PHASE, with the rest as the
# arguments of xcodebuild, into the result bundle $IOS_TEST_RESULTS/$1.xcresult; prints how long it took, and the
# failed tests and their issues when it fails. Variables named TEST_RUNNER_<NAME> in its environment reach the tests.
ios_test_layer() {
  local layer="$1" log result start status=0
  shift
  mkdir -p "$IOS_TEST_RESULTS"
  log="$IOS_TEST_RESULTS/$layer-$IOS_TEST_PHASE.log"
  result="$IOS_TEST_RESULTS/$layer.xcresult"
  start=$SECONDS
  if [[ "$IOS_TEST_PHASE" == build ]]; then
    local arg build=()
    for arg in "$@"; do [[ "$arg" == -only-testing:* || "$arg" == -skip-testing:* ]] || build+=("$arg"); done # which tests run is for the run phase
    compiling "the iOS $layer tests" xcodebuild build-for-testing -destination "$IOS_SIM_DESTINATION" "${build[@]}" >"$log" 2>&1 || {
      grep -Ei 'error:|fatal error' "$log" >&2 || tail -n 30 "$log" >&2
      printf 'ios: the %s tests do not build; the log is %s.\n' "$layer" "${log#"$ROOT"/}" >&2
      return 1
    }
    printf 'ios: built %s for testing in %s s.\n' "$layer" "$(( SECONDS - start ))"
    return 0
  fi
  rm -rf "$result"
  # One simulator, the booted one: no clones for parallel testing.
  xcodebuild test-without-building -destination "id=$IOS_TEST_UDID" -parallel-testing-enabled NO \
    -disable-concurrent-destination-testing -resultBundlePath "$result" "$@" >"$log" 2>&1 || status=$?
  if (( status != 0 )); then
    # The failed tests with their issues: an issue of Swift Testing goes on in the lines that start with ↳ or spaces.
    awk '/^✘|error:|Test Case .* failed|BUILD FAILED/ { print; more = 1; next }
      more && /^(↳|  )/ { print; next } { more = 0 }' "$log" >&2
    grep -qE '^✘|error:|Test Case .* failed|BUILD FAILED' "$log" || tail -n 30 "$log" >&2
    printf 'ios: the %s tests failed in %s s; the log is %s and the result bundle %s (open it in Xcode).\n' \
      "$layer" "$(( SECONDS - start ))" "${log#"$ROOT"/}" "${result#"$ROOT"/}" >&2
    return "$status"
  fi
  printf 'ios: the %s tests passed in %s s.\n' "$layer" "$(( SECONDS - start ))"
}

# The unit test target of each package that has one, as <package>:<target>.
IOS_UNIT_TESTS=(API:APITests AppData:AppDataTests Domain:DomainTests Features:FeaturesUnitTests)

# Whether the layer $1 is to be built and run: IOS_TEST_LAYERS names the layers, for scripts/kit check; without it,
# every layer.
ios_layer_wanted() { [[ -z "${IOS_TEST_LAYERS+set}" || " $IOS_TEST_LAYERS " == *" $1 "* ]]; }

# The unit tests of each package of IOS_UNIT_TESTS, each as the layer unit-<package>: the logic, and the tests against
# shared/fixtures.
ios_test_unit() {
  local failed=0 entry pkg target
  for entry in "${IOS_UNIT_TESTS[@]}"; do
    pkg="${entry%%:*}" target="${entry#*:}"
    ios_layer_wanted "unit-$pkg" || continue
    (cd "$IOS/Packages/$pkg" && ios_test_layer "unit-$pkg" -scheme "$pkg" -derivedDataPath "$IOS_BUILD/packages/$pkg" \
      -only-testing:"$target") || failed=1
  done
  (( failed == 0 )) ||
    fail "the unit tests failed: fix the code, or the fixture under shared/fixtures when what it pins has changed in my (above)."
}

# The integration test target of each package that has one, as <package>:<target>.
IOS_INTEGRATION_TESTS=(API:APIIntegrationTests AppData:AppDataIntegrationTests)

# The integration tests of each package of IOS_INTEGRATION_TESTS, each as the layer integration-<package>, against the
# local my of scripts/my.sh, which the task starts.
ios_test_integration() {
  local url="" failed=0 entry pkg target
  [[ "$IOS_TEST_PHASE" == build ]] ||
    url="$("$ROOT/scripts/my.sh" url)" || fail "no local my answers: start it with task my:up (task ios:test does)."
  for entry in "${IOS_INTEGRATION_TESTS[@]}"; do
    pkg="${entry%%:*}" target="${entry#*:}"
    ios_layer_wanted "integration-$pkg" || continue
    # The scheme's unit build includes all its integration targets, too.
    if [[ "$IOS_TEST_PHASE" == build && " ${IOS_UNIT_TESTS[*]}" == *" $pkg:"* ]] && ios_layer_wanted "unit-$pkg"; then continue; fi
    (cd "$IOS/Packages/$pkg" && TEST_RUNNER_MY_URL="$url" ios_test_layer "integration-$pkg" -scheme "$pkg" \
      -derivedDataPath "$IOS_BUILD/packages/$pkg" -only-testing:"$target") || failed=1
  done
  (( failed == 0 )) || fail "integration tests failed against $url"
  [[ "${1:-}" != packages ]] || return 0
  ios_layer_wanted integration-keychain || return 0
  # The real-store reader tests and the app-hosted Keychain tests share a scheme.
  [[ "$IOS_TEST_PHASE" == build ]] && check_ios_generate
  TEST_RUNNER_MY_URL="$url" ios_test_layer integration-keychain -project "$IOS/Mycroblog.xcodeproj" \
    -scheme MycroblogKeychainTests -derivedDataPath "$IOS_BUILD/app" ${IOS_SIGNING[@]+"${IOS_SIGNING[@]}"} || failed=1
  (( failed == 0 )) ||
    fail "the integration tests against my at $url failed: read the issues above; scripts/my.sh says where my's log is (.tmp/my.log)."
}

# The unit and integration tests: built first, then run on one simulator under the device seat.
check_ios_test() {
  local layer known=" integration-keychain" entry
  for entry in "${IOS_UNIT_TESTS[@]}"; do known+=" unit-${entry%%:*}"; done
  for entry in "${IOS_INTEGRATION_TESTS[@]}"; do known+=" integration-${entry%%:*}"; done
  for layer in ${IOS_TEST_LAYERS-}; do
    [[ "$known " == *" $layer "* ]] ||
      fail "no layer $layer of the iOS tests: the layers are$known. A new test target of a package goes in IOS_UNIT_TESTS or IOS_INTEGRATION_TESTS of scripts/check/run.sh."
  done
  IOS_TEST_PHASE=build
  ios_test_unit
  ios_test_integration
  IOS_TEST_PHASE=run
  ios_test_boot
  ios_test_unit
  ios_test_integration
}

# The UI-flow tests: XCUITest drives the app, built for testing, on the test simulator, against the local my of
# scripts/my.sh, which the task starts.
check_ios_test_flow() {
  [[ -d "$IOS/Mycroblog.xcodeproj" ]] || check_ios_generate
  # IOS_FLOW_ONLY names the flows to run, each as <class>/<test>; without it, every flow.
  local only=(-only-testing:MycroblogUITests) flow
  if [[ -n "${IOS_FLOW_ONLY-}" ]]; then
    only=()
    for flow in $IOS_FLOW_ONLY; do only+=("-only-testing:MycroblogUITests/$flow"); done
  fi
  local args=(-project "$IOS/Mycroblog.xcodeproj" -scheme Mycroblog -derivedDataPath "$IOS_BUILD/app" "${only[@]}"
    ${IOS_SIGNING[@]+"${IOS_SIGNING[@]}"}) url
  IOS_TEST_PHASE=build
  ios_test_layer flow "${args[@]}" || fail "the UI-flow tests do not build: fix the errors above."
  url="$("$ROOT/scripts/my.sh" url)" || fail "no local my answers: start it with task my:up (task ios:test-flow does)."
  IOS_TEST_PHASE=run
  ios_test_boot
  TEST_RUNNER_MY_URL="$url" ios_test_layer flow "${args[@]}" ||
    fail "the UI-flow tests failed: the result bundle above holds a screen recording and the screens of each step."
}

# Each package keeps an isolated build root. For packages under test the scheme's
# build-for-testing builds the package and its tests together.
ios_package_build() {
  local pkg
  for pkg in $(ios_packages); do
    if [[ " ${IOS_UNIT_TESTS[*]} ${IOS_INTEGRATION_TESTS[*]}" != *" $pkg:"* ]]; then
      (cd "$IOS/Packages/$pkg" && ios_xcodebuild -scheme "$pkg" -derivedDataPath "$IOS_BUILD/packages/$pkg" -quiet)
    fi
  done
  ios_test_unit
  ios_test_integration packages
}

ios_package_tests() {
  IOS_TEST_PHASE=run
  ios_test_boot
  ios_test_unit
  ios_test_integration packages
}

# One archive per commit. The xctestrun refers to products relative to its own
# location. Keep the directory structure, permissions and symlinks together.
ios_app_products() {
  local products="$IOS_BUILD/app/Build/Products"
  rm -f "$products/"*.xctestrun # one of another SDK would stay next to the new one
  ios_test_layer app -project "$IOS/Mycroblog.xcodeproj" -scheme Mycroblog -derivedDataPath "$IOS_BUILD/app"     "${IOS_SIGNING[@]+"${IOS_SIGNING[@]}"}"
  tar -cf "$IOS_BUILD/tests.tar" -C "$products" .
}

ios_run_products() {
  local suite="$1" url runs=("$IOS_BUILD/app/Build/Products/"*.xctestrun) args=()
  [[ ${#runs[@]} == 1 && -f "${runs[0]}" ]] || fail 'expected one Mycroblog .xctestrun in the build products'
  case "$suite" in
    hosted) args=(-skip-testing:MycroblogUITests) ;;
    accounts) args=(-only-testing:MycroblogUITests/AccountsFlowTests) ;;
    reader) args=(-only-testing:MycroblogUITests -skip-testing:MycroblogUITests/AccountsFlowTests) ;;
    *) fail "unknown iOS suite: $suite" ;;
  esac
  url="$("$ROOT/scripts/my.sh" url)"
  IOS_TEST_PHASE=run
  ios_test_boot
  TEST_RUNNER_MY_URL="$url" ios_test_layer "$suite" -xctestrun "${runs[0]}" "${args[@]}"
}

# The store screenshots of the device $1 (tools/shots/scenes.mjs) into the folder $2, from the products of
# ios-app-products. The app plays recorded answers, so no my runs. What the test drew stays in $IOS_TEST_RESULTS.
ios_shots() {
  local device="$1" out="$2" type scenes language runs=("$IOS_BUILD/app/Build/Products/"*.xctestrun) drawn="$IOS_TEST_RESULTS/shots-$1" failed=0
  [[ -n "$out" ]] || fail 'usage: ios-shots <device> <folder>'
  [[ ${#runs[@]} == 1 && -f "${runs[0]}" ]] || fail 'expected one Mycroblog .xctestrun in the build products: run task ios:app-products.'
  need node "install node with asdf install nodejs"
  need jq "install jq with brew install jq"
  case "$device" in
    iphone-69) type='iPhone 17 Pro Max' ;;
    iphone-63) type='iPhone 17' ;;
    duo-inner | duo-outer) type='iPhone Duo' ;;
    ipad-13) type='iPad Pro 13-inch' ;; # followed by its chip, which changes with Xcode
    *) fail "unknown device $device: see tools/shots/scenes.mjs." ;;
  esac
  if command -v caffeinate >/dev/null; then caffeinate -i -w $$ >/dev/null 2>&1 & fi # the Mac stays awake until this script ends
  type="$(xcrun simctl list devicetypes -j | jq -r --arg t "$type" '[.devicetypes[].name | select(. == $t or startswith($t + " ("))] | last // empty')"
  [[ -n "$type" ]] || fail "the selected Xcode has no simulator for $device."
  IOS_TEST_DEVICE="mycroblog-shots-$device|$type"
  IOS_TEST_PHASE=run
  ios_test_boot
  xcrun simctl uninstall "$IOS_TEST_UDID" dev.mycroblog.app 2>/dev/null || true # with the places it would restore
  xcrun simctl ui "$IOS_TEST_UDID" appearance light
  rm -rf "$drawn"
  mkdir -p "$drawn"
  # One run for every language, or one for each language that the system must speak.
  node "$ROOT/tools/shots/ios.mjs" "$device" "$drawn/unrecorded.txt" |
    jq -c 'if .[0][0].system then .[] | [.] else . end' >"$drawn/runs.jsonl"
  while IFS= read -r scenes <&3; do
    printf '%s\n' "$scenes" >"$drawn/scenes.json"
    language="$(jq -r '.[0][0].system.language // empty' "$drawn/scenes.json")"
    if [[ -n "$language" ]]; then
      xcrun simctl spawn "$IOS_TEST_UDID" defaults write -g AppleLanguages -array "$language"
      xcrun simctl spawn "$IOS_TEST_UDID" defaults write -g AppleLocale "$(jq -r '.[0][0].system.locale' "$drawn/scenes.json")"
      # A new home screen would do for the date, but the time stays in the language of the boot.
      xcrun simctl shutdown "$IOS_TEST_UDID"
      xcrun simctl bootstatus "$IOS_TEST_UDID" -b >/dev/null || fail "the simulator of $device did not boot in $language."
    fi
    sleep 10 # the system draws its first home screen after the boot is reported, and resets the status bar with it
    xcrun simctl status_bar "$IOS_TEST_UDID" override --time 09:41 --dataNetwork wifi --wifiMode active --wifiBars 3 \
      --cellularMode active --cellularBars 4 --batteryState charged --batteryLevel 100
    xcrun simctl status_bar "$IOS_TEST_UDID" list
    TEST_RUNNER_SHOTS_DIR="$drawn" ios_test_layer "shots-$device${language:+-$language}" -xctestrun "${runs[0]}" \
      -only-testing:MycroblogUITests/ScreenshotTests || { failed=1; break; }
  done 3<"$drawn/runs.jsonl"
  if [[ -s "$drawn/unrecorded.txt" ]]; then
    sort -u "$drawn/unrecorded.txt" >&2
    fail 'the app asked for what the recordings lack (above): add it to pathsOf in tools/shots/record.mjs and record again.'
  fi
  (( failed == 0 )) || fail "the screenshots of $device failed (above); what the simulator showed is in ${drawn#"$ROOT"/}."
  node "$ROOT/tools/shots/arrange.mjs" "$drawn" "$out" "$device" || fail "the screenshots of $device cannot be used (above)."
  printf 'ios: the screenshots of %s are in %s.\n' "$device" "$out"
}

# The version a tool of .tool-versions reports, in the form .tool-versions pins it, or nothing when it does not run.
installed_version() {
  case "$1" in
    bun) bun --version 2>/dev/null ;;
    nodejs) node --version 2>/dev/null | sed 's/^v//' ;;
    shellcheck) shellcheck --version 2>/dev/null | sed -n 's/^version: //p' ;;
    java) java -version 2>&1 | sed -n 's/.*version "\([^"]*\)".*/\1/p' | head -n 1 ;;
    task) task --version 2>/dev/null | sed -e 's/^Task version: //' -e 's/^v//' -e 's/ .*//' ;;
    xcodegen) xcodegen --version 2>/dev/null | sed -n 's/^Version: //p' ;;
    *) printf 'unknown\n' ;;
  esac
}

# The part of a pinned version that the tool itself reports: temurin-21.0.13+9.0.LTS is java 21.0.13.
comparable_version() {
  case "$1" in
    java) sed -e 's/^[a-z]*-//' -e 's/+.*//' <<<"$2" ;;
    *) printf '%s\n' "$2" ;;
  esac
}

check_tool_versions() {
  local failed=0 tool pinned want have
  while read -r tool pinned _; do
    [[ -z "$tool" || "$tool" == \#* ]] && continue
    # XcodeGen builds the iOS project, which exists only on a Mac.
    [[ "$tool" == xcodegen && "$(uname -s)" != Darwin ]] && continue
    want="$(comparable_version "$tool" "$pinned")"
    have="$(installed_version "$tool" || true)"
    if [[ "$have" == "unknown" ]]; then
      printf 'check: .tool-versions pins %s, which this check does not know: add it to installed_version in %s.\n' \
        "$tool" "${BASH_SOURCE[0]#"$ROOT"/}" >&2
      failed=1
    elif [[ -z "$have" ]]; then
      printf 'check: %s %s is not installed: asdf plugin add %s && asdf install %s %s (CONTRIBUTING.md).\n' \
        "$tool" "$pinned" "$tool" "$tool" "$pinned" >&2
      failed=1
    elif [[ "$have" != "$want" ]]; then
      printf 'check: %s is %s, but .tool-versions pins %s: asdf install %s %s, and make sure asdf shims come first on PATH (CONTRIBUTING.md).\n' \
        "$tool" "$have" "$pinned" "$tool" "$pinned" >&2
      failed=1
    fi
  done <"$ROOT/.tool-versions"
  return "$failed"
}

check_xcode_version() {
  local want have
  want="$(tr -d '[:space:]' <"$ROOT/.xcode-version")"
  have="$(xcodebuild -version 2>/dev/null | sed -n 's/^Xcode //p' | head -n 1 || true)"
  if [[ -z "$have" ]]; then
    fail "Xcode is not selected: install Xcode $want from the App Store or developer.apple.com, then sudo xcode-select -s /Applications/Xcode.app (CONTRIBUTING.md)."
  elif [[ "$have" != "$want" ]]; then
    fail "the selected Xcode is $have, but .xcode-version pins $want, the latest released Xcode (ADR-0009 §7): install it and sudo xcode-select -s <its path>, or update .xcode-version in a pull request of its own when a newer Xcode is released."
  fi
}

# The Android app (app/and) and the SDK packages it is built and launched with (CONTRIBUTING.md).
ANDROID_SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
if [[ -z "${ANDROID_HOME:-}" && "$(uname -s)" == Linux ]]; then ANDROID_SDK="$HOME/Android/Sdk"; fi
# Where avdmanager writes the AVDs and the emulator reads them: newer tools follow XDG_CONFIG_HOME, the emulator does not.
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
ANDROID_APP="$ROOT/app/and"
ANDROID_SDK_PACKAGES=("platforms;android-37.2" "build-tools;37.0.0" "platform-tools")
# The emulator image of this machine's architecture: arm64 on Apple silicon, x86_64 on a Linux CI runner.
case "$(uname -m)" in
  arm64 | aarch64) ANDROID_ABI="arm64-v8a" ;;
  *) ANDROID_ABI="x86_64" ;;
esac
ANDROID_IMAGE="system-images;android-37.0;google_apis_playstore;$ANDROID_ABI"
# The emulator's renderer: the Mac's GPU, or ANDROID_EMULATOR_GPU=swiftshader_indirect where there is none (CI).
ANDROID_EMULATOR_GPU="${ANDROID_EMULATOR_GPU:-host}"
ANDROID_CONSOLE_PORT=5620

need_android_sdk() {
  local pkg
  [[ -d "$ANDROID_SDK" ]] ||
    fail "the Android SDK is not at $ANDROID_SDK: install it, or set ANDROID_HOME to where it is (CONTRIBUTING.md)."
  for pkg in "$@"; do
    [[ -d "$ANDROID_SDK/${pkg//;//}" ]] ||
      fail "the Android SDK package $pkg is not installed: $ANDROID_SDK/cmdline-tools/latest/bin/sdkmanager \"$pkg\" (CONTRIBUTING.md)."
  done
}

# Runs Gradle under the compile seat. Only Linux workstations keep a daemon between edits. On Mac it would keep
# its memory after the seat is given back, and the next compile on the seat would not fit (ADR-0012 §1, §2).
android_gradle() {
  local daemon=--no-daemon
  if [[ -z "${CI:-}" && "$(uname -s)" == Linux ]]; then daemon=--daemon; fi
  (cd "$ANDROID_APP" && ANDROID_HOME="$ANDROID_SDK" compiling "gradle $*" ./gradlew --console=plain -q "$daemon" \
    -Pkotlin.compiler.execution.strategy=in-process "$@")
}

check_android_build() {
  need_android_sdk "${ANDROID_SDK_PACKAGES[@]}"
  # The build also fails when a module depends on one that ADR-0010 §6 forbids, saying what to do instead.
  android_gradle assembleDebug ||
    fail 'the Android build failed: fix what Gradle says above (cd app/and && ./gradlew assembleDebug), then check again.'
}

# Downloads the jar $1 from the URL $2 to $4 once, and refuses it when its SHA-256 is not $3.
need_pinned_jar() {
  local name="$1" url="$2" sha256="$3" jar="$4"
  need java "install the JDK of .tool-versions with asdf install java"
  need curl "install curl"
  if [[ ! -f "$jar" ]]; then
    mkdir -p "$(dirname "$jar")"
    curl -fsSL --retry 5 --retry-all-errors --retry-delay 10 -o "$jar.part" "$url" || fail "could not download $name from $url: check the network, then run again."
    mv "$jar.part" "$jar"
  fi
  [[ "$(shasum -a 256 "$jar" | cut -d ' ' -f 1)" == "$sha256" ]] || {
    rm -f "$jar"
    fail "the $name jar from $url does not have the pinned SHA-256 and was removed: run again; if it fails again, do not change the pinned SHA-256 without checking the jar."
  }
}

# ktlint, pinned by version and by the SHA-256 of its jar on Maven Central, formats and checks the hand-written
# Kotlin of app/and in the style of .editorconfig; the generated client and the build output are left alone.
KTLINT_VERSION="1.8.0"
KTLINT_SHA256="369ad2b789f95a011f807e1fcb690ccef80bd7cd014fd139e73ae82dcc0baeab"
KTLINT_URL="https://repo1.maven.org/maven2/com/pinterest/ktlint/ktlint-cli/$KTLINT_VERSION/ktlint-cli-$KTLINT_VERSION-all.jar"
KTLINT_JAR="$ANDROID_APP/build/tools/ktlint-$KTLINT_VERSION.jar"
KTLINT_FILES=('**/*.kt' '**/*.kts' '!**/src/generated/**' '!**/build/**' '!**/.gradle/**')

android_ktlint() {
  need_pinned_jar ktlint "$KTLINT_URL" "$KTLINT_SHA256" "$KTLINT_JAR"
  (cd "$ANDROID_APP" && java -jar "$KTLINT_JAR" --relative --log-level=error "$@" "${KTLINT_FILES[@]}")
}

# Fails on Kotlin that is not formatted as ktlint formats it, and on what Android Lint finds in any module.
check_android_lint() {
  need_android_sdk "${ANDROID_SDK_PACKAGES[@]}"
  android_ktlint ||
    fail 'the Kotlin above (paths under app/and) is not formatted as .editorconfig says: run task android:format, fix by hand what it cannot (each line names its ktlint rule), then check again.'
  android_gradle lint --continue ||
    fail 'Android Lint found the issues above: fix each as its message says (the report of each module is under app/and/<module>/build/reports), then check again. Suppress one only with @Suppress("<issue id>") and a comment that says why.'
}

check_android_format() {
  android_ktlint --format || fail 'ktlint could not fix the lines above: fix each by hand as its rule says.'
  printf 'android: formatted the Kotlin of app/and with ktlint %s\n' "$KTLINT_VERSION"
}

# Layout by window size class (ADR-0010 §4): hand-written Kotlin must not lay out by orientation, screen size or the
# display. Each entry is "<extended regex>|<what to use instead>". Android Lint also holds the orientation lock
# (LockedOrientationActivity, SourceLockedOrientationActivity) and the screen size (ConfigurationScreenWidthHeight),
# without naming the ADR.
ANDROID_LAYOUT_FORBIDDEN=(
  '\.orientation\b|ORIENTATION_(PORTRAIT|LANDSCAPE|SQUARE|UNDEFINED)|orientation is not a layout signal: switch on currentWindowAdaptiveInfoV2().windowSizeClass (height compact for a landscape phone)'
  '\b(screenWidthDp|screenHeightDp|smallestScreenWidthDp)\b|the screen size is not the window size: switch on currentWindowAdaptiveInfoV2().windowSizeClass, and size a component from LocalWindowInfo.current.containerSize'
  '\bscreenLayout\b|SCREENLAYOUT_|the device type is not a layout signal: switch on currentWindowAdaptiveInfoV2().windowSizeClass'
  '\b(widthPixels|heightPixels|getRealMetrics|getRealSize|defaultDisplay|getDefaultDisplay)\b|the display is not the window: switch on currentWindowAdaptiveInfoV2().windowSizeClass, and size a component from LocalWindowInfo.current.containerSize'
  '\b(requestedOrientation|setRequestedOrientation)\b|SCREEN_ORIENTATION_|the app works in every orientation and size (API 36 ignores the lock from 600dp): lay out by currentWindowAdaptiveInfoV2().windowSizeClass instead of locking the orientation'
)

check_android_layout() {
  local failed=0 entry pattern advice hits f
  local files=()
  while IFS= read -r -d '' f; do files+=("$f"); done < <(git -C "$ROOT" ls-files -z --cached --others --exclude-standard -- 'app/and/*.kt' ':!:app/and/**/src/generated/**')
  for entry in "${ANDROID_LAYOUT_FORBIDDEN[@]}"; do
    pattern="${entry%|*}"
    advice="${entry##*|}"
    hits="$(grep -snE -- "$pattern" "${files[@]}" || true)"
    if [[ -n "$hits" ]]; then
      printf '%s\n' "$hits" >&2
      printf 'check: %s (ADR-0010 §4).\n' "$advice" >&2
      failed=1
    fi
  done
  (( failed == 0 )) || fail 'the Kotlin above lays out by device, orientation or screen rather than by window size class (ADR-0010 §4): change it as each line under it says.'
}

# The Kotlin client of the client API (ADR-0003 §2): Fabrikt, pinned by version and by the SHA-256 of its jar on
# Maven Central, generates it from shared/api/openapi.yaml into the committed sources of :core:api.
FABRIKT_VERSION="29.2.0"
FABRIKT_SHA256="3166eac8c37ebdae70cfc3c52a953c25ab20f03494675a56f1c8b3c9de603458"
FABRIKT_URL="https://repo1.maven.org/maven2/io/fabrikt/fabrikt/$FABRIKT_VERSION/fabrikt-$FABRIKT_VERSION.jar"
FABRIKT_JAR="$ANDROID_APP/build/tools/fabrikt-$FABRIKT_VERSION.jar"
ANDROID_API_SOURCES="$ANDROID_APP/core/api/src/generated/kotlin"
ANDROID_API_PACKAGE="dev.mycroblog.core.api"
FABRIKT_OPTIONS=(
  --targets HTTP_MODELS --targets CLIENT
  --http-client-target KTOR --http-client-opts GROUP_BY_TAG
  --serialization-library KOTLINX_SERIALIZATION --instant-library KOTLIN_TIME_INSTANT
  --http-model-opts FAULT_TOLERANT_ENUMS --validation-library NO_VALIDATION
)

# Downloads the Fabrikt jar once, and refuses it when its SHA-256 is not the pinned one.
need_fabrikt() {
  need_pinned_jar Fabrikt "$FABRIKT_URL" "$FABRIKT_SHA256" "$FABRIKT_JAR"
}

# Writes the Kotlin client that shared/api/openapi.yaml generates into the directory $1, replacing what it held.
android_api_generate() {
  local dest="$1" work
  need_fabrikt
  work="$(mobile_api_workdir)"
  # The English locale keeps Fabrikt's messages, and anything it derives from the locale, the same on every machine.
  java -Duser.language=en -Duser.country=US -Dfile.encoding=UTF-8 -jar "$FABRIKT_JAR" \
    --api-file "$work/openapi.json" --base-package "$ANDROID_API_PACKAGE" --output-directory "$work" \
    "${FABRIKT_OPTIONS[@]}" >"$work/log" 2>&1 || {
    cat "$work/log" >&2
    rm -rf "$work"
    fail "Fabrikt could not generate the Kotlin client from shared/api/openapi.yaml: fix what it says above (the document comes from my; never edit it here)."
  }
  rm -rf "$dest"
  mkdir -p "$(dirname "$dest")"
  mv "$work/src/main/kotlin" "$dest"
  rm -rf "$work"
}

# Writes the client into the committed sources, or into the directory $1, which must be new or empty.
check_android_api_generate() {
  local out="${1:-}"
  if [[ -n "$out" ]]; then
    [[ ! -e "$out" || ( -d "$out" && -z "$(ls -A "$out")" ) ]] ||
      fail "OUT=$out is not a new or empty directory: name one that is, so that nothing in it is replaced."
    android_api_generate "$out"
  else
    android_api_generate "$ANDROID_API_SOURCES"
  fi
  printf 'android: generated the Kotlin client from shared/api/openapi.yaml into %s\n' "${out:-${ANDROID_API_SOURCES#"$ROOT"/}}"
}

# Regenerates the Kotlin client into a temporary directory and fails when it differs from the committed one.
ANDROID_API_CHECK_DIR=""
android_api_check_cleanup() { [[ -n "$ANDROID_API_CHECK_DIR" ]] && rm -rf "$ANDROID_API_CHECK_DIR"; }
check_android_api_check() {
  local tmp diffs
  tmp="$(mktemp -d)"
  ANDROID_API_CHECK_DIR="$tmp"
  on_exit android_api_check_cleanup
  android_api_generate "$tmp/kotlin"
  diffs="$(diff -rq "$ANDROID_API_SOURCES" "$tmp/kotlin" 2>&1 | sed -e "s|$ANDROID_API_SOURCES|${ANDROID_API_SOURCES#"$ROOT"/}|g" -e "s|$tmp/kotlin|(generated)|g" || true)"
  if [[ -n "$diffs" ]]; then
    printf '%s\n' "$diffs" | head -n 20 >&2
    (( $(wc -l <<<"$diffs") > 20 )) && printf '... and %s more\n' "$(( $(wc -l <<<"$diffs") - 20 ))" >&2
    fail "the Kotlin client in ${ANDROID_API_SOURCES#"$ROOT"/} is not what shared/api/openapi.yaml generates: run task api:generate and commit the result (never edit the generated code by hand)."
  fi
}

EMULATOR_PID=""
on_exit stop_emulator

stop_emulator() {
  if [[ -n "$EMULATOR_PID" ]] && kill -0 "$EMULATOR_PID" 2>/dev/null; then
    "$ANDROID_SDK/platform-tools/adb" -s "emulator-$ANDROID_CONSOLE_PORT" emu kill >/dev/null 2>&1 ||
      kill "$EMULATOR_PID" 2>/dev/null || true
    wait "$EMULATOR_PID" 2>/dev/null || true
  fi
  EMULATOR_PID=""
}

# Stops the emulator and gives the device seat back.
release_device() {
  stop_emulator
  "$SLOT" release device $$ || true
}

# Boots the AVD drive-<kind> (the one scripts/drive uses) as emulator-$ANDROID_CONSOLE_PORT, creating it as a
# <profile> when it is missing, and waits until it has booted. release_device stops it.
boot_android() {
  local profile="$2" avd="drive-$1" serial="emulator-$ANDROID_CONSOLE_PORT" adb deadline log
  adb="$ANDROID_SDK/platform-tools/adb"
  if ! "$ANDROID_SDK/emulator/emulator" -list-avds | grep -qx "$avd"; then
    local out
    # avdmanager writes under XDG_CONFIG_HOME when it is set (a CI runner sets it), and the emulator never reads there.
    out="$(echo no | env -u XDG_CONFIG_HOME "$ANDROID_SDK/cmdline-tools/latest/bin/avdmanager" create avd -n "$avd" -k "$ANDROID_IMAGE" -d "$profile" 2>&1)" || {
      printf '%s\n' "$out" >&2
      fail "could not create the AVD $avd from $ANDROID_IMAGE (avdmanager says why above): install the image with sdkmanager, or create it in Android Studio's Device Manager as a $profile, then check again."
    }
    [[ -f "$ANDROID_AVD_HOME/$avd.ini" ]] || {
      printf '%s\n' "$out" >&2
      fail "avdmanager created $avd somewhere other than $ANDROID_AVD_HOME, where the emulator looks: set ANDROID_AVD_HOME to where it went (above), then check again."
    }
  fi
  log="$(mktemp)"
  "$ANDROID_SDK/emulator/emulator" -avd "$avd" -port "$ANDROID_CONSOLE_PORT" -no-window -no-snapshot-save -no-boot-anim \
    -no-audio -gpu "$ANDROID_EMULATOR_GPU" >"$log" 2>&1 &
  EMULATOR_PID=$!
  seat_device "android:$serial"
  "$adb" start-server >/dev/null 2>&1
  deadline=$(( SECONDS + 300 ))
  until [[ "$("$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; do
    if ! kill -0 "$EMULATOR_PID" 2>/dev/null; then
      tail -n 20 "$log" >&2
      fail "the emulator of $avd stopped before it booted (above): if $avd runs elsewhere, stop it, then check again."
    fi
    (( SECONDS < deadline )) || fail "$avd did not boot in 5 minutes: run it from Android Studio's Device Manager to see why."
    sleep 2
  done
  rm -f "$log"
}

# The test layers of the Android app that run on the JVM (ADR-0006 §1): the unit tests and the integration tests, the
# last against the local my at MY_URL (task android:test starts it with task my:up).
check_android_verify() {
  need_android_sdk "${ANDROID_SDK_PACKAGES[@]}"
  local failed=0
  android_ktlint || { echo 'android:check failed: run task android:format and fix remaining ktlint errors.' >&2; failed=1; }
  (check_android_layout) || failed=1
  (check_android_resources) || failed=1
  check_android_test assembleDebug lint || failed=1
  return "$failed"
}

# The resources of every module end in one table, where a name that two modules define keeps the value of one of them.
check_android_resources() {
  local twice
  twice="$(cd "$ANDROID_APP" && find . -path '*/src/main/res/values/*.xml' -not -path '*/build/*' \
    -exec grep -HoE '<(string|plurals|string-array|color|dimen|style|bool|integer) name="[^"]+"' {} + |
    sed -E 's#^\./(.*)/src/main/res/[^:]*:<([a-z-]+) name="([^"]+)"#\2 \3 \1#' | sort -u |
    awk '{ key = $1 " " $2; count[key]++; modules[key] = modules[key] " " $3 }
      END { for (key in count) if (count[key] > 1) print key ":" modules[key] }' | sort)"
  [[ -z "$twice" ]] && return
  printf '%s\n' "$twice" >&2
  fail 'the modules above define a resource of the same name, and the app shows the text of only one of them: rename it in one module, with the prefix of that module.'
}

check_android_test() {
  need_android_sdk "${ANDROID_SDK_PACKAGES[@]}"
  local url="${MY_URL:-}" tasks=(:core:model:test :core:api:test testDebugUnitTest) module
  # ANDROID_INTEGRATION names the modules whose integration tests run, for scripts/kit check; without it, both. Gradle
  # cannot see the server they talk to, so it runs them whenever they are asked for.
  for module in ${ANDROID_INTEGRATION-:core:api :core:data}; do tasks+=("$module:integrationTest"); done
  [[ -n "$url" ]] || url="$("$ROOT/scripts/my.sh" url)"
  MY_URL="$url" android_gradle "$@" "${tasks[@]}" --continue ||
    fail "Android verification failed. See each failing Gradle task above: assembleDebug/lint belong to android:check, test and integrationTest tasks to android:test."

}

# The UI-flow tests of the Android app (ADR-0006 §1), the instrumented tests of app/src/androidTest, on the phone
# emulator drive-phone under the device seat.
check_android_test_flow() {
  need_android_sdk "${ANDROID_SDK_PACKAGES[@]}" emulator "cmdline-tools;latest" "$ANDROID_IMAGE"
  android_gradle :app:assembleDebug :app:assembleDebugAndroidTest ||
    fail 'the Android build failed: fix what Gradle says above (cd app/and && ./gradlew :app:assembleDebugAndroidTest), then check again.'
  local url port
  url="$("$ROOT/scripts/my.sh" url)" || fail "no local my answers: start it with task my:up (task android:test-flow does)."
  port="${url##*:}"
  take_device "the Android UI-flow tests"
  boot_android phone pixel_9
  port="${port%%/*}"
  # The emulator reaches the host's loopback, where the local my listens, at 10.0.2.2 (myUrl). Signing in needs the
  # issuer my names, http://localhost:PORT (myLocalUrl): adb reverse takes the app's and the browser's localhost there.
  "$ANDROID_SDK/platform-tools/adb" -s "emulator-$ANDROID_CONSOLE_PORT" reverse "tcp:$port" "tcp:$port" >/dev/null ||
    fail "adb reverse tcp:$port failed on drive-phone: run it by hand to see why, then check again."
  ANDROID_SERIAL="emulator-$ANDROID_CONSOLE_PORT" android_gradle :app:connectedDebugAndroidTest \
    "-Pandroid.testInstrumentationRunnerArguments.myUrl=http://10.0.2.2:$port" \
    "-Pandroid.testInstrumentationRunnerArguments.myLocalUrl=http://localhost:$port" ||
    fail "the Android UI-flow tests failed on drive-phone: fix what each failed test says above; the report is app/and/app/build/reports/androidTests/connected/debug/index.html."
  printf 'check: the UI-flow tests pass on drive-phone (pixel_9)\n'
  release_device
}

# The store screenshots of every Android device into the folder $1. StoreScenesTest draws them on the JVM from recorded
# answers, without an emulator and without a my.
android_shots() {
  local out="$1" drawn
  [[ -n "$out" ]] || fail 'usage: android-shots <folder>'
  need_android_sdk "${ANDROID_SDK_PACKAGES[@]}"
  need node "install node with asdf install nodejs"
  drawn="$(mktemp -d)"
  SHOTS="$drawn" android_gradle :app:testDebugUnitTest --tests '*StoreScenesTest' ||
    fail 'a scene did not open: the report of app/and/app/build/reports/tests says which one and why.'
  node "$ROOT/tools/shots/arrange.mjs" "$drawn" "$out" phone tablet-7 tablet-10 || fail "the screenshots in $drawn cannot be used (above)."
  rm -rf "$drawn"
}

# The push relay (ADR-0005): its dependencies at the versions of relay/bun.lock, the type check, the lint, and the bundle
# of the Worker (relay/src/worker.ts), built as Cloudflare Workers loads it.
check_relay() {
  need bun "install bun with asdf install bun (CONTRIBUTING.md)"
  cd "$ROOT/relay"
  bun install --frozen-lockfile ||
    fail 'bun install failed in relay/: when relay/package.json changed, run bun install there and commit relay/bun.lock.'
  bun run typecheck || fail 'the relay does not type-check: fix what tsc says above (cd relay && bun run typecheck).'
  bun run lint || fail 'the relay has lint findings: fix them, or apply the safe fixes with cd relay && bun run lint --write.'
  bun run build || fail 'the Worker does not bundle: fix what bun build says above (cd relay && bun run build).'
  printf 'check: the relay type-checks, lints and bundles\n'
}

# The relay's tests (ADR-0006 §1): the unit tests of relay/test with fake APNs and FCM, then the integration tests of
# relay/integration, where the local my sends its Web Push through the relay. my reaches the relay over HTTPS with the
# certificate my makes for its fake push service, whose CA it trusts (MY_CERTS).
check_relay_test() {
  need bun "install bun with asdf install bun (CONTRIBUTING.md)"
  local url main
  url="$("$ROOT/scripts/my.sh" url)" || fail "no local my answers: start it with task my:up (task relay:test does)."
  main="$(dirname "$(git -C "$ROOT" rev-parse --path-format=absolute --git-common-dir)")"
  cd "$ROOT/relay"
  bun install --frozen-lockfile >/dev/null || fail 'bun install failed in relay/: run it there to see why.'
  bun test ./test || fail 'the relay unit tests failed: fix what each failed test says above (cd relay && bun test ./test).'
  MY_URL="$url" MY_CERTS="$main/.tmp/my/.tmp/mailpit" bun test ./integration ||
    fail 'the relay integration tests failed: fix what each failed test says above; my logs to .tmp/my.log.'
  printf 'check: the relay tests pass, against fakes and against the local my\n'
}

case "${1:-}" in
  markdown) check_markdown ;;
  fullwidth-parens) check_fullwidth_parens ;;
  knowledge-size) check_knowledge_size ;;
  shell) check_shell ;;
  tools) check_tools ;;
  tool-versions) check_tool_versions ;;
  xcode-version) check_xcode_version ;;
  ios-generate) check_ios_generate ;;
  ios-imports) check_ios_imports ;;
  ios-lint) check_ios_lint ;;
  ios-format) check_ios_format ;;
  ios-layout) check_ios_layout ;;
  ios-dependencies) check_ios_dependencies ;;
  ios-packages) check_ios_packages ;;
  ios-build) check_ios_build ;;
  ios-test) check_ios_test ;;
  ios-quick) (cd "$IOS/Packages/Features" && ios_xcodebuild -scheme Features -derivedDataPath "$IOS_BUILD/packages/Features" -quiet) ;;
  ios-package-build) ios_package_build ;;
  ios-package-tests) ios_package_tests ;;
  ios-app-products) ios_app_products ;;
  ios-run-products) ios_run_products "${2:-}" ;;
  ios-shots) ios_shots "${2:-}" "${3:-}" ;;
  ios-test-flow) check_ios_test_flow ;;
  ios-api-generate) check_ios_api_generate "${2:-}" ;;
  ios-api-check) check_ios_api ;;
  android-build) check_android_build ;;
  android-lint) check_android_lint ;;
  android-format) check_android_format ;;
  android-layout) check_android_layout ;;
  android-resources) check_android_resources ;;
  android-verify) check_android_verify ;;
  android-quick) android_gradle :core:model:test :feature:timeline:impl:testDebugUnitTest :feature:settings:impl:compileDebugKotlin ;;
  android-test) check_android_test ;;
  android-test-flow) check_android_test_flow ;;
  android-shots) android_shots "${2:-}" ;;
  android-api-generate) check_android_api_generate "${2:-}" ;;
  android-api-check) check_android_api_check ;;
  relay-check) check_relay ;;
  relay-test) check_relay_test ;;
  *) fail "unknown check ${1:-(none)}: run the checks with task check (task --list shows them)." ;;
esac
