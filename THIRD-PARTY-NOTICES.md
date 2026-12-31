# Third-party notices

The Leek Wars generator itself is under the [MIT License](LICENSE). `generator.jar` and the
Docker image also contain the following third-party software, under their own licenses.

| Component | Version | License | Where |
|---|---|---|---|
| [LeekScript](https://github.com/leek-wars/leekscript) | master | MIT | jar |
| [GraalVM Polyglot API, Truffle, GraalVM SDK](https://github.com/oracle/graal) (`polyglot`, `truffle-api`, `collections`, `jniutils`, `nativebridge`, `nativeimage`, `word`) | 25.6.5.1 | [UPL-1.0](https://oss.oracle.com/licenses/upl/) | jar |
| [Leek Wars GraalVM isolate](https://github.com/leek-wars/leek-wars-graal-isolate) (`libpolyglotisolate.so`): native image of GraalJS, GraalPy and Truffle, built from [oracle/graal](https://github.com/oracle/graal), [oracle/graaljs](https://github.com/oracle/graaljs) and [oracle/graalpython](https://github.com/oracle/graalpython) | 25.6.5.1 (`libs/isolate-image.txt`) | UPL-1.0; the Substrate VM runtime compiled into the image: [GPL-2.0 with Classpath Exception](https://openjdk.org/legal/gplv2+ce.html); see that repository for the full list | jar |
| Python standard library (in GraalPy) | 3.13 | [PSF-2.0](https://docs.python.org/3/license.html) | jar |
| [ICU](https://github.com/unicode-org/icu) (in GraalJS) | | [Unicode-3.0](https://www.unicode.org/license.txt) | jar |
| Compression libraries of GraalPy: [bzip2](https://sourceware.org/bzip2/), [XZ Utils](https://tukaani.org/xz/), [zlib](https://zlib.net/) | | bzip2 license, 0BSD, Zlib | jar |
| [TypeScript](https://github.com/microsoft/TypeScript) compiler (`typescript.js.gz`) | 5.8 | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | jar |
| [Jackson](https://github.com/FasterXML/jackson) (`jackson-core`, `jackson-databind` 3.1.10, `jackson-annotations` 2.21) | 3.1.10 / 2.21 | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | jar |
| [FastDoubleParser](https://github.com/wrandelshofer/FastDoubleParser) (shaded in `jackson-core`) | | MIT | jar |
| [Eclipse Temurin](https://adoptium.net/) JDK 25 | 25 | [GPL-2.0 with Classpath Exception](https://openjdk.org/legal/gplv2+ce.html) | Docker image |
| [Ubuntu](https://ubuntu.com/) base system of the `eclipse-temurin` image | | various, see `/usr/share/doc/*/copyright` in the image | Docker image |

## Jackson

```
# Jackson JSON processor

Jackson is a high-performance, Free/Open Source JSON processing library.
It was originally written by Tatu Saloranta (tatu.saloranta@iki.fi), and has
been in development since 2007.
It is currently developed by a community of developers.

## Copyright

Copyright 2007-, Tatu Saloranta (tatu.saloranta@iki.fi)

## Licensing

Jackson 3.x core and extension components are licensed under Apache License 2.0
To find the details that apply to this artifact see the accompanying LICENSE file.

## FastDoubleParser

jackson-core bundles a shaded copy of FastDoubleParser <https://github.com/wrandelshofer/FastDoubleParser>.
That code is available under an MIT license <https://github.com/wrandelshofer/FastDoubleParser/blob/main/LICENSE>
under the following copyright.

Copyright © 2023 Werner Randelshofer, Switzerland. MIT License.
```

## TypeScript

```
Copyright (c) Microsoft Corporation. All rights reserved.
Licensed under the Apache License, Version 2.0 (the "License"); you may not use
this file except in compliance with the License. You may obtain a copy of the
License at http://www.apache.org/licenses/LICENSE-2.0
```

## Source of the GPL-2.0 components

The Substrate VM runtime in the isolate is built from [oracle/graal](https://github.com/oracle/graal)
at the tag given by the isolate release; the build recipe is in
[leek-wars-graal-isolate](https://github.com/leek-wars/leek-wars-graal-isolate). The Temurin JDK
sources are at [adoptium/jdk](https://github.com/adoptium/jdk).
