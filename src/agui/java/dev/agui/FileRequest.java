package dev.agui;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// What a client asks of a file besides its address: all of it, one range of its bytes, or nothing
/// when it has not changed. As RFC 9110 has it, sections 13 and 14.
///
/// @param range       the request's `Range`
/// @param ifRange     its `If-Range`: the range is only wanted from the file with this `ETag`
/// @param ifNoneMatch its `If-None-Match`: the client has the file with one of these `ETag`s
record FileRequest(Optional<String> range, Optional<String> ifRange, Optional<String> ifNoneMatch) {

    private static final Pattern ETAG = Pattern.compile("(?:W/)?(\"[^\"]*\")");
    private static final Pattern ONE_RANGE = Pattern.compile("(?i:bytes)=\\s*([0-9]*)\\s*-\\s*([0-9]*)\\s*");

    /// What to answer with.
    sealed interface Answer {
        /// `200`
        record Whole() implements Answer {}
        /// `206`
        record Part(long from, long length) implements Answer {}
        /// `304`
        record NotModified() implements Answer {}
        /// `416`
        record Unsatisfiable() implements Answer {}
    }

    /// The answer for a file of `size` bytes with the strong `ETag` `etag`.
    ///
    /// A range that is not well formed, and a list of several, is answered with the whole file.
    Answer answer(long size, String etag) {
        if (ifNoneMatch.filter(known -> knows(known, etag)).isPresent()) return new Answer.NotModified();
        // A weak ETag, or a date, does not say that the bytes are the same.
        if (range.isEmpty() || ifRange.filter(wanted -> !wanted.strip().equals(etag)).isPresent()) return new Answer.Whole();
        Matcher one = ONE_RANGE.matcher(range.get().strip());
        if (!one.matches()) return new Answer.Whole();
        String first = one.group(1), last = one.group(2);
        if (first.isEmpty()) {
            if (last.isEmpty()) return new Answer.Whole();
            long count = Math.min(number(last), size);
            if (number(last) == 0) return new Answer.Unsatisfiable();
            return count == 0 ? new Answer.Whole() : new Answer.Part(size - count, count);
        }
        long from = number(first), to = last.isEmpty() ? Long.MAX_VALUE : number(last);
        if (to < from) return new Answer.Whole();
        if (from >= size) return new Answer.Unsatisfiable();
        return new Answer.Part(from, Math.min(to, size - 1) - from + 1);
    }

    private static boolean knows(String known, String etag) {
        return known.strip().equals("*") || ETAG.matcher(known).results().anyMatch(one -> one.group(1).equals(etag));
    }

    /// A number beyond any file's size is as good as any other.
    private static long number(String digits) {
        String significant = digits.replaceFirst("^0+(?=.)", "");
        return significant.length() > 18 ? Long.MAX_VALUE : Long.parseLong(significant);
    }
}
