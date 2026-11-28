#!/usr/bin/env node
// PreToolUse hook of every session and role: a Bash call never waits for another process in a polling loop. A loop such
// as `until ! pgrep -f "scripts/kit check"; do sleep 10; done` matches its own shell, whose command line holds the
// pattern, and never ends. Run the command itself instead, in the foreground or in the background, and wait for its
// completion notification (ADR-0012).
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';

const INSTEAD =
  'Do not wait for another process in a loop: run the command itself, in the foreground or with run_in_background, ' +
  'and wait for its completion notification. A loop on `pgrep -f` matches its own shell and never ends.';

// A shell loop keyword where a command can start: at the beginning, or after ; & | ( { or a newline.
const LOOP = /(?:^|[;&|({\n]\s*|\bdo\s+|\bthen\s+)(?:until|while)\s/;
const POLL = /\b(?:sleep|pgrep)\b/;
// Quoted text is data, such as a grep pattern, not a command.
const QUOTED = /'[^']*'|"(?:[^"\\]|\\.)*"/g;

// Returns null to let the call through, else the reason it is refused.
export function decide(call) {
  if (call.tool_name !== 'Bash') return null;
  const command = String(call.tool_input?.command ?? '').replace(QUOTED, "''");
  if (LOOP.test(command) && POLL.test(command)) return INSTEAD;
  return null;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const reason = decide(JSON.parse(fs.readFileSync(0, 'utf8')));
  if (reason) {
    process.stdout.write(JSON.stringify({
      hookSpecificOutput: { hookEventName: 'PreToolUse', permissionDecision: 'deny', permissionDecisionReason: reason },
    }));
  }
}
