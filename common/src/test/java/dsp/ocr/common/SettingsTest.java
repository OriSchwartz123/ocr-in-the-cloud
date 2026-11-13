package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SettingsTest {
    static Map<String, String> valid() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("aws.region", "us-east-1");
        m.put("s3.bucket", "my-bucket-123");
        m.put("ami.id", "ami-0abc123");
        m.put("manager.instance.type", "t3.small");
        m.put("worker.instance.type", "t3.medium");
        m.put("instances.global.cap", "9");
        return m;
    }

    private static String errorFor(Map<String, String> values) {
        return assertThrows(SettingsException.class, () -> Settings.fromMap(values)).getMessage();
    }

    @Test
    void allKeysValid() {
        Settings s = Settings.fromMap(valid());
        assertEquals("us-east-1", s.awsRegion());
        assertEquals("my-bucket-123", s.s3Bucket());
        assertEquals("ami-0abc123", s.amiId());
        assertEquals("t3.small", s.managerInstanceType());
        assertEquals("t3.medium", s.workerInstanceType());
        assertEquals(9, s.instancesGlobalCap());
    }

    @Test
    void missingKeyIsNamed() {
        Map<String, String> m = valid();
        m.remove("ami.id");
        assertTrue(errorFor(m).contains("ami.id"));
    }

    @Test
    void unknownKeyIsNamedButItsValueIsNot() {
        Map<String, String> m = valid();
        m.put("aws_secret_access_key", "SUPERSECRETVALUE");
        String error = errorFor(m);
        assertTrue(error.contains("aws_secret_access_key"), error);
        assertFalse(error.contains("SUPERSECRETVALUE"), error);
    }

    @Test
    void valueWithSpaceIsRejected() {
        Map<String, String> m = valid();
        m.put("s3.bucket", "my bucket");
        assertTrue(errorFor(m).contains("s3.bucket"));
    }

    @Test
    void unsafeCharactersAreRejected() {
        for (String bad : new String[] {"a;b", "a\"b", "a'b", "a$b", "a b"}) {
            Map<String, String> m = valid();
            m.put("ami.id", bad);
            assertTrue(errorFor(m).contains("ami.id"), bad);
        }
    }

    @Test
    void otherRegionIsRejectedWithAllowedValues() {
        Map<String, String> m = valid();
        m.put("aws.region", "eu-west-1");
        String error = errorFor(m);
        assertTrue(error.contains("aws.region") && error.contains("us-east-1") && error.contains("us-west-2"), error);
    }

    @Test
    void capOutOfRangeOrNotANumber() {
        for (String bad : new String[] {"20", "nine", "3", "0", "-1", "4.5"}) {
            Map<String, String> m = valid();
            m.put("instances.global.cap", bad);
            assertTrue(errorFor(m).contains("instances.global.cap"), bad);
        }
        Map<String, String> four = valid();
        four.put("instances.global.cap", "4");
        assertEquals(1, Settings.fromMap(four).perManagerWorkerCap());
        Map<String, String> nineteen = valid();
        nineteen.put("instances.global.cap", "19");
        assertEquals(16, Settings.fromMap(nineteen).perManagerWorkerCap());
    }

    @Test
    void perManagerWorkerCapIsCapMinusThree() {
        assertEquals(6, Settings.fromMap(valid()).perManagerWorkerCap());
    }
}
