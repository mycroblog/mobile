// Tests of scripts/ios-devices without the network: what it sends to Apple and to Secret Manager, and in which order.
import assert from 'node:assert/strict';
import { generateKeyPairSync, verify } from 'node:crypto';
import { test } from 'node:test';
import { main } from './ios-devices.mjs';

const { publicKey, privateKey } = generateKeyPairSync('ec', { namedCurve: 'P-256' });
const APP = 'dev.mycroblog.app';
const IDS = [APP, `${APP}.share`, `${APP}.notification-service`];
const secretsOf = (kind) => ['app', 'share', 'notification'].map((part) => `mobile-ios-${kind}-${part}-profile`);
const SECRETS = secretsOf('adhoc');
const STORE = secretsOf('appstore');
const OLD = '00008030-000000000000001E';
const NEW = 'ab'.repeat(20);

const array = (key, tag, values) =>
  `<key>${key}</key>\n<array>${values.map((value) => `<${tag}>${value}</${tag}>`).join('\n')}</array>`;
const profile = (devices, { group = `group.${APP}`, push = true, domains = true } = {}) =>
  Buffer.concat([
    Buffer.from([0x30, 0x80, 0xff, 0x00]),
    Buffer.from(
      `<plist><dict>${array('ProvisionedDevices', 'string', devices)}
      ${array('DeveloperCertificates', 'data', ['Q0VS\n\tVA=='])}
      ${array('com.apple.security.application-groups', 'string', [group])}
      ${domains ? '<key>com.apple.developer.associated-domains</key><string>*</string>' : ''}
      ${push ? '<key>aps-environment</key><string>production</string>' : ''}</dict></plist>`,
    ),
    Buffer.from([0xfe]),
  ]);
const device = (id, udid, status = 'ENABLED', deviceClass = 'IPHONE') => ({
  id,
  attributes: { name: `Phone ${id}`, udid, status, deviceClass, model: null },
});

/** Apple and Secret Manager as the command sees them. `fail` answers a request in Apple's place. */
function world({ fail = () => null, registering = 'ENABLED', made = {} } = {}) {
  const it = {
    keyID: 'KEY',
    log: [],
    out: [],
    errors: [],
    devices: [device('d1', OLD), device('w1', 'watch', 'ENABLED', 'APPLE_WATCH'), device('d0', 'gone', 'DISABLED')],
    profiles: [
      ...IDS.map((id, i) => ({ id: `old${i}`, attributes: { name: `${id} AdHoc` } })),
      { id: 'other', attributes: { name: `${APP} AdHocks` } },
      { id: 'store0', type: 'IOS_APP_STORE', attributes: { name: `${APP} AppStore` } },
      { id: 'by-hand', type: 'IOS_APP_STORE', attributes: { name: 'mycroblog' } },
    ],
    created: [],
    secrets: {
      'mobile-asc-key': Buffer.from(privateKey.export({ type: 'pkcs8', format: 'pem' })),
      'mobile-asc-key-id': Buffer.from('KEY\n'),
      'mobile-asc-issuer-id': Buffer.from('ISSUER'),
      ...Object.fromEntries(SECRETS.map((secret) => [secret, profile([OLD])])),
      ...Object.fromEntries(STORE.map((secret) => [secret, profile([], { push: false })])),
    },
  };
  const answer = (method, url, data) => {
    if (method === 'GET' && url.pathname === '/v1/devices') {
      // One device on each page.
      const at = Number(url.searchParams.get('cursor') ?? 0);
      url.searchParams.set('cursor', at + 1);
      return { data: it.devices.slice(at, at + 1), links: at + 1 < it.devices.length ? { next: url.href } : {} };
    }
    if (method === 'GET' && url.pathname === '/v1/certificates') {
      return { data: [{ id: 'c0', attributes: { certificateContent: 'b3RoZXI=' } }, { id: 'c1', attributes: { certificateContent: 'Q0VSVA==' } }] };
    }
    // Apple also finds the identifiers that only start with the one asked for.
    if (method === 'GET' && url.pathname === '/v1/bundleIds') {
      return { data: IDS.toReversed().map((id) => ({ id: `b-${id}`, attributes: { identifier: id } })) };
    }
    if (method === 'GET' && url.pathname === '/v1/profiles') {
      const kind = url.searchParams.get('filter[profileType]');
      return { data: it.profiles.filter(({ type = 'IOS_APP_ADHOC' }) => type === kind) };
    }
    if (method === 'POST' && url.pathname === '/v1/devices') {
      it.devices.push(device(`d${it.devices.length}`, data.attributes.udid.toUpperCase(), registering));
      return { data: it.devices.at(-1) };
    }
    if (method === 'POST' && url.pathname === '/v1/profiles') {
      it.created.push(data);
      const udids = (data.relationships.devices?.data ?? []).map(({ id }) => it.devices.find((one) => one.id === id).attributes.udid);
      return { data: { attributes: { profileContent: profile(udids, made).toString('base64') } } };
    }
    if (method === 'DELETE') return null;
    throw new Error(`unexpected ${method} ${url}`);
  };
  it.run = (...args) =>
    main(args, {
      now: () => new Date('2026-12-23T01:02:03Z'),
      readFile(file) {
        assert.equal(file, '/keys/AuthKey_OTHER1.p8');
        return privateKey.export({ type: 'pkcs8', format: 'pem' });
      },
      print: (line) => it.out.push(line),
      complain: (line) => it.errors.push(line),
      gcloud(args, input) {
        assert.equal(args.at(-1), '--project=mycroblog');
        const [, , verb, name] = args;
        if (verb === 'access') {
          const secret = args.find((arg) => arg.startsWith('--secret=')).slice(9);
          return `${it.secrets[secret].toString('base64url')}\n`;
        }
        assert.deepEqual([verb, args[4]], ['add', '--data-file=-']);
        it.log.push(`secret ${name}`);
        it.secrets[name] = input;
        return '';
      },
      async fetch(href, { method, headers, body }) {
        const url = new URL(href);
        assert.equal(url.origin, 'https://api.appstoreconnect.apple.com');
        const [head, claims, signature] = headers.authorization.replace('Bearer ', '').split('.');
        const key = { key: publicKey, dsaEncoding: 'ieee-p1363' };
        assert.ok(verify('sha256', Buffer.from(`${head}.${claims}`), key, Buffer.from(signature, 'base64url')));
        assert.deepEqual(JSON.parse(Buffer.from(head, 'base64url')), { alg: 'ES256', kid: it.keyID, typ: 'JWT' });
        const { iss, iat, exp, aud } = JSON.parse(Buffer.from(claims, 'base64url'));
        assert.deepEqual([iss, exp - iat, aud], ['ISSUER', 600, 'appstoreconnect-v1']);
        if (method !== 'GET') it.log.push(`${method} ${url.pathname}`);
        const refused = fail(method, url.pathname);
        if (refused) return new Response(refused.body, { status: refused.status });
        const said = answer(method, url, body && JSON.parse(body).data);
        return said ? Response.json(said) : new Response(null, { status: 204 });
      },
    });
  return it;
}

