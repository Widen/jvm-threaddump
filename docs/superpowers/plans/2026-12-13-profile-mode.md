# Profile Mode Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use
> superpowers:subagent-driven-development or superpowers:executing-plans to
> implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for
> tracking.

**Goal:** Add a profile mode that samples thread stacks every 20 ms during the
window and returns a short ranked text profile, reachable as
`JvmThreadDump.profile(ProfileMode)` and `/td?profile=cpu|wall`.

**Architecture:** `JvmSnapshot.read` gains an overload that runs a caller's
action in place of its window pause. `StackSampler` is that action in profile
mode: it calls `dumpAllThreads(false, false)` once per 20 ms tick and counts
filtered, capped stacks and top frames. `ProfileReport` renders the counts with
one line per finding. The idle rule moves out of `StackPileUpCheck` into
`IdleRule` so the check and the sampler share it.

**Tech Stack:** Java 8 target (built with the Java 17 toolchain), Gradle 9,
JUnit 5, AssertJ, Mockito, `javax.servlet` 3.0.1 to 4.x.

**Spec:** `docs/superpowers/specs/2026-12-13-profile-mode-design.md`

**Issue:** <https://github.com/Widen/jvm-threaddump/issues/17>

## Global Constraints

- The generator keeps no runtime dependencies and compiles for Java 8: no
  `List.of`, `String.repeat`, `var`, or other post-8 API in `src/main`.
- Sample interval: 20 ms. Stacks listed: 20. Self methods listed: 15. Frames
  per stack: the innermost 12.
- A frame prints as `Class.method`, with no line number. A stack prints root
  first, joined with `;`. A cut stack starts with `...;`.
- Percentages are of the thread samples counted, with one decimal place, using
  `Locale.US`.
- The profile prints no system properties, main arguments, custom values, host
  details, or thread list.
- Lines end with the platform separator (`%n`), as `Line` renders them.
- Servlet: default window 5 seconds when `profile` is set and `window` is
  absent. 400 bodies: `profile must be cpu or wall` and
  `profile needs a window of 1 to 30 seconds`.
- In tests, give fake threads ids of 100 or more. Gradle's `Test worker` thread
  has id 1, and the sampler leaves out the calling thread by id.
- Never run Spotless.

## Review Focus

- A profile with no counted samples, such as a JVM whose threads are all idle:
  the stacks and self headers read `top 0 of 0` and nothing divides by zero.
  Task 2 tests it.
- An interrupt part way through the window: the profile keeps the ticks it took
  and its header ends with the word `interrupted`. Task 1 and Task 2 test it.
- The calling thread's own stack in the profile, which would put the sampler at
  the top of every CPU profile. Task 1 tests it.
- Stacks that differ only beyond the 12-frame cap count as one stack. Task 1
  tests it.
- `Stack Pile-up` keeps its results after the idle rule moves. The existing
  `TestStackPileUpCheck` covers it and must pass unchanged.

---

### Task 1: Sample stacks during the window

**Files:**

- Create: `generator/src/main/java/com/widen/util/td/ProfileMode.java`
- Create: `generator/src/main/java/com/widen/util/td/IdleRule.java`
- Create: `generator/src/main/java/com/widen/util/td/StackSampler.java`
- Modify: `generator/src/main/java/com/widen/util/td/StackPileUpCheck.java`
- Modify: `generator/src/main/java/com/widen/util/td/JvmSnapshot.java`
- Modify: `generator/src/test/java/com/widen/util/td/FakeJvm.java`
- Test: `generator/src/test/java/com/widen/util/td/TestStackSampler.java`
- Test: `generator/src/test/java/com/widen/util/td/TestJvmSnapshot.java`

**Interfaces:**

