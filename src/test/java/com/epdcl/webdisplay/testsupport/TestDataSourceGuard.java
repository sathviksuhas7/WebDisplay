package com.epdcl.webdisplay.testsupport;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

import javax.sql.DataSource;
import java.lang.reflect.Method;

/**
 * Second line of the test-database guard: checks the FINAL connection pool, after
 * every property source (including @DynamicPropertySource or a test DataSource bean)
 * has been applied, and before it is first used. A pool that does not point at a
 * "_test" database (or whose URL cannot be read) stops the test.
 * Registered in src/test/resources/META-INF/spring.factories: test classpath only.
 */
public class TestDataSourceGuard implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        if (!TestDatabaseGuard.runningUnderJUnit()) {
            return;
        }
        context.getBeanFactory().addBeanPostProcessor(new Check());
    }

    static final class Check implements BeanPostProcessor {
        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
            if (bean instanceof DataSource) {
                String url = jdbcUrl(bean);
                String name = TestDatabaseGuard.databaseName(url);
                if (name == null || !name.endsWith("_test")) {
                    throw new IllegalStateException("\n\n  TESTS STOPPED: data source '" + beanName
                            + "' does not use a database whose name ends in \"_test\": "
                            + (url == null ? "(URL not readable)" : url) + "\n");
                }
            }
            return bean;
        }
    }

    static String jdbcUrl(Object dataSource) {
        for (String getter : new String[]{"getJdbcUrl", "getUrl"}) {
            try {
                Method m = dataSource.getClass().getMethod(getter);
                Object v = m.invoke(dataSource);
                if (v instanceof String s && !s.isBlank()) {
                    return s;
                }
            } catch (ReflectiveOperationException ignored) {
                // try the next getter
            }
        }
        return null;
    }
}
