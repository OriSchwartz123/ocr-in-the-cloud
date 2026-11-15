package dsp.ocr.localapp;

import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Storage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * The work of the cleanup script (cleanup-script, design D1-D9; 0008, "The cleanup script"). It takes everything it
 * needs from outside: the clients of each region, the scope of what is "the system's", the console and the pause, so
 * that the tests against AWS give it the names of their own run and never touch the real system.
 *
 * <p>The steps: the preview, the confirmation, the instances (terminate and wait), the queues, the objects and the test
 * buckets, then the final report. A failed call is recorded and the run goes on; expired credentials stop it. It makes
 * no call on machine images or snapshots, and never launches, starts or stops an instance.
 */
final class CleanupRun {
    /** Prints a line, and reads the user's answer, or nothing at the end of the input (no console). */
    interface Console {
        void print(String line);

        Optional<String> readLine();
    }

    /** Waits between two looks. A test gives one that records the pause and does not wait. */
    interface Pause {
        void pause(Duration duration);
    }

    /** What is "the system's": the product's scope is built only by {@link Cleanup}; a test builds its own. */
    record Scope(Function<Instances, List<Instances.Found>> instances, String queuePrefix, String bucket,
                 String testBucketPrefix) {
    }

    /** The clients of one region. */
    record Region(String name, Instances instances, Queues queues) {
    }

    static final Duration PAUSE = Duration.ofSeconds(10);
    /** Up to 5 minutes for the instances to be terminated (0008). */
    static final int MAX_INSTANCE_PAUSES = 30;
    /** Up to 90 seconds for SQS to stop listing a deleted queue (it may list it for up to 60 seconds). */
    static final int MAX_QUEUE_PAUSES = 9;

    /** The expired credentials stop the run at once (0020). */
    private static final class ExpiredCredentials extends RuntimeException {
        ExpiredCredentials(Throwable cause) {
            super(cause);
        }
    }

    private record SeenInstance(String region, Instances.Found found) {
        String line() {
            return found.id() + " " + found.state() + " " + found.tags().getOrDefault(Instances.ROLE, "?")
                    + " " + found.tags().getOrDefault(Instances.NAME, "") + " (" + region + ")";
        }
    }

    private record SeenQueue(String region, String url, String name) {
    }

    /** Everything of the system that exists at one look. */
    private record Inventory(List<SeenInstance> instances, List<SeenQueue> queues, Map<String, Integer> folders,
                             Map<String, Integer> testBuckets) {
        boolean isEmpty() {
            return instances.isEmpty() && queues.isEmpty() && folders.isEmpty() && testBuckets.isEmpty();
        }
    }

    private final List<Region> regions;
    private final Storage storage;
    private final Scope scope;
    private final Console console;
    private final Pause pause;
    private final List<String> failures = new ArrayList<>();

    CleanupRun(List<Region> regions, Storage storage, Scope scope, Console console, Pause pause) {
        this.regions = List.copyOf(regions);
        this.storage = storage;
        this.scope = scope;
        this.console = console;
        this.pause = pause;
    }

    /** Runs the cleanup and returns the exit status: 0 only if nothing of the system is left and no step failed. */
    int run(boolean confirmedInAdvance) {
        try {
            return runSteps(confirmedInAdvance);
        } catch (ExpiredCredentials e) {
            console.print("Error: the AWS credentials have expired. Copy new credentials into the credentials file "
                    + "and run the script again.");
            return 1;
        }
    }

    private int runSteps(boolean confirmedInAdvance) {
        Inventory preview = take();
        if (!failures.isEmpty()) {
            console.print("The preview is incomplete, so nothing was changed:");
            failures.forEach(f -> console.print("  failed: " + f));
            return 1;
        }
        if (preview.isEmpty()) {
            console.print("Nothing of the system was found in " + regionNames() + ". Nothing to do.");
            return 0;
        }
        print(preview);
        if (!confirmedInAdvance) {
            console.print("Type yes to terminate and delete all of this:");
            Optional<String> answer = console.readLine();
            if (answer.isEmpty() || !answer.get().equals("yes")) {
                console.print("Not confirmed. Nothing was terminated and nothing was deleted; the system was not cleaned.");
                return 1;
            }
        } else {
            console.print("Confirmed in advance (--yes).");
        }
        terminateInstances();
        Set<String> deletedQueues = deleteQueues();
        deleteObjects();
        deleteTestBuckets();
        return report(deletedQueues);
    }

