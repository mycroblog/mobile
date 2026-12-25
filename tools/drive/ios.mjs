// The iOS Simulator side of the app-driving tool: simctl and devicectl for the device, the XCUITest runner of
// tools/drive/ios for the screen, and idb for the iPhone Duo hinge, which no public Apple tool can set (ADR-0011 §3).
import path from 'node:path';
import { StepError, need, oneOf, parseData, parseSize, press, runnerOf, scroll, swipe, target } from './common.mjs';

const DEVICES = { phone: 'iPhone 18 Pro', duo: 'iPhone Duo', ipad: 'iPad Air 11-inch (M4)' };
const ORIENTATIONS = ['portrait', 'landscape-left', 'landscape-right', 'upside-down'];
const TEXT_SIZES = {
  default: 'large',
  larger: 'extra-extra-large',
  largest: 'extra-extra-extra-large',
  accessibility: 'accessibility-extra-extra-extra-large',
};
const RTL_ARGS = ['-AppleTextDirection', 'YES', '-NSForceRightToLeftWritingDirection', 'YES'];
const HINGE = { fold: 0, 'half-open': 120, unfold: 180 };
// How long a session may go unused before its device seat may be taken over (ADR-0012 §2).
const SEAT_IDLE = 900;

function context(deps) {
  const runner = runnerOf(deps, 'ios');
  const port = Number(deps.env.DRIVE_IOS_PORT ?? 22087);
  const simctl = (...args) => deps.sh('xcrun', ['simctl', ...args]);
  const udid = () => runner.state().device;
  const look = () => runner.call('look');

  function pidOf(app) {
    // launchctl inside the simulator lists a running app as "<pid> <status> UIKitApplication:<bundle id>[...]".
    const line = simctl('spawn', udid(), 'launchctl', 'list')
      .split('\n')
      .find((l) => l.includes(`UIKitApplication:${app}[`));
    const pid = line?.trim().split(/\s+/)[0];
    return pid && pid !== '-' ? Number(pid) : null;
  }

  async function background(step) {
    const app = runner.app();
    const pid = pidOf(app);
    if (!Number.isSafeInteger(pid) || pid <= 1) {
      const reply = await runner.call('look', {}, { withApp: false });
      throw new StepError(`${step}: ${app} is not running`, reply);
    }
    const killing = step === 'kill';
    const reply = await runner.call('home', killing ? { suspend: true } : {});
    if (reply.appState !== 'suspended' && (killing || reply.appState !== 'background')) {
      const fix = runner.state().kind === 'ipad'
        ? 'run "scripts/drive ios foreground", then "scripts/drive ios resize reset" and retry'
        : 'unlock the simulator, dismiss any overlay and swipe Home before retrying';
      throw new StepError(`${step}: ${app} is ${reply.appState ?? 'unconfirmed'}; expected ${killing ? 'suspension' : 'background'}. ${fix}`, reply);
    }
    if (killing) {
      if (pidOf(app) !== pid) throw new StepError(`kill: ${app} changed process; check "scripts/drive ios look"`, reply);
      deps.sh('kill', ['-9', String(pid)]);
      return runner.call('look', {}, { withApp: false });
    }
    return reply;
  }

  function device(kind) {
    const name = `drive-${kind}`;
    const { devices } = JSON.parse(simctl('list', 'devices', '-j'));
    for (const list of Object.values(devices)) {
      const found = list.find((d) => d.name === name && d.isAvailable !== false);
      if (found) return found.udid;
    }
    const { runtimes } = JSON.parse(simctl('list', 'runtimes', '-j'));
    const runtime = runtimes
      .filter((r) => r.platform === 'iOS' && r.isAvailable)
      .filter((r) => (r.supportedDeviceTypes ?? []).some((t) => t.name === DEVICES[kind]))
      .sort((a, b) => a.version.localeCompare(b.version, undefined, { numeric: true }))
      .pop();
    if (!runtime) throw new StepError(`no iOS runtime has the device type "${DEVICES[kind]}": install one in Xcode`);
    const udid = simctl('create', name, DEVICES[kind], runtime.identifier).trim();
    // A new simulator takes the Mac's language; the runner finds system UI (the share sheet) by its English labels.
    simctl('boot', udid);
    simctl('bootstatus', udid, '-b');
    simctl('spawn', udid, 'defaults', 'write', '-g', 'AppleLanguages', '-array', 'en');
    simctl('spawn', udid, 'defaults', 'write', '-g', 'AppleLocale', '-string', 'en_US');
    simctl('shutdown', udid);
    return udid;
  }

  // While the local my over HTTPS runs (scripts/my.sh up-https), the booted simulator trusts the CA of its certificate,
  // so that the app and the browser of a sign-in reach https://my.localhost.
  function trustLocalMy(id) {
    let ca = '';
    try {
      ca = deps.sh(path.join(deps.root, 'scripts/my.sh'), ['ca-https']).trim();
    } catch {
      return; // it does not run
    }
    if (ca) simctl('keychain', id, 'add-root-cert', ca);
  }

  return { deps, runner, port, simctl, udid, look, background, device, trustLocalMy };
}

