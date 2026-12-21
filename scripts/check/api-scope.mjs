// Both clients and their tests use this subset of the bundled API (ADR-0003).
// Add an operationId here and run task api:generate when a feature starts using it.
const operations = [
  'getInstance',
  'verifyAccountCredentials',
  'searchAccounts',
  'searchStatuses',
  'searchTags',
  'getAccount',
  'getRelationships',
  'followAccount',
  'unfollowAccount',
  'listAccountFollowers',
  'listAccountFollowing',
  'listAccountStatuses',
  'updateAccountCredentials',
  'listBookmarks',
  'listFavourites',
  'bookmarkStatus',
  'unbookmarkStatus',
  'favouriteStatus',
  'unfavouriteStatus',
  'boostStatus',
  'unboostStatus',
  'listConversations',
  'getConversation',
  'markConversationRead',
  'hideConversation',
  'deleteStatus',
  'editStatus',
  'getStatusSource',
  'muteAccount',
  'unmuteAccount',
  'blockAccount',
  'unblockAccount',
  'createReport',
  'voteInPoll',
  'getStatus',
  'createStatus',
  'getMedia',
  'getStatusContext',
  'getHomeTimeline',
  'listNotifications',
  'getNotificationMarker',
  'readNotification',
  'getNotification',
  'getPushSubscription',
  'putPushSubscription',
  'deletePushSubscription',
  'getLocalTimeline',
  'getFederatedTimeline',
  'getHashtagTimeline', // Android's path encoding test
];

const methods = new Set(['get', 'put', 'post', 'delete', 'options', 'head', 'patch', 'trace']);

export function scopedDocument(document, ids = operations) {
  const missing = new Set(ids);
  const paths = {};
  for (const [path, item] of Object.entries(document.paths)) {
    const entries = Object.entries(item);
    if (!entries.some(([method, op]) => methods.has(method) && ids.includes(op.operationId))) continue;
    paths[path] = Object.fromEntries(entries.filter(([method, op]) => {
      if (!methods.has(method)) return true; // path-level parameters, servers, etc.
      if (!ids.includes(op.operationId)) return false;
      if (!missing.delete(op.operationId)) throw new Error('Duplicate operationId: ' + op.operationId);
      return true;
    }));
  }
  if (missing.size) throw new Error('Missing mobile operationId: ' + [...missing].join(', '));

  // Follow local references once, including recursive schemas and discriminator mappings.
  // Security requirements name their schemes directly, without a $ref.
  const used = new Set();
  function visit(value) {
    if (!value || typeof value !== 'object') return;
    if (typeof value.$ref === 'string') include(value.$ref);
    for (const ref of Object.values(value.discriminator?.mapping ?? {})) include(ref);
    for (const child of Object.values(value)) visit(child);
  }
  function include(ref) {
    if (used.has(ref)) return;
    const [, group, name] = /^#\/components\/([\w-]+)\/([\w.-]+)$/.exec(ref) ?? [];
    const component = document.components[group]?.[name];
    if (!component) throw new Error('Unresolved mobile component: ' + ref);
    used.add(ref);
    visit(component);
  }
  visit(paths);
  const components = {};
  for (const [group, definitions] of Object.entries(document.components)) {
    components[group] = Object.fromEntries(Object.entries(definitions).filter(([name]) =>
      group === 'securitySchemes' || used.has('#/components/' + group + '/' + name)));
  }
  return { ...document, paths, components };
}

if (import.meta.main) {
  const source = Bun.YAML.parse(await Bun.file(new URL('../../shared/api/openapi.yaml', import.meta.url)).text());
  process.stdout.write(JSON.stringify(scopedDocument(source)));
}
