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

# Agent guide for maven-script-interpreter

This file is read by automated agents (security scanners, code
analyzers, AI assistants) operating on this repository.

## Security

Security model: [SECURITY.md](./SECURITY.md)

Agents that scan this repository should consult `SECURITY.md` and the
threat model it links before reporting issues.

## Compatibility

This library runs inside the JVM of its caller, usually a Maven plugin:

- The bytecode floor is Java 8. Groovy stays on 4.x, because Groovy 5 needs
  Java 11, and SLF4J stays on 1.7.x. Dependabot ignores the newer lines.
- The public types are API for callers such as the Maven Invoker Plugin, which
  runs its scripts through `ScriptRunner`. Add an overload instead of changing
  the signature or the behavior of an existing `run(...)` method.
- BeanShell support is deprecated since 1.10. Do not add BeanShell features;
  the removal is tracked in [apache/maven#13207](https://github.com/apache/maven/issues/13207).
- Built-in interpreters capture output from the evaluation thread and its new
  child threads while the evaluation is active. BeanShell evaluations serialize
  with each other because BeanShell has static state.
- Evaluate registered custom interpreters through ScriptRunner. It gives them
  exclusive access during evaluation for compatibility with implementations that
  temporarily replace the JVM streams. Prefer writing to the supplied stream.

## Coding

Use test-first programming. Before fixing a bug or implementing a feature,
write a test that exposes the bug and verify the test fails.

Before submitting a PR, run `mvn spotless:apply` to format the files, then
`mvn verify`. Run Spotless with JDK 17 or 21.

### Integration tests

This module has no integration tests and no `run-its` profile. Cover behavior
with unit tests; the scripts they run are in `src/test/resources`.
