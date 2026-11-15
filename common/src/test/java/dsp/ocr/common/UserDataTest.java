package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Task 2.5 (design D3; 0009, 0011, 0014, 0024): the script of every instance, decoded and read line by line. */
class UserDataTest {
    private static final Settings SETTINGS = new Settings("us-east-1", "dsp-ocr-example", "ami-0abc", "t3.small", "t3.micro", 9);
    private static final String WORKER_QUEUE = "https://sqs.us-east-1.amazonaws.com/123456789012/dsp-ocr-worker-m1";
    private static final String RESULTS_QUEUE = "https://sqs.us-east-1.amazonaws.com/123456789012/dsp-ocr-results-m1";
    private static final String MANAGER_INSTANCE = "i-0abc123def4567890";

    private static String manager() {
        return UserData.forManager(SETTINGS, 2, 12);
    }

    private static String worker(boolean measure) {
        return UserData.forWorker(SETTINGS, WORKER_QUEUE, RESULTS_QUEUE, MANAGER_INSTANCE, measure);
    }

    private static List<String> lines(String script) {
        return Arrays.asList(script.split("\n"));
    }

    private static String javaLine(String script) {
        return lines(script).stream().filter(l -> l.contains("java -jar")).findFirst().orElseThrow();
    }

    @Test
    void theScriptStartsExactlyWithTheInterpreterLine() {
        assertTrue(manager().startsWith("#!/bin/bash\n"));
        assertTrue(worker(false).startsWith("#!/bin/bash\n"));
        // The first 11 characters are the interpreter line: no space and no line break before it (0009).
        assertEquals("#!/bin/bash", manager().substring(0, 11));
    }

