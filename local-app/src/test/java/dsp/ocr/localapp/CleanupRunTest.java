package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsFailures;
import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Storage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Tasks 2.1 to 2.6 of cleanup-script, on the fakes: no AWS, no credentials, no waiting. */
class CleanupRunTest {
    private static final String BUCKET = "dsp-ocr-me-1a2b";

    private final FakeEc2 east = new FakeEc2();
    private final FakeEc2 west = new FakeEc2();
    private final FakeSqs eastSqs = new FakeSqs();
    private final FakeSqs westSqs = new FakeSqs();
    private final FakeS3 s3 = new FakeS3();
    private final Storage storage = new Storage(s3);
    private final Queues eastQueues = new Queues(eastSqs);
    private final Queues westQueues = new Queues(westSqs);
    private final List<String> output = new ArrayList<>();
    private final List<Duration> pauses = new ArrayList<>();
    private Optional<String> answer = Optional.of("yes");
    private int asked;
    private Runnable onAsk = () -> { };
    private Consumer<Integer> onPause = n -> { };

    private final CleanupRun.Console console = new CleanupRun.Console() {
        @Override
        public void print(String line) {
            output.add(line);
        }

        @Override
        public Optional<String> readLine() {
            asked++;
            onAsk.run();
            return answer;
        }
    };

    private CleanupRun cleanup() {
        return new CleanupRun(List.of(new CleanupRun.Region("us-east-1", new Instances(east), eastQueues),
                new CleanupRun.Region("us-west-2", new Instances(west), westQueues)), storage,
                new CleanupRun.Scope(Instances::system, "dsp-ocr-", BUCKET, "dsp-ocr-test-"), console, d -> {
                    pauses.add(d);
                    onPause.accept(pauses.size());
                });
    }

    private static Map<String, String> tags(String role) {
        return Map.of(Instances.ROLE, role);
    }

    private String text() {
        return String.join("\n", output);
    }

    private void aSystem() {
        east.add("running", tags("manager"));
        east.add("stopped", tags("worker"));
        eastQueues.createQueue("dsp-ocr-input");
        eastQueues.createQueue("dsp-ocr-response-x");
        westQueues.createQueue("dsp-ocr-worker-y");
        storage.createBucketIfMissing(BUCKET, "us-east-1");
        s3.put(BUCKET, "tasks/t1/input.txt", new byte[0]);
        s3.put(BUCKET, "tasks/t1/texts/1.txt", new byte[0]);
        s3.put(BUCKET, "jars/manager.jar", new byte[0]);
        s3.put(BUCKET, "jars/worker.jar", new byte[0]);
        s3.put(BUCKET, "logs/worker-i-1.log", new byte[0]);
    }

    // ---- 2.1 the preview and the inventory

    @Test
    void thePreviewListsEveryKindOfItemWithItsRegionAndTheFoldersWithTheirCounts() {
        aSystem();
        answer = Optional.of("no");
        cleanup().run(false);
        String text = text();
        assertTrue(text.contains("us-east-1"), text);
        assertTrue(text.contains("queue dsp-ocr-input (us-east-1)"), text);
        assertTrue(text.contains("queue dsp-ocr-worker-y (us-west-2)"), text);
        assertTrue(text.contains("tasks/t1/ (2 objects)"), text);
        assertTrue(text.contains("jars/ (2 objects)"), text);
        assertTrue(text.contains("logs/ (1 object)"), text);
        assertTrue(text.contains("itself stays"), text);
    }

    @Test
    void anInstanceWithoutTheRoleTagAQueueOfAnotherNameAndAnotherBucketAreNeitherListedNorTouched() {
        east.add("running", Map.of());
        String other = east.add("running", Map.of("Name", "mine"));
        eastQueues.createQueue("orders");
        s3.createBucket(r -> r.bucket("photos"));
        s3.put("photos", "a.jpg", new byte[0]);
        east.add("running", tags("manager"));
        cleanup().run(true);
        assertEquals("running", east.stateOf(other));
        assertTrue(eastSqs.queueUrls().stream().anyMatch(u -> u.endsWith("orders")));
        assertTrue(s3.bucketExists("photos"));
        assertEquals(1, s3.keys("photos").size());
        assertFalse(text().contains("orders"));
    }

    @Test
    void labelGivesTheTaskFolderTheTopFolderOrTheRootKey() {
        assertEquals("tasks/t1/", CleanupRun.label("tasks/t1/texts/1.txt"));
        assertEquals("tasks/t1/", CleanupRun.label("tasks/t1/input.txt"));
        assertEquals("jars/", CleanupRun.label("jars/manager.jar"));
        assertEquals("stray.txt", CleanupRun.label("stray.txt"));
    }

    // ---- 2.2 the console and the confirmation

