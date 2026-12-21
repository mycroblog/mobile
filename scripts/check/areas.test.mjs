import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { cpSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';

// Use real diffs so that a deletion or rename cannot leave a stale generated client unchecked.
test('only changes to generator inputs and outputs require regenerating committed clients', (t) => {
  const cwd = mkdtempSync(join(tmpdir(), 'mobile-areas-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const run = (program, ...args) => execFileSync(program, args, { cwd, encoding: 'utf8' }).trim();
  const git = (...args) => run('git', '-c', 'user.name=test', '-c', 'user.email=test@example.org',
    '-c', 'commit.gpgsign=false', ...args);
  git('init', '--quiet');
  mkdirSync(join(cwd, 'scripts'));
  cpSync(new URL('../kit', import.meta.url), join(cwd, 'scripts/kit'));
  const commit = () => {
    git('add', '.');
    git('commit', '-qm', 'test');
  };
  commit();
  const clients = () => run('scripts/kit', 'areas', 'HEAD^', 'HEAD')
    .split('\n').filter(area => area.endsWith('-client')).sort();
  const both = ['kotlin-client', 'swift-client'];
  for (const [file, expected] of [
    ['app/ios/Packages/Features/Sources/Screen.swift', []],
    ['app/ios/Packages/API/Sources/API/Lookup.swift', []],
    ['app/and/core/api/src/test/Timeline.kt', []],
    ['shared/fixtures/post.json', []],
    ['shared/api/my-commit', []],
    ['shared/api/openapi.yaml', both],
    ['scripts/check/api-scope.mjs', both],
    ['scripts/check/run.sh', both],
    ['.tool-versions', both],
    ['app/ios/Tools/APIGenerator/Package.resolved', ['swift-client']],
    ['app/ios/Packages/API/openapi-generator-config.yaml', ['swift-client']],
    ['app/ios/Packages/API/Sources/GeneratedAPI/Client.swift', ['swift-client']],
    ['app/and/core/api/src/generated/kotlin/Post.kt', ['kotlin-client']],
  ]) {
    mkdirSync(join(cwd, dirname(file)), { recursive: true });
    writeFileSync(join(cwd, file), file);
    commit();
    assert.deepEqual(clients(), expected, file);
  }
  git('mv', 'app/and/core/api/src/generated/kotlin/Post.kt', 'Post.kt');
  commit();
  assert.deepEqual(clients(), ['kotlin-client']);
});
