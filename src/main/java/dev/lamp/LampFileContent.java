package dev.lamp;

import dev.cli.LampFile;

import java.io.IOException;
import java.io.InputStream;

/// The content of a [file in a conversation][LampFile], open for reading, as [Lamp#openFile] gives
/// it. Close it after reading.
///
/// The file that was checked is the one that is open, so nothing the agent does in its home
/// afterwards puts another file in its place. The agent can still write into it: the files are in its
/// home.
///
/// @param file    which file it is
/// @param size    how many bytes it has, and [#content()] gives at most
/// @param content the bytes. Skipping some of them does not read them
public record LampFileContent(LampFile file, long size, InputStream content) implements AutoCloseable {

    @Override public void close() throws IOException { content.close(); }
}
