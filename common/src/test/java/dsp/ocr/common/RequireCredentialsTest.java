package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.profiles.ProfileFile;

/** Task 3.3 of client-aws-wiring (0009). Only credentials files in a temporary folder are read, never the real one. */
class RequireCredentialsTest {
    private static final String SECRET_MARKER = "FAKE-SECRET-VALUE-FOR-TEST";

    @TempDir
    Path folder;

    private ProfileCredentialsProvider providerOn(Path file, String profile) {
        return ProfileCredentialsProvider.builder()
                .profileFile(ProfileFile.builder().content(file).type(ProfileFile.Type.CREDENTIALS).build())
                .profileName(profile).build();
    }

    private Path credentialsFile(String text) throws IOException {
        Path file = folder.resolve("credentials");
        Files.writeString(file, text);
        return file;
    }

    /**
     * The SDK's default loader skips a credentials file that does not exist, so the provider then sees a file with no
     * profile at all. An empty file is that same state, and the profile file builder cannot be given a missing path.
     */
    @Test
    void noCredentialsFileGivesTheExceptionWithTheProfileName() throws IOException {
        Path file = credentialsFile("");
        try (ProfileCredentialsProvider provider = providerOn(file, "default")) {
            MissingCredentialsException e = assertThrows(MissingCredentialsException.class,
                    () -> AwsClients.requireCredentials(provider, "default"));
            assertTrue(e.getMessage().contains("'default'"));
        }
    }

    @Test
    void aFileWithoutTheProfileGivesTheExceptionWithTheProfileName() throws IOException {
        Path file = credentialsFile("[other]\naws_access_key_id = AAAA\naws_secret_access_key = " + SECRET_MARKER + "\n");
        try (ProfileCredentialsProvider provider = providerOn(file, "expired-check")) {
            MissingCredentialsException e = assertThrows(MissingCredentialsException.class,
                    () -> AwsClients.requireCredentials(provider, "expired-check"));
            assertTrue(e.getMessage().contains("'expired-check'"));
            assertFalse(e.getMessage().contains(SECRET_MARKER));
        }
    }

    @Test
    void aFileWithTheProfilePasses() throws IOException {
        Path file = credentialsFile("[default]\naws_access_key_id = AAAA\naws_secret_access_key = " + SECRET_MARKER + "\n");
        try (ProfileCredentialsProvider provider = providerOn(file, "default")) {
            assertDoesNotThrow(() -> AwsClients.requireCredentials(provider, "default"));
        }
    }


    // ---- the instance profile (worker-loop, 3.4)

    @Test
    void aFailingInstanceProfileGivesTheExceptionThatNamesLabInstanceProfileAndNoKey() {
        software.amazon.awssdk.auth.credentials.AwsCredentialsProvider failing = () -> {
            throw software.amazon.awssdk.core.exception.SdkClientException.create("Unable to load credentials " + SECRET_MARKER);
        };
        MissingCredentialsException e = assertThrows(MissingCredentialsException.class,
                () -> AwsClients.requireInstanceProfile(failing));
        assertTrue(e.getMessage().contains("LabInstanceProfile"), e.getMessage());
        assertFalse(e.getMessage().contains(SECRET_MARKER));
    }

    @Test
    void anInstanceProfileThatResolvesPasses() {
        software.amazon.awssdk.auth.credentials.AwsCredentialsProvider ok = () ->
                software.amazon.awssdk.auth.credentials.AwsBasicCredentials.create("AAAA", SECRET_MARKER);
        assertDoesNotThrow(() -> AwsClients.requireInstanceProfile(ok));
    }
}
