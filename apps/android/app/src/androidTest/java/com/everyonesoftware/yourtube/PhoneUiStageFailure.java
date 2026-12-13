package com.everyonesoftware.yourtube;

/** Test-only failure header. The phone gate reads only allowlisted stage IDs, never the cause. */
final class PhoneUiStageFailure extends AssertionError {
    PhoneUiStageFailure(String stage, Throwable failure) {
        super(stage);
        initCause(failure);
        // Leave the original frames in the cause without a second frame for the test method.
        setStackTrace(new StackTraceElement[0]);
    }
}
