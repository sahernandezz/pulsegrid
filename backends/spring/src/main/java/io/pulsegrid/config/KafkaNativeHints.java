package io.pulsegrid.config;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;

import java.util.List;

/**
 * GraalVM native reflection hints for the kafka-clients <b>runtime-discovered</b> classes.
 *
 * <p>kafka-clients 4.x defines several config defaults as <i>class-name strings</i> and
 * resolves them with {@code Class.forName} when {@code ProducerConfig}/{@code ConsumerConfig}
 * initialize — e.g. {@code sasl.oauthbearer.jwt.validator.class} defaults to
 * {@code DefaultJwtValidator} even on PLAINTEXT listeners. On the JVM this is invisible;
 * on native the classes are unreachable, get dropped from the image, and the very first
 * client construction dies with {@code ClassNotFoundException} inside a static initializer
 * (observed as queue-mode ingestion failing 100% while http mode worked). Serializers,
 * partition assignors and the JMX metrics reporter are likewise instantiated reflectively
 * via {@code getConfiguredInstance(s)}.
 *
 * <p>Shared source set: the Virtual-Threads variant (spring-kafka) and the WebFlux variant
 * (reactor-kafka) both sit on kafka-clients, so both native images need the same surface.
 * Types are referenced by name so this class has no compile-time dependency on the driver.
 */
@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(KafkaNativeHints.Registrar.class)
public class KafkaNativeHints {

    static final class Registrar implements RuntimeHintsRegistrar {

        private static final List<String> TYPES = List.of(
                // CLASS-type config defaults resolved via Class.forName in static init
                "org.apache.kafka.common.security.oauthbearer.DefaultJwtRetriever",
                "org.apache.kafka.common.security.oauthbearer.DefaultJwtValidator",
                // reflectively instantiated by getConfiguredInstance(s)
                "org.apache.kafka.common.serialization.StringSerializer",
                "org.apache.kafka.common.serialization.StringDeserializer",
                "org.apache.kafka.clients.consumer.RangeAssignor",
                "org.apache.kafka.clients.consumer.CooperativeStickyAssignor",
                "org.apache.kafka.common.metrics.JmxReporter"
        );

        @Override
        public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
            for (String type : TYPES) {
                hints.reflection().registerType(TypeReference.of(type),
                        MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS,
                        MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                        MemberCategory.INVOKE_PUBLIC_METHODS);
            }
        }
    }
}
