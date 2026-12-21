// Draws scenarios of the GUI into PNG files, without showing a window.
//
// It knows nothing of Genies. What it draws comes from two places: a scenario file names what the
// window should show, and a bridge (`bridge/GeniesStage.groovy`) puts the window into that state.
//
// Usage: Draw.groovy <config.json>, written by `visual_review.py`:
//   bridges   bridge files, tried in this order for each scenario
//   scenarios scenario files, one per category
//   options   passed to the bridge: theme, language, tone, clock
//   sizes     window sizes such as "1280x800", for the scenarios that name none themselves
//   part, parts this process draws every `parts`-th scenario, beginning with number `part`
//   out       the folder for the PNG files; the results go to `out/results-<part>.json`

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic

import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JRootPane
import javax.swing.JViewport
import javax.swing.SwingUtilities
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.security.Provider
import java.security.SecureRandomSpi
import java.security.Security

/// What a scenario file says: `about` once, then `scenario` for each scenario.
class ScenarioFile {
    List<Map> scenarios = []

    /// The category's title and description, which `visual_review.py` reads from the file itself.
    void about(String title, String description) {}

    /// @param options `sizes`: the window sizes to draw it at, instead of the usual ones;
    ///                `after`: seconds to let an animation play before drawing
    void scenario(Map options = [:], String name, Closure arrange) {
        def file = name.toLowerCase(Locale.ROOT).replaceAll(/[^a-z0-9]+/, '-')
        if (scenarios.any { it.file == file }) throw new IllegalArgumentException("Two scenarios are called '$name', or nearly so")
        scenarios << [name: name, file: file, arrange: arrange, sizes: options.sizes, after: options.after ?: 0]
    }

    static ScenarioFile read(File file) {
        def read = new ScenarioFile()
        def script = new GroovyShell(ScenarioFile.classLoader).parse(file)
        script.metaClass.methodMissing = { String called, args -> read.invokeMethod(called, args) }
        script.run()
        read
    }
}

/// Random numbers that are the same in each run. The window picks some of what it shows at random,
/// such as the genie that welcomes the user, by a random UUID, which Java makes with the
/// `SecureRandom` of the first provider that has one.
@CompileStatic
class Repeatable extends Provider {
    /// One sequence for each thread, so that what else goes on takes no numbers from the window's.
    static final ThreadLocal<Random> NUMBERS = ThreadLocal.withInitial { new Random(0) }

    Repeatable() {
        super('Repeatable', '1', 'The same random numbers in each run')
        putService(new Provider.Service(this, 'SecureRandom', 'Repeatable', Numbers.name, null, null) {
            @Override Object newInstance(Object parameter) { new Numbers() }
        })
    }

    static class Numbers extends SecureRandomSpi {
        @Override protected void engineSetSeed(byte[] seed) {}
        @Override protected void engineNextBytes(byte[] bytes) { NUMBERS.get().nextBytes(bytes) }
        @Override protected byte[] engineGenerateSeed(int count) { new byte[count] }
    }
}

@CompileStatic
class Picture {
    /// How long nothing may change before the window counts as settled, in milliseconds.
    static final long QUIET = 150
    /// How long a window may take to settle. One that still changes then is taken for animated.
    static final long PATIENCE = 8000
    /// What happens once as a window opens, such as gliding to the end of a conversation, is over
    /// after this long. Before that, it would be taken for a part of an animation that goes on.
    static final long OPENING = 2000
    /// The animations are watched for this long, to learn which parts of the picture move.
    static final long WATCHED = 1500
    /// One that has to play before it is drawn is long, and moves some things only now and then.
    static final long WATCHED_LONG = 6000
    /// Moving parts are noted in squares of this many pixels.
    static final int CELL = 8

    BufferedImage image
    /// The squares that move, as [column, row].
    List<List<Integer>> moving = []

    static void edt(Runnable what) {
        try { SwingUtilities.invokeAndWait(what) }
        catch (java.lang.reflect.InvocationTargetException e) { throw e.cause }
    }

    /// @param moves whether an animation goes on in the window, so that it never settles
    /// @param plays whether it is one that had to play first
    /// @param fromTop whether what scrolls is drawn from its beginning
    static Picture take(JFrame frame, JComponent view, boolean moves, boolean plays, boolean fromTop) {
        // Laying out again and again is quick, and painting is not. So the first picture waits for
        // the layout to settle.
        long began = now()
        int layout = settle(frame, view)
        long layoutSince = now()
        if (moves) {
            Thread.sleep(Math.max(0L, OPENING - (now() - began)))
            return watch(frame, view, paint(frame, view, fromTop), plays ? WATCHED_LONG : WATCHED, fromTop)
        }
        long pixelsSince = now()
        BufferedImage last = paint(frame, view, fromTop)
        while (true) {
            Thread.sleep(50)
            int nextLayout = layoutOf(frame, view)
            BufferedImage next = paint(frame, view, fromTop)
            long time = now()
            if (!Arrays.equals(pixels(last), pixels(next))) pixelsSince = time
            if (nextLayout != layout) layoutSince = time
            last = next
            layout = nextLayout
            if (time - pixelsSince >= QUIET && time - layoutSince >= QUIET) return new Picture(image: last)
            if (time - began >= PATIENCE) return watch(frame, view, last, WATCHED, fromTop)
        }
    }

