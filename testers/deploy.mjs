// Deploys the page of the testers and then the site, for .github/workflows/site.yml: the migrations, the page with its
// keys, a look that nobody opens it without a login, and last the site, whose form fills the database.
//
//   node testers/deploy.mjs
//
// It reads CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID and the keys of KEYS from the environment.
import { execFileSync } from "node:child_process";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { sign } from "./jwt.mjs";

const WRANGLER = "wrangler@4.177.0";
const KEYS = ["ASC_PRIVATE_KEY", "ASC_KEY_ID", "ASC_ISSUER_ID", "FIREBASE_SERVICE_ACCOUNT"];
export const PAGE = "https://testers.mycroblog.dev/";
export const FORM = "https://mobile.mycroblog.dev/en/beta";
/** A deploy takes a moment to reach every location, and a new host needs a certificate first. */
const ATTEMPTS = 40;
const WAIT_MS = 5000;

/** The keys, tried the way the page uses them: a wrong file stops here, not at the first invitation. */
export async function readKeys(env) {
  const keys = Object.fromEntries(KEYS.map((name) => [name, env[name]?.trim()]));
  for (const name of KEYS) if (!keys[name]) throw new Error(`${name} is not set`);
  // Without the cause, which may quote the key.
  await sign(keys.ASC_PRIVATE_KEY, { alg: "ES256" }, {}).catch(() => {
    throw new Error("ASC_PRIVATE_KEY is not the .p8 key of App Store Connect");
  });
  try {
    const { client_email, private_key } = JSON.parse(keys.FIREBASE_SERVICE_ACCOUNT);
    if (!client_email) throw new Error();
    await sign(private_key, { alg: "RS256" }, {});
  } catch {
    throw new Error("FIREBASE_SERVICE_ACCOUNT is not the JSON key of a service account");
  }
  return keys;
}

async function until(url, expected, { fetch, sleep }) {
  for (let attempt = 1; ; attempt++) {
    const answer = await fetch(url, { redirect: "manual" }).then(
      (response) => `${response.status} ${response.headers.get("location") ?? ""}`,
      (error) => String(error),
    );
    if (expected.test(answer)) return;
    // Whoever gets the page without a login could invite testers: no reason to wait.
    if (url === PAGE && answer.startsWith("200")) throw new Error(`${url} opens without a login`);
    if (attempt === ATTEMPTS) throw new Error(`${url} answers "${answer}", not ${expected}`);
    await sleep(WAIT_MS);
  }
}

export async function deploy(env, tools) {
  const keys = await readKeys(env);
  tools.wrangler("testers", "d1", "migrations", "apply", "mobile-testers", "--remote");
  const directory = mkdtempSync(join(tmpdir(), "testers-deploy-"));
  try {
    const file = join(directory, "secrets.json");
    writeFileSync(file, JSON.stringify(keys), { mode: 0o600 });
    tools.wrangler("testers", "deploy", "--secrets-file", file);
  } finally {
    rmSync(directory, { recursive: true });
  }
  await until(PAGE, /^302 https:\/\/[a-z0-9-]+\.cloudflareaccess\.com\//, tools);
  tools.wrangler("site", "deploy");
  await until(FORM, /^200 /, tools);
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { PATH, HOME, CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID } = process.env;
  if (!CLOUDFLARE_API_TOKEN || !CLOUDFLARE_ACCOUNT_ID) throw new Error("CLOUDFLARE_API_TOKEN and CLOUDFLARE_ACCOUNT_ID must be set");
  await deploy(process.env, {
    // Only what wrangler needs: the keys reach it in the file.
    wrangler: (folder, ...args) =>
      execFileSync("bunx", ["--bun", WRANGLER, ...args], {
        cwd: fileURLToPath(new URL(`../${folder}/`, import.meta.url)),
        env: { PATH, HOME, CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID, CI: "true", WRANGLER_SEND_METRICS: "false" },
        stdio: ["ignore", "inherit", "inherit"],
      }),
    fetch: (...args) => fetch(...args),
    sleep: (ms) => new Promise((done) => setTimeout(done, ms)),
  });
  console.log(`the page answers at ${PAGE}, and the form at ${FORM}`);
}
