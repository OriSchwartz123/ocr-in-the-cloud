package dsp.ocr.common;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import software.amazon.awssdk.services.ec2.Ec2Client;

/**
 * The safety of a test that launches EC2 instances (ec2-deployment, design D9; the safety rules of the change):
 *
 * <ol>
 *   <li>{@link #checkBeforeLaunch}: never more than {@value #MAX_INSTANCES_IN_A_TEST} instances in the region at any
 *       moment, whatever their tags (rule 1; the hard limit of 19 is the launcher's own).</li>
 *   <li>{@link #tags}: the tag that every instance of the run gets in its launch request, and {@link #terminateAll}:
 *       terminates, never stops, the instances with that tag and the workers of the managers that have it, and waits
 *       until they are {@code terminated} (rule 2).</li>
 *   <li>{@link #checkLeftovers}: no instance of the run in any state but {@code terminated}, in both regions (rule 3).</li>
 * </ol>
 *
 * <p>{@link #close()} runs 2 and then 3, also when the test failed, and keeps the failures of both.
 */
public final class Ec2TestRun implements AutoCloseable {
    /** The most instances that may exist in the region while a test runs (rule 1). */
    public static final int MAX_INSTANCES_IN_A_TEST = 2;
    static final Duration PAUSE = Duration.ofSeconds(10);

    /** Waits between two looks at the instances. A local test gives one that records the pause and does not wait. */
    public interface Pause {
        void pause(Duration duration);
    }

    private final String runId;
    private final Instances home;
    private final Map<String, Instances> regions = new LinkedHashMap<>();
    private final Pause pause;
    private final int maxPauses;

    /** {@code regions} is every region that the leftovers check looks in, each with its client (both regions, rule 3). */
    public Ec2TestRun(String runId, Ec2Client home, Map<String, Ec2Client> regions, Pause pause, Duration waitForTermination) {
        this.runId = runId;
        this.home = new Instances(home);
        regions.forEach((name, client) -> this.regions.put(name, new Instances(client)));
        this.pause = pause;
        this.maxPauses = (int) (waitForTermination.toMillis() / PAUSE.toMillis());
    }