    /// Waits until the layout stays the same, and returns `layoutOf` it.
    static int settle(JFrame frame, JComponent view) {
        long began = now(), since = began
        int layout = layoutOf(frame, view)
        while (now() - since < QUIET && now() - began < PATIENCE) {
            Thread.sleep(20)
            int next = layoutOf(frame, view)
            if (next != layout) since = now()
            layout = next
        }
        layout
    }

    /// Scrolls everything in `component` to its beginning. Where a page is scrolled to as it opens
    /// depends on which text field was filled in last.
    static void toTop(Component component) {
        if (component instanceof JViewport) ((JViewport) component).viewPosition = new Point(0, 0)
        if (component instanceof Container) for (Component child : ((Container) component).components) toTop(child)
    }

    private static Picture watch(JFrame frame, JComponent view, BufferedImage first, long time, boolean fromTop) {
        int columns = (first.width + CELL - 1).intdiv(CELL) as int
        Set<Integer> cells = new TreeSet<Integer>()
        int[] a = pixels(first)
        for (long until = now() + time; now() < until; Thread.sleep(20)) {
            int[] b = pixels(paint(frame, view, fromTop))
            for (int i = 0; i < a.length; i++)
                if (a[i] != b[i] && !alike(a[i], b[i])) cells.add(i.intdiv(first.width).intdiv(CELL) * columns + (i % first.width).intdiv(CELL))
        }
        new Picture(image: first, moving: cells.collect { int it -> [it % columns, it.intdiv(columns) as int] })
    }

    /// The same tolerance as in Compare.groovy, which says why there is one.
    private static boolean alike(int a, int b) {
        Math.abs(((a >> 16) & 255) - ((b >> 16) & 255)) <= 3 && Math.abs(((a >> 8) & 255) - ((b >> 8) & 255)) <= 3 && Math.abs((a & 255) - (b & 255)) <= 3
    }

    private static long now() { System.nanoTime().intdiv(1_000_000L) as long }

    static int[] pixels(BufferedImage image) { ((DataBufferInt) image.raster.dataBuffer).data }

    /// Paints the window; `fromTop`, with everything scrolled to its beginning in the same step. A page
    /// may still scroll long after its layout settled, on a busy computer above all, and nothing can
    /// come between the scrolling and the painting here.
    private static BufferedImage paint(JFrame frame, JComponent view, boolean fromTop) {
        BufferedImage[] painted = new BufferedImage[1]
        edt {
            frame.validate()
            if (fromTop) { toTop(view); frame.validate() }
            def image = new BufferedImage(view.width, view.height, BufferedImage.TYPE_INT_RGB)
            def graphics = image.createGraphics()
            view.printAll(graphics)
            graphics.dispose()
            painted[0] = image
        }
        painted[0]
    }

    /// One number for where every component is.
    private static int layoutOf(JFrame frame, Component root) {
        int[] sum = new int[1]
        edt { frame.validate(); sum[0] = boundsOf(root) }
        sum[0]
    }

    private static int boundsOf(Component component) {
        int sum = component.bounds.hashCode() * 31 + (component.visible ? 1 : 0)
        if (component instanceof Container)
            for (Component child : ((Container) component).components) sum = sum * 31 + boundsOf(child)
        sum
    }
}

/// Passes on what is printed as an error, and keeps the lines that tell of one: SwingTree logs
/// what goes wrong inside the window, and paints the rest.
class Errors extends PrintStream {
    static final List<String> LINES = Collections.synchronizedList([])
    private final StringBuilder line = new StringBuilder()

    Errors(PrintStream to) { super(to, true) }

    @Override void write(byte[] bytes, int from, int count) {
        super.write(bytes, from, count)
        synchronized (line) {
            line.append(new String(bytes, from, count))
            for (int end; (end = line.indexOf('\n')) >= 0; line.delete(0, end + 1)) {
                def said = line.substring(0, end).trim()
                if (said =~ /\bERROR\b|^Exception in thread/) LINES << said.take(300)
            }
        }
    }
}

