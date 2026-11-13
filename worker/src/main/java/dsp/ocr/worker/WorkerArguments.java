package dsp.ocr.worker;

import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.SettingsLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The worker's arguments: the six shared settings plus {@code ocr.tessdata=<folder>}, which only the worker knows
 * (decision 0014, design D4). The common module does not know this argument.
 */
public record WorkerArguments(Settings settings, Path tessdata) {
    static final String KEY = "ocr.tessdata";
    private static final String PREFIX = KEY + "=";
    // Letters, digits and . _ : / - \  (the backslash is for a Windows path in local runs).
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9._:/\\\\-]+");

    public static WorkerArguments parse(String[] args) {
        String tessdata = null;
        List<String> rest = new ArrayList<>();
        for (String argument : args) {
            if (argument.startsWith(PREFIX)) {
                if (tessdata != null) {
                    throw new SettingsException("setting '" + KEY + "' is given more than once");
                }
                tessdata = argument.substring(PREFIX.length());
                if (!VALUE.matcher(tessdata).matches()) {
                    throw new SettingsException("setting '" + KEY + "' must be non-empty and contain only letters, digits"
                            + " and . _ : / - \\ but is '" + tessdata + "'");
                }
            } else {
                rest.add(argument); // everything else is a shared setting; unknown keys are still rejected there
            }
        }
        Settings settings = SettingsLoader.fromArguments(rest.toArray(new String[0]));
        if (tessdata == null) {
            throw new SettingsException("missing required setting '" + KEY + "' (the folder of eng.traineddata)");
        }
        return new WorkerArguments(settings, Path.of(tessdata));
    }
}
