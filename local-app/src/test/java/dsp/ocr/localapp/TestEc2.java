package dsp.ocr.localapp;

import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.Settings;
import dsp.ocr.common.Storage;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

/**
 * The EC2 side of the client's tests (ec2-deployment). Every test of the client runs on a {@link FakeEc2}, never on the real
 * EC2: even the tests against the real SQS and S3 get an EC2 that already has an available manager, so that no test of the
 * client can launch an instance.
 */
final class TestEc2 {
    static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private TestEc2() {
    }

    static Settings settings(String bucket, int cap) {
        return new Settings("us-east-1", bucket, "ami-0abc", "t3.small", "t3.micro", cap);
    }

    /** A fake EC2 that has one active manager with a heartbeat 10 seconds old and room for 2 clients: the client launches nothing. */
    static FakeEc2 withAvailableManager() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.add("running", managerTags("active", NOW.minusSeconds(10), 0, 2));
        return ec2;
    }

    static Map<String, String> managerTags(String status, Instant heartbeat, int clients, int capacity) {
        return Map.of(Instances.ROLE, "manager", Instances.STATUS, status, Instances.HEARTBEAT, heartbeat.toString(),
                Instances.CLIENTS, Integer.toString(clients), Instances.CAPACITY, Integer.toString(capacity));
    }

    static ClientEc2 over(FakeEc2 ec2, FakeS3 s3, String bucket, int cap, Path jarFolder) {
        Settings settings = settings(bucket, cap);
        Instances instances = new Instances(ec2);
        return new ClientEc2(instances, new Launcher(ec2, instances, settings, Map.of()),
                new JarUpload(new Storage(s3), bucket, jarFolder), settings, CLOCK);
    }

    /** For the tests that must never launch: an available manager, and a folder of JARs that does not exist. */
    static ClientEc2 neverLaunching(FakeS3 s3, String bucket) {
        return over(withAvailableManager(), s3, bucket, 9, Path.of("no-such-folder"));
    }
}
