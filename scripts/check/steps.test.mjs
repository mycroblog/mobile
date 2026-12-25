// Tests of which checks a working tree needs (scripts/check/steps.mjs, ADR-0012 §3), on a small repository of the
// same shape: packages and modules that name what they depend on.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { plan } from './steps.mjs';

const STEPS = fileURLToPath(new URL('./steps.mjs', import.meta.url));

const FILES = {
  'scripts/check/run.sh': 'checks',
  'docs/guide.md': 'guide',
  'shared/fixtures/post.json': '{}',
  'shared/api/my-commit': 'abc',
  'relay/src/index.ts': 'relay',
  'app/ios/App/App.swift': 'app',
  'app/ios/Packages/Domain/Package.swift': '.target(name: "Domain"), .testTarget(name: "DomainTests")',
  'app/ios/Packages/Domain/Sources/Post.swift': 'post',
  'app/ios/Packages/DesignSystem/Package.swift': '.target(name: "DesignSystem")',
  'app/ios/Packages/API/Package.swift':
    '.package(path: "../Domain"), .testTarget(name: "APITests"), .testTarget(name: "APIIntegrationTests")',
  'app/ios/Packages/API/Sources/Client.swift': 'client',
  'app/ios/Packages/Features/Package.swift':
    '.package(path: "../Domain"), .package(path: "../DesignSystem"), .testTarget(name: "FeaturesUnitTests")',
  'app/ios/Packages/Features/Sources/Screen.swift': 'screen',
  'app/and/core/model/build.gradle.kts': '',
  'app/and/core/model/src/Post.kt': 'post',
  'app/and/core/api/build.gradle.kts': 'api(project(":core:model"))',
  'app/and/core/api/src/Client.kt': 'client',
  'app/and/core/data/build.gradle.kts': 'api(project(":core:model"))\nimplementation(project(":core:api"))',
  'app/and/core/social/build.gradle.kts': 'implementation(project(":core:model"))',
  'app/and/core/social/src/Row.kt': 'row',
};

// A repository whose origin/main is its first commit, and what to do in it.
function repository(t) {
  const cwd = mkdtempSync(join(tmpdir(), 'mobile-steps-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const git = (...args) => execFileSync('git', ['-c', 'user.name=test', '-c', 'user.email=test@example.org',
    '-c', 'commit.gpgsign=false', ...args], { cwd, encoding: 'utf8' }).trim();
  const write = (file, text) => {
    mkdirSync(join(cwd, dirname(file)), { recursive: true });
    writeFileSync(join(cwd, file), text);
  };
  git('init', '--quiet', '--initial-branch=work');
  for (const [file, text] of Object.entries(FILES)) write(file, text);
  git('add', '.');
  git('commit', '-qm', 'base');
  git('update-ref', 'refs/remotes/origin/main', 'HEAD');
  const needed = (root = cwd) => plan(root, 'darwin').needed.filter(unit => !unit.always).map(unit => unit.name).sort();
  return { cwd, git, write, needed };
}

test('a tree that is origin/main needs only the checks of what git does not hold', (t) => {
  const { cwd, needed } = repository(t);
  assert.deepEqual(needed(), []);
  assert.deepEqual(plan(cwd, 'darwin').needed.map(unit => unit.name), ['toolchain', 'docs']);
});

test('a change needs the checks of what reads it, committed or not', (t) => {
  const { git, write, needed } = repository(t);
  write('app/ios/Packages/Features/Sources/Screen.swift', 'changed');
  const features = ['ios-app', 'ios-integration-keychain', 'ios-package-Features', 'ios-static', 'ios-unit-Features'];
  assert.deepEqual(needed(), features);
  git('commit', '-qam', 'change');
  assert.deepEqual(needed(), features);
  write('app/ios/Packages/Features/Sources/New.swift', 'untracked');
  assert.deepEqual(needed(), features);
});

test('a change of a package needs the checks of every package that depends on it', (t) => {
  const { write, needed } = repository(t);
  write('app/ios/Packages/Domain/Sources/Post.swift', 'changed');
  assert.deepEqual(needed(), [
    'ios-app', 'ios-integration-API', 'ios-integration-keychain', 'ios-package-API', 'ios-package-Domain',
    'ios-package-Features', 'ios-static', 'ios-unit-API', 'ios-unit-Domain', 'ios-unit-Features',
  ]);
});

test('the integration tests of a module run when it or a module it depends on changes', (t) => {
  const { git, write, needed } = repository(t);
  write('app/and/core/social/src/Row.kt', 'changed');
  assert.deepEqual(needed(), ['android']);
  git('checkout', '-q', '.');
  write('app/and/core/api/src/Client.kt', 'changed');
  assert.deepEqual(needed(), ['android', 'android-integration-core-api', 'android-integration-core-data']);
  git('checkout', '-q', '.');
  write('app/and/core/model/src/Post.kt', 'changed');
  assert.deepEqual(needed(), ['android', 'android-integration-core-api', 'android-integration-core-data']);
});

test('the expected data of both apps needs their tests and no build of a package alone', (t) => {
  const { write, needed } = repository(t);
  write('shared/fixtures/post.json', '{"id": 1}');
  assert.deepEqual(needed(), [
    'android', 'android-integration-core-api', 'android-integration-core-data', 'ios-integration-API',
    'ios-integration-keychain', 'ios-unit-API', 'ios-unit-Domain', 'ios-unit-Features', 'relay-test',
  ]);
});

test('a change of how the checks run needs the checks of the scripts, and a pinned tool every build and test', (t) => {
  const { git, write, needed } = repository(t);
  write('scripts/check/run.sh', 'changed');
  assert.deepEqual(needed(), ['harness']);
  git('checkout', '-q', '.');
  write('.xcode-version', '27.0');
  for (const unit of ['android', 'android-integration-core-api', 'ios-app', 'ios-package-Domain', 'ios-unit-Features',
    'kotlin-client', 'relay', 'swift-client']) {
    assert.ok(needed().includes(unit), unit);
  }
  assert.ok(!needed().includes('harness'));
});

test('a document needs no check of an app, and iOS is left to the merge queue off macOS', (t) => {
  const { cwd, write, needed } = repository(t);
  write('docs/guide.md', 'changed');
  assert.deepEqual(needed(), []);
  write('app/ios/Packages/Domain/Sources/Post.swift', 'changed');
  assert.deepEqual(plan(cwd, 'linux').needed.filter(unit => !unit.always).map(unit => unit.name), []);
});

test('a check that passed does not run again on the same files, in any worktree, and runs again when they change', (t) => {
  const { cwd, git, write, needed } = repository(t);
  write('app/and/core/social/src/Row.kt', 'changed');
  git('commit', '-qam', 'change');
  const run = (...args) => execFileSync('node', [STEPS, ...args], { cwd, encoding: 'utf8' });
  const [, unit, fingerprint] = run('plan').split('\n').find(line => line.startsWith('android:verify ')).split(' ');
  assert.equal(unit, 'android');
  run('pass', fingerprint);
  assert.deepEqual(needed(), []);

  const other = join(cwd, '..', `${cwd.split('/').pop()}-other`);
  t.after(() => rmSync(other, { recursive: true, force: true }));
  git('worktree', 'add', '-q', other, 'HEAD');
  assert.deepEqual(needed(other), []);

  write('app/and/core/social/src/Row.kt', 'changed again');
  assert.deepEqual(needed(), ['android']);
  // What another check reads does not bring back the one that passed.
  git('checkout', '-q', '.');
  write('relay/src/index.ts', 'changed');
  assert.deepEqual(needed(), ['relay', 'relay-test']);
});
