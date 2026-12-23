// The Cloudflare Workers entry of the relay: the D1 binding DB is its store, and its configuration comes from the
// Worker's vars (wrangler.jsonc) and secrets (APNS_PRIVATE_KEY, APNS_KEY_ID, APNS_TEAM_ID, FCM_SERVICE_ACCOUNT).

import type { Hono } from "hono";
import { createApp } from "./app";
import { readConfig } from "./config";
import { prune } from "./prune";
import { createSqlStore, type SqlDatabase } from "./store";

export interface Env {
  DB: SqlDatabase;
  /** The rate limiting binding, which counts for each Cloudflare location on its own. */
  REGISTRATION_LIMIT: { limit(options: { key: string }): Promise<{ success: boolean }> };
  [name: string]: unknown;
}

// One app per isolate and configuration, so the APNs provider token and the FCM access token are reused across
// requests: APNs refuses provider tokens renewed more often than every 20 minutes.
let cached: { key: string; app: Hono } | null = null;

export default {
  fetch(request: Request, env: Env): Response | Promise<Response> {
    const vars = Object.fromEntries(
      Object.entries(env).filter((entry): entry is [string, string] => typeof entry[1] === "string"),
    );
    const key = JSON.stringify(vars);
    if (cached?.key !== key) {
      const mayRegister = async (address: string) => (await env.REGISTRATION_LIMIT.limit({ key: address })).success;
      cached = { key, app: createApp({ store: createSqlStore(env.DB), config: readConfig(vars), mayRegister }) };
    }
    return cached.app.fetch(request);
  },

  /** The cron trigger. */
  scheduled(controller: { scheduledTime: number }, env: Env): Promise<void> {
    return prune(createSqlStore(env.DB), controller.scheduledTime);
  },
};
