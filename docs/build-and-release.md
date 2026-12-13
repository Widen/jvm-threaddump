# Build and release

## Build

Install the tools, then run the tests on Java 17 and Java 8:

```sh
mise install
./gradlew check
```

`mise.toml` installs Java 21, which runs Gradle, and Corretto 8, which it
exposes to Gradle through the `JDK8` variable. The build compiles with a Java
17 toolchain and `--release 8`, so the JARs run on Java 8 and later. `test`
runs the tests on Java 17, and `testOnJava8` runs them on Java 8. Gradle
downloads a missing JDK.

Dependencies resolve from Maven Central, so building and testing need no
credentials. The version lives in `gradle.properties`.

`./gradlew publishToMavenLocal` installs both artifacts, with their sources and
Javadoc JARs, in `~/.m2/repository`. It signs them when the signing properties
in the next section are set, and requires them for a version without
`-SNAPSHOT`.

## Release

A maintainer releases to Maven Central by hand through the
[Central Portal](https://central.sonatype.com/), under the verified `com.widen`
namespace. The upload needs four Gradle project properties: the Portal user
token as `mavenCentralUsername` and `mavenCentralPassword`, and the
ASCII-armored signing key and its passphrase as `signingInMemoryKey` and
`signingInMemoryKeyPassword`.

Widen keeps the token and the key in 1Password. drydock's `maven-central`
profile reads them for each release and passes them to Gradle, so they never
reach a file; see its
[docs](https://github.com/Widen/dam-drydock-plugin/blob/main/docs/maven-central.md).
Set it up once:

```sh
drydock profiles enable maven-central
drydock update
```

Release a version with the `release:` mise tasks, which `mise tasks` lists:

1. In a pull request, set the release version and merge it. A release version
   is `MAJOR.MINOR.PATCH`, optionally followed by a pre-release suffix of
   `-alpha`, `-beta`, or `-rc` with an optional number, such as `3.0.0-rc.1`.

   ```sh
   mise run release:version 3.0.0
   ```

2. Tag the merge commit and push the tag. `release:tag` fetches `origin`, reads
   the version on `origin/master`, and refuses a `-SNAPSHOT` version or a tag
   that `origin` already has. Then open the pull request that sets the next
   `-SNAPSHOT` version, so `master` holds a release version only briefly and
   nothing merged later joins the release.

   ```sh
   mise run release:tag
   mise run release:version 3.1.0-SNAPSHOT
   ```

3. Test the tag and upload both artifacts as one deployment. `release:publish`
   refuses uncommitted changes, checks out the tag, runs `./gradlew check`, and
   runs `maven-central-publish`, which runs `./gradlew publishToMavenCentral`
   with the four properties set. It checks out your branch again when it ends.
   Without the drydock profile, set the properties yourself, for example as
   `ORG_GRADLE_PROJECT_` environment variables; the task then runs
   `./gradlew publishToMavenCentral` directly.

   ```sh
   mise run release:publish 3.0.0
   ```

4. Open [Deployments](https://central.sonatype.com/publishing/deployments) on
   the Central Portal. When the deployment shows `VALIDATED`, select
   **Publish**. Central makes the artifacts available 10 to 30 minutes later.
   If validation fails, the deployment lists its errors. Select **Drop**, merge
   a fix, move the tag to the fixed commit with `git tag -f` and
   `git push --force origin v3.0.0`, and run `release:publish` again. Central
   has published nothing yet, so the version is still free.
