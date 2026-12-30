package com.gradle;

import org.gradle.api.provider.ProviderFactory;

import java.util.Optional;
import java.util.function.Function;

import static com.gradle.Utils.envVariable;
import static com.gradle.Utils.sysProperty;

final class CiUtils {

    private CiUtils() {
    }

    static boolean isCi(ProviderFactory providers) {
        return isGenericCI(providers)
                || isJenkins(providers)
                || isHudson(providers)
                || isTeamCity(providers)
                || isCircleCI(providers)
                || isBamboo(providers)
                || isGitHubActions(providers)
                || isGitLab(providers)
                || isTravis(providers)
                || isBitrise(providers)
                || isGoCD(providers)
                || isAzurePipelines(providers)
                || isBuildkite(providers);
    }

    static boolean isGenericCI(ProviderFactory providers) {
        return envVariable("CI", providers).isPresent()
                || sysProperty("CI", providers).isPresent();
    }

    static boolean isJenkins(ProviderFactory providers) {
        return isJenkins(name -> envVariable(name, providers));
    }

    static boolean isJenkins(Function<String, Optional<String>> envVariable) {
        return envVariable.apply("JENKINS_URL").isPresent();
    }

    static boolean isHudson(ProviderFactory providers) {
        return isHudson(name -> envVariable(name, providers));
    }

    static boolean isHudson(Function<String, Optional<String>> envVariable) {
        return envVariable.apply("HUDSON_URL").isPresent();
    }

    static boolean isTeamCity(ProviderFactory providers) {
        return envVariable("TEAMCITY_VERSION", providers).isPresent();
    }

    static boolean isCircleCI(ProviderFactory providers) {
        return envVariable("CIRCLE_BUILD_URL", providers).isPresent();
    }

    static boolean isBamboo(ProviderFactory providers) {
        return envVariable("bamboo_resultsUrl", providers).isPresent();
    }

    static boolean isGitHubActions(ProviderFactory providers) {
        return isGitHubActions(name -> envVariable(name, providers));
    }

    static boolean isGitHubActions(Function<String, Optional<String>> envVariable) {
        return envVariable.apply("GITHUB_ACTIONS").isPresent();
    }

    static boolean isGitLab(ProviderFactory providers) {
        return isGitLab(name -> envVariable(name, providers));
    }

    static boolean isGitLab(Function<String, Optional<String>> envVariable) {
        return envVariable.apply("GITLAB_CI").isPresent();
    }

    static boolean isTravis(ProviderFactory providers) {
        return envVariable("TRAVIS_JOB_ID", providers).isPresent();
    }

    static boolean isBitrise(ProviderFactory providers) {
        return envVariable("BITRISE_BUILD_URL", providers).isPresent();
    }

    static boolean isGoCD(ProviderFactory providers) {
        return envVariable("GO_SERVER_URL", providers).isPresent();
    }

    static boolean isAzurePipelines(ProviderFactory providers) {
        return isAzurePipelines(name -> envVariable(name, providers));
    }

    static boolean isAzurePipelines(Function<String, Optional<String>> envVariable) {
        return envVariable.apply("TF_BUILD").isPresent();
    }

    static boolean isBuildkite(ProviderFactory providers) {
        return isBuildkite(name -> envVariable(name, providers));
    }

    static boolean isBuildkite(Function<String, Optional<String>> envVariable) {
        return envVariable.apply("BUILDKITE").isPresent();
    }

}
