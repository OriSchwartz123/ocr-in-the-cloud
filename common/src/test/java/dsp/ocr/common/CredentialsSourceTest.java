package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The parsing of the {@code credentials} argument, shared by the manager and the worker (manager-core, task 3.4). */
class CredentialsSourceTest {
    @Test
    void instanceAndNoValueGiveTheInstanceProfile() {
        assertEquals(CredentialsSource.INSTANCE_PROFILE, CredentialsSource.fromArgument("instance"));
        assertEquals(CredentialsSource.INSTANCE_PROFILE, CredentialsSource.fromArgument(null));
    }

    @Test
    void profileGivesTheCredentialsFile() {
        assertEquals(CredentialsSource.CREDENTIALS_FILE, CredentialsSource.fromArgument("profile"));
    }

    @Test
    void anotherValueIsASettingsErrorThatNamesTheKeyAndNeverPrintsTheValue() {
        SettingsException error = assertThrows(SettingsException.class, () -> CredentialsSource.fromArgument("env-SECRETLOOKING"));
        assertTrue(error.getMessage().contains("credentials"), error.getMessage());
        assertTrue(error.getMessage().contains("'instance' or 'profile'"), error.getMessage());
        assertFalse(error.getMessage().contains("SECRETLOOKING"), error.getMessage());
    }
}
