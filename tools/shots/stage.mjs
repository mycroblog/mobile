// A my of its own for the store screenshots: a fresh server on a free port, filled over the client API with the people,
// posts, rooms and the event of content/<language>.json and the pictures of art/, all made for the screenshots.
import { execFileSync, spawn } from 'node:child_process';
import { createHash, randomBytes, randomInt } from 'node:crypto';
import { mkdirSync, mkdtempSync, openSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const PEOPLE = ['hana', 'leo', 'mika', 'noah', 'sora'];
/** The apps' own client, so that the tokens are what a sign-in in the browser would have left in them. */
export const CLIENT = {
  client_id: 'https://mobile.mycroblog.dev/oauth/client-metadata.json',
  redirect_uri: 'https://mobile.mycroblog.dev/oauth/callback',
  scope: 'read write follow push',
};
const HOUR = 3_600_000;

export const contentOf = (language) => JSON.parse(readFileSync(join(HERE, 'content', `${language}.json`), 'utf8'));

const picture = (name) => new Blob([readFileSync(join(HERE, 'art', `${name}.png`))], { type: 'image/png' });

const freePort = () =>
  new Promise((done, fail) => {
    const server = createServer();
    server.once('error', fail);
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      server.close(() => done(port));
    });
  });

/** The next Saturday at 19:00 UTC that is at least a day away, which the texts speak of. */
export function saturday(now) {
  const day = new Date(now.getTime() + 24 * HOUR);
  day.setUTCDate(day.getUTCDate() + ((6 - day.getUTCDay() + 7) % 7));
  day.setUTCHours(19, 0, 0, 0);
  return day;
}

/** One person, signed in as in the browser. my limits sign-ins by address, so each one has an address of their own. */
class Person {
  constructor(origin, name, media) {
    this.origin = origin;
    this.media = media;
    this.name = name;
    this.address = `10.${randomInt(256)}.${randomInt(256)}.${randomInt(1, 255)}`;
    this.cookies = new Map();
  }

  async page(path, form) {
    const answer = await fetch(new URL(path, this.origin), {
      method: form ? 'POST' : 'GET',
      redirect: 'manual',
      body: form && new URLSearchParams(form),
      headers: {
        'X-Forwarded-For': this.address,
        Cookie: [...this.cookies].map(([name, value]) => `${name}=${value}`).join('; '),
        ...(form && { Origin: this.origin, 'Sec-Fetch-Site': 'same-origin' }),
      },
    });
    for (const cookie of answer.headers.getSetCookie()) {
      const [, name, value] = /^([^=]+)=([^;]*)/.exec(cookie);
      this.cookies.set(name, value);
    }
    const body = await answer.text();
    if (answer.status === 303) return { location: answer.headers.get('location') };
    const data = /<script type="application\/json" id="auth">([\s\S]*?)<\/script>/.exec(body);
    if (!data) throw new Error(`${path.split('?')[0]} answered ${answer.status} for ${this.name}`);
    const screen = JSON.parse(data[1]);
    if (form) throw new Error(`${path} answered ${answer.status} for ${this.name}: ${JSON.stringify(screen)}`);
    return screen;
  }

