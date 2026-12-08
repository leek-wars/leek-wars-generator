# Image du générateur de combats Leek Wars, prête à l'emploi (LeekScript + IA JS/Python).
#
# Le fat jar `generator.jar` embarque la lib native isolate (libpolyglotisolate.so,
# linux-amd64/glibc) : d'où une base glibc (temurin), pas alpine/musl, et une image amd64 même
# construite sur une machine arm64 (Apple Silicon : émulée).
#
# Build (standalone, depuis un clone AVEC le sous-module leekscript) :
#   git submodule update --init --recursive
#   docker build -t leek-wars-generator .
# Usage (le dossier courant, en lecture seule, sur /ai) :
#   docker run --rm -v "$PWD":/ai:ro leek-wars-generator --analyze /ai/mon_ia.js
#   docker run --rm -v "$PWD":/ai:ro leek-wars-generator /ai/scenario.json

# ---- build ---------------------------------------------------------------
FROM --platform=linux/amd64 eclipse-temurin:25-jdk AS build
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl unzip \
 && rm -rf /var/lib/apt/lists/*
# Même version et même empreinte que gradle/wrapper/gradle-wrapper.properties
ARG GRADLE_VERSION=9.2.1
ARG GRADLE_SHA256=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f
RUN curl -fsSL -o /tmp/gradle.zip https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip \
 && echo "${GRADLE_SHA256}  /tmp/gradle.zip" | sha256sum -c - \
 && unzip -q /tmp/gradle.zip -d /opt \
 && ln -s /opt/gradle-${GRADLE_VERSION}/bin/gradle /usr/local/bin/gradle \
 && rm /tmp/gradle.zip
WORKDIR /src
# Image isolate (cf libs/fetch-isolate.sh) après Gradle, qui change moins souvent, et avant les
# sources, dont un changement ne la retélécharge pas (.dockerignore exclut libs/*.jar : la copie
# des sources ne l'écrase pas).
COPY libs/fetch-isolate.sh libs/isolate-image.txt libs/
RUN sh libs/fetch-isolate.sh
COPY . .
RUN gradle --no-daemon jar

# ---- runtime -------------------------------------------------------------
# Un JDK et pas un JRE : les IA LeekScript sont compilées par javac
FROM --platform=linux/amd64 eclipse-temurin:25-jdk
WORKDIR /app
# generator.jar = fat jar autonome (moteur + isolate). data/ = armes, puces, invocations et
# composants, lus depuis le dossier courant.
COPY --from=build /src/generator.jar ./generator.jar
COPY --from=build /src/data ./data
COPY LICENSE THIRD-PARTY-NOTICES.md ./
# Un utilisateur sans droits ; son dossier de cache garde les IA compilées le temps du conteneur
RUN useradd --create-home --uid 10001 leek
USER leek
# --enable-native-access : l'isolate charge une lib native (sinon warning restreint JDK 25).
ENTRYPOINT ["java", "--enable-native-access=ALL-UNNAMED", "-jar", "generator.jar"]
