// The registration store of the relay, over the SQL of migrations/0001_registrations.sql. SqlDatabase is the part of
// Cloudflare D1's API the store uses, so D1 binds to it directly on Workers and bun:sqlite through an adapter locally.

export type Platform = "apns" | "fcm";

export interface Registration {
  id: string;
  secretHash: string;
  platform: Platform;
  token: string;
  vapidKey: string | null;
  /** Unix seconds, like every time of the store. */
  createdAt: number;
  endedAt: number | null;
  lastPushAt: number | null;
  lastSender: string | null;
}

export interface Store {
  create(
    registration: Pick<Registration, "id" | "secretHash" | "platform" | "token" | "vapidKey" | "createdAt">,
  ): Promise<void>;
  get(id: string): Promise<Registration | null>;
  /** Changes the token or the VAPID key; a new token also revives a registration whose token was gone. */
  update(id: string, change: { token?: string; vapidKey?: string }): Promise<void>;
  delete(id: string): Promise<void>;
  recordPush(id: string, at: number, sender: string | null): Promise<void>;
  /** Marks the token as reported gone by APNs or FCM. */
  end(id: string, at: number): Promise<void>;
  /**
   * Removes what ended before endedBefore, and what was created before keylessBefore and still has no VAPID key. A
   * registration that merely gets no pushes stays: its device would not notice that it is gone.
   */
  prune(limits: { endedBefore: number; keylessBefore: number }): Promise<void>;
}

export type SqlValue = string | number | null;

export interface SqlStatement {
  bind(...values: SqlValue[]): SqlStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<unknown>;
}

export interface SqlDatabase {
  prepare(query: string): SqlStatement;
}

interface Row {
  id: string;
  secret_hash: string;
  platform: Platform;
  token: string;
  vapid_key: string | null;
  created_at: number;
  ended_at: number | null;
  last_push_at: number | null;
  last_sender: string | null;
}

export function createSqlStore(db: SqlDatabase): Store {
  return {
    async create(r) {
      await db
        .prepare(
          "INSERT INTO registrations (id, secret_hash, platform, token, vapid_key, created_at) VALUES (?, ?, ?, ?, ?, ?)",
        )
        .bind(r.id, r.secretHash, r.platform, r.token, r.vapidKey, r.createdAt)
        .run();
    },
    async get(id) {
      const row = await db.prepare("SELECT * FROM registrations WHERE id = ?").bind(id).first<Row>();
      if (!row) return null;
      return {
        id: row.id,
        secretHash: row.secret_hash,
        platform: row.platform,
        token: row.token,
        vapidKey: row.vapid_key,
        createdAt: row.created_at,
        endedAt: row.ended_at,
        lastPushAt: row.last_push_at,
        lastSender: row.last_sender,
      };
    },
    async update(id, change) {
      if (change.token !== undefined) {
        await db
          .prepare("UPDATE registrations SET token = ?, ended_at = NULL WHERE id = ?")
          .bind(change.token, id)
          .run();
      }
      if (change.vapidKey !== undefined) {
        await db.prepare("UPDATE registrations SET vapid_key = ? WHERE id = ?").bind(change.vapidKey, id).run();
      }
    },
    async delete(id) {
      await db.prepare("DELETE FROM registrations WHERE id = ?").bind(id).run();
    },
    async recordPush(id, at, sender) {
      await db
        .prepare("UPDATE registrations SET last_push_at = ?, last_sender = ? WHERE id = ?")
        .bind(at, sender, id)
        .run();
    },
    async end(id, at) {
      await db.prepare("UPDATE registrations SET ended_at = ? WHERE id = ?").bind(at, id).run();
    },
    async prune({ endedBefore, keylessBefore }) {
      await db
        .prepare("DELETE FROM registrations WHERE ended_at < ? OR (vapid_key IS NULL AND created_at < ?)")
        .bind(endedBefore, keylessBefore)
        .run();
    },
  };
}
