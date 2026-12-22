package dev.oillamp;

/// A range of subordinate user or group ids, as written in `/etc/subuid`: `count` ids
/// starting at `start`.
record IdRange(int start, int count) implements Comparable<IdRange> {

    IdRange {
        if (start < 0)  throw new IllegalArgumentException("Negative id range start: " + start);
        if (count <= 0) throw new IllegalArgumentException("Empty id range: " + count);
    }

    int endExclusive() { return start + count; }

    boolean overlaps(IdRange other) {
        return start < other.endExclusive() && other.start < endExclusive();
    }

    /// The `usermod --add-subuids` form.
    String asUsermodArgument() { return start + "-" + (endExclusive() - 1); }

    @Override public int compareTo(IdRange other) { return Integer.compare(start, other.start); }

    @Override public String toString() { return start + ":" + count; }
}
