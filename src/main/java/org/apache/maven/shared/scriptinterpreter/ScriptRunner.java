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

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.apache.commons.io.FilenameUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs pre-/post-build hook scripts.
 *
 * @author Benjamin Bentmann
 */
public class ScriptRunner implements Closeable {

    // Registered interpreters may still replace the JVM streams during evaluation.
    private static final ReentrantReadWriteLock EVALUATIONS = new ReentrantReadWriteLock();

    private static final Logger LOG = LoggerFactory.getLogger(ScriptRunner.class);

    /**
     * The supported script interpreters, indexed by the lower-case file extension of their associated script files,
     * never <code>null</code>.
     */
    private final Map<String, ScriptInterpreter> scriptInterpreters;

    /**
     * The common set of global variables to pass into the script interpreter, never <code>null</code>.
     */
    private final Map<String, Object> globalVariables;

    /**
     * The file encoding of the hook scripts or <code>null</code> to use UTF-8.
     */
    private String encoding;

    /**
     * The script files already warned about, so that each deprecation warning is logged once per file.
     */
    private final Set<Path> warnedScripts = ConcurrentHashMap.newKeySet();

    /**
     * Whether running a BeanShell script logs the deprecation warning.
     */
    private volatile boolean beanShellWarning = true;

    /**
     * Creates a new script runner with BSH and Groovy interpreters. BeanShell is deprecated and support for it will be
     * removed in 1.12.
     */
    @SuppressWarnings("deprecation")
    public ScriptRunner() {
        scriptInterpreters = new LinkedHashMap<>();
        scriptInterpreters.put("bsh", new BeanShellScriptInterpreter());
        scriptInterpreters.put("groovy", new GroovyScriptInterpreter());
        globalVariables = new HashMap<>();
    }

    /**
     * Add new script Interpreter
     *
     * @param id The Id of interpreter
     * @param scriptInterpreter the Script Interpreter implementation
     */
    public void addScriptInterpreter(String id, ScriptInterpreter scriptInterpreter) {
        scriptInterpreters.put(id, scriptInterpreter);
    }

    /**
     * Sets a global variable for the script interpreter.
     *
     * @param name The name of the variable, must not be <code>null</code>.
     * @param value The value of the variable, may be <code>null</code>.
     */
    public void setGlobalVariable(String name, Object value) {
        this.globalVariables.put(name, value);
    }

    /**
     * Sets whether running a BeanShell script logs the deprecation warning, so that callers can let their users
     * silence it while they port their scripts. It goes away together with BeanShell support in 1.12.
     *
     * @param beanShellWarning <code>false</code> to run BeanShell scripts without the deprecation warning, the
     *            default is <code>true</code>.
     * @since 1.10
     */
    public void setBeanShellWarning(boolean beanShellWarning) {
        this.beanShellWarning = beanShellWarning;
    }

    /**
     * Sets the additional class path for the hook scripts. Note that the provided list is copied, so any later changes
     * will not affect the scripts.
     *
     * @param classPath The additional class path for the script interpreter, may be <code>null</code> or empty if only
     * the plugin realm should be used for the script evaluation. If specified, this class path will precede the
     * artifacts from the plugin class path.
     */
    public void setClassPath(List<String> classPath) {
        if (classPath != null && !classPath.isEmpty()) {
            scriptInterpreters.values().forEach(scriptInterpreter -> scriptInterpreter.setClassPath(classPath));
        }
    }

    /**
     * Sets the target bytecode version for the hook scripts, for interpreters that support bytecode-level
     * compilation.
     *
     * @param version The target bytecode version, may be <code>null</code> to use each interpreter's own default.
     */
    public void setTargetBytecode(String version) {
        if (version != null) {
            scriptInterpreters.values().forEach(scriptInterpreter -> scriptInterpreter.setTargetBytecode(version));
        }
    }

    /**
     * Sets the file encoding of the hook scripts.
     *
     * @param encoding The file encoding of the hook scripts, may be <code>null</code> or empty to use UTF-8.
     */
    public void setScriptEncoding(String encoding) {
        this.encoding = encoding != null && !encoding.isEmpty() ? encoding : null;
    }

    /**
     * Runs the specified hook script (after resolution).
     * <p>
     * The script is given the global variables <code>basedir</code>, holding the project base directory passed in
     * here, and <code>scriptdir</code>, holding the directory the script file itself lives in. The two differ when
     * <code>relativeScriptPath</code> points into a subdirectory of the project.
     *
     * @param scriptDescription The description of the script to use for logging, must not be <code>null</code>.
     * @param basedir The base directory of the project, must not be <code>null</code>.
     * @param relativeScriptPath The path to the script relative to the project base directory, may be <code>null</code>
     *            to skip the script execution and may not have extensions (resolution will search).
     * @param context The key-value storage used to share information between hook scripts, may be <code>null</code>.
     * @param logger The logger to redirect the script output to, may be <code>null</code> to use stdout/stderr.
     * @throws IOException If an I/O error occurred while reading the script file.
     * @throws ScriptException If the script did not return <code>true</code> of threw an exception.
     */
    public void run(
            final String scriptDescription,
            final File basedir,
            final String relativeScriptPath,
            final Map<String, ?> context,
            final ExecutionLogger logger)
            throws IOException, ScriptException {
        run(scriptDescription, basedir.toPath(), relativeScriptPath, context, null, logger);
    }

