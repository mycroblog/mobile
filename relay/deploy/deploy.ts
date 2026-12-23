// Deploys the relay to Cloudflare, for .github/workflows/relay.yml: the database when there is none, the migrations,
// then the code together with its keys, and last a look at what answers. A migration runs before the code that needs
// it, so the code of the previous deploy must work with it too.
//
//   bun deploy/deploy.ts
//
// It reads CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID and the keys of KEYS from the environment.

import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { type ConfigVars, readConfig } from "../src/config";
import { importSigningKey } from "../src/jwt";
import type { Fetch } from "../src/message";

const ROOT = join(import.meta.dir, "..");
const WRANGLER = "wrangler@4.177.0";
const DATABASE = "mobile-relay";
const KEYS = ["APNS_PRIVATE_KEY", "APNS_KEY_ID", "FCM_SERVICE_ACCOUNT"] as const;
/** A deploy takes a moment to reach every location. */
const ATTEMPTS = 10;
const WAIT_MS = 3000;

export interface Tools {
  /** Runs wrangler and answers what it printed; rejects when it fails. */
  wrangler(...args: string[]): Promise<string>;
  fetch: Fetch;
  sleep(ms: number): Promise<void>;
}

/** The keys as the relay's secrets, tried the way the relay uses them: a wrong file stops here, not at the first push. */
export async function readKeys(env: ConfigVars, vars: ConfigVars): Promise<Record<string, string>> {
  const keys: Record<string, string> = {};
  for (const name of KEYS) {
    const value = env[name]?.trim();
    if (!value) throw new Error(`${name} is not set`);
    keys[name] = value;
  }
  let part = "FCM_SERVICE_ACCOUNT is not the JSON key of a service account";
  try {
    const { apns, fcm } = readConfig({ ...vars, ...keys });
    if (!fcm) throw new Error();
    await importSigningKey(fcm.privateKey, "RS256");
    part = "APNS_PRIVATE_KEY is not the .p8 key of APNs, or APNS_TEAM_ID is missing in wrangler.jsonc";
    if (!apns) throw new Error();
    await importSigningKey(apns.privateKey, "ES256");
  } catch {
    // Without the cause, which may quote the key.
    throw new Error(part);
  }
  return keys;
}

export async function deploy(env: ConfigVars, vars: ConfigVars, tools: Tools): Promise<void> {
  const keys = await readKeys(env, vars);

  const databases = JSON.parse(await tools.wrangler("d1", "list", "--json")) as { name: string }[];
  if (!databases.some(({ name }) => name === DATABASE)) {
    await tools.wrangler("d1", "create", DATABASE, "--location", "apac", "--no-update-config");
  }
  await tools.wrangler("d1", "migrations", "apply", DATABASE, "--remote", "--force");

  const directory = await mkdtemp(join(tmpdir(), "relay-deploy-"));
  try {
    const file = join(directory, "secrets.json");
    await writeFile(file, JSON.stringify(keys), { mode: 0o600 });
    await tools.wrangler("deploy", "--secrets-file", file);
  } finally {
    await rm(directory, { recursive: true });
  }
  await check(vars.ORIGIN ?? "", tools);
}

/** Asks the deployed relay without leaving a registration: both platforms are on, and the database has its table. */
export async function check(origin: string, tools: Pick<Tools, "fetch" | "sleep">): Promise<void> {
  const ask = async (method: string, path: string, body: unknown): Promise<string> => {
    const response = await tools.fetch(`${origin}/push/registrations${path}`, {
      method,
      headers: { "content-type": "application/json", authorization: "Bearer none" },
      body: JSON.stringify(body),
    });
    return `${response.status} ${(await response.text()).slice(0, 200)}`;
  };
  const questions = [
    { expected: /^400 .*not a device token/, ask: () => ask("POST", "", { platform: "apns", token: "/" }) },
    { expected: /^400 .*not a device token/, ask: () => ask("POST", "", { platform: "fcm", token: "/" }) },
    { expected: /^404 \{"error"/, ask: () => ask("PATCH", "/none", { token: "/" }) },
  ];
  for (const question of questions) {
    let answer = "";
    for (let attempt = 1; ; attempt++) {
      answer = await question.ask().catch((error: unknown) => String(error));
      if (question.expected.test(answer)) break;
      if (attempt === ATTEMPTS) throw new Error(`the deployed relay answers "${answer}", not ${question.expected}`);
      await tools.sleep(WAIT_MS);
    }
  }
}

if (import.meta.main) {
  const { PATH, HOME, CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID } = process.env;
  if (!CLOUDFLARE_API_TOKEN || !CLOUDFLARE_ACCOUNT_ID) {
    throw new Error("CLOUDFLARE_API_TOKEN and CLOUDFLARE_ACCOUNT_ID must be set");
  }
  const { vars } = Bun.JSONC.parse(await Bun.file(join(ROOT, "wrangler.jsonc")).text()) as { vars: ConfigVars };
  await deploy(process.env, vars, {
    async wrangler(...args) {
      console.log(`wrangler ${args.slice(0, 3).join(" ")}`);
      // Only what wrangler needs: the keys reach it in the file.
      const run = Bun.spawn(["bunx", "--bun", WRANGLER, ...args], {
        cwd: ROOT,
        env: { PATH, HOME, CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID, CI: "true", WRANGLER_SEND_METRICS: "false" },
        stdin: "ignore",
        stdout: "pipe",
        stderr: "inherit",
      });
      const output = await new Response(run.stdout).text();
      if (!args.includes("--json")) console.log(output);
      if ((await run.exited) !== 0) throw new Error(`wrangler ${args.slice(0, 3).join(" ")} failed`);
      return output;
    },
    fetch: (input, init) => fetch(input, init),
    sleep: (ms) => Bun.sleep(ms),
  });
  console.log(`the relay answers at ${vars.ORIGIN}/push/`);
}
