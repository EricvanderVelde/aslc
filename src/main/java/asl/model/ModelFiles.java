package asl.model;

import asl.frontend.Frontend.ModelContext;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Finds the model that an ASL file belongs to. */
public final class ModelFiles {
    public static final String EXTENSION = ".slm";

    private ModelFiles() {}

    /**
     * The models in the directory of the file, or in the nearest directory above it that has any. More than one means
     * that it is not clear which one to use.
     */
    public static List<Path> find(Path aslFile) {
        for (Path directory = aslFile.toAbsolutePath().normalize().getParent(); directory != null; directory = directory.getParent()) {
            try (var files = Files.list(directory)) {
                List<Path> models = files.filter(f -> f.toString().endsWith(EXTENSION) && Files.isRegularFile(f)).sorted().toList();
                if (!models.isEmpty()) {
                    return models;
                }
            } catch (IOException | java.io.UncheckedIOException e) {
                // A directory that cannot be read has no usable model.
            }
        }
        return List.of();
    }

    /**
     * What the model says about an ASL file.
     *
     * @param object the object that the file belongs to, or null to derive it from the directory
     */
    public static ModelContext context(Path aslFile, Path modelFile, Model model, String object) {
        String self = object != null ? object : selfObject(aslFile, modelFile, model);
        String name = aslFile.getFileName().toString();
        String stem = name.endsWith(".asl") ? name.substring(0, name.length() - ".asl".length()) : name;
        Path directory = aslFile.toAbsolutePath().normalize().getParent();
        Map<String, Model.Operation> operations = self != null ? model.objects().get(self).operations()
                : directory.equals(modelFile.toAbsolutePath().normalize().getParent()) ? model.operations() : Map.of();
        for (Model.Operation operation : operations.values()) {
            if (operation.name().equals(stem) && !operation.external()) {
                return new ModelContext(model, operation.hasInstance() ? self : null, null, operation);
            }
        }
        return new ModelContext(model, self, self != null && model.objects().get(self).states().containsKey(stem) ? stem : null, null);
    }

    /**
     * The ASL files in the directories of objects with states or operations, and those of domain operations.
     * {@link #context} tells what a file is the action of, if anything. Leaves out other domains.
     */
    public static List<Path> actions(Path modelFile, Model model) throws IOException {
        List<Path> result = new ArrayList<>();
        Path root = modelFile.toAbsolutePath().normalize().getParent();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                if (directory.equals(root)) {
                    return FileVisitResult.CONTINUE;
                }
                if (directory.getFileName().toString().startsWith(".")) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                try (var files = Files.list(directory)) {
                    return files.anyMatch(f -> f.toString().endsWith(EXTENSION)) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (file.toString().endsWith(".asl")) {
                    String self = selfObject(file, modelFile, model);
                    if (self != null ? model.objects().get(self).hasActions() : context(file, modelFile, model, null).operation() != null) {
                        result.add(file);
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        result.sort(null);
        return result;
    }

    /**
     * The object that {@code this} refers to: the actions of an object are in a directory with its name or key letters.
     * Returns null if there is no such directory between the file and the model.
     */
    public static String selfObject(Path aslFile, Path modelFile, Model model) {
        Path root = modelFile.toAbsolutePath().normalize().getParent();
        Path directory = aslFile.toAbsolutePath().normalize().getParent();
        while (directory != null && !directory.equals(root) && directory.getFileName() != null) {
            Model.ObjectType object = model.objectByNameOrKey(directory.getFileName().toString());
            if (object != null) {
                return object.name();
            }
            directory = directory.getParent();
        }
        return null;
    }
}
