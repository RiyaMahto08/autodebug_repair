package com.autodebug.util;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;

/**
 * Centralized factory for consistently configured JavaParser instances.
 *
 * <p>Uses {@link ParserConfiguration.LanguageLevel#JAVA_17} across scanning,
 * parse-error detection, and automated repair so Java 12-17 syntax (records,
 * text blocks, pattern {@code instanceof}, switch expressions) is parsed
 * uniformly without false parse failures.
 */
public final class JavaParserFactory {

    public static final ParserConfiguration.LanguageLevel LANGUAGE_LEVEL =
            ParserConfiguration.LanguageLevel.JAVA_17;

    private JavaParserFactory() {
    }

    /** Creates a new {@link ParserConfiguration} configured for Java 17. */
    public static ParserConfiguration createConfiguration() {
        return new ParserConfiguration().setLanguageLevel(LANGUAGE_LEVEL);
    }

    /** Creates a new thread-confined {@link JavaParser} configured for Java 17. */
    public static JavaParser createParser() {
        return new JavaParser(createConfiguration());
    }
}