- Produces:
  - `public enum ProfileMode { CPU, WALL }` with JavaDoc on the type and each
    constant: `CPU` counts threads that are `RUNNABLE` and not idle; `WALL`
    counts every thread that is not idle.
  - `final class IdleRule`:
    `IdleRule(List<String> idleLibraryPrefixes)` and
    `boolean idle(Thread.State state, StackTraceElement[] stack)`.
  - `JvmSnapshot.WindowAction`, a package-private `@FunctionalInterface` with
    `void during(Duration window) throws InterruptedException`.
  - `static JvmSnapshot read(JvmSources jvm, Duration window, WindowAction
    duringWindow)`. The existing `read(jvm, window)` calls it with `jvm::pause`.
  - `final class StackSampler`:
    - `static final long INTERVAL_MILLIS = 20`, `static final int MAX_FRAMES =
      12`
    - `StackSampler(ProfileMode mode, IdleRule idleRule, boolean allFrames)`
    - `void sample(JvmSources jvm, Duration window) throws
      InterruptedException`
    - `ProfileMode mode()`, `int ticks()`, `long samples()`,
      `long elapsedNanos()`
    - `Map<String, Long> stacks()` and `Map<String, Long> selfMethods()`:
      count by printed key, unmodifiable.
  - `FakeJvm.interruptAtPause` (`int`, 0 for never): the pause with that
    1-based number advances the clock by its duration and throws
    `InterruptedException`.
  - `FakeJvm.onPause` (`Runnable`, a no-op by default): runs at the end of
    every pause that does not throw.

- [ ] **Step 1: Move the idle rule into `IdleRule`**

Move `LIBRARY_PREFIXES`, `NATIVE_WAITS`, and the body of
`StackPileUpCheck.idle` into `IdleRule.idle(state, stack)`, unchanged in
behavior. `StackPileUpCheck` builds one `IdleRule` from its constructor
argument, and its `idle(ThreadSnapshot)` returns
`idleRule.idle(thread.state(), thread.stack())`, so
`TestStackPileUpCheck` keeps calling it. Move the JavaDoc that describes the
rule to `IdleRule.idle`.

- [ ] **Step 2: Run the pile-up tests**

Run:

```sh
mise exec -- ./gradlew :generator:test --tests 'TestStackPileUpCheck' \
  -q --console=plain 2>&1 | tail -40; echo "exit=${PIPESTATUS[0]}"
```

Expected: `exit=0`.

- [ ] **Step 3: Write the failing tests**

In `TestJvmSnapshot`:

```java
@Test
void runsTheWindowActionInPlaceOfThePause() {
    FakeJvm jvm = new FakeJvm();
    List<Duration> windows = new ArrayList<>();

    JvmSnapshot snapshot = JvmSnapshot.read(jvm, Duration.ofSeconds(1),
            window -> {
        windows.add(window);
        jvm.nanoTime += window.toNanos();
    });

    assertThat(windows).containsExactly(Duration.ofSeconds(1));
    assertThat(jvm.pauses).isZero();
    assertThat(snapshot.windowNanos).isEqualTo(1_000_000_000L);
}
```

In a new `TestStackSampler`, with `frame` from `FakeThreads` and a helper
`sample(FakeJvm jvm, ProfileMode mode, boolean allFrames, Duration window)`
that builds `new StackSampler(mode, new IdleRule(emptyList()), allFrames)`,
calls `sample`, and returns the sampler:

- `countsThreadsByMode` (parametrized over `CPU, 50` and `WALL, 150`): add
  - `worker` 101 `RUNNABLE` with `com.example.Dao.find`;
  - `waiter` 102 `WAITING` with `java.lang.Object.wait` over
    `com.example.Queue.take`;
  - `selector` 103 `RUNNABLE` with `sun.nio.ch.EPoll.wait` over
    `com.example.Server.loop`;
  - `pool` 104 `WAITING` with `sun.misc.Unsafe.park` over
    `java.lang.Thread.run`;
  - `blocked` 105 `BLOCKED` with `com.example.Cache.get`.

  Sample 1 second and assert `ticks() == 50` and `samples()` equals the
  expected count.
- `leavesOutTheSamplingThread`: add a `RUNNABLE` thread with id
  `Thread.currentThread().getId()` and an application frame; assert
  `samples() == 0` and `stacks()` is empty.
- `keysStacksRootFirstWithoutLineNumbers`: one `RUNNABLE` thread 101 with
  frames, innermost first, `com.example.Dao.find` (line 10),
  `java.lang.reflect.Method.invoke`, and `com.example.Api.get`. With
  `allFrames` false, assert `stacks()` is exactly
  `{"com.example.Api.get;com.example.Dao.find": 50}` and `selfMethods()` is
  exactly `{"com.example.Dao.find": 50}`. With `allFrames` true, the stack key
  is `com.example.Api.get;java.lang.reflect.Method.invoke;com.example.Dao.find`.