    @Test
    void yesTerminatesAndDeletesEverythingAndTheStatusIsZero() {
        aSystem();
        assertEquals(0, cleanup().run(false));
        assertEquals(1, asked);
        assertTrue(text().contains("Nothing of the system is left."), text());
        assertTrue(eastSqs.queueUrls().isEmpty());
        assertTrue(westSqs.queueUrls().isEmpty());
        assertTrue(s3.bucketExists(BUCKET));
        assertTrue(s3.keys(BUCKET).isEmpty());
    }

    @Test
    void anyAnswerButYesDeletesNothingAndTheStatusIsOne() {
        for (String no : List.of("y", "Yes", "YES", "no", "", " yes")) {
            output.clear();
            aSystemOnce();
            answer = Optional.of(no);
            assertEquals(1, cleanup().run(false), no);
            assertNothingChanged();
        }
    }

    @Test
    void noConsoleDeletesNothingAndTheStatusIsOne() {
        aSystem();
        answer = Optional.empty();
        assertEquals(1, cleanup().run(false));
        assertNothingChanged();
        assertTrue(text().contains("system was not cleaned"), text());
    }

    @Test
    void confirmedInAdvanceDoesNotAsk() {
        aSystem();
        assertEquals(0, cleanup().run(true));
        assertEquals(0, asked);
        assertTrue(text().contains("--yes"), text());
    }

    @Test
    void nothingOfTheSystemAsksNothingDeletesNothingAndTheStatusIsZero() {
        storage.createBucketIfMissing(BUCKET, "us-east-1");
        assertEquals(0, cleanup().run(false));
        assertEquals(0, asked);
        assertTrue(text().contains("Nothing of the system was found"), text());
        assertTrue(east.terminateRequests.isEmpty());
        assertTrue(s3.deleteObjectsRequests.isEmpty());
    }

    private boolean systemExists;

    private void aSystemOnce() {
        if (!systemExists) {
            aSystem();
            systemExists = true;
        }
    }

    private void assertNothingChanged() {
        assertTrue(east.terminateRequests.isEmpty());
        assertTrue(west.terminateRequests.isEmpty());
        assertEquals(2, eastSqs.queueUrls().size());
        assertEquals(1, westSqs.queueUrls().size());
        assertEquals(5, s3.keys(BUCKET).size());
    }

    // ---- 2.3 terminating and waiting

    @Test
    void aRunningAndAStoppedInstanceAreTerminatedAndNothingIsStopped() {
        aSystem();
        cleanup().run(true);
        assertEquals(1, east.terminateRequests.size());
        assertEquals(2, east.terminateRequests.get(0).instanceIds().size());
        assertTrue(east.stopRequests.isEmpty());
        assertTrue(west.stopRequests.isEmpty());
        assertTrue(east.runRequests.isEmpty());
    }

    @Test
    void anInstanceThatIsShuttingDownIsNotAskedAgainAndTheStepEndsAtTheNextCheck() {
        String id = east.add("running", tags("manager"));
        east.setTerminationState("shutting-down");
        onPause = n -> east.setState(id, "terminated");
        assertEquals(0, cleanup().run(true));
        assertEquals(1, east.terminateRequests.size());
        assertEquals(1, pauses.size());
        assertEquals(Duration.ofSeconds(10), pauses.get(0));
    }

    @Test
    void anInstanceLaunchedAfterThePreviewIsTerminatedToo() {
        aSystem();
        onAsk = () -> west.add("pending", tags("worker"));
        assertEquals(0, cleanup().run(false));
        assertEquals(1, west.terminateRequests.size());
        assertTrue(text().contains("Terminating in us-west-2"), text());
    }

    @Test
    void anInstanceNotTerminatedAfterFiveMinutesIsReportedAndTheOtherStepsStillRun() {
        aSystem();
        east.setTerminationState("shutting-down");
        assertEquals(1, cleanup().run(true));
        assertEquals(30, pauses.size());
        assertTrue(text().contains("is not terminated after 300 seconds"), text());
        assertTrue(eastSqs.queueUrls().isEmpty());
        assertTrue(s3.keys(BUCKET).isEmpty());
    }

    // ---- 2.4 the queues, the objects and the test buckets, after the instances

    @Test
    void theQueuesAndTheFilesAreDeletedOnlyAfterTheInstancesAreTerminated() {
        aSystem();
        east.setTerminationState("shutting-down");
        onPause = n -> {
            // At every pause the instances are not terminated yet, and nothing else may have been touched.
            assertEquals(2, eastSqs.queueUrls().size());
            assertEquals(5, s3.keys(BUCKET).size());
            if (n == 3) {
                east.instanceIds().forEach(id -> east.setState(id, "terminated"));
            }
        };
        assertEquals(0, cleanup().run(true));
        assertEquals(3, pauses.size());
        assertTrue(eastSqs.queueUrls().isEmpty());
    }

    @Test
    void aQueueThatDisappearsInTheMeantimeIsNotAFailure() {
        eastQueues.createQueue("dsp-ocr-input");
        onAsk = () -> eastQueues.findQueueUrl("dsp-ocr-input").ifPresent(eastQueues::deleteQueue);
        assertEquals(0, cleanup().run(false));
        assertFalse(text().contains("failed"), text());
    }