const steps = {
  async start(ctx, _p, flags) {
    const { deps } = ctx;
    const kind = oneOf(flags.device === undefined ? 'phone' : flags.device, Object.keys(DEVICES), 'start');
    const old = deps.readState('ios');
    if (old?.runnerPid && deps.alive(old.runnerPid)) {
      throw new StepError(`an ios session is running on ${old.kind}: run "scripts/drive ios stop" first`);
    }
    // The runner is built first, under the compile seat, and the simulator booted after, under the device seat, so
    // the booted simulator never waits for a compile and no one waits for the device holding the compile seat
    // (ADR-0012 §2).
    const project = path.join(deps.root, 'tools/drive/ios/DriveRunner.xcodeproj');
    const derived = path.join(deps.stateDir, 'ios-build');
    deps.slot(['take', 'compile', String(deps.pid), 'scripts/drive ios: building the runner']);
    try {
      deps.sh('xcodebuild', ['build-for-testing', '-project', project, '-scheme', 'DriveRunner',
        '-destination', 'generic/platform=iOS Simulator', '-derivedDataPath', derived, '-quiet']);
    } finally {
      deps.slot(['release', 'compile', String(deps.pid)]);
    }
    const products = path.join(derived, 'Build/Products');
    const xctestrun = deps.sh('find', [products, '-name', '*.xctestrun', '-maxdepth', '1']).trim().split('\n')[0];
    if (!xctestrun) throw new StepError(`the runner built, but no .xctestrun is in ${products}`);
    let holder = deps.pid;
    deps.slot(['take', 'device', String(holder), `scripts/drive ios on ${kind}`]);
    let udid = null;
    let runnerPid = null;
    try {
      udid = ctx.device(kind);
      // Unused for SEAT_IDLE seconds, the session's seat may be taken over and its simulator shut down.
      deps.slot(['set', 'device', String(holder), `device=ios:${udid}`, `idle=${SEAT_IDLE}`]);
      try {
        ctx.simctl('boot', udid);
      } catch {
        // already booted
      }
      ctx.simctl('bootstatus', udid, '-b');
      ctx.trustLocalMy(udid);
      const startRunner = () => {
        runnerPid = deps.spawnDetached('xcodebuild', ['test-without-building', '-xctestrun', xctestrun,
          '-destination', `id=${udid}`, '-only-testing:DriveRunner/RunnerTests/testServe'], {
          log: path.join(deps.stateDir, 'ios-runner.log'),
          env: { TEST_RUNNER_DRIVE_PORT: String(ctx.port) },
        });
        // The runner, which lives as long as the session, holds the seat from here.
        deps.slot(['set', 'device', String(holder), `pid=${runnerPid}`]);
        holder = runnerPid;
        deps.writeState('ios', { kind, device: udid, port: ctx.port, runnerPid, app: null });
      };
      startRunner();
      try {
        await deps.waitForRunner(ctx.port, () => deps.alive(runnerPid));
      } catch {
        // A runner started on a freshly booted simulator sometimes crashes while preparing; a second start works.
        startRunner();
        await deps.waitForRunner(ctx.port, () => deps.alive(runnerPid));
      }
    } catch (e) {
      if (runnerPid) deps.kill(runnerPid);
      if (udid) {
        try {
          ctx.simctl('shutdown', udid);
        } catch {
          // already shut down
        }
      }
      deps.writeState('ios', null);
      deps.slot(['release', 'device', String(holder)]);
      throw e;
    }
    return ctx.runner.call('look');
  },

  async stop(ctx) {
    const { deps } = ctx;
    const state = deps.readState('ios');
    if (!state) return { message: 'no ios session' };
    try {
      await deps.send(state.port, { op: 'quit' }, 5_000);
    } catch {
      // the runner is gone already
    }
    if (state.runnerPid) deps.kill(state.runnerPid);
    try {
      ctx.simctl('shutdown', state.device);
    } catch {
      // already shut down
    }
    deps.writeState('ios', null);
    deps.slot(['release', 'device', String(state.runnerPid)]);
    return { message: `stopped; the simulator drive-${state.kind} is kept for the next start` };
  },

  async install(ctx, [file]) {
    ctx.simctl('install', ctx.udid(), need(file, 'the path of a .app', 'install'));
    return ctx.look();
  },

  async launch(ctx, [app]) {
    need(app, 'a bundle id', 'launch');
    const previous = ctx.runner.state();
    ctx.deps.writeState('ios', { ...previous, app });
    const reply = await ctx.runner.call('launch', { args: [] });
    // No app has a window at start. Normalize the window iPadOS remembered as soon as the session opens it.
    if (previous.kind === 'ipad' && previous.app !== app) return steps.resize(ctx, ['reset']);
    return reply;
  },

  look: (ctx) => ctx.runner.call('look', {}, { withApp: Boolean(ctx.runner.state().app) }),

  async tap(ctx, positional, flags) {
    const t = target(positional, flags, 'tap');
    if (!t) need(undefined, 'a label, --id <id> or --at <x>,<y>', 'tap');
    return ctx.runner.call('tap', t);
  },

  async type(ctx, [text], flags) {
    need(text, 'the text', 'type');
    return ctx.runner.call('type', { text, ...(target([], flags, 'type', { labelFlag: 'into', idFlag: 'into-id', atFlag: null }) ?? {}) });
  },

  scroll,

  swipe,

  press,

  back: (ctx) => ctx.runner.call('back'),

  async open(ctx, [url]) {
    return ctx.runner.call('open', { url: need(url, 'a url', 'open') });
  },

  async share(ctx, [content], flags) {
    need(content, 'the text or url to share', 'share');
    return ctx.runner.call('share', { url: content, target: need(flags.to, '--to <app name>', 'share') });
  },

  async notify(ctx, [title, body], flags) {
    need(title, 'a title', 'notify');
    const payload = { aps: { alert: { title, body: body ?? '' }, sound: 'default' }, ...parseData(flags) };
    const file = path.join(ctx.deps.stateDir, 'push.json');
    ctx.deps.writeFile(file, JSON.stringify(payload));
    try {
      ctx.simctl('push', ctx.udid(), ctx.runner.app(), file);
    } catch (e) {
      if (!/not authorized/.test(String(e.stderr))) throw e;
      const reply = await ctx.runner.call('look', {}, { withApp: false });
      throw new StepError(`${ctx.runner.app()} may not show notifications yet: let it ask, tap Allow, then notify again`, reply);
    }
    // The banner comes a moment after the push, and the screen before it looks settled: look until it is there.
    let reply;
    for (let i = 0; i < 10; i++) {
      reply = await ctx.look();
      if (JSON.stringify(reply.tree).includes(title)) return reply;
      ctx.deps.sh('sleep', ['0.5']);
    }
    return reply;
  },

  fold: (ctx) => hinge(ctx, 'fold'),
  unfold: (ctx) => hinge(ctx, 'unfold'),
  'half-open': (ctx) => hinge(ctx, 'half-open'),

  async rotate(ctx, [value]) {
    const reply = await ctx.runner.call('orientation', { value: oneOf(value, ORIENTATIONS, 'rotate') });
    if (reply.orientation !== value || reply.landscape !== value.startsWith('landscape')) {
      throw new StepError(`rotate: the screen did not reach ${value}; check rotation lock and the app's supported orientations`, reply);
    }
    return reply;
  },

  async resize(ctx, [value]) {
    if (ctx.runner.state().kind !== 'ipad') {
      throw new StepError('resize works on an iPad window: run "scripts/drive ios start --device ipad"');
    }
    if (value === 'reset') return ctx.runner.call('resize', { reset: true });
    return ctx.runner.call('resize', parseSize(value, 'resize'));
  },

  async appearance(ctx, [mode]) {
    ctx.simctl('ui', ctx.udid(), 'appearance', oneOf(mode, ['light', 'dark'], 'appearance'));
    return ctx.look();
  },

  async 'text-size'(ctx, [size]) {
    ctx.simctl('ui', ctx.udid(), 'content_size', TEXT_SIZES[oneOf(size, Object.keys(TEXT_SIZES), 'text-size')]);
    return ctx.look();
  },

  async rtl(ctx, [mode]) {
    oneOf(mode, ['on', 'off'], 'rtl');
    return ctx.runner.call('launch', { args: mode === 'on' ? RTL_ARGS : [] });
  },

  background: (ctx) => ctx.background('background'),

  foreground: (ctx) => ctx.runner.call('activate'),

  kill: (ctx) => ctx.background('kill'),
};

