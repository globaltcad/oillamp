package oillamp

import dev.cli.LampAgentProgress
import dev.cli.LampBranch
import dev.cli.LampClientTool
import dev.cli.LampContext
import dev.cli.LampConversation
import dev.cli.LampConversationHead
import dev.cli.LampEvent
import dev.cli.LampExitStatus
import dev.cli.LampHostAccess
import dev.cli.LampHostAccessGuards
import dev.cli.LampHostRisk
import dev.cli.LampHostVerdict
import dev.cli.LampJob
import dev.cli.LampJobAuthor
import dev.cli.LampMessage
import dev.cli.LampProblem
import dev.cli.LampPrompt
import dev.cli.LampRun
import dev.cli.LampRunOutcome
import dev.cli.LampSandbox
import dev.cli.LampSave
import dev.cli.LampSaveKind
import dev.cli.LampSaveOnBranches
import dev.cli.LampSessionStatus
import dev.cli.LampConfig
import dev.cli.LampStartupPhase
import dev.cli.LampStep
import dev.cli.LampToolCall
import dev.cli.LampTranscript
import dev.cli.LampWallpaper
import dev.cli.LampWebPort
import dev.cli.LampWebPublishing

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaModifier
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import spock.lang.Narrative
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path

@Title('The shape of the code')
@Narrative('''
Promises about the structure of the code that are easy to break by accident, and expensive to
notice late. They are checked here rather than left to review: most are about what is absent, and
review is where an absence is missed.
''')
class The_Shape_Of_The_Code_Spec extends Specification {

    @Shared JavaClasses code = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages('dev.oillamp', 'dev.lamp', 'dev.cli')

    /** The engine, as far as anything outside it is concerned. */
    static final Set<String> ENGINE_API = ['OilLamp', 'Machine'] as Set

    /** What an application that embeds oillamp starts and drives: the behaviour, as thin as it can be. */
    static final Set<String> EMBEDDING_API = [
            'Lamp', 'LampClient', 'LampLauncher', 'LampRunHandle', 'LampFailedException', 'LampFileContent'
    ] as Set

    /**
     * The inputs and outputs of the system, as public immutable values: the commands, the ids,
     * the events and the values they hold. `dev.cli` uses only the JDK, sprouts and itself.
     */
    static final Set<String> VALUE_API = [
            'CliCommand', 'LampId', 'LampEvent', 'LampProblem', 'LampExitStatus', 'LampSave', 'LampSaveKind',
            'LampSaveOnBranches', 'LampBranch', 'LampJob', 'LampJobAuthor', 'LampStartupPhase', 'LampStep', 'LampSubagent', 'LampTask',
            'LampSessionStatus', 'LampRun', 'LampRunOutcome', 'LampAgentProgress', 'LampHostAccess',
            'LampHostAccessGuards', 'LampHostRisk', 'LampHostVerdict', 'LampPrompt', 'LampConversation',
            'LampConversationHead', 'LampConversationTags', 'LampSandbox', 'LampWallpaper', 'LampWebPort', 'LampWebPublishing', 'LampAcpConversations',
            'LampTranscript', 'LampMessage', 'LampToolCall', 'LampClientTool', 'LampContext', 'LampConfig', 'LampNetworkDecision', 'LampAguiServing', 'LampAguiServer', 'LampAguiClient', 'LampAguiToken',
            'LampAttachment', 'LampFile'
    ] as Set

    static final Set<String> PUBLIC_API = ENGINE_API + EMBEDDING_API + VALUE_API

    def 'The engine, `dev.oillamp`, exposes two types, and nothing else'() {
        reportInfo """
            The public types are the part that cannot be changed later without breaking someone.
            Keeping the engine's to two, the entry point `OilLamp` and the `Machine` it runs
            against, leaves everything else free to be rewritten. The events, problems and exit
            statuses it speaks in are public too, but they are in `dev.cli`, because a program
            that embeds oillamp reads them as well.

            The compiler enforces this, not a convention: the engine is one package, so a class
            that is not marked public cannot be reached from outside it. This scenario catches the
            moment someone adds `public` to another class, which is easy to do while debugging,
            and easy to forget to undo.

            The scenarios in this package show that the two are enough: they are outside
            `dev.oillamp`, and drive the whole tool through nothing else.
        """
        when: 'the public top-level types of `dev.oillamp` are listed'
            var exposed = code.findAll { it.packageName == 'dev.oillamp' }
                              .findAll { it.enclosingClass.empty && !it.simpleName.contains('\$') }
                              .findAll { it.modifiers.contains(JavaModifier.PUBLIC) }
                              .collect { it.simpleName }
                              .toSet()

        then: 'they are exactly `OilLamp` and `Machine`'
            exposed.sort() == ENGINE_API.sort()
    }