    /** The run against the real AWS: the region and the credentials of the settings file, both regions for the check. */
    public static Ec2TestRun create(String runId) {
        String file = System.getProperty("settings.file");
        if (file == null || file.isEmpty()) {
            throw new IllegalStateException("system property settings.file is not set; run with -Paws-tests");
        }
        Settings settings = SettingsLoader.fromFile(Path.of(file));
        Map<String, Ec2Client> clients = new LinkedHashMap<>();
        for (String region : Settings.ALLOWED_REGIONS.stream().sorted().toList()) {
            Settings inRegion = new Settings(region, settings.s3Bucket(), settings.amiId(), settings.managerInstanceType(),
                    settings.workerInstanceType(), settings.instancesGlobalCap());
            clients.put(region, AwsClients.ec2(inRegion, CredentialsSource.CREDENTIALS_FILE));
        }
        Ec2Client home = clients.get(settings.awsRegion());
        return new Ec2TestRun(runId, home, clients, d -> {
            try {
                Thread.sleep(d.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, Duration.ofMinutes(5));
    }

    public String runId() {
        return runId;
    }

    /** The tag that every instance of the run gets in its launch request, to give to the launcher as its extra tags. */
    public Map<String, String> tags() {
        return Map.of(Instances.TEST_RUN, runId);
    }

    /**
     * Rule 1: refuses when the region has any instance that is not {@code terminated}, whatever its tags, and the
     * instances planned for this launch would make more than {@value #MAX_INSTANCES_IN_A_TEST}.
     */
    public void checkBeforeLaunch(int planned) {
        if (planned > MAX_INSTANCES_IN_A_TEST) {
            throw new IllegalStateException("a test may launch at most " + MAX_INSTANCES_IN_A_TEST + " instances, not " + planned);
        }
        int existing = home.notTerminated().size();
        if (existing + planned > MAX_INSTANCES_IN_A_TEST) {
            throw new IllegalStateException("the region has " + existing + " instances that are not terminated, and the test "
                    + "plans " + planned + ": more than " + MAX_INSTANCES_IN_A_TEST + " at once. Nothing was launched.");
        }
    }

    /**
     * Rule 2: terminates, never stops, the instances of the run and then waits until every one is {@code terminated}.
     * A worker that the manager launched in the meantime is found by its manager ID and terminated in the next round.
     */
    public void terminateAll() {
        for (int pauses = 0; ; pauses++) {
            List<Instances.Found> remaining = mine(home, false);
            if (remaining.isEmpty()) {
                return;
            }
            // An instance that EC2 already ends is not asked again.
            home.terminate(remaining.stream().filter(i -> !i.state().equals("shutting-down")).map(Instances.Found::id).toList());
            if (pauses >= maxPauses) {
                throw new AssertionError("not terminated after " + maxPauses * PAUSE.toSeconds() + " seconds; terminate by hand:\n  "
                        + describe("the region of the settings", remaining));
            }
            pause.pause(PAUSE);
        }
    }

    /** Rule 3: no instance of the run in any state but {@code terminated}, in every region; fails listing all of them. */
    public void checkLeftovers() {
        List<String> left = new ArrayList<>();
        regions.forEach((region, instances) -> {
            List<Instances.Found> found = mine(instances, true).stream().filter(i -> !i.state().equals("terminated")).toList();
            if (!found.isEmpty()) {
                left.add(describe(region, found));
            }
        });
        if (!left.isEmpty()) {
            throw new AssertionError("instances of the run " + runId + " are left; terminate by hand:\n  " + String.join("\n  ", left));
        }
    }

    /**
     * The check of the profile {@code -Paws-leftovers}: no instance of any test run, whatever the run, in any state but
     * {@code terminated}, in every region. It does not need a run, so it finds what an earlier run left.
     */
    public static void checkNoInstanceOfAnyRun(Map<String, Ec2Client> regions) {
        List<String> left = new ArrayList<>();
        regions.forEach((region, client) -> {
            List<Instances.Found> found = new Instances(client).withTagKey(Instances.TEST_RUN);
            if (!found.isEmpty()) {
                left.add(describe(region, found));
            }
        });
        if (!left.isEmpty()) {
            throw new AssertionError("instances of a test run are left; terminate by hand:\n  " + String.join("\n  ", left));
        }
    }

    @Override
    public void close() {
        Throwable failure = null;
        try {
            terminateAll();
        } catch (Throwable t) {
            failure = t;
        }
        try {
            checkLeftovers();
        } catch (Throwable t) {
            if (failure == null) {
                failure = t;
            } else {
                failure.addSuppressed(t);
            }
        }
        if (failure instanceof RuntimeException e) {
            throw e;
        }
        if (failure instanceof Error e) {
            throw e;
        }
        if (failure != null) {
            throw new IllegalStateException(failure);
        }
    }

    /** The instances with the run's tag, and the workers of the managers among them (found by their manager ID). */
    private List<Instances.Found> mine(Instances instances, boolean includeTerminated) {
        Map<String, Instances.Found> found = new LinkedHashMap<>();
        Set<String> managerIds = new LinkedHashSet<>();
        for (Instances.Found instance : instances.withTag(Instances.TEST_RUN, List.of(runId), includeTerminated)) {
            found.put(instance.id(), instance);
            String managerId = instance.tags().get(Instances.MANAGER_ID);
            if (managerId != null) {
                managerIds.add(managerId);
            }
        }
        if (!managerIds.isEmpty()) {
            for (Instances.Found worker : instances.withTag(Instances.MANAGER_ID, managerIds, includeTerminated)) {
                found.putIfAbsent(worker.id(), worker);
            }
        }
        return List.copyOf(found.values());
    }

    private static String describe(String region, List<Instances.Found> instances) {
        StringBuilder text = new StringBuilder(region).append(": ");
        instances.forEach(i -> text.append(i.id()).append(" (").append(i.state()).append(") "));
        return text.toString().strip();
    }
}
