package com.epdcl.webdisplay.testsupport;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stops ANY test that starts the application unless its database name ends in "_test".
 *
 * Registered in src/test/resources/META-INF/spring.factories, so it exists only on the
 * test classpath and runs for every @SpringBootTest BEFORE any bean (and so before any
 * database connection or Flyway migration) is created. Tests can never touch webdisplay_db.
 *
 * Run tests with, for example:
 *   DB_URL=jdbc:mysql://localhost:3306/webdisplay_test ./mvnw clean test
 */
public class TestDatabaseGuard implements EnvironmentPostProcessor, Ordered {

    private static final Pattern DB_NAME = Pattern.compile("^jdbc:[a-zA-Z0-9]+://[^/]+/([^?;/]+)");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!runningUnderJUnit()) {
            return; // never interfere with the real application
        }
        String url;
        try {
            url = environment.getProperty("spring.datasource.url");
        } catch (IllegalArgumentException unresolved) {
            url = null; // ${DB_URL} not set
        }
        String name = databaseName(url);
        if (name == null || !name.endsWith("_test")) {
            throw new IllegalStateException(
                    "\n\n  TESTS STOPPED: they may only use a database whose name ends in \"_test\".\n"
                            + "  Current spring.datasource.url: " + (url == null ? "(not set)" : url) + "\n"
                            + "  Run:  DB_URL=jdbc:mysql://localhost:3306/webdisplay_test ./mvnw clean test\n");
        }
    }

    /** "jdbc:mysql://host:3306/webdisplay_test?useSSL=false" -> "webdisplay_test". */
    public static String databaseName(String jdbcUrl) {
        if (jdbcUrl == null) {
            return null;
        }
        Matcher m = DB_NAME.matcher(jdbcUrl.trim());
        return m.find() ? m.group(1) : null;
    }

    static boolean runningUnderJUnit() {
        return StackWalker.getInstance().walk(frames ->
                frames.anyMatch(f -> f.getClassName().startsWith("org.junit.platform.")));
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE; // after application.properties has been read
    }
}
