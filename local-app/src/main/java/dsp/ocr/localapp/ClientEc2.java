package dsp.ocr.localapp;

import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.Settings;
import java.time.Clock;

/**
 * What the client needs from EC2 and for it (ec2-deployment, design D4): the reads of the managers' tags, the one launcher
 * (which counts and refuses at the cap), the upload of the JARs, the settings that name the manager's instance type and
 * the cap, and the clock that judges a heartbeat. The product builds it from the settings; the tests give fakes. It does
 * not own or close the SDK client.
 */
record ClientEc2(Instances instances, Launcher launcher, JarUpload jars, Settings settings, Clock clock) {
}
