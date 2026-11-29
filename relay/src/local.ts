// The Bun entry of the relay, for running it locally and for the integration tests: Bun.serve, over HTTPS when given
// a certificate and key, with a bun:sqlite store built from the same migrations as D1.
//
// bun src/local.ts reads the configuration of src/config.ts from the environment, plus RELAY_PORT (default 8443),
// RELAY_TLS_CERT and RELAY_TLS_KEY (PEM files), RELAY_DATABASE (a SQLite file, default in memory),
// APNS_PRIVATE_KEY_FILE and FCM_SERVICE_ACCOUNT_FILE (files in place of APNS_PRIVATE_KEY and FCM_SERVICE_ACCOUNT).
// ORIGIN defaults to https://localhost:<port> (http:// without TLS).

import { Database } from "bun:sqlite";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { createApp } from "./app";
import { type ConfigVars, readConfig } from "./config";
import type { Fetch } from "./message";
import { createSqlStore, type SqlDatabase, type SqlStatement, type SqlValue, type Store } from "./store";

const MIGRATIONS = join(import.meta.dir, "..", "migrations");

export interface RelayOptions {
  /** 0, the default, picks a free port. */
  port?: number;
  hostname?: string;
  /** PEM contents of the certificate (chain) and its key; without them the relay serves HTTP. */
  tls?: { cert: string; key: string };
  /** The variables of src/config.ts; ORIGIN defaults to the served origin on localhost. */
  vars?: ConfigVars;
  /** A SQLite file; in memory by default. */
  database?: string;
  fetch?: Fetch;
  /** Milliseconds since the Unix epoch. */
  clock?: () => number;
}

export interface RunningRelay {
  /** The relay's origin, e.g. https://localhost:54321. */
  origin: string;
  port: number;
  store: Store;
  stop(): Promise<void>;
}

export function startRelay(options: RelayOptions = {}): RunningRelay {
  const sqlite = new Database(options.database ?? ":memory:", { create: true, strict: true });
  migrate(sqlite);
  const store = createSqlStore(sqliteDatabase(sqlite));

  let handler: (request: Request) => Response | Promise<Response> = () => new Response(null, { status: 503 });
  const server = Bun.serve({
    port: options.port ?? 0,
    hostname: options.hostname ?? "localhost",
    ...(options.tls ? { tls: options.tls } : {}),
    fetch: (request) => handler(request),
  });
  const port = server.port ?? 0;
  const origin = options.vars?.ORIGIN || `${options.tls ? "https" : "http"}://localhost:${port}`;
  const app = createApp({
    store,
    config: readConfig({ ...options.vars, ORIGIN: origin }),
    ...(options.fetch ? { fetch: options.fetch } : {}),
    ...(options.clock ? { clock: options.clock } : {}),
  });
  handler = (request) => app.fetch(request);

  return {
    origin,
    port,
    store,
    async stop() {
      await server.stop(true);
      sqlite.close();
    },
  };
}

/** Applies the migrations not yet applied, counted in PRAGMA user_version. */
function migrate(sqlite: Database): void {
  const files = readdirSync(MIGRATIONS)
    .filter((name) => name.endsWith(".sql"))
    .sort();
  const applied = (sqlite.query("PRAGMA user_version").get() as { user_version: number }).user_version;
  files.slice(applied).forEach((name, index) => {
    sqlite.transaction(() => {
      sqlite.run(readFileSync(join(MIGRATIONS, name), "utf8"));
      sqlite.run(`PRAGMA user_version = ${applied + index + 1}`);
    })();
  });
}

/** bun:sqlite behind the part of D1's API the store uses. */
function sqliteDatabase(sqlite: Database): SqlDatabase {
  const statement = (query: string, values: SqlValue[]): SqlStatement => ({
    bind: (...next) => statement(query, next),
    first: async <T>() => (sqlite.query(query).get(...values) as T | null) ?? null,
    run: async () => sqlite.query(query).run(...values),
  });
  return { prepare: (query) => statement(query, []) };
}

if (import.meta.main) {
  const env = process.env;
  const file = (path: string | undefined) => (path ? readFileSync(path, "utf8") : undefined);
  const relay = startRelay({
    port: Number(env.RELAY_PORT || 8443),
    ...(env.RELAY_TLS_CERT && env.RELAY_TLS_KEY
      ? { tls: { cert: readFileSync(env.RELAY_TLS_CERT, "utf8"), key: readFileSync(env.RELAY_TLS_KEY, "utf8") } }
      : {}),
    ...(env.RELAY_DATABASE ? { database: env.RELAY_DATABASE } : {}),
    vars: {
      ...env,
      APNS_PRIVATE_KEY: env.APNS_PRIVATE_KEY || file(env.APNS_PRIVATE_KEY_FILE),
      FCM_SERVICE_ACCOUNT: env.FCM_SERVICE_ACCOUNT || file(env.FCM_SERVICE_ACCOUNT_FILE),
    },
  });
  console.log(`relay: listening on ${relay.origin}`);
}