const WORK = [
  'POST /v1/devices',
  ...Array(3).fill('POST /v1/profiles'),
  ...SECRETS.map((secret) => `secret ${secret}`),
  'DELETE /v1/profiles/old0',
  'DELETE /v1/profiles/old1',
  'DELETE /v1/profiles/old2',
];

test('add registers the device and replaces the three profiles, the old ones last', async () => {
  const it = world();
  assert.equal(await it.run('add', 'Aki', NEW), 0, it.errors.join());
  assert.deepEqual(it.log, WORK);
  assert.deepEqual(it.created[0], {
    type: 'profiles',
    attributes: { name: `${APP} AdHoc 20261223010203`, profileType: 'IOS_APP_ADHOC' },
    relationships: {
      bundleId: { data: { type: 'bundleIds', id: `b-${APP}` } },
      certificates: { data: [{ type: 'certificates', id: 'c1' }] },
      // Neither the watch nor the disabled phone.
      devices: { data: [{ type: 'devices', id: 'd1' }, { type: 'devices', id: 'd3' }] },
    },
  });
  assert.deepEqual(it.created.map((one) => one.relationships.bundleId.data.id), IDS.map((id) => `b-${id}`));
  assert.deepEqual(it.secrets[SECRETS[2]], profile([OLD, NEW.toUpperCase()]));
  assert.ok(!it.out.join().includes('IOS_BETA_PUSH'));

  it.log.length = 0;
  assert.equal(await it.run('add', 'Aki', NEW), 0);
  assert.deepEqual(it.log, []);
});

test('add that failed on the way leaves the old profiles, and the same command completes it', async () => {
  let broken = true;
  const it = world({
    fail: (method, path) =>
      broken && method === 'POST' && path === '/v1/profiles'
        ? { status: 409, body: '{"errors":[{"title":"Conflict","detail":"There is a problem."}]}' }
        : null,
  });
  assert.equal(await it.run('add', 'Aki', NEW), 1);
  assert.match(it.errors[0], /POST \/v1\/profiles \(409\): There is a problem\./);
  assert.deepEqual(it.log, WORK.slice(0, 2));
  assert.deepEqual(it.secrets[SECRETS[0]], profile([OLD]));

  broken = false;
  it.log.length = 0;
  assert.equal(await it.run('add', 'Aki', NEW), 0);
  assert.deepEqual(it.log, WORK.slice(1));
});

