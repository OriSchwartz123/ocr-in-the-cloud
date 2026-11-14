package dsp.ocr.common;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.CreateTagsRequest;
import software.amazon.awssdk.services.ec2.model.CreateTagsResponse;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;
import software.amazon.awssdk.services.ec2.model.Filter;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.InstanceState;
import software.amazon.awssdk.services.ec2.model.InstanceStateName;
import software.amazon.awssdk.services.ec2.model.Reservation;
import software.amazon.awssdk.services.ec2.model.ResourceType;
import software.amazon.awssdk.services.ec2.model.RunInstancesRequest;
import software.amazon.awssdk.services.ec2.model.RunInstancesResponse;
import software.amazon.awssdk.services.ec2.model.StopInstancesRequest;
import software.amazon.awssdk.services.ec2.model.StopInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Tag;
import software.amazon.awssdk.services.ec2.model.TagSpecification;
import software.amazon.awssdk.services.ec2.model.TerminateInstancesRequest;
import software.amazon.awssdk.services.ec2.model.TerminateInstancesResponse;

/**
 * An in-memory EC2 for local tests (ec2-deployment, design D1). It implements only the calls that the code makes; every
 * other method keeps the SDK's default, which throws. A filter that it does not know is an error, so a wrong filter in
 * the product code fails in a test and not on AWS. No test launches a real instance with it.
 */
public final class FakeEc2 implements Ec2Client {
    private static final class Stored {
        final String id;
        String state;
        final Map<String, String> tags = new LinkedHashMap<>();
        final Instant launchTime;

        Stored(String id, String state, Instant launchTime) {
            this.id = id;
            this.state = state;
            this.launchTime = launchTime;
        }
    }

    private Clock clock = Clock.systemUTC();
    private String launchState = "pending";
    private String terminationState = "terminated";
    private final Map<String, Stored> instances = new LinkedHashMap<>();
    private final Map<String, RuntimeException> failures = new HashMap<>();
    private final Map<String, Integer> skips = new HashMap<>();
    private final List<java.util.function.Consumer<RunInstancesRequest>> afterRunHooks = new ArrayList<>();
    public final List<RunInstancesRequest> runRequests = new ArrayList<>();
    public final List<DescribeInstancesRequest> describeRequests = new ArrayList<>();
    public final List<CreateTagsRequest> tagRequests = new ArrayList<>();
    public final List<TerminateInstancesRequest> terminateRequests = new ArrayList<>();
    public final List<StopInstancesRequest> stopRequests = new ArrayList<>();

    /** The given exception is thrown by the next call of the named method (for example "runInstances"), once. */
    public synchronized void failNext(String method, RuntimeException error) {
        failures.put(method, error);
    }

    /** The exception is thrown by the call of the named method after {@code calls} calls that succeed, once. */
    public synchronized void failAfter(String method, int calls, RuntimeException error) {
        failures.put(method, error);
        skips.put(method, calls);
    }

    /** The clock that gives the launch time of every instance launched from now on. */
    public synchronized void setClock(Clock clock) {
        this.clock = clock;
    }

    /** Runs after every successful {@code runInstances}, in the thread of the caller: a test plays another launcher with it. */
    public synchronized void afterRun(java.util.function.Consumer<RunInstancesRequest> hook) {
        afterRunHooks.add(hook);
    }

    /** The state of an instance right after {@code runInstances}; EC2 gives {@code pending}, which is the default. */
    public synchronized void setLaunchState(String state) {
        this.launchState = state;
    }

    /** The state that {@code terminateInstances} gives: {@code terminated} by default, or {@code shutting-down} as EC2 does first. */
    public synchronized void setTerminationState(String state) {
        this.terminationState = state;
    }

    /** Puts an instance there, as if another component had launched it. Returns its ID. */
    public synchronized String add(String state, Map<String, String> tags) {
        Stored stored = new Stored("i-" + UUID.randomUUID().toString().replace("-", "").substring(0, 17), state, clock.instant());
        stored.tags.putAll(tags);
        instances.put(stored.id, stored);
        return stored.id;
    }

    public synchronized void setState(String instanceId, String state) {
        stored(instanceId).state = state;
    }

    public synchronized String stateOf(String instanceId) {
        return stored(instanceId).state;
    }

    public synchronized Map<String, String> tagsOf(String instanceId) {
        return Map.copyOf(stored(instanceId).tags);
    }

    public synchronized List<String> instanceIds() {
        return List.copyOf(instances.keySet());
    }

