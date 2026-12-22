package net.seedbase.gui;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code Entity.getX(double)} looks like the position between two ticks but adds a share of the entity's width. Given
 * the partial tick, it made the player arrow slide 0.6 blocks and jump back twenty times a second.
 * {@code getPosition(float)} is the method for that.
 */
class SmoothPositionTest {
    @Test
    void noClassMistakesASpotInsideTheEntityForItsSmoothPosition() throws Exception {
        Path classes = Path.of(SeedMapScreen.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<Path> files;
        try (Stream<Path> tree = Files.walk(classes)) {
            files = tree.filter(file -> file.toString().endsWith(".class")).toList();
        }
        assertTrue(files.size() > 50, "only " + files.size() + " classes in " + classes);

        List<String> calls = new ArrayList<>();
        for (Path file : files) collectCalls(file, calls);
        assertEquals(List.of(), calls);
    }

    private static void collectCalls(Path file, List<String> calls) throws IOException {
        new ClassReader(Files.readAllBytes(file)).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
                        if (descriptor.equals("(D)D") && Set.of("getX", "getY", "getZ").contains(name)) {
                            calls.add(file.getFileName() + "." + method + " calls " + owner + "." + name);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }
}