    // ---- the inventory (D4)

    private Inventory take() {
        List<SeenInstance> instances = new ArrayList<>();
        List<SeenQueue> queues = new ArrayList<>();
        for (Region region : regions) {
            try {
                for (Instances.Found found : scope.instances().apply(region.instances())) {
                    instances.add(new SeenInstance(region.name(), found));
                }
            } catch (RuntimeException e) {
                fail("reading the instances in " + region.name(), e);
            }
            try {
                for (String url : region.queues().urlsWithPrefix(scope.queuePrefix())) {
                    queues.add(new SeenQueue(region.name(), url, url.substring(url.lastIndexOf('/') + 1)));
                }
            } catch (RuntimeException e) {
                fail("reading the queues in " + region.name(), e);
            }
        }
        Map<String, Integer> folders = new LinkedHashMap<>();
        Map<String, Integer> testBuckets = new LinkedHashMap<>();
        try {
            if (storage.bucketExists(scope.bucket())) {
                for (String key : storage.keys(scope.bucket(), "")) {
                    folders.merge(label(key), 1, Integer::sum);
                }
            }
        } catch (RuntimeException e) {
            fail("reading the bucket " + scope.bucket(), e);
        }
        try {
            for (String name : storage.bucketsWithPrefix(scope.testBucketPrefix())) {
                if (!name.equals(scope.bucket())) {
                    testBuckets.put(name, storage.keys(name, "").size());
                }
            }
        } catch (RuntimeException e) {
            fail("reading the test buckets", e);
        }
        return new Inventory(instances, queues, folders, testBuckets);
    }

    /** A task folder, or the top-level folder, or the key itself for a key at the root. */
    static String label(String key) {
        String[] parts = key.split("/");
        if (parts.length == 1) {
            return key;
        }
        if (parts[0].equals("tasks") && parts.length > 2) {
            return "tasks/" + parts[1] + "/";
        }
        return parts[0] + "/";
    }

    private void print(Inventory inventory) {
        console.print("This will be terminated and deleted:");
        list(inventory);
        console.print("The bucket " + scope.bucket() + " itself stays. No machine image is touched.");
    }

    private void list(Inventory inventory) {
        inventory.instances().forEach(i -> console.print("  instance " + i.line()));
        inventory.queues().forEach(q -> console.print("  queue " + q.name() + " (" + q.region() + ")"));
        inventory.folders().forEach((folder, count) -> console.print("  in bucket " + scope.bucket() + ": " + folder
                + " (" + count + " object" + (count == 1 ? "" : "s") + ")"));
        inventory.testBuckets().forEach((bucket, count) -> console.print("  test bucket " + bucket + " (" + count
                + " object" + (count == 1 ? "" : "s") + ")"));
    }

    // ---- the instances (D5)

    private void terminateInstances() {
        Set<String> failedRegions = new HashSet<>();
        for (int pauses = 0; ; pauses++) {
            List<SeenInstance> remaining = new ArrayList<>();
            for (Region region : regions) {
                if (failedRegions.contains(region.name())) {
                    continue;
                }
                try {
                    List<Instances.Found> found = scope.instances().apply(region.instances());
                    found.forEach(f -> remaining.add(new SeenInstance(region.name(), f)));
                    List<String> ids = found.stream().filter(f -> !f.state().equals("shutting-down"))
                            .map(Instances.Found::id).toList();
                    if (!ids.isEmpty()) {
                        console.print("Terminating in " + region.name() + ": " + String.join(", ", ids));
                        region.instances().terminate(ids);
                    }
                } catch (RuntimeException e) {
                    failedRegions.add(region.name());
                    fail("terminating the instances in " + region.name(), e);
                }
            }
            if (remaining.isEmpty()) {
                console.print("Every instance is terminated.");
                return;
            }
            if (pauses >= MAX_INSTANCE_PAUSES) {
                remaining.forEach(i -> failures.add("instance " + i.line() + " is not terminated after "
                        + MAX_INSTANCE_PAUSES * PAUSE.toSeconds() + " seconds"));
                return;
            }
            pause.pause(PAUSE);
        }
    }

