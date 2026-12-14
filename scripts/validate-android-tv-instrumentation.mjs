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
    'remoteSelectsSpeedWithoutRestartingPlayback',
    'remoteSwitchesVideoHeightAndReturnsToAdaptiveWithoutResettingPlayback',
  ]],
  ['com.everyonesoftware.yourtube.TvVideoFeedsTest', [
    'privateFeedsReadOnePagePreserveRowsAndReturnFocus',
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
  ['com.everyonesoftware.yourtube.TvChannelActionsTest', [
    'remoteChannelEditRequiresConfirmationAndReadbackWithoutReplacingCard',
    'dismissedAdmittedWriteBlocksSameChannelUntilMatchingReadback',
    'secondEditRefreshesCatalogReplacedWhileItsDialogWasOpen',
    'lateOlderCatalogDoesNotRollBackTheNewerEdit',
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

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  let count = null;
  try {
    count = validateTvInstrumentation(readFileSync(0, 'utf8'));
  } catch {
    // Leave I/O errors redacted as well; the caller reports a fixed diagnostic.
  }
  if (count === null) process.exitCode = 1;
  else console.log(`Android TV native instrumentation passed: ${count} tests.`);
}
