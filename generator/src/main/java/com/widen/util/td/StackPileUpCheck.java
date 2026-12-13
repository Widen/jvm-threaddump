package com.widen.util.td;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Flags many threads that are in the same call. Threads group by the top frame of the stack and by the first frame
 * outside the JDK, which names the library the thread is in. Idle threads, the thread generating the dump, and threads
 * that {@link DeadlockCheck} or {@link LockPileUpCheck} already count are left out.
 */
final class StackPileUpCheck implements Check
{
    static final String TITLE = "Stack Pile-up";
    static final int MIN_THREADS = 10;
    private static final int NAMES_SHOWN = 3;

    private final IdleRule idleRule;

    /**
     * @param idleLibraryPrefixes package prefixes of server and pool libraries to add to the built-in ones
     */
    StackPileUpCheck(List<String> idleLibraryPrefixes) {
        this.idleRule = new IdleRule(idleLibraryPrefixes);
    }

    @Override
    public boolean applies(JvmSnapshot snapshot) {
        return true;
    }

    @Override
    public List<Finding> findings(JvmSnapshot snapshot) {
        Set<Long> countedElsewhere = new HashSet<>(snapshot.locks().inOrBehindCycles());
        for (Map.Entry<Long, List<ThreadSnapshot>> pile : LockPileUpCheck.piles(snapshot)) {
            for (ThreadSnapshot waiter : pile.getValue()) {
                countedElsewhere.add(waiter.id());
            }
        }

        Map<String, List<ThreadSnapshot>> groups = new LinkedHashMap<>();
        for (ThreadSnapshot thread : snapshot.threads) {
            if (idle(thread) || thread.id() == snapshot.generatingThreadId || countedElsewhere.contains(thread.id())) {
                continue;
            }
            groups.computeIfAbsent(groupKey(thread), key -> new ArrayList<>()).add(thread);
        }

        List<List<ThreadSnapshot>> piles = new ArrayList<>();
        for (List<ThreadSnapshot> group : groups.values()) {
            if (group.size() >= MIN_THREADS) {
                piles.add(group);
            }
        }
        piles.sort((one, other) -> Integer.compare(other.size(), one.size()));

        List<Finding> findings = new ArrayList<>();
        for (List<ThreadSnapshot> pile : piles) {
            findings.add(finding(pile));
        }
        return findings;
    }

    /** See {@link IdleRule#idle}. */
    boolean idle(ThreadSnapshot thread) {
        return idleRule.idle(thread.state(), thread.stack());
    }

    private static String groupKey(ThreadSnapshot thread) {
        StackTraceElement[] stack = thread.stack();
        StackTraceElement library = StackFilter.firstKeptOutsideJdk(stack);
        return StackFilter.callKey(stack[0]) + "|" + (library == null ? "" : StackFilter.callKey(library));
    }

    private static Finding finding(List<ThreadSnapshot> pile) {
        StackTraceElement[] stack = pile.get(0).stack();
        StackTraceElement library = StackFilter.firstKeptOutsideJdk(stack);

        List<String> lines = new ArrayList<>();
        lines.add(pile.size() + " threads are in the same call (" + ThreadSection.formatStateCounts(pile) + ")");
        lines.add(ThreadSection.formatFrame(stack[0]));
        if (library != null && !StackFilter.sameCall(library, stack[0])) {
            lines.add(ThreadSection.formatFrame(library));
        }

        StringBuilder names = new StringBuilder();
        for (ThreadSnapshot thread : pile.subList(0, NAMES_SHOWN)) {
            names.append('"').append(thread.name).append("\", ");
        }
        names.setLength(names.length() - 2);
        lines.add(names + " and " + (pile.size() - NAMES_SHOWN) + " more");
        return new Finding(TITLE, lines, new ArrayList<String>());
    }
}