test('add uses no profile that lacks the App Group, and says when one does not allow push', async () => {
  const wrong = world({ made: { group: 'group.other' } });
  assert.equal(await wrong.run('add', 'Aki', NEW), 1);
  assert.match(wrong.errors[0], /App Group/);
  assert.deepEqual(wrong.log, WORK.slice(0, 2));

  const silent = world({ made: { push: false } });
  assert.equal(await silent.run('add', 'Aki', NEW), 0);
  assert.match(silent.out.join(), /IOS_BETA_PUSH/);
});

test('a device that Apple has not enabled or that is disabled changes no profile', async () => {
  const slow = world({ registering: 'PROCESSING' });
  assert.equal(await slow.run('add', 'Aki', NEW), 1);
  assert.match(slow.errors[0], /again later/);
  assert.deepEqual(slow.log, ['POST /v1/devices']);

  const off = world();
  off.devices[2].attributes.udid = NEW;
  assert.equal(await off.run('add', 'Aki', NEW), 1);
  assert.match(off.errors[0], /disabled/);
  assert.deepEqual(off.log, []);
});

test('renew-store replaces the App Store profiles, which name no device', async () => {
  const it = world();
  assert.equal(await it.run('renew-store'), 0, it.errors.join());
  assert.deepEqual(it.log, [
    ...Array(3).fill('POST /v1/profiles'),
    ...STORE.map((secret) => `secret ${secret}`),
    'DELETE /v1/profiles/store0',
  ]);
  assert.deepEqual(it.created[0], {
    type: 'profiles',
    attributes: { name: `${APP} AppStore 20261223010203`, profileType: 'IOS_APP_STORE' },
    relationships: {
      bundleId: { data: { type: 'bundleIds', id: `b-${APP}` } },
      certificates: { data: [{ type: 'certificates', id: 'c1' }] },
    },
  });
});

test('renew-store puts no profile in use that lacks a capability of the app', async () => {
  for (const [made, said] of [[{ push: false }, /push/], [{ domains: false }, /Associated Domains/], [{ group: 'x' }, /App Group/]]) {
    const it = world({ made });
    assert.equal(await it.run('renew-store'), 1);
    assert.match(it.errors[0], said);
    assert.deepEqual(it.log, ['POST /v1/profiles']);
  }
});

test('wrong arguments are refused before Apple or Secret Manager is asked', async () => {
  const cases = [['add'], ['add', 'Aki'], ['add', 'Aki', 'short'], ['add', NEW, 'Aki'], ['add', ' ', NEW], ['add', 'A', NEW, 'B', NEW.toUpperCase()], ['list', 'x'], ['renew-store', 'x'], ['remove'], []];
  for (const args of cases) {
    const errors = [];
    const asked = () => assert.fail(`asked for ${args}`);
    assert.equal(await main(args, { fetch: asked, gcloud: asked, complain: (line) => errors.push(line) }), 1);
    assert.equal(errors.length, 1);
  }
});

test('gcloud that is not logged in says so and how to go on', async () => {
  const errors = [];
  const gcloud = () => {
    throw Object.assign(new Error('Command failed'), { stderr: 'PERMISSION_DENIED\n' });
  };
  assert.equal(await main(['list'], { gcloud, complain: (line) => errors.push(line) }), 1);
  assert.match(errors[0], /PERMISSION_DENIED\nLog in/);
});

test('--key signs with the key of the file and leaves the one in Secret Manager alone', async () => {
  const it = world();
  it.keyID = 'OTHER1';
  delete it.secrets['mobile-asc-key'];
  delete it.secrets['mobile-asc-key-id'];
  assert.equal(await it.run('--key', '/keys/AuthKey_OTHER1.p8', 'list'), 0, it.errors.join());
  assert.equal(await it.run('--key', '/keys/AuthKey_OTHER1.p8', 'add', 'Aki', NEW), 0, it.errors.join());
  assert.deepEqual(it.log, WORK);
});

test('--key refuses a file that is missing or has another name', async () => {
  const asked = () => assert.fail('asked');
  const readFile = () => {
    throw Object.assign(new Error('no'), { code: 'ENOENT' });
  };
  for (const [args, said] of [
    [['--key'], /takes a file/],
    [['--key', 'key.p8', 'list'], /AuthKey_<key ID>/],
    [['--key', 'AuthKey_A1.p8', 'list'], /cannot be read \(ENOENT\)/],
  ]) {
    const errors = [];
    const deps = { fetch: asked, gcloud: asked, readFile, complain: (line) => errors.push(line) };
    assert.equal(await main(args, deps), 1);
    assert.match(errors[0], said);
  }
});

test('list says which devices the profiles name', async () => {
  const it = world();
  it.devices.push(device('d3', NEW));
  assert.equal(await it.run('list'), 0);
  assert.deepEqual(it.out.map((line) => line.split('\t').at(-1)), ['in the profiles', 'disabled', 'not in the profiles']);
  assert.deepEqual(it.log, []);
});
