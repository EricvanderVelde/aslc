package asl;

import asl.ast.Span;
import asl.codegen.BridgeGenerator;
import asl.codegen.CppGenerator;
import asl.codegen.CppGenerator.InlineMode;
import asl.codegen.Diagrams;
import asl.codegen.ModelGenerator;
import asl.codegen.SystemGenerator;
import asl.frontend.Diagnostic;
import asl.frontend.Diagnostic.Severity;
import asl.frontend.Frontend;
import asl.lsp.AslLanguageServer;
import asl.model.Bridge;
import asl.model.BridgeParser;
import asl.model.Model;
import asl.model.ModelFiles;
import asl.model.ModelParser;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Command line entry point. */
public final class Main {
    private static final String USAGE = """
            Usage: aslc [options] FILE...
                   aslc diagrams [options] FILE...
                   aslc lsp

            Translates ASL files to C++23. Each file becomes one function in FILE.cpp.
            A model (.slm file) becomes FILE.hpp, with a class for every object, and FILE.cpp, with
            the actions of all states and operations. A bridge between two models (.slb file) becomes
            FILE.hpp and FILE.cpp too, with a function that connects the domains.

            ASL files are checked against the .slm file in the same directory, or in the nearest
            directory above it. The actions of an object are in a directory with its name or key
            letters, which tells aslc what 'this' is. The action of a state or operation is in
            NAME.asl in that directory; that of a domain operation is next to the .slm file.

            'aslc diagrams' writes FILE-diagrams.md for each model: Markdown with diagrams of the events
            between objects and the states of each object. With --system NAME and bridges it also writes
            NAME-diagrams.md, with the events and questions between all domains. The other options for it
            are -o, -d, --check and --verbose.

            'aslc lsp' starts a language server on standard input and output.

            Options:
              -o FILE             write to FILE ('-' for standard output); one input only
              -d DIR              write the output files to DIR (default: current directory)
              --header            also write a .hpp file that declares the function
              --namespace NAME    C++ namespace (default: asl_actions; for a model its domain key,
                                  and for a bridge its name, both in lowercase)
              --model FILE        check against this model
              --no-model          do not look for a model
              --object NAME       the object that 'this' is an instance of
              --system NAME       also write NAME.hpp, with a class that contains all given domains and
                                  connects them with the given bridges
              --function NAME     C++ function name (default: from the file name); one input only
              --inline MODE       $INLINE sections: 'verbatim' (default) or 'comment'
              --debug             let a debugger show the ASL instead of the C++ code
              --check             report problems without writing files
              -v, --verbose       also report hints, such as the inputs of an action
              -h, --help          show this text
            """;

    private static final String CPP_NAME = "[A-Za-z_][A-Za-z0-9_]*";

