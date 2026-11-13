package dsp.ocr.manager;

import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.SettingsLoader;
import java.io.PrintStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Entry point of the manager. Its settings come from its command-line arguments, never from a file (design D7). */
public final class Manager {
    private static final Logger LOG = LoggerFactory.getLogger(Manager.class);

    private Manager() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.err));
    }

    /** Returns the exit status: 0 on success, 1 on a settings error. Tests call this directly. */
    static int run(String[] args, PrintStream err) {
        Settings settings;
        try {
            settings = SettingsLoader.fromArguments(args);
        } catch (SettingsException e) {
            err.println("Settings error: " + e.getMessage());
            return 1;
        }
        LOG.info("settings: {}", settings);
        return 0;
    }
}
