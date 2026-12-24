// The database of the applications for the tests of testers/ and site/: SQLite behind the part of D1's API in use.
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";

export function database() {
  const db = new DatabaseSync(":memory:");
  db.exec(readFileSync(new URL("./migrations/0001_applications.sql", import.meta.url), "utf8"));
  return {
    rows: () => db.prepare("SELECT * FROM applications ORDER BY created_at").all().map((row) => ({ ...row })),
    prepare(query) {
      const statement = db.prepare(query);
      let values = [];
      const bound = {
        bind: (...given) => ((values = given), bound),
        run: async () => statement.run(...values),
        first: async () => statement.get(...values) ?? null,
        all: async () => ({ results: statement.all(...values) }),
      };
      return bound;
    },
  };
}
