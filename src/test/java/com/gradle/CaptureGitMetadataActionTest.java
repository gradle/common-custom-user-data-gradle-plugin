package com.gradle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.gradle.CustomBuildScanEnhancements.CaptureGitMetadataAction.getGitBranchNameFromEnv;
import static com.gradle.CustomBuildScanEnhancements.CaptureGitMetadataAction.getGitCommitIdFromEnv;
import static com.gradle.CustomBuildScanEnhancements.CaptureGitMetadataAction.getGitRepositoryFromEnv;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class CaptureGitMetadataActionTest {

    static Stream<Arguments> ciBranchEnvCases() {
        return Stream.of(
                Arguments.of("Jenkins", envOf("JENKINS_URL", "https://jenkins.example.com", "BRANCH_NAME", "feature/jenkins"), "feature/jenkins"),
                Arguments.of("Hudson", envOf("HUDSON_URL", "https://hudson.example.com", "BRANCH_NAME", "feature/hudson"), "feature/hudson"),
                Arguments.of("GitLab", envOf("GITLAB_CI", "true", "CI_COMMIT_REF_NAME", "feature/gitlab"), "feature/gitlab"),
                Arguments.of("Azure Pipelines", envOf("TF_BUILD", "True", "BUILD_SOURCEBRANCH", "refs/heads/main"), "refs/heads/main"),
                Arguments.of("Buildkite", envOf("BUILDKITE", "true", "BUILDKITE_BRANCH", "feature/buildkite"), "feature/buildkite"),
                Arguments.of("GitHub Actions", envOf("GITHUB_ACTIONS", "true", "GITHUB_REF_NAME", "42/merge"), "42/merge"));
    }

    static Stream<Arguments> ciRepositoryEnvCases() {
        return Stream.of(
                Arguments.of("Jenkins", envOf("JENKINS_URL", "https://jenkins.example.com", "GIT_URL", "https://jenkins.example.com/acme-inc/my-project.git"), "https://jenkins.example.com/acme-inc/my-project.git"),
                Arguments.of("Hudson", envOf("HUDSON_URL", "https://hudson.example.com", "GIT_URL", "git@hudson.example.com:acme-inc/my-project.git"), "git@hudson.example.com:acme-inc/my-project.git"),
                Arguments.of("GitLab", envOf("GITLAB_CI", "true", "CI_PROJECT_URL", "https://gitlab.example.com/acme-inc/my-project"), "https://gitlab.example.com/acme-inc/my-project"),
                Arguments.of("Azure Pipelines", envOf("TF_BUILD", "True", "BUILD_REPOSITORY_URI", "https://dev.azure.com/acme-inc/my-project/_git/my-project"), "https://dev.azure.com/acme-inc/my-project/_git/my-project"),
                Arguments.of("Buildkite", envOf("BUILDKITE", "true", "BUILDKITE_REPO", "git@github.com:acme-inc/my-project.git"), "git@github.com:acme-inc/my-project.git"));
    }

    static Stream<Arguments> ciCommitIdEnvCases() {
        return Stream.of(
                Arguments.of("Jenkins", envOf("JENKINS_URL", "https://jenkins.example.com", "GIT_COMMIT", "45924d818bd8e00f10dc8396b0dc47aef41b06d2"), "45924d818bd8e00f10dc8396b0dc47aef41b06d2"),
                Arguments.of("Hudson", envOf("HUDSON_URL", "https://hudson.example.com", "GIT_COMMIT", "d6e7b1f74cfaeb3939d8f6b19e07742ab7cd57b1"), "d6e7b1f74cfaeb3939d8f6b19e07742ab7cd57b1"),
                Arguments.of("GitLab", envOf("GITLAB_CI", "true", "CI_COMMIT_SHA", "e19d8bc4b6ef0388bc9bbd21e9c3513ba65555c9"), "e19d8bc4b6ef0388bc9bbd21e9c3513ba65555c9"),
                Arguments.of("Azure Pipelines", envOf("TF_BUILD", "True", "BUILD_SOURCEVERSION", "0f18dd7c04e91a1f7bccb66e29d53a5d5d61a51e"), "0f18dd7c04e91a1f7bccb66e29d53a5d5d61a51e"),
                Arguments.of("Buildkite", envOf("BUILDKITE", "true", "BUILDKITE_COMMIT", "0a6a8ea44e412fa9b8f80c79fb2c9a3ae1dda70f"), "0a6a8ea44e412fa9b8f80c79fb2c9a3ae1dda70f"),
                Arguments.of("GitHub Actions", envOf("GITHUB_ACTIONS", "true", "GITHUB_SHA", "2b1e1a2e04a5ce9296eba0b7c11221b4c44eb541"), "2b1e1a2e04a5ce9296eba0b7c11221b4c44eb541"));
    }

    @ParameterizedTest(name = "{0} captures the branch name from environment variables")
    @MethodSource("ciBranchEnvCases")
    public void capturesBranchNameFromEnv(String ciName, Map<String, String> env, String expectedBranch) {
        assertEquals(Optional.of(expectedBranch), getGitBranchNameFromEnv(envLookup(env)));
    }

    @Test
    public void returnsNoBranchNameOutsideCi() {
        assertEquals(Optional.empty(), getGitBranchNameFromEnv(envLookup(envOf("BRANCH_NAME", "local-branch"))));
    }

    @Test
    public void returnsNoBranchNameWhenOnlyGitBranchIsSet() {
        assertEquals(Optional.empty(), getGitBranchNameFromEnv(envLookup(envOf("JENKINS_URL", "https://jenkins.example.com", "GIT_BRANCH", "origin/main"))));
    }

    @ParameterizedTest(name = "{0} captures the repository from environment variables")
    @MethodSource("ciRepositoryEnvCases")
    public void capturesRepositoryFromEnv(String ciName, Map<String, String> env, String expectedRepository) {
        assertEquals(Optional.of(expectedRepository), getGitRepositoryFromEnv(envLookup(env)));
    }

    @Test
    public void returnsNoRepositoryOutsideCi() {
        assertEquals(Optional.empty(), getGitRepositoryFromEnv(envLookup(envOf("GIT_URL", "https://example.com/acme-inc/my-project.git"))));
    }

    @Test
    public void redactsUserInfoInRepositoryUrl() {
        Map<String, String> env = envOf(
                "JENKINS_URL", "https://jenkins.example.com",
                "GIT_URL", "https://user:password@jenkins.example.com/acme-inc/my-project.git");

        assertEquals(Optional.of("https://******@jenkins.example.com/acme-inc/my-project.git"), getGitRepositoryFromEnv(envLookup(env)));
    }

    @Test
    public void returnsNoRepositoryForUrlWithInvalidUserInfo() {
        Map<String, String> env = envOf(
                "JENKINS_URL", "https://jenkins.example.com",
                "GIT_URL", "https://user:secret%1password@jenkins.example.com/acme-inc/my-project.git");

        assertEquals(Optional.empty(), getGitRepositoryFromEnv(envLookup(env)));
    }

    @ParameterizedTest(name = "{0} captures the commit id from environment variables")
    @MethodSource("ciCommitIdEnvCases")
    public void capturesCommitIdFromEnv(String ciName, Map<String, String> env, String expectedCommitId) {
        assertEquals(Optional.of(expectedCommitId), getGitCommitIdFromEnv(envLookup(env)));
    }

    @Test
    public void returnsNoCommitIdOutsideCi() {
        assertEquals(Optional.empty(), getGitCommitIdFromEnv(envLookup(envOf("GIT_COMMIT", "45924d818bd8e00f10dc8396b0dc47aef41b06d2"))));
    }

    private static Function<String, Optional<String>> envLookup(Map<String, String> env) {
        return name -> Optional.ofNullable(env.get(name));
    }

    private static Map<String, String> envOf(String... keyValues) {
        Map<String, String> env = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            env.put(keyValues[i], keyValues[i + 1]);
        }
        return env;
    }
}
