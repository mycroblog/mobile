import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

// Commands run against a fixed sequence of GitHub snapshots. No network or checkout is used.
function land(t, snapshots, check = 'pass') {
  const cwd = mkdtempSync(join(tmpdir(), 'kit-land-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const fake = (name, script) => writeFileSync(join(cwd, name),
    '#!/bin/sh\necho "' + name + ' $1 $2" >> commands\n' + script, { mode: 0o755 });
  fake('sleep', 'exit 0');
  fake('git', 'exit 0');
  fake('gh', `
case "$1 $2" in
  'api graphql')
    index=$(cat count)
    echo $((index + 1)) > count
    cat "snapshot-$index" ;;
  'pr merge') exit 0 ;;
  'pr checks') echo "$CHECK"; test "$CHECK" != fail ;;
  'run list') echo "$*" >> commands; echo 'failure: https://example.org/actions/runs/42' ;;
  'pr view') echo '#75' ;;
  *) exit 1 ;;
esac
`);
  writeFileSync(join(cwd, 'count'), '0');
  snapshots.forEach(({ event, ...state }, index) => {
    const pullRequest = { headRefName: 'fix/75-watch', state: 'OPEN', ...state,
      timelineItems: { nodes: event ? [event] : [] } };
    writeFileSync(join(cwd, 'snapshot-' + index), JSON.stringify({ data: { repository: { pullRequest } } }));
  });
  const result = spawnSync(fileURLToPath(new URL('../kit', import.meta.url)), ['pr', 'land', '75'], {
    cwd, env: { ...process.env, PATH: cwd + ':' + process.env.PATH, CHECK: check }, encoding: 'utf8', timeout: 8000,
  });
  assert.ifError(result.error);
  return { ...result, commands: readFileSync(join(cwd, 'commands'), 'utf8') };
}

const old = { id: 'past', reason: 'invalid_merge_commit' };
const queued = { mergeQueueEntry: { id: 'current', headCommit: { oid: 'group' } }, event: { id: 'added' } };

test('a previous removal does not interrupt pending auto-merge or the successful queue entry', (t) => {
  const result = land(t, [{ event: old }, { event: old, autoMergeRequest: { enabledAt: 'now' } },
    queued, { state: 'MERGED' }]);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /merged #75/);
  assert.doesNotMatch(result.commands, /gh run list/);
});

test('failed merge group reports its run even when PR checks passed', (t) => {
  const result = land(t, [{}, queued, { event: { id: 'new', reason: 'failed_checks', beforeCommit: { oid: 'failed' } } }]);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /failed_checks.*actions\/runs\/42/);
  assert.match(result.commands, /--event merge_group --commit failed/);
  assert.doesNotMatch(result.commands, /git /);
});

test('an invalid merge commit that never produced a run fails on the first poll', (t) => {
  const result = land(t, [{ event: old }, { event: { ...old, id: 'new' } }]);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /invalid_merge_commit.*no merge group commit/);
  assert.doesNotMatch(result.commands, /sleep|gh run list/);
});

test('a previously queued PR is followed without re-enqueueing and failing PR checks still stop the command', (t) => {
  const result = land(t, [queued, queued], 'fail');
  assert.equal(result.status, 1);
  assert.match(result.stderr, /a check of #75 failed/);
  assert.doesNotMatch(result.commands, /gh pr merge/);
});

test('a missing entry without auto-merge cannot leave an open PR polling forever', (t) => {
  const result = land(t, [queued, {}, {}, {}]);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /no queue entry or pending auto-merge/);
  assert.match(result.commands, /--commit group/);
});
