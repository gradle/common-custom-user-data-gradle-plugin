package com.gradle;

import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.ArgumentsProvider;
import org.junit.jupiter.params.provider.ArgumentsSource;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.gradle.Utils.isSameRepo;
import static com.gradle.Utils.toWebRepoUri;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

public class UtilsTest {

    @ParameterizedTest
    @ArgumentsSource(WebRepoUriArgumentsProvider.class)
    public void testToWebRepoUri(String repositoryHost, String repositoryUri) {
        URI expectedWebRepoUri = URI.create(String.format("https://%s.com/acme-inc/my-project", repositoryHost));
        assertEquals(Optional.of(expectedWebRepoUri), toWebRepoUri(String.format(repositoryUri, repositoryHost)));
    }

    @ParameterizedTest
    @ArgumentsSource(EnterpriseWebRepoUriArgumentsProvider.class)
    public void testToWebRepoUri_enterpriseUri(String repositoryHost, String repositoryUri) {
        URI expectedWebRepoUri = URI.create(String.format("https://%s.acme.com/acme-inc/my-project", repositoryHost));
        assertEquals(Optional.of(expectedWebRepoUri), toWebRepoUri(String.format(repositoryUri, repositoryHost)));
    }

    /**
     * The web repo URI becomes the 'GitHub source' / 'GitLab source' link in the Build Scan, so it must never contain
     * credentials from the git remote URL. Every input below embeds the string {@code SECRET} in the credentials.
     */
    @ParameterizedTest(name = "{0}")
    @ArgumentsSource(CredentialsInRemoteUrlArgumentsProvider.class)
    public void testToWebRepoUri_neverExposesCredentials(String scenario, String remoteUrl, String expectedWebRepoUri) {
        Optional<URI> webRepoUri = toWebRepoUri(remoteUrl);

        assertEquals(Optional.ofNullable(expectedWebRepoUri).map(URI::create), webRepoUri);
        webRepoUri.ifPresent(uri -> assertFalse(uri.toString().contains("SECRET"), "credentials leaked into " + uri));
    }

    @ParameterizedTest
    @ArgumentsSource(UserInfoArgumentsProvider.class)
    public void testUserInfoRedacted(String inputUrl, String expectedRedactedUrl) {
        Optional<String> redactedUrl = Utils.redactUserInfo(inputUrl);

        assertEquals(expectedRedactedUrl, redactedUrl.orElse(null));
        redactedUrl.ifPresent(url -> assertFalse(url.contains("SECRET"), "credentials leaked into " + url));
    }

    @ParameterizedTest(name = "{0}")
    @ArgumentsSource(SameRepoArgumentsProvider.class)
    public void testIsSameRepo(String scenario, String remoteUrl, boolean expectedSameRepo) {
        assertEquals(expectedSameRepo, isSameRepo(remoteUrl, "https://git.acme.com:8443/acme-inc/my-group/my-project"));
    }

