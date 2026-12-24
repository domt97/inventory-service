package com.dotran.oms.inventory;

import com.dotran.oms.inventory.infrastructure.metrics.MicrometerMemberProjectionMetrics;
import com.dotran.oms.inventory.infrastructure.rest.exception.InventoryExceptionHandler;
import io.awspring.cloud.autoconfigure.sqs.SqsAutoConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two-port wiring of this service's application.yaml on real servers (random ports), which MockMvc cannot build.
 * A small web context without database, Kafka and SQS: the whole application is not started here, because it would need
 * a broker and a queue. The error handler is the service's own, so a 404 on the main port is what a caller gets.
 */
@SpringBootTest(classes = ManagementPortIT.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0")
@DisplayName("Management port (real servers)")
class ManagementPortIT {

    /** Not a @SpringBootConfiguration: the other integration tests must keep finding InventoryApplication. */
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
            FlywayAutoConfiguration.class, KafkaAutoConfiguration.class, SqsAutoConfiguration.class})
    @Import({InventoryExceptionHandler.class, MicrometerMemberProjectionMetrics.class})
    static class App {
    }

    @LocalServerPort
    private int serverPort;
    @LocalManagementPort
    private int managementPort;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private HttpResponse<String> get(int port, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("management port: health without details and the projection metrics 200; every other endpoint 404")
    void managementPort() throws Exception {
        assertThat(managementPort).isNotEqualTo(serverPort);
        HttpResponse<String> health = get(managementPort, "/actuator/health");
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).isEqualTo("{\"status\":\"UP\"}");
        for (String metric : new String[]{"applied", "skipped", "failed", "dead_lettered"}) {
            assertThat(get(managementPort, "/actuator/metrics/inventory.access.projection." + metric).statusCode())
                    .as(metric).isEqualTo(200);
        }
        for (String path : new String[]{"env", "heapdump", "beans", "loggers", "configprops"}) {
            assertThat(get(managementPort, "/actuator/" + path).statusCode()).as(path).isEqualTo(404);
        }
    }

    @Test
    @DisplayName("main port: no actuator at all")
    void mainPort() throws Exception {
        for (String path : new String[]{"/actuator", "/actuator/health", "/actuator/metrics", "/actuator/env"}) {
            assertThat(get(serverPort, path).statusCode()).as(path).isEqualTo(404);
        }
    }
}
