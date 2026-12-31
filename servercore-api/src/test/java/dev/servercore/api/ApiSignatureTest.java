package dev.servercore.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Compares the public API with the recorded one in {@code api-signatures.txt}. A difference is not forbidden, but it
 * has to be a decision: check the rules in API.md, then run the test with
 * {@code SERVERCORE_UPDATE_API_SIGNATURES=true} and commit the changed file.
 */
class ApiSignatureTest {

    private static final Path RECORDED = Path.of("src/test/resources/api-signatures.txt");

    @Test
    void publicApiHasNotChangedByAccident() throws Exception {
        List<String> actual = signatures();
        if (Boolean.parseBoolean(System.getenv("SERVERCORE_UPDATE_API_SIGNATURES"))) {
            Files.write(RECORDED, actual);
        }
        assertEquals(String.join("\n", Files.readAllLines(RECORDED)), String.join("\n", actual));
    }

    @Test
    void publicApiUsesOnlyTheJdkAndItself() throws Exception {
        for (String line : signatures()) {
            for (String name : line.split("[^A-Za-z0-9_.$]+")) {
                assertTrue(!name.contains(".") || name.startsWith("java.") || name.startsWith("javax.sql.")
                        || name.startsWith("dev.servercore.api."), line);
            }
        }
    }

    private static List<String> signatures() throws IOException, ClassNotFoundException {
        Path root = Path.of(ServerCore.class.getProtectionDomain().getCodeSource().getLocation().getPath()
                .replaceFirst("^/(.:)", "$1"));
        try (Stream<Path> files = Files.walk(root)) {
            List<String> names = files.map(file -> root.relativize(file).toString().replace('\\', '.').replace('/', '.'))
                    .filter(name -> name.endsWith(".class") && !name.endsWith("package-info.class"))
                    .map(name -> name.substring(0, name.length() - ".class".length())).sorted().toList();
            List<String> lines = new java.util.ArrayList<>();
            for (String name : names) {
                Class<?> type = Class.forName(name, false, ApiSignatureTest.class.getClassLoader());
                if (isPublic(type)) {
                    lines.add(type.toGenericString());
                    members(type).sorted().forEach(member -> lines.add("    " + member));
                }
            }
            return lines;
        }
    }

    private static boolean isPublic(Class<?> type) {
        return Modifier.isPublic(type.getModifiers()) && (type.getEnclosingClass() == null || isPublic(type.getEnclosingClass()));
    }

    private static Stream<String> members(Class<?> type) {
        return Stream.of(
                Stream.of(type.getDeclaredConstructors()).filter(ApiSignatureTest::isVisible).map(Constructor::toGenericString),
                Stream.of(type.getDeclaredMethods()).filter(ApiSignatureTest::isVisible).filter(method -> !method.isSynthetic())
                        .map(Method::toGenericString),
                Stream.of(type.getDeclaredFields()).filter(ApiSignatureTest::isVisible).map(Field::toGenericString))
                .flatMap(stream -> stream);
    }

    private static boolean isVisible(Member member) {
        return Modifier.isPublic(member.getModifiers()) || Modifier.isProtected(member.getModifiers());
    }
}
