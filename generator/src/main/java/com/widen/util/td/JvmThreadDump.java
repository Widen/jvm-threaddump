package com.widen.util.td;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Generates a plain-text report of the running JVM: a summary of problems found, host and runtime
 * details, memory, garbage collectors, deadlocked threads, and a stack trace for every live thread.
 *
 * <p>An instance is immutable and safe to share between threads. Each call to {@link #generate()}
 * reads the JVM again.
 */
public final class JvmThreadDump
{

    private final JvmSources jvm;
    private final List<String> mainArguments;
    private final Map<String, ?> customValues;
    private final Duration sampleWindow;
    private final boolean allFrames;
    private final List<String> idleLibraryPrefixes;
    private final ThreadGrouping threadGrouping;
    private final List<Check> checks;

    private JvmThreadDump(JvmSources jvm, List<String> mainArguments, Map<String, ?> customValues,
            Duration sampleWindow, boolean allFrames, List<String> idleLibraryPrefixes,
            ThreadGrouping threadGrouping) {
        this.jvm = jvm;
        this.mainArguments = mainArguments;
        this.customValues = customValues;
        this.sampleWindow = sampleWindow;
        this.allFrames = allFrames;
        this.idleLibraryPrefixes = idleLibraryPrefixes;
        this.threadGrouping = threadGrouping;
        this.checks = Checks.all(idleLibraryPrefixes);
    }

    /**
     * Returns a dump with no main arguments and no custom values.
     */
    public static JvmThreadDump create() {
        return builder().build();
    }

    /**
     * Returns a builder with no main arguments and no custom values.
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Returns a builder holding this dump's settings, to make a changed copy.
     */
    public Builder toBuilder() {
        return new Builder()
                .jvmSources(jvm)
                .mainArguments(mainArguments)
                .customValues(customValues)
                .sampleWindow(sampleWindow)
                .allFrames(allFrames)
                .idleLibraryPrefixes(idleLibraryPrefixes)
                .threadGrouping(threadGrouping);
    }

    Duration sampleWindow() {
        return sampleWindow;
    }

    boolean allFrames() {
        return allFrames;
    }

    ThreadGrouping threadGrouping() {
        return threadGrouping;
    }

    /**
     * Reads the JVM and returns the report. The call blocks for the sample window, one second by default, to measure
     * what the threads and collectors do meanwhile. An interrupt during the window ends the wait, leaves the thread's
     * interrupt flag set, and produces a dump that is not sampled: no window rates, no Hot Threads, and no CPU load.
     */
    public String generate() {
        JvmSnapshot snapshot = JvmSnapshot.read(jvm, sampleWindow);
        Findings findings = Findings.run(snapshot, checks);
        List<Line> lines = new ArrayList<>();
        lines.addAll(new FindingsSection(findings, snapshot).lines());
        lines.addAll(new JvmInfoSection(jvm, snapshot, findings, mainArguments, customValues).lines());
        lines.addAll(new MemorySection(jvm, snapshot, findings).lines());
        lines.addAll(new GcSection(snapshot, findings).lines());
        lines.addAll(new DeadlockSection(snapshot).lines());
        lines.addAll(new ThreadSection(snapshot, findings, allFrames, threadGrouping).lines());
        return Line.render(lines);
    }

    /**
     * Samples every thread's stack every 20 ms during the sample window and returns a short ranked profile: a header,
     * one line per finding, the 20 most sampled stacks, and the 15 most sampled top frames. A stack prints root first
     * as {@code Class.method} frames, at most its innermost 12, filtered as the dump filters them unless
     * {@link Builder#allFrames(boolean)} is set. The profile leaves out the system properties, main arguments, custom
     * values, host details, and thread list that {@link #generate()} prints.
     *
     * <p>The call blocks for the sample window. An interrupt during the window ends sampling early, leaves the
     * thread's interrupt flag set, and returns the samples taken with a header that ends in {@code interrupted}. A
     * thread that is already interrupted skips the window and gets a profile with no samples, also marked
     * {@code interrupted}.
     *
     * @throws NullPointerException if the mode is null
     * @throws IllegalStateException if the sample window is zero, which leaves no time to sample
     */
    public String profile(ProfileMode mode) {
        Objects.requireNonNull(mode, "mode");
        if (sampleWindow.isZero()) {
            throw new IllegalStateException("profile needs a sample window above zero");
        }
        StackSampler sampler = new StackSampler(mode, new IdleRule(idleLibraryPrefixes), allFrames);
        JvmSnapshot snapshot = JvmSnapshot.read(jvm, sampleWindow, window -> sampler.sample(jvm, window));
        Findings findings = Findings.run(snapshot, checks);
        return ProfileReport.render(sampler, findings, Thread.currentThread().isInterrupted());
    }

    /**
     * Configures a {@link JvmThreadDump}. A builder is not thread-safe.
     */
    public static final class Builder
    {

        private JvmSources jvm = JvmSources.platform();
        private List<String> mainArguments = Collections.emptyList();
        private Map<String, ?> customValues = Collections.emptyMap();
        private Duration sampleWindow = Duration.ofSeconds(1);
        private boolean allFrames;
        private List<String> idleLibraryPrefixes = Collections.emptyList();
        private ThreadGrouping threadGrouping = ThreadGrouping.SAME_STACK;

        private Builder() {
        }

        /**
         * Sets the program arguments to print, such as the {@code args} of {@code main}.
         *
         * @throws NullPointerException if the list is null
         */
        public Builder mainArguments(List<String> mainArguments) {
            this.mainArguments = Objects.requireNonNull(mainArguments, "mainArguments");
            return this;
        }

        /**
         * Sets extra values to print, one titled line each, in the map's iteration order. Each
         * {@link JvmThreadDump#generate()} formats a value with {@link String#valueOf(Object)}, so a null
         * value prints {@code null}.
         *
         * @throws NullPointerException if the map is null
         */
        public Builder customValues(Map<String, ?> customValues) {
            this.customValues = Objects.requireNonNull(customValues, "customValues");
            return this;
        }

        /**
         * Sets how long {@link JvmThreadDump#generate()} waits between its two readings of CPU time, allocation, and
         * garbage collection, and how long {@link JvmThreadDump#profile(ProfileMode)} samples. Zero skips the wait and
         * the figures that depend on it, and makes {@code profile} throw. The default is one second.
         *
         * @throws NullPointerException if the window is null
         * @throws IllegalArgumentException if the window is negative
         */
        public Builder sampleWindow(Duration sampleWindow) {
            Objects.requireNonNull(sampleWindow, "sampleWindow");
            if (sampleWindow.isNegative()) {
                throw new IllegalArgumentException("sampleWindow must not be negative: " + sampleWindow);
            }
            this.sampleWindow = sampleWindow;
            return this;
        }

        /**
         * Sets whether every stack frame prints. By default the dump hides reflection, generated proxy, Tapestry,
         * servlet container, executor and lock plumbing, Netty thread wrapper, and accessor frames, calls that repeat
         * the frame above, and the middle of client library calls, and prints how many it hid; the top frame of each
         * stack always prints.
         */
        public Builder allFrames(boolean allFrames) {
            this.allFrames = allFrames;
            return this;
        }

        /**
         * Sets package prefixes of server and pool libraries, such as {@code org.quartz.}, that the Stack Pile-up
         * check and {@link JvmThreadDump#profile(ProfileMode)} treat like the ones they already know: a waiting thread
         * whose stack holds only frames of the JDK and of these libraries is idle, and both leave it out. A prefix
         * matches every class whose name starts with it, so end it with a dot. The default is an empty list.
         *
         * @throws NullPointerException if the list is null
         */
        public Builder idleLibraryPrefixes(List<String> idleLibraryPrefixes) {
            this.idleLibraryPrefixes = Objects.requireNonNull(idleLibraryPrefixes, "idleLibraryPrefixes");
            return this;
        }

        /**
         * Sets how the thread list prints threads whose stacks are equal. The default is
         * {@link ThreadGrouping#SAME_STACK}.
         *
         * @throws NullPointerException if the grouping is null
         */
        public Builder threadGrouping(ThreadGrouping threadGrouping) {
            this.threadGrouping = Objects.requireNonNull(threadGrouping, "threadGrouping");
            return this;
        }

        Builder jvmSources(JvmSources jvm) {
            this.jvm = Objects.requireNonNull(jvm, "jvm");
            return this;
        }

        /**
         * Copies the main arguments, custom values, and idle library prefixes, so later changes to the caller's
         * collections do not affect the dump.
         */
        public JvmThreadDump build() {
            return new JvmThreadDump(
                    jvm,
                    Collections.unmodifiableList(new ArrayList<>(mainArguments)),
                    Collections.unmodifiableMap(new LinkedHashMap<>(customValues)),
                    sampleWindow,
                    allFrames,
                    Collections.unmodifiableList(new ArrayList<>(idleLibraryPrefixes)),
                    threadGrouping);
        }

    }

}