    def 'The client API in `dev.lamp` has exactly the public types listed in `EMBEDDING_API`'() {
        reportInfo """
            `dev.lamp` is the client library: the package other Java programs compile against when
            they start and control oillamp from their own code, such as a game that runs an agent
            in a lamp, rather than run `oillamp` from a shell. Those programs never touch
            `dev.oillamp`. They use `Lamp` to start the engine as a separate process, and read its
            `LampEvent`s.

            Every public top-level type in `dev.lamp` is something those programs may come to rely
            on, so it cannot be removed or renamed later without breaking them. This scenario
            fails when a type there becomes public without being added to `EMBEDDING_API`, or when
            a listed type stops being public, so that every change to the client API is
            deliberate.
        """
        when: 'the public top-level types of `dev.lamp` are listed'
            var exposed = code.findAll { it.packageName == 'dev.lamp' }
                              .findAll { it.enclosingClass.empty && !it.simpleName.contains('\$') }
                              .findAll { it.modifiers.contains(JavaModifier.PUBLIC) }
                              .collect { it.simpleName }
                              .toSet()

        then: 'they are exactly those in `EMBEDDING_API`'
            exposed.sort() == EMBEDDING_API.sort()
    }

    def 'A type in `dev.lamp` says by its name whether it is public: `Lamp…` if it is, `Internal…` if not'() {
        reportInfo """
            A program that uses oillamp imports from `dev.lamp` next to its own types and those
            of other libraries. A prefix on every public type makes it obvious there which ones
            are oillamp's: `LampRun` and `LampProblem` cannot be confused with a `Run` or
            `Problem` of the program's own, and an IDE lists the whole API together when you
            type `Lamp`.

            The types that are not public get the prefix `Internal`, so that the name alone says
            whether a type is a promise to those programs or free to change. A type called
            `InternalSomething` that becomes public, or a `LampSomething` that is not, is a
            mistake in one direction or the other, and this scenario says which.

            Nested types are judged by the type they are nested in: `LampConversation.Entry` is
            named through `LampConversation`. The engine, `dev.oillamp`, is not held to this; its
            types are all internal, apart from its two public ones, the entry point `OilLamp` and
            the `Machine` it runs against.
        """
        given: 'every top-level type in `dev.lamp`'
            var types = code.findAll { it.packageName == 'dev.lamp' }
                            .findAll { it.enclosingClass.empty && !it.simpleName.contains('\$') }
                            .findAll { it.simpleName != 'package-info' }

        when: 'each one\'s name is compared with whether it is public'
            var misnamed = types.findResults { type ->
                boolean exposed = type.modifiers.contains(JavaModifier.PUBLIC)
                if (exposed && !type.simpleName.startsWith('Lamp'))
                    return "${type.simpleName} is public, so its name must start with 'Lamp'"
                if (!exposed && !type.simpleName.startsWith('Internal'))
                    return "${type.simpleName} is not public, so its name must start with 'Internal'"
                return null
            }

        then: 'every name says which it is'
            types.size() > 0
            misnamed.isEmpty()
    }

    def 'The client package, `dev.lamp`, does not depend on the engine, `dev.oillamp`'() {
        reportInfo """
            The engine runs in a process of its own, and a program built on oillamp talks to it. If
            `dev.lamp` imported `dev.oillamp`, that separation would be a convention rather than a
            fact, and one careless import would let the program run the supervisor inside itself.
            The engine may use `dev.lamp`; never the other way round.
        """
        when: 'every dependency of a type in `dev.lamp` on a type in `dev.oillamp` is collected'
            var reaching = [] as Set
            code.findAll { it.packageName == 'dev.lamp' }.each { type ->
                type.directDependenciesFromSelf.each { dependency ->
                    if (dependency.targetClass.packageName == 'dev.oillamp')
                        reaching << "${type.simpleName} -> ${dependency.targetClass.simpleName}"
                }
            }

        then: 'there is none'
            reaching.isEmpty()
    }

