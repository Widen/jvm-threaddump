package com.widen.util.td;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders a {@link StackSampler}'s counts as a profile: a header, one line per finding, and the most sampled stacks and
 * top frames, each with its percentage of the samples counted.
 */
final class ProfileReport
{
    static final int MAX_STACKS = 20;
    static final int MAX_METHODS = 15;

    private ProfileReport() {
    }

    /**
     * @param interrupted whether an interrupt ended sampling early, which the header notes
     */
    static String render(StackSampler sampler, Findings findings, boolean interrupted) {
        List<Line> lines = new ArrayList<>();
        String header = String.format(Locale.US, "profile: %s window=%.1fs interval=%dms ticks=%d samples=%d",
                sampler.mode().name().toLowerCase(Locale.ROOT), sampler.elapsedNanos() / 1e9,
                StackSampler.INTERVAL_MILLIS, sampler.ticks(), sampler.samples());
        lines.add(new Line.SimpleLine(interrupted ? header + " interrupted" : header));
        if (findings.findings.isEmpty()) {
            lines.add(new Line.SimpleLine("findings: none"));
        }
        for (Finding finding : findings.findings) {
            lines.add(new Line.SimpleLine("finding: " + finding.title + ": " + finding.lines.get(0)));
        }

        lines.add(new Line.BlankLine());
        lines.addAll(ranking("stacks", ", root first", sampler.stacks(), MAX_STACKS, sampler.samples()));
        lines.add(new Line.BlankLine());
        lines.addAll(ranking("self", "", sampler.selfMethods(), MAX_METHODS, sampler.samples()));
        return Line.render(lines);
    }

    /** Sorts by count, highest first, then by key, and lists the first {@code max} with their percentages. */
    private static List<Line> ranking(String title, String order, Map<String, Long> counts, int max, long samples) {
        List<Map.Entry<String, Long>> entries = new ArrayList<>(counts.entrySet());
        entries.sort((one, other) -> {
            int byCount = Long.compare(other.getValue(), one.getValue());
            return byCount != 0 ? byCount : one.getKey().compareTo(other.getKey());
        });
        List<Map.Entry<String, Long>> shown = entries.subList(0, Math.min(max, entries.size()));

        List<Line> lines = new ArrayList<>();
        lines.add(new Line.SimpleLine(String.format(Locale.US, "%s: top %d of %d%s, percent of samples",
                title, shown.size(), entries.size(), order)));
        for (Map.Entry<String, Long> entry : shown) {
            lines.add(new Line.SimpleLine(String.format(Locale.US, "%.1f%% %s",
                    100.0 * entry.getValue() / samples, entry.getKey())));
        }
        return lines;
    }
}
