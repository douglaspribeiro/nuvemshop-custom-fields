package br.com.nuvemcustomfields.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.origin.OriginTrackedValue;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigurationDefaultsLoggerTest {
    @Test
    void logsEffectiveFileDefaultsWithoutLoggingEnvironmentOverridesOrSecrets() {
        var environment = new StandardEnvironment();
        var sources = environment.getPropertySources();
        sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        Map.of("TEST_ENV_OVERRIDE", "environment-value", "TEST_DIRECT", "direct-override",
                                "TEST_EMPTY", "")));
        sources.replace(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
                new MapPropertySource(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME, Map.of()));
        sources.addLast(config("base", new ClassPathResource("application.yml"), Map.ofEntries(
                Map.entry("test.literal", true),
                Map.entry("test.port", "${ABSENT_PORT:3306}"),
                Map.entry("test.nested", "${ABSENT_PRIMARY:${ABSENT_SECONDARY:120}}"),
                Map.entry("test.overridden", "${TEST_ENV_OVERRIDE:file-default}"),
                Map.entry("test.direct", "file-default"),
                Map.entry("test.mixed", "prefix-${TEST_ENV_OVERRIDE:file-default}"),
                Map.entry("test.empty", "${TEST_EMPTY:file-default}"),
                Map.entry("test.required", "${ABSENT_REQUIRED}"),
                Map.entry("test.password", "${ABSENT_PASSWORD:local-credential}"),
                Map.entry("test.apiKey", "short-secret"),
                Map.entry("test.alias", "${test.password}"),
                Map.entry("test.url", "https://example.test/?credential=private-query"),
                Map.entry("test.durationMs", 700),
                Map.entry("test.duration-alias", "${test.duration-ms}"))));
        sources.addBefore("base", config("docker", new ClassPathResource("application-docker.properties"),
                Map.of("test.port", "${ABSENT_PORT:3307}")));
        sources.addBefore("docker", config("external", new FileSystemResource("/config/application.yml"),
                Map.of("test.external", "external-credential")));
        ConfigurationPropertySources.attach(environment);

        var logger = (Logger) LoggerFactory.getLogger(ConfigurationDefaultsLogger.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            new ConfigurationDefaultsLogger(environment).run(new DefaultApplicationArguments());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        assertThat(appender.list).extracting(ILoggingEvent::getLevel).containsOnly(Level.WARN);
        String output = appender.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.joining("\n"));
        assertThat(output).contains(
                "config.default key=test.literal value=true source=application.yml",
                "config.default key=test.port value=3307 source=application-docker.properties",
                "config.default key=test.nested value=120", "config.default key=test.duration-alias value=700",
                "config.default key=test.password value=[mascarado]", "config.default key=test.alias value=[mascarado]",
                "config.default key=test.apikey value=[mascarado]",
                "config.default key=test.url value=[mascarado]", "config.default key=test.external value=[mascarado]")
                .doesNotContain("environment-value", "direct-override", "file-default", "local-credential",
                        "private-query", "short-secret", "external-credential", "key=test.overridden", "key=test.mixed",
                        "key=test.direct", "key=test.empty", "key=test.required", "value=3306");
    }

    private OriginTrackedMapPropertySource config(String name, Resource file, Map<String, ?> entries) {
        var tracked = new LinkedHashMap<String, Object>();
        var origin = new TextResourceOrigin(file, null);
        entries.forEach((key, value) -> tracked.put(key, OriginTrackedValue.of(value, origin)));
        return new OriginTrackedMapPropertySource(name, tracked);
    }
}