    def 'The values, `dev.cli`, expose exactly the types listed in `VALUE_API`, and use nothing but the JDK, sprouts and themselves'() {
        reportInfo """
            The inputs and outputs of the system are values: the commands one asks with, the ids they
            hold, and the events and answers that come back. They are public and immutable, and
            they are all of `dev.cli`. The engine reads a command line into one, an application
            sends one with `LampClient`, and a graphical program builds one to say what it wants.
            All of them depend on these values, so the values depend on none of them.

            They may use the Java library, `sprouts` (the collections they hold their fields in),
            and each other. They may not use the engine, `dev.oillamp`, which would make a record
            know how a command runs, nor `dev.lamp`, which does the starting and the following, nor
            a library such as a JSON reader: a value that can write itself as JSON does so with
            what the JDK gives it.

            Every public top-level type is listed in `VALUE_API`. Adding one there is a decision
            about what the system is made of, and is made here, in the open.
        """
        given: 'the classes of `dev.cli`'
            var values = code.findAll { it.packageName == 'dev.cli' }
            assert !values.isEmpty()

        when: 'every dependency of a class in `dev.cli` that is neither the JDK (`java.` and `javax.crypto.`), sprouts nor `dev.cli` itself is collected'
            var unlisted = [] as Set
            values.each { type ->
                type.directDependenciesFromSelf.each { dependency ->
                    var target = dependency.targetClass.array ? dependency.targetClass.baseComponentType : dependency.targetClass
                    var name = target.fullName
                    boolean allowed = name.startsWith('java.') || name.startsWith('javax.crypto.') || name.startsWith('sprouts.') || target.packageName == 'dev.cli' || target.primitive
                    if (!allowed) unlisted << "${type.simpleName} -> ${name}"
                }
            }

        and: 'the public top-level types of `dev.cli` are listed'
            var exposed = values.findAll { it.enclosingClass.empty && !it.simpleName.contains('\$') }
                                .findAll { it.simpleName != 'package-info' }
                                .findAll { it.modifiers.contains(JavaModifier.PUBLIC) }*.simpleName

        then: 'nothing else is used, and the public top-level types are exactly those in `VALUE_API`'
            unlisted.isEmpty()
            exposed.sort() == VALUE_API.sort()
    }

    def 'The #protocol server, `#name`, exposes one type, and uses nothing of the engine but the client API in `dev.lamp`'() {
        reportInfo """
            The AG-UI server lets chat clients talk to a lamp's agent, and the ACP server lets
            editors do so. Each is a client of the lamp's session like any other program: it reaches the agent
            through `dev.lamp`, the API that other programs use too. Were it to import the engine,
            `dev.oillamp`, it could bypass that API, and the API would no longer be proven
            sufficient for a chat protocol.

            The engine, in turn, does not compile against the server: it loads the server's one
            public class, `${only}`, by name. So neither side can come to depend on the other's
            internals by accident. Everything else in the package is package-private, so nothing
            outside it can rely on it either.
        """
        given: 'the classes of the server'
            var server = new ClassFileImporter().importPackages(name).findAll { it.packageName == name }
            assert !server.isEmpty()

        when: 'every dependency of a class in `#name` on the engine, and of the engine on `#name`, is collected'
            var reaching = [] as Set
            server.each { type ->
                type.directDependenciesFromSelf.each { dependency ->
                    if (dependency.targetClass.packageName == 'dev.oillamp')
                        reaching << "\${type.simpleName} -> \${dependency.targetClass.simpleName}"
                }
            }
            code.findAll { it.packageName == 'dev.oillamp' }.each { type ->
                type.directDependenciesFromSelf.each { dependency ->
                    if (dependency.targetClass.packageName == name)
                        reaching << "\${type.simpleName} -> \${dependency.targetClass.simpleName}"
                }
            }

        and: 'the public top-level types of `#name` are listed'
            var exposed = server.findAll { it.enclosingClass.empty && it.modifiers.contains(JavaModifier.PUBLIC) }*.simpleName

        then: 'there is no such dependency either way, and the only public type is `#only`'
            reaching.isEmpty()
            exposed == [only]

        where:
            protocol | name       | only
            'AG-UI'  | 'dev.agui' | 'AgUiServer'
            'ACP'    | 'dev.acp'  | 'AcpServer'
    }

