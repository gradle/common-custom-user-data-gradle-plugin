package com.gradle;

import com.gradle.CustomBuildScanEnhancements.SuspensionDetection;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// SIGSTOP freezes the Gradle daemon the way a sleeping laptop does. Every thread stops, and the wall clock keeps running
@EnabledOnOs({OS.LINUX, OS.MAC})
public class SuspensionDetectionFunctionalTest {

    private static final Pattern SUSPENDED_LINE = Pattern.compile("The build process was suspended for (\\d+) ms");
    // Longer than the detection threshold plus one sample interval, so the delay always counts
    private static final long SUSPEND_MILLIS = 13_000;
    private static final long MINIMUM_REPORTED_MILLIS = SUSPEND_MILLIS - SuspensionDetection.SAMPLE_INTERVAL_MILLIS;
    // Holds every environment variable that CiUtils.isCi reads, so keep the two in step
    private static final List<String> CI_VARIABLES = Arrays.asList(
        "CI", "JENKINS_URL", "HUDSON_URL", "TEAMCITY_VERSION", "CIRCLE_BUILD_URL", "bamboo_resultsUrl", "GITHUB_ACTIONS",
        "GITLAB_CI", "TRAVIS_JOB_ID", "BITRISE_BUILD_URL", "GO_SERVER_URL", "TF_BUILD", "BUILDKITE");

    private static final String AWAIT_RELEASE = String.join("\n",
        "class Signals {",
        "static void awaitRelease(File signals) {",
        "    signals.mkdirs()",
        "    def pid = new File(signals, 'pid.tmp')",
        "    pid.text = ProcessHandle.current().pid().toString()",
        "    java.nio.file.Files.move(pid.toPath(), new File(signals, 'pid').toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)",
        "    def release = new File(signals, 'release')",
        "    long deadline = System.nanoTime() + 120_000_000_000L",
        "    while (!release.exists()) {",
        "        if (System.nanoTime() > deadline) throw new GradleException('The test never released the build')",
        "        Thread.sleep(50)",
        "    }",
        "}",
        "}",
        "");

    @TempDir
    Path projectDir;

    private Path signals;

    // GradleRunner passes the environment of the test process to the build. On CI, that environment includes CI variables
    private final Map<String, String> environment = localEnvironment();
    private final List<String> arguments = new ArrayList<>(Arrays.asList("awaitRelease", "--configuration-cache", "--info"));

    @BeforeEach
    public void createProject() throws IOException {
        signals = projectDir.resolve("signals");
        write("settings.gradle", settingsScript("suspended", ""));
        write("build.gradle", AWAIT_RELEASE + String.join("\n",
            "abstract class AwaitRelease extends DefaultTask {",
            "    @Internal abstract DirectoryProperty getSignals()",
            "    @TaskAction void run() { Signals.awaitRelease(signals.get().asFile) }",
            "}",
            "tasks.register('awaitRelease', AwaitRelease) {",
            "    signals = layout.projectDirectory.dir('signals')",
            "}",
            ""));
    }

    @Test
    public void detectsSuspensionWhenTheConfigurationCacheIsReused() throws Exception {
        BuildResult storing = runReleasedAtOnce();
        assertNotSuspended(storing);

        BuildResult reusing = runSuspended();

        assertTrue(reusing.getOutput().contains("Reusing configuration cache."), reusing.getOutput());
        assertSuspended(reusing);
    }

    @Test
    public void doesNotCarrySuspendedTimeIntoTheNextBuildOnTheSameDaemon() throws Exception {
        BuildResult suspended = runSuspended();
        long suspendedDaemon = readPid();
        assertSuspended(suspended);

        BuildResult next = runReleasedAtOnce();

        assertEquals(suspendedDaemon, readPid(), "both builds must run on the same daemon");
        assertNotSuspended(next);
    }

    @Test
    public void includedBuildDoesNotRestartTheSampler() throws Exception {
        // The root settings script pauses the build before Gradle evaluates the included build's settings
        write("settings.gradle", settingsScript("suspended", AWAIT_RELEASE + String.join("\n",
            "Signals.awaitRelease(new File(settingsDir, 'signals'))",
            "includeBuild('included')",
            "")));
        write("build.gradle", "tasks.register('awaitRelease')\n");
        write("included/settings.gradle", settingsScript("included", ""));

        BuildResult result = runSuspended();

        assertSuspended(result);
    }