- `capsAStackAtItsInnermostTwelveFrames`: threads 101 and 102, each
  `RUNNABLE` with 14 frames: `com.example.F0.m` through `com.example.F12.m`,
  innermost first, then a root frame, `com.example.RootA.m` for 101 and
  `com.example.RootB.m` for 102. Assert `stacks()` is exactly one key,
  `...;com.example.F11.m;com.example.F10.m;...;com.example.F0.m` (written out in
  full in the test), with count 100.
- `countsTheStackOfEachTick`: thread 101 `RUNNABLE` in `com.example.A.run`;
  `jvm.onPause` re-stubs its `getStackTrace()` to `com.example.B.run` once
  `jvm.pauses == 10`. Assert stacks `{"com.example.A.run": 9,
  "com.example.B.run": 41}`.
- `ticksOncePerIntervalUntilTheWindowEnds` (parametrized): a 1-second window
  gives 50 ticks, 50 pauses, and `elapsedNanos()` of 1,000 ms; a 50 ms window
  gives 3 ticks, 3 pauses, and 50 ms.
- `keepsTheTicksTakenBeforeAnInterrupt`: `jvm.interruptAtPause = 4`; assert
  `sample` throws `InterruptedException`, then `ticks() == 3` and
  `elapsedNanos()` is 80 ms.
- [ ] **Step 4: Run the tests to see them fail**

Run:

```sh
mise exec -- ./gradlew :generator:test --tests 'TestStackSampler' \
  --tests 'TestJvmSnapshot' \
  -q --console=plain 2>&1 | tail -40; echo "exit=${PIPESTATUS[0]}"
```

Expected: compilation fails because `StackSampler`, `ProfileMode`, and the
three-argument `read` do not exist.

- [ ] **Step 5: Implement**

`FakeJvm.pause` checks `interruptAtPause` after `pauses++` and runs `onPause`
before it returns.

`JvmSnapshot.read(jvm, window, duringWindow)` takes the current body, with
`duringWindow.during(window)` in place of `jvm.pause(window)`.

`StackSampler.sample` runs this loop, so that each tick follows a pause and the
last pause is cut to end at the window:

```java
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
} finally {
    elapsedNanos = jvm.nanoTime() - start;
}
```

A tick skips the thread with id `self`, threads that `idleRule.idle` calls
idle, and, in `CPU` mode, threads that are not `RUNNABLE`. For each other
thread it adds one sample, counts the stack key, and counts the self key. The
frames are `StackFilter.kept(stack)`, or the whole stack when `allFrames` is
set. The stack key is the innermost `MAX_FRAMES` of those frames, reversed,
each as `getClassName() + "." + getMethodName()`, joined with `;`, and
prefixed with `...;` when frames were cut. The self key is the first frame in
the same form.

- [ ] **Step 6: Run the generator tests**

Run:

```sh
mise exec -- ./gradlew :generator:test \
  -q --console=plain 2>&1 | tail -40; echo "exit=${PIPESTATUS[0]}"
```

Expected: `exit=0`.

- [ ] **Step 7: Commit**

```sh
git add generator/src
git commit -m "feat: sample thread stacks across the window"
```

### Task 2: Render the profile

**Files:**

- Create: `generator/src/main/java/com/widen/util/td/ProfileReport.java`
- Modify: `generator/src/main/java/com/widen/util/td/JvmThreadDump.java`
- Test: `generator/src/test/java/com/widen/util/td/TestProfile.java`

**Interfaces:**

- Consumes: `StackSampler`, `IdleRule`, `ProfileMode`, and
  `JvmSnapshot.read(jvm, window, duringWindow)` from Task 1.
- Produces:
  - `public String profile(ProfileMode mode)` on `JvmThreadDump`. It throws
    `NullPointerException` for a null mode and `IllegalStateException` with
    the message `profile needs a sample window above zero` for a zero window.
  - `final class ProfileReport` with
    `static String render(StackSampler sampler, Findings findings, boolean
    interrupted)`, `static final int MAX_STACKS = 20`, and
    `static final int MAX_METHODS = 15`.
- [ ] **Step 1: Write the failing tests**

