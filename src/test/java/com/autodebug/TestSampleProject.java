package com.autodebug;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Creates a self-contained sample Maven project inside a temporary directory
 * for automated tests (replacing the removed repository-level {@code demo_project/} folder).
 */
public final class TestSampleProject {

    private TestSampleProject() {
    }

    public static Path create(Path parentDir) throws IOException {
        Path root = parentDir.resolve("sample_project");
        Path mainDir = root.resolve("src/main/java/com/demo");
        Path testDir = root.resolve("src/test/java/com/demo");
        Files.createDirectories(mainDir);
        Files.createDirectories(testDir);

        Files.writeString(root.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0
                             http://maven.apache.org/xsd/maven-4.0.0.xsd">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.demo</groupId>
                    <artifactId>autodebug-demo-app</artifactId>
                    <version>1.0.0</version>
                    <properties>
                        <maven.compiler.source>17</maven.compiler.source>
                        <maven.compiler.target>17</maven.compiler.target>
                        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                        <junit.version>5.10.3</junit.version>
                    </properties>
                    <dependencies>
                        <dependency>
                            <groupId>org.junit.jupiter</groupId>
                            <artifactId>junit-jupiter-api</artifactId>
                            <version>${junit.version}</version>
                            <scope>test</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.junit.jupiter</groupId>
                            <artifactId>junit-jupiter-engine</artifactId>
                            <version>${junit.version}</version>
                            <scope>test</scope>
                        </dependency>
                    </dependencies>
                    <build>
                        <plugins>
                            <plugin>
                                <groupId>org.apache.maven.plugins</groupId>
                                <artifactId>maven-compiler-plugin</artifactId>
                                <version>3.13.0</version>
                                <configuration>
                                    <source>17</source>
                                    <target>17</target>
                                </configuration>
                            </plugin>
                            <plugin>
                                <groupId>org.apache.maven.plugins</groupId>
                                <artifactId>maven-surefire-plugin</artifactId>
                                <version>3.3.1</version>
                            </plugin>
                        </plugins>
                    </build>
                </project>
                """);

        Files.writeString(mainDir.resolve("AuthService.java"), """
                package com.demo;
                public class AuthService {
                    public boolean isAdmin(String role) {
                        return role == "ADMIN";
                    }
                    public boolean isGuest(String role) {
                        return role != "USER";
                    }
                }
                """);

        Files.writeString(mainDir.resolve("DataParser.java"), """
                package com.demo;
                public class DataParser {
                    public int parseSafe(String input) {
                        try {
                            return Integer.parseInt(input);
                        } catch (NumberFormatException e) {
                        }
                        return -1;
                    }
                }
                """);

        Files.writeString(mainDir.resolve("ServerConfig.java"), """
                package com.demo;
                public class ServerConfig {
                    public int getSessionTimeoutSeconds() {
                        return 86400;
                    }
                }
                """);

        Files.writeString(testDir.resolve("AuthServiceTest.java"), """
                package com.demo;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;
                public class AuthServiceTest {
                    private final AuthService auth = new AuthService();
                    @Test void testIsAdmin() {
                        String dynamicRole = new String(new char[]{'A', 'D', 'M', 'I', 'N'});
                        assertTrue(auth.isAdmin(dynamicRole));
                    }
                    @Test void testIsNotAdmin() {
                        assertFalse(auth.isAdmin("USER"));
                    }
                }
                """);

        Files.writeString(testDir.resolve("DataParserTest.java"), """
                package com.demo;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;
                public class DataParserTest {
                    private final DataParser parser = new DataParser();
                    @Test void testValidNumber() {
                        assertEquals(42, parser.parseSafe("42"));
                    }
                    @Test void testInvalidNumber() {
                        assertEquals(-1, parser.parseSafe("invalid-input"));
                    }
                }
                """);

        return root.toAbsolutePath().normalize();
    }
}
