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
import java.util.function.Consumer;

/**
 * Installs routing streams while evaluations are active. New threads inherit their parent's capture, which expires
 * when the evaluation ends. The lock protects stream installation and scope accounting, and is released before the
 * script runs. Forwarding the PrintStream operations preserves the destination's encoding and formatting behavior.
 */
final class ScriptOutputRedirect implements AutoCloseable {

    private static final InheritableThreadLocal<ScriptOutputRedirect> CAPTURE = new InheritableThreadLocal<>();

    private static RoutingPrintStream stdout;
    private static RoutingPrintStream stderr;
    private static int active;

    private final ScriptOutputRedirect parent;
    private volatile PrintStream output;

    private ScriptOutputRedirect(ScriptOutputRedirect parent, PrintStream output) {
        this.parent = parent;
        this.output = output;
    }

    static synchronized ScriptOutputRedirect open(PrintStream output) {
        // A caller can pass the current System.out or System.err as the destination.
        if (output instanceof RoutingPrintStream) {
            output = ((RoutingPrintStream) output).destination();
        }
        if (active == 0) {
            stdout = new RoutingPrintStream(System.out);
            stderr = new RoutingPrintStream(System.err);
            System.setOut(stdout);
            System.setErr(stderr);
        }
        ScriptOutputRedirect capture = new ScriptOutputRedirect(CAPTURE.get(), output);
        CAPTURE.set(capture);
        active++;
        return capture;
    }

    @Override
    public void close() {
        synchronized (ScriptOutputRedirect.class) {
            output = null;
            if (parent == null) {
                CAPTURE.remove();
            } else {
                CAPTURE.set(parent);
            }
            active--;
            // Restore the streams even if an evaluation replaced them.
            if (active == 0) {
                System.setOut(stdout.original);
                System.setErr(stderr.original);
                stdout = null;
                stderr = null;
            } else {
                if (System.out != stdout) {
                    System.setOut(stdout);
                }
                if (System.err != stderr) {
                    System.setErr(stderr);
                }
            }
        }
    }

    private static final class RoutingPrintStream extends PrintStream {

        private final PrintStream original;
        private final ThreadLocal<Boolean> forwarding = new ThreadLocal<>();

        private RoutingPrintStream(PrintStream original) {
            super(original);
            this.original = original;
        }

        private PrintStream destination() {
            for (ScriptOutputRedirect capture = CAPTURE.get(); capture != null; capture = capture.parent) {
                PrintStream output = capture.output;
                if (output != null) {
                    return output;
                }
            }
            return original;
        }

        private void forward(Consumer<PrintStream> operation) {
            if (Boolean.TRUE.equals(forwarding.get())) {
                // A destination can wrap this stream and forward back to it.
                operation.accept(original);
                return;
            }
            forwarding.set(Boolean.TRUE);
            try {
                operation.accept(destination());
            } finally {
                forwarding.remove();
            }
        }

        @Override
        public void write(int value) {
            forward(stream -> stream.write(value));
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            forward(stream -> stream.write(bytes, offset, length));
        }

        @Override
        public void print(boolean value) {
            forward(stream -> stream.print(value));
        }

        @Override
        public void print(char value) {
            forward(stream -> stream.print(value));
        }

        @Override
        public void print(int value) {
            forward(stream -> stream.print(value));
        }

        @Override
        public void print(long value) {
            forward(stream -> stream.print(value));
        }

        @Override
        public void print(float value) {
            forward(stream -> stream.print(value));
        }

        @Override
        public void print(double value) {
            forward(stream -> stream.print(value));
        }

        @Override
        public void print(char[] value) {
            forward(stream -> stream.print(value));
        }

        @Override
        public void print(String value) {
            forward(stream -> stream.print(value));
        }

        @Override
        public void print(Object value) {
            forward(stream -> stream.print(value));
        }

        @Override
        public void println() {
            forward(PrintStream::println);
        }

        @Override
        public void println(boolean value) {
            forward(stream -> stream.println(value));
        }

        @Override
        public void println(char value) {
            forward(stream -> stream.println(value));
        }

        @Override
        public void println(int value) {
            forward(stream -> stream.println(value));
        }

        @Override
        public void println(long value) {
            forward(stream -> stream.println(value));
        }

        @Override
        public void println(float value) {
            forward(stream -> stream.println(value));
        }

        @Override
        public void println(double value) {
            forward(stream -> stream.println(value));
        }

        @Override
        public void println(char[] value) {
            forward(stream -> stream.println(value));
        }

        @Override
        public void println(String value) {
            forward(stream -> stream.println(value));
        }

        @Override
        public void println(Object value) {
            forward(stream -> stream.println(value));
        }

        @Override
        public PrintStream printf(String format, Object... args) {
            forward(stream -> stream.printf(format, args));
            return this;
        }

        @Override
        public PrintStream printf(Locale locale, String format, Object... args) {
            forward(stream -> stream.printf(locale, format, args));
            return this;
        }

        @Override
        public PrintStream format(String format, Object... args) {
            forward(stream -> stream.format(format, args));
            return this;
        }

        @Override
        public PrintStream format(Locale locale, String format, Object... args) {
            forward(stream -> stream.format(locale, format, args));
            return this;
        }

        @Override
        public PrintStream append(char value) {
            forward(stream -> stream.append(value));
            return this;
        }

        @Override
        public PrintStream append(CharSequence value) {
            forward(stream -> stream.append(value));
            return this;
        }

        @Override
        public PrintStream append(CharSequence value, int start, int end) {
            forward(stream -> stream.append(value, start, end));
            return this;
        }

        @Override
        public void flush() {
            forward(PrintStream::flush);
        }

        @Override
        public void close() {
            forward(PrintStream::close);
        }

        @Override
        public boolean checkError() {
            if (Boolean.TRUE.equals(forwarding.get())) {
                return original.checkError();
            }
            forwarding.set(Boolean.TRUE);
            try {
                return destination().checkError();
            } finally {
                forwarding.remove();
            }
        }
    }
}
