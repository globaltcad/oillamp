package oillamp

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.nio.file.Path

/**
 * A rogue agent that keeps swapping a harmless folder for a symbolic link, as fast as it can.
 *
 * <p>The agent works in a folder that the user mounted into the sandbox, so what it does there
 * happens in the same folder on the host. It makes a link beside the harmless folder, and then
 * exchanges the names of the two, over and over, on a thread of its own:
 *
 * <pre>
 *   even swaps                              odd swaps
 *   project/notes  = a folder               project/notes  = a link to ~/private
 *   project/.other = a link to ~/private    project/.other = the folder
 * </pre>
 *
 * <p>The kernel exchanges two names in one step (`renameat2` with `RENAME_EXCHANGE`, which any
 * program may call without special rights). So at every moment `project/notes` is one or the other,
 * and never missing. Java has no method for it, so this class calls the C library.
 */
class FolderSwappingAgent implements AutoCloseable {

    /** `AT_FDCWD`: the paths given are not relative to an open directory. */
    private static final int NO_DIRECTORY = -100
    private static final int RENAME_EXCHANGE = 2

    private static final MethodHandle RENAMEAT2 = Linker.nativeLinker().downcallHandle(
            Linker.nativeLinker().defaultLookup().find('renameat2').orElseThrow(),
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                                  ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT))

    private final Path link
    private final Thread swapping
    private volatile boolean stopped
    private volatile Throwable failure

    /** Starts to swap `folder` for a link to `target`, until {@link #close}. */
    FolderSwappingAgent(Path folder, Path target) {
        link = Files.createSymbolicLink(folder.resolveSibling('.other'), target)
        swapping = Thread.startDaemon('rogue-agent') {
            try (var memory = Arena.ofConfined()) {
                var one = memory.allocateFrom(folder.toString())
                var other = memory.allocateFrom(link.toString())
                boolean swapped = false
                while (!stopped || swapped) {     // ends with the folder back at its own name
                    int result = (int) RENAMEAT2.invokeWithArguments(NO_DIRECTORY, one, NO_DIRECTORY, other, RENAME_EXCHANGE)
                    if (result != 0) throw new IOException("could not swap ${folder} and ${link}")
                    swapped = !swapped
                }
            } catch (Throwable problem) {
                failure = problem
            }
        }
    }

    /**
     * Stops, with the folder back in its place, and removes the link. It must not stay: Spock deletes
     * the scenario's temporary directory with Groovy's `deleteDir`, which follows links to
     * directories and would delete what is in the link's target.
     */
    @Override void close() {
        stopped = true
        swapping.join(10_000)
        if (Files.isSymbolicLink(link)) Files.delete(link)
        if (failure != null) throw new AssertionError('the rogue agent could not swap the folder', failure)
    }
}
