package com.widen.util.td;

import java.lang.management.ThreadInfo;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Takes a thread dump every {@link #INTERVAL_MILLIS} milliseconds and counts the stacks and top frames of the threads
 * its {@link ProfileMode} counts. A stack is keyed root first, as {@code Class.method} frames joined with {@code ;},
 * cut to its innermost {@link #MAX_FRAMES} frames. Not thread-safe; one instance samples one window.
 */
final class StackSampler
{
    static final long INTERVAL_MILLIS = 20;
    static final int MAX_FRAMES = 12;
    private static final long INTERVAL_NANOS = Duration.ofMillis(INTERVAL_MILLIS).toNanos();

    private final ProfileMode mode;
    private final IdleRule idleRule;
    private final boolean allFrames;
    private final Map<String, Long> stacks = new HashMap<>();
    private final Map<String, Long> selfMethods = new HashMap<>();
    private int ticks;
    private long samples;
    private long elapsedNanos;

    /**
     * @param allFrames whether stacks keep every frame instead of the frames {@link StackFilter#kept} keeps
     */
    StackSampler(ProfileMode mode, IdleRule idleRule, boolean allFrames) {
        this.mode = mode;
        this.idleRule = idleRule;
        this.allFrames = allFrames;
    }

    /**
     * Samples until {@code window} has elapsed, taking each tick after a pause and cutting the last pause to end at the
     * window. The calling thread is never counted.
     *
     * @throws InterruptedException when interrupted, after keeping the ticks already taken
     */
    void sample(JvmSources jvm, Duration window) throws InterruptedException {
        long start = jvm.nanoTime();
        long windowNanos = window.toNanos();
        long self = Thread.currentThread().getId();
        try {
            long elapsed = 0;
            while (elapsed < windowNanos) {
                jvm.pause(Duration.ofNanos(Math.min(INTERVAL_NANOS, windowNanos - elapsed)));
                tick(jvm.threads().dumpAllThreads(false, false), self);
                elapsed = jvm.nanoTime() - start;
            }
        }
        finally {
            elapsedNanos = jvm.nanoTime() - start;
        }
    }

    private void tick(ThreadInfo[] threads, long self) {
        ticks++;
        for (ThreadInfo thread : threads) {
            Thread.State state = thread.getThreadState();
            StackTraceElement[] stack = thread.getStackTrace();
            if (thread.getThreadId() == self || idleRule.idle(state, stack)
                    || (mode == ProfileMode.CPU && state != Thread.State.RUNNABLE)) {
                continue;
            }
            samples++;
            List<StackTraceElement> frames = allFrames ? Arrays.asList(stack) : StackFilter.kept(stack);
            stacks.merge(stackKey(frames), 1L, Long::sum);
            selfMethods.merge(frameKey(frames.get(0)), 1L, Long::sum);
        }
    }

    private static String stackKey(List<StackTraceElement> frames) {
        int shown = Math.min(frames.size(), MAX_FRAMES);
        StringBuilder key = new StringBuilder();
        if (shown < frames.size()) {
            key.append("...;");
        }
        for (int i = shown - 1; i >= 0; i--) {
            key.append(frameKey(frames.get(i)));
            if (i > 0) {
                key.append(';');
            }
        }
        return key.toString();
    }

    private static String frameKey(StackTraceElement frame) {
        return frame.getClassName() + "." + frame.getMethodName();
    }

    ProfileMode mode() {
        return mode;
    }

    int ticks() {
        return ticks;
    }

    /** The thread samples counted, across every tick. */
    long samples() {
        return samples;
    }

    /** The time from the start of sampling to its end, by the JVM's clock. */
    long elapsedNanos() {
        return elapsedNanos;
    }

    /** The number of samples of each stack. */
    Map<String, Long> stacks() {
        return Collections.unmodifiableMap(stacks);
    }

    /** The number of samples whose top frame is each method. */
    Map<String, Long> selfMethods() {
        return Collections.unmodifiableMap(selfMethods);
    }
}
