# Profile mode for agents

- **Date:** 2026-12-13
- **Repo:** `Widen/jvm-threaddump`
- **Branch:** `add-profile-mode`, based on `master`

## Intent

An AI agent that investigates a slow or busy service needs a ranked answer to
"where is the time going?" A full dump answers a different question, "what is
each thread doing right now?", and runs to hundreds or thousands of lines. The
agent then reads every stack to guess at the answer, which costs tokens and
misses work that came and went during the window.

This change adds a profile mode: during the window, the generator samples
thread stacks every 20 ms, counts the filtered stacks and their top frames, and
returns a short plain-text ranking. The agent calls it through the servlet,
reads a few hundred tokens, and then decides whether to fetch the full dump.

## Goals

- `/td?profile=cpu` and `/td?profile=wall` return a profile instead of the
  dump.
- `JvmThreadDump.profile(ProfileMode)` returns the same text from code.
- The output is compact and stable enough for an agent to parse: no column
  padding, one record per line.
- The profile carries the findings as one line each, so the agent sees a
  deadlock or a full heap without fetching the dump.

## Non-goals

- Allocation profiling, lock contention profiling, or async-profiler-style
  native sampling. The mode uses `ThreadMXBean` stack dumps only.
- JSON output. Plain text with fixed line shapes is enough for an agent and
  keeps the servlet free of a JSON dependency.
- A configurable sample interval, stack count, or method count.
- Flame graph rendering. The collapsed-stack lines can feed one, but the
  library draws none.

## Anti-goals

- Leaking what the full dump masks or what an agent has no use for: the
  profile prints no system properties, main arguments, custom values, host
  details, or thread list.
- Output that grows with the thread count. The limits on stacks and methods
  hold its size steady on a JVM with 50 threads or 2,000.
- A profile that hides the frame where threads are stuck. The frame filter's
  rule that the top frame always prints applies here too.

## Approaches

1. **Sample stacks during the existing window (chosen).** `JvmSnapshot.read`
   already pauses for the window between its start and end readings. Profile
   mode replaces that pause with a loop that calls `dumpAllThreads(false,
   false)` every 20 ms and counts the stacks. Findings and the profile then
   cover the same window, and the end reading still runs, so the findings stay
   what a dump of the same window would report. Cost: one safepoint per tick,
   which takes about a millisecond on a JVM with a few hundred threads.
2. **Weight Hot Threads' stacks by CPU time.** Take the one end-of-window stack
   per thread and weight it by the thread's window CPU time. No loop and no
   extra safepoints, but one stack per thread misses everything that ran and
   finished inside the window, and the stack shows where the thread is now,
   not where its CPU went. Rejected: it does not answer the question.
3. **Attach a native profiler.** async-profiler or JFR give real CPU profiles
   without safepoint bias. Rejected: they need native libraries or JDK features
   that the library's Java 8 JRE target and its no-dependency rule rule out.

## Design

### Modes

- `cpu` counts each sampled thread that is `RUNNABLE` and not in a native wait,
  using the selector, poll, and accept rule `Stack Pile-up` uses for idle
  `RUNNABLE` threads. It approximates on-CPU time.
- `wall` counts each sampled thread that is not idle by `Stack Pile-up`'s whole
  idle rule, including the dump's `idleLibraryPrefixes`. It adds threads that
  wait on I/O, locks, or other threads while application code is on the stack.
- Both leave out the thread that generates the profile.

### Window

- The profile samples during the dump's `sampleWindow`. A zero window makes
  `profile` throw `IllegalStateException`, because no samples can be taken.
- The servlet defaults the window to 5 seconds when `profile` is set and
  `window` is absent. `profile` with `window=0` gets status 400 with the body
  `profile needs a window of 1 to 30 seconds`.
- An interrupt during the window ends sampling early. The profile reports the
  samples it took and says it was interrupted.

### Output

```text
profile: cpu window=5.0s interval=20ms ticks=248 samples=1312
finding: Lock Pile-up: 43 threads wait on a lock held by "qtp-exec-12" (0x51, RUNNABLE)
finding: Hot Threads: 2 threads used 50% or more of one core over the last 5.0s

stacks: top 20 of 87, root first, percent of samples
31.2% com.widen.api.AssetResource.get;com.widen.assets.AssetDao.find;org.postgresql.jdbc.PgPreparedStatement.executeQuery;sun.nio.ch.NioSocketImpl.read
...

self: top 15 of 140, percent of samples
34.0% sun.nio.ch.NioSocketImpl.read
...
```

- The header line gives the mode, the window that elapsed, the interval, the
  ticks taken, and the thread samples counted. `findings: none` replaces the
  finding lines when no check flags anything.
- Each finding line prints the finding's title and its first line.
- A stack is the frame filter's kept frames, root first, each as
  `Class.method` without a line number, joined with `;`. Line numbers would
  split one call path into several stacks. With `allFrames(true)` or
  `/td?frames=all`, the stacks keep every frame.
- A stack prints at most its innermost 12 frames. A longer stack starts with
  `...;` in place of the frames cut from the root end, so the frames that say
  where the time goes always print and each line stays a predictable length.
  The cap applies before counting, so stacks that differ only below the cut
  count as one. It also applies with `frames=all`, which only stops the
  filter from hiding frames.
- `self` ranks the top frame of each sample as `Class.method`.
- Percentages are of the thread samples counted, with one decimal place.
  Both lists sort by count, then by text, so equal counts print in a stable
  order.
- The servlet serves it as UTF-8 `text/plain` with the same no-cache headers
  as the dump. `group` has no effect on a profile.

## Left to the builder

- How `JvmSnapshot.read` takes the sampling loop: a new `JvmSources` method, a
  callback passed to `read`, or a separate sampler class. Tests need a fake
  that returns different stacks on each tick.
- How `Stack Pile-up`'s idle rule is shared with the profiler without changing
  the check's results.
- The README section that documents the mode, the servlet parameter, and its
  cost.