    def 'Genies uses oillamp the way any application must: through dev.lamp alone'() {
        reportInfo """
            Genies, the chat app in `dev.gui`, is the test of the embedding API on a real
            application, so it may use only what any other application can: `dev.lamp`. If it
            reached into the engine, the API could be missing something without anyone noticing.
            And the engine knows nothing of Genies.
        """
        given:
            JavaClasses genies = new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages('dev.gui')

        when:
            var intoTheEngine = [] as Set
            genies.each { type ->
                type.directDependenciesFromSelf.each { dependency ->
                    if (dependency.targetClass.packageName.startsWith('dev.oillamp'))
                        intoTheEngine << "${type.simpleName} -> ${dependency.targetClass.simpleName}"
                }
            }
            var intoGenies = [] as Set
            code.each { type ->
                type.directDependenciesFromSelf.each { dependency ->
                    if (dependency.targetClass.packageName.startsWith('dev.gui'))
                        intoGenies << "${type.simpleName} -> ${dependency.targetClass.simpleName}"
                }
            }

        then:
            genies.size() > 20
            intoTheEngine.isEmpty()
            intoGenies.isEmpty()
    }

    def 'Genies leaves the agent\'s own files to the engine'() {
        reportInfo """
            Which agent runs in a lamp, and where it keeps its settings and instructions, is the
            engine's business. Genies gives the lamp the model and the genie's instructions with
            `LampDirectory.model` and `LampDirectory.instructions`, and the engine writes them
            into pi's files in the agent's home, never through a link the agent may have planted
            there. A Genies that wrote those files itself would break when pi changes its layout,
            and would have to be as careful with links as the engine is.

            Writing a file is no dependency between classes, so this rule is checked in the
            source: no file of Genies names pi's directory, its instructions file, or the keys of
            its default model.
        """
        given: 'what only code that knows pi\'s files would write'
            var piOwn = ['.pi/', 'APPEND_SYSTEM', 'defaultModel', 'defaultProvider']

        when:
            var naming = []
            Files.walk(Path.of('src/gui/java')).withCloseable { files ->
                files.filter { it.toString().endsWith('.java') }.each { file ->
                    var text = Files.readString(file)
                    piOwn.findAll { text.contains(it) }.each { naming << "${file.fileName} names ${it}" }
                }
            }

        then:
            naming.isEmpty()
    }

    def 'No public method takes or returns a type that is not public'() {
        reportInfo """
            A small public API is not small if one of its methods returns an internal type: the
            caller can then reach everything that type touches, and the freedom to change it is
            gone without anyone deciding to give it up.

            So every parameter type and return type of every public method must itself be public:
            one of the public types, one of their nested types, or something from the JDK or a
            library.
        """
        when: 'every public method of the public types is checked for parameter and return types that are not public'
            var leaks = []
            // By package as well as name: a dev.lamp type may share its name with an internal one.
            code.findAll { (it.packageName == 'dev.oillamp' && it.simpleName in ENGINE_API)
                        || (it.packageName == 'dev.lamp' && it.simpleName in EMBEDDING_API)
                        || (it.packageName == 'dev.cli' && it.simpleName in VALUE_API) }.each { type ->
                type.methods.findAll { it.modifiers.contains(JavaModifier.PUBLIC) }.each { method ->
                    (method.rawParameterTypes + [method.rawReturnType]).each { used ->
                        if (used.packageName in ['dev.oillamp', 'dev.lamp', 'dev.cli'] && !used.modifiers.contains(JavaModifier.PUBLIC))
                            leaks << "${type.simpleName}.${method.name} exposes ${used.simpleName}"
                    }
                }
            }

        then: 'there is none'
            leaks.isEmpty()
    }

