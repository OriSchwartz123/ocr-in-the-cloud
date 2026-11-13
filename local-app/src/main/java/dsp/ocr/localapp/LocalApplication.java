package dsp.ocr.localapp;

import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.SettingsLoader;
import java.io.PrintStream;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Entry point of the local application (the client). In this change it only validates its input (design D7). */
public final class LocalApplication {
    private static final Logger LOG = LoggerFactory.getLogger(LocalApplication.class);

    /** Relative to the working directory: the run commands start at the repository root. */
    static final Path SETTINGS_FILE = Path.of("config", "app.properties");

    private LocalApplication() {
    }

    public static void main(String[] args) {
        System.exit(run(args, SETTINGS_FILE, System.err));
    }

    /** Returns the exit status: 0 on success, 1 on an argument or settings error. Tests call this directly. */
    static int run(String[] args, Path settingsFile, PrintStream err) {
        // Arguments first, then settings, and only then any other work (spec local-application).
        LocalAppArguments arguments;
        try {
            arguments = LocalAppArguments.parse(args);
        } catch (LocalAppArguments.ArgumentException e) {
            err.println("Error: " + e.getMessage());
            err.println(LocalAppArguments.USAGE);
            return 1;
        }
        Settings settings;
        try {
            settings = SettingsLoader.fromFile(settingsFile);
        } catch (SettingsException e) {
            err.println("Settings error: " + e.getMessage());
            return 1;
        }
        LOG.info("arguments: {}", arguments);
        LOG.info("settings: {}", settings);
        return 0;
    }
}
