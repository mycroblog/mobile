// Tests of the hook that refuses polling wait loops.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { decide } from './no-wait-loops.mjs';

const bash = (command) => decide({ tool_name: 'Bash', tool_input: { command } });

test('polling wait loops are refused with what to do instead', () => {
  for (const command of [
    'until ! pgrep -f "scripts/kit check" >/dev/null; do sleep 10; done; tail -30 out.log',
    'while pgrep -f gradle; do sleep 5; done',
    'cd app && until [ -f done ]; do sleep 1; done',
    'while true; do curl -s localhost:8790 && break; sleep 2; done',
    'echo start\nuntil test -s log; do\n  sleep 3\ndone',
  ]) {
    const reason = bash(command);
    assert.ok(reason, command);
    assert.match(reason, /run_in_background/);
  }
});

test('other loops, single process lookups and other tools pass', () => {
  for (const command of [
    'scripts/kit check',
    'pgrep -fl xcodebuild',
    'ps -axo pid,etime,command | grep until',
    'for p in 1 2 3; do kill $p; done',
    'while read -r line; do echo "$line"; done < list.txt',
    'sleep 1',
    'grep -n "until" docs/adr/0008-data-and-sync.md',
    'ps -axo pid,command | grep -E "until |while .*sleep|pgrep -f"',
  ]) {
    assert.equal(bash(command), null, command);
  }
  assert.equal(decide({ tool_name: 'Read', tool_input: { file_path: 'until-sleep.md' } }), null);
});

test('run as a hook, it denies a loop and stays silent otherwise', () => {
  const hook = path.join(path.dirname(fileURLToPath(import.meta.url)), 'no-wait-loops.mjs');
  const run = (command) =>
    execFileSync('node', [hook], { input: JSON.stringify({ tool_name: 'Bash', tool_input: { command } }) }).toString();
  const denied = JSON.parse(run('until ! pgrep -f x; do sleep 1; done'));
  assert.equal(denied.hookSpecificOutput.permissionDecision, 'deny');
  assert.equal(run('scripts/kit check'), '');
});
