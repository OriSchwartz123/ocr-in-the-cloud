package dsp.ocr.common;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The non-secret settings of the system (design D6, decision 0011). Immutable, so it can be shared between threads.
 * The canonical constructor validates every value; {@link #fromMap} adds the checks of the keys.
 */
public record Settings(String awsRegion, String s3Bucket, String amiId, String managerInstanceType,
                       String workerInstanceType, int instancesGlobalCap) {

    public static final String KEY_REGION = "aws.region";
    public static final String KEY_BUCKET = "s3.bucket";
    public static final String KEY_AMI = "ami.id";
    public static final String KEY_MANAGER_TYPE = "manager.instance.type";
    public static final String KEY_WORKER_TYPE = "worker.instance.type";
    public static final String KEY_CAP = "instances.global.cap";

    /** The keys, in the fixed order used for arguments. */
    public static final List<String> KEYS =
            List.of(KEY_REGION, KEY_BUCKET, KEY_AMI, KEY_MANAGER_TYPE, KEY_WORKER_TYPE, KEY_CAP);

    public static final Set<String> ALLOWED_REGIONS = Set.of("us-east-1", "us-west-2");
    public static final int MIN_GLOBAL_CAP = 4;
    public static final int MAX_GLOBAL_CAP = 19;

    /** Letters, digits and . _ : / - only, so the values can go into the user-data script without quoting. */
    private static final Pattern SAFE_VALUE = Pattern.compile("[A-Za-z0-9._:/-]+");

    public Settings {
        checkSafe(KEY_REGION, awsRegion);
        if (!ALLOWED_REGIONS.contains(awsRegion)) {
            throw new SettingsException(KEY_REGION + " must be one of " + ALLOWED_REGIONS + " but was '" + awsRegion + "'");
        }
        checkSafe(KEY_BUCKET, s3Bucket);
        checkSafe(KEY_AMI, amiId);
        checkSafe(KEY_MANAGER_TYPE, managerInstanceType);
        checkSafe(KEY_WORKER_TYPE, workerInstanceType);
        if (instancesGlobalCap < MIN_GLOBAL_CAP || instancesGlobalCap > MAX_GLOBAL_CAP) {
            throw new SettingsException(KEY_CAP + " must be an integer from " + MIN_GLOBAL_CAP + " to "
                    + MAX_GLOBAL_CAP + " but was " + instancesGlobalCap);
        }
    }

    /** Workers one manager may run: the global cap minus 3 (decision 0003). Not a setting of its own. */
    public int perManagerWorkerCap() {
        return instancesGlobalCap - 3;
    }

    /** The settings as key to value, in the fixed order of {@link #KEYS}. */
    public Map<String, String> toMap() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(KEY_REGION, awsRegion);
        map.put(KEY_BUCKET, s3Bucket);
        map.put(KEY_AMI, amiId);
        map.put(KEY_MANAGER_TYPE, managerInstanceType);
        map.put(KEY_WORKER_TYPE, workerInstanceType);
        map.put(KEY_CAP, Integer.toString(instancesGlobalCap));
        return map;
    }

    /**
     * The one validation, used for both sources (file and arguments). Order: unknown keys, missing keys, then values.
     * An error about an unknown key never includes its value, so a credential pasted by mistake is not printed.
     */
    public static Settings fromMap(Map<String, String> values) {
        for (String key : values.keySet()) {
            if (!KEYS.contains(key)) {
                throw new SettingsException("unknown setting '" + key + "'; allowed keys: " + KEYS);
            }
        }
        List<String> missing = new ArrayList<>();
        for (String key : KEYS) {
            String value = values.get(key);
            if (value == null || value.isEmpty()) {
                missing.add(key);
            }
        }
        if (!missing.isEmpty()) {
            throw new SettingsException("missing setting(s): " + String.join(", ", missing));
        }
        return new Settings(
                values.get(KEY_REGION),
                values.get(KEY_BUCKET),
                values.get(KEY_AMI),
                values.get(KEY_MANAGER_TYPE),
                values.get(KEY_WORKER_TYPE),
                parseCap(values.get(KEY_CAP)));
    }

    private static int parseCap(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new SettingsException(KEY_CAP + " must be an integer from " + MIN_GLOBAL_CAP + " to "
                    + MAX_GLOBAL_CAP + " but was '" + value + "'");
        }
    }

    private static void checkSafe(String key, String value) {
        if (value == null || !SAFE_VALUE.matcher(value).matches()) {
            throw new SettingsException(key + " must be non-empty and contain only letters, digits and . _ : / - ");
        }
    }
}
