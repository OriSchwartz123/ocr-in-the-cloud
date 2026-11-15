package dsp.ocr.common;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.CreateTagsRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;
import software.amazon.awssdk.services.ec2.model.Filter;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.Tag;

/**
 * The EC2 calls of the system (ec2-deployment, design D1): which instances are the system's, their tags, and the tags
 * that are written. It holds no state, so the threads of a component share one. The system's instances are those with
 * the tag key {@link #ROLE}, in every state except {@code terminated}, {@code stopped} included (0003).
 */
public final class Instances {
    /** The keys of the tags (0002, "The tags"). */
    public static final String ROLE = "dsp-ocr:role";
    public static final String MANAGER_ID = "dsp-ocr:manager-id";
    public static final String CLIENTS = "dsp-ocr:clients";
    public static final String CAPACITY = "dsp-ocr:capacity";
    public static final String STATUS = "dsp-ocr:status";
    public static final String HEARTBEAT = "dsp-ocr:heartbeat";
    /** Set by the tests against AWS only, so that a run's instances are found and terminated (rule 2). */
    public static final String TEST_RUN = "dsp-ocr:test-run";
    /** Written on every manager by the client run with {@code terminate}, with the client ID as its value; never by a manager (0008). */
    public static final String MARKED_FOR_SHUTDOWN = "dsp-ocr:marked-for-shutdown";
    public static final String NAME = "Name";

    public static final String ROLE_MANAGER = "manager";
    public static final String ROLE_WORKER = "worker";

    /** Every state but {@code terminated}: an instance in these states holds a place under the cap (0003). */
    static final List<String> COUNTED_STATES = List.of("pending", "running", "shutting-down", "stopping", "stopped");

    /** The code that EC2 gives for an instance ID it no longer knows. */
    private static final String NOT_FOUND = "InvalidInstanceID.NotFound";

    /** An instance as read from EC2. */
    public record Found(String id, String state, Map<String, String> tags, Instant launchTime) {
    }

    private final Ec2Client ec2;

    public Instances(Ec2Client ec2) {
        this.ec2 = ec2;
    }

    /** The system's instances: the tag key {@code dsp-ocr:role}, every state but {@code terminated}. */
    public List<Found> system() {
        return describe(Filter.builder().name("tag-key").values(ROLE).build(), states());
    }

    /** The managers of the system, in every state but {@code terminated}. */
    public List<Found> managers() {
        return describe(Filter.builder().name("tag:" + ROLE).values(ROLE_MANAGER).build(), states());
    }

    /** The workers that one manager launched (by its manager ID), in every state but {@code terminated}. */
    public List<Found> workersOf(String managerId) {
        return describe(Filter.builder().name("tag:" + ROLE).values(ROLE_WORKER).build(),
                Filter.builder().name("tag:" + MANAGER_ID).values(managerId).build(), states());
    }

    /** Every instance of the region, whatever its tags, in every state but {@code terminated} (the tests' safety, rule 1). */
    public List<Found> notTerminated() {
        return describe(states());
    }

    /** The instances that have the tag key {@code key}, whatever its value, in every state but {@code terminated}. */
    public List<Found> withTagKey(String key) {
        return describe(Filter.builder().name("tag-key").values(key).build(), states());
    }

    /**
     * The instances that have the tag {@code key} with one of the {@code values}. With {@code includeTerminated} also
     * those in the state {@code terminated}, which EC2 still lists for about an hour; the leftovers check of the tests
     * uses that to find the instances of a run.
     */
    public List<Found> withTag(String key, Collection<String> values, boolean includeTerminated) {
        Filter tag = Filter.builder().name("tag:" + key).values(values).build();
        return includeTerminated ? describe(tag) : describe(tag, states());
    }

    /** The launch time of one instance, by the AWS clock (0008, 0022). */
    public Instant launchTime(String instanceId) {
        List<Found> found = ids(instanceId);
        if (found.isEmpty()) {
            throw new IllegalStateException("EC2 does not know the instance " + instanceId);
        }
        return found.get(0).launchTime();
    }

    /**
     * One instance by its ID, in any state ({@code terminated} included, which EC2 lists for about an hour), or empty if EC2
     * no longer lists it (0008: the worker's watch and the manager's read of its own tags).
     */
    public Optional<Found> byId(String instanceId) {
        try {
            return ids(instanceId).stream().findFirst();
        } catch (Ec2Exception e) {
            if (e.awsErrorDetails() != null && NOT_FOUND.equals(e.awsErrorDetails().errorCode())) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** Writes the tags to one instance in one call, overwriting those that exist. */
    public void tag(String instanceId, Map<String, String> tags) {
        tag(List.of(instanceId), tags);
    }

    /** Writes the tags to several instances in one call (the client's marking, 0008). No call for an empty list. */
    public void tag(Collection<String> instanceIds, Map<String, String> tags) {
        if (instanceIds.isEmpty()) {
            return;
        }
        List<Tag> list = tags.entrySet().stream().map(e -> Tag.builder().key(e.getKey()).value(e.getValue()).build()).toList();
        ec2.createTags(CreateTagsRequest.builder().resources(instanceIds).tags(list).build());
    }

    /** Terminates the instances; never stops them (rule 2). No call for an empty list. */
    public void terminate(Collection<String> instanceIds) {
        if (!instanceIds.isEmpty()) {
            ec2.terminateInstances(r -> r.instanceIds(instanceIds));
        }
    }

    private static Filter states() {
        return Filter.builder().name("instance-state-name").values(COUNTED_STATES).build();
    }

    private List<Found> ids(String instanceId) {
        return read(DescribeInstancesRequest.builder().instanceIds(instanceId).build());
    }

    private List<Found> describe(Filter... filters) {
        return read(DescribeInstancesRequest.builder().filters(filters).build());
    }

    private List<Found> read(DescribeInstancesRequest request) {
        List<Found> found = new ArrayList<>();
        ec2.describeInstancesPaginator(request).stream()
                .flatMap(page -> page.reservations().stream())
                .flatMap(reservation -> reservation.instances().stream())
                .forEach(instance -> found.add(toFound(instance)));
        return found;
    }

    private static Found toFound(Instance instance) {
        Map<String, String> tags = instance.tags().stream().collect(Collectors.toMap(Tag::key, Tag::value, (a, b) -> b));
        return new Found(instance.instanceId(), instance.state().nameAsString(), Map.copyOf(tags), instance.launchTime());
    }
}