    /**
     * Runs the specified hook script (after resolution), with additional variables that apply to this run only.
     * <p>
     * The <code>variables</code> are merged over the global variables for this call, so a variable of the same name
     * wins over the global one. The runner itself is not modified, which makes this safe when one runner is shared by
     * concurrent runs that each need their own values. The variables <code>basedir</code>, <code>scriptdir</code> and
     * <code>context</code> always keep their documented meaning and cannot be overridden, so the precedence is: the
     * three built-in variables, then <code>variables</code>, then the global variables. The script still sees
     * <code>basedir</code> and <code>scriptdir</code> as {@link File}.
     * <p>
     * The script path is joined to the base directory even when it is absolute. Only a regular file counts as the
     * script: a directory of that name is ignored and the name is tried with each registered extension instead.
     *
     * @param scriptDescription The description of the script to use for logging, must not be <code>null</code>.
     * @param basedir The base directory of the project, must not be <code>null</code>.
     * @param relativeScriptPath The path to the script relative to the project base directory, may be <code>null</code>
     *            to skip the script execution and may not have extensions (resolution will search).
     * @param context The key-value storage used to share information between hook scripts, may be <code>null</code>.
     * @param variables Variables to expose to this script only, may be <code>null</code>.
     * @param logger The logger to redirect the script output to, may be <code>null</code> to use stdout/stderr.
     * @throws IOException If an I/O error occurred while reading the script file.
     * @throws ScriptException If the script did not return <code>true</code> of threw an exception.
     * @since 1.10
     */
    public void run(
            final String scriptDescription,
            final Path basedir,
            final String relativeScriptPath,
            final Map<String, ?> context,
            final Map<String, ?> variables,
            final ExecutionLogger logger)
            throws IOException, ScriptException {
        if (relativeScriptPath == null || relativeScriptPath.isEmpty()) {
            LOG.debug("{}: relativeScriptPath is null or empty, not executing script", scriptDescription);
            return;
        }

        // File semantics on purpose: an absolute relativeScriptPath still lands under basedir, as up to 1.9, and a
        // name that is no valid Path (such as that join on Windows) is a missing script, not an error
        final File scriptFile = resolveScript(new File(basedir.toFile(), relativeScriptPath));

        if (!scriptFile.isFile()) {
            LOG.debug(
                    "{} : no script '{}' found in directory {}",
                    scriptDescription,
                    relativeScriptPath,
                    basedir.toAbsolutePath());
            return;
        }

        executeRun(scriptDescription, basedir, scriptFile.toPath(), context, variables, logger);
    }

    /**
     * Runs the specified hook script.
     * <p>
     * As no project base directory is passed in, both the <code>basedir</code> and the <code>scriptdir</code> global
     * variables are set to the directory the script file lives in.
     *
     * @param scriptDescription The description of the script to use for logging, must not be <code>null</code>.
     * @param scriptFile The path to the script, may be <code>null</code> to skip the script execution.
     * @param context The key-value storage used to share information between hook scripts, may be <code>null</code>.
     * @param logger The logger to redirect the script output to, may be <code>null</code> to use stdout/stderr.
     * @throws IOException         If an I/O error occurred while reading the script file.
     * @throws ScriptException If the script did not return <code>true</code> of threw an exception.
     */
    public void run(
            final String scriptDescription, File scriptFile, final Map<String, ?> context, final ExecutionLogger logger)
            throws IOException, ScriptException {

        if (!scriptFile.exists()) {
            LOG.debug("{} : script file not found in directory {}", scriptDescription, scriptFile.getAbsolutePath());
            return;
        }

        Path script = scriptFile.toPath();
        executeRun(scriptDescription, script.getParent(), script, context, null, logger);
    }

