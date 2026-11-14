package dsp.ocr.localapp;

import dsp.ocr.common.InputFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * The command line of the local application:
 * {@code inputFileName outputFileName manager-clients-n worker-files-n [terminate]}.
 */
public record LocalAppArguments(Path inputFile, String outputFile, int managerClientsN, int workerFilesN,
                                boolean terminate) {

    public static final String USAGE =
            "Usage: java -jar local-app.jar inputFileName outputFileName manager-clients-n worker-files-n [terminate]";

    /** The arguments are wrong. The message says which one and why. */
    public static class ArgumentException extends RuntimeException {
        public ArgumentException(String message) {
            super(message);
        }
    }

    /**
     * Validates in this order: the count, the fifth argument, the two n values, the input file (it exists, and it has at
     * least one line that is not blank), the output file.
     */
    public static LocalAppArguments parse(String[] args) {
        if (args.length < 4 || args.length > 5) {
            throw new ArgumentException("expected 4 or 5 arguments but got " + args.length);
        }
        boolean terminate = false;
        if (args.length == 5) {
            if (!"terminate".equals(args[4])) {
                throw new ArgumentException("the fifth argument must be exactly 'terminate' but was '" + args[4] + "'");
            }
            terminate = true;
        }
        int managerClientsN = positiveInt("manager-clients-n", args[2]);
        int workerFilesN = positiveInt("worker-files-n", args[3]);
        Path input = Path.of(args[0]);
        if (!Files.isRegularFile(input) || !Files.isReadable(input)) {
            throw new ArgumentException("input file '" + args[0] + "' does not exist or is not a readable file");
        }
        checkHasLinks(input, args[0]);
        checkOutputFile(input, args[1]);
        return new LocalAppArguments(input, args[1], managerClientsN, workerFilesN, terminate);
    }

    /**
     * An input file with no line that is not blank would be a whole run on AWS for nothing, so it is rejected here, before
     * any call to AWS (0023). The rule of what a line is, is the manager's, from the shared module; the client only asks
     * whether there is a line and never uses the numbers (0017). A line that is not valid UTF-8 counts: the manager gives it an error line.
     */
    private static void checkHasLinks(Path input, String name) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(input);
        } catch (IOException e) {
            throw new ArgumentException("input file '" + name + "' cannot be read: " + e.getMessage());
        }
        if (InputFile.parse(bytes).isEmpty()) {
            throw new ArgumentException("input file '" + name + "' has no links: it is empty, or has only blank lines");
        }
    }

    /** In this order: not empty, its folder exists, it is not a folder, and it is not the input file (0019, D7). */
    private static void checkOutputFile(Path input, String name) {
        if (name.isEmpty()) {
            throw new ArgumentException("outputFileName must not be empty");
        }
        Path output;
        try {
            output = Path.of(name);
        } catch (InvalidPathException e) {
            throw new ArgumentException("outputFileName '" + name + "' is not a valid path: " + e.getReason());
        }
        // A name with no folder refers to the working directory, which always exists.
        Path folder = output.getParent();
        if (folder != null && !Files.isDirectory(folder)) {
            throw new ArgumentException("the folder '" + folder + "' of outputFileName '" + name + "' does not exist");
        }
        if (Files.isDirectory(output)) {
            throw new ArgumentException("outputFileName '" + name + "' is an existing folder, not a file");
        }
        try {
            // The file system decides whether two names are the same file: './input.txt' is caught too.
            if (Files.exists(output) && Files.isSameFile(input, output)) {
                throw new ArgumentException("outputFileName '" + name + "' is the same file as inputFileName '"
                        + input + "'");
            }
        } catch (IOException e) {
            throw new ArgumentException("cannot compare outputFileName '" + name + "' with inputFileName '" + input
                    + "': " + e.getMessage());
        }
    }

    private static int positiveInt(String name, String text) {
        try {
            int value = Integer.parseInt(text);
            if (value >= 1) {
                return value;
            }
        } catch (NumberFormatException e) {
            // reported below
        }
        throw new ArgumentException(name + " must be a positive integer but was '" + text + "'");
    }
}
