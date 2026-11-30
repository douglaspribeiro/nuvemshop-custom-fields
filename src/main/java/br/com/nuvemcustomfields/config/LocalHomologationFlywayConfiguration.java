package br.com.nuvemcustomfields.config;

import java.util.Arrays;
import java.util.stream.Stream;
import org.flywaydb.core.api.Location;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
class LocalHomologationFlywayConfiguration {
    private static final Location LOCAL_MIGRATIONS = new Location("classpath:db/local-homolog");

    // Spring validates the local database via the guard before it configures Flyway.
    @Bean
    FlywayConfigurationCustomizer localHomologationMigrations(LocalHomologationGuard guard,
                                                            Environment environment) {
        String flywayUrl = environment.getProperty("spring.flyway.url");
        if (StringUtils.hasText(flywayUrl) && !flywayUrl.equals(environment.getProperty("spring.datasource.url"))) {
            throw new IllegalStateException("O Flyway deve usar o mesmo banco da homologação local.");
        }
        return configuration -> configuration.locations(
                Stream.concat(Arrays.stream(configuration.getLocations()), Stream.of(LOCAL_MIGRATIONS))
                        .distinct()
                        .toArray(Location[]::new));
    }
}
