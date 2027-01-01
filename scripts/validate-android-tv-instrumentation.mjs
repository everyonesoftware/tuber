import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const requiredClasses = [
  'com.everyonesoftware.tuber.tv.TvAccountQrTest',
  'com.everyonesoftware.yourtube.TvAccountsTest',
  'com.everyonesoftware.yourtube.TvRefreshDispatchTest',
];

const requiredMethods = [
  ['com.everyonesoftware.yourtube.TvSearchTest', [
    'publicSearchRetriesTimeoutAndReturnsToTheLaunchingControl',
    'leavingSearchCancelsThePendingRequestAndDoesNotRestoreItsResult',
    'switchingBetweenSameNamedProfilesRetiresSearch',
    'searchResultPlaysNativeMediaAndBackRestoresTheResult',
  ]],
  ['com.everyonesoftware.yourtube.TvHomeTest', [
    'refreshReadsSelectedProfileAndRendersBrowsableShelves',
    'heldHomeDoesNotBlockAccountSwitchOrRenderOnTheNewProfile',
    'homeOnlyLoadsOnCommittedHomeVisits',
  ]],
  ['com.everyonesoftware.yourtube.TvHomePagingTest', [
    'bottomActionRetriesAndAppendsWithoutDuplicateVideosOrCursorLoops',
    'leavingHomeRetiresHeldPageAndCursorBeforeTheNextVisit',
    'switchingAccountRetiresHeldPageAndCursor',
  ]],
  ['com.everyonesoftware.yourtube.TvPlaybackControlsTest', [
    'fullscreenStartsOnTransportAndTimelineEnterTogglesPlayback',
    'remoteSelectsSpeedWithoutRestartingPlayback',
    'remoteSwitchesVideoHeightAndReturnsToAdaptiveWithoutResettingPlayback',
  ]],
  ['com.everyonesoftware.yourtube.TvSeekPreviewTest', [
    'paintsTimestampFallbackAndOnlyTheLatestFrame',
  ]],
  ['com.everyonesoftware.yourtube.TvStoryboardProviderTest', [
    'downloadsOnlyTheRequestedSheetWithNoCredentials',
  ]],
  ['com.everyonesoftware.yourtube.TvVideoFeedsTest', [
    'privateFeedsReadOnePagePreserveRowsAndReturnFocus',
    'libraryOpensSelectedPlaylistAndBackRestoresItsIndexEntry',
  ]],
  ['com.everyonesoftware.yourtube.TvPlaybackResumeTest', [
    'restoresManualQualityOnSameActivityWithNewPlayer',
    'restoresSpeedAndFallsBackToAutoWhenManualHeightDisappears',
  ]],
  ['com.everyonesoftware.yourtube.TvAccountOwnershipTest', [
    'sameNamedProfileCommitRetiresHeldTransportAdmission',
    'switchingAwayAndBackCannotReviveHeldAdmission',
    'profileCommitDropsAlreadyAdmittedLateReply',
  ]],
  ['com.everyonesoftware.yourtube.TvFeedPrivacyTest', [
    'failedForegroundRestoreHidesHistoryAndOffersRetry',
    'delayedDialogCommitCannotEnableHistoryUntilForegroundRestore',
    'reconnectIsNotPresentedAsTransientHistoryRefresh',
  ]],
  ['com.everyonesoftware.yourtube.TvPlaybackCaptionsTest', [
    'remoteLoadsAndRendersCaptionsThenOffCancelsPendingTrack',
  ]],
  ['com.everyonesoftware.yourtube.TvHistoryPagingTest', [
    'remotePagingRetriesAndPreservesCardsUntilSuccessfulRefresh',
    'leavingHistoryRetiresAHeldContinuationBeforeReentry',
  ]],
  ['com.everyonesoftware.yourtube.TvHistorySearchTest', [
    'localSearchUsesRemoteKeyboardAndKeepsResultFocusWithoutPaging',
    'searchIsClearedAfterAccountCheckFailureOrProfileSwitch',
  ]],
  ['com.everyonesoftware.yourtube.TvPlaybackChaptersTest', [
    'remoteChapterSelectionPreservesPlayerAndPlayState',
    'noChapterControlForMissingOrInvalidCreatorChapters',
  ]],
  ['com.everyonesoftware.yourtube.TvPlaybackInformationTest', [
    'remoteScrollsDescriptionAndBackPreservesPlayback',
    'remoteCanReachInformationWithEitherOrNeitherOptionalControl',
    'informationDoesNotReplaceFailureRecovery',
  ]],
  ['com.everyonesoftware.yourtube.TvPlaybackCopyLinkTest', [
    'remoteCopiesOnlyOnCenterAndReturnsToVideoInformation',
  ]],
  ['com.everyonesoftware.yourtube.TvStartupDiagnosticsTest', [
    'remoteChecklistTracksHeldFailureAndFreshNativeRetry',
  ]],
  ['com.everyonesoftware.yourtube.TvSubscriptionFiltersTest', [
    'remoteFiltersKeepIndependentPagesAndPlayerReturn',
  ]],
  ['com.everyonesoftware.yourtube.TvCrossVisitResumeTest', [
    'cardFallbackCompletionAndSwitchBackRespectSelectionEpoch',
  ]],

  ['com.everyonesoftware.yourtube.TvPlaybackPlaylistTest', [
    'remotePickerKeepsUnknownAndNeverReplaysAmbiguousEdits',
    'creationDefaultsPrivateAndOnlyClaimsSuccessForVerifiedNewId',
    'delayedCreationNeedsExactIdMembershipAndVisibility',
    'creationEvidenceSurvivesDismissalDuringReadback',
  ]],
  ['com.everyonesoftware.yourtube.TvNativeHistoryTest', [
    'confirmedNativePlaybackReportsTailAndBackDetaches',
    'nativeSeekSeparatesWatchedRanges',
    'backFinishesWhileTailReplyIsHeld',
    'optedOutPlaybackAdvancesAndTeardownSendsNothing',
    'accountRetirementDuringHeldLookupPreventsStartAndBackDetaches',
    'advancingClockAndUnrelatedDiscontinuitiesDoNotConfirmMissingSeek',
    'rapidSeeksWithNativePlaybackThreadHeldOnlyReportTheFinalLanding',
    'backCancelsStartWhenHeldLookupReturnsInsideCloseBudget',
    'backDoesNotDrainProgressFromAStartAcknowledgedAfterClose',
    'pauseCheckpointsWithoutClosingTheNativePlayer',
    'backgroundCheckpointsAndSameActivityContinuesTheAcknowledgedReport',
    'offThenOnDuringHeldLookupCannotReviveOldConsent',
  ]],
];