    // ---- the queues and the objects (D6)

    /** Returns the URLs of the queues that it deleted, for the final report's second look. */
    private Set<String> deleteQueues() {
        Set<String> deleted = new HashSet<>();
        for (Region region : regions) {
            List<String> urls;
            try {
                urls = region.queues().urlsWithPrefix(scope.queuePrefix());
            } catch (RuntimeException e) {
                fail("reading the queues in " + region.name(), e);
                continue;
            }
            for (String url : urls) {
                try {
                    region.queues().deleteQueueIfExists(url);
                    deleted.add(url);
                    console.print("Deleted queue " + url);
                } catch (RuntimeException e) {
                    fail("deleting the queue " + url, e);
                }
            }
        }
        return deleted;
    }

    private void deleteObjects() {
        try {
            if (storage.bucketExists(scope.bucket())) {
                int count = storage.deleteAllObjects(scope.bucket());
                console.print("Deleted " + count + " object" + (count == 1 ? "" : "s") + " of the bucket " + scope.bucket()
                        + "; the bucket stays.");
            } else {
                console.print("The bucket " + scope.bucket() + " does not exist: no files to delete.");
            }
        } catch (RuntimeException e) {
            fail("deleting the objects of the bucket " + scope.bucket(), e);
        }
    }

    private void deleteTestBuckets() {
        List<String> names;
        try {
            names = storage.bucketsWithPrefix(scope.testBucketPrefix()).stream()
                    .filter(name -> !name.equals(scope.bucket())).toList();
        } catch (RuntimeException e) {
            fail("reading the test buckets", e);
            return;
        }
        for (String name : names) {
            try {
                storage.deleteAllObjects(name);
                storage.deleteBucket(name);
                console.print("Deleted the test bucket " + name);
            } catch (RuntimeException e) {
                fail("deleting the test bucket " + name, e);
            }
        }
    }

    // ---- the final report (D4, D6, D8)

    private int report(Set<String> deletedQueues) {
        Inventory left = take();
        // SQS may still list a queue for up to 60 seconds after it is deleted: look again at those only.
        for (int looks = 0; looks < MAX_QUEUE_PAUSES && left.queues().stream().anyMatch(q -> deletedQueues.contains(q.url()));
             looks++) {
            pause.pause(PAUSE);
            left = take();
        }
        if (left.isEmpty() && failures.isEmpty()) {
            console.print("Nothing of the system is left.");
            return 0;
        }
        console.print("Left of the system:");
        if (left.isEmpty()) {
            console.print("  nothing is left, but some steps failed (below)");
        }
        list(left);
        failures.forEach(f -> console.print("  failed: " + f));
        return 1;
    }

    // ---- failures (D8)

    /** Expired credentials stop the run; any other failure is recorded and the run goes on (0008). */
    private void fail(String what, RuntimeException error) {
        if (AwsErrors.isExpiredCredentials(error)) {
            throw new ExpiredCredentials(error);
        }
        String code = error instanceof software.amazon.awssdk.awscore.exception.AwsServiceException aws
                && aws.awsErrorDetails() != null ? aws.awsErrorDetails().errorCode() : error.getClass().getSimpleName();
        failures.add(what + ": " + code + " " + error.getMessage());
    }

    private String regionNames() {
        return String.join(" and ", regions.stream().map(Region::name).toList());
    }
}
