/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.shared.scriptinterpreter;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.commons.io.FilenameUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the Groovy interpreter facade.
 *
 * @author Benjamin Bentmann
 */
class GroovyScriptInterpreterTest {

    @TempDir
    private Path tempDir;

    @Test
    void evaluateScript() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ScriptInterpreter interpreter = new GroovyScriptInterpreter()) {
            assertEquals(
                    Boolean.TRUE,
                    interpreter.evaluateScript("print \"Test\"\nreturn true", null, new PrintStream(out)));
        }
        assertEquals("Test", out.toString());
    }

    @Test
    void evaluateScriptWithDefaultClassPath() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ScriptInterpreter interpreter = new GroovyScriptInterpreter()) {
            assertEquals(
                    Boolean.TRUE,
                    interpreter.evaluateScript(
                            "print getClass().getResource( \"/class-path.txt\" ).getPath().toURI().getPath()\nreturn true",
                            null,
                            new PrintStream(out)));
        }

        String testClassPath =
                Paths.get("target/test-classes/class-path.txt").toUri().getPath();
        assertEquals(testClassPath, out.toString());
    }

    @Test
    void evaluateScriptWithCustomClassPath() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ScriptInterpreter interpreter = new GroovyScriptInterpreter()) {

            List<String> classPath = Collections.singletonList(
                    Paths.get("src/test-class-path").toAbsolutePath().toString());
            interpreter.setClassPath(classPath);

            assertEquals(
                    Boolean.TRUE,
                    interpreter.evaluateScript(
                            "print getClass().getResource( \"/class-path.txt\" ).getPath().toURI().getPath()\nreturn true",
                            null,
                            new PrintStream(out)));
        }

        String testClassPath =
                Paths.get("src/test-class-path/class-path.txt").toUri().getPath();
        assertEquals(testClassPath, out.toString());
    }

    @Test
    void evaluateScriptVars() throws Exception {
        Map<String, Object> vars = new HashMap<>();
        vars.put("testVar", "data");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ScriptInterpreter interpreter = new GroovyScriptInterpreter()) {
            assertEquals(
                    Boolean.TRUE, interpreter.evaluateScript("print testVar\nreturn true", vars, new PrintStream(out)));
        }
        assertEquals("data", out.toString());
    }

    @Test
    void evaluateScriptWithTargetBytecode() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ScriptInterpreter interpreter = new GroovyScriptInterpreter()) {
            interpreter.setTargetBytecode("8");
            assertEquals(
                    Boolean.TRUE,
                    interpreter.evaluateScript("print \"Test\"\nreturn true", null, new PrintStream(out)));
        }
        assertEquals("Test", out.toString());
    }

    /**
     * A Groovy of a different version on the caller-supplied class path must not shadow the Groovy the scripts are
     * compiled with, while every other class stays child-first.
     *
     * @see <a href="https://github.com/apache/maven-invoker-plugin/issues/642">maven-invoker-plugin#642</a>
     */
    @Test
    void groovyClassesAreLoadedParentFirstOtherClassesChildFirst() throws Exception {
        Path classesDir = compileShadowClasses();

        try (GroovyScriptInterpreter.GroovyParentFirstRootLoader loader =
                new GroovyScriptInterpreter.GroovyParentFirstRootLoader(
                        getClass().getClassLoader())) {
            loader.addURL(classesDir.toUri().toURL());

            assertSame(groovy.lang.Binding.class, loader.loadClass("groovy.lang.Binding"));

            Class<?> shadowed = loader.loadClass(FilenameUtils.class.getName());
            assertNotSame(FilenameUtils.class, shadowed);
            assertSame(loader, shadowed.getClassLoader());
        }
    }

    /**
     * A script must still compile and run when a stale Groovy sits on the supplied class path.
     */
    @Test
    void evaluateScriptWithShadowedGroovyOnClassPath() throws Exception {
        Path classesDir = compileShadowClasses();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ScriptInterpreter interpreter = new GroovyScriptInterpreter()) {
            interpreter.setClassPath(
                    Collections.singletonList(classesDir.toAbsolutePath().toString()));
            assertEquals(
                    Boolean.TRUE,
                    interpreter.evaluateScript("print \"Test\"\nreturn true", null, new PrintStream(out)));
        }
        assertEquals("Test", out.toString());
    }

    /**
     * Compiles stripped-down copies of <code>groovy.lang.Binding</code>, <code>groovy.lang.Script</code> and
     * <code>org.apache.commons.io.FilenameUtils</code>, all of which also exist on the parent class path, into a
     * directory usable as an additional class path entry. This stands in for the incompatible Groovy version that
     * <code>addTestClassPath</code> puts in front of the interpreter's own.
     */
    private Path compileShadowClasses() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "JDK compiler is not available");

        Path sourceDir = tempDir.resolve("src");
        Path classesDir = tempDir.resolve("classes");
        Files.createDirectories(classesDir);

        Path binding = writeSource(
                sourceDir, "groovy/lang/Binding.java", "package groovy.lang;\n\npublic class Binding {\n}\n");
        Path script =
                writeSource(sourceDir, "groovy/lang/Script.java", "package groovy.lang;\n\npublic class Script {\n}\n");
        Path filenameUtils = writeSource(
                sourceDir,
                "org/apache/commons/io/FilenameUtils.java",
                "package org.apache.commons.io;\n\npublic class FilenameUtils {\n}\n");

        assertEquals(
                0,
                compiler.run(
                        null,
                        null,
                        null,
                        "-d",
                        classesDir.toAbsolutePath().toString(),
                        binding.toAbsolutePath().toString(),
                        script.toAbsolutePath().toString(),
                        filenameUtils.toAbsolutePath().toString()),
                "compilation of the shadowing classes failed");

        return classesDir;
    }

    private Path writeSource(Path sourceDir, String relativePath, String content) throws Exception {
        Path sourceFile = sourceDir.resolve(relativePath);
        Files.createDirectories(sourceFile.getParent());
        Files.write(sourceFile, content.getBytes(StandardCharsets.UTF_8));
        return sourceFile;
    }

    @ParameterizedTest
    @CsvSource({"4, 1.4", "8, 1.8", "9, 9", "17, 17"})
    void normalizeTargetBytecodeMapsOldJdksToDotForm(String version, String expected) {
        assertEquals(expected, GroovyScriptInterpreter.normalizeTargetBytecode(version));
    }
}
