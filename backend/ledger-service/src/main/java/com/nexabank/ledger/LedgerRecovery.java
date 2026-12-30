package com.nexabank.ledger;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ledger.enabled", havingValue = "true")
class LedgerRecovery {
    private static final Logger log = LoggerFactory.getLogger(LedgerRecovery.class);
    static final String DLT = "nexabank.ledger.transfers.completed.dlt";

    @Bean NewTopic ledgerDeadLetters() {
        return new NewTopic(DLT, 3, (short) 1);
    }

    @Bean DefaultErrorHandler ledgerErrorHandler(KafkaTemplate<String, String> kafka) {
        var backoff = new ExponentialBackOff(1000, 2);
        backoff.setMaxAttempts(3);
        var handler = new DefaultErrorHandler((record, failure) -> quarantine(kafka, record, failure), backoff);
        handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class,
                DataIntegrityViolationException.class);
        handler.setResetStateOnExceptionChange(false);
        handler.setRetryListeners((record, failure, attempt) ->
                log.warn("Ledger delivery failed partition={} offset={} attempt={}",
                        record.partition(), record.offset(), attempt));
        return handler;
    }

    // Only acknowledge recovery after the broker confirms persistence. Keep raw exception text out of headers.
    static void quarantine(KafkaTemplate<String, String> kafka, ConsumerRecord<?, ?> record, Exception failure) {
        var letter = new ProducerRecord<>(DLT, record.partition(), (String) record.key(), (String) record.value());
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        var headers = letter.headers();
        headers.add("source-topic", record.topic().getBytes(StandardCharsets.UTF_8));
        headers.add("source-partition", Integer.toString(record.partition()).getBytes(StandardCharsets.UTF_8));
        headers.add("source-offset", Long.toString(record.offset()).getBytes(StandardCharsets.UTF_8));
        headers.add("failure-class", cause.getClass().getName().getBytes(StandardCharsets.UTF_8));
        try {
            kafka.send(letter).get(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Ledger DLT publish interrupted", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Ledger DLT publish unconfirmed", e);
        }
        log.error("Ledger record quarantined partition={} offset={} cause={}",
                record.partition(), record.offset(), cause.getClass().getSimpleName());
    }
}
