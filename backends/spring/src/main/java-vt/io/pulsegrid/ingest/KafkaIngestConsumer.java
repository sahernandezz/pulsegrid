package io.pulsegrid.ingest;

import tools.jackson.databind.ObjectMapper;
import io.pulsegrid.persist.EventStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Kafka consumer for the queue ingestion path. Deserializes the message and persists
 * through the same {@link EventStore} the HTTP path uses — same domain logic, different
 * entry path.
 *
 * <p>Always a bean (no {@code @ConditionalOnProperty}) so it survives native AOT. The
 * http/queue switch is deferred to runtime <b>without SpEL</b>: the listener is declared
 * {@code autoStartup = "false"} and started programmatically from the registry when
 * {@code INGEST_MODE=queue}. (A SpEL {@code autoStartup} expression dies on GraalVM with
 * {@code MissingReflectionRegistrationError} — SpEL invokes {@code String.equalsIgnoreCase}
 * reflectively, which the native image does not register.) In http mode the bean exists
 * but the container never starts — no broker contact. One binary, both modes.
 */
@Component
public class KafkaIngestConsumer implements ApplicationRunner {

    static final String LISTENER_ID = "pulsegridIngest";

    private final EventStore store;
    private final ObjectMapper mapper;
    private final KafkaListenerEndpointRegistry registry;
    private final boolean queueMode;

    public KafkaIngestConsumer(EventStore store,
                               ObjectMapper mapper,
                               KafkaListenerEndpointRegistry registry,
                               @Value("${pulsegrid.ingest-mode:http}") String ingestMode) {
        this.store = store;
        this.mapper = mapper;
        this.registry = registry;
        this.queueMode = "queue".equalsIgnoreCase(ingestMode);
    }

    @Override
    public void run(ApplicationArguments args) {
        if (queueMode) {
            registry.getListenerContainer(LISTENER_ID).start();
        }
    }

    @KafkaListener(id = LISTENER_ID,
            topics = "${pulsegrid.kafka.topic:metric-events}",
            groupId = "pulsegrid-spring-vt",
            autoStartup = "false")
    public void onMessage(String payload) throws Exception {
        QueueMessage msg = mapper.readValue(payload, QueueMessage.class);
        store.persistWithId(UUID.fromString(msg.id()), msg.event());
    }
}
