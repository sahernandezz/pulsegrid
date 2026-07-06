# Known risks & how they are handled

## R1 — Spring WebFlux + GraalVM native (the highest-risk variant)

Native compilation of a reactive Spring/WebFlux app is the hardest build in the matrix.
Reactor's heavy use of reflection and the AOT processing of reactive pipelines can require
extra hints that are not always inferred:

- `@RegisterReflectionForBinding` for DTOs (de)serialized reactively,
- a `RuntimeHintsRegistrar` for reflection / resources / proxies,
- occasionally `--initialize-at-build-time` / `--initialize-at-run-time` tuning.

**Mitigations already applied** (see `backends/spring/pom.xml`, the `native` profile):
`--no-fallback`, `-H:+ReportExceptionStackTraces`, and the GraalVM
`add-reachability-metadata` goal so published reachability metadata is picked up.

**What actually happened (measured).** The native image **builds fine**. Two runtime issues
surfaced, only one fatal:

1. **AOT is profile-sensitive** — building with the default profile left the `webflux` config
   out, so it failed at startup with *"Failed to determine a suitable R2DBC Connection URL"*.
   **Fixed** by processing AOT with the active profile
   (`<profiles>${pulsegrid.activeProfile}</profiles>` on the `process-aot` execution). It now
   **starts** (health 200).
2. **R2DBC inserts failed at runtime (HTTP 500)** on the native image — a reflection/codec
   gap in the `r2dbc-postgresql` native path not covered by the published reachability
   metadata. The read path the load test exercises binds no parameters, so it worked; every
   INSERT/UPSERT binds a value per column and hit the gap.
   **Fix applied:** a dedicated `RuntimeHintsRegistrar`
   ([`R2dbcNativeHints`](../../backends/spring/src/main/java-webflux/io/pulsegrid/config/R2dbcNativeHints.java))
   registers reflection for the bound JDK types (`UUID`, `OffsetDateTime`, `Instant`,
   numerics, `String`) and the `r2dbc-postgresql` scalar codec classes, closing the
   bind/encode surface.

**Status: RESOLVED and measured (2026-07-06 re-run, 150 VUs).** `spring-webflux-native` now
passes the full benchmark with **0% errors** in both modes (~8.3k req/s http, ~12.8k queue at
2 CPU / 1 GB) and joins the scaling sweep — where it notably **survives the 1 CPU / 512 MB
envelope where its own JVM twin fails ingestion** (~88% errors under memory pressure;
native's smaller footprint is the difference). The honest finding
evolved from "WebFlux native is broken" to *"it needed R2DBC scalar bind/encode hints the
published metadata lacks."* (Full analysis in [FINDINGS.md](FINDINGS.md).)

## R1b — Spring native queue mode (single binary, both ingest modes)

Spring AOT evaluates `@Conditional` at **build** time. The queue beans (`EventPublisher`,
the Kafka consumer, `KafkaSupportConfig`/`KafkaConfig`) were gated by
`@ConditionalOnProperty(pulsegrid.ingest-mode=queue)`, so an http-built native image pruned
them and the binary could never serve queue mode — whereas Quarkus switches at runtime from
one binary.

**Fix applied:** the conditions were removed; the beans are now always present (and lazy — no
broker connection until used), and the http/queue decision is deferred to **runtime**:

- the producer is only invoked by the controller in queue mode,
- the VT consumer's listener is declared `autoStartup = "false"` and started
  programmatically from the `KafkaListenerEndpointRegistry` when `INGEST_MODE=queue`,
- the WebFlux consumer subscribes the receiver only in queue mode (mirrors how Quarkus gates
  its consumer on `StartupEvent`).

Getting there surfaced **two more native traps**, both fixed and worth knowing:

1. **SpEL dies on native.** The first runtime gate used a SpEL `autoStartup` expression
   (`#{'${pulsegrid.ingest-mode}'.equalsIgnoreCase('queue')}`). SpEL invokes
   `String.equalsIgnoreCase` **reflectively**, which the native image does not register →
   `MissingReflectionRegistrationError` at bean creation, killing the context in *both*
   modes. Replaced with the registry-based programmatic start (no SpEL anywhere).
2. **kafka-clients 4.x config defaults are `Class.forName` landmines.**
   `ProducerConfig`/`ConsumerConfig` static initializers define OAuth defaults as
   class-name strings (`sasl.oauthbearer.jwt.validator.class` →
   `DefaultJwtValidator`) and resolve them with `Class.forName` — even on PLAINTEXT.
   On native the classes were unreachable → `ClassNotFoundException` inside a static
   initializer → 100% ingestion errors (deceptively, `/health` still flickered 200 because
   Tomcat is up before the runner crashes). Fixed by
   [`KafkaNativeHints`](../../backends/spring/src/main/java/io/pulsegrid/config/KafkaNativeHints.java)
   registering the reflective surface of the client (OAuth defaults, serializers, partition
   assignors, `JmxReporter`) for **both** Spring variants.

**Status: RESOLVED and measured (2026-07-06 re-run, 150 VUs).** One binary serves both modes
on JVM and native: `spring-vt-native` queue ~15.2k req/s · 0% errors; `spring-webflux-native`
queue ~12.8k req/s · 0% errors (2 CPU / 1 GB). **All 16 profiles in the matrix are now
supported.**

## R2 — Native builds in general

Native images can fail or misbehave at runtime (not just build time) due to reflection,
dynamic proxies, resource loading, or build-time class initialization. Same posture: the
runner's health-check gate catches a variant that builds but never serves `200`, and marks
it unsupported with the reason rather than reporting empty/zero metrics.

## R3 — Quarkus native toolchain

Quarkus native is generally robust (it is AOT-first by design), but the build needs
GraalVM/**Mandrel** matching the JDK. The provided `Dockerfile.native` uses a GraalVM
community image; for production-grade Quarkus native, Mandrel is the recommended builder
(`-Dquarkus.native.builder-image=mandrel`). Both reactive and imperative variants are
expected to build; if a toolchain mismatch breaks one, it is marked unsupported like any other.

## R4 — Image tags / toolchain drift

The Dockerfiles pin base images (`eclipse-temurin:25-*`, `ghcr.io/graalvm/native-image-community:25`,
`maven:3.9.9-eclipse-temurin-21`). If a tag is not published for the exact JDK in use, swap
the one line and rebuild — the architecture does not depend on a specific tag. Noted inline
in each Dockerfile.

## R5 — Measurement validity

The single biggest risk to credibility is unequal conditions. Guarded by: identical
`&res_limits` for every variant, container-aware JVM heap, warm-up discarded, ≥3 runs,
one-variant-at-a-time, and `docker stats` verification of the limits during the run. See
[../METHODOLOGY.md](../METHODOLOGY.md).
