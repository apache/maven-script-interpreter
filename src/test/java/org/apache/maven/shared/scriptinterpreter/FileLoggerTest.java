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

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FileLoggerTest
 */
public class FileLoggerTest {

    public static final String EXPECTED_LOG = "Test1\nTest2\n";

    @Test
    void nullOutputFileNoMirror() throws Exception {
        try (FileLogger fileLogger = new FileLogger(null)) {
            fileLogger.consumeLine("Test1");
            fileLogger.getPrintStream().print("Test2");
            fileLogger.getPrintStream().print('\n');
            fileLogger.getPrintStream().flush();

            assertNull(fileLogger.getOutputFile());
        }
    }

    @Test
    void nullOutputFileWithMirror() throws Exception {
        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(null, mirrorHandler)) {
            fileLogger.consumeLine("Test1");
            fileLogger.getPrintStream().print("Test2");
            fileLogger.getPrintStream().print('\n');
            fileLogger.getPrintStream().flush();

            assertNull(fileLogger.getOutputFile());
        }

        assertEquals(EXPECTED_LOG, mirrorHandler.getLoggedMessage());
    }

    @Test
    void nullOutputFileWithMirrorWriteByte() throws Exception {
        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(null, mirrorHandler)) {
            fileLogger.getPrintStream().write('A');
            fileLogger.getPrintStream().flush();

            assertNull(fileLogger.getOutputFile());
        }

        assertEquals("A\n", mirrorHandler.getLoggedMessage());
    }

    @Test
    void outputFileNoMirror(@TempDir File tempDir) throws Exception {
        File outputFile = new File(tempDir, "target/test.log");

        try (FileLogger fileLogger = new FileLogger(outputFile)) {
            fileLogger.consumeLine("Test1");
            fileLogger.getPrintStream().print("Test2");
            fileLogger.getPrintStream().print('\n');
            fileLogger.getPrintStream().flush();

            assertEquals(outputFile, fileLogger.getOutputFile());
        }

        assertTrue(outputFile.exists());
        assertEquals(EXPECTED_LOG, new String(Files.readAllBytes(outputFile.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    void outputFileWithMirror(@TempDir File tempDir) throws Exception {
        File outputFile = new File(tempDir, "target/test.log");
        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(outputFile, mirrorHandler)) {
            fileLogger.consumeLine("Test1");
            fileLogger.getPrintStream().print("Test2");
            fileLogger.getPrintStream().print('\n');
            fileLogger.getPrintStream().flush();

            assertEquals(outputFile, fileLogger.getOutputFile());
        }

        assertEquals(EXPECTED_LOG, mirrorHandler.getLoggedMessage());

        assertTrue(outputFile.exists());
        assertEquals(EXPECTED_LOG, new String(Files.readAllBytes(outputFile.toPath()), StandardCharsets.UTF_8));
    }

    /**
     * Verifies that non-ASCII content written through the logger is encoded and decoded as UTF-8
     * on both the mirror handler and the underlying file, independent of the platform default
     * charset and line separator.
     * "café" in UTF-8: {0x63, 0x61, 0x66, 0xC3, 0xA9, 0x0A}.
     * A platform that decodes these bytes as ISO-8859-1 would produce "cafÃ©" instead of "café".
     */
    @Test
    void mirrorAndFileShouldUseUtf8(@TempDir File tempDir) throws Exception {
        File outputFile = new File(tempDir, "utf8.log");
        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(outputFile, mirrorHandler)) {
            fileLogger.getPrintStream().write("café".getBytes(StandardCharsets.UTF_8));
            fileLogger.getPrintStream().write('\n');
            fileLogger.getPrintStream().flush();
        }

        assertEquals("café\n", mirrorHandler.getLoggedMessage());
        assertTrue(outputFile.exists());
        assertArrayEquals("café\n".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(outputFile.toPath()));
    }

    /**
     * Scripts running through the logger write with the platform's native line separator, which is
     * {@code \r\n} on Windows. This verifies that both CRLF and a lone CR are normalized to a
     * Unix LF ({@code \n}) in the file and the mirror, so the log content is identical on every
     * platform and the mirror always matches the file.
     */
    @Test
    void crLfAndCarriageReturnAreNormalizedToLf(@TempDir File tempDir) throws Exception {
        File outputFile = new File(tempDir, "crlf.log");
        TestMirrorHandler mirrorHandler = new TestMirrorHandler();

        try (FileLogger fileLogger = new FileLogger(outputFile, mirrorHandler)) {
            fileLogger.getPrintStream().print("line1\r\n");
            fileLogger.getPrintStream().print("line2\r");
            fileLogger.getPrintStream().print("\n");
            fileLogger.consumeLine("line3");
        }

        assertEquals("line1\nline2\nline3\n", mirrorHandler.getLoggedMessage());
        assertArrayEquals(
                "line1\nline2\nline3\n".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(outputFile.toPath()));
    }

    /**
     * A {@link java.io.PrintStream} never reports a failed write through an exception; it only
     * sets an internal error flag that {@link FileLogger#consumeLine(String)} never checked,
     * silently losing the message. Verifies that a write failure is now reported instead.
     */
    @Test
    void lineIsWrittenToTheFileAtOnce() throws Exception {
        assertEquals(Arrays.asList("Test1\n", "Test2\n"), writesOf(null));
        assertEquals(Arrays.asList("Test1\n", "Test2\n"), writesOf(new TestMirrorHandler()));
    }

    private static List<String> writesOf(FileLoggerMirrorHandler mirrorHandler) throws IOException {
        List<String> writes = new ArrayList<>();
        try (FileLogger fileLogger = new FileLogger(new File("test.log"), mirrorHandler) {
            @Override
            protected OutputStream createOutputStream(Path outputPath) {
                return new OutputStream() {
                    @Override
                    public void write(int b) {
                        write(new byte[] {(byte) b}, 0, 1);
                    }

                    @Override
                    public void write(byte[] b, int off, int len) {
                        writes.add(new String(b, off, len, StandardCharsets.UTF_8));
                    }
                };
            }
        }) {
            fileLogger.consumeLine("Test1");
            fileLogger.consumeLine("Test2");
        }
        return writes;
    }

    @Test
    void lineTerminatorSplitBetweenWritesIsNormalized(@TempDir File tempDir) throws Exception {
        File outputFile = new File(tempDir, "test.log");

        try (FileLogger fileLogger = new FileLogger(outputFile)) {
            for (String chunk : new String[] {"a\r", "\nb\r", "c\r\r", "\n", "d\r"}) {
                fileLogger.getOutputStream().write(chunk.getBytes(StandardCharsets.UTF_8));
            }
        }

        assertEquals("a\nb\nc\nd\n", new String(Files.readAllBytes(outputFile.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    void consumeLineReportsAFailedWrite(@TempDir File tempDir) throws Exception {
        File outputFile = new File(tempDir, "test.log");

        try (FailingFileLogger fileLogger = new FailingFileLogger(outputFile)) {
            assertThrows(UncheckedIOException.class, () -> fileLogger.consumeLine("Test1"));
        }
    }

    @Test
    void getOutputStreamReturnsTheStreamWrappedByGetPrintStream(@TempDir File tempDir) throws Exception {
        File outputFile = new File(tempDir, "test.log");

        try (FileLogger fileLogger = new FileLogger(outputFile)) {
            OutputStream outputStream = fileLogger.getOutputStream();
            outputStream.write("Test1\n".getBytes(StandardCharsets.UTF_8));

            fileLogger.getPrintStream().print("Test2");
            fileLogger.getPrintStream().print('\n');
            fileLogger.getPrintStream().flush();

            assertSame(outputStream, fileLogger.getOutputStream());
        }

        assertEquals(EXPECTED_LOG, new String(Files.readAllBytes(outputFile.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    void bareFilenameNoParent() throws Exception {
        File outputFile = new File("filelogger-204-bare.log");
        assertNull(outputFile.getParent());
        try {
            try (FileLogger fileLogger = new FileLogger(outputFile)) {
                fileLogger.consumeLine("Test1");
                fileLogger.getPrintStream().println("Test2");
                fileLogger.getPrintStream().flush();

                assertEquals(outputFile, fileLogger.getOutputFile());
            }

            assertTrue(outputFile.exists());
            assertEquals(EXPECTED_LOG, new String(Files.readAllBytes(outputFile.toPath()), StandardCharsets.UTF_8));
        } finally {
            Files.deleteIfExists(outputFile.toPath());
        }
    }

    /**
     * A {@link FileLogger} whose underlying stream always fails to write, simulating a disk-full
     * or permission error on the real log file.
     */
    private static class FailingFileLogger extends FileLogger {
        FailingFileLogger(File outputFile) throws IOException {
            super(outputFile);
        }

        @Override
        protected OutputStream createOutputStream(Path outputPath) {
            return new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    throw new IOException("disk full");
                }
            };
        }
    }
}