In a new `TestProfile`, each test builds the dump with
`JvmThreadDump.builder().jvmSources(jvm)` and the default 1-second window.
Compare whole text against lines joined with `System.lineSeparator()`, with a
trailing separator.

- `rendersTheHeaderStacksAndSelfMethods`: threads 101 `RUNNABLE` with
  `com.example.Dao.find` over `com.example.Api.get`, and 102 `RUNNABLE` with
  `com.example.Cache.get` over `com.example.Api.get`. `profile(CPU)` returns
  exactly:

  ```text
  profile: cpu window=1.0s interval=20ms ticks=50 samples=100
  findings: none

  stacks: top 2 of 2, root first, percent of samples
  50.0% com.example.Api.get;com.example.Cache.get
  50.0% com.example.Api.get;com.example.Dao.find

  self: top 2 of 2, percent of samples
  50.0% com.example.Cache.get
  50.0% com.example.Dao.find
  ```

- `printsOneLinePerFinding`: add the `G1 Old Gen` heap pool at 3,880 of 4,000 MB
  with 3,840 MB after collection, as `TestHeapFullCheck` does. Assert the second
  line is
  `finding: Heap Full: G1 Old Gen holds 97% of its max, 96% after its last collection`.
- `listsTheTopTwentyStacksAndFifteenMethods`: 25 `RUNNABLE` threads, 101 to
  125, each with one frame `com.example.T00.m` to `com.example.T24.m`. Assert
  the text holds `stacks: top 20 of 25, root first, percent of samples`
  followed by the lines `4.0% com.example.T00.m` through
  `4.0% com.example.T19.m`, and
  `self: top 15 of 25, percent of samples` followed by `T00` through `T14`.
- `rendersAnEmptyProfile`: only a `WAITING` JDK-only pool thread 101. Assert
  the text holds `samples=0`, `stacks: top 0 of 0, root first, percent of
  samples`, and `self: top 0 of 0, percent of samples`, and no line starts with
  a digit.
- `marksAnInterruptedProfile`: thread 101 `RUNNABLE` in `com.example.A.run`
  and `jvm.interruptAtPause = 4`. Assert the first line is
  `profile: cpu window=0.1s interval=20ms ticks=3 samples=3 interrupted`.
  Clear the flag with `Thread.interrupted()` in a `finally` block.
- `rejectsAZeroWindowAndANullMode`: a zero window throws
  `IllegalStateException` with the message above; a null mode throws
  `NullPointerException`.
- `printsNoThreadListOrSystemProperties`: with `customValues` set to
  `{"App": "cheese"}`, assert the profile contains neither `cheese`,
  `JVM System Props`, nor `Thread Count`.
- [ ] **Step 2: Run the tests to see them fail**

Run:

```sh
mise exec -- ./gradlew :generator:test --tests 'TestProfile' \
  -q --console=plain 2>&1 | tail -40; echo "exit=${PIPESTATUS[0]}"
```

Expected: compilation fails because `profile` does not exist.

- [ ] **Step 3: Implement**

`JvmThreadDump.profile` builds
`new StackSampler(mode, new IdleRule(idleLibraryPrefixes), allFrames)`, reads
the snapshot with `window -> sampler.sample(jvm, window)` as the window action,
runs the dump's `checks`, and passes
`Thread.currentThread().isInterrupted()` to `ProfileReport.render`. `read`
leaves the flag set after an interrupt before or during the window, so the
flag marks both. Add JavaDoc that states the blocking, the zero-window
exception, the interrupt behavior, and that the output leaves out what the
full dump masks.

`ProfileReport.render` builds `Line.SimpleLine` and `Line.BlankLine` values and
returns `Line.render`. The header has this format, with the mode in lower case,
and adds a space and the word `interrupted` when the flag is set:

```java
String.format(Locale.US,
        "profile: %s window=%.1fs interval=%dms ticks=%d samples=%d", ...)
```

Each
finding prints `finding: TITLE: FIRST_LINE`; with none, one line reads
`findings: none`. Both rankings sort by count, highest first, then by key, and
print each entry as `%.1f%% %s` with the percentage of `samples()`.

- [ ] **Step 4: Run the generator tests**

Run:

```sh
mise exec -- ./gradlew :generator:test \
  -q --console=plain 2>&1 | tail -40; echo "exit=${PIPESTATUS[0]}"
```