  async signIn() {
    const verifier = randomBytes(32).toString('base64url');
    const state = randomBytes(16).toString('base64url');
    const authorize = `/oauth/authorize?${new URLSearchParams({
      response_type: 'code',
      ...CLIENT,
      code_challenge: createHash('sha256').update(verifier).digest('base64url'),
      code_challenge_method: 'S256',
      state,
    })}`;
    const start = await this.page(authorize);
    if (!start.location) throw new Error(`the server shows no sign-in: ${JSON.stringify(start)}`);
    const form = await this.page(start.location);
    const signedIn = await this.page('/auth/sign_in', {
      csrf_token: form.csrfToken,
      return_to: form.returnTo ?? authorize,
      email: `${this.name}@demo.test`,
      password: `demo-password-${this.name}`,
    });
    const { csrfToken, consent } = await this.page(signedIn.location);
    const approved = await this.page('/oauth/authorize', {
      csrf_token: csrfToken,
      client_id: consent.clientId,
      redirect_uri: consent.redirectUri,
      scope: consent.scope,
      state: consent.state,
      code_challenge: consent.codeChallenge,
      code_challenge_method: consent.codeChallengeMethod,
      response_type: consent.responseType,
      decision: 'approve',
    });
    const code = new URL(approved.location).searchParams.get('code');
    const answer = await fetch(new URL('/oauth/token', this.origin), {
      method: 'POST',
      body: new URLSearchParams({ grant_type: 'authorization_code', code, ...CLIENT, code_verifier: verifier }),
      headers: { 'X-Forwarded-For': this.address },
    });
    if (!answer.ok) throw new Error(`/oauth/token answered ${answer.status}: ${await answer.text()}`);
    const tokens = await answer.json();
    this.accessToken = tokens.access_token;
    this.refreshToken = tokens.refresh_token;
    this.id = (await this.call('GET', '/accounts/verify_credentials')).id;
  }

  async call(method, path, body) {
    const form = body instanceof FormData;
    const answer = await fetch(new URL(`/api/v1${path}`, this.origin), {
      method,
      body: form ? body : body && JSON.stringify(body),
      headers: {
        Authorization: `Bearer ${this.accessToken}`,
        'X-Forwarded-For': this.address,
        ...(method === 'POST' && { 'Idempotency-Key': randomBytes(16).toString('hex') }),
        ...(body && !form && { 'Content-Type': 'application/json' }),
      },
    });
    const text = await answer.text();
    if (!answer.ok) throw new Error(`${method} ${path} answered ${answer.status} for ${this.name}: ${text}`);
    return text ? JSON.parse(text) : undefined;
  }

  async upload(name, purpose, description) {
    const form = new FormData();
    form.set('purpose', purpose);
    if (description) form.set('description', description);
    form.set('file', picture(name), `${name}.png`);
    const { id } = await this.call('POST', '/media', form);
    this.media[id] = name;
    for (let tries = 0; tries < 100; tries += 1) {
      const { state } = await this.call('GET', `/media/${id}`);
      if (state === 'ready') return id;
      if (state === 'failed') break;
      await new Promise((done) => setTimeout(done, 100));
    }
    throw new Error(`the picture ${name} was not processed`);
  }

  async post(language, text, more = {}) {
    return (await this.call('POST', '/statuses', { text, language, visibility: 'public', ...more })).id;
  }
}

/** The notification about the post, which the server makes in the background after the post. */
async function noticeOf(person, post) {
  for (let tries = 0; tries < 100; tries += 1) {
    const { items } = await person.call('GET', '/notifications');
    const notice = items.find(({ status }) => status?.id === post);
    if (notice) return notice.id;
    await new Promise((done) => setTimeout(done, 200));
  }
  throw new Error('the reader got no notification of the answer');
}

