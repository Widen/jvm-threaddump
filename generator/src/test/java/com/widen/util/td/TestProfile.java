package com.widen.util.td;

import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static com.widen.util.td.FakeJvm.MB;
import static com.widen.util.td.FakeThreads.frame;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestProfile
{
    @Test
    void rendersTheHeaderStacksAndSelfMethods() {
        FakeJvm jvm = new FakeJvm();
        jvm.addThread("dao", 101, Thread.State.RUNNABLE,
                frame("com.example.Dao", "find"), frame("com.example.Api", "get"));
        jvm.addThread("cache", 102, Thread.State.RUNNABLE,
                frame("com.example.Cache", "get"), frame("com.example.Api", "get"));

        assertThat(profile(jvm, ProfileMode.CPU)).isEqualTo(text(
                "profile: cpu window=1.0s interval=20ms ticks=50 samples=100",
                "findings: none",
                "",
                "stacks: top 2 of 2, root first, percent of samples",
                "50.0% com.example.Api.get;com.example.Cache.get",
                "50.0% com.example.Api.get;com.example.Dao.find",
                "",
                "self: top 2 of 2, percent of samples",
                "50.0% com.example.Cache.get",
                "50.0% com.example.Dao.find"));
    }

    @Test
    void printsOneLinePerFinding() {
        FakeJvm jvm = new FakeJvm();
        jvm.addPool("G1 Old Gen", MemoryType.HEAP, usage(3880, 4000), usage(3840, 4000));

        assertThat(lines(profile(jvm, ProfileMode.CPU)).get(1))
                .isEqualTo("finding: Heap Full: G1 Old Gen holds 97% of its max, 96% after its last collection");
    }

    @Test
    void listsTheTopTwentyStacksAndFifteenMethods() {
        FakeJvm jvm = new FakeJvm();
        for (int i = 0; i < 25; i++) {
            jvm.addThread("t" + i, 101 + i, Thread.State.RUNNABLE, frame(String.format("com.example.T%02d", i), "m"));
        }

        List<String> stacks = new ArrayList<>();
        stacks.add("stacks: top 20 of 25, root first, percent of samples");
        for (int i = 0; i < 20; i++) {
            stacks.add(String.format("4.0%% com.example.T%02d.m", i));
        }
        List<String> self = new ArrayList<>();
        self.add("self: top 15 of 25, percent of samples");
        for (int i = 0; i < 15; i++) {
            self.add(String.format("4.0%% com.example.T%02d.m", i));
        }
        String profile = profile(jvm, ProfileMode.CPU);
        assertThat(profile).contains(text(stacks.toArray(new String[0])) + System.lineSeparator());
        assertThat(profile).endsWith(text(self.toArray(new String[0])));
    }

    @Test
    void rendersAnEmptyProfile() {
        FakeJvm jvm = new FakeJvm();
        jvm.addThread("pool", 101, Thread.State.WAITING,
                frame("sun.misc.Unsafe", "park"), frame("java.lang.Thread", "run"));

        String profile = profile(jvm, ProfileMode.WALL);

        assertThat(lines(profile).get(0)).contains("samples=0");
        assertThat(lines(profile)).contains(
                "stacks: top 0 of 0, root first, percent of samples", "self: top 0 of 0, percent of samples");
        assertThat(lines(profile)).noneMatch(line -> !line.isEmpty() && Character.isDigit(line.charAt(0)));
    }

    @Test
    void marksAnInterruptedProfile() {
        FakeJvm jvm = new FakeJvm();
        jvm.addThread("worker", 101, Thread.State.RUNNABLE, frame("com.example.A", "run"));
        jvm.interruptAtPause = 4;

        try {
            assertThat(lines(profile(jvm, ProfileMode.CPU)).get(0))
                    .isEqualTo("profile: cpu window=0.1s interval=20ms ticks=3 samples=3 interrupted");
        }
        finally {
            Thread.interrupted();
        }
    }

    @Test
    void returnsAnEmptyProfileForAThreadThatIsAlreadyInterrupted() {
        FakeJvm jvm = new FakeJvm();
        jvm.addThread("worker", 101, Thread.State.RUNNABLE, frame("com.example.A", "run"));

        Thread.currentThread().interrupt();
        try {
            assertThat(lines(profile(jvm, ProfileMode.CPU)).get(0))
                    .isEqualTo("profile: cpu window=0.0s interval=20ms ticks=0 samples=0 interrupted");
            assertThat(jvm.pauses).isZero();
        }
        finally {
            Thread.interrupted();
        }
    }

    @Test
    void rejectsAZeroWindowAndANullMode() {
        FakeJvm jvm = new FakeJvm();

        assertThatThrownBy(() -> JvmThreadDump.builder().jvmSources(jvm).sampleWindow(Duration.ZERO).build()
                .profile(ProfileMode.CPU))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("profile needs a sample window above zero");
        assertThatThrownBy(() -> profile(jvm, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void printsNoThreadListOrSystemProperties() {
        FakeJvm jvm = new FakeJvm();
        jvm.addThread("worker", 101, Thread.State.RUNNABLE, frame("com.example.A", "run"));

        String profile = JvmThreadDump.builder().jvmSources(jvm).customValues(singletonMap("App", "cheese")).build()
                .profile(ProfileMode.WALL);

        assertThat(profile).doesNotContain("cheese", "JVM System Props", "Thread Count");
    }

    private static String profile(FakeJvm jvm, ProfileMode mode) {
        return JvmThreadDump.builder().jvmSources(jvm).build().profile(mode);
    }

    private static String text(String... lines) {
        return String.join(System.lineSeparator(), lines) + System.lineSeparator();
    }

    private static List<String> lines(String text) {
        return Arrays.asList(text.split(System.lineSeparator(), -1));
    }

    private static MemoryUsage usage(long usedMb, long maxMb) {
        return new MemoryUsage(0, usedMb * MB, maxMb * MB, maxMb * MB);
    }
}
