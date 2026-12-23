// What the UI test of the iOS app (ScreenshotTests) opens, as JSON: `node tools/shots/ios.mjs <device> <unrecorded>`
// prints the scenes of each language with the launch arguments that play its recording (shared/fixtures/store).
// `system` is what the simulator itself must speak, on a device whose status bar has the date.
// <unrecorded> is the file in which the app names what it asked for and the recording lacks.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { DEVICES, LANGUAGES, scenesOf } from './scenes.mjs';

const at = (path) => fileURLToPath(new URL(`../../${path}`, import.meta.url));

/**
 * The identifier of what only the screen of each scene shows, once it has loaded. A list has no rows for what is far
 * below the screen: on an iPhone the answers to the post and the listeners of the room may be.
 */
const shown = ({ ids, answers }, device) => ({
  home: `timeline-entry-${ids.sea}`,
  thread: `thread-post-${device === 'ipad-13' ? ids.reply : ids.thread}`,
  voice: `speaker-${answers[`/api/v1/voice/rooms/${ids.room}`].host.id}`,
  event: `event-${ids.event}`,
  notifications: `notification-${ids.notification}`,
  profile: `profile-${ids.me}`,
});

export function iosScenes(device, unrecorded) {
  return Object.entries(LANGUAGES).map(([language, { region }]) => {
    const recording = at(`shared/fixtures/store/${language}.json`);
    const shows = shown(JSON.parse(readFileSync(recording, 'utf8')), device);
    const { width, height, hinge, dated } = DEVICES[device];
    const locale = `${language.replace('-BR', '').replace('-', '_')}_${region}`;
    return scenesOf(device).map((scene) => ({
      name: `${device}-${language}-${scene}`,
      shows: shows[scene],
      width,
      height,
      hinge,
      system: dated ? { language, locale } : undefined,
      arguments: [
        '-AppleLanguages', `(${language})`,
        '-AppleLocale', locale,
        '-accountsForTesting', 'https://social.example access refresh',
        '-storeRecording', recording,
        '-storeArt', at('tools/shots/art'),
        '-storeScene', scene,
        '-storeUnrecorded', unrecorded,
      ],
    }));
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [device, unrecorded] = process.argv.slice(2);
  console.log(JSON.stringify(iosScenes(device, unrecorded)));
}
