// The deploy of the relay: its order, the keys it refuses, and what it asks the deployed relay.
import { describe, expect, test } from "bun:test";
import { existsSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { check, deploy, readKeys } from "../deploy/deploy";
import { FCM_CLIENT_EMAIL, FCM_PROJECT, type Harness, harness, ORIGIN } from "./support/harness";
import { apnsKey, serviceAccountKey } from "./support/jwt";

const { vars } = Bun.JSONC.parse(readFileSync(join(import.meta.dir, "..", "wrangler.jsonc"), "utf8")) as {
  vars: Record<string, string>;
};

async function environment(): Promise<Record<string, string>> {
  return {
    APNS_PRIVATE_KEY: `${(await apnsKey()).pem}\n`,
    APNS_KEY_ID: "ABC123DEFG\n",
    FCM_SERVICE_ACCOUNT: JSON.stringify({
      project_id: FCM_PROJECT,
      client_email: FCM_CLIENT_EMAIL,
      private_key: (await serviceAccountKey()).pem,
    }),
  };
}

/** Answers for the deployed relay with the app itself. */
const answering = (h: Harness, seen: string[] = []) => ({
  fetch: async (input: string | URL | Request, init?: RequestInit) => {
    const request = new Request(input, init);
    seen.push(`${request.method} ${request.url}`);
    return h.app.fetch(request);
  },
  sleep: async () => {},
});

describe("the deploy", () => {
  async function run(databases: string[]) {
    const calls: string[] = [];
    let secrets: { file: string; mode: number; content: Record<string, string> } | undefined;
    const h = await harness();
    await deploy(
      await environment(),
      { ...vars, ORIGIN },
      {
        ...answering(h),
        async wrangler(...args) {
          const file = args[args.indexOf("--secrets-file") + 1];
          if (args[0] === "deploy" && file) {
            secrets = { file, mode: statSync(file).mode & 0o777, content: JSON.parse(readFileSync(file, "utf8")) };
            calls.push("deploy");
          } else calls.push(args.join(" "));
          return args[1] === "list" ? JSON.stringify(databases.map((name) => ({ name }))) : "";
        },
      },
    );
    return { calls, secrets, h };
  }

  test("makes the database the first time, and migrates it before the code arrives with its keys", async () => {
    const { calls, secrets, h } = await run(["another"]);
    expect(calls).toEqual([
      "d1 list --json",
      "d1 create mobile-relay --location apac --no-update-config",
      "d1 migrations apply mobile-relay --remote --force",
      "deploy",
    ]);
    expect(Object.keys(secrets?.content ?? {}).sort()).toEqual([
      "APNS_KEY_ID",
      "APNS_PRIVATE_KEY",
      "FCM_SERVICE_ACCOUNT",
    ]);
    expect(secrets?.content.APNS_KEY_ID).toBe("ABC123DEFG");
    expect(secrets?.mode).toBe(0o600);
    expect(existsSync(secrets?.file ?? "")).toBe(false);
    expect(h.db.registrations()).toHaveLength(0);
  });

  test("keeps the database that is there", async () => {
    expect((await run(["mobile-relay"])).calls).toEqual([
      "d1 list --json",
      "d1 migrations apply mobile-relay --remote --force",
      "deploy",
    ]);
  });
});

describe("the keys", () => {
  test.each([
    ["APNS_PRIVATE_KEY", "", /APNS_PRIVATE_KEY is not set/],
    ["APNS_KEY_ID", " ", /APNS_KEY_ID is not set/],
    ["APNS_PRIVATE_KEY", "private-text", /APNS_PRIVATE_KEY is not the \.p8/],
    ["FCM_SERVICE_ACCOUNT", "private-text", /FCM_SERVICE_ACCOUNT is not the JSON key/],
    ["FCM_SERVICE_ACCOUNT", "{}", /FCM_SERVICE_ACCOUNT is not the JSON key/],
  ])("stop the deploy when %s is %p, without quoting it", async (name, value, message) => {
    const error = await readKeys({ ...(await environment()), [name]: value }, vars).catch((e: Error) => e);
    expect(error).toBeInstanceOf(Error);
    expect((error as Error).message).toMatch(message);
    expect((error as Error).message).not.toContain("private-text");
  });
});

describe("the look at the deployed relay", () => {
  test("asks again until the deploy has arrived", async () => {
    const h = await harness();
    const live = answering(h);
    let early = 2;
    let slept = 0;
    await check(ORIGIN, {
      fetch: async (input, init) =>
        early-- > 0 ? new Response("Not found", { status: 404 }) : live.fetch(input as string, init),
      sleep: async () => void slept++,
    });
    expect(slept).toBe(2);
  });

  test("fails when a platform is off, when nothing answers, and when the database has no table", async () => {
    await expect(check(ORIGIN, answering(await harness({ fcm: false })))).rejects.toThrow(/does not forward to fcm/);
    const silent = { fetch: async () => new Response("Not found", { status: 404 }), sleep: async () => {} };
    await expect(check(ORIGIN, silent)).rejects.toThrow(/404 Not found/);
    const broken = await harness();
    broken.db.sqlite.run("DROP TABLE registrations");
    await expect(check(ORIGIN, answering(broken))).rejects.toThrow(/500/);
  });
});
