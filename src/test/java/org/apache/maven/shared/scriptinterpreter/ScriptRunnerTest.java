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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * @author Olivier Lamy
 */
class ScriptRunnerTest {

    @TempDir
    private File tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"shared", "groovy", "bsh"})
    void concurrentRunsKeepTheirOutputSeparate(String secondExtension) throws Exception {
        Path script = tempDir.toPath().resolve("parallel.groovy");
        Files.write(
                script,
                ("started.countDown()\n"
                                + "assert release.await(30, java.util.concurrent.TimeUnit.SECONDS)\n"
                                + "println(label + '-print-é')\n"
                                + "System.out.printf('%s-out-é%n', label)\n"
                                + "System.err.append(label + '-err-é').println()\n"
                                + "Thread.start { println(label + '-child-é') }.join()\n"
                                + "return true\n")
                        .getBytes(StandardCharsets.UTF_8));
        Path secondScript = script;
        if ("bsh".equals(secondExtension)) {
            secondScript = tempDir.toPath().resolve("parallel.bsh");
            Files.write(
                    secondScript,
                    ("started.countDown();\n"
                                    + "if (!release.await(30, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException();\n"
                                    + "print(label + \"-print-é\");\n"
                                    + "System.out.println(label + \"-out-é\");\n"
                                    + "System.err.println(label + \"-err-é\");\n"
                                    + "return true;\n")
                            .getBytes(StandardCharsets.UTF_8));
        }
        File secondScriptFile = secondScript.toFile();
        File firstLog = new File(tempDir, "first.log");
        File secondLog = new File(tempDir, "second.log");
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream outsideOut = new ByteArrayOutputStream();
        ByteArrayOutputStream outsideErr = new ByteArrayOutputStream();
        try (PrintStream consoleOut = new PrintStream(outsideOut, true, "ISO-8859-1");
                PrintStream consoleErr = new PrintStream(outsideErr, true, "ISO-8859-1");
                ScriptRunner first = new ScriptRunner();
                ScriptRunner other = new ScriptRunner();
                FileLogger firstLogger = new FileLogger(firstLog);
                FileLogger secondLogger = new FileLogger(secondLog)) {
            ScriptRunner second = "shared".equals(secondExtension) ? first : other;
            Map<String, Object> firstVariables = new HashMap<>();
            firstVariables.put("started", started);
            firstVariables.put("release", releaseFirst);
            firstVariables.put("label", "first");
            Map<String, Object> secondVariables = new HashMap<>(firstVariables);
            secondVariables.put("release", releaseSecond);
            secondVariables.put("label", "second");
            second.setBeanShellWarning(false);
            System.setOut(consoleOut);
            System.setErr(consoleErr);
            try {
                Future<?> firstRun = executor.submit(() -> {
                    first.run(
                            "first",
                            script.getParent(),
                            script.getFileName().toString(),
                            null,
                            firstVariables,
                            firstLogger);
                    return null;
                });
                Future<?> secondRun = executor.submit(() -> {
                    second.run(
                            "second",
                            script.getParent(),
                            secondScriptFile.getName(),
                            null,
                            secondVariables,
                            secondLogger);
                    return null;
                });
                assertTrue(
                        started.await(10, TimeUnit.SECONDS),
                        "Both scripts must reach the latch before either finishes");
                System.out.print("outside-out-é");
                System.err.print("outside-err-é");
                releaseFirst.countDown();
                firstRun.get(30, TimeUnit.SECONDS);
                releaseSecond.countDown();
                secondRun.get(30, TimeUnit.SECONDS);
                assertSame(consoleOut, System.out);
                assertSame(consoleErr, System.err);
            } finally {
                releaseFirst.countDown();
                releaseSecond.countDown();
                executor.shutdownNow();
                try {
                    assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
                } finally {
                    System.setOut(originalOut);
                    System.setErr(originalErr);
                }
            }
        }
        assertEquals("outside-out-é", outsideOut.toString("ISO-8859-1"));
        assertEquals("outside-err-é", outsideErr.toString("ISO-8859-1"));
        String firstOutput = new String(Files.readAllBytes(firstLog.toPath()), StandardCharsets.UTF_8);
        String secondOutput = new String(Files.readAllBytes(secondLog.toPath()), StandardCharsets.UTF_8);
        for (String suffix : new String[] {"-print-é", "-out-é", "-err-é"}) {
            assertTrue(firstOutput.contains("first" + suffix), firstOutput);
            assertTrue(secondOutput.contains("second" + suffix), secondOutput);
            assertFalse(firstOutput.contains("second" + suffix), firstOutput);
            assertFalse(secondOutput.contains("first" + suffix), secondOutput);
        }
        assertTrue(firstOutput.contains("first-child-é"), firstOutput);
        if (!"bsh".equals(secondExtension)) {
            assertTrue(secondOutput.contains("second-child-é"), secondOutput);
        }
        assertFalse(firstOutput.contains("outside-"), firstOutput);
        assertFalse(secondOutput.contains("outside-"), secondOutput);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restoresStreamsAfterScriptReplacesThemAndThrows(boolean capture) throws Exception {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        try (GroovyScriptInterpreter interpreter = new GroovyScriptInterpreter();
                PrintStream replacement = new PrintStream(new ByteArrayOutputStream())) {
            assertThrows(
                    ScriptEvaluationException.class,
                    () -> interpreter.evaluateScript(
                            "System.setOut(replacement); System.setErr(replacement); throw new IllegalStateException()",
                            Collections.singletonMap("replacement", replacement),
                            capture ? replacement : null));
            assertSame(originalOut, System.out);
            assertSame(originalErr, System.err);
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void routesDestinationsThatReferenceSystemOut(boolean wrap) throws Exception {
        PrintStream originalOut = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream console = new PrintStream(bytes, true, "UTF-8")) {
            System.setOut(console);
            try (ScriptOutputRedirect outer = ScriptOutputRedirect.open(console)) {
                PrintStream destination = wrap ? new PrintStream(System.out, true, "UTF-8") : System.out;
                try (ScriptOutputRedirect inner = ScriptOutputRedirect.open(destination)) {
                    System.out.print("nested-é");
                }
            }
            assertEquals("nested-é", bytes.toString("UTF-8"));
        } finally {
            System.setOut(originalOut);
        }
    }

    @Test
    void childStopsUsingCaptureAfterEvaluationEnds() throws Exception {
        PrintStream originalOut = System.out;
        ByteArrayOutputStream consoleBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream scriptBytes = new ByteArrayOutputStream();
        CountDownLatch print = new CountDownLatch(1);
        try (PrintStream console = new PrintStream(consoleBytes, true, "UTF-8");
                PrintStream log = new PrintStream(scriptBytes, true, "UTF-8")) {
            System.setOut(console);
            try (ScriptOutputRedirect outer = ScriptOutputRedirect.open(console)) {
                FutureTask<Void> child = new FutureTask<>(() -> {
                    assertTrue(print.await(10, TimeUnit.SECONDS));
                    System.out.print("after evaluation");
                    return null;
                });
                try (ScriptOutputRedirect inner = ScriptOutputRedirect.open(log)) {
                    new Thread(child).start();
                } finally {
                    print.countDown();
                }
                child.get(10, TimeUnit.SECONDS);
            }
            assertEquals("after evaluation", consoleBytes.toString("UTF-8"));
            assertEquals("", scriptBytes.toString("UTF-8"));
        } finally {
            System.setOut(originalOut);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"groovy", "custom", "bsh"})
    void incompatibleEvaluationsRemainExclusive(String firstExtension) throws Exception {
        String secondExtension = "bsh".equals(firstExtension) ? "bsh" : "custom";
        Path firstScript = tempDir.toPath().resolve("first." + firstExtension);
        Path secondScript = tempDir.toPath().resolve("second." + secondExtension);
        for (Path script : new Path[] {firstScript, secondScript}) {
            Files.write(script, "hook.run(); return true;".getBytes(StandardCharsets.UTF_8));
        }
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch secondAttempted = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        Runnable waitForRelease = () -> {
            firstEntered.countDown();
            try {
                assertTrue(releaseFirst.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        };
        ExecutorService executor = Executors.newFixedThreadPool(2);
        PrintStream originalOut = System.out;
        try (ScriptRunner first = new ScriptRunner();
                ScriptRunner second = new ScriptRunner();
                FileLogger firstLog = new FileLogger(new File(tempDir, "exclusive-first.log"));
                FileLogger secondLog = new FileLogger(new File(tempDir, "exclusive-second.log"))) {
            for (ScriptRunner runner : new ScriptRunner[] {first, second}) {
                runner.addScriptInterpreter("custom", new RedirectingInterpreter());
                runner.setBeanShellWarning(false);
            }
            first.setGlobalVariable("hook", waitForRelease);
            second.setGlobalVariable("hook", (Runnable) secondEntered::countDown);
            try {
                Future<?> firstRun = executor.submit(() -> {
                    first.run("first", firstScript.toFile(), null, firstLog);
                    return null;
                });
                assertTrue(firstEntered.await(10, TimeUnit.SECONDS));
                Future<?> secondRun = executor.submit(() -> {
                    secondAttempted.countDown();
                    second.run("second", secondScript.toFile(), null, secondLog);
                    return null;
                });
                assertTrue(secondAttempted.await(10, TimeUnit.SECONDS));
                assertFalse(secondEntered.await(250, TimeUnit.MILLISECONDS));
                releaseFirst.countDown();
                firstRun.get(10, TimeUnit.SECONDS);
                secondRun.get(10, TimeUnit.SECONDS);
                assertEquals(0, secondEntered.getCount());
                assertSame(originalOut, System.out);
            } finally {
                releaseFirst.countDown();
                executor.shutdownNow();
                try {
                    assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
                } finally {
                    System.setOut(originalOut);
                }
            }
        }
    }

    private static class RedirectingInterpreter implements ScriptInterpreter {
        @Override
        public void setClassPath(List<String> classPath) {}

        @Override
        public Object evaluateScript(String script, Map<String, ?> variables, PrintStream output) {
            PrintStream originalOut = System.out;
            try {
                System.setOut(output);
                ((Runnable) variables.get("hook")).run();
                return true;
            } finally {
                System.setOut(originalOut);
            }
        }

        @Override
        public void close() {}
    }

    @Test
    void beanshell() throws Exception {
        File logFile = new File(tempDir, "build.log");

        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.setGlobalVariable("globalVar", "Yeah baby it's rocks");
            scriptRunner.run("test", new File("src/test/resources/bsh-test"), "verify", buildContext(), fileLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(logContent.contains(new File("src/test/resources/bsh-test/verify.bsh").getPath()));
        assertTrue(logContent.contains("foo=bar"));
        assertTrue(logContent.contains("globalVar=Yeah baby it's rocks"));

        assertEquals(logContent, mirrorHandler.getLoggedMessage());
    }

    @Test
    void beanshellDeprecationWarnedOncePerScript() throws Exception {
        File logFile = new File(tempDir, "build.log");

        try (FileLogger fileLogger = new FileLogger(logFile);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("first", new File("src/test/resources/bsh-test"), "return-null", null, fileLogger);
            scriptRunner.run("second", new File("src/test/resources/bsh-test"), "return-null", null, fileLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        String warning = "[WARNING] BeanShell scripts are deprecated";
        assertEquals(logContent.indexOf(warning), logContent.lastIndexOf(warning), logContent);
        assertTrue(logContent.contains(warning), logContent);
        assertTrue(logContent.contains("Finished second"), logContent);
    }

    @Test
    void beanshellDeprecationWarningCanBeSwitchedOff() throws Exception {
        File logFile = new File(tempDir, "build.log");

        try (FileLogger fileLogger = new FileLogger(logFile);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.setBeanShellWarning(false);
            scriptRunner.run("test", new File("src/test/resources/bsh-test"), "return-null", null, fileLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertFalse(logContent.contains("BeanShell scripts are deprecated"), logContent);
        assertTrue(logContent.contains("Finished test"), logContent);
    }

    @Test
    void beanshellReturnedNullShouldBeOk() throws Exception {
        File logFile = new File(tempDir, "build.log");

        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("test", new File("src/test/resources/bsh-test"), "return-null", null, fileLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(logContent.contains(new File("src/test/resources/bsh-test/return-null.bsh").getPath()));
        assertTrue(logContent.contains("ok with null result"));
        assertEquals(logContent, mirrorHandler.getLoggedMessage());
    }

    @Test
    void failedBeanshellShouldCreateProperLogsMessage() throws Exception {
        File logFile = new File(tempDir, "build.log");
        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("test", new File("src/test/resources/bsh-test"), "failed", buildContext(), fileLogger);
            fail();
        } catch (ScriptEvaluationException expected) {
            String logContent = new String(Files.readAllBytes(logFile.toPath()));
            assertTrue(logContent.contains(new File("src/test/resources/bsh-test/failed.bsh").getPath()));
            assertEquals(logContent, mirrorHandler.getLoggedMessage());
        }
    }

    @Test
    void beanshellReturnedNotTrueShouldThrowException() throws Exception {
        File logFile = new File(tempDir, "build.log");
        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("test", new File("src/test/resources/bsh-test"), "return-not-true", null, fileLogger);
            fail();
        } catch (ScriptReturnException expected) {
            assertEquals("Not true value", expected.getResult());
            assertEquals("The test returned Not true value.", expected.getMessage());
            String logContent = new String(Files.readAllBytes(logFile.toPath()));
            assertTrue(logContent.contains(new File("src/test/resources/bsh-test/return-not-true.bsh").getPath()));
            assertEquals(logContent, mirrorHandler.getLoggedMessage());
        }
    }

    @Test
    void beanshellWithFile() throws Exception {
        File logFile = new File(tempDir, "build.log");

        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.setGlobalVariable("globalVar", "Yeah baby it's rocks");
            scriptRunner.run("test", new File("src/test/resources/bsh-test/verify.bsh"), buildContext(), fileLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(logContent.contains(new File("src/test/resources/bsh-test/verify.bsh").getPath()));
        assertTrue(logContent.contains("foo=bar"));

        assertEquals(logContent, mirrorHandler.getLoggedMessage());
    }

    @Test
    void groovy() throws Exception {
        File logFile = new File(tempDir, "build.log");

        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.setGlobalVariable("globalVar", "Yeah baby it's rocks");
            scriptRunner.run("test", new File("src/test/resources/groovy-test"), "verify", buildContext(), fileLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(logContent.contains(new File("src/test/resources/groovy-test/verify.groovy").getPath()));
        assertTrue(logContent.contains("foo=bar"));
        assertTrue(logContent.contains("globalVar=Yeah baby it's rocks"));

        assertEquals(logContent, mirrorHandler.getLoggedMessage());
    }

    @Test
    void unknownExtensionRunsAsGroovy() throws Exception {
        File logFile = new File(tempDir, "build.log");

        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.setGlobalVariable("globalVar", "Yeah baby it's rocks");
            scriptRunner.run(
                    "test", new File("src/test/resources/groovy-test/verify.script"), buildContext(), fileLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()));
        assertTrue(logContent.contains("foo=bar"));
        assertTrue(logContent.contains("globalVar=Yeah baby it's rocks"));
    }

    @Test
    void groovyReturnedNullShouldBeOk() throws Exception {
        File logFile = new File(tempDir, "build.log");

        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.setGlobalVariable("globalVar", "Yeah baby it's rocks");
            scriptRunner.run("test", new File("src/test/resources/groovy-test"), "return-null", null, fileLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(logContent.contains(new File("src/test/resources/groovy-test/return-null.groovy").getPath()));
        assertTrue(logContent.contains("ok with null result"));
        assertEquals(logContent, mirrorHandler.getLoggedMessage());
    }

    @Test
    void failedGroovyShouldCreateProperLogsMessage() throws Exception {
        File logFile = new File(tempDir, "build.log");
        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            assertThrows(
                    ScriptEvaluationException.class,
                    () -> scriptRunner.run(
                            "test", new File("src/test/resources/groovy-test"), "failed", buildContext(), fileLogger));
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()));
        assertTrue(logContent.contains(new File("src/test/resources/groovy-test/failed.groovy").getPath()));
        assertEquals(logContent, mirrorHandler.getLoggedMessage());
    }

    @Test
    void groovyReturnedFalseShouldThrowException() throws Exception {
        File logFile = new File(tempDir, "build.log");
        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run(
                    "test", new File("src/test/resources/groovy-test"), "return-false", buildContext(), fileLogger);
            fail();
        } catch (ScriptReturnException expected) {
            assertFalse((Boolean) expected.getResult());
            assertEquals("The test returned false.", expected.getMessage());
            String logContent = new String(Files.readAllBytes(logFile.toPath()));
            assertTrue(logContent.contains(new File("src/test/resources/groovy-test/return-false.groovy").getPath()));
            assertEquals(logContent, mirrorHandler.getLoggedMessage());
        }
    }

    @Test
    void groovyWithFile() throws Exception {
        File logFile = new File(tempDir, "build.log");

        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(logFile, mirrorHandler);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run(
                    "test", new File("src/test/resources/groovy-test/verify.groovy"), buildContext(), fileLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(logContent.contains(new File("src/test/resources/groovy-test/verify.groovy").getPath()));
        assertTrue(logContent.contains("foo=bar"));

        assertEquals(logContent, mirrorHandler.getLoggedMessage());
    }

    @ValueSource(strings = {"bsh", "groovy"})
    @ParameterizedTest
    void theSameClassloaderShouldBeUsed(String scriptType) throws Exception {

        Map<String, ?> context = buildContext();
        File logFile = new File(tempDir, "build.log");
        File basedir = new File(String.format("target/test-classes/%s-test", scriptType));

        try (FileLogger logger = new FileLogger(logFile);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.setClassPath(Collections.singletonList("target/dependency/wiremock-jre8-standalone.jar"));

            scriptRunner.run("test classpath 1", basedir, "class-path1", context, logger);
            assertNotNull(context.get("wireMockServer"));

            scriptRunner.run("test classpath 2", basedir, "class-path2", context, logger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(logContent.contains("wireMockServer started with port="));
        assertTrue(logContent.contains("wireMockServer stopped"));
    }

    /**
     * A script living in a subdirectory of the project must still see the project directory as <code>basedir</code>,
     * with its own directory available as <code>scriptdir</code>.
     *
     * @see <a href="https://github.com/apache/maven-invoker-plugin/issues/299">maven-invoker-plugin#299</a>
     */
    @ValueSource(strings = {"bsh", "groovy"})
    @ParameterizedTest
    void scriptInSubDirectoryShouldSeeProjectBasedir(String scriptType) throws Exception {
        File logFile = new File(tempDir, "build.log");
        File basedir = new File("src/test/resources/basedir-test");

        Map<String, Object> context = new HashMap<>();

        try (FileLogger logger = new FileLogger(logFile);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("test", basedir, "scripts/verify." + scriptType, context, logger);
        }

        assertEquals(basedir, context.get("basedir"));
        assertEquals(new File(basedir, "scripts"), context.get("scriptdir"));
    }

    /**
     * The overload without a project directory has no better candidate, so both variables point at the script's own
     * directory.
     */
    @ValueSource(strings = {"bsh", "groovy"})
    @ParameterizedTest
    void scriptRunWithoutBasedirShouldUseScriptDirectory(String scriptType) throws Exception {
        File logFile = new File(tempDir, "build.log");
        File scriptDir = new File("src/test/resources/basedir-test/scripts");

        Map<String, Object> context = new HashMap<>();

        try (FileLogger logger = new FileLogger(logFile);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("test", new File(scriptDir, "verify." + scriptType), context, logger);
        }

        assertEquals(scriptDir, context.get("basedir"));
        assertEquals(scriptDir, context.get("scriptdir"));
    }

    /**
     * Verifies that a Groovy script containing non-ASCII characters (UTF-8 encoded)
     * is decoded correctly when no explicit encoding is set. The script file
     * utf8-test.groovy contains the UTF-8 string literal "café" and asserts it
     * matches the expected value, returning true on success.
     *
     * @see <a href="https://github.com/apache/maven-script-interpreter/issues/206">#206</a>
     */
    @Test
    void groovyUtf8ScriptShouldDecodeCorrectly() throws Exception {
        File logFile = new File(tempDir, "build.log");

        Map<String, Object> context = new HashMap<>();
        context.put("expected", "café");

        try (FileLogger logger = new FileLogger(logFile);
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("utf8-test", new File("src/test/resources/groovy-test/utf8-test.groovy"), context, logger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(logContent.contains("expected=café"));
        assertTrue(logContent.contains("actual=café"));
    }

    @Test
    void groovyRunVariablesAreMergedForOneRunOnly() throws Exception {
        File logFile = new File(tempDir, "build.log");
        File otherLogFile = new File(tempDir, "other.log");
        File groovyDir = new File("src/test/resources/groovy-test");

        try (FileLogger fileLogger = new FileLogger(logFile, new TestMirrorHandler());
                FileLogger otherLogger = new FileLogger(otherLogFile, new TestMirrorHandler());
                ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.setGlobalVariable("shared", "global");
            Map<String, Object> variables = new HashMap<>();
            variables.put("runVar", "first");
            variables.put("shared", "run");
            // must not shadow the documented variables
            variables.put("basedir", new File("ignored"));
            scriptRunner.run("test", groovyDir.toPath(), "run-variables", buildContext(), variables, fileLogger);

            // a later run sees only its own variables: the earlier override of "shared" is gone
            Map<String, Object> second = new HashMap<>();
            second.put("runVar", "second");
            scriptRunner.run("test", groovyDir.toPath(), "run-variables", buildContext(), second, otherLogger);
        }

        String logContent = new String(Files.readAllBytes(logFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(logContent.contains("runVar=first"));
        assertTrue(logContent.contains("shared=run"));
        assertTrue(logContent.contains("basedirName=groovy-test"));

        String otherContent = new String(Files.readAllBytes(otherLogFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(otherContent.contains("runVar=second"));
        assertTrue(otherContent.contains("shared=global"));
    }

    @Test
    void absoluteScriptPathStaysUnderBasedir() throws Exception {
        Path project = Files.createDirectory(tempDir.toPath().resolve("project"));
        Path script = tempDir.toPath().resolve("outside.groovy").toAbsolutePath();
        Files.write(script, "context.put('ran', 'outside.groovy')\nreturn true\n".getBytes(StandardCharsets.UTF_8));

        Map<String, Object> context = new HashMap<>();
        try (ScriptRunner scriptRunner = new ScriptRunner()) {
            // resolved as basedir + path, so an absolute path names no existing file and nothing runs
            scriptRunner.run("test", project, script.toString(), context, null, null);
        }

        assertTrue(context.isEmpty());
    }

    @Test
    void scriptPathThatIsNoValidPathRunsNothing() throws Exception {
        Map<String, Object> context = new HashMap<>();
        try (ScriptRunner scriptRunner = new ScriptRunner()) {
            // as an absolute path with a drive letter joined to the base directory on Windows
            scriptRunner.run("test", tempDir.toPath(), "a\u0000b", context, null, null);
        }

        assertTrue(context.isEmpty());
    }

    @Test
    void emptyScriptPathRunsNothing() throws Exception {
        Path project = Files.createDirectory(tempDir.toPath().resolve("project"));
        Files.write(
                tempDir.toPath().resolve("project.groovy"),
                "context.put('ran', 'project.groovy')\nreturn true\n".getBytes(StandardCharsets.UTF_8));

        Map<String, Object> context = new HashMap<>();
        try (ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("test", project, "", context, null, null);
        }

        assertTrue(context.isEmpty());
    }

    @Test
    void directoryNamedLikeScriptFallsThroughToScriptWithExtension() throws Exception {
        Files.createDirectory(tempDir.toPath().resolve("setup"));
        Files.write(
                tempDir.toPath().resolve("setup.groovy"),
                "context.put('ran', 'setup.groovy')\nreturn true\n".getBytes(StandardCharsets.UTF_8));

        Map<String, Object> context = new HashMap<>();
        try (ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("test", tempDir.toPath(), "setup", context, null, null);
        }

        assertEquals("setup.groovy", context.get("ran"));
    }

    @Test
    void directoryNamedLikeScriptWithoutScriptBesideItIsTreatedAsMissing() throws Exception {
        Files.createDirectory(tempDir.toPath().resolve("setup"));

        Map<String, Object> context = new HashMap<>();
        try (ScriptRunner scriptRunner = new ScriptRunner()) {
            scriptRunner.run("test", tempDir.toPath(), "setup", context, null, null);
        }

        assertTrue(context.isEmpty());
    }

    private Map<String, ?> buildContext() {
        Map<String, Object> context = new HashMap<>();
        context.put("foo", "bar");
        return context;
    }
}
