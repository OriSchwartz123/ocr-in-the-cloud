package dsp.ocr.common;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * The user-data script of an instance (ec2-deployment, design D3; 0009, 0011, 0014, 0024). It starts exactly with
 * {@code #!/bin/bash}: with anything before it the script does not run, and the only sign is {@code cloud-init status:
 * error} (0009). It downloads the component's JAR from the {@code jars} folder, runs it with its arguments, and after
 * the process exits, with any status, uploads its log and shuts the instance down, which terminates it (0008). While the\n * process runs, a background loop uploads the log every 30 seconds to the same key (0024).
 *
 * <p>Only non-secret values go in: the six settings and the arguments that only the manager or only the worker knows.
 * Never a {@code credentials} argument, so the component's source is the instance profile (0009), and never the
 * manager's {@code environment} argument, so it runs as on EC2 (0022). The script does not use {@code set -e}: a failed
 * download, a failed {@code curl} or a failed upload of the log must still reach the shutdown, or the instance would keep
 * its place under the cap (0024).
 */
public final class UserData {
    /** The folder of {@code eng.traineddata} in the machine image, the cloud value of {@code ocr.tessdata} (0014). */
    public static final String TESSDATA_FOLDER = "/opt/tessdata";

    private static final String JAR_FOLDER = "/opt/dsp-ocr";
    private static final String LOG_FOLDER = "/var/log/dsp-ocr";

    private UserData() {
    }

    /** The manager's script: the settings of the client's settings file, and the client's two n values (0004, 0011). */
    public static String forManager(Settings settings, int managerClientsN, int workerFilesN) {
        List<String> arguments = new ArrayList<>(SettingsLoader.toArguments(settings));
        arguments.add("manager.clients.n=" + managerClientsN);
        arguments.add("worker.files.n=" + workerFilesN);
        return script("manager", settings, arguments, false);
    }

    /**
     * The worker's script: the settings of its manager, the folder of {@code eng.traineddata}, and the URLs of its
     * manager's two queues (0001, 0011, 0014), and the instance ID of that manager, which the worker watches (0008).
     * {@code measureMemory} puts {@code /usr/bin/time -v} around {@code java},
     * so that the peak memory is in the log when the process exits; only the measurement asks for it (0024).
     */
    public static String forWorker(Settings settings, String workerQueueUrl, String resultsQueueUrl,
                                   String managerInstanceId, boolean measureMemory) {
        List<String> arguments = new ArrayList<>(SettingsLoader.toArguments(settings));
        arguments.add("ocr.tessdata=" + TESSDATA_FOLDER);
        arguments.add("queue.worker=" + workerQueueUrl);
        arguments.add("queue.results=" + resultsQueueUrl);
        arguments.add("manager.instance=" + managerInstanceId);
        return script("worker", settings, arguments, measureMemory);
    }

    /** What the EC2 API takes: the script as base64 (0009). */
    public static String encode(String script) {
        return Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_8));
    }

    private static String script(String role, Settings settings, List<String> arguments, boolean measureMemory) {
        String jar = JAR_FOLDER + "/" + role + ".jar";
        String log = LOG_FOLDER + "/" + role + ".log";
        String bucket = settings.s3Bucket();
        String region = settings.awsRegion();
        StringBuilder java = new StringBuilder();
        if (measureMemory) {
            java.append("/usr/bin/time -v ");
        }
        java.append("java -jar ").append(jar).append(' ');
        arguments.forEach(argument -> java.append(argument).append(' '));
        java.append("> ").append(log).append(" 2>&1");

        StringBuilder script = new StringBuilder();
        script.append("#!/bin/bash\n");
        script.append("mkdir -p ").append(JAR_FOLDER).append(' ').append(LOG_FOLDER).append('\n');
        script.append("aws s3 cp s3://").append(bucket).append("/jars/").append(role).append(".jar ").append(jar)
                .append(" --region ").append(region).append('\n');
        // The instance ID comes from the metadata service with an IMDSv2 token (the instances require it). It is read before
        // java, so that the loop below can name the log's key while the process runs (0024, "The log while the process runs").
        script.append("TOKEN=$(curl -s -X PUT \"http://169.254.169.254/latest/api/token\" "
                + "-H \"X-aws-ec2-metadata-token-ttl-seconds: 60\")\n");
        script.append("INSTANCE_ID=$(curl -s -H \"X-aws-ec2-metadata-token: $TOKEN\" "
                + "http://169.254.169.254/latest/meta-data/instance-id)\n");
        String upload = "aws s3 cp " + log + " s3://" + bucket + "/logs/" + role + "-$INSTANCE_ID.log --region " + region;
        // An instance that is terminated from outside never runs the lines after java, so its log is uploaded every 30 seconds.
        script.append("( while true; do sleep 30; ").append(upload).append(" > /dev/null 2>&1; done ) &\n");
        script.append("UPLOADER=$!\n");
        script.append(java).append('\n');
        script.append("kill $UPLOADER\n");
        script.append(upload).append('\n');
        script.append("shutdown -h now\n");
        return script.toString();
    }
}
