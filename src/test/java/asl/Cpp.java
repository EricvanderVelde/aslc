package asl;

import asl.codegen.CppGenerator;
import asl.codegen.CppGenerator.InlineMode;
import asl.frontend.Frontend;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Helpers to generate C++ and to run the C++ compiler (g++, or the one in the environment variable CXX). */
final class Cpp {
    record Output(int status, String text) {}

    private Cpp() {}

    static String generate(String asl, String function, InlineMode inline) {
        Frontend.Result result = Frontend.analyze(asl, null);
        if (result.hasErrors()) {
            throw new AssertionError(result.diagnostics().toString());
        }
        return CppGenerator.generate(result,
                new CppGenerator.Options(function + ".asl", function + ".cpp", "asl_actions", function, inline, false));
    }

    static Output compile(Path directory, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(System.getenv().getOrDefault("CXX", "g++"), "-std=c++23", "-Wall",
                "-Wextra", "-Werror", "-I" + Path.of("runtime/include").toAbsolutePath()));
        command.addAll(List.of(arguments));
        return run(directory, command);
    }

    static Output run(Path directory, List<String> command) throws IOException, InterruptedException {
        Path log = Files.createTempFile(directory, "output", ".txt");
        int status = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start().waitFor();
        return new Output(status, Files.readString(log));
    }
}
