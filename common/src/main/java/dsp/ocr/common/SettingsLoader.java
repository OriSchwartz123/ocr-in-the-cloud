package dsp.ocr.common;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Reads {@link Settings} from a properties file (local application) or from key=value arguments (manager, worker). */
public final class SettingsLoader {
    private SettingsLoader() {
    }

    public static Settings fromFile(Path file) {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (NoSuchFileException e) {
            throw new SettingsException("settings file " + file + " not found: copy config/app.properties.example to "
                    + file + " and fill it in");
        } catch (IOException e) {
            throw new SettingsException("cannot read settings file " + file + ": " + e.getMessage());
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (String key : properties.stringPropertyNames()) {
            values.put(key, properties.getProperty(key));
        }
        return Settings.fromMap(values);
    }

    public static Settings fromArguments(String[] arguments) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String argument : arguments) {
            int eq = argument.indexOf('=');
            if (eq < 0) {
                throw new SettingsException("settings argument '" + argument + "' is not in the form key=value");
            }
            String key = argument.substring(0, eq);
            if (values.put(key, argument.substring(eq + 1)) != null) {
                throw new SettingsException("setting '" + key + "' is given more than once");
            }
        }
        return Settings.fromMap(values);
    }

    /** The six key=value strings, in a fixed order, for the user-data command line (decision 0011). */
    public static List<String> toArguments(Settings settings) {
        return settings.toMap().entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList();
    }
}