    def 'A type that is not public declares nothing `public`, except where Java demands it'() {
        reportInfo """
            A `public` method of a package-private class cannot be called from another package, so
            the word changes nothing for the compiler. It does change what a reader believes: the
            method looks like a promise to callers outside, and one hesitates to rename or remove
            it. And if the class itself ever became public, all those methods would become part of
            the API at once, without anyone having chosen them.

            So `public` is kept for what really is public, in the engine as well as in `dev.lamp`,
            `dev.cli` and the AG-UI server. Java leaves no choice in a few places, and these are not
            counted: a method that overrides or implements one of a supertype, the accessors of a
            record, the constants, `values()` and `valueOf` of an enum, and whatever is declared
            in an interface, together with the constructors of the records nested there.
        """
        given: 'every type that is neither public API nor nested in a type that is'
            var server = new ClassFileImporter().importPackages('dev.agui', 'dev.acp')
            var internal = (code.toList() + server.toList()).findAll {
                !(outermostNameOf(it) in PUBLIC_API + ['AgUiServer', 'AcpServer']) && it.simpleName != 'package-info'
            }
            assert internal.any { it.packageName == 'dev.oillamp' }
            assert internal.any { it.packageName == 'dev.agui' }
            assert internal.any { it.packageName == 'dev.acp' }

        when: 'what each of them declares `public` of its own accord is collected'
            var needless = internal.collectMany { type ->
                var name = type.fullName
                var isPublic = { it.modifiers.contains(JavaModifier.PUBLIC) }
                var found = []
                if (isPublic(type) && !(type.enclosingClass.present && type.enclosingClass.get().interface))
                    found << "the type ${name}"
                if (!type.interface) {
                    if (!isPublic(type))
                        found.addAll(type.constructors.findAll(isPublic).collect { "a constructor of ${name}" })
                    found.addAll(type.fields.findAll(isPublic)
                            .findAll { !(type.enum && it.rawType == type) }
                            .collect { "${name}.${it.name}" })
                    found.addAll(type.methods.findAll(isPublic)
                            .findAll { !isDemandedByJava(it) }
                            .collect { "${name}.${it.name}()" })
                }
                return found
            }

        then: 'there is none'
            needless.isEmpty()
    }

