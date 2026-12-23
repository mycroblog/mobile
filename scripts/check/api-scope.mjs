// Both clients and their tests use this subset of the bundled API (ADR-0003).
// Add an operationId here and run task api:generate when a feature starts using it.
const operations = [
  'getDraft',
  'revokeStatusQuoteApproval',
  'listCustomEmojis',
  'listOwnCustomEmojis',
  'updateOwnCustomEmoji',
  'deleteOwnCustomEmoji',
  'listCustomEmojiRequests',
  'createCustomEmojiRequest',
  'withdrawCustomEmojiRequest',
  'getInstanceOverview',
  'getInstanceDocument',
  'listInstanceDomainActions',
  'getInstanceCostTotals',
  'getInstanceIncomeTotals',
  'getInstanceExchangeRates',
  'listSupporterPlans',
  'listInstanceSupporters',
  'getInstanceTipAmounts',
  'listAccountAliases',
  'addAccountAlias',
  'removeAccountAlias',
  'getAutoDeletePolicy',
  'updateAutoDeletePolicy',
  'previewAutoDeletePolicy',
  'listBadgeChoices',
  'updateBadgeChoice',
  'getNotificationPolicy',
  'updateNotificationPolicy',
  'getSupporterListing',
  'updateSupporterListing',
  'listSessions',
  'revokeOtherSessions',
  'revokeSession',
  'listAuthorizedApps',
  'revokeAuthorizedApp',
  'lookupAccount',
  'listAccountSuggestions',
  'listAccountLists',
  'listAccountFeaturedTags',
  'setAccountNote',
  'deleteAccountNote',
  'removeFollower',
  'subscribeAccount',
  'unsubscribeAccount',
  'listSubscriptions',
  'listDomainMutes',
  'muteDomain',
  'unmuteDomain',
  'getList',
  'updateMedia',
  'listOwnModerationActions',
  'appealModerationAction',
  'getOwnHookAppeal',
  'appealHookDecision',
  'getNotificationRequestSummary',
  'getNotificationRequest',
  'listNotificationRequestNotifications',
  'lookupStatus',
  'setStatusInteractionPolicy',
  'getTag',
  'getKeywordFilter',
  'listFeaturedTags',
  'setFeaturedTags',
  'getAnnouncement',
  'listAnnouncementHistory',
  'getFinanceCostTotals',
  'getFinanceIncomeTotals',
  'getFinanceExchangeRates',
  'getOwnSupporterSubscription',
  'listOwnInvites',
  'createOwnInvite',
  'revokeOwnInvite',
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
  'readNotifications',
  'getNotification',
  'getPushSubscription',
  'putPushSubscription',
  'deletePushSubscription',
  'getLocalTimeline',
  'getFederatedTimeline',
  'getHashtagTimeline',
  'getEventReminders',
  'updateEventReminders',
  'listVoiceRooms',
  'openVoiceRoom',
  'getVoiceRoom',
  'updateVoiceRoom',
  'endVoiceRoom',
  'joinVoiceRoom',
  'leaveVoiceRoom',
  'sendVoiceHeartbeat',
  'handOverVoiceRoom',
  'becomeVoiceSpeaker',
  'becomeVoiceListener',
  'raiseVoiceHand',
  'lowerVoiceHand',
  'removeVoiceParticipant',
  'grantVoiceSpeaking',
  'revokeVoiceSpeaking',
  'dismissVoiceHand',
  'muteVoiceParticipant',
  'assignVoiceCohost',
  'removeVoiceCohost',
  'listVoiceInvitations',
  'inviteToVoiceRoom',
  'revokeVoiceInvitation',
  'streamVoiceRoom',
  'sendVoiceSignal',
  'setVoiceMic',
  'refreshVoiceGrant',
  'reactInVoiceRoom',
  'getVoiceRoomSummary',
  'listVoiceHistory',
  'listEvents',
  'createEvent',
  'getEvent',
  'updateEvent',
  'getEventCalendar',
  'cancelEvent',
  'answerEvent',
  'listEventAttendees',
  'listEventBoard',
  'postToEventBoard',
  'approveEventAttendee',
  'revokeEventAttendeeApproval',
  'listEventInvitations',
  'inviteToEvent',
  'revokeEventInvitation',
  'assignEventCoorganizer',
  'removeEventCoorganizer',
  'listEventCandidates',
  'addEventCandidate',
  'withdrawEventCandidate',
  'voteEventCandidate',
  'listEventCandidateVotes',
  'confirmEventCandidate',
  'listBlocks',
  'listMutes',
  'listFollowRequests',
  'acceptFollowRequest',
  'rejectFollowRequest',
  'listFollowedTags',
  'followTag',
  'unfollowTag',
  'listLists',
  'getListTimeline',
  'listListAccounts',
  'createList',
  'updateList',
  'deleteList',
  'addListAccount',
  'removeListAccount',
  'listAnnouncements',
  'markAnnouncementRead',
  'listKeywordFilters',
  'createKeywordFilter',
  'updateKeywordFilter',
  'deleteKeywordFilter',
  'listDrafts',
  'createDraft',
  'updateDraft',
  'deleteDraft',
  'scheduleDraft',
  'unscheduleDraft',
  'publishDraft',
  'getStatusHistory',
  'translateStatus',
  'pinStatus',
  'unpinStatus',
  'muteStatusThread',
  'unmuteStatusThread',
  'reactToStatus',
  'unreactToStatus',
  'listStatusReactions',
  'listStatusQuotes',
  'getPreferences',
  'updatePreferences',
  'getNotificationSettings',
  'updateNotificationSettings',
  'listNotificationRequests',
  'acceptNotificationRequest',
  'dismissNotificationRequest',
  'dismissNotification',
  'dismissNotifications',
  'updateNotificationMarker',
  'listOwnReports',
  'listInteractionRequests',
  'acceptInteractionRequest',
  'rejectInteractionRequest',
  'createArticle',
  'editArticle',
  'previewArticle',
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

// Members that the document requires of an answer and servers of an earlier release leave out. The clients read an answer
// without them as one that says nothing about them.
const later = { PushSubscription: ['notifications_read'] };

/** Makes the members `names` of each schema optional. One that the document does not require fails, to be removed here. */
export function optionalMembers(document, names = later) {
  const schemas = { ...document.components.schemas };
  for (const [schema, members] of Object.entries(names)) {
    const required = schemas[schema]?.required ?? [];
    const unknown = members.filter((name) => !required.includes(name));
    if (unknown.length) throw new Error(`Not required of ${schema}: ${unknown.join(', ')}`);
    schemas[schema] = { ...schemas[schema], required: required.filter((name) => !members.includes(name)) };
  }
  return { ...document, components: { ...document.components, schemas } };
}

/** Gives each enum the value that a client reads one it does not know as. The Android generator adds its own. */
export function openEnums(value) {
  if (!value || typeof value !== 'object') return value;
  if (Array.isArray(value)) return value.map(openEnums);
  const opened = Object.fromEntries(Object.entries(value).map(([key, child]) => [key, openEnums(child)]));
  if (value.type === 'string' && Array.isArray(value.enum)) opened.enum = [...value.enum, 'UNRECOGNIZED'];
  return opened;
}

if (import.meta.main) {
  const source = Bun.YAML.parse(await Bun.file(new URL('../../shared/api/openapi.yaml', import.meta.url)).text());
  const document = optionalMembers(scopedDocument(source));
  process.stdout.write(JSON.stringify(process.argv.includes('--open-enums') ? openEnums(document) : document));
}
