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

import java.io.PrintStream;
import java.util.Locale;

/**
 * Installs routing streams while evaluations are active. Each evaluation owns only the output of its calling thread.
 * The lock protects installation and removal, and is released before the script runs.
 */
final class ScriptOutputRedirect implements AutoCloseable {

    private static final ThreadLocal<PrintStream> OUTPUT = new ThreadLocal<>();

    private static RoutingPrintStream stdout;
    private static RoutingPrintStream stderr;
    private static int active;

    private final PrintStream previous;

    private ScriptOutputRedirect(PrintStream previous) {
        this.previous = previous;
    }

    static synchronized ScriptOutputRedirect open(PrintStream output) {
        if (output == null) {
            return null;
        }
        PrintStream previous = OUTPUT.get();
        // Callers can pass the current System.out or System.err as the evaluation's destination.
        if (output instanceof RoutingPrintStream) {
            output = ((RoutingPrintStream) output).destination();
        }
        if (active == 0) {
            stdout = new RoutingPrintStream(System.out);
            stderr = new RoutingPrintStream(System.err);
            System.setOut(stdout);
            System.setErr(stderr);
        }
        OUTPUT.set(output);
        active++;
        return new ScriptOutputRedirect(previous);
    }

    @Override
    public void close() {
        synchronized (ScriptOutputRedirect.class) {
            if (previous == null) {
                OUTPUT.remove();
            } else {
                OUTPUT.set(previous);
            }
            if (--active == 0) {
                if (System.out == stdout) {
                    System.setOut(stdout.original);
                }
                if (System.err == stderr) {
                    System.setErr(stderr.original);
                }
                stdout = null;
                stderr = null;
            }
        }
    }

    /**
     * Forward text operations before encoding so each destination keeps its own character set.
     */
    private static final class RoutingPrintStream extends PrintStream {

        private final PrintStream original;

        private RoutingPrintStream(PrintStream original) {
            super(original);
            this.original = original;
        }

        private PrintStream destination() {
            PrintStream output = OUTPUT.get();
            return output == null ? original : output;
        }

        @Override
        public void write(int value) {
            destination().write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            destination().write(bytes, offset, length);
        }

        @Override
        public void print(boolean value) {
            destination().print(value);
        }

        @Override
        public void print(char value) {
            destination().print(value);
        }

        @Override
        public void print(int value) {
            destination().print(value);
        }

        @Override
        public void print(long value) {
            destination().print(value);
        }

        @Override
        public void print(float value) {
            destination().print(value);
        }

        @Override
        public void print(double value) {
            destination().print(value);
        }

        @Override
        public void print(char[] value) {
            destination().print(value);
        }

        @Override
        public void print(String value) {
            destination().print(value);
        }

        @Override
        public void print(Object value) {
            destination().print(value);
        }

        @Override
        public void println() {
            destination().println();
        }

        @Override
        public void println(boolean value) {
            destination().println(value);
        }

        @Override
        public void println(char value) {
            destination().println(value);
        }

        @Override
        public void println(int value) {
            destination().println(value);
        }

        @Override
        public void println(long value) {
            destination().println(value);
        }

        @Override
        public void println(float value) {
            destination().println(value);
        }

        @Override
        public void println(double value) {
            destination().println(value);
        }

        @Override
        public void println(char[] value) {
            destination().println(value);
        }

        @Override
        public void println(String value) {
            destination().println(value);
        }

        @Override
        public void println(Object value) {
            destination().println(value);
        }

        @Override
        public PrintStream printf(String format, Object... args) {
            destination().printf(format, args);
            return this;
        }

        @Override
        public PrintStream printf(Locale locale, String format, Object... args) {
            destination().printf(locale, format, args);
            return this;
        }

        @Override
        public PrintStream format(String format, Object... args) {
            destination().format(format, args);
            return this;
        }

        @Override
        public PrintStream format(Locale locale, String format, Object... args) {
            destination().format(locale, format, args);
            return this;
        }

        @Override
        public PrintStream append(char value) {
            destination().append(value);
            return this;
        }

        @Override
        public PrintStream append(CharSequence value) {
            destination().append(value);
            return this;
        }

        @Override
        public PrintStream append(CharSequence value, int start, int end) {
            destination().append(value, start, end);
            return this;
        }

        @Override
        public void flush() {
            destination().flush();
        }

        @Override
        public void close() {
            destination().close();
        }

        @Override
        public boolean checkError() {
            return destination().checkError();
        }
    }
}
