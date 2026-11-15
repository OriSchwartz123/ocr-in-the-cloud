package dsp.ocr.common;

import java.util.LinkedHashMap;
import java.util.Map;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.CreditSpecificationRequest;
import software.amazon.awssdk.services.ec2.model.IamInstanceProfileSpecification;
import software.amazon.awssdk.services.ec2.model.ResourceType;
import software.amazon.awssdk.services.ec2.model.RunInstancesRequest;
import software.amazon.awssdk.services.ec2.model.ShutdownBehavior;
import software.amazon.awssdk.services.ec2.model.Tag;
import software.amazon.awssdk.services.ec2.model.TagSpecification;

/**
 * The one place that launches an instance (ec2-deployment, design D2): it counts the system's instances, refuses at the
 * cap, and sends exactly one {@code RunInstances} for exactly one instance (0003). The request has the instance
 * profile, a shutdown from inside that terminates (0008), the machine image and the instance type, the tags (set in the
 * request itself, 0002), the user-data, and, for a t3 type, the credit mode that the caller asks for: standard for a manager, unlimited for a worker (0024). It names no key pair, and carries
 * no credential (0011).
 *
 * <p>The cap is the one of the settings, and in addition a limit of its own that no setting can raise: never more than
 * {@link #NEVER_MORE_THAN} instances, because 20 deactivate the account (the safety rules of the change).
 */
public final class Launcher {
    /** The most instances the system may have: the 20th deactivates the AWS Academy account. */
    public static final int NEVER_MORE_THAN = 19;

    private static final String INSTANCE_PROFILE = "LabInstanceProfile";

    /**
     * The CPU credit mode of a t3 instance (0024, "The CPU credit mode"). The manager is launched {@link #STANDARD}: it mostly
     * waits for queues, and standard keeps its cost at the price of the instance. A worker is launched {@link #UNLIMITED}: it
     * does OCR for minutes, a new instance has no credits (a T3 gets no launch credits), and in standard mode it would be
     * limited to its baseline. The caller says which; the mode is set only for a t3 type.
     */
    public enum CreditMode {
        STANDARD("standard"),
        UNLIMITED("unlimited");

        private final String apiValue;

        CreditMode(String apiValue) {
            this.apiValue = apiValue;
        }
    }

    /** The cap holds: nothing was launched. The caller says that the system is full (0003). */
    public static final class CapReachedException extends RuntimeException {
        private final int count;
        private final int cap;

        CapReachedException(int count, int cap) {
            super("the system has " + count + " instances, and the cap is " + cap);
            this.count = count;
            this.cap = cap;
        }

        public int count() {
            return count;
        }

        public int cap() {
            return cap;
        }
    }

    private final Ec2Client ec2;
    private final Instances instances;
    private final Settings settings;
    private final Map<String, String> extraTags;

    /** {@code extraTags} is what only a test passes (the tag of its run, rule 2); the product passes none. */
    public Launcher(Ec2Client ec2, Instances instances, Settings settings, Map<String, String> extraTags) {
        this.ec2 = ec2;
        this.instances = instances;
        this.settings = settings;
        this.extraTags = Map.copyOf(extraTags);
    }

    /**
     * Counts the system's instances and launches one. Returns its instance ID.
     *
     * @throws CapReachedException if the count is already at the cap, or at 19; nothing is launched
     */
    public String launch(String instanceType, CreditMode creditMode, Map<String, String> tags, String script) {
        int count = instances.system().size();
        int cap = Math.min(settings.instancesGlobalCap(), NEVER_MORE_THAN);
        if (count >= cap) {
            throw new CapReachedException(count, settings.instancesGlobalCap());
        }
        Map<String, String> allTags = new LinkedHashMap<>(tags);
        allTags.putAll(extraTags);
        RunInstancesRequest.Builder request = RunInstancesRequest.builder()
                .imageId(settings.amiId())
                .instanceType(instanceType)
                .minCount(1)
                .maxCount(1)
                .iamInstanceProfile(IamInstanceProfileSpecification.builder().name(INSTANCE_PROFILE).build())
                .instanceInitiatedShutdownBehavior(ShutdownBehavior.TERMINATE)
                .userData(UserData.encode(script))
                .tagSpecifications(TagSpecification.builder().resourceType(ResourceType.INSTANCE)
                        .tags(allTags.entrySet().stream()
                                .map(e -> Tag.builder().key(e.getKey()).value(e.getValue()).build()).toList())
                        .build());
        if (instanceType.startsWith("t3.")) {
            request.creditSpecification(CreditSpecificationRequest.builder().cpuCredits(creditMode.apiValue).build());
        }
        return ec2.runInstances(request.build()).instances().get(0).instanceId();
    }
}