    @Test
    public void detectsNoSuspensionOnCi() throws Exception {
        environment.put("CI", "true");

        BuildResult result = runSuspended();

        assertNotSuspended(result);
    }

    @Test
    public void detectsNoSuspensionWhenTurnedOffBySystemProperty() throws Exception {
        arguments.add("-Ddevelocity.suspensionDetection.enabled=false");

        BuildResult result = runSuspended();

        assertNotSuspended(result);
    }

    @Test
    public void detectsNoSuspensionWhenTurnedOffByEnvironmentVariable() throws Exception {
        environment.put("DEVELOCITY_SUSPENSIONDETECTION_ENABLED", "false");

        BuildResult result = runSuspended();

        assertNotSuspended(result);
    }

    @Test
    public void detectsSuspensionWhenTheSwitchHasAValueOtherThanFalse() throws Exception {
        arguments.add("-Ddevelocity.suspensionDetection.enabled=no");

        BuildResult result = runSuspended();

        assertSuspended(result);
    }

    private BuildResult runReleasedAtOnce() throws IOException {
        resetSignals();
        Files.createFile(signals.resolve("release"));
        return runner().build();
    }

    private BuildResult runSuspended() throws Exception {
        resetSignals();
        CompletableFuture<BuildResult> build = CompletableFuture.supplyAsync(() -> runner().build());
        String pid = Long.toString(awaitPid(build));

        signal("-STOP", pid);
        try {
            Thread.sleep(SUSPEND_MILLIS);
        } finally {
            signal("-CONT", pid);
        }

        Files.createFile(signals.resolve("release"));
        return build.get(2, TimeUnit.MINUTES);
    }

    private long awaitPid(CompletableFuture<BuildResult> build) throws Exception {
        Path pid = signals.resolve("pid");
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
        while (!Files.exists(pid)) {
            if (build.isDone()) {
                build.get();
                throw new AssertionError("The build finished before it reached the pause");
            }
            if (System.nanoTime() > deadline) {
                throw new TimeoutException("The build never reached the pause");
            }
            Thread.sleep(50);
        }
        return readPid();
    }

    private long readPid() throws IOException {
        return Long.parseLong(new String(Files.readAllBytes(signals.resolve("pid")), StandardCharsets.UTF_8).trim());
    }

    private void resetSignals() throws IOException {
        Files.createDirectories(signals);
        Files.deleteIfExists(signals.resolve("pid"));
        Files.deleteIfExists(signals.resolve("release"));
    }

    private GradleRunner runner() {
        return GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withEnvironment(environment)
            .withArguments(arguments);
    }

    private static Map<String, String> localEnvironment() {
        Map<String, String> environment = new HashMap<>(System.getenv());
        environment.keySet().removeAll(CI_VARIABLES);
        environment.remove("DEVELOCITY_SUSPENSIONDETECTION_ENABLED");
        return environment;
    }

    private static void signal(String signal, String pid) throws IOException, InterruptedException {
        Process kill = new ProcessBuilder("kill", signal, pid).inheritIO().start();
        assertEquals(0, kill.waitFor(), "kill " + signal + " " + pid);
    }

    private static void assertSuspended(BuildResult result) {
        Matcher matcher = SUSPENDED_LINE.matcher(result.getOutput());
        assertTrue(matcher.find(), result.getOutput());
        long suspendedMillis = Long.parseLong(matcher.group(1));
        assertTrue(suspendedMillis >= MINIMUM_REPORTED_MILLIS, "suspended for " + suspendedMillis + " ms, expected at least " + MINIMUM_REPORTED_MILLIS);
        assertFalse(matcher.find(), "reported more than once: " + result.getOutput());
    }

    private static void assertNotSuspended(BuildResult result) {
        assertFalse(SUSPENDED_LINE.matcher(result.getOutput()).find(), result.getOutput());
    }

    private static String settingsScript(String name, String body) {
        return String.join("\n",
            "plugins {",
            "    id 'com.gradle.develocity' version '4.6.2'",
            "    id 'com.gradle.common-custom-user-data-gradle-plugin'",
            "}",
            "develocity {",
            "    buildScan {",
            "        publishing.onlyIf { false }",
            "    }",
            "}",
            "rootProject.name = '" + name + "'",
            body);
    }

    private void write(String path, String content) throws IOException {
        Path file = projectDir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }

}