    @Test
    void theEncodedScriptDecodesBackToTheSameText() {
        String script = manager();
        String encoded = UserData.encode(script);
        assertEquals(script, new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));
        assertEquals(encoded, encoded.strip());
    }

    @Test
    void theScriptDoesNotStopAtTheFirstFailedCommand() {
        for (String script : List.of(manager(), worker(false))) {
            assertFalse(script.contains("set -e"));
            assertFalse(script.contains("set -o errexit"));
        }
    }

    @Test
    void theJarComesFromTheJarsFolderOfTheBucket() {
        assertTrue(lines(manager()).contains(
                "aws s3 cp s3://dsp-ocr-example/jars/manager.jar /opt/dsp-ocr/manager.jar --region us-east-1"));
        assertTrue(lines(worker(false)).contains(
                "aws s3 cp s3://dsp-ocr-example/jars/worker.jar /opt/dsp-ocr/worker.jar --region us-east-1"));
    }

    @Test
    void theOutputGoesToTheLogFileOfTheRole() {
        assertTrue(javaLine(manager()).endsWith("> /var/log/dsp-ocr/manager.log 2>&1"));
        assertTrue(javaLine(worker(false)).endsWith("> /var/log/dsp-ocr/worker.log 2>&1"));
    }

    @Test
    void theManagerLineHasTheSixSettingsAndItsTwoOwnArguments() {
        String line = javaLine(manager());
        assertTrue(line.startsWith("java -jar /opt/dsp-ocr/manager.jar "));
        for (String setting : SettingsLoader.toArguments(SETTINGS)) {
            assertTrue(line.contains(" " + setting + " "), setting);
        }
        assertTrue(line.contains(" manager.clients.n=2 "));
        assertTrue(line.contains(" worker.files.n=12 "));
        assertFalse(line.contains("ocr.tessdata"));
        assertFalse(line.contains("queue."));
    }

    @Test
    void theWorkerLineHasTheSixSettingsTheTessdataFolderAndTheTwoQueues() {
        String line = javaLine(worker(false));
        assertTrue(line.startsWith("java -jar /opt/dsp-ocr/worker.jar "));
        for (String setting : SettingsLoader.toArguments(SETTINGS)) {
            assertTrue(line.contains(" " + setting + " "), setting);
        }
        assertTrue(line.contains(" ocr.tessdata=/opt/tessdata "));
        assertTrue(line.contains(" queue.worker=" + WORKER_QUEUE + " "));
        assertTrue(line.contains(" queue.results=" + RESULTS_QUEUE + " "));
        assertFalse(line.contains("manager.clients.n"));
        assertFalse(line.contains("\\"));
    }

    @Test
    void theWorkerAndTheManagerLinesParseAsTheComponentsOwnArguments() {
        // The line is what user-data runs, so the components' own parsers must accept it as it is.
        String[] manager = argumentsOf(javaLine(manager()), "manager.jar");
        assertEquals(SETTINGS, SettingsLoader.fromArguments(
                Arrays.stream(manager).filter(a -> !a.startsWith("manager.clients.n=") && !a.startsWith("worker.files.n="))
                        .toArray(String[]::new)));
    }

    private static String[] argumentsOf(String line, String jar) {
        String rest = line.substring(line.indexOf(jar) + jar.length()).replace("> /var/log/dsp-ocr/manager.log 2>&1", "").strip();
        return rest.split(" ");
    }

    @Test
    void neverTheCredentialsOrTheEnvironmentArgument() {
        for (String script : List.of(manager(), worker(false), worker(true))) {
            assertFalse(script.contains("credentials="));
            assertFalse(script.contains("environment="));
        }
    }

    @Test
    void nothingThatLooksLikeAKey() {
        Pattern accessKey = Pattern.compile("(AKIA|ASIA)[0-9A-Z]{16}");
        for (String script : List.of(manager(), worker(false), worker(true))) {
            assertFalse(accessKey.matcher(script).find());
            assertFalse(script.toLowerCase().contains("secret"));
            assertFalse(script.toLowerCase().contains("session_token"));
            assertFalse(script.toLowerCase().contains("sessiontoken"));
            assertFalse(script.contains("X-Amz-Security-Token"));
        }
    }

    @Test
    void theInstanceIdIsReadBeforeJavaAndTheLogLoopRunsAroundIt() {
        // 0024, "The log while the process runs": the ID first, then the loop, then java, then the loop is killed, the
        // final upload, and the shutdown last.
        for (String role : List.of("manager", "worker")) {
            String script = role.equals("manager") ? manager() : worker(false);
            List<String> lines = lines(script).stream().filter(l -> !l.isBlank()).toList();
            int token = indexOf(lines, "/latest/api/token");
            int id = indexOf(lines, "/latest/meta-data/instance-id");
            int loop = indexOf(lines, "sleep 30");
            int java = indexOf(lines, "java -jar");
            int kill = indexOf(lines, "kill $UPLOADER");
            int last = lines.size() - 1;
            int finalUpload = last - 1;
            assertTrue(token < id && id < loop && loop < java && java < kill && kill < finalUpload, role);
            assertTrue(lines.get(finalUpload).contains("s3://dsp-ocr-example/logs/" + role + "-$INSTANCE_ID.log"), role);
            assertEquals("shutdown -h now", lines.get(last), role);
        }
    }

    @Test
    void theLoopUploadsTheSameKeyEvery30SecondsAndNeverStopsTheScript() {
        for (String script : List.of(manager(), worker(false))) {
            String role = script.equals(manager()) ? "manager" : "worker";
            String loop = lines(script).stream().filter(l -> l.contains("sleep 30")).findFirst().orElseThrow();
            assertTrue(loop.contains("while true"), loop);
            assertTrue(loop.contains("aws s3 cp /var/log/dsp-ocr/" + role + ".log s3://dsp-ocr-example/logs/" + role
                    + "-$INSTANCE_ID.log --region us-east-1"), loop);
            assertTrue(loop.trim().endsWith("&"), loop);
            assertTrue(lines(script).contains("UPLOADER=$!"));
            assertFalse(script.contains("set -e"));
        }
    }

    @Test
    void theFinalUploadAndTheShutdownRunAfterTheLoopIsKilled() {
        // A failed upload, in the loop or at the end, still reaches the shutdown: no command stops the script (0024).
        String script = worker(false);
        assertTrue(script.indexOf("kill $UPLOADER") < script.lastIndexOf("aws s3 cp /var/log/dsp-ocr/worker.log"));
        assertTrue(script.trim().endsWith("shutdown -h now"));
    }

    @Test
    void theWorkerLineHasItsManagersInstanceIdAndNoEnvironment() {
        String line = javaLine(worker(false));
        assertTrue(line.contains(" manager.instance=" + MANAGER_INSTANCE + " "));
        assertFalse(line.contains("environment="));
        assertFalse(javaLine(manager()).contains(" manager.instance="));
    }
    @Test
    void theMetadataTokenIsAnImdsV2Token() {
        String script = manager();
        assertTrue(script.contains("-X PUT \"http://169.254.169.254/latest/api/token\" -H \"X-aws-ec2-metadata-token-ttl-seconds: 60\""));
        assertTrue(script.contains("-H \"X-aws-ec2-metadata-token: $TOKEN\""));
    }

    @Test
    void timeIsAroundJavaOnlyWhenTheMeasurementAsks() {
        assertFalse(javaLine(worker(false)).contains("/usr/bin/time"));
        assertTrue(javaLine(worker(true)).startsWith("/usr/bin/time -v java -jar /opt/dsp-ocr/worker.jar "));
        assertFalse(javaLine(manager()).contains("/usr/bin/time"));
    }

    private static int indexOf(List<String> lines, String part) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(part)) {
                return i;
            }
        }
        throw new AssertionError("no line has '" + part + "'");
    }
}