Expected: `exit=0`.

- [ ] **Step 5: Commit**

```sh
git add generator/src
git commit -m "feat: render a ranked profile of sampled stacks"
```

### Task 3: Serve the profile and document it

**Files:**

- Modify: `servlet/src/main/java/com/widen/util/td/ThreadDumpServlet.java`
- Modify: `servlet/src/test/java/com/widen/util/td/TestThreadDumpServlet.java`
- Modify: `README.md`

**Interfaces:**

- Consumes: `JvmThreadDump.profile(ProfileMode)` and `ProfileMode` from Tasks
  1 and 2.
- Produces, in `ThreadDumpServlet`:
  - `static ProfileMode parseProfile(String profile)`: `cpu` gives `CPU`,
    `wall` gives `WALL`, null gives null, and anything else throws
    `IllegalArgumentException("profile must be cpu or wall")`.
  - `static String profileWindow(String window)`: null gives `"5"`; a window
    that parses to 0 throws
    `IllegalArgumentException("profile needs a window of 1 to 30 seconds")`;
    any other value passes through `parseWindowSeconds`'s check and returns
    unchanged.
- [ ] **Step 1: Write the failing tests**

Give `requestWith` a fourth parameter, `profile`, stubbed for
`getParameter("profile")`, and pass null from every existing caller.

- `parsesTheProfileMode` (parametrized): `cpu` to `CPU`, `wall` to `WALL`, and
  null to null.
- `rejectsAnUnknownProfile` (parametrized over `CPU`, `fast`, and the empty
  string): message `profile must be cpu or wall`.
- `picksTheProfileWindow` (parametrized): null to `5`, `1` to `1`, and `30` to
  `30`.
- `rejectsAZeroProfileWindow`: `profileWindow("0")` throws with the message
  `profile needs a window of 1 to 30 seconds`.
- Add two rows to `answers400WithTheMessageForABadParameter`, which gains a
  `profile` column: `profile=fast` gives `profile must be cpu or wall`, and
  `window=0` with `profile=cpu` gives
  `profile needs a window of 1 to 30 seconds`.
- `servesAProfile`: `new ThreadDumpServlet()` answers a request with
  `profile=wall` and `window=1` with a body that starts with
  `profile: wall window=1.0s interval=20ms` and has the content type
  `text/plain; charset=UTF-8`.
- [ ] **Step 2: Run the tests to see them fail**

Run:

```sh
mise exec -- ./gradlew :servlet:test \
  -q --console=plain 2>&1 | tail -40; echo "exit=${PIPESTATUS[0]}"
```

Expected: compilation fails because `parseProfile` and `profileWindow` do not
exist.

- [ ] **Step 3: Implement**

In `doGet`, inside the existing `try`, parse `profile` first. When it is set,
pass `profileWindow(window)` to `forRequest` in place of `window`. Respond with
`requested.profile(mode)` when the mode is set and `requested.generate()`
otherwise. Add `profile` to the class JavaDoc, including that `group` has no
effect on a profile.

- [ ] **Step 4: Run the servlet tests**

Run:

```sh
mise exec -- ./gradlew :servlet:test \
  -q --console=plain 2>&1 | tail -40; echo "exit=${PIPESTATUS[0]}"
```

Expected: `exit=0`.

- [ ] **Step 5: Document the mode in `README.md`**

Add `/td?profile=cpu` and `/td?profile=wall` to the Quick start parameter list
(which then counts four parameters), and a `## Profiling` section after
`## The sampling window` that covers:

- what the profile answers and who it is for;
- the two modes and the idle rule each uses;
- the output, with the example from the spec;
- the limits: 20 ms interval, 20 stacks, 15 methods, the innermost 12 frames,
  and `...;`;
- the window: 5 seconds by default from the servlet, a zero window rejected,
  and the interrupt behavior;
- the cost: one thread dump, and so one safepoint, per tick;
- that `frames=all` applies and `group` does not.

Then dispatch a `sonnet` subagent to copyedit the new README text as the
global instructions describe, and review its diff.

- [ ] **Step 6: Commit**

```sh
git add servlet/src README.md
git commit -m "feat(servlet): serve a profile for agents at /td?profile"
```
