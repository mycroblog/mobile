// What both platforms of the app-driving tool share.

export class StepError extends Error {
  constructor(message, reply) {
    super(message);
    this.reply = reply;
  }
}

export function need(value, what, step) {
  if (value === undefined || value === true || value === '') {
    throw new StepError(`${step} needs ${what}: scripts/drive <os> ${step} --help`);
  }
  return value;
}

export function oneOf(value, allowed, step) {
  if (!allowed.includes(value)) {
    throw new StepError(`${step} takes one of ${allowed.join(', ')}, not "${value ?? ''}"`);
  }
  return value;
}

export function target(positional, flags, step, { labelFlag = null, idFlag = 'id', atFlag = 'at' } = {}) {
  if (flags[idFlag] && flags[idFlag] !== true) return { id: flags[idFlag] };
  if (atFlag && flags[atFlag] && flags[atFlag] !== true) {
    const m = /^(\d+(?:\.\d+)?),(\d+(?:\.\d+)?)$/.exec(flags[atFlag]);
    if (!m) throw new StepError(`--at takes <x>,<y>, not "${flags[atFlag]}"`);
    return { x: Number(m[1]), y: Number(m[2]) };
  }
  const label = labelFlag ? flags[labelFlag] : positional[0];
  if (label && label !== true) return { label };
  return null;
}

export function parseSize(value, step) {
  const m = /^(\d+)x(\d+)$/.exec(value ?? '');
  if (!m) throw new StepError(`${step} takes <width>x<height> or reset, not "${value ?? ''}"`);
  return { width: Number(m[1]), height: Number(m[2]) };
}

export function parseData(flags) {
  const data = {};
  for (const kv of [].concat(flags.data ?? [])) {
    const i = String(kv).indexOf('=');
    if (i < 1) throw new StepError(`--data takes <key>=<value>, not "${kv}"`);
    // A value that reads as JSON (7, true, {"a":1}) is sent as that value, anything else as a string.
    const raw = kv.slice(i + 1);
    try {
      data[kv.slice(0, i)] = JSON.parse(raw);
    } catch {
      data[kv.slice(0, i)] = raw;
    }
  }
  return data;
}

// The runner of a started session, with the app every step acts on.
export function runnerOf(deps, name) {
  const state = () => {
    const s = deps.readState(name);
    if (!s) throw new StepError(`no ${name} session: run "scripts/drive ${name} start" first`);
    return s;
  };
  return {
    state,
    app() {
      const s = state();
      if (!s.app) throw new StepError(`no app yet: run "scripts/drive ${name} launch <app id>" first`);
      return s.app;
    },
    async call(op, args = {}, { withApp = true } = {}) {
      const s = state();
      const request = { op, ...args };
      if (withApp && s.app) request.app = s.app;
      const reply = await deps.send(s.port, request);
      if (!reply.ok) throw new StepError(reply.error ?? `${op} failed`, reply);
      return reply;
    },
  };
}

// A swipe and a long press name what they act on as a tap does. The runner finds it and chooses the path.
export async function swipe(ctx, [direction, ...rest], flags) {
  oneOf(direction, ['left', 'right'], 'swipe');
  const t = target(rest, flags, 'swipe');
  if (!t) need(undefined, 'a label, --id <id> or --at <x>,<y> after the direction', 'swipe');
  return ctx.runner.call('swipe', { direction, ...t });
}

export async function press(ctx, positional, flags) {
  const t = target(positional, flags, 'press');
  if (!t) need(undefined, 'a label, --id <id> or --at <x>,<y>', 'press');
  return ctx.runner.call('press', t);
}

// The target may be a tiny label inside a row. Only its nearest scrollable ancestor can supply swipe bounds.
// Resolve it on the settled accessibility tree on both platforms, including the container itself if named.
export async function scroll(ctx, [direction], flags) {
  oneOf(direction, ['up', 'down', 'left', 'right'], 'scroll');
  if (flags.in !== undefined) need(flags.in, 'a label after --in', 'scroll');
  const match = target([], flags, 'scroll', { labelFlag: 'in', atFlag: null });
  if (!match) return ctx.runner.call('scroll', { direction });
  const screen = await ctx.runner.call('look');
  function find(node, frame) {
    if (node.states?.includes('scrollable')) frame = node.frame;
    if (match.label ? node.label === match.label : node.id === match.id || node.id?.endsWith(':id/' + match.id)) {
      return { frame };
    }
    for (const child of node.children ?? []) {
      const found = find(child, frame);
      if (found) return found;
    }
  }
  const found = find(screen.tree);
  const name = match.label ?? match.id;
  if (!found) throw new StepError(`scroll: no element named "${name}"`, screen);
  const frame = found.frame;
  if (!frame || frame.length !== 4 || !frame.every(Number.isFinite) || frame[2] <= 0 || frame[3] <= 0) {
    throw new StepError(`scroll: no visible scrollable container for "${name}"`, screen);
  }
  return ctx.runner.call('scroll', { direction, frame });
}
