package dev.oillamp;

import sprouts.Tuple;

/// What a directory contained when oillamp looked at it. [FilesystemUtil#list] produces it and
/// [LampDirectoryUtil] decides what it means, so the classifier can be tested without a disk.
///
/// @param entries the names in the directory, sorted
record DirListing(boolean exists, boolean readable, Tuple<String> entries) {

    static DirListing missing() {
        return new DirListing(false, true, Tuple.of(String.class));
    }

    static DirListing empty() {
        return new DirListing(true, true, Tuple.of(String.class));
    }

    static DirListing of(String... entries) {
        return new DirListing(true, true, Tuple.of(String.class, entries));
    }

    boolean isEmpty() { return entries.isEmpty(); }
}