if (GraphicsEnvironment.headless) {
    println 'There is no display to draw with. On a computer without one, run this with `xvfb-run`.'
    System.exit(3)
}
System.err = new Errors(System.err)

def config = new JsonSlurper().parse(new File(args[0]), 'UTF-8')
def out = new File(config.out as String)
Security.insertProviderAt(new Repeatable(), 1)
out.mkdirs()

/// Says why something failed in one line: the exception and where in the tool's files it was.
def why = { Throwable e ->
    def cause = org.codehaus.groovy.runtime.StackTraceUtils.sanitizeRootCause(e)
    def at = cause.stackTrace.find { it.fileName?.endsWith('.groovy') && it.fileName != 'Draw.groovy' }
    def message = "${cause.class.simpleName}: ${cause.message}".readLines().findAll().take(4).join(' ')
    at ? "$message (${at.fileName}:${at.lineNumber})" : message
}

// A bridge that does not compile against this version of Genies is left out.
def stages = [:], unusable = []
config.bridges.eachWithIndex { path, bridge ->
    try { stages[bridge] = new GroovyClassLoader(getClass().classLoader).parseClass(new File(path as String)) }
    catch (Exception | LinkageError e) { unusable << why(e) }
}

/// Opens a window at `size`, arranges the scenario in it, and hands it to `take`.
def inWindow = { Class stageType, Map scenario, String size, Closure take ->
    JFrame frame = null
    def stage = null
    try {
        stage = stageType.getConstructor(Map).newInstance(config.options)
        JComponent view = null
        Picture.edt {
            Repeatable.NUMBERS.get().seed = 1
            view = stage.open()
            frame = new JFrame()
            frame.undecorated = true
            // The look-and-feel would draw a title bar of its own otherwise.
            frame.rootPane.windowDecorationStyle = JRootPane.NONE
            frame.contentPane.add(view)
            frame.pack()
            resize(stage, frame, view, size)
        }
        Picture.edt {
            def arrange = (scenario.arrange as Closure).rehydrate(stage, null, null)
            arrange.resolveStrategy = Closure.DELEGATE_ONLY
            arrange()
            stage.show()
        }
        if (scenario.after) Thread.sleep((scenario.after as double) * 1000 as long)
        take(stage, frame, view)
    } finally {
        if (frame) Picture.edt { frame.dispose(); stage.close() }
    }
}

/// Makes the frame so large that what is in it has `size`.
static void resize(stage, JFrame frame, JComponent view, String size) {
    def (width, height) = size.split('x')*.toInteger()
    2.times {
        frame.setSize(stage.pixels(width) + frame.width - view.width, stage.pixels(height) + frame.height - view.height)
        frame.validate()
    }
}

def draw = { Class stageType, Map scenario, String category ->
    def sizes = scenario.sizes ?: config.sizes
    def take = { String size, stage, frame, view ->
        def picture = Picture.take(frame, view, stage.moves(), scenario.after > 0, stage.beginsAtTop())
        def name = "${category}--${scenario.file}--${size}.png"
        ImageIO.write(picture.image, 'png', new File(out, name))
        [size: size, file: name, width: picture.image.width, height: picture.image.height, moving: picture.moving]
    }
    // Each size gets a window of its own, as what a window showed at another size leaves traces,
    // such as where it is scrolled to. Only where an animation has to play first, one window has
    // to do for all sizes.
    if (!scenario.after) return sizes.collect { size -> inWindow(stageType, scenario, size, take.curry(size)) }
    inWindow(stageType, scenario, sizes.first()) { stage, frame, view ->
        sizes.collect { size -> Picture.edt { resize(stage, frame, view, size) }; take(size, stage, frame, view) }
    }
}

def results = [], number = 0
config.scenarios.each { path ->
    def file = new File(path as String)
    def category = file.name - '.groovy'
    ScenarioFile.read(file).scenarios.eachWithIndex { scenario, index ->
        if (number++ % (config.parts as int) != config.part) return
        def result = [category: category, index: index, name: scenario.name, shots: [], error: null, bridge: 0, warnings: []]
        def failures = []
        Errors.LINES.clear()
        stages.each { bridge, stage ->
            if (result.shots) return
            try { result.shots = draw(stage, scenario, category); result.bridge = bridge }
            catch (Exception | LinkageError | AssertionError e) { failures << why(e) }
        }
        result.warnings = Errors.LINES.toUnique()
        if (!result.shots) result.error = (failures ?: unusable).first()
        println "${result.error ? 'FAILED ' : 'drawn  '} $category: ${scenario.name}${result.error ? ' - ' + result.error : ''}"
        results << result
    }
}
new File(out, "results-${config.part}.json").setText(JsonOutput.toJson(results), 'UTF-8')
System.exit(0)