// Return only the test count, never raw instrumentation output or assertion values.
export function validateTvInstrumentation(transcript) {
  let current = '', method = '', passed = 0, summaries = 0, endings = 0, expected = 0;
  const classes = new Set(), methods = new Map();
  for (const rawLine of transcript.split('\n')) {
    const line = rawLine.replace(/\r+$/, '');
    if (line.startsWith('INSTRUMENTATION_STATUS: class=')) current = line.slice(line.indexOf('=') + 1);
    else if (line.startsWith('INSTRUMENTATION_STATUS: test=')) method = line.slice(line.indexOf('=') + 1);
    else if (line.startsWith('INSTRUMENTATION_STATUS_CODE: ')) {
      if (line === 'INSTRUMENTATION_STATUS_CODE: 0') {
        passed++;
        classes.add(current);
        if (!methods.has(current)) methods.set(current, new Map());
        const counts = methods.get(current);
        counts.set(method, (counts.get(method) ?? 0) + 1);
      } else if (line !== 'INSTRUMENTATION_STATUS_CODE: 1') return null;
      current = method = '';
    } else if (/^OK \([1-9][0-9]* tests?\)$/.test(line)) {
      summaries++;
      expected = Number.parseInt(line.slice(4), 10);
    } else if (/^(FAILURES!!!|INSTRUMENTATION_FAILED:|(INSTRUMENTATION_RESULT: )?shortMsg=)/.test(line)) {
      return null;
    } else if (line.startsWith('INSTRUMENTATION_CODE: ')) {
      endings++;
      if (line !== 'INSTRUMENTATION_CODE: -1') return null;
    }
  }
  if (summaries !== 1 || endings !== 1 || passed !== expected ||
      requiredClasses.some(cls => !classes.has(cls)) ||
      requiredMethods.some(([cls, names]) => names.some(name => methods.get(cls)?.get(name) !== 1))) return null;
  return passed;
}

