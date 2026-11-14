package dsp.ocr.worker;

import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.SettingsLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The worker's arguments: the six shared settings plus four that only the worker knows (design D1): {@code ocr.tessdata}
 * (0014), {@code credentials} (0009), and {@code queue.worker} and {@code queue.results} (0011). The common module does
 * not know them.
 */
public record WorkerArguments(Settings settings, Path tessdata, CredentialsSource credentials,
                              String workerQueueUrl, String resultsQueueUrl) {
    static final String KEY = "ocr.tessdata";
    static final String CREDENTIALS_KEY = "credentials";
    static final String WORKER_QUEUE_KEY = "queue.worker";
    static final String RESULTS_QUEUE_KEY = "queue.results";

    // Letters, digits and . _ : / - \  (the backslash is for a Windows path in local runs).
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9._:/\\\\-]+");
    // The character rule of the shared settings (0011): a queue URL has no backslash. "_" is allowed, as in a queue name.
    private static final Pattern URL_VALUE = Pattern.compile("[A-Za-z0-9._:/-]+");

    public static WorkerArguments parse(String[] args) {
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
        for (Map.Entry<String, String> entry : own.entrySet()) {
            checkValue(entry.getKey(), entry.getValue());
        }
        CredentialsSource credentials = credentialsOf(own.get(CREDENTIALS_KEY));
        Settings settings = SettingsLoader.fromArguments(rest.toArray(new String[0]));
        if (!own.containsKey(KEY)) {
            throw new SettingsException("missing required setting '" + KEY + "' (the folder of eng.traineddata)");
        }
        for (String key : List.of(WORKER_QUEUE_KEY, RESULTS_QUEUE_KEY)) {
            if (!own.containsKey(key)) {
                throw new SettingsException("missing required setting '" + key + "' (a queue URL of this worker's manager)");
            }
        }
        return new WorkerArguments(settings, Path.of(own.get(KEY)), credentials,
                own.get(WORKER_QUEUE_KEY), own.get(RESULTS_QUEUE_KEY));
    }

    private static String ownKeyOf(String argument) {
        for (String key : List.of(KEY, CREDENTIALS_KEY, WORKER_QUEUE_KEY, RESULTS_QUEUE_KEY)) {
            if (argument.startsWith(key + "=")) {
                return key;
            }
        }
        return null;
    }

    private static void checkValue(String key, String value) {
        if (key.equals(CREDENTIALS_KEY)) {
            return; // checked by credentialsOf, with a message of its own
        }
        boolean isTessdata = key.equals(KEY);
        Pattern pattern = isTessdata ? VALUE : URL_VALUE;
        if (!pattern.matcher(value).matches()) {
            throw new SettingsException("setting '" + key + "' must be non-empty and contain only letters, digits"
                    + (isTessdata ? " and . _ : / - \\" : " and . _ : / -") + " but is '" + value + "'");
        }
    }

    private static CredentialsSource credentialsOf(String value) {
        if (value == null || value.equals("instance")) {
            return CredentialsSource.INSTANCE_PROFILE;
        }
        if (value.equals("profile")) {
            return CredentialsSource.CREDENTIALS_FILE;
        }
        // The value is not printed: a key pasted by mistake must never reach a log (0009).
        throw new SettingsException("setting '" + CREDENTIALS_KEY + "' must be 'instance' or 'profile'");
    }
}