    private static class WebRepoUriArgumentsProvider implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {
            Set<String> host = Stream.of("github", "gitlab").collect(Collectors.toSet());
            Set<String> remoteRepositoryUris = Stream.of(
                    "https://%s.com/acme-inc/my-project",
                    "https://%s.com:443/acme-inc/my-project",
                    "http://%s.com/acme-inc/my-project",
                    "https://user:secret@%s.com/acme-inc/my-project",
                    "https://user:secret%%1Fpassword@%s.com/acme-inc/my-project",
                    "ssh://git@%s.com/acme-inc/my-project.git",
                    "ssh://git@%s.com:22/acme-inc/my-project.git",
                    "git://%s.com/acme-inc/my-project.git",
                    "git@%s.com/acme-inc/my-project.git",
                    "git@%s.com:acme-inc/my-project.git",
                    "git@%s.com:/acme-inc/my-project.git"
            ).collect(Collectors.toSet());
            return host.stream().flatMap(h -> remoteRepositoryUris.stream().map(r -> Arguments.arguments(h, r)));
        }
    }

    private static class EnterpriseWebRepoUriArgumentsProvider implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {
            Set<String> host = Stream.of("github", "gitlab").collect(Collectors.toSet());
            Set<String> remoteRepositoryUris = Stream.of(
                    "https://%s.acme.com/acme-inc/my-project",
                    "git@%s.acme.com/acme-inc/my-project.git"
            ).collect(Collectors.toSet());
            return host.stream().flatMap(h -> remoteRepositoryUris.stream().map(r -> Arguments.arguments(h, r)));
        }
    }

    private static class CredentialsInRemoteUrlArgumentsProvider implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {
            return Stream.of(
                Arguments.arguments(
                    "No link when the host is not recognizable as GitLab but the username is",
                    "https://gitlab-ci-token:glcbt-SECRET@scm.acme.internal/acme-inc/my-project.git",
                    null),
                Arguments.arguments(
                    "Link excludes the userinfo when it is only a token",
                    "https://ghp_SECRET@github.com/acme-inc/my-project.git",
                    "https://github.com/acme-inc/my-project"),
                Arguments.arguments(
                    "No link when the host is not recognizable as GitHub but the username is",
                    "https://github-bot:SECRET@scm.acme.internal/acme-inc/my-project.git",
                    null),
                Arguments.arguments(
                    "No link when the password contains an unencoded '/'",
                    "https://gitlab-ci-token:SEC/RET@scm.acme.internal/acme-inc/my-project.git",
                    null),
                Arguments.arguments(
                    "No link when the password contains a malformed percent escape",
                    "https://user:SECRET%1password@github.com/acme-inc/my-project.git",
                    null),
                Arguments.arguments(
                    "No link when the password contains an unencoded '/' after leading digits",
                    "https://github-bot:1234/SECRET@scm.acme.internal/acme-inc/my-project.git",
                    null),
                Arguments.arguments(
                    "No link when the password starts with an unencoded '/'",
                    "https://github-bot:/SECRET@scm.acme.internal/acme-inc/my-project.git",
                    null),
                Arguments.arguments(
                    "No link when the username and password are separated by '/' instead of ':'",
                    "https://github-bot/SECRET@scm.acme.internal/acme-inc/my-project.git",
                    null),
                Arguments.arguments(
                    "Link uses HTTPS and excludes the userinfo when the remote uses HTTP",
                    "http://user:SECRET@gitlab.acme.com/acme-inc/my-project.git",
                    "https://gitlab.acme.com/acme-inc/my-project")
            );
        }
    }

    private static class SameRepoArgumentsProvider implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {
            return Stream.of(
                Arguments.arguments(
                    "Same repo when the port is missing",
                    "https://git.acme.com/acme-inc/my-group/my-project",
                    true),
                Arguments.arguments(
                    "Same repo when the remote has userinfo and a '.git' suffix",
                    "https://gitlab-ci-token:SECRET@git.acme.com:8443/acme-inc/my-group/my-project.git",
                    true),
                Arguments.arguments(
                    "Same repo when the remote uses SSH on another port",
                    "ssh://git@git.acme.com:2222/acme-inc/my-group/my-project.git",
                    true),
                Arguments.arguments(
                    "Same repo when the remote is scp-style",
                    "git@git.acme.com:acme-inc/my-group/my-project.git",
                    true),
                Arguments.arguments(
                    "Different repo when only the host differs",
                    "https://github.com/acme-inc/my-group/my-project.git",
                    false),
                Arguments.arguments(
                    "Different repo when the project name differs",
                    "https://git.acme.com/acme-inc/my-group/other-project.git",
                    false),
                Arguments.arguments(
                    "Different repo when the path has an additional parent group",
                    "https://git.acme.com/other/acme-inc/my-group/my-project.git",
                    false),
                Arguments.arguments(
                    "Different repo when the remote cannot be parsed",
                    "https://user:SECRET%1password@git.acme.com/acme-inc/my-group/my-project.git",
                    false),
                Arguments.arguments(
                    "Different repo when the remote is a local path",
                    "/srv/git/acme-inc/my-group/my-project.git",
                    false)
            );
        }
    }

    private static class UserInfoArgumentsProvider implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext context) {
            Map<String, String> cases = new HashMap<>();
            cases.put("https://user:password@acme.com/acme-inc/my-project", "https://******@acme.com/acme-inc/my-project");
            cases.put("https://user%1Fname:password@acme.com/acme-inc/my-project", "https://******@acme.com/acme-inc/my-project");
            cases.put("https://user:secret%1Fpassword@acme.com/acme-inc/my-project", "https://******@acme.com/acme-inc/my-project");
            cases.put("https://user:secret%1password@acme.com/acme-inc/my-project", null);
            cases.put("git@github.com:gradle/common-custom-user-data-gradle-plugin.git", "git@github.com:gradle/common-custom-user-data-gradle-plugin.git");
            cases.put("https://ghp_SECRET@github.com/acme-inc/my-project.git", "https://******@github.com/acme-inc/my-project.git");

            return cases.entrySet().stream()
                    .map(entry -> Arguments.arguments(entry.getKey(), entry.getValue()));
        }
    }
}
