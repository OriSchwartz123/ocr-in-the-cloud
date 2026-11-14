package dsp.ocr.manager;

import software.amazon.awssdk.imds.Ec2MetadataClient;

/**
 * What the manager reads from the instance metadata service of its own instance (0022, "The source of the launch time on
 * EC2"): its instance ID. One interface, so that the tests give the ID and no test calls a metadata service.
 */
@FunctionalInterface
interface InstanceMetadata {
    String instanceId();

    /**
     * The real service, through the SDK's {@code Ec2MetadataClient} (the artifact {@code imds}, 0009), which uses IMDSv2 as
     * the instances require. It fails on a computer that is not an EC2 instance, which is why a local manager takes
     * {@code environment=local}, and never calls it.
     */
    static InstanceMetadata service() {
        return () -> {
            try (Ec2MetadataClient client = Ec2MetadataClient.create()) {
                return client.get("/latest/meta-data/instance-id").asString();
            }
        };
    }
}
