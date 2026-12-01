package com.gradle;

import com.gradle.develocity.agent.gradle.adapters.BuildScanAdapter;
import com.gradle.develocity.agent.gradle.adapters.DevelocityAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class CaptureGitMetadataActionTest {

    @TempDir
    Path tempDir;

    static Stream<Arguments> ciBranchEnvCases() {
        return Stream.of(
                Arguments.of("Jenkins", mapOf("JENKINS_URL", "https://jenkins.example", "BRANCH_NAME", "feature/jenkins-no-git"), "feature/jenkins-no-git"),
                Arguments.of("Hudson", mapOf("HUDSON_URL", "https://hudson.example", "BRANCH_NAME", "feature/hudson-no-git"), "feature/hudson-no-git"),
                Arguments.of("GitLab", mapOf("GITLAB_CI", "true", "CI_COMMIT_REF_NAME", "feature/gitlab-no-git"), "feature/gitlab-no-git"),
                Arguments.of("Azure Pipelines", mapOf("TF_BUILD", "True", "BUILD_SOURCEBRANCH", "refs/heads/main"), "refs/heads/main"),
                Arguments.of("Buildkite", mapOf("BUILDKITE", "true", "BUILDKITE_BRANCH", "feature/buildkite-no-git"), "feature/buildkite-no-git"),
                Arguments.of("GitHub Actions", mapOf("GITHUB_ACTIONS", "true", "GITHUB_REF_NAME", "42/merge"), "42/merge")
        );
    }

    @ParameterizedTest(name = "{0} captures branch when git is missing")
    @MethodSource("ciBranchEnvCases")
    public void capturesCiBranchNameWhenGitIsNotInstalled(String ciName, Map<String, String> envVars, String expectedBranch) throws Exception {
        RecordedScan scan = runCaptureAction(tempDir, false, envVars);

        assertEquals(Collections.singletonList(expectedBranch), scan.tags);
        assertEquals(Collections.singletonMap("Git branch", expectedBranch), scan.values);
        assertTrue(scan.links.isEmpty(), "Expected no links when git is not installed");
        assertEquals(0, scan.buildFinishedCount, "Expected no buildFinished callbacks when git is not installed");
    }

    @Test
    public void ignoresBranchNameOutsideCiWhenGitIsNotInstalled() throws Exception {
        RecordedScan scan = runCaptureAction(tempDir, false, mapOf("BRANCH_NAME", "local-branch"));

        assertTrue(scan.tags.isEmpty());
        assertTrue(scan.values.isEmpty());
        assertTrue(scan.links.isEmpty());
        assertEquals(0, scan.buildFinishedCount);
    }

    @Test
    public void ignoresEmptyBranchNameWhenGitIsNotInstalled() throws Exception {
        RecordedScan scan = runCaptureAction(tempDir, false, mapOf("JENKINS_URL", "https://jenkins.example", "BRANCH_NAME", ""));

        assertTrue(scan.tags.isEmpty());
        assertTrue(scan.values.isEmpty());
        assertTrue(scan.links.isEmpty());
        assertEquals(0, scan.buildFinishedCount);
    }

    @Test
    public void doesNotInvokeGitForJenkinsGitBranchWhenGitIsNotInstalled() throws Exception {
        RecordedScan scan = runCaptureAction(tempDir, false, mapOf("JENKINS_URL", "https://jenkins.example", "GIT_BRANCH", "origin/main"));

        assertTrue(scan.tags.isEmpty());
        assertTrue(scan.values.isEmpty());
        assertTrue(scan.links.isEmpty());
        assertEquals(0, scan.buildFinishedCount);
    }

    @Test
    public void capturesFullGitMetadataLocallyWhenGitIsInstalled() throws Exception {
        Path repoDir = initGitRepo();
        Files.write(repoDir.resolve("untracked.txt"), "dirty".getBytes(StandardCharsets.UTF_8));

        RecordedScan scan = runCaptureAction(repoDir, true, Collections.emptyMap());

        assertTrue(scan.tags.contains("main"), "Expected branch tag 'main', got: " + scan.tags);
        assertTrue(scan.tags.contains("Dirty"), "Expected 'Dirty' tag, got: " + scan.tags);
        assertEquals("main", scan.values.get("Git branch"));
        assertEquals("https://github.com/acme-inc/my-project.git", scan.values.get("Git repository"));
        assertNotNull(scan.values.get("Git commit id"));
        assertFalse(scan.values.get("Git commit id").isEmpty());
        assertNotNull(scan.values.get("Git status"));
        assertTrue(scan.links.containsKey("GitHub source"));
        assertEquals(1, scan.buildFinishedCount);
    }

    @Test
    public void prefersJenkinsBranchNameAndCapturesGitMetadataWhenGitIsInstalled() throws Exception {
        Path repoDir = initGitRepo();

        RecordedScan scan = runCaptureAction(repoDir, true, mapOf("JENKINS_URL", "https://jenkins.example", "BRANCH_NAME", "ci-override-branch"));

        assertEquals(Collections.singletonList("ci-override-branch"), scan.tags);
        assertEquals("ci-override-branch", scan.values.get("Git branch"));
        assertEquals("https://github.com/acme-inc/my-project.git", scan.values.get("Git repository"));
        assertNotNull(scan.values.get("Git commit id"));
        assertEquals(1, scan.buildFinishedCount);
    }

    @Test
    public void stripsRemoteFromJenkinsGitBranchWhenGitIsInstalled() throws Exception {
        Path repoDir = initGitRepo();

        RecordedScan scan = runCaptureAction(repoDir, true, mapOf("JENKINS_URL", "https://jenkins.example", "GIT_BRANCH", "origin/feature/from-git-branch"));

        assertEquals(Collections.singletonList("feature/from-git-branch"), scan.tags);
        assertEquals("feature/from-git-branch", scan.values.get("Git branch"));
        assertEquals("https://github.com/acme-inc/my-project.git", scan.values.get("Git repository"));
        assertNotNull(scan.values.get("Git commit id"));
    }

    private Path initGitRepo() throws Exception {
        Path repoDir = Files.createTempDirectory(tempDir, "git-repo");
        runGit(repoDir, "init");
        runGit(repoDir, "checkout", "-B", "main");
        runGit(repoDir, "config", "user.name", "Test User");
        runGit(repoDir, "config", "user.email", "test@example.com");
        runGit(repoDir, "remote", "add", "origin", "https://github.com/acme-inc/my-project.git");
        Files.write(repoDir.resolve("README.md"), "hello".getBytes(StandardCharsets.UTF_8));
        runGit(repoDir, "add", "README.md");
        runGit(repoDir, "-c", "commit.gpgsign=false", "commit", "-m", "initial commit");
        return repoDir;
    }

    private static void runGit(Path repoDir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        Collections.addAll(cmd, args);
        Process process = new ProcessBuilder(cmd)
                .directory(repoDir.toFile())
                .redirectErrorStream(true)
                .start();
        String output = readAll(process);
        assertTrue(process.waitFor(15, TimeUnit.SECONDS), "git command timed out: " + cmd);
        assertEquals(0, process.exitValue(), "git command failed: " + cmd + "\n" + output);
    }

    private RecordedScan runCaptureAction(Path projectDir, boolean gitInstalled, Map<String, String> extraEnv) throws Exception {
        Path emptyPathDir = Files.createTempDirectory(tempDir, "empty-path");
        String javaBin = new File(System.getProperty("java.home"), "bin/java").getAbsolutePath();

        ProcessBuilder pb = new ProcessBuilder(
                javaBin,
                "-cp", System.getProperty("java.class.path"),
                Runner.class.getName(),
                projectDir.toAbsolutePath().toString(),
                Boolean.toString(gitInstalled)
        );
        pb.redirectErrorStream(true);

        Map<String, String> env = pb.environment();
        Map<String, String> preserved = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : env.entrySet()) {
            String upper = entry.getKey().toUpperCase(Locale.ROOT);
            if (upper.equals("SYSTEMROOT")
                    || upper.equals("WINDIR")
                    || upper.equals("COMSPEC")
                    || upper.equals("TEMP")
                    || upper.equals("TMP")
                    || upper.equals("USERPROFILE")
                    || upper.equals("HOME")
                    || (gitInstalled && upper.equals("PATH"))) {
                preserved.put(entry.getKey(), entry.getValue());
            }
        }
        env.clear();
        env.putAll(preserved);
        if (!gitInstalled) {
            env.put("PATH", emptyPathDir.toAbsolutePath().toString());
        }
        env.putAll(extraEnv);

        Process process = pb.start();
        String output = readAll(process);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Subprocess timed out:\n" + output);
        assertEquals(0, process.exitValue(), "Subprocess failed with exit code " + process.exitValue() + ":\n" + output);

        return RecordedScan.parse(output);
    }

    private static String readAll(Process process) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    private static Map<String, String> mapOf(String... keyValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static final class RecordedScan {
        final List<String> tags = new ArrayList<>();
        final Map<String, String> values = new LinkedHashMap<>();
        final Map<String, String> links = new LinkedHashMap<>();
        int buildFinishedCount;

        static RecordedScan parse(String output) {
            RecordedScan scan = new RecordedScan();
            for (String line : output.split("\\R")) {
                if (line.startsWith("TAG:")) {
                    scan.tags.add(line.substring("TAG:".length()));
                } else if (line.startsWith("VALUE:")) {
                    String rest = line.substring("VALUE:".length());
                    int sep = rest.indexOf('=');
                    scan.values.put(rest.substring(0, sep), rest.substring(sep + 1));
                } else if (line.startsWith("LINK:")) {
                    String rest = line.substring("LINK:".length());
                    int sep = rest.indexOf('=');
                    scan.links.put(rest.substring(0, sep), rest.substring(sep + 1));
                } else if (line.equals("BUILD_FINISHED")) {
                    scan.buildFinishedCount++;
                }
            }
            return scan;
        }
    }

    public static final class Runner {
        public static void main(String[] args) {
            File projectDir = new File(args[0]);
            boolean expectGitInstalled = Boolean.parseBoolean(args[1]);
            boolean actualGitInstalled = Utils.execAndCheckSuccess("git", "--version");
            if (actualGitInstalled != expectGitInstalled) {
                throw new IllegalStateException("Expected git installed=" + expectGitInstalled + " but was " + actualGitInstalled);
            }

            BuildScanAdapter buildScan = (BuildScanAdapter) Proxy.newProxyInstance(
                    BuildScanAdapter.class.getClassLoader(),
                    new Class<?>[]{BuildScanAdapter.class},
                    (proxy, method, methodArgs) -> {
                        switch (method.getName()) {
                            case "tag":
                                System.out.println("TAG:" + methodArgs[0]);
                                return null;
                            case "value":
                                System.out.println("VALUE:" + methodArgs[0] + "=" + methodArgs[1]);
                                return null;
                            case "link":
                                System.out.println("LINK:" + methodArgs[0] + "=" + methodArgs[1]);
                                return null;
                            case "buildFinished":
                                System.out.println("BUILD_FINISHED");
                                return null;
                            default:
                                return null;
                        }
                    }
            );

            DevelocityAdapter develocity = (DevelocityAdapter) Proxy.newProxyInstance(
                    DevelocityAdapter.class.getClassLoader(),
                    new Class<?>[]{DevelocityAdapter.class},
                    (proxy, method, methodArgs) -> {
                        if ("getBuildScan".equals(method.getName())) {
                            return buildScan;
                        }
                        return null;
                    }
            );

            new CustomBuildScanEnhancements.CaptureGitMetadataAction(develocity, null, projectDir).execute(buildScan);
        }
    }
}
