package dsp.ocr.common;

import java.util.function.Consumer;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.InstanceProfileCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.profiles.ProfileFileSystemSetting;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.Ec2ClientBuilder;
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

    /** The EC2 client of the client and of the manager: the same region, source and retry strategy as the others (0009). */
    public static Ec2Client ec2(Settings settings, CredentialsSource source) {
        return ec2(settings, source, builder -> { });
    }

    /** For tests only; see {@link #sqs(Settings, CredentialsSource, Consumer)}. */
    static Ec2Client ec2(Settings settings, CredentialsSource source, Consumer<Ec2ClientBuilder> customizer) {
        Ec2ClientBuilder builder = Ec2Client.builder()
                .region(Region.of(settings.awsRegion()))
                .credentialsProvider(provider(source))
                .overrideConfiguration(o -> o.retryStrategy(RetryMode.STANDARD));
        customizer.accept(builder);
        return builder.build();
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

    /**
     * Checks, before the first call to AWS, that the credentials file has credentials for the profile (0009). It reads
     * the local file only and makes no call to AWS, so credentials that have expired pass it. The credentials it
     * resolves are dropped at once and never printed. For the instance profile it asks the metadata service of the
     * instance once (0009, "No credentials at the worker's startup").
     *
     * @throws MissingCredentialsException if there are none; the message names the profile, or LabInstanceProfile
     */
    public static void requireCredentials(CredentialsSource source) {
        switch (source) {
            case CREDENTIALS_FILE -> {
                try (ProfileCredentialsProvider provider = ProfileCredentialsProvider.create()) {
                    requireCredentials(provider, ProfileFileSystemSetting.AWS_PROFILE.getStringValueOrThrow());
                }
            }
            case INSTANCE_PROFILE -> {
                try (InstanceProfileCredentialsProvider provider = InstanceProfileCredentialsProvider.create()) {
                    requireInstanceProfile(provider);
                }
            }
        }
    }

    /** For tests: a provider that fails the way the instance profile provider does; no test calls the real service. */
    static void requireInstanceProfile(AwsCredentialsProvider provider) {
        try {
            provider.resolveCredentials();
        } catch (SdkClientException e) {
            throw new MissingCredentialsException("no AWS credentials were found for the instance profile "
                    + "LabInstanceProfile; check that the instance was launched with it", e);
        }
    }

    /** For tests: a provider on a credentials file in a temporary folder, and the profile name it reads. */
    static void requireCredentials(AwsCredentialsProvider provider, String profileName) {
        try {
            provider.resolveCredentials();
        } catch (SdkClientException e) {
            throw new MissingCredentialsException("no AWS credentials were found in the credentials file for the profile '"
                    + profileName + "'; copy them from AWS Details (AWS Academy) into the credentials file", e);
        }
    }

    private static AwsCredentialsProvider provider(CredentialsSource source) {
        return switch (source) {
            case CREDENTIALS_FILE -> ProfileCredentialsProvider.create();
            case INSTANCE_PROFILE -> InstanceProfileCredentialsProvider.create();
        };
    }
}