    def 'Only the classes listed here may use files, processes, threads, `System` or `SecureRandom`'() {
        reportInfo """
            Oillamp's logic, such as which packages to install, whether a directory may become a
            lamp, which recordings to delete, and what the plan is, lives in pure functions. They
            take plain values and return a result, and never read a file or start a process
            themselves. The I/O happens in a small set of classes, listed below as `allowed`.
            Those gather the inputs, and carry out the result.

            This separation is what lets the scenarios test broken machines, dangerous directories
            and malformed configuration with plain values, without installing anything or starting
            a container. Nothing reports when it is broken: a planner that calls
            `Files.readString` still compiles and still works, but can no longer be tested that
            way.

            So this scenario scans every class outside the `allowed` list, and fails if one
            depends directly on `Files`, `ProcessBuilder`, `Process`, `Thread`, `System` or
            `SecureRandom`. If a class really is a new I/O boundary, add it to `allowed`, with a
            comment that says what it touches, and which pure class makes its decisions.
        """
        given: 'the classes whose job is to touch the outside world'
            var allowed = ['RealMachine', 'SimulatedMachine', 'FilesystemUtil', 'LampLock', 'HostProbeUtil',
                           'StepRunnerUtil', 'LampDirSetupUtil', 'HostPhase', 'CommandExecutionUtil', 'ConsoleRenderer',
                           'OilLamp', 'Machine', 'InternalLampUtil',
                           // A workspace mount reads the saved source and inspects the paths
                           // under the startup lock. StepRunnerUtil writes the setting.
                           'WorkspaceMount',
                           // The session. These three bind sockets, move bytes between them
                           // and start the windows. They decide nothing: every decision a
                           // session makes is SessionMachine's.
                           'Supervisor', 'Relay', 'Control',
                           // Starts OpenCode in the sandbox and waits for its pairing endpoint.
                           'OpenCodeWebUtil',
                           // The application that started an embedded session: reads the engine's
                           // standard input on a thread of its own, and interrupts the thread that
                           // starts the sandbox. What the end of the input means, before the
                           // session runs and after, is CommandExecutionUtil's and Supervisor's.
                           'ApplicationWatch',
                           // The egress proxy: sockets, DNS and byte copying. Whether a
                           // connection is allowed is decided by NetworkPolicyUtil, a pure function.
                           'Egress',
                           // The lamp's history: reads the agent's home and writes git
                           // objects, as FilesystemUtil does the lamp's other files. What a
                           // snapshot looks like is decided by GitObjectUtil, which is pure.
                           'History',
                           // The agent the session holds, and the runs that wake it: a process
                           // in the sandbox, and threads that wait for it. What a run's
                           // prompt says is decided by WakePromptUtil, and the rules of the
                           // schedule by Schedule, which are both pure.
                           'Harness', 'AgentRunner',
                           // The agent's background tasks: a process in the sandbox each, and a
                           // thread that waits for it to end. What the agent reads about them is
                           // decided by BackgroundTaskTextUtil, which is pure.
                           'BackgroundTasks',
                           // An application's handle on a lamp: starts the engine's process
                           // and reads its output. It decides nothing about the sandbox.
                           // LampLauncher is how it starts that process, and the commands
                           // it runs in the sandbox, and can be replaced. LampClient
                           // starts and joins a session, and finds out whether one runs.
                           'Lamp', 'LampLauncher', 'LampClient',
                           // Finds the engine's own files for `Lamp`: its Java runtime and jars. It copies
                           // them out of an AppImage, whose files are gone once its program ends.
                           'InternalEngineFilesUtil',
                           // Opens, extends and deletes files in the agent's home for `Lamp`, as
                           // FilesystemUtil does for the engine, without following a link the agent
                           // may have put there. What is written is InternalPiSessionFileUtil's.
                           'InternalAgentHomeUtil',
                           // Writes what a program attaches from memory where the session can take it
                           // from, and deletes it again.
                           'InternalAttachmentHandoverUtil',
                           // Keeps the conversations `Lamp` has read, and looks at pi's files only to
                           // tell whether they are as they were. Reading one is InternalAgentHomeUtil's,
                           // and what its lines mean InternalPiSessionFileUtil's.
                           'InternalConversationCache',
                           // Runs the engine commands of a program inside the session, such as
                           // the AG-UI server, on threads of the session's process, behind
                           // pipes, each against a RedirectedMachine: the session's Machine with
                           // the command's own standard input. What a command does is decided as
                           // for any other command.
                           'InProcessLauncher', 'RedirectedMachine',
                           // Supervised host access. HostMcp binds the socket the sandbox asks
                           // on and keeps its connections, as Control does; what to do with one
                           // message is its pure HostMcp.decide. HostAccess touches the host once a
                           // request is allowed, and decides nothing itself: what a request means is
                           // HostTool, what the model is asked and how its answer is read is
                           // HostAccessChecker, where a path really goes is HostPaths (which reads
                           // nothing but the resolution of a path), and the effects are
                           // HostAccessTools.
                           'HostMcp', 'HostAccess', 'HostAccessTools', 'HostPaths', 'HostAccessChecker'] as Set

        and: 'the things only they may use'
            var effects = ['java.nio.file.Files', 'java.lang.ProcessBuilder', 'java.lang.Process',
                           'java.security.SecureRandom', 'java.lang.Thread', 'java.lang.System']

        when: 'every class outside `allowed` is checked for those dependencies, a nested class under the name of the class it is in'
            var offenders = [] as Set
            code.findAll { !(outermostNameOf(it) in allowed) }.each { type ->
                type.directDependenciesFromSelf.each { dependency ->
                    if (dependency.targetClass.fullName in effects)
                        offenders << "${type.simpleName} -> ${dependency.targetClass.simpleName}"
                }
            }

        then: 'no decision-making class reaches for an effect'
            offenders.isEmpty()
    }

    /** Whether Java allows a method no other visibility than `public`, or writes it itself. */
    private static boolean isDemandedByJava(method) {
        var type = method.owner
        int parameters = method.rawParameterTypes.size()
        if (method.modifiers.contains(JavaModifier.SYNTHETIC)) return true
        if (type.enum && method.name in ['values', 'valueOf']) return true
        if (type.record && parameters == 0 && type.fields.any { it.name == method.name }) return true
        // By name and number of parameters, because a type parameter of the supertype has another
        // raw type there than in the method that implements it.
        (type.allRawSuperclasses + type.allRawInterfaces).any { supertype ->
            supertype.methods.any { it.name == method.name && it.rawParameterTypes.size() == parameters }
        }
    }

    /**
     *  The name of the top-level class a type lives in. A helper nested inside an allowed class
     *  is part of that class's job - ArchUnit reports it under its own short name, which would
     *  otherwise make every private inner worker look like a new offender.
     */
    private static String outermostNameOf(type) {
        var outer = type
        while (outer.enclosingClass.present) outer = outer.enclosingClass.get()
        outer.simpleName
    }
}
