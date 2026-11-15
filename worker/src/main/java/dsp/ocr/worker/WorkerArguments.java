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
 * The worker's arguments: the six shared settings plus six that only the worker knows (design D1): {@code ocr.tessdata}
 * (0014), {@code credentials} (0009), {@code queue.worker} and {@code queue.results} (0011), {@code manager.instance}, the
 * instance ID of its manager, which it watches (0008), and {@code environment} (0022, 0008). The common module does not
 * know them.
 */
public record WorkerArguments(Settings settings, Path tessdata, CredentialsSource credentials,
                              String workerQueueUrl, String resultsQueueUrl, Location location, String managerInstance) {
    /** Where the worker runs (0008): on EC2, with the watch of its manager, or on a local computer, with none. */
    public enum Location {
        EC2, LOCAL
    }

    static final String KEY = "ocr.tessdata";
    static final String CREDENTIALS_KEY = "credentials";
    static final String WORKER_QUEUE_KEY = "queue.worker";
    static final String RESULTS_QUEUE_KEY = "queue.results";
    static final String MANAGER_INSTANCE_KEY = "manager.instance";
    static final String ENVIRONMENT_KEY = "environment";

    private static final List<String> OWN_KEYS = List.of(KEY, CREDENTIALS_KEY, WORKER_QUEUE_KEY, RESULTS_QUEUE_KEY,
            MANAGER_INSTANCE_KEY, ENVIRONMENT_KEY);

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
        CredentialsSource credentials = CredentialsSource.fromArgument(own.get(CREDENTIALS_KEY));
        Location location = location(own.get(ENVIRONMENT_KEY));
        Settings settings = SettingsLoader.fromArguments(rest.toArray(new String[0]));
        if (!own.containsKey(KEY)) {
            throw new SettingsException("missing required setting '" + KEY + "' (the folder of eng.traineddata)");
        }
        for (String key : List.of(WORKER_QUEUE_KEY, RESULTS_QUEUE_KEY)) {
            if (!own.containsKey(key)) {
                throw new SettingsException("missing required setting '" + key + "' (a queue URL of this worker's manager)");
            }
        }
        // A local worker has no manager instance to watch (0008); on EC2 it is required.
        if (location == Location.EC2 && !own.containsKey(MANAGER_INSTANCE_KEY)) {
            throw new SettingsException("missing required setting '" + MANAGER_INSTANCE_KEY
                    + "' (the instance ID of this worker's manager; or environment=local)");
        }
        return new WorkerArguments(settings, Path.of(own.get(KEY)), credentials,
                own.get(WORKER_QUEUE_KEY), own.get(RESULTS_QUEUE_KEY), location, own.get(MANAGER_INSTANCE_KEY));
    }

    /** {@code ec2} when the argument is absent or {@code ec2}, {@code local}; any other value is a settings error (as the manager's). */
    private static Location location(String value) {
        if (value == null || value.equals("ec2")) {
            return Location.EC2;
        }
        if (value.equals("local")) {
            return Location.LOCAL;
        }
        // The value is not printed: a key pasted by mistake must never reach a log (0009).
        throw new SettingsException("setting '" + ENVIRONMENT_KEY + "' must be 'ec2' or 'local'");
    }

    private static String ownKeyOf(String argument) {
        for (String key : OWN_KEYS) {
            if (argument.startsWith(key + "=")) {
                return key;
            }
        }
        return null;
    }

    private static void checkValue(String key, String value) {
        if (key.equals(CREDENTIALS_KEY) || key.equals(ENVIRONMENT_KEY)) {
            return; // checked by CredentialsSource.fromArgument and by location(), with messages of their own
        }
        boolean isTessdata = key.equals(KEY);
        Pattern pattern = isTessdata ? VALUE : URL_VALUE;
        if (!pattern.matcher(value).matches()) {
            throw new SettingsException("setting '" + key + "' must be non-empty and contain only letters, digits"
                    + (isTessdata ? " and . _ : / - \\" : " and . _ : / -") + " but is '" + value + "'");
        }
    }
}
