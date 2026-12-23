// The devices of the Ad Hoc distribution and the profiles that the Beta workflow reads from Secret Manager: the Ad Hoc
// ones, which name the devices, and those of the App Store. Keys and profiles stay in memory, and are never printed.
import { execFileSync } from 'node:child_process';
import { sign } from 'node:crypto';
import { readFileSync } from 'node:fs';
import path from 'node:path';

const HELP = `Usage: scripts/ios-devices [--key FILE] <command> [arguments]

  list                        Print the registered devices, and which of them the profiles in use name.
  add <name> <udid> [<name> <udid> ...]
                              Register devices, then make new Ad Hoc profiles of the app and its extensions with every
                              enabled iPhone and iPad, and add them to Secret Manager. Apple counts a registered device
                              against the yearly limit even after it is disabled. Running it again completes a run
                              that failed, and changes nothing after one that did not.
  renew-store                 Make new App Store profiles of the app and its extensions, for TestFlight and the App Store,
                              and add them to Secret Manager. A profile keeps the capabilities that the app ID had
                              when it was made, and expires after a year.
  help                        Print this.

  --key FILE                  Use this team key of App Store Connect instead of the one in Secret Manager. The file keeps
                              the name that Apple gave it, AuthKey_<key ID>.p8.

It needs gcloud, logged in with an account that may read and add the secrets of the project mycroblog. To use another
account than the active one of gcloud, set CLOUDSDK_CORE_ACCOUNT.
`;

const API = 'https://api.appstoreconnect.apple.com';
const PROJECT = 'mycroblog';
const APP = 'dev.mycroblog.app';
const GROUP = `group.${APP}`;
const PARTS = { [APP]: 'app', [`${APP}.share`]: 'share', [`${APP}.notification-service`]: 'notification' };
// `label` is in the names of the profiles that this command and fastlane make.
const ADHOC = { type: 'IOS_APP_ADHOC', label: 'AdHoc', secret: (id) => `mobile-ios-adhoc-${PARTS[id]}-profile` };
const STORE = { type: 'IOS_APP_STORE', label: 'AppStore', secret: (id) => `mobile-ios-appstore-${PARTS[id]}-profile` };
const CLASSES = ['IPHONE', 'IPAD', 'IPOD'];

class Refusal extends Error {}

const realDeps = {
  fetch: (url, init) => fetch(url, init),
  gcloud: (args, input) =>
    execFileSync('gcloud', args, { input, encoding: 'utf8', maxBuffer: 16 << 20, stdio: ['pipe', 'pipe', 'pipe'] }),
  readFile: (file) => readFileSync(file, 'utf8'),
  now: () => new Date(),
  print: (line) => console.log(line),
  complain: (line) => console.error(line),
};

function gcloud(deps, args, input) {
  try {
    return deps.gcloud([...args, `--project=${PROJECT}`], input);
  } catch (error) {
    if (error.code === 'ENOENT') throw new Refusal('gcloud is not installed: https://cloud.google.com/sdk/docs/install');
    const said = String(error.stderr ?? '').trim() || error.message;
    throw new Refusal(`${said}\nLog in with an account that may use the secrets (scripts/ios-devices help).`);
  }
}

/** The latest version of a secret. As base64url, because gcloud damages binary data on the standard output. */
function readSecret(deps, secret) {
  const args = ['secrets', 'versions', 'access', 'latest', `--secret=${secret}`, '--format=get(payload.data)'];
  return Buffer.from(gcloud(deps, args).trim(), 'base64url');
}

/** The key in `file`, with the key ID that Apple put into the name of the file. */
function keyOf(deps, file) {
  const id = path.basename(file).match(/^AuthKey_([0-9A-Z]+)\.p8$/)?.[1];
  if (!id) throw new Refusal(`The name of ${file} is not AuthKey_<key ID>.p8, as Apple gave it.`);
  try {
    return { id, key: deps.readFile(file) };
  } catch (error) {
    throw new Refusal(`${file} cannot be read (${error.code}).`);
  }
}

