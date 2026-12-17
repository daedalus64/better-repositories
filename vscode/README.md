# Better Repositories for Java

This VS Code extension adds refactoring and navigation for Spring Data repositories annotated with `com.x2whisp.BetterRepository`. It includes an Eclipse JDT Language Server bundle that runs the same query planner as the Maven compiler extension.

## Install

Use **Extensions → … → Install from VSIX…** and select `better-repositories-1.0.2.vsix`. Install **Language Support for Java by Red Hat** if prompted. Reload the window so Java can load the new server bundle. Use a trusted workspace and Java's **Standard** mode. The **language server JVM** needs JDK 25 or newer. Tested with Red Hat Java 1.59.0.

Keep the Maven compiler configuration in your application and import the project in VS Code. This extension supplies editor features. The Maven compiler extension still produces the methods in your class files.

## Use

- Press **F2** on a mapped entity type such as `User`. Its annotated `UserRepository` is renamed with it, including Java references and the public type's file. A custom name such as `Accounts` stays as written. Use **Shift+Enter** in the rename box to preview the edits.
- Press **F2** on a mapped field such as `email`. The Java rename also updates recognized generated calls like `users.findByEmailContaining(...)` and direct string entries in the repository's `include` and `exclude` lists. This includes fields declared on parent entities and mapped superclasses.
- Type `users.` and use **Ctrl+Space** for method suggestions, or run **Better Repositories: Show Generated Methods**. Hover over a generated method to see its overloads and how each one behaves. **F12** opens the mapped property.

Repository discovery and generated call searches cover the imported Java project. The receiver must resolve to an annotated source repository. Use preview for complex expressions, property-access mappings, inherited or cross-project usages, and methods with custom overloads. Handwritten Spring query names, JPQL, database names and arbitrary strings are outside the generated API. Run a clean Maven test after a refactoring.

These features extend the Java editor. JDT's own compiler may still report unresolved generated calls because the method bodies are added during Maven compilation. The extension leaves Java diagnostics enabled.

## License

Copyright 2026 Michael Feldmeier. Licensed under the [Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0).
