// The daily removal of dead registrations, which a cron trigger of the Worker starts (wrangler.jsonc).

import type { Store } from "./store";

const DAY_SECONDS = 86_400;
/** A device whose token was reported gone may still come back with a new one, as after a restore. */
export const ENDED_DAYS = 30;
/** The apps give the VAPID key with the registration. One without it cannot get a push. */
export const KEYLESS_DAYS = 1;

export function prune(store: Store, now: number): Promise<void> {
  const seconds = Math.floor(now / 1000);
  return store.prune({
    endedBefore: seconds - ENDED_DAYS * DAY_SECONDS,
    keylessBefore: seconds - KEYLESS_DAYS * DAY_SECONDS,
  });
}
