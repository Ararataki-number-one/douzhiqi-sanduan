package org.fingerprintphone.mvp;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Exercises the real Android timer and audio API in a clean emulator, without login or a VPN. */
public final class SubmitTimingSmoke extends Instrumentation {
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            var scheduledAt = new AtomicLong();
            var signalAt = new AtomicLong();
            var armed = new AtomicBoolean();
            var audible = new AtomicBoolean();
            var signaled = new CountDownLatch(1);
            runOnMainSync(() -> {
                audible.set(SubmitDiagnosticCue.isAudible(getTargetContext()));
                scheduledAt.set(SystemClock.elapsedRealtime());
                armed.set(PersonalLoginTrafficCapture.start(Process.myUid(), -1, -1, () -> {
                    boolean played = SubmitDiagnosticCue.play();
                    signalAt.set(SystemClock.elapsedRealtime());
                    signaled.countDown();
                    return played;
                }));
            });
            if (!armed.get() || !audible.get() || !signaled.await(20, TimeUnit.SECONDS)) {
                throw new AssertionError("The isolated cue could not be armed or delivered");
            }
            waitForIdleSync();
            var active = PersonalLoginTrafficCapture.snapshot();
            long delay = signalAt.get() - scheduledAt.get();
            if (active == null || !active.cuePlayed() || delay < PersonalLoginTrafficCapture.CUE_MILLIS - 300
                    || delay > PersonalLoginTrafficCapture.CUE_MILLIS + 550) {
                throw new AssertionError("Invalid cue timing: " + delay);
            }
            var completed = PersonalLoginTrafficCapture.finish();
            if (completed.running() || !completed.cuePlayed()) throw new AssertionError("The cue result did not persist in memory");
            result.putString("stream", "\nTIMED_CUE_OK at " + delay + " ms\n");
            finish(Activity.RESULT_OK, result);
        } catch (AssertionError | RuntimeException | InterruptedException failure) {
            result.putString("stream", "\nTIMED_CUE_FAILED: " + failure.getMessage() + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
