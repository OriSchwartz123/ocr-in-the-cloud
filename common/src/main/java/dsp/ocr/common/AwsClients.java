package dsp.ocr.common;

import java.util.function.Consumer;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.InstanceProfileCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;

/**
 * Creates the SQS and S3 clients of a component (design D2). The region comes only from the settings, the credentials
 * from the one source of the component, and the retry strategy is {@code standard} for everyone (0009, 0020).
 * A component creates one client of each kind, shares it between its threads (the SDK clients are thread-safe) and
 * closes it at its end.
 */
public final class AwsClients {
    private AwsClients() {
    }

    public static SqsClient sqs(Settings settings, CredentialsSource source) {
        return sqs(settings, source, builder -> { });
    }

    public static S3Client s3(Settings settings, CredentialsSource source) {
        return s3(settings, source, builder -> { });
    }

    /** For tests only: the customizer may set an endpoint and credentials, but must not change the retry strategy. */
    static SqsClient sqs(Settings settings, CredentialsSource source, Consumer<SqsClientBuilder> customizer) {
        SqsClientBuilder builder = SqsClient.builder()
                .region(Region.of(settings.awsRegion()))
                .credentialsProvider(provider(source))
                .overrideConfiguration(o -> o.retryStrategy(RetryMode.STANDARD));
        customizer.accept(builder);
        return builder.build();
    }

    /** For tests only; see {@link #sqs(Settings, CredentialsSource, Consumer)}. */
    static S3Client s3(Settings settings, CredentialsSource source, Consumer<S3ClientBuilder> customizer) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(settings.awsRegion()))
                .credentialsProvider(provider(source))
                .overrideConfiguration(o -> o.retryStrategy(RetryMode.STANDARD));
        customizer.accept(builder);
        return builder.build();
    }

    private static AwsCredentialsProvider provider(CredentialsSource source) {
        return switch (source) {
            case CREDENTIALS_FILE -> ProfileCredentialsProvider.create();
            case INSTANCE_PROFILE -> InstanceProfileCredentialsProvider.create();
        };
    }
}
