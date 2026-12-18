package com.gradle;

import org.gradle.api.file.Directory;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.util.GradleVersion;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UnsupportedEncodingException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class Utils {

    // A scheme such as 'https://', 'ssh://' or 'git+ssh://' at the start of a git remote URL
    private static final Pattern URL_SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://");

    // A '%' that does not start a valid percent-encoded octet
    private static final Pattern INVALID_PERCENT_ESCAPE = Pattern.compile("%(?![0-9A-Fa-f]{2})");

    static Optional<String> sysPropertyOrEnvVariable(String sysPropertyName, String envVarName, ProviderFactory providers) {
        Optional<String> sysProperty = sysProperty(sysPropertyName, providers);
        return sysProperty.isPresent() ? sysProperty : envVariable(envVarName, providers);
    }

    static Optional<Boolean> booleanSysPropertyOrEnvVariable(String sysPropertyName, String envVarName, ProviderFactory providers) {
        Optional<Boolean> sysProperty = booleanSysProperty(sysPropertyName, providers);
        return sysProperty.isPresent() ? sysProperty : booleanEnvVariable(envVarName, providers);
    }

    static Optional<Duration> durationSysPropertyOrEnvVariable(String sysPropertyName, String envVarName, ProviderFactory providers) {
        Optional<Duration> sysProperty = durationSysProperty(sysPropertyName, providers);
        return sysProperty.isPresent() ? sysProperty : durationEnvVariable(envVarName, providers);
    }

    static Optional<String> envVariable(String name, ProviderFactory providers) {
        if (isGradle65OrNewer() && !isGradle74OrNewer()) {
            Provider<String> variable = forUseAtConfigurationTime(providers.environmentVariable(name));
            return Optional.ofNullable(variable.getOrNull());
        }
        return Optional.ofNullable(System.getenv(name));
    }

    static Optional<Boolean> booleanEnvVariable(String name, ProviderFactory providers) {
        return envVariable(name, providers).map(Boolean::parseBoolean);
    }

    static Optional<Duration> durationEnvVariable(String name, ProviderFactory providers) {
        return envVariable(name, providers).map(Duration::parse);
    }

    static Optional<String> sysProperty(String name, ProviderFactory providers) {
        if (isGradle65OrNewer() && !isGradle74OrNewer()) {
            Provider<String> property = forUseAtConfigurationTime(providers.systemProperty(name));
            return Optional.ofNullable(property.getOrNull());
        }
        return Optional.ofNullable(System.getProperty(name));
    }

    static Optional<Boolean> booleanSysProperty(String name, ProviderFactory providers) {
        return sysProperty(name, providers).map(Boolean::parseBoolean);
    }

    static Optional<Duration> durationSysProperty(String name, ProviderFactory providers) {
        return sysProperty(name, providers).map(Duration::parse);
    }

    static boolean isNotEmpty(String value) {
        return value != null && !value.isEmpty();
    }

    static String appendIfMissing(String string, char suffix) {
        return string.length() > 0 && string.charAt(string.length() - 1) == suffix ? string : string + suffix;
    }

    static String urlEncode(String str) {
        try {
            return URLEncoder.encode(str, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        }
    }

    static Optional<String> redactUserInfo(String url) {
        if (!url.startsWith("http")) {
            return Optional.of(url);
        }

        try {
            URI uri = new URI(url);
            URI redactedUri = new URI(
                    uri.getScheme(),
                    uri.getUserInfo() == null || uri.getUserInfo().isEmpty() ? null : "******",
                    uri.getHost(),
                    uri.getPort(),
                    uri.getRawPath(),
                    uri.getRawQuery(),
                    uri.getRawFragment());
            return Optional.of(redactedUri.toString());
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    static Properties readPropertiesFile(String name, ProviderFactory providers, Directory projectDirectory) {
        try (InputStream input = readFile(name, providers, projectDirectory)) {
            Properties properties = new Properties();
            properties.load(input);
            return properties;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    static InputStream readFile(String name, ProviderFactory providers, Directory projectDirectory) throws FileNotFoundException {
        if (isGradle65OrNewer()) {
            RegularFile file = projectDirectory.file(name);
            Provider<byte[]> fileContent = forUseAtConfigurationTime(providers.fileContents(file).getAsBytes());
            return new ByteArrayInputStream(fileContent.getOrElse(new byte[0]));
        }
        return new FileInputStream(name);
    }

    static boolean execAndCheckSuccess(String... args) {
        Runtime runtime = Runtime.getRuntime();
        Process process = null;
        try {
            process = runtime.exec(args);
            boolean finished = process.waitFor(10, TimeUnit.SECONDS);
            return finished && process.exitValue() == 0;
        } catch (IOException | InterruptedException ignored) {
            return false;
        } finally {
            if (process != null) {
                process.destroyForcibly();
            }
        }
    }

    /**
     * Executes a command and returns the standard output as a string.
     * @param dir the working directory of the subprocess, or null if the subprocess should inherit the working directory of the current process.
     * @param args array containing the command to call and its arguments.
     * @return the standard output of the command, or null if the command failed.
     */
    static String execAndGetStdOut(File dir, String... args) {
        Runtime runtime = Runtime.getRuntime();
        Process process;
        try {
            process = runtime.exec(args, null, dir);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        try (Reader standard = new BufferedReader(new InputStreamReader(process.getInputStream(), Charset.defaultCharset()))) {
            try (Reader error = new BufferedReader(new InputStreamReader(process.getErrorStream(), Charset.defaultCharset()))) {
                String standardText = readFully(standard);
                String ignore = readFully(error);

                boolean finished = process.waitFor(10, TimeUnit.SECONDS);
                return finished && process.exitValue() == 0 ? trimAtEnd(standardText) : null;
            }
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        } finally {
            process.destroyForcibly();
        }
    }

    private static String readFully(Reader reader) throws IOException {
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[1024];
        int nRead;
        while ((nRead = reader.read(buf)) != -1) {
            sb.append(buf, 0, nRead);
        }
        return sb.toString();
    }

    private static String trimAtEnd(String str) {
        return ('x' + str).trim().substring(1);
    }

    static boolean isGradle4OrNewer() {
        return isGradleNewerThan("4.0");
    }

    public static boolean isGradle43rNewer() {
        return isGradleNewerThan("4.3");
    }

    public static boolean isGradle5OrNewer() {
        return isGradleNewerThan("5.0");
    }

    static boolean isGradle56OrNewer() {
        return isGradleNewerThan("5.6");
    }

    static boolean isGradle6OrNewer() {
        return isGradleNewerThan("6.0");
    }

    static boolean isGradle61OrNewer() {
        return isGradleNewerThan("6.1");
    }

    static boolean isGradle62OrNewer() {
        return isGradleNewerThan("6.2");
    }

    static boolean isGradle65OrNewer() {
        return isGradleNewerThan("6.5");
    }

    static boolean isGradle74OrNewer() {
        return isGradleNewerThan("7.4");
    }

    static boolean isGradle9OrNewer() {
        return isGradleNewerThan("9.0");
    }

    private static boolean isGradleNewerThan(String version) {
        return GradleVersion.current().compareTo(GradleVersion.version(version)) >= 0;
    }

    /**
     * Construct a web repo {@link URI} such as <code>https://github.com/acme-inc/my-project</code> from a git remote URL.
     * <p>
     * Two forms of remote are supported:
     * <ul>
     *     <li>URLs with a scheme, e.g. <code>https://github.com/acme-inc/my-project.git</code>,
     *     <code>ssh://git@github.com:22/acme-inc/my-project.git</code> or <code>git://github.com/acme-inc/my-project.git</code>.
     *     These are parsed with {@link URI}, and only its host and path are used.</li>
     *     <li>scp-style remotes, e.g. <code>git@github.com:acme-inc/my-project.git</code>. Everything up to and including
     *     the last <code>@</code> before the host is dropped.</li>
     * </ul>
     * The returned {@link URI} always uses <code>https</code>, and never contains the user info or the port of the remote.
     * A trailing <code>.git</code> is removed from the path.
     * <p>
     * {@link Optional#empty()} is returned if the remote cannot be parsed, has no host or path, or its host does not
     * contain <code>github</code> or <code>gitlab</code>.
     */
    static Optional<URI> toWebRepoUri(String gitRepoUri) {
        Optional<String[]> hostAndPath = URL_SCHEME.matcher(gitRepoUri).find()
            ? hostAndPathOfUrl(gitRepoUri)
            : hostAndPathOfScpStyleRemote(gitRepoUri);
        return hostAndPath.flatMap(hp -> {
            String host = hp[0];
            String path = hp[1].startsWith("/") ? hp[1] : "/" + hp[1];
            if (path.endsWith(".git")) {
                path = path.substring(0, path.length() - ".git".length());
            }
            if (path.equals("/") || !(host.contains("github") || host.contains("gitlab"))) {
                return Optional.empty();
            }
            return toUri("https", host, path);
        });
    }

    private static Optional<String[]> hostAndPathOfUrl(String url) {
        try {
            // A '%' that does not start a valid escape makes URI reject the whole URL, e.g. in a password like 'secret%1'.
            // Encoding it as '%25' lets the URL be parsed without having to read or interpret the user info.
            URI uri = new URI(INVALID_PERCENT_ESCAPE.matcher(url).replaceAll("%25"));
            // The host is null if the authority is not a valid server-based authority, e.g. if a password contains an
            // unencoded '/'. In that case it is unknown which part of the URL is the host, so no link is created.
            if (uri.getHost() == null || uri.getPath() == null) {
                return Optional.empty();
            }
            return Optional.of(new String[]{uri.getHost(), uri.getPath()});
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    private static Optional<String[]> hostAndPathOfScpStyleRemote(String remote) {
        // In 'user@host:path' the host ends at the first ':'. Also accept 'user@host/path'.
        int hostEnd = indexOfFirst(remote, ':', '/');
        if (hostEnd < 0) {
            return Optional.empty();
        }
        int hostStart = remote.lastIndexOf('@', hostEnd) + 1;
        return Optional.of(new String[]{remote.substring(hostStart, hostEnd), remote.substring(hostEnd + 1)});
    }

    private static int indexOfFirst(String str, char c1, char c2) {
        int i1 = str.indexOf(c1);
        int i2 = str.indexOf(c2);
        return i1 < 0 ? i2 : i2 < 0 ? i1 : Math.min(i1, i2);
    }

    private static Optional<URI> toUri(String scheme, String host, String path) {
        try {
            return Optional.of(new URI(scheme, host, path, null));
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    @SuppressWarnings("unchecked")
    static <T> Provider<T> forUseAtConfigurationTime(Provider<T> provider) {
        if (isGradle65OrNewer() && !isGradle74OrNewer()) {
            try {
                // Use reflection to access the forUseAtConfigurationTime method as it was removed in Gradle 9.
                Method method = Provider.class.getMethod("forUseAtConfigurationTime");
                return (Provider<T>) method.invoke(provider);
            } catch (Exception e) {
                throw new RuntimeException("Failed to invoke forUseAtConfigurationTime via reflection", e);
            }
        } else {
            return provider;
        }
    }

    private Utils() {
    }

}