function connect(deps, given) {
  const read = (secret) => readSecret(deps, secret).toString('utf8').trim();
  const { id, key } = given ?? { id: read('mobile-asc-key-id'), key: read('mobile-asc-key') };
  // The same for every key of the team.
  const issuer = read('mobile-asc-issuer-id');
  const part = (value) => Buffer.from(JSON.stringify(value)).toString('base64url');

  // A token lives for 20 minutes at most, and each request makes its own.
  function token() {
    const now = Math.floor(deps.now().getTime() / 1000);
    const text = `${part({ alg: 'ES256', kid: id, typ: 'JWT' })}.${part({ iss: issuer, iat: now, exp: now + 600, aud: 'appstoreconnect-v1' })}`;
    return `${text}.${sign('sha256', Buffer.from(text), { key, dsaEncoding: 'ieee-p1363' }).toString('base64url')}`;
  }

  async function request(method, path, data) {
    const response = await deps.fetch(path.startsWith(API) ? path : API + path, {
      method,
      headers: { authorization: `Bearer ${token()}`, ...(data && { 'content-type': 'application/json' }) },
      body: data && JSON.stringify({ data }),
      signal: AbortSignal.timeout(60_000),
    }).catch((error) => {
      throw new Refusal(`Apple did not answer: ${error.cause?.message ?? error.message}. Run the same command again.`);
    });
    const text = await response.text();
    if (response.ok) return text ? JSON.parse(text) : null;
    let reasons = [];
    try {
      reasons = JSON.parse(text).errors.map((error) => error.detail ?? error.title);
    } catch {
      // Not an answer of the API itself.
    }
    if (response.status === 403) reasons.push('The API key needs a role that may manage certificates and profiles.');
    throw new Refusal(`Apple refused ${method} ${path.split('?')[0]} (${response.status}): ${reasons.join(' ')}`);
  }

  async function all(path) {
    const found = [];
    for (let next = path; next; ) {
      const page = await request('GET', next);
      found.push(...page.data);
      next = page.links?.next;
      if (next && !next.startsWith(`${API}/`)) throw new Refusal('Apple named a next page on another server.');
    }
    return found;
  }

  return { request, all };
}

/** What a profile says. It is a signed message that holds a property list as plain text. */
export function parseProfile(content) {
  const text = content.toString('latin1');
  const list = (key, tag) => {
    const array = text.match(new RegExp(`<key>${key}</key>\\s*<array>(.*?)</array>`, 's'))?.[1] ?? '';
    return [...array.matchAll(new RegExp(`<${tag}>(.*?)</${tag}>`, 'gs'))].map((match) => match[1].replace(/\s/g, ''));
  };
  return {
    devices: list('ProvisionedDevices', 'string').map(fold),
    certificates: list('DeveloperCertificates', 'data'),
    groups: list('com.apple.security.application-groups', 'string'),
    push: /<key>aps-environment<\/key>\s*<string>production<\/string>/.test(text),
    domains: text.includes('<key>com.apple.developer.associated-domains</key>'),
  };
}

const fold = (udid) => udid.toUpperCase();
const enabled = (device) => device.attributes.status === 'ENABLED';
const names = (profile, devices) => devices.every((device) => profile.devices.includes(fold(device.attributes.udid)));

async function registered(apple) {
  const devices = await apple.all('/v1/devices?limit=200');
  return devices.filter((device) => CLASSES.includes(device.attributes.deviceClass));
}

const inUse = (deps, kind) =>
  Object.fromEntries(Object.keys(PARTS).map((id) => [id, parseProfile(readSecret(deps, kind.secret(id)))]));

async function list(deps, key) {
  const devices = await registered(connect(deps, key));
  const profiles = Object.values(inUse(deps, ADHOC));
  for (const device of devices) {
    const { name, udid, model, deviceClass, status } = device.attributes;
    const state = !enabled(device)
      ? status.toLowerCase()
      : profiles.every((profile) => names(profile, [device]))
        ? 'in the profiles'
        : 'not in the profiles';
    deps.print([udid, name, model ?? deviceClass, state].join('\t'));
  }
}

function parseDevices(args) {
  if (args.length === 0 || args.length % 2) throw new Refusal('add takes a name and a UDID for each device.');
  const wanted = [];
  for (let i = 0; i < args.length; i += 2) {
    const [name, udid] = [args[i].trim(), args[i + 1].trim()];
    if (!name) throw new Refusal(`The device ${udid} needs a name.`);
    if (!/^([0-9a-f]{40}|[0-9a-f]{8}-[0-9a-f]{16})$/i.test(udid)) {
      throw new Refusal(`"${udid}" is not a UDID: 40 hexadecimal digits, or 8 and 16 with a hyphen between.`);
    }
    if (wanted.some((other) => fold(other.udid) === fold(udid))) throw new Refusal(`${udid} is there twice.`);
    wanted.push({ name, udid });
  }
  return wanted;
}

/** The bundle ID and the profiles made for it by this command or by fastlane, as Apple knows them. */
async function bundle(apple, id) {
  const found = await apple.all(`/v1/bundleIds?limit=200&filter[identifier]=${id}`);
  const match = found.find((one) => one.attributes.identifier === id);
  if (!match) throw new Refusal(`Apple has no bundle ID ${id}.`);
  return match.id;
}

const profileName = (kind, id) => `${id} ${kind.label}`;
const isOurs = (profile, kind, id) =>
  profile.attributes.name === profileName(kind, id) || profile.attributes.name.startsWith(`${profileName(kind, id)} `);

/** The certificate that the profile of the app in use names, as Apple knows it. */
async function certificateOf(apple, current) {
  const certificates = await apple.all('/v1/certificates?limit=200');
  const certificate = certificates.find((one) => current[APP].certificates.includes(one.attributes.certificateContent));
  if (!certificate) throw new Refusal('Apple no longer has the certificate of the profile in use. Make a new one first.');
  return certificate;
}

/**
 * Makes a new profile for each part of the app and puts all of them in use, or none. `lack` says what a new profile
 * misses. Returns the new profile of the app.
 */
