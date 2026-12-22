package com.autodebug.collection;

import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * Demonstrates the legacy {@link Enumeration} interface from Section A.
 *
 * <p>Wraps application configurations, detector options, and repair flags in a
 * {@link Properties} map, providing {@link Enumeration} access to keys and property names.
 */
public class AutoDebugConfiguration {

    private final Properties properties;

    public AutoDebugConfiguration() {
        this.properties = new Properties();
        loadDefaults();
    }

    private void loadDefaults() {
        properties.setProperty("autodebug.engine.version", "1.0.0");
        properties.setProperty("autodebug.scanner.maxFiles", "5000");
        properties.setProperty("autodebug.repair.isolatedMode", "true");
        properties.setProperty("autodebug.verification.timeoutSeconds", "180");
        properties.setProperty("autodebug.server.port", "9876");
        properties.setProperty("autodebug.database.url", "jdbc:h2:./data/autodebug;MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1");
        properties.setProperty("autodebug.detectors.null_dereference", "true");
        properties.setProperty("autodebug.detectors.resource_leak", "true");
        properties.setProperty("autodebug.detectors.empty_catch", "true");
        properties.setProperty("autodebug.detectors.magic_number", "true");
        properties.setProperty("autodebug.detectors.string_comparison", "true");
        properties.setProperty("autodebug.detectors.parse_error", "true");
    }

    public void setProperty(String key, String value) {
        Objects.requireNonNull(key, "key cannot be null");
        Objects.requireNonNull(value, "value cannot be null");
        properties.setProperty(key, value);
    }

    public String getProperty(String key) {
        return properties.getProperty(key);
    }

    public String getProperty(String key, String defaultValue) {
        return properties.getProperty(key, defaultValue);
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        String val = properties.getProperty(key);
        return val != null ? Boolean.parseBoolean(val) : defaultValue;
    }

    public int getInt(String key, int defaultValue) {
        String val = properties.getProperty(key);
        try {
            return val != null ? Integer.parseInt(val) : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * Demonstrates {@link Enumeration} of configuration property names.
     */
    public Enumeration<String> propertyNames() {
        @SuppressWarnings("unchecked")
        Enumeration<String> raw = (Enumeration<String>) properties.propertyNames();
        return raw;
    }

    /**
     * Demonstrates {@link Collections#enumeration(java.util.Collection)}.
     */
    public Enumeration<String> getKeysEnumeration() {
        return Collections.enumeration(properties.stringPropertyNames());
    }

    public int size() {
        return properties.size();
    }
}

