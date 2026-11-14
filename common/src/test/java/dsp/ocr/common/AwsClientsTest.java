package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.InstanceProfileCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.StandardRetryStrategy;
import software.amazon.awssdk.retries.api.RetryStrategy;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Tasks 3.1 and 3.2. No test reads a credentials file or calls AWS: the only server is a socket on this computer. */
class AwsClientsTest {
    private static Settings settings(String region) {
        return new Settings(region, "bucket", "ami-1", "t3.small", "t3.medium", 9);
    }

    @ParameterizedTest
    @EnumSource(CredentialsSource.class)
    void regionComesFromTheSettings(CredentialsSource source) {
        try (SqsClient sqs = AwsClients.sqs(settings("us-west-2"), source);
             S3Client s3 = AwsClients.s3(settings("us-west-2"), source)) {
            assertEquals(Region.US_WEST_2, sqs.serviceClientConfiguration().region());
            assertEquals(Region.US_WEST_2, s3.serviceClientConfiguration().region());
        }
    }

    @ParameterizedTest
    @EnumSource(CredentialsSource.class)
    void retryStrategyIsStandardWithThreeAttempts(CredentialsSource source) {
        try (SqsClient sqs = AwsClients.sqs(settings("us-east-1"), source);
             S3Client s3 = AwsClients.s3(settings("us-east-1"), source)) {
            RetryStrategy sqsStrategy = sqs.serviceClientConfiguration().overrideConfiguration().retryStrategy().orElseThrow();
            RetryStrategy s3Strategy = s3.serviceClientConfiguration().overrideConfiguration().retryStrategy().orElseThrow();
            assertInstanceOf(StandardRetryStrategy.class, sqsStrategy);
            assertInstanceOf(StandardRetryStrategy.class, s3Strategy);
            assertEquals(3, sqsStrategy.maxAttempts());
            assertEquals(3, s3Strategy.maxAttempts());
        }
    }

    /** The source is read from the client's configuration, with no call: one provider, and no chain (task 3.2). */
    @Test
    void credentialsFileSourceIsAProfileProvider() {
        try (SqsClient sqs = AwsClients.sqs(settings("us-east-1"), CredentialsSource.CREDENTIALS_FILE);
             S3Client s3 = AwsClients.s3(settings("us-east-1"), CredentialsSource.CREDENTIALS_FILE)) {
            assertEquals(ProfileCredentialsProvider.class, sqs.serviceClientConfiguration().credentialsProvider().getClass());
            assertEquals(ProfileCredentialsProvider.class, s3.serviceClientConfiguration().credentialsProvider().getClass());
        }
    }

    @Test
    void instanceProfileSourceIsAnInstanceProfileProvider() {
        try (SqsClient sqs = AwsClients.sqs(settings("us-east-1"), CredentialsSource.INSTANCE_PROFILE);
             S3Client s3 = AwsClients.s3(settings("us-east-1"), CredentialsSource.INSTANCE_PROFILE)) {
            assertEquals(InstanceProfileCredentialsProvider.class,
                    sqs.serviceClientConfiguration().credentialsProvider().getClass());
            assertEquals(InstanceProfileCredentialsProvider.class,
                    s3.serviceClientConfiguration().credentialsProvider().getClass());
        }
    }

    /**
     * Counts the attempts of a real client: a server on 127.0.0.1 that closes every connection at once. Each attempt is
     * one connection, so exactly 3 connections means 3 attempts in total (design D9).
     */
    @ParameterizedTest
    @EnumSource(CredentialsSource.class)
    void sqsClientMakesExactlyThreeAttempts(CredentialsSource source) throws Exception {
        try (ClosingServer server = new ClosingServer()) {
            try (SqsClient sqs = AwsClients.sqs(settings("us-east-1"), source, builder -> builder
                    .endpointOverride(server.uri()).credentialsProvider(AnonymousCredentialsProvider.create()))) {
                assertThrows(SdkClientException.class, sqs::listQueues);
            }
            assertEquals(3, server.connections());
        }
    }

    @ParameterizedTest
    @EnumSource(CredentialsSource.class)
    void s3ClientMakesExactlyThreeAttempts(CredentialsSource source) throws Exception {
        try (ClosingServer server = new ClosingServer()) {
            try (S3Client s3 = AwsClients.s3(settings("us-east-1"), source, builder -> builder
                    .endpointOverride(server.uri()).forcePathStyle(true)
                    .credentialsProvider(AnonymousCredentialsProvider.create()))) {
                assertThrows(SdkClientException.class, s3::listBuckets);
            }
            assertEquals(3, server.connections());
        }
    }

    // ---- the EC2 client (ec2-deployment, task 2.1; 0009, "The EC2 client")

    @ParameterizedTest
    @EnumSource(CredentialsSource.class)
    void ec2RegionComesFromTheSettings(CredentialsSource source) {
        try (Ec2Client ec2 = AwsClients.ec2(settings("us-west-2"), source)) {
            assertEquals(Region.US_WEST_2, ec2.serviceClientConfiguration().region());
        }
    }

    @ParameterizedTest
    @EnumSource(CredentialsSource.class)
    void ec2RetryStrategyIsStandardWithThreeAttempts(CredentialsSource source) {
        try (Ec2Client ec2 = AwsClients.ec2(settings("us-east-1"), source)) {
            RetryStrategy strategy = ec2.serviceClientConfiguration().overrideConfiguration().retryStrategy().orElseThrow();
            assertInstanceOf(StandardRetryStrategy.class, strategy);
            assertEquals(3, strategy.maxAttempts());
        }
    }

    @Test
    void ec2UsesOnlyTheSourceOfTheComponent() {
        try (Ec2Client file = AwsClients.ec2(settings("us-east-1"), CredentialsSource.CREDENTIALS_FILE);
             Ec2Client instance = AwsClients.ec2(settings("us-east-1"), CredentialsSource.INSTANCE_PROFILE)) {
            assertEquals(ProfileCredentialsProvider.class, file.serviceClientConfiguration().credentialsProvider().getClass());
            assertEquals(InstanceProfileCredentialsProvider.class,
                    instance.serviceClientConfiguration().credentialsProvider().getClass());
        }
    }

    @ParameterizedTest
    @EnumSource(CredentialsSource.class)
    void ec2ClientMakesExactlyThreeAttempts(CredentialsSource source) throws Exception {
        try (ClosingServer server = new ClosingServer()) {
            try (Ec2Client ec2 = AwsClients.ec2(settings("us-east-1"), source, builder -> builder
                    .endpointOverride(server.uri()).credentialsProvider(AnonymousCredentialsProvider.create()))) {
                assertThrows(SdkClientException.class, ec2::describeInstances);
            }
            assertEquals(3, server.connections());
        }
    }

    /** A server that counts the connections it gets and closes each one without an answer. */
    private static final class ClosingServer implements AutoCloseable {
        private final ServerSocket socket;
        private final AtomicInteger connections = new AtomicInteger();

        ClosingServer() throws IOException {
            socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread thread = new Thread(() -> {
                while (!socket.isClosed()) {
                    try {
                        socket.accept().close();
                        connections.incrementAndGet();
                    } catch (IOException e) {
                        return;
                    }
                }
            }, "closing-server");
            thread.setDaemon(true);
            thread.start();
        }

        URI uri() {
            return URI.create("http://127.0.0.1:" + socket.getLocalPort());
        }

        int connections() {
            return connections.get();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
