package dsp.ocr.manager;

import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.SettingsLoader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The manager's arguments: the six shared settings plus three that only the manager knows: {@code credentials} (0009),
 * and {@code manager.clients.n} and {@code worker.files.n}, the values of the client that launched it (0004). The common
 * module does not know them, so every other component rejects them as unknown keys.
 */
public record ManagerArguments(Settings settings, CredentialsSource credentials, int managerClientsN, int workerFilesN) {
    static final String MANAGER_CLIENTS_KEY = "manager.clients.n";
    static final String WORKER_FILES_KEY = "worker.files.n";

    private static final List<String> OWN_KEYS =
            List.of(CredentialsSource.ARGUMENT_KEY, MANAGER_CLIENTS_KEY, WORKER_FILES_KEY);
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[0-9]{1,9}");

    public static ManagerArguments parse(String[] args) {
        Map<String, String> own = new HashMap<>();
        List<String> rest = new ArrayList<>();
        for (String argument : args) {
            String key = ownKeyOf(argument);
            if (key == null) {
                rest.add(argument); // everything else is a shared setting; unknown keys are still rejected there
                continue;
            }
            if (own.containsKey(key)) {
                throw new SettingsException("setting '" + key + "' is given more than once");
            }
            own.put(key, argument.substring(key.length() + 1));
        }
        CredentialsSource credentials = CredentialsSource.fromArgument(own.get(CredentialsSource.ARGUMENT_KEY));
        Settings settings = SettingsLoader.fromArguments(rest.toArray(new String[0]));
        int managerClientsN = positiveInteger(own, MANAGER_CLIENTS_KEY);
        int workerFilesN = positiveInteger(own, WORKER_FILES_KEY);
        return new ManagerArguments(settings, credentials, managerClientsN, workerFilesN);
    }

    private static String ownKeyOf(String argument) {
        for (String key : OWN_KEYS) {
            if (argument.startsWith(key + "=")) {
                return key;
            }
        }
        return null;
    }

    private static int positiveInteger(Map<String, String> own, String key) {
        String value = own.get(key);
        if (value == null) {
            throw new SettingsException("missing required setting '" + key + "' (the value of the client that launched the manager)");
        }
        if (!POSITIVE_INTEGER.matcher(value).matches() || Integer.parseInt(value) < 1) {
            throw new SettingsException("setting '" + key + "' must be a positive integer but is '" + value + "'");
        }
        return Integer.parseInt(value);
    }
}