    private Main() {}

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("lsp")) {
            System.exit(AslLanguageServer.run(System.in, System.out));
        }
        System.exit(run(args));
    }

    /** Returns 0 on success, 1 if an ASL file has errors and 2 if the command itself is wrong. */
    static int run(String[] args) {
        try {
            return compile(args);
        } catch (UsageException e) {
            System.err.println("aslc: " + e.getMessage());
            return 2;
        } catch (IOException e) {
            System.err.println("aslc: cannot write output: " + e);
            return 2;
        }
    }

    private static final class UsageException extends Exception {
        UsageException(String message) {
            super(message);
        }
    }

    private static int compile(String[] args) throws UsageException, IOException {
        List<Path> files = new ArrayList<>();
        String output = null;
        Path directory = Path.of("");
        String namespace = null;
        Path modelFile = null;
        boolean findModel = true;
        String object = null;
        String function = null;
        String system = null;
        InlineMode inline = InlineMode.VERBATIM;
        boolean header = false;
        boolean check = false;
        boolean diagrams = args.length > 0 && args[0].equals("diagrams");
        boolean debug = false;
        boolean verbose = false;

        for (int i = diagrams ? 1 : 0; i < args.length; i++) {
            switch (args[i]) {
                case "-h", "--help" -> {
                    System.out.print(USAGE);
                    return 0;
                }
                case "-o" -> output = argument(args, i++);
                case "-d" -> directory = Path.of(argument(args, i++));
                case "--namespace" -> namespace = argument(args, i++);
                case "--model" -> modelFile = Path.of(argument(args, i++));
                case "--no-model" -> findModel = false;
                case "--object" -> object = argument(args, i++);
                case "--system" -> system = argument(args, i++);
                case "--function" -> function = argument(args, i++);
                case "--inline" -> {
                    String mode = argument(args, i++);
                    inline = switch (mode) {
                        case "verbatim" -> InlineMode.VERBATIM;
                        case "comment" -> InlineMode.COMMENT;
                        default -> throw new UsageException("unknown inline mode '" + mode + "'");
                    };
                }
                case "--header" -> header = true;
                case "--debug" -> debug = true;
                case "--check" -> check = true;
                case "-v", "--verbose" -> verbose = true;
                default -> {
                    if (args[i].startsWith("-")) {
                        throw new UsageException("unknown option '" + args[i] + "'; see aslc --help");
                    }
                    Path file = Path.of(args[i]);
                    if (files.stream().noneMatch(f -> f.toAbsolutePath().normalize().equals(file.toAbsolutePath().normalize()))) {
                        files.add(file);
                    }
                }
            }
        }
        if (files.isEmpty()) {
            throw new UsageException("no input files; see aslc --help");
        }
        if (files.size() > 1 && (output != null || function != null)) {
            throw new UsageException("-o and --function need exactly one input file");
        }
        if (diagrams) {
            if (header || function != null || namespace != null || debug || inline != InlineMode.VERBATIM || modelFile != null || !findModel
                    || object != null) {
                throw new UsageException("'aslc diagrams' only has the options --system, -o, -d, --check and --verbose");
            }
            return diagrams(files, system, output, directory, check, verbose);
        }
        if (header && "-".equals(output)) {
            throw new UsageException("--header needs an output file");
        }
        if ((namespace != null && !namespace.matches(CPP_NAME + "(::" + CPP_NAME + ")*")) || (function != null && !function.matches(CPP_NAME))) {
            throw new UsageException("invalid C++ name");
        }

        if (system != null) {
            if (!system.matches(CPP_NAME)) {
                throw new UsageException("invalid C++ name");
            }
            if (namespace != null) {
                throw new UsageException("--system and --namespace cannot be used together");
            }
            if (files.stream().noneMatch(Main::isBridge)) {
                throw new UsageException("--system needs the models and bridges of the system");
            }
        }
        if (files.stream().anyMatch(f -> isModel(f) || isBridge(f)) && "-".equals(output)) {
            throw new UsageException("a model or bridge has two output files, so use -d");
        }
        if (files.stream().anyMatch(f -> isModel(f) || isBridge(f)) && output != null && output.endsWith(".cpp")) {
            throw new UsageException("the output file of a model or bridge is the header, for example -o model.hpp");
        }
        // The actions of states and operations are compiled with their model, so do not generate them twice.
        files.sort(java.util.Comparator.comparing(f -> !isModel(f)));
        Set<Path> done = new HashSet<>();
        Set<Path> inputs = new HashSet<>();
        files.forEach(f -> inputs.add(f.toAbsolutePath().normalize()));

        int status = 0;
        boolean verboseMessages = verbose;
        Map<Path, Path> written = new HashMap<>();
        Map<Path, ModelParser.Result> models = new HashMap<>();
        Map<Path, Bridge> bridges = new LinkedHashMap<>();
        for (Path file : files) {
            if (done.contains(file.toAbsolutePath().normalize())) {
                continue;
            }
            if (isBridge(file)) {
                BridgeParser.Result bridge = BridgeParser.parse(read(file), path -> referencedModel(file.resolveSibling(path), models, verboseMessages));
                print(file, bridge.diagnostics(), verbose);
                if (bridge.hasErrors()) {
                    status = 1;
                    continue;
                }
                bridges.put(file, bridge.bridge());
                if (!check) {
                    Path target = output != null ? Path.of(output) : directory.resolve(stem(file) + ".hpp");
                    Path source = target.resolveSibling(stem(target) + ".cpp");
                    String space = namespace != null ? namespace : BridgeGenerator.defaultNamespace(bridge.bridge());
                    write(target, file, BridgeGenerator.generate(bridge.bridge(), file.toString(), space), written);
                    write(source, file, BridgeGenerator.generateSource(bridge.bridge(), file.toString(), target.getFileName().toString(),
                            source.toString(), space, inline, debug), written);
                }
                continue;
            }
            boolean isModel = isModel(file);
            Path itsModel = isModel ? file : modelFile;
            if (itsModel == null && findModel) {
                List<Path> found = ModelFiles.find(file);
                if (found.size() > 1) {
                    throw new UsageException(file + ": choose one of these models with --model: " + found);
                }
                itsModel = found.isEmpty() ? null : found.getFirst();
            }
            ModelParser.Result model = null;
            if (itsModel != null) {
                Path key = itsModel.toAbsolutePath().normalize();
                model = models.get(key);
                if (model == null) {
                    model = ModelParser.parse(read(itsModel));
                    models.put(key, model);
                    print(itsModel, model.diagnostics(), verbose);
                }
                if (model.hasErrors()) {
                    status = 1;
                    continue;
                }
            }
            Frontend.Result result = null;
            List<ModelGenerator.Action> actions = List.of();
            boolean actionsHaveErrors = false;
            if (isModel) {
                actions = actions(file, model.model(), inputs, done, verbose);
                actionsHaveErrors = actions.stream().anyMatch(a -> a.program().hasErrors());
                for (Model.Operation operation : model.model().allOperations()) {
                    if (!operation.external() && actions.stream().noneMatch(a -> a.operation() == operation)) {
                        Span span = operation.span();
                        print(file, List.of(new Diagnostic(Severity.WARNING, operation + " has no action; it belongs in "
                                + (operation.object() == null ? "" : operation.object() + "/") + operation.name() + ".asl", span)), verbose);
                    }
                }
            } else {
                Frontend.ModelContext context = null;
                if (model != null) {
                    if (object != null && model.model().objectByNameOrKey(object) == null) {
                        throw new UsageException("the model has no object '" + object + "'");
                    }
                    context = ModelFiles.context(file, itsModel, model.model(),
                            object == null ? null : model.model().objectByNameOrKey(object).name());
                }
                if (context != null && context.operation() != null && !check) {
                    throw new UsageException(file + " is the action of operation " + context.operation() + ", so compile " + itsModel + " instead");
                }
                result = Frontend.analyze(read(file), context);
                print(file, result.diagnostics(), verbose);
            }
            if (actionsHaveErrors || (result != null && result.hasErrors())) {
                status = 1;
                continue;
            }
            if (check) {
                continue;
            }
            String stem = stem(file);
            Path target = output != null ? Path.of(output) : directory.resolve(stem + (isModel ? ".hpp" : ".cpp"));
            var options = new CppGenerator.Options(file.toString(), target.toString(), namespace != null ? namespace : "asl_actions",
                    function != null ? function : CppGenerator.functionName(stem), inline, debug);
            String modelNamespace = namespace != null || !isModel ? namespace : ModelGenerator.defaultNamespace(model.model());
            String code = isModel
                    ? ModelGenerator.generate(model.model(), file.toString(), modelNamespace)
                    : CppGenerator.generate(result, options);
            if ("-".equals(output)) {
                System.out.print(code);
                continue;
            }
            write(target, file, code, written);
            if (isModel) {
                Path source = target.resolveSibling(stem(target) + ".cpp");
                write(source, file, ModelGenerator.generateSource(model.model(), file.toString(),
                        target.getFileName().toString(), source.toString(), modelNamespace, actions, inline, debug), written);
            }
            if (header && !isModel) {
                write(target.resolveSibling(stem(target) + ".hpp"), file, CppGenerator.header(options), written);
            }
        }
        if (system != null && status == 0) {
            String code = system(system, files, models, bridges);
            if (!check) {
                write(directory.resolve(system + ".hpp"), Path.of("--system " + system), code, written);
            }
        }
        return status;
    }

    /**
     * Reads the actions of all states and operations, and reports their problems.
     *
     * @param inputs the files that are compiled, also if they are not the action of a state or operation
     * @param done   gets the actions
     */
    private static List<ModelGenerator.Action> actions(Path file, Model model, Set<Path> inputs, Set<Path> done, boolean verbose)
            throws UsageException, IOException {
        List<ModelGenerator.Action> actions = new ArrayList<>();
        for (Path action : ModelFiles.actions(file, model)) {
            // Messages are easier to read with a path like the one of the model.
            Path directoryOfModel = file.toAbsolutePath().normalize().getParent();
            Path shown = file.getParent() == null ? directoryOfModel.relativize(action)
                    : file.getParent().resolve(directoryOfModel.relativize(action));
            Frontend.ModelContext context = ModelFiles.context(action, file, model, null);
            if (context.state() == null && context.operation() == null) {
                // Probably a mistake in the name, unless it is compiled as an action of its own.
                if (!inputs.contains(action)) {
                    System.err.println(shown + ": warning: not compiled, because " + context.self() + " has no state or operation '"
                            + action.getFileName().toString().replaceFirst("\\.asl$", "") + "'");
                }
                continue;
            }
            Frontend.Result program = Frontend.analyze(read(action), context);
            var next = new ModelGenerator.Action(context.self(), context.state(), context.operation(), program, shown.toString());
            for (ModelGenerator.Action other : actions) {
                if (next.isSameAs(other)) {
                    throw new UsageException(other.sourceName() + " and " + shown + " are both the action of " + next);
                }
            }
            print(shown, program.diagnostics(), verbose);
            actions.add(next);
            done.add(action);
        }
        return actions;
    }

    private static int diagrams(List<Path> files, String system, String output, Path directory, boolean check, boolean verbose)
            throws UsageException, IOException {
        boolean hasBridges = files.stream().anyMatch(Main::isBridge);
        if (!files.stream().allMatch(f -> isModel(f) || isBridge(f))) {
            throw new UsageException("'aslc diagrams' needs models and bridges");
        }
        if (hasBridges != (system != null)) {
            throw new UsageException("the diagram of a system needs --system NAME, and the models and bridges of the system");
        }
        if (system != null && output != null) {
            throw new UsageException("a system has several diagrams, so use -d");
        }
        int status = 0;
        Map<Path, Path> written = new HashMap<>();
        Map<Path, ModelParser.Result> models = new HashMap<>();
        Map<Path, Bridge> bridges = new LinkedHashMap<>();
        Map<Model, List<ModelGenerator.Action>> actions = new java.util.IdentityHashMap<>();
        for (Path file : files) {
            if (isBridge(file)) {
                BridgeParser.Result bridge = BridgeParser.parse(read(file), path -> referencedModel(file.resolveSibling(path), models, verbose));
                print(file, bridge.diagnostics(), verbose);
                status = bridge.hasErrors() ? 1 : status;
                bridges.put(file, bridge.bridge());
                continue;
            }
            ModelParser.Result model = models.get(file.toAbsolutePath().normalize());
            if (model == null) {
                model = ModelParser.parse(read(file));
                models.put(file.toAbsolutePath().normalize(), model);
                print(file, model.diagnostics(), verbose);
            }
            if (model.hasErrors()) {
                status = 1;
                continue;
            }
            List<ModelGenerator.Action> its = actions(file, model.model(), Set.of(), new HashSet<>(), verbose);
            if (its.stream().anyMatch(a -> a.program().hasErrors())) {
                status = 1;
                continue;
            }
            actions.put(model.model(), its);
            String text = Diagrams.generate(model.model(), file.toString(), its);
            if (check) {
                continue;
            }
            if ("-".equals(output)) {
                System.out.print(text);
            } else {
                write(output != null ? Path.of(output) : directory.resolve(stem(file) + "-diagrams.md"), file, text, written);
            }
        }
        if (system != null && status == 0) {
            List<Model> domains = domains(files, models, bridges);
            String text = Diagrams.generateSystem(system, domains, domains.stream().map(actions::get).toList(), List.copyOf(bridges.values()));
            if (!check) {
                write(directory.resolve(system + "-diagrams.md"), Path.of("--system " + system), text, written);
            }
        }
        return status;
    }

    /** A message can have an id. The other names with a meaning of their own, operation and event, are keywords in a model. */
    private static void checkMessages(Model model) throws UsageException {
        for (Model.Operation operation : model.operations().values()) {
            if (operation.isInterface() && operation.inputs().stream().anyMatch(p -> p.name().equals("id"))) {
                throw new UsageException("interface operation " + operation + " of a system cannot have an input 'id'");
            }
        }
    }

    /** The models of a system, in the order of the files. */
    private static List<Model> domains(List<Path> files, Map<Path, ModelParser.Result> models, Map<Path, Bridge> bridges) throws UsageException {
        Map<String, Model> domains = new LinkedHashMap<>();
        for (Path file : files) {
            if (isModel(file)) {
                Model model = models.get(file.toAbsolutePath().normalize()).model();
                Model other = domains.put(model.domain(), model);
                if (other != null) {
                    throw new UsageException("the system has two domains " + model.domain());
                }
            }
        }
        for (var entry : bridges.entrySet()) {
            for (Bridge.Domain domain : entry.getValue().domains()) {
                if (domains.get(domain.key()) != domain.model()) {
                    throw new UsageException("the system needs the model of domain " + domain.key() + ", which " + entry.getKey() + " uses");
                }
            }
        }
        return List.copyOf(domains.values());
    }

    private static String system(String name, List<Path> files, Map<Path, ModelParser.Result> models, Map<Path, Bridge> bridges)
            throws UsageException {
        List<Model> domains = domains(files, models, bridges);
        List<SystemGenerator.Domain> contexts = new ArrayList<>();
        for (Path file : files) {
            if (isModel(file)) {
                Model model = models.get(file.toAbsolutePath().normalize()).model();
                List<Model.Event> messages = model.objects().values().stream().flatMap(o -> o.events().values().stream())
                        .filter(e -> e.external() && bridges.values().stream().noneMatch(b -> b.events().stream()
                                .anyMatch(m -> m.event() == e))).toList();
                checkMessages(model);
                contexts.add(new SystemGenerator.Domain(model, stem(file) + ".hpp", ModelGenerator.defaultNamespace(model), messages));
            }
        }
        Map<String, String> functions = new HashMap<>(Map.of("System", "the class itself"));
        for (Model model : domains) {
            for (Model.Operation operation : model.operations().values()) {
                String other = operation.isInterface() ? functions.put(operation.name(), "an interface operation of " + model.domain()) : null;
                if (other != null) {
                    throw new UsageException("the system cannot have the interface operation " + operation + ", because that name is also " + other);
                }
            }
        }
        List<SystemGenerator.Connection> connections = new ArrayList<>();
        for (var entry : bridges.entrySet()) {
            Bridge bridge = entry.getValue();
            connections.add(new SystemGenerator.Connection(bridge.name(), stem(entry.getKey()) + ".hpp", BridgeGenerator.defaultNamespace(bridge),
                    bridge.domains().get(0).key(), bridge.domains().get(1).key()));
        }
        return SystemGenerator.generate(name, contexts, connections);
    }

    /** The name of a file without its extension. */
    private static String stem(Path file) {
        return file.getFileName().toString().replaceFirst("(?<=.)\\.[^.]*$", "");
    }

    /** @param written the input file per output file so far */
    private static void write(Path target, Path file, String code, Map<Path, Path> written) throws UsageException, IOException {
        Path other = written.put(target, file);
        if (other != null) {
            throw new UsageException(other + " and " + file + " have the same output file " + target);
        }
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.writeString(target, code);
    }

    /** The model that a bridge refers to; null if it cannot be read. */
    private static ModelParser.Result referencedModel(Path file, Map<Path, ModelParser.Result> models, boolean verbose) {
        return models.computeIfAbsent(file.toAbsolutePath().normalize(), key -> {
            try {
                ModelParser.Result model = ModelParser.parse(Files.readString(key));
                print(file, model.diagnostics(), verbose);
                return model;
            } catch (IOException e) {
                return null;
            }
        });
    }

    private static boolean isBridge(Path file) {
        return file.toString().endsWith(BridgeParser.EXTENSION);
    }

    private static boolean isModel(Path file) {
        return file.toString().endsWith(ModelFiles.EXTENSION);
    }

    private static String read(Path file) throws UsageException {
        try {
            return Files.readString(file);
        } catch (NoSuchFileException e) {
            throw new UsageException(file + ": no such file");
        } catch (CharacterCodingException e) {
            throw new UsageException(file + ": not valid UTF-8");
        } catch (IOException e) {
            throw new UsageException(file + ": cannot be read");
        }
    }

    private static void print(Path file, List<Diagnostic> diagnostics, boolean verbose) {
        for (Diagnostic diagnostic : diagnostics) {
            if (diagnostic.severity() != Severity.HINT || verbose) {
                System.err.printf("%s:%d:%d: %s: %s%n", file, diagnostic.span().startLine() + 1,
                        diagnostic.span().startColumn() + 1, diagnostic.severity().name().toLowerCase(), diagnostic.message());
            }
        }
    }

    private static String argument(String[] args, int option) throws UsageException {
        if (option + 1 >= args.length) {
            throw new UsageException(args[option] + " needs a value");
        }
        return args[option + 1];
    }
}
