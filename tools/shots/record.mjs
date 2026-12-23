// Records what the apps show on the store screenshots: `node tools/shots/record.mjs [<language>...]`. For each language
// it fills a my of its own (stage.mjs), reads the answers of its client API that the scenes need, and writes them to
// shared/fixtures/store/<language>.json, from which the apps draw the scenes without a server. Run it again only when
// the content (content/, art/) or the API changes.
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { LANGUAGES } from './scenes.mjs';
import { openStage } from './stage.mjs';

const OUT = fileURLToPath(new URL('../../shared/fixtures/store/', import.meta.url));
const ORIGIN = 'https://social.example';
const DAY = 86_400;
const RELATIONSHIPS = '/api/v1/accounts/relationships';

/**
 * The answers to record. One with a query is given only to the requests that have it, one without to every other query
 * of its path: the scenes read only first pages.
 */
export const pathsOf = ({ me, thread, room, event }) => [
  '/.well-known/oauth-authorization-server',
  '/api/v1/instance',
  '/api/v1/accounts/verify_credentials',
  '/api/v1/preferences',
  '/api/v1/custom_emojis',
  '/api/v1/announcements',
  '/api/v1/conversations',
  '/api/v1/notifications',
  '/api/v1/notifications/marker',
  '/api/v1/notifications/requests/summary',
  '/api/v1/follow_requests',
  '/api/v1/interaction_requests',
  '/api/v1/timelines/home',
  `/api/v1/statuses/${thread}`,
  `/api/v1/statuses/${thread}/context`,
  '/api/v1/voice/rooms',
  `/api/v1/voice/rooms/${room}`,
  '/api/v1/events',
  `/api/v1/events?organizer_id=${me}`,
  `/api/v1/events/${event}`,
  `/api/v1/events/${event}/attendees`,
  `/api/v1/accounts/${me}`,
  `/api/v1/accounts/${me}/statuses?exclude_replies=true`,
  `/api/v1/accounts/${me}/statuses?pinned=true`,
  `/api/v1/accounts/${me}/featured_tags`,
];

/**
 * The answers with nothing of the machine and the moment they were recorded on: the server is social.example, a picture
 * is named after its file in art/, and a time is relative to when it is shown. `{{-240}}` is 240 seconds ago and
 * `{{saturday 19:00}}` that time in UTC on the Saturday that saturday() finds. What was posted within seconds is some
 * minutes apart, the people followed each other on the days before, and they joined long ago.
 */
export function timeless(answers, { host, media, began, met, posted }) {
  let text = JSON.stringify(answers);
  text = text.replace(new RegExp(`https?://${host}/media/([0-9a-f-]+)/[^"\\\\]+`, 'g'), (url, id) => {
    if (!media[id]) throw new Error(`no picture of art/ is ${url}`);
    return `${ORIGIN}/media/${media[id]}.png`;
  });
  text = text.replaceAll(new RegExp(`https?://${host}`, 'g'), ORIGIN).replaceAll(host, new URL(ORIGIN).host);
  const TIME = /"(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z)\\?"/g;
  const times = [...new Set([...text.matchAll(TIME)].map(([, time]) => time))];
  const newestFirst = (from, to) =>
    times.filter((time) => Date.parse(time) >= from && Date.parse(time) < to).sort((one, other) => Date.parse(other) - Date.parse(one));
  const recent = newestFirst(posted, Date.now());
  const follows = newestFirst(met, posted);
  return JSON.parse(
    text.replace(TIME, (quoted, time) => {
      const at = Date.parse(time);
      const [rank, follow] = [recent.indexOf(time), follows.indexOf(time)];
      let shown;
      if (rank >= 0) shown = `{{-${(rank * 3 + 2) * 60}}}`;
      else if (follow >= 0) shown = `{{-${(follow + 1) * DAY}}}`;
      else if (at < posted) shown = `{{-${400 * DAY}}}`;
      else if (new Date(at).getUTCDay() === 6 && at % 3_600_000 === 0) shown = `{{saturday ${time.slice(11, 16)}}}`;
      else shown = `{{${Math.round((at - began) / 1000)}}}`;
      return quoted.replace(time, shown);
    }),
  );
}

async function record(language, binary) {
  const began = Date.now();
  const stage = await openStage(language, binary);
  try {
    const answers = {};
    // The relationships with everyone answer for whomever a scene asks.
    const everyone = stage.people.map((id) => `id=${id}`).join('&');
    for (const path of [...pathsOf(stage.ids), RELATIONSHIPS]) {
      const url = `${stage.origin}${path}${path === RELATIONSHIPS ? `?${everyone}` : ''}`;
      const answer = await fetch(url, { headers: { Authorization: `Bearer ${stage.access}` } });
      if (!answer.ok) throw new Error(`${path} answered ${answer.status}: ${await answer.text()}`);
      answers[path] = await answer.json();
    }
    const scene = { ids: stage.ids, answers };
    mkdirSync(OUT, { recursive: true });
    const kept = timeless(scene, { host: new URL(stage.origin).host, media: stage.media, began, met: stage.met, posted: stage.posted });
    writeFileSync(join(OUT, `${language}.json`), `${JSON.stringify(kept, null, 1)}\n`);
    console.log(`${language}: ${Object.keys(answers).length} answers`);
  } finally {
    await stage.close();
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const asked = process.argv.slice(2);
  const languages = asked.length > 0 ? asked : Object.keys(LANGUAGES);
  await Promise.all(languages.map((language) => record(language, process.env.MY_BINARY)));
}
