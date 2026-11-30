package br.com.nuvemcustomfields.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.Location;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

class LocalHomologationFlywayConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(LocalHomologationFlywayConfiguration.class, LocalHomologationGuard.class)
            .withPropertyValues("environment=LOCAL_HOMOLOG", "local.homologation.enabled=true",
                    "local.homologation.access-key=local-key-12345678901234567890", "payments.efi.sandbox=true",
                    "spring.datasource.url=jdbc:mysql://127.0.0.1:3307/store_homolog");

    @Test
    void isolatedMigrationIsOutsideDefaultLocation() {
        String migration = "V101__nc41_external_mp_link_audit.sql";
        assertThat(new ClassPathResource("db/migration/" + migration).exists()).isFalse();
        assertThat(new ClassPathResource("db/local-homolog/" + migration).exists()).isTrue();
    }

    @Test
    void appendsLocalLocationAndPreservesConfiguredLocations() {
        runner.withPropertyValues("spring.profiles.active=docker,local-homolog").run(context -> {
            var configuration = Flyway.configure().locations("classpath:db/migration", "classpath:db/extra");
            context.getBean(FlywayConfigurationCustomizer.class).customize(configuration);
            assertThat(configuration.getLocations()).extracting(Location::getDescriptor)
                    .containsExactlyInAnyOrder("classpath:db/migration", "classpath:db/extra",
                            "classpath:db/local-homolog");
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

    @ParameterizedTest
    @ValueSource(strings = {"spring.datasource.url", "spring.flyway.url"})
    void rejectsRemoteDatabaseBeforeAddingLocalLocation(String databaseProperty) {
        runner.withPropertyValues("spring.profiles.active=local-homolog",
                        databaseProperty + "=jdbc:mysql://remote.example:3306/store_homolog")
                .run(context -> assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class));
    }
}