    public synchronized int instanceCount() {
        return instances.size();
    }

    private Stored stored(String id) {
        Stored stored = instances.get(id);
        if (stored == null) {
            throw Ec2Exception.builder().message("The instance ID '" + id + "' does not exist").build();
        }
        return stored;
    }

    private void maybeFail(String method) {
        Integer skip = skips.get(method);
        if (skip != null && skip > 0) {
            skips.put(method, skip - 1);
            return;
        }
        RuntimeException error = failures.remove(method);
        if (error != null) {
            throw error;
        }
    }

    @Override
    public String serviceName() {
        return "ec2";
    }

    @Override
    public void close() {
    }

    @Override
    public synchronized RunInstancesResponse runInstances(RunInstancesRequest request) {
        maybeFail("runInstances");
        runRequests.add(request);
        int count = request.maxCount();
        List<Instance> launched = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Stored stored = new Stored("i-" + UUID.randomUUID().toString().replace("-", "").substring(0, 17), launchState,
                    clock.instant());
            for (TagSpecification specification : request.tagSpecifications()) {
                if (specification.resourceType() == ResourceType.INSTANCE) {
                    for (Tag tag : specification.tags()) {
                        stored.tags.put(tag.key(), tag.value());
                    }
                }
            }
            instances.put(stored.id, stored);
            launched.add(toInstance(stored));
        }
        afterRunHooks.forEach(hook -> hook.accept(request));
        return RunInstancesResponse.builder().instances(launched).build();
    }

    @Override
    public synchronized DescribeInstancesResponse describeInstances(DescribeInstancesRequest request) {
        maybeFail("describeInstances");
        describeRequests.add(request);
        List<Instance> found = new ArrayList<>();
        for (Stored stored : instances.values()) {
            if (!request.instanceIds().isEmpty() && !request.instanceIds().contains(stored.id)) {
                continue;
            }
            if (matches(stored, request.filters())) {
                found.add(toInstance(stored));
            }
        }
        if (found.isEmpty()) {
            return DescribeInstancesResponse.builder().reservations(List.of()).build();
        }
        return DescribeInstancesResponse.builder().reservations(Reservation.builder().instances(found).build()).build();
    }

    @Override
    public synchronized CreateTagsResponse createTags(CreateTagsRequest request) {
        maybeFail("createTags");
        tagRequests.add(request);
        for (String id : request.resources()) {
            Stored stored = stored(id);
            for (Tag tag : request.tags()) {
                stored.tags.put(tag.key(), tag.value());
            }
        }
        return CreateTagsResponse.builder().build();
    }

    @Override
    public synchronized TerminateInstancesResponse terminateInstances(TerminateInstancesRequest request) {
        maybeFail("terminateInstances");
        terminateRequests.add(request);
        for (String id : request.instanceIds()) {
            stored(id).state = terminationState;
        }
        return TerminateInstancesResponse.builder().build();
    }

    /** Recorded so that a test can prove it is never called: the system terminates and never stops (rule 2). */
    @Override
    public synchronized StopInstancesResponse stopInstances(StopInstancesRequest request) {
        maybeFail("stopInstances");
        stopRequests.add(request);
        for (String id : request.instanceIds()) {
            stored(id).state = "stopped";
        }
        return StopInstancesResponse.builder().build();
    }

    private static Instance toInstance(Stored stored) {
        List<Tag> tags = new ArrayList<>();
        stored.tags.forEach((key, value) -> tags.add(Tag.builder().key(key).value(value).build()));
        return Instance.builder().instanceId(stored.id).launchTime(stored.launchTime).tags(tags)
                .state(InstanceState.builder().name(InstanceStateName.fromValue(stored.state)).build()).build();
    }

    /** The filters the code uses: {@code tag-key}, {@code tag:<key>} and {@code instance-state-name}, all of them ANDed. */
    private static boolean matches(Stored stored, List<Filter> filters) {
        for (Filter filter : filters) {
            String name = filter.name();
            List<String> values = filter.values();
            boolean ok;
            if (name.equals("tag-key")) {
                ok = values.stream().anyMatch(stored.tags::containsKey);
            } else if (name.startsWith("tag:")) {
                ok = values.contains(stored.tags.get(name.substring(4)));
            } else if (name.equals("instance-state-name")) {
                ok = values.contains(stored.state);
            } else {
                throw new IllegalArgumentException("FakeEc2 does not know the filter '" + name + "'");
            }
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