async function hinge(ctx, posture) {
  if (ctx.runner.state().kind !== 'duo') {
    throw new StepError(`${posture} works on the iPhone Duo: run "scripts/drive ios start --device duo"`);
  }
  const angle = HINGE[posture];
  const idb = (...args) => ctx.deps.sh('idb', ['hinge', ...args, '--udid', ctx.udid()]);
  // The first hinge event a new companion sends can be dropped: set the angle until it reads back.
  const set = () => {
    for (let i = 0; i < 3; i++) {
      idb(String(angle));
      if (Math.abs(Number(idb().trim()) - angle) < 20) return;
      ctx.deps.sh('sleep', ['0.5']);
    }
    throw new StepError(`the hinge did not move to ${angle} degrees: idb hinge --udid ${ctx.udid()} reads where it is`);
  };
  try {
    try {
      set();
    } catch (e) {
      if (e.code === 'ENOENT' || e instanceof StepError) throw e;
      // idb keeps a companion per simulator; after the simulator reboots its connection is stale until it restarts.
      ctx.deps.sh('idb', ['kill']);
      set();
    }
  } catch (e) {
    if (e instanceof StepError) throw e;
    if (e.code === 'ENOENT') {
      throw new StepError('idb is not installed: brew install facebook/fb/idb-companion, then pipx install fb-idb');
    }
    throw new StepError(`idb hinge failed: ${String(e.stderr ?? e.message).trim()}`);
  }
  // The system moves the app to the other display a moment after the hinge, and the screen before looks settled.
  ctx.deps.sh('sleep', ['1.5']);
  return ctx.look();
}

export const ios = { context, steps };
