package br.com.nuvemcustomfields.config;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.boot.origin.Origin;
import org.springframework.boot.origin.OriginLookup;
import org.springframework.boot.origin.OriginTrackedResource;
import org.springframework.boot.origin.PropertySourceOrigin;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.util.PropertyPlaceholderHelper;

@Component
class ConfigurationDefaultsLogger implements ApplicationRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConfigurationDefaultsLogger.class);
    private static final PropertyPlaceholderHelper PLACEHOLDERS = new PropertyPlaceholderHelper("${", "}", ":", '\\', false);
    private static final Pattern SENSITIVE_NAME = Pattern.compile(
            "password|passwd|passphrase|secret|token|credential|authorization|webhook|hmac|jwt|cookie|signature"
            + "|apikey|privatekey|signingkey|accesskey|clientid|accountid|username|license"
            + "|(?:^|[._-])(?:pass|key|id|user|username|email|auth)(?:[._-]|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern OPAQUE_VALUE = Pattern.compile("[A-Za-z0-9_+=/-]{30,}");
    private static final String MASKED = "[mascarado]";

    private final ConfigurableEnvironment environment;

    ConfigurationDefaultsLogger(ConfigurableEnvironment environment) {
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            defaults(environment).forEach(entry -> LOGGER.warn("config.default key={} value={} source={}",
                    entry.key(), entry.value(), entry.source()));
        } catch (RuntimeException error) {
            LOGGER.warn("config.defaults.unavailable type={}", error.getClass().getSimpleName());
        }
    }

    private static List<Entry> defaults(ConfigurableEnvironment environment) {
        var sources = ConfigurationPropertySources.get(environment);
        var names = new TreeSet<ConfigurationPropertyName>();
        for (var source : sources) {
            if (source instanceof IterableConfigurationPropertySource iterable) iterable.forEach(names::add);
        }
        return names.stream().map(name -> {
            var property = effectiveProperty(sources, name);
            return property == null ? null : fileDefault(environment, sources, property);
        }).filter(Objects::nonNull).toList();
    }

    private static ConfigurationProperty effectiveProperty(Iterable<ConfigurationPropertySource> sources,
            ConfigurationPropertyName name) {
        return StreamSupport.stream(sources.spliterator(), false)
                .map(source -> source.getConfigurationProperty(name))
                .filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static Entry fileDefault(ConfigurableEnvironment environment, Iterable<ConfigurationPropertySource> sources,
            ConfigurationProperty property) {
        Resource file = configFile(property.getOrigin());
        if (file == null) return null;

        String key = property.getName().toString();
        var resolver = new DefaultResolver(environment, sources);
        String value;
        try {
            value = PLACEHOLDERS.replacePlaceholders(property.getValue().toString(), resolver::lookup);
        } catch (IllegalArgumentException unresolved) {
            return null;
        }
        if (resolver.usesOverride) return null;

        boolean masked = !isPackaged(file) || resolver.usesSensitiveValue || sensitive(key) || sensitiveValue(value);
        String filename = file.getFilename().replaceAll("[\\r\\n\\t]", "_");
        return new Entry(key, masked ? MASKED : value.isEmpty() ? "\"\"" : value, filename);
    }

    private static Resource configFile(Origin origin) {
        if (origin instanceof PropertySourceOrigin source) origin = source.getOrigin();
        if (!(origin instanceof TextResourceOrigin entry)) return null;
        Resource resource = entry.getResource();
        if (resource == null || resource.getFilename() == null) return null;
        String name = resource.getFilename().toLowerCase(Locale.ROOT);
        return name.endsWith(".properties") || name.endsWith(".yml") || name.endsWith(".yaml") ? resource : null;
    }

    private static boolean isPackaged(Resource resource) {
        while (resource instanceof OriginTrackedResource tracked) resource = tracked.getResource();
        return resource instanceof ClassPathResource;
    }

    private static boolean sensitive(String key) {
        return SENSITIVE_NAME.matcher(key).find();
    }

    private static boolean sensitiveValue(String value) {
        return value.indexOf('@') >= 0 || value.indexOf('?') >= 0 || value.startsWith("jdbc:") || value.contains("${")
                || value.codePoints().anyMatch(Character::isISOControl) || OPAQUE_VALUE.matcher(value).find();
    }

    private record Entry(String key, String value, String source) {}

    private static final class DefaultResolver {
        private final ConfigurableEnvironment environment;
        private final Iterable<ConfigurationPropertySource> sources;
        private boolean usesOverride;
        private boolean usesSensitiveValue;

        private DefaultResolver(ConfigurableEnvironment environment, Iterable<ConfigurationPropertySource> sources) {
            this.environment = environment;
            this.sources = sources;
        }

        private String lookup(String key) {
            usesSensitiveValue |= sensitive(key);
            var name = ConfigurationPropertyName.ofIfValid(key);
            if (name != null) {
                var property = effectiveProperty(sources, name);
                if (property != null) return remember(property.getValue(), property.getOrigin());
            }
            for (var source : environment.getPropertySources()) {
                if (ConfigurationPropertySources.isAttachedConfigurationPropertySource(source)) continue;
                Object value = source.getProperty(key);
                if (value != null) return remember(value, OriginLookup.getOrigin(source, key));
            }
            return null;
        }

        private String remember(Object value, Origin origin) {
            Resource file = configFile(origin);
            usesOverride |= file == null;
            usesSensitiveValue |= file != null && !isPackaged(file);
            return value.toString();
        }
    }
}
