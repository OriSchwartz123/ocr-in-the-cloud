package dsp.ocr.localapp;

import java.nio.file.Files;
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

    /** Validates in this order: the count, the fifth argument, the two n values, the input file. */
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
        return new LocalAppArguments(input, args[1], managerClientsN, workerFilesN, terminate);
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