    private void executeRun(
            final String scriptDescription,
            final Path basedir,
            final Path scriptFile,
            final Map<String, ?> context,
            final Map<String, ?> variables,
            final ExecutionLogger logger)
            throws IOException, ScriptException {
        ScriptInterpreter interpreter = getInterpreter(scriptFile, logger);
        if (LOG.isDebugEnabled()) {
            String name = interpreter.getClass().getName();
            name = name.substring(name.lastIndexOf('.') + 1);
            LOG.debug("Running script with {} :{}", name, scriptFile);
        }
        if (beanShellWarning && interpreter instanceof BeanShellScriptInterpreter) {
            warnOnce(
                    scriptFile,
                    "BeanShell scripts are deprecated and support for them will be removed, port " + scriptFile
                            + " to Groovy",
                    logger);
        }

        String script;
        try {
            byte[] bytes = Files.readAllBytes(scriptFile);
            if (encoding != null) {
                script = new String(bytes, encoding);
            } else {
                script = new String(bytes, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            String errorMessage = "error reading " + scriptDescription + " " + scriptFile + ", " + e.getMessage();
            throw new IOException(errorMessage, e);
        }

        Object result;
        try {
            if (logger != null) {
                logger.consumeLine("Running " + scriptDescription + ": " + scriptFile);
            }

            PrintStream out = logger != null ? logger.getPrintStream() : null;

            Map<String, Object> scriptVariables = new HashMap<>(this.globalVariables);
            if (variables != null) {
                scriptVariables.putAll(variables);
            }
            scriptVariables.put("basedir", toFile(basedir));
            scriptVariables.put("scriptdir", toFile(scriptFile.getParent()));
            scriptVariables.put("context", context);

            result = evaluate(interpreter, script, scriptVariables, out);
            if (logger != null) {
                logger.consumeLine("Finished " + scriptDescription + ": " + scriptFile);
            }
        } catch (ScriptEvaluationException e) {
            Throwable t = e.getCause() != null ? e.getCause() : e;
            if (logger != null) {
                t.printStackTrace(logger.getPrintStream());
            }
            throw e;
        }

        if (!(result == null || Boolean.parseBoolean(String.valueOf(result)))) {
            throw new ScriptReturnException("The " + scriptDescription + " returned " + result + ".", result);
        }
    }

    private Object evaluate(ScriptInterpreter interpreter, String script, Map<String, ?> variables, PrintStream out)
            throws ScriptEvaluationException {
        boolean builtIn =
                interpreter instanceof GroovyScriptInterpreter || interpreter instanceof BeanShellScriptInterpreter;
        if (!builtIn && EVALUATIONS.getReadHoldCount() != 0 && !EVALUATIONS.isWriteLockedByCurrentThread()) {
            throw new ScriptEvaluationException(
                    "A built-in script cannot start a custom interpreter during its evaluation", null);
        }
        Lock lock = builtIn ? EVALUATIONS.readLock() : EVALUATIONS.writeLock();
        lock.lock();
        try {
            return interpreter.evaluateScript(script, variables, out);
        } finally {
            lock.unlock();
        }
    }

    private static File toFile(Path path) {
        // a script given as a bare relative file name has no parent directory
        return path != null ? path.toFile() : null;
    }

    /**
     * Gets the effective path to the specified script. For convenience, we allow to specify a script path as "verify"
     * and have the plugin auto-append the file extension to search for "verify.bsh" and "verify.groovy".
     *
     * @param scriptFile The script file to resolve, may be <code>null</code>.
     * @return The effective path to the script file or <code>null</code> if the input was <code>null</code>.
     */
    private File resolveScript(File scriptFile) {
        if (scriptFile != null && !scriptFile.isFile()) {
            for (String ext : this.scriptInterpreters.keySet()) {
                File candidateFile = new File(scriptFile.getPath() + '.' + ext);
                if (candidateFile.isFile()) {
                    scriptFile = candidateFile;
                    break;
                }
            }
        }
        return scriptFile;
    }

    /**
     * Determines the script interpreter for the specified script file by looking at its file extension. In this
     * context, file extensions are considered case-insensitive. Groovy is used for any unrecognized extension; up to
     * 1.9 that was BeanShell, which is deprecated and will be removed in 1.12.
     *
     * @param scriptFile The script file for which to determine an interpreter, must not be <code>null</code>.
     * @param logger The logger that also receives the warning for an unrecognized extension, may be <code>null</code>.
     * @return The script interpreter for the file, never <code>null</code>.
     */
    private ScriptInterpreter getInterpreter(Path scriptFile, ExecutionLogger logger) {
        String ext =
                FilenameUtils.getExtension(scriptFile.getFileName().toString()).toLowerCase(Locale.ENGLISH);
        ScriptInterpreter interpreter = scriptInterpreters.get(ext);
        if (interpreter == null) {
            warnOnce(
                    scriptFile,
                    "No interpreter registered for the extension of " + scriptFile + ", running it as Groovy; up to"
                            + " maven-script-interpreter 1.9 such scripts ran as BeanShell",
                    logger);
            interpreter = scriptInterpreters.get("groovy");
        }
        return interpreter;
    }

    /**
     * Logs a warning about a script file the first time this runner sees that file, and copies it to the execution
     * logger so that it also lands in the build log of the script.
     *
     * @param scriptFile The script file the warning is about, must not be <code>null</code>.
     * @param message The warning, must not be <code>null</code>.
     * @param logger The logger that also receives the warning, may be <code>null</code>.
     */
    private void warnOnce(Path scriptFile, String message, ExecutionLogger logger) {
        if (warnedScripts.add(scriptFile.toAbsolutePath())) {
            LOG.warn(message);
            if (logger != null) {
                logger.consumeLine("[WARNING] " + message);
            }
        }
    }

    /**
     * Closes this script interpreter and releases any system resources associated with it.
     *
     * @throws IOException if an I/O error occurs.
     */
    @Override
    public void close() throws IOException {
        for (ScriptInterpreter scriptInterpreter : scriptInterpreters.values()) {
            scriptInterpreter.close();
        }
        scriptInterpreters.clear();
    }
}
