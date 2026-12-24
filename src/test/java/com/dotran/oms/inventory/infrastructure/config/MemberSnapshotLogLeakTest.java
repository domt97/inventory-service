package com.dotran.oms.inventory.infrastructure.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.dotran.oms.inventory.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.inventory.application.usecase.access.ApplyMemberSnapshotUseCase;
import com.dotran.oms.inventory.domain.exception.MemberSnapshotMismatchException;
import com.dotran.oms.inventory.infrastructure.message.MerchantMemberChangedConsumer;
import com.dotran.oms.inventory.infrastructure.message.OutboxPayloadDecoder;
import com.dotran.oms.inventory.support.TestMdc;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.SendResult;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * No log line of any logger, and nothing the listener container would log, may contain a member's user id. Parse, shape
 * and mismatch failures go through the real consumer and the real error handler, also when the dead-letter publish fails.
 * The constraint error, whose text comes from Postgres, is checked in MemberProjectionSqlIT.
 */
@DisplayName("MerchantMemberChanged failures never print the user id")
class MemberSnapshotLogLeakTest {

    private static final String USER = "kc-secret-subject";
    private static final String MEMBER = "00000000-0000-0000-0000-0000000aa001";

    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final ApplyMemberSnapshotUseCase useCase = mock(ApplyMemberSnapshotUseCase.class);
    private final MemberProjectionMetrics metrics = mock(MemberProjectionMetrics.class);
    private final MerchantMemberChangedConsumer consumer = new MerchantMemberChangedConsumer(
            new OutboxPayloadDecoder(new ObjectMapper()), useCase, metrics, TestMdc.propagation());

    @BeforeEach
    void attach() {
        when(useCase.apply(any())).thenThrow(new MemberSnapshotMismatchException());
        logs.start();
        root.addAppender(logs);
    }

    @AfterEach
    void detach() {
        root.detachAppender(logs);
    }

    private static String snapshot(String role) {
        return "{\"eventId\":\"00000000-0000-0000-0000-0000000ee001\",\"eventType\":\"MerchantMemberChanged\","
                + "\"merchantId\":\"00000000-0000-0000-0000-00000000a001\",\"memberId\":\"" + MEMBER + "\","
                + "\"userId\":\"" + USER + "\",\"role\":\"" + role + "\",\"allStores\":false,\"storeIds\":[],"
                + "\"status\":\"ACTIVE\",\"version\":1}";
    }

    private static Map<String, String> poison() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("malformed", "{\"userId\":\"" + USER + "\",}");
        values.put("unquoted token", "{\"userId\":" + USER + "}");
        values.put("malformed inside the JSON string", "\"{\\\"userId\\\":" + USER + "}\"");
        values.put("bad shape", snapshot(USER));
        values.put("mismatch", snapshot("STAFF"));
        return values;
    }

    private static String stackTrace(Throwable e) {
        StringWriter out = new StringWriter();
        e.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    /** Fails the record in the real consumer, gives it to the real handler; returns what the handler throws, if anything. */
    private Throwable failAndHandle(String name, String value, KafkaOperations<?, ?> template) {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("MerchantMemberChanged", 0, 5L, MEMBER, value);
        Throwable failure = catchThrowable(() -> consumer.consume(record));
        assertThat(failure).as(name).isNotNull().hasNoCause();
        assertThat(stackTrace(failure)).as(name).doesNotContain(USER);

        DefaultErrorHandler handler = new KafkaErrorHandlingConfig().kafkaErrorHandler(template, TestMdc.propagation(),
                metrics);
        return catchThrowable(() -> handler.handleRemaining(
                new ListenerExecutionFailedException("Listener failed", failure), List.of(record),
                mock(Consumer.class), mock(MessageListenerContainer.class)));
    }

    private void assertNoUserIdLogged(String name) {
        assertThat(logs.list).as(name).isNotEmpty().allSatisfy(line -> {
            assertThat(line.getFormattedMessage()).doesNotContain(USER);
            assertThat(line.getMDCPropertyMap().values()).noneMatch(v -> v.contains(USER));
            if (line.getThrowableProxy() != null) {
                assertThat(ThrowableProxyUtil.asString(line.getThrowableProxy())).doesNotContain(USER);
            }
        });
    }

    @Test
    @DisplayName("sent to the DLT: no line contains it")
    void deadLettered() {
        poison().forEach((name, value) -> {
            logs.list.clear();
            @SuppressWarnings("unchecked")
            KafkaOperations<Object, Object> template = mock(KafkaOperations.class);
            when(template.send(any(ProducerRecord.class)))
                    .thenReturn(CompletableFuture.completedFuture(new SendResult<>(null, null)));

            assertThat(failAndHandle(name, value, template)).as(name).isNull();
            assertNoUserIdLogged(name);
        });
    }

    @Test
    @DisplayName("the DLT publish fails: no line and no part of the exception the container would log contains it")
    void deadLetterPublishFails() {
        poison().forEach((name, value) -> {
            logs.list.clear();
            @SuppressWarnings("unchecked")
            KafkaOperations<Object, Object> template = mock(KafkaOperations.class);
            when(template.send(any(ProducerRecord.class))).thenAnswer(inv -> {
                // What KafkaTemplate does on a failed send: its listener logs, then the future fails.
                ProducerRecord<Object, Object> out = inv.getArgument(0);
                assertThat(String.valueOf(out.value())).as("the dead letter itself holds it").contains(USER);
                RuntimeException down = new RuntimeException("broker down");
                new KafkaErrorHandlingConfig().kafkaProducerListener().onError(out, null, down);
                return CompletableFuture.failedFuture(down);
            });

            Throwable thrown = failAndHandle(name, value, template);

            assertThat(thrown).as(name).isNotNull();
            assertThat(stackTrace(thrown)).as(name).doesNotContain(USER);
            assertNoUserIdLogged(name);
            assertThat(logs.list).as("the producer listener's own line").anyMatch(line ->
                    line.getLoggerName().endsWith("LoggingProducerListener"));
        });
    }
}
