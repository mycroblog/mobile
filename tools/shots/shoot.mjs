// Takes the store screenshots of one device in every language: `node tools/shots/shoot.mjs <device> <target> <out>`,
// where the target is the UDID of the booted simulator, or the serial of the booted emulator. scripts/check/run.sh
// (ios-shots, android-shots) boots it and names the app to test in the environment.
import { execFile } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { accept } from './check.mjs';
import { DEVICES, LANGUAGES, SCENES, files } from './scenes.mjs';
import { CLIENT, contentOf, openStage } from './stage.mjs';

const ROOT = fileURLToPath(new URL('../../', import.meta.url));

/** Runs a command to its end, while this process goes on to keep the people of the stage in their rooms. */
const run = async (command, args, options = {}) =>
  (await promisify(execFile)(command, args, { maxBuffer: 1 << 28, timeout: 15 * 60_000, ...options })).stdout;

/** The start of a text, which a screen shows as it is written, up to its first line break, hashtag or emoji. */
export const start = (text) => text.split(/[\n#:]/u)[0].trim().slice(0, 16).trim();

/** The labels of the iOS app in a language, by their English text. */
export function labelsOf(language) {
  const file = join(ROOT, `app/ios/App/Resources/${language}.lproj/Localizable.strings`);
  const labels = Object.fromEntries(
    [...readFileSync(file, 'utf8').matchAll(/^"((?:[^"\\]|\\.)*)" = "((?:[^"\\]|\\.)*)";$/gm)].map(([, key, label]) => [key, label]),
  );
  return (key) => {
    if (language !== 'en' && !labels[key]) throw new Error(`the iOS app has no ${key} in ${language}`);
    return labels[key] ?? key;
  };
}

/** Where each scene is in the iOS app: the destination, the row to open in it, and what shows then. */
export function iosScenes(ids, text, label) {
  return [
    { name: 'home', destination: label('Home'), shows: { id: ids.sea } },
    { name: 'thread', destination: label('Home'), row: { id: ids.thread }, shows: { id: `thread-post-${ids.reply}` } },
    { name: 'voice', destination: label('Voice Chat'), row: { label: text.room }, shows: { label: text.names.noah } },
    { name: 'event', destination: label('Events'), row: { label: text.event }, shows: { label: text.place } },
    { name: 'notifications', destination: label('Notifications'), shows: { id: `notification-${ids.notification}` } },
    { name: 'profile', destination: label('Profile'), shows: { id: ids.cake } },
  ];
}

export const androidScenes = (text) => ({
  newest: start(text.sea),
  post: start(text.stars),
  reply: start(text.replies[0]),
  room: text.room,
  listener: text.names.noah,
  event: text.event,
  eventText: start(text.eventText),
  mention: start(text.mention.replace('@mika', '')),
  note: start(text.note),
});

async function ios(udid, device) {
  const { IOS_XCTESTRUN: products, IOS_RESULTS: results } = process.env;
  await run('xcrun', ['simctl', 'ui', udid, 'appearance', 'light']);
  return async (language, stage, folder) => {
    // The status bar is set again for each language: a crash of its process takes the override away.
    await run('xcrun', [
      'simctl', 'status_bar', udid, 'override', '--time', '9:41', '--dataNetwork', 'wifi', '--wifiMode', 'active',
      '--wifiBars', '3', '--cellularMode', 'active', '--cellularBars', '4', '--batteryState', 'charged', '--batteryLevel', '100',
    ]);
    const bundle = join(results, `shots-${device}-${language}.xcresult`);
    rmSync(bundle, { recursive: true, force: true });
    const label = labelsOf(language);
    const env = {
      ...process.env,
      TEST_RUNNER_SHOTS_DIR: folder,
      TEST_RUNNER_SHOTS_LANGUAGE: language,
      TEST_RUNNER_SHOTS_LOCALE: `${language.replace('-BR', '').replace('-', '_')}_${LANGUAGES[language].region}`,
      TEST_RUNNER_SHOTS_ACCOUNT: [stage.origin, stage.access, stage.refresh, CLIENT.client_id].join(' '),
      TEST_RUNNER_SHOTS_SCENES: JSON.stringify(iosScenes(stage.ids, contentOf(language), label)),
      TEST_RUNNER_SHOTS_MORE: label('More'),
    };
    await run('xcodebuild', [
      'test-without-building', '-xctestrun', products, '-destination', `id=${udid}`, '-parallel-testing-enabled', 'NO',
      '-only-testing:MycroblogUITests/ScreenshotTests', '-resultBundlePath', bundle,
    ], { env });
  };
}

async function android(serial) {
  const { ADB: tool, ANDROID_APKS: apks } = process.env;
  const adb = (...args) => run(tool, ['-s', serial, ...args]);
  const shell = (...args) => adb('shell', ...args);
  for (const apk of apks.split(':')) await adb('install', '-r', '-t', apk);
  for (const scale of ['window_animation_scale', 'transition_animation_scale', 'animator_duration_scale']) {
    await shell('settings', 'put', 'global', scale, '0');
  }
  await shell('settings', 'put', 'global', 'heads_up_notifications_enabled', '0');
  await shell('settings', 'put', 'global', 'sysui_demo_allowed', '1');
  const demo = (command, ...extras) =>
    shell('am', 'broadcast', '-a', 'com.android.systemui.demo', '-e', 'command', command, ...extras.flatMap((extra) => ['-e', ...extra]));
  return async (language, stage, folder) => {
    await demo('enter');
    await demo('clock', ['hhmm', '0941']);
    await demo('battery', ['level', '100'], ['plugged', 'false']);
    await demo('network', ['wifi', 'show'], ['level', '4'], ['fully', 'true']);
    await demo('network', ['mobile', 'hide']);
    await demo('notifications', ['visible', 'false']);
    // The server names itself http://localhost:<port>, which the app must reach by that name.
    await adb('reverse', `tcp:${stage.port}`, `tcp:${stage.port}`);
    const remote = `/data/local/tmp/shots-${language}`;
    await shell('rm', '-rf', remote);
    await shell('mkdir', '-p', remote);
    await shell('pm', 'clear', 'dev.mycroblog.app');
    const shots = Buffer.from(
      JSON.stringify({ ...androidScenes(contentOf(language)), language, folder: remote, ...stage, ids: undefined }),
    ).toString('base64url');
    const said = await shell(
      'am', 'instrument', '-w', '-e', 'class', 'dev.mycroblog.app.ScreenshotTest', '-e', 'shots', shots,
      'dev.mycroblog.app.test/androidx.test.runner.AndroidJUnitRunner',
    );
    await adb('pull', `${remote}/.`, folder);
    await adb('reverse', '--remove', `tcp:${stage.port}`);
    if (!/^OK \(1 test\)/m.test(said)) throw new Error(said);
  };
}

async function main([device, target, out]) {
  const spec = DEVICES[device];
  if (!spec || !target || !out) throw new Error(`usage: shoot.mjs <${Object.keys(DEVICES).join('|')}> <target> <out>`);
  const { MY_BINARY: binary } = process.env;
  const take = await (spec.platform === 'ios' ? ios(target, device) : android(target));
  const failures = [];
  for (const language of Object.keys(LANGUAGES)) {
    const began = Date.now();
    const folder = mkdtempSync(join(tmpdir(), `mycroblog-${device}-${language}-`));
    // One more try: a simulator or an emulator sometimes loses a tap or a launch. A picture is only ever taken of a
    // scene that shows what it must, so those of both tries count.
    for (let left = 1; left >= 0; left -= 1) {
      const stage = await openStage(language, binary);
      let failure;
      try {
        await take(language, stage, folder);
      } catch (error) {
        failure = `${error.stdout ?? ''}${error.stderr ?? ''}` || error.message;
      } finally {
        await stage.close();
      }
      if (!failure) break;
      console.error(`${device} ${language}: ${left ? 'trying again after' : 'failed'}\n${failure.slice(-6000)}`);
    }
    for (const scene of SCENES) {
      const file = join(folder, `${scene}.png`);
      try {
        if (!existsSync(file)) {
          const instead = join(folder, `failed-${scene}.png`);
          if (existsSync(instead)) {
            mkdirSync(`${out}-failed`, { recursive: true });
            copyFileSync(instead, join(`${out}-failed`, `${device}-${language}-${scene}.png`));
          }
          throw new Error('is missing');
        }
        const picture = accept(readFileSync(file), spec);
        for (const name of files(device, language, scene)) {
          mkdirSync(dirname(join(out, name)), { recursive: true });
          writeFileSync(join(out, name), picture);
        }
      } catch (error) {
        failures.push(`${language}/${scene} ${error.message}`);
      }
    }
    rmSync(folder, { recursive: true, force: true });
    console.log(`${device} ${language}: ${Math.round((Date.now() - began) / 1000)} s`);
    // A wrong device or a screen that never comes is the same in every language.
    if (failures.length >= SCENES.length) break;
  }
  if (failures.length > 0) throw new Error(`the screenshots of ${device} are not complete:\n${failures.join('\n')}`);
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2)).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
