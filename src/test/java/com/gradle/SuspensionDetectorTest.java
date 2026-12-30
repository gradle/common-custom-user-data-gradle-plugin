package com.gradle;

import com.gradle.CustomBuildScanEnhancements.SuspensionDetector;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SuspensionDetectorTest {

    private static final long INTERVAL_MILLIS = 1_000;
    private static final long THRESHOLD_MILLIS = 10_000;

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final SuspensionDetector detector = new SuspensionDetector(now::get, INTERVAL_MILLIS, THRESHOLD_MILLIS);

    @Test
    public void reportsNothingWhenSamplesArriveOnTime() {
        for (int i = 0; i < 60; i++) {
            advanceAndSample(INTERVAL_MILLIS);
        }

        assertEquals(0, detector.getSuspendedMillis());
    }

    @Test
    public void ignoresDelaysBelowThreshold() {
        advanceAndSample(INTERVAL_MILLIS + THRESHOLD_MILLIS - 1);

        assertEquals(0, detector.getSuspendedMillis());
    }

    @Test
    public void countsDelayEqualToThreshold() {
        advanceAndSample(INTERVAL_MILLIS + THRESHOLD_MILLIS);

        assertEquals(THRESHOLD_MILLIS, detector.getSuspendedMillis());
    }

    @Test
    public void countsTimeBeyondTheSampleIntervalAsSuspended() {
        advanceAndSample(INTERVAL_MILLIS);
        advanceAndSample(INTERVAL_MILLIS + 8 * 3_600_000);
        advanceAndSample(INTERVAL_MILLIS);

        assertEquals(8 * 3_600_000, detector.getSuspendedMillis());
    }

    @Test
    public void addsUpSeveralSuspensions() {
        advanceAndSample(INTERVAL_MILLIS + 60_000);
        advanceAndSample(INTERVAL_MILLIS);
        advanceAndSample(INTERVAL_MILLIS + 30_000);

        assertEquals(90_000, detector.getSuspendedMillis());
    }

    @Test
    public void ignoresWallClockSetBackwards() {
        advanceAndSample(-3_600_000);
        advanceAndSample(INTERVAL_MILLIS);

        assertEquals(0, detector.getSuspendedMillis());
    }

    @Test
    public void countsSuspensionBeforeTheFirstSample() {
        advanceAndSample(INTERVAL_MILLIS + 60_000);

        assertEquals(60_000, detector.getSuspendedMillis());
    }

    @Test
    public void countsWallClockSetForwardAsSuspended() {
        advanceAndSample(INTERVAL_MILLIS);
        advanceAndSample(3_600_000);

        assertEquals(3_600_000 - INTERVAL_MILLIS, detector.getSuspendedMillis());
    }

    @Test
    public void countsOneSuspensionOnceWhenSamplesOverlap() throws InterruptedException {
        AtomicReference<Runnable> duringNextRead = new AtomicReference<>(() -> {
        });
        SuspensionDetector detector = new SuspensionDetector(() -> {
            long read = now.get();
            duringNextRead.getAndSet(() -> {
            }).run();
            return read;
        }, INTERVAL_MILLIS, THRESHOLD_MILLIS);
        Thread overlapping = new Thread(detector::sample);
        duringNextRead.set(() -> {
            now.addAndGet(INTERVAL_MILLIS + 60_000);
            overlapping.start();
            awaitBlockedOrTerminated(overlapping);
        });

        now.addAndGet(INTERVAL_MILLIS);
        detector.sample();
        overlapping.join();
        // Without the lock, the first sample moves the last sample time back, so this one counts the suspension again
        now.addAndGet(INTERVAL_MILLIS);
        detector.sample();

        assertEquals(60_000, detector.getSuspendedMillis());
    }

    private static void awaitBlockedOrTerminated(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.getState() != Thread.State.BLOCKED && thread.getState() != Thread.State.TERMINATED) {
            assertTrue(System.nanoTime() < deadline, "The overlapping sample neither blocked nor finished");
            Thread.yield();
        }
    }

    private void advanceAndSample(long millis) {
        now.addAndGet(millis);
        detector.sample();
    }

}