async function replace(deps, apple, kind, certificate, { devices, lack }) {
  const old = await apple.all(`/v1/profiles?limit=200&filter[profileType]=${kind.type}`);
  const stamp = deps.now().toISOString().replace(/\D/g, '').slice(0, 14);
  const link = (type, id) => ({ type, id });
  const made = [];
  for (const id of Object.keys(PARTS)) {
    const created = await apple.request('POST', '/v1/profiles', {
      type: 'profiles',
      attributes: { name: `${profileName(kind, id)} ${stamp}`, profileType: kind.type },
      relationships: {
        bundleId: { data: link('bundleIds', await bundle(apple, id)) },
        certificates: { data: [link('certificates', certificate.id)] },
        ...(devices && { devices: { data: devices.map((device) => link('devices', device.id)) } }),
      },
    });
    const content = Buffer.from(created.data.attributes.profileContent, 'base64');
    const profile = parseProfile(content);
    const missing = profile.groups.includes(GROUP) ? lack(profile, id) : `the App Group ${GROUP}`;
    if (missing) throw new Refusal(`The new profile of ${id} lacks ${missing}. The old ones stay in use.`);
    made.push({ id, content, profile });
  }
  for (const { id, content } of made) {
    gcloud(deps, ['secrets', 'versions', 'add', kind.secret(id), '--data-file=-'], content);
    deps.print(`${kind.secret(id)}: a new version${devices ? ` with ${devices.length} devices` : ''}.`);
  }
  // Nothing reads the old ones any more.
  for (const profile of old.filter((one) => Object.keys(PARTS).some((id) => isOurs(one, kind, id)))) {
    await apple.request('DELETE', `/v1/profiles/${profile.id}`);
  }
  return made[0].profile;
}

async function renewStore(deps, key) {
  const apple = connect(deps, key);
  const certificate = await certificateOf(apple, inUse(deps, STORE));
  await replace(deps, apple, STORE, certificate, {
    lack(profile, id) {
      if (id !== APP) return null;
      if (!profile.push) return 'push notifications: turn the capability on for the app ID at developer.apple.com';
      return profile.domains ? null : 'Associated Domains: turn the capability on for the app ID at developer.apple.com';
    },
  });
  deps.print('Done. The next build that the Beta workflow sends to TestFlight uses them.');
}

async function add(deps, args, key) {
  const wanted = parseDevices(args);
  const apple = connect(deps, key);
  // Before anything changes: a login that may not read the secrets, or a certificate that is gone, stops here.
  const current = inUse(deps, ADHOC);
  const certificate = await certificateOf(apple, current);

  const before = await registered(apple);
  for (const { udid } of wanted) {
    const known = before.find((device) => fold(device.attributes.udid) === fold(udid));
    if (known && !enabled(known)) {
      throw new Refusal(`${udid} is registered but ${known.attributes.status.toLowerCase()}: see developer.apple.com.`);
    }
  }
  for (const { name, udid } of wanted) {
    if (before.some((device) => fold(device.attributes.udid) === fold(udid))) {
      deps.print(`${udid} is registered already.`);
    } else {
      await apple.request('POST', '/v1/devices', { type: 'devices', attributes: { name, udid, platform: 'IOS' } });
      deps.print(`Registered ${name} (${udid}).`);
    }
  }

  const devices = (await registered(apple)).filter(enabled);
  const waiting = wanted.filter(({ udid }) => !devices.some((device) => fold(device.attributes.udid) === fold(udid)));
  if (waiting.length) {
    const which = waiting.map(({ udid }) => udid).join(', ');
    throw new Refusal(`Apple has not enabled ${which} yet. Run the same command again later.`);
  }
  if (Object.values(current).every((profile) => names(profile, devices))) {
    deps.print('The profiles in use name every enabled device. Nothing to do.');
    return;
  }

  const made = await replace(deps, apple, ADHOC, certificate, {
    devices,
    lack: (profile) => (names(profile, devices) ? null : 'a device'),
  });
  if (!made.push) deps.print('The profile of the app does not allow push notifications (IOS_BETA_PUSH).');
  deps.print('Done. The devices can install the next build that the Beta workflow sends to Firebase.');
}

export async function main(args, deps = realDeps) {
  try {
    let key;
    if (args[0] === '--key') {
      if (!args[1]) throw new Refusal('--key takes a file.');
      key = keyOf(deps, args[1]);
      args = args.slice(2);
    }
    const [command, ...rest] = args;
    if (command === 'list' && rest.length === 0) await list(deps, key);
    else if (command === 'renew-store' && rest.length === 0) await renewStore(deps, key);
    else if (command === 'add') await add(deps, rest, key);
    else if (['help', '--help', '-h'].includes(command)) deps.print(HELP);
    else throw new Refusal(HELP);
    return 0;
  } catch (error) {
    if (!(error instanceof Refusal)) throw error;
    deps.complain(`ios-devices: ${error.message}`);
    return 1;
  }
}
