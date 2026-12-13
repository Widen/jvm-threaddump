package com.widen.util.td;

import java.lang.management.ThreadInfo;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.widen.util.td.FakeThreads.frame;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

public class TestStackSampler
{
    private static final Duration ONE_SECOND = Duration.ofSeconds(1);

    @ParameterizedTest
    @CsvSource({"CPU, 50", "WALL, 150"})
    void countsThreadsByMode(ProfileMode mode, long expectedSamples) throws InterruptedException {
        FakeJvm jvm = new FakeJvm();
        jvm.addThread("worker", 101, Thread.State.RUNNABLE, frame("com.example.Dao", "find"));
        jvm.addThread("waiter", 102, Thread.State.WAITING,
                frame("java.lang.Object", "wait"), frame("com.example.Queue", "take"));
        jvm.addThread("selector", 103, Thread.State.RUNNABLE,
                frame("sun.nio.ch.EPoll", "wait"), frame("com.example.Server", "loop"));
        jvm.addThread("pool", 104, Thread.State.WAITING,
                frame("sun.misc.Unsafe", "park"), frame("java.lang.Thread", "run"));
        jvm.addThread("blocked", 105, Thread.State.BLOCKED, frame("com.example.Cache", "get"));

        StackSampler sampler = sample(jvm, mode, false, ONE_SECOND);

        assertThat(sampler.ticks()).isEqualTo(50);
        assertThat(sampler.samples()).isEqualTo(expectedSamples);
    }

    @Test
    void leavesOutTheSamplingThread() throws InterruptedException {
        FakeJvm jvm = new FakeJvm();
        jvm.addThread("sampler", Thread.currentThread().getId(), Thread.State.RUNNABLE,
                frame("com.example.Profiler", "run"));

        StackSampler sampler = sample(jvm, ProfileMode.CPU, false, ONE_SECOND);

        assertThat(sampler.samples()).isZero();
        assertThat(sampler.stacks()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "false, com.example.Api.get;com.example.Dao.find",
            "true, com.example.Api.get;java.lang.reflect.Method.invoke;com.example.Dao.find"})
    void keysStacksRootFirstWithoutLineNumbers(boolean allFrames, String expectedStack)
            throws InterruptedException {
        FakeJvm jvm = new FakeJvm();
        jvm.addThread("worker", 101, Thread.State.RUNNABLE,
                new StackTraceElement("com.example.Dao", "find", "Dao.java", 10),
                frame("java.lang.reflect.Method", "invoke"),
                frame("com.example.Api", "get"));

        StackSampler sampler = sample(jvm, ProfileMode.CPU, allFrames, ONE_SECOND);

        assertThat(sampler.stacks()).isEqualTo(singletonMap(expectedStack, 50L));
        assertThat(sampler.selfMethods()).isEqualTo(singletonMap("com.example.Dao.find", 50L));
    }

    @Test
    void capsAStackAtItsInnermostTwelveFrames() throws InterruptedException {
        FakeJvm jvm = new FakeJvm();
        jvm.addThread("a", 101, Thread.State.RUNNABLE, deepStack("com.example.RootA"));
        jvm.addThread("b", 102, Thread.State.RUNNABLE, deepStack("com.example.RootB"));

        StackSampler sampler = sample(jvm, ProfileMode.CPU, false, ONE_SECOND);

        assertThat(sampler.stacks()).isEqualTo(singletonMap(
                "...;com.example.F11.m;com.example.F10.m;com.example.F9.m;com.example.F8.m;com.example.F7.m;"
                        + "com.example.F6.m;com.example.F5.m;com.example.F4.m;com.example.F3.m;com.example.F2.m;"
                        + "com.example.F1.m;com.example.F0.m",
                100L));
    }

    @Test
    void countsTheStackOfEachTick() throws InterruptedException {
        FakeJvm jvm = new FakeJvm();
        ThreadInfo info = jvm.addThread("worker", 101, Thread.State.RUNNABLE, frame("com.example.A", "run"));
        jvm.onPause = () -> {
            if (jvm.pauses == 10) {
                when(info.getStackTrace()).thenReturn(new StackTraceElement[] {frame("com.example.B", "run")});
            }
        };

        StackSampler sampler = sample(jvm, ProfileMode.CPU, false, ONE_SECOND);

        Map<String, Long> expected = new HashMap<>();
        expected.put("com.example.A.run", 9L);
        expected.put("com.example.B.run", 41L);
        assertThat(sampler.stacks()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"1000, 50, 50", "50, 3, 3"})
    void ticksOncePerIntervalUntilTheWindowEnds(long windowMillis, int expectedTicks, int expectedPauses)
            throws InterruptedException {
        FakeJvm jvm = new FakeJvm();

        StackSampler sampler = sample(jvm, ProfileMode.WALL, false, Duration.ofMillis(windowMillis));

        assertThat(sampler.ticks()).isEqualTo(expectedTicks);
        assertThat(jvm.pauses).isEqualTo(expectedPauses);
        assertThat(sampler.elapsedNanos()).isEqualTo(Duration.ofMillis(windowMillis).toNanos());
    }

    @Test
    void keepsTheTicksTakenBeforeAnInterrupt() {
        FakeJvm jvm = new FakeJvm();
        jvm.interruptAtPause = 4;
        StackSampler sampler = new StackSampler(ProfileMode.CPU, new IdleRule(emptyList()), false);

        assertThatThrownBy(() -> sampler.sample(jvm, ONE_SECOND)).isInstanceOf(InterruptedException.class);
        assertThat(sampler.ticks()).isEqualTo(3);
        assertThat(sampler.elapsedNanos()).isEqualTo(Duration.ofMillis(80).toNanos());
    }

    private static StackSampler sample(FakeJvm jvm, ProfileMode mode, boolean allFrames, Duration window)
            throws InterruptedException {
        StackSampler sampler = new StackSampler(mode, new IdleRule(emptyList()), allFrames);
        sampler.sample(jvm, window);
        return sampler;
    }

    /** {@code com.example.F0.m} through {@code com.example.F12.m}, innermost first, over a root frame. */
    private static StackTraceElement[] deepStack(String rootClass) {
        StackTraceElement[] stack = new StackTraceElement[14];
        for (int i = 0; i < 13; i++) {
            stack[i] = frame("com.example.F" + i, "m");
        }
        stack[13] = frame(rootClass, "m");
        return stack;
    }
}
