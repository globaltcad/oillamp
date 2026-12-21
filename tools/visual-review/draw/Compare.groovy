// Compares pairs of PNG files, and says where they differ.
//
// Usage: Compare.groovy <pairs.json> <results.json>. A pair is {before, after, movingBefore,
// movingAfter}, the last two being the squares an animation changes, as Draw.groovy noted them.
// What moves in both versions is left out. What moves in one only is a change like any other. A
// result is {pixels, boxes, leftOut}: how many pixels differ, the areas they are in, as
// [x, y, width, height], and how many more differ where something moves.

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic

import javax.imageio.ImageIO
import java.awt.image.BufferedImage
import java.util.concurrent.Callable
import java.util.concurrent.Executors

@CompileStatic
class Difference {
    /// As in Draw.groovy.
    static final int CELL = 8
    /// How much a pixel's red, green or blue, from 0 to 255, may differ and still count as the
    /// same. SwingTree keeps some shapes it painted and paints them from there the next time,
    /// which changes a rounded corner by 1 or 2, sooner or later in each run.
    static final int TOLERANCE = 3
    /// Squares this close to one that moves are left out too: something may move there next.
    static final int AROUND = 2
    /// Changed squares this close to each other, in squares, belong to one area.
    static final int NEAR = 3

    static Map between(File before, File after, List movingBefore, List movingAfter) {
        BufferedImage a = ImageIO.read(before), b = ImageIO.read(after)
        int width = Math.max(a.width, b.width), height = Math.max(a.height, b.height)
        int columns = (width + CELL - 1).intdiv(CELL) as int, rows = (height + CELL - 1).intdiv(CELL) as int
        boolean[] changed = new boolean[columns * rows]
        boolean[] movesBefore = around(movingBefore, columns, rows), movesAfter = around(movingAfter, columns, rows)
        int leftOut = 0
        int pixels = 0
        int[] rowA = new int[width], rowB = new int[width]
        for (int y = 0; y < height; y++) {
            Arrays.fill(rowA, OUTSIDE); Arrays.fill(rowB, OUTSIDE)
            if (y < a.height) a.getRGB(0, y, a.width, 1, rowA, 0, width)
            if (y < b.height) b.getRGB(0, y, b.width, 1, rowB, 0, width)
            for (int x = 0; x < width; x++) {
                if (alike(rowA[x], rowB[x])) continue
                int cell = (y.intdiv(CELL) as int) * columns + (x.intdiv(CELL) as int)
                if (movesBefore[cell] && movesAfter[cell]) { leftOut++; continue }
                pixels++
                changed[cell] = true
            }
        }
        [pixels: pixels, leftOut: leftOut, boxes: boxes(changed, columns, rows, width, height)]
    }

    /// The squares of `moving`, and those around them.
    private static boolean[] around(List moving, int columns, int rows) {
        boolean[] found = new boolean[columns * rows]
        for (Object it : moving) {
            int column = (int) ((List) it)[0], row = (int) ((List) it)[1]
            for (int y = Math.max(0, row - AROUND); y <= Math.min(rows - 1, row + AROUND); y++)
                for (int x = Math.max(0, column - AROUND); x <= Math.min(columns - 1, column + AROUND); x++)
                    found[y * columns + x] = true
        }
        found
    }

    /// What stands for a pixel outside a picture that is smaller than the other. A pixel in a
    /// picture is opaque, and this is not.
    private static final int OUTSIDE = 0

    private static boolean alike(int a, int b) {
        if (a == b) return true
        if (a == OUTSIDE || b == OUTSIDE) return false
        Math.abs(((a >> 16) & 255) - ((b >> 16) & 255)) <= TOLERANCE &&
            Math.abs(((a >> 8) & 255) - ((b >> 8) & 255)) <= TOLERANCE &&
            Math.abs((a & 255) - (b & 255)) <= TOLERANCE
    }

    private static List<List<Integer>> boxes(boolean[] changed, int columns, int rows, int width, int height) {
        List<List<Integer>> found = []
        ArrayDeque<Integer> open = new ArrayDeque<>()
        for (int start = 0; start < changed.length; start++) {
            if (!changed[start]) continue
            changed[start] = false
            open.add(start)
            int left = columns, top = rows, right = 0, bottom = 0
            while (!open.isEmpty()) {
                int cell = open.poll(), cx = cell % columns, cy = cell.intdiv(columns) as int
                left = Math.min(left, cx); right = Math.max(right, cx)
                top = Math.min(top, cy); bottom = Math.max(bottom, cy)
                for (int y = Math.max(0, cy - NEAR); y <= Math.min(rows - 1, cy + NEAR); y++)
                    for (int x = Math.max(0, cx - NEAR); x <= Math.min(columns - 1, cx + NEAR); x++)
                        if (changed[y * columns + x]) { changed[y * columns + x] = false; open.add(y * columns + x) }
            }
            int x = left * CELL, y = top * CELL
            found << [x, y, Math.min(width, (right + 1) * CELL) - x, Math.min(height, (bottom + 1) * CELL) - y]
        }
        found
    }
}

def pairs = new JsonSlurper().parse(new File(args[0]), 'UTF-8') as List
// Each pair takes about 24 bytes of memory for a pixel, so large ones cannot all be read at once.
long largest = pairs.collect { it.pixels as long }.max() ?: 1
int together = Math.max(1, Math.min(Runtime.runtime.availableProcessors(), (int) (Runtime.runtime.maxMemory() / (24 * largest))))
def pool = Executors.newFixedThreadPool(together)
def results = pairs.collect { pair ->
    pool.submit({ Difference.between(new File(pair.before as String), new File(pair.after as String), pair.movingBefore as List, pair.movingAfter as List) } as Callable)
}*.get()
pool.shutdown()
new File(args[1]).setText(JsonOutput.toJson(results), 'UTF-8')
