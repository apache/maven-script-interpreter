<!---
 Licensed to the Apache Software Foundation (ASF) under one or more
 contributor license agreements.  See the NOTICE file distributed with
 this work for additional information regarding copyright ownership.
 The ASF licenses this file to You under the Apache License, Version 2.0
 (the "License"); you may not use this file except in compliance with
 the License.  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0

 Unless required by applicable law or agreed to in writing, software
 distributed under the License is distributed on an "AS IS" BASIS,
 WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 See the License for the specific language governing permissions and
 limitations under the License.
-->

# Apache Maven Script Interpreter

[![Apache License, Version 2.0, January 2004](https://img.shields.io/github/license/apache/maven.svg?label=License)](https://www.apache.org/licenses/LICENSE-2.0)
[![Maven Central](https://img.shields.io/maven-central/v/org.apache.maven.shared/maven-script-interpreter.svg?label=Maven%20Central)](https://central.sonatype.com/artifact/org.apache.maven.shared/maven-script-interpreter)
[![Reproducible Builds](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/jvm-repo-rebuild/reproducible-central/master/content/org/apache/maven/shared/maven-script-interpreter/badge.json)](https://github.com/jvm-repo-rebuild/reproducible-central/blob/master/content/org/apache/maven/shared/maven-script-interpreter/README.md)
[![Verify](https://github.com/apache/maven-script-interpreter/actions/workflows/maven-verify.yml/badge.svg)](https://github.com/apache/maven-script-interpreter/actions/workflows/maven-verify.yml)

A library that runs Groovy scripts from Java code. Maven plugins use it to run
the scripts that belong to a build: the
[Maven Invoker Plugin](https://maven.apache.org/plugins/maven-invoker-plugin/)
runs the selector, pre-build and post-build scripts of each integration test
with it.

`ScriptRunner` finds a script by name, passes it variables and a shared
context, puts extra entries on its classpath and captures its output in a log
file. BeanShell scripts are deprecated since 1.10 and still run, with a warning.

- Documentation: <https://maven.apache.org/shared/maven-script-interpreter/>
- Issues: <https://github.com/apache/maven-script-interpreter/issues>
- Security reports: see [SECURITY.md](SECURITY.md); never a public issue
- Contributing: see [CONTRIBUTING.md](CONTRIBUTING.md) and [AGENTS.md](AGENTS.md)

## Use

The library needs Java 8 or later and runs scripts with Groovy 4.

```java
try (ScriptRunner scriptRunner = new ScriptRunner()) {
    scriptRunner.run("post-build script", basedir, "verify", context, new FileLogger(logFile));
}
```

This runs `verify.groovy` from `basedir`. The run fails with a `ScriptException`
when the script throws, or returns anything other than `true` or nothing.

## Build

```shell
mvn verify
```
