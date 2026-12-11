package br.com.nuvemcustomfields.config;

import com.zaxxer.hikari.HikariDataSource;
import java.util.Arrays;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.flywaydb.core.api.Location;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

@Configuration(proxyBeanMethods = false)
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
class LocalHomologationFlywayConfiguration {
    private static final Location LOCAL_MIGRATIONS = new Location("classpath:db/local-homolog");

    // Spring validates the local database via the guard before it configures Flyway.
    @Bean
    FlywayConfigurationCustomizer localHomologationMigrations(LocalHomologationGuard guard,
            Environment environment, DataSource applicationDataSource) {
        String localUrl = environment.getRequiredProperty("spring.datasource.url");
        if (!localUrl.equals(jdbcUrl(applicationDataSource))) {
            throw new IllegalStateException("A aplicação deve usar o banco validado da homologação local.");
        }
        return configuration -> {
            if (!localUrl.equals(jdbcUrl(configuration.getDataSource()))) {
                throw new IllegalStateException("O Flyway deve usar o mesmo banco da homologação local.");
            }
            configuration.locations(Stream.concat(Arrays.stream(configuration.getLocations()), Stream.of(LOCAL_MIGRATIONS))
                    .distinct()
                    .toArray(Location[]::new));
        };
    }

    private String jdbcUrl(DataSource source) {
        // Spring Boot uses a Hikari pool by default or a SimpleDriverDataSource for dedicated Flyway settings.
        if (source instanceof HikariDataSource hikari && hikari.getDataSource() == null
                && hikari.getDataSourceClassName() == null && hikari.getDataSourceJNDI() == null) {
            return hikari.getJdbcUrl();
        }
        if (source instanceof SimpleDriverDataSource direct) {
            return direct.getUrl();
        }
        return null;
    }
}