/** Mika is the reader, whose app is on the screenshots. */
async function fill(origin, language) {
  const text = contentOf(language);
  const media = {}; // The file of art/ that each uploaded picture is, by its ID.
  const people = Object.fromEntries(PEOPLE.map((name) => [name, new Person(origin, name, media)]));
  const { hana, leo, mika, noah, sora } = people;
  const everyone = Object.values(people);
  // The first sign-in fetches the document of the client; the server refuses several fetches of it at a time.
  for (const person of everyone) await person.signIn();

  await Promise.all(
    everyone.map(async (person) => {
      await person.call('PATCH', '/accounts/update_credentials', {
        display_name: text.names[person.name],
        avatar_media_id: await person.upload(person.name, 'avatar'),
        ...(person === mika && { note: text.note, header_media_id: await mika.upload('header', 'header') }),
      });
    }),
  );
  const met = Date.now();
  const befriend = async (person) => {
    for (const other of everyone) if (other !== person) await person.call('POST', `/accounts/${other.id}/follow`);
  };
  await befriend(mika);
  // The follows of the others come before what they answer, so that they do not fill the reader's notifications.
  await Promise.all([hana, leo, noah, sora].map(befriend));

  const photo = async (person, name, description) => [{ id: await person.upload(name, 'attachment', description), description }];
  const react = (person, id, emoji) => person.call('PUT', `/statuses/${id}/reaction`, { emoji });
  // Home shows the newest first: the picture of the sea, the poll, the answer to the reader's cake, and the cake.
  const posted = Date.now();
  await hana.post(language, text.hello);
  await noah.post(language, text.rain);
  const thread = await leo.post(language, text.stars, { media: await photo(leo, 'stars', text.starsAlt) });
  for (const [person, emoji] of [[hana, '⭐'], [noah, '🎉'], [sora, '⭐'], [mika, '⭐']]) await react(person, thread, emoji);
  const replies = [];
  for (const [index, person] of [hana, mika, noah].entries()) {
    replies.push(await person.post(language, text.replies[index], { in_reply_to_id: thread }));
  }

  const starts = saturday(new Date());
  const event = await leo.call('POST', '/events', {
    title: text.event,
    description: text.eventText,
    visibility: 'public',
    time_zone: 'UTC',
    attendee_approval: 'automatic',
    place_disclosure: 'viewers',
    capacity: 12,
    places: [{ kind: 'physical', name: text.place, address: text.address }],
    starts_at: starts.toISOString(),
    ends_at: new Date(starts.getTime() + 3 * HOUR).toISOString(),
  });
  for (const person of [hana, noah, mika]) await person.call('PUT', `/events/${event.id}/rsvp`, { answer: 'going' });
  await sora.call('PUT', `/events/${event.id}/rsvp`, { answer: 'maybe' });

  const sessions = [];
  const enter = async (person, path, body) => {
    const joined = await person.call('POST', path, body);
    sessions.push([person, joined.room.id, joined.session]);
    return joined.room.id;
  };
  await enter(sora, '/voice/rooms', { name: text.room2, description: text.room2Text, icon: '📚', speakers: 'everyone' });
  const room = await enter(hana, '/voice/rooms', { name: text.room, description: text.roomText, icon: 'tea', speakers: 'everyone' });
  await enter(leo, `/voice/rooms/${room}/participation`);
  await leo.call('POST', `/voice/rooms/${room}/speaker`);
  await enter(noah, `/voice/rooms/${room}/participation`);

  // What waits for the reader under Notifications, newest at the top.
  const cake = await mika.post(language, text.cake, { media: await photo(mika, 'cake', text.cakeAlt) });
  await react(leo, cake, '🍰');
  await react(sora, cake, 'yay');
  await noah.call('POST', `/statuses/${cake}/favourite`);
  await hana.call('POST', `/statuses/${cake}/boost`);
  const mention = await hana.post(language, text.mention, { in_reply_to_id: cake });

  const poll = await leo.post(language, text.poll, { poll: { options: text.options, expires_in: 2 * 86_400 } });
  const { poll: { id: pollId } } = await leo.call('GET', `/statuses/${poll}`);
  for (const [person, choice] of [[hana, 0], [noah, 2], [sora, 2]]) {
    await person.call('POST', `/statuses/${poll}/poll/votes`, { poll_id: pollId, choices: [choice] });
  }
  const sea = await sora.post(language, text.sea, { media: await photo(sora, 'sea', text.seaAlt) });
  for (const [person, emoji] of [[hana, '🌅'], [leo, '🌅'], [noah, '❤️']]) await react(person, sea, emoji);

  for (const { shortcode, url } of (await mika.call('GET', '/custom_emojis')).items) media[/\/media\/([^/]+)\//.exec(url)[1]] = shortcode;
  const notification = await noticeOf(mika, mention);
  const ids = { me: mika.id, sea, thread, reply: replies[0], cake, notification, room, listener: noah.id, event: event.id };
  return { reader: mika, people: everyone.map(({ id }) => id), sessions, media, met, posted, ids };
}

/** Starts the server of `language`. `close` stops it and removes its data. */
export async function openStage(language, binary) {
  const data = mkdtempSync(join(tmpdir(), `mycroblog-shots-${language}-`));
  const port = await freePort();
  const origin = `http://localhost:${port}`;
  const env = Object.fromEntries(Object.entries(process.env).filter(([name]) => !name.startsWith('MY_')));
  Object.assign(env, {
    MY_PROFILE: 'development',
    MY_HOST: `localhost:${port}`,
    MY_ACCOUNT_DOMAIN: 'social.example',
    MY_LISTEN: `127.0.0.1:${port}`,
    MY_WEB_ORIGIN: origin,
    MY_DATABASE: 'sqlite',
    MY_DATABASE_URL: join(data, 'my.db'),
    MY_BLOB: 'fs',
    MY_BLOB_FS_DIR: join(data, 'blobs'),
    MY_KEK_FILE: join(data, 'kek'),
    MY_VAPID_PRIVATE_KEY_FILE: join(data, 'vapid'),
    MY_MAIL: 'fake',
    MY_MAIL_FROM: 'noreply@demo.test',
    MY_VOICE: 'p2p',
    MY_TRUSTED_PROXIES: '127.0.0.1',
    MY_INSTANCE_SETTINGS_CACHE_TTL: '0',
  });
  const my = (args, input) => {
    try {
      return execFileSync(binary, args, { env, input, encoding: 'utf8', stdio: 'pipe' });
    } catch (error) {
      throw new Error(`my ${args.slice(0, 3).join(' ')} failed: ${error.stderr || error.stdout}`);
    }
  };
  let server;
  let beat;
  const close = async () => {
    clearInterval(beat);
    if (server?.exitCode === null) {
      const gone = new Promise((done) => server.once('exit', done));
      server.kill('SIGTERM');
      const late = setTimeout(() => server.kill('SIGKILL'), 10_000);
      await gone;
      clearTimeout(late);
    }
    rmSync(data, { recursive: true, force: true });
  };
  try {
    mkdirSync(env.MY_BLOB_FS_DIR);
    writeFileSync(env.MY_KEK_FILE, randomBytes(32).toString('base64'), { mode: 0o600 });
    const vapid = /^vapid_private_key *= *(.+)$/m.exec(my(['config', 'vapid-key']));
    writeFileSync(env.MY_VAPID_PRIVATE_KEY_FILE, vapid[1], { mode: 0o600 });
    my(['schema', 'apply']);
    my(['db', 'upgrade']);
    // `admin create` makes administrators. `keeper` stays one and is on no picture; the people are ordinary users.
    for (const name of ['keeper', ...PEOPLE]) {
      my(['admin', 'create', '-username', name, '-email', `${name}@demo.test`], `demo-password-${name}\n`);
      if (name !== 'keeper') my(['admin', 'role', 'revoke', name, 'admin']);
    }
    my(['instance', 'set', 'name', 'social.example']);
    my(['instance', 'set', 'voice_room_starters', 'everyone']);
    my(['instance', 'set', 'event_creators', 'everyone']);
    for (const name of ['yay', 'tea']) my(['admin', 'emoji', 'create', '-shortcode', name, join(HERE, 'art', `${name}.png`)]);
    const log = join(data, 'my.log');
    const out = openSync(log, 'w');
    server = spawn(binary, ['serve'], { env, stdio: ['ignore', out, out] });
    for (let tries = 0; ; tries += 1) {
      const ready = await fetch(`${origin}/readyz`).then((answer) => answer.ok, () => false);
      if (ready) break;
      if (server.exitCode !== null || tries > 300) throw new Error(`my did not start:\n${readFileSync(log, 'utf8').slice(-3000)}`);
      await new Promise((done) => setTimeout(done, 200));
    }
    const { reader, people, sessions, media, met, posted, ids } = await fill(origin, language);
    // Without a heartbeat for 45 seconds the people leave their rooms.
    beat = setInterval(() => {
      for (const [person, room, session] of sessions) {
        person.call('POST', `/voice/rooms/${room}/heartbeat`, { session }).catch((error) => console.error(error.message));
      }
    }, 15_000);
    return { origin, port, access: reader.accessToken, refresh: reader.refreshToken, people, media, met, posted, ids, close };
  } catch (error) {
    await close();
    throw error;
  }
}