    @Test
    void aTestBucketIsDeletedWithItsObjectsAndNamedAndTheBucketOfTheSettingsStays() {
        storage.createBucketIfMissing(BUCKET, "us-east-1");
        s3.put(BUCKET, "tasks/t1/input.txt", new byte[0]);
        s3.createBucket(r -> r.bucket("dsp-ocr-test-1a2b"));
        s3.put("dsp-ocr-test-1a2b", "x", new byte[0]);
        s3.put("dsp-ocr-test-1a2b", "tasks/a/b", new byte[0]);
        assertEquals(0, cleanup().run(true));
        assertFalse(s3.bucketExists("dsp-ocr-test-1a2b"));
        assertTrue(s3.bucketExists(BUCKET));
        assertTrue(text().contains("test bucket dsp-ocr-test-1a2b (2 objects)"), text());
        assertTrue(text().contains("Deleted the test bucket dsp-ocr-test-1a2b"), text());
    }

    @Test
    void aBucketThatDoesNotExistIsNotCreatedAndIsNotAFailure() {
        eastQueues.createQueue("dsp-ocr-input");
        assertEquals(0, cleanup().run(true));
        assertTrue(s3.createRequests.isEmpty());
        assertFalse(s3.bucketExists(BUCKET));
        assertTrue(text().contains("does not exist: no files to delete"), text());
    }

    @Test
    void bothRegionsAreCleanedWhateverRegionTheBucketIsIn() {
        west.add("stopped", tags("worker"));
        westQueues.createQueue("dsp-ocr-input");
        assertEquals(0, cleanup().run(true));
        assertEquals(1, west.terminateRequests.size());
        assertTrue(westSqs.queueUrls().isEmpty());
    }

    // ---- 2.5 failures, the final report and the status

    @Test
    void aQueueThatCannotBeDeletedDoesNotStopTheOthersAndTheReportNamesItWithStatusOne() {
        aSystem();
        eastSqs.failNext("deleteQueue", AwsFailures.withCode("InternalError"));
        assertEquals(1, cleanup().run(true));
        String text = text();
        assertTrue(text.contains("failed: deleting the queue"), text);
        assertTrue(text.contains("InternalError"), text);
        assertTrue(s3.keys(BUCKET).isEmpty());
        assertEquals(1, eastSqs.queueUrls().size() + westSqs.queueUrls().size());
    }

    @Test
    void anObjectThatCannotBeDeletedIsLeftAndListedWithStatusOne() {
        storage.createBucketIfMissing(BUCKET, "us-east-1");
        s3.put(BUCKET, "tasks/t1/a", new byte[0]);
        s3.makeUndeletable("tasks/t1/a");
        assertEquals(1, cleanup().run(true));
        assertTrue(text().contains("tasks/t1/ (1 object)"), text());
        assertTrue(text().contains("failed: deleting the objects"), text());
    }

    @Test
    void aDeletedQueueThatIsStillListedIsLookedAtAgainAndIsNotLeft() {
        eastQueues.createQueue("dsp-ocr-input");
        eastSqs.keepListingDeletedQueues(2);
        assertEquals(0, cleanup().run(true));
        assertTrue(pauses.size() >= 1 && pauses.size() <= 9, "pauses " + pauses.size());
        assertTrue(text().contains("Nothing of the system is left."), text());
    }

    @Test
    void aFailureToReadInThePreviewStopsBeforeAnyChange() {
        aSystem();
        eastSqs.failNext("listQueues", AwsFailures.withCode("InternalError"));
        assertEquals(1, cleanup().run(true));
        assertTrue(text().contains("preview is incomplete"), text());
        assertEquals(0, east.terminateRequests.size());
        assertEquals(5, s3.keys(BUCKET).size());
    }

    @Test
    void expiredCredentialsStopTheRunAtOnceWithTheirMessageAndStatusOne() {
        aSystem();
        // The east SQS lists once in the preview; the second listing is the queue step, after the instances.
        eastSqs.failAfter("listQueues", 1, AwsFailures.withCode("ExpiredToken"));
        assertEquals(1, cleanup().run(true));
        assertTrue(text().contains("credentials have expired"), text());
        assertEquals(5, s3.keys(BUCKET).size());
        assertTrue(eastSqs.deleteRequests.isEmpty());
        assertEquals(2, eastSqs.queueUrls().size());
    }

    // ---- 2.6 no image, no launch

    @Test
    void aFullRunMakesOnlyDescribeAndTerminateCallsOnEc2() {
        aSystem();
        cleanup().run(true);
        assertTrue(east.runRequests.isEmpty());
        assertTrue(east.stopRequests.isEmpty());
        assertTrue(east.tagRequests.isEmpty());
        assertFalse(east.describeRequests.isEmpty());
        assertFalse(east.terminateRequests.isEmpty());
        // FakeEc2 implements no other EC2 method (no image, no snapshot, no start): any other call would have thrown.
    }
}
