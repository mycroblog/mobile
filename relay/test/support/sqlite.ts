// The subset of Cloudflare D1 that the relay's store uses, over an in-memory bun:sqlite database with the relay's
// migrations applied, so that the tests can also look at what the relay recorded.
import { Database, type SQLQueryBindings } from "bun:sqlite";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";

const MIGRATIONS = join(import.meta.dir, "..", "..", "migrations");

type Value = string | number | boolean | null | bigint | Uint8Array;

class Statement {
  constructor(
    private readonly db: Database,
    private readonly sql: string,
    private readonly values: Value[] = [],
  ) {}

  bind(...values: unknown[]): Statement {
    return new Statement(
      this.db,
      this.sql,
      values.map((v) => (v === undefined ? null : (v as Value))),
    );
  }

  private get args(): SQLQueryBindings[] {
    return this.values as SQLQueryBindings[];
  }

  async first<T = Record<string, unknown>>(column?: string): Promise<T | null> {
    const row = this.db.query(this.sql).get(...this.args) as Record<string, unknown> | null;
    if (row == null) return null;
    return (column === undefined ? row : (row[column] ?? null)) as T | null;
  }

  async all<T = Record<string, unknown>>() {
    const results = this.db.query(this.sql).all(...this.args) as T[];
    return { results, success: true as const, meta: { changes: 0, last_row_id: 0, duration: 0 } };
  }

  async raw<T = unknown[]>(): Promise<T[]> {
    return this.db.query(this.sql).values(...this.args) as T[];
  }

  async run<T = Record<string, unknown>>() {
    const result = this.db.query(this.sql).run(...this.args);
    return {
      results: [] as T[],
      success: true as const,
      meta: { changes: result.changes, last_row_id: Number(result.lastInsertRowid), duration: 0 },
    };
  }
}

export class TestDatabase {
  readonly sqlite = new Database(":memory:");

  constructor() {
    for (const file of readdirSync(MIGRATIONS)
      .filter((f) => f.endsWith(".sql"))
      .sort()) {
      this.sqlite.run(readFileSync(join(MIGRATIONS, file), "utf8"));
    }
  }

  prepare(sql: string): Statement {
    return new Statement(this.sqlite, sql);
  }

  async batch(statements: Statement[]) {
    const out = [];
    this.sqlite.run("BEGIN");
    try {
      for (const statement of statements) out.push(await statement.run());
      this.sqlite.run("COMMIT");
    } catch (error) {
      this.sqlite.run("ROLLBACK");
      throw error;
    }
    return out;
  }

  async exec(sql: string) {
    this.sqlite.run(sql);
    return { count: 1, duration: 0 };
  }

  /** The rows of the registrations table, as the relay recorded them. */
  registrations(): Record<string, unknown>[] {
    return this.sqlite.query("SELECT * FROM registrations").all() as Record<string, unknown>[];
  }
}