// This is diagnostic only: it cannot make a rejected transcript pass the gate. Besides the test's
// name it repeats only line numbers inside that test's own source, never messages or values.
function describeFailure(transcript) {
  const failures = new Map();
  const fixtures = new Map();
  function declaredFixture(cls) {
    if (!fixtures.has(cls)) {
      const parts = /^(com\.everyonesoftware\.(?:tuber\.tv|yourtube))\.([A-Za-z][A-Za-z0-9]{0,79}Test)$/.exec(cls ?? '');
      if (!parts) return null;
      const [, pkg, name] = parts;
      const methods = new Set();
      let lines = 0;
      try {
        const source = readFileSync(new URL(`../apps/android-tv/src/androidTest/java/${pkg.replaceAll('.', '/')}/${name}.java`, import.meta.url), 'utf8');
        for (const [, method] of source.matchAll(/^[ \t]*@Test\s+public\s+void\s+([A-Za-z][A-Za-z0-9_]{0,119})\s*\(/gm)) methods.add(method);
        lines = source.split('\n').length;
      } catch { /* Without the trusted fixture source, report no selector. */ }
      fixtures.set(cls, {methods, lines});
    }
    return fixtures.get(cls);
  }
  let fields = [], frames = [], active = null;
  for (const rawLine of transcript.split('\n')) {
    const line = rawLine.replace(/\r+$/, '');
    if (line.startsWith('INSTRUMENTATION_STATUS: class=')) fields.push(['cls', line.slice(line.indexOf('=') + 1)]);
    else if (line.startsWith('INSTRUMENTATION_STATUS: test=')) fields.push(['method', line.slice(line.indexOf('=') + 1)]);
    const frame = /^\s*at ([A-Za-z0-9_.$]+)\(([A-Za-z0-9]+)\.java:([1-9][0-9]{0,4})\)$/.exec(line);
    if (frame) frames.push(frame.slice(1));
    if (/^INSTRUMENTATION_(STATUS_CODE|RESULT|CODE): /.test(line)) {
      const {cls, method} = Object.fromEntries(fields);
      const matching = active && fields.length === 2 && cls === active.cls && method === active.method;
      if (/^INSTRUMENTATION_STATUS_CODE: -[1-4]$/.test(line) && matching && failures.size < 20) {
        const name = cls.slice(cls.lastIndexOf('.') + 1), {lines} = declaredFixture(cls);
        const own = frames.filter(([symbol, file, number]) => file === name && Number(number) <= lines &&
          (symbol.startsWith(`${cls}.`) || symbol.startsWith(`${cls}$`)));
        failures.set(`Android TV fixture failed: ${cls}#${method}`,
          new Set(own.slice(0, 20).map(([, , number]) => `  at ${name}.java:${number}`)));
      }
      const declaredTest = line === 'INSTRUMENTATION_STATUS_CODE: 1' && fields.length === 2 ? declaredFixture(cls) : null;
      active = declaredTest?.methods.has(method) ? {cls, method} : null;
      fields = [];
      frames = [];
    }
  }
  return failures.size ? [...failures].flatMap(([header, own]) => [header, ...own])
    : ['Android TV fixture failure could not be matched to a test.'];
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  let count = null, transcript = '';
  try {
    transcript = readFileSync(0, 'utf8');
    count = validateTvInstrumentation(transcript);
  } catch {
    // Leave I/O errors redacted as well; the caller reports a fixed diagnostic.
  }
  if (count === null) {
    for (const diagnostic of describeFailure(transcript)) console.error(diagnostic);
    process.exitCode = 1;
  }
  else console.log(`Android TV native instrumentation passed: ${count} tests.`);
}
