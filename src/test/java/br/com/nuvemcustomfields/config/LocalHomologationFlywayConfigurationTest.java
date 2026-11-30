package br.com.nuvemcustomfields.config;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.Location;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalHomologationFlywayConfigurationTest {
    private static final String LOCAL_URL = "jdbc:mysql://127.0.0.1:3307/store_homolog";
    private static final String REMOTE_URL = "jdbc:mysql://remote.example:3306/store_homolog";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(LocalHomologationFlywayConfiguration.class, LocalHomologationGuard.class)
            .withBean(HikariDataSource.class, () -> {
                var source = new HikariDataSource();
                source.setJdbcUrl(LOCAL_URL);
                return source;
            })
            .withPropertyValues("environment=LOCAL_HOMOLOG", "local.homologation.enabled=true",
                    "local.homologation.access-key=local-key-12345678901234567890", "payments.efi.sandbox=true",
                    "spring.datasource.url=" + LOCAL_URL);

    @Test
    void isolatedMigrationIsOutsideDefaultLocation() {
        String migration = "V101__nc41_external_mp_link_audit.sql";
        assertThat(new ClassPathResource("db/migration/" + migration).exists()).isFalse();
        assertThat(new ClassPathResource("db/local-homolog/" + migration).exists()).isTrue();
    }

    @Test
    void appendsLocalLocationAndPreservesConfiguredLocations() {
        runner.withPropertyValues("spring.profiles.active=docker,local-homolog").run(context -> {
            try (var source = new HikariDataSource()) {
                source.setJdbcUrl(LOCAL_URL);
                var configuration = Flyway.configure().dataSource(source)
                        .locations("classpath:db/migration", "classpath:db/extra");
                context.getBean(FlywayConfigurationCustomizer.class).customize(configuration);
                assertThat(configuration.getLocations()).extracting(Location::getDescriptor)
                        .containsExactlyInAnyOrder("classpath:db/migration", "classpath:db/extra",
                                "classpath:db/local-homolog");
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "docker", "prod,local-homolog", "production,local-homolog"})
    void doesNotCustomizeFlywayOutsideLocalHomologation(String profiles) {
        runner.withPropertyValues("spring.profiles.active=" + profiles)
                .run(context -> assertThat(context).doesNotHaveBean(FlywayConfigurationCustomizer.class));
    }

    @Test
    void doesNotCustomizeFlywayWhenLocalHomologationIsDisabled() {
        runner.withPropertyValues("spring.profiles.active=local-homolog", "local.homologation.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(FlywayConfigurationCustomizer.class));
    }

    @Test
    void rejectsRemoteApplicationUrlBeforeConfiguringFlyway() {
        runner.withPropertyValues("spring.profiles.active=local-homolog",
                        "spring.datasource.url=" + REMOTE_URL)
                .run(context -> assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class));
    }

    @Test
    void rejectsHikariJdbcUrlOverrideBeforeAddingLocalLocation() {
        runner.withPropertyValues("spring.profiles.active=local-homolog",
                "spring.datasource.hikari.jdbc-url=" + REMOTE_URL).run(context -> {
            try (var source = new HikariDataSource()) {
                source.setJdbcUrl(LOCAL_URL);
                Binder.get(context.getEnvironment()).bind("spring.datasource.hikari", Bindable.ofInstance(source));
                var configuration = Flyway.configure().dataSource(source);
                assertThatThrownBy(() -> context.getBean(FlywayConfigurationCustomizer.class).customize(configuration))
                        .isInstanceOf(IllegalStateException.class);
                assertThat(configuration.getLocations()).extracting(Location::getDescriptor)
                        .containsExactly("classpath:db/migration");
            }
        });
    }

    @Test
    void rejectsRemoteApplicationPoolEvenWithDedicatedLocalFlywayUrl() {
        runner.withInitializer(context -> context.addBeanFactoryPostProcessor(factory -> {
                    var source = factory.getBean(HikariDataSource.class);
                    Binder.get(context.getEnvironment()).bind("spring.datasource.hikari", Bindable.ofInstance(source));
                }))
                .withPropertyValues("spring.profiles.active=local-homolog",
                        "spring.datasource.hikari.jdbc-url=" + REMOTE_URL, "spring.flyway.url=" + LOCAL_URL)
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("A aplicação deve usar o banco validado da homologação local."));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void checksDedicatedFlywayConnection(boolean local) {
        runner.withPropertyValues("spring.profiles.active=local-homolog").run(context -> {
            var source = new SimpleDriverDataSource();
            source.setUrl(local ? LOCAL_URL : REMOTE_URL);
            var configuration = Flyway.configure().dataSource(source);
            var customizer = context.getBean(FlywayConfigurationCustomizer.class);
            if (local) {
                customizer.customize(configuration);
                assertThat(configuration.getLocations()).extracting(Location::getDescriptor)
                        .contains("classpath:db/local-homolog");
            } else {
                assertThatThrownBy(() -> customizer.customize(configuration)).isInstanceOf(IllegalStateException.class);
            }
        });
    }
}
