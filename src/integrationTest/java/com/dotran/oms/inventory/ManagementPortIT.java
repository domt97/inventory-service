package com.dotran.oms.inventory;

import com.dotran.oms.inventory.infrastructure.metrics.MicrometerAvailabilityMetrics;
import com.dotran.oms.inventory.infrastructure.metrics.MicrometerStockAccessMetrics;
import com.dotran.oms.inventory.infrastructure.security.SecurityConfig;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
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
 * a broker and a queue. The error handler is the service's own, and so is the security configuration: Spring Boot applies its chains to the management port as well.
 */
@SpringBootTest(classes = ManagementPortIT.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"management.server.port=0", "oms.security.issuer-uri=http://idp.invalid/realms/oms",
                "oms.security.jwk-set-uri=http://idp.invalid/realms/oms/certs"})
@DisplayName("Management port (real servers)")
class ManagementPortIT {

    /** Not a @SpringBootConfiguration: the other integration tests must keep finding InventoryApplication. */
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
            FlywayAutoConfiguration.class, KafkaAutoConfiguration.class, SqsAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class})
    @Import({InventoryExceptionHandler.class, MicrometerMemberProjectionMetrics.class, MicrometerStockAccessMetrics.class,
            MicrometerAvailabilityMetrics.class,
            SecurityConfig.class})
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
    @DisplayName("management port: health without details and our metrics 200; the security chain runs here too, so everything else is 401")
    void managementPort() throws Exception {
        assertThat(managementPort).isNotEqualTo(serverPort);
        HttpResponse<String> health = get(managementPort, "/actuator/health");
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).isEqualTo("{\"status\":\"UP\"}");
        for (String metric : new String[]{"applied", "skipped", "failed", "dead_lettered"}) {
            assertThat(get(managementPort, "/actuator/metrics/inventory.access.projection." + metric).statusCode())
                    .as(metric).isEqualTo(200);
        }
        for (String metric : new String[]{"inventory.access.denied", "inventory.security.denied", "inventory.availability.refused", "security.jwks.fetch.failures"}) {
            assertThat(get(managementPort, "/actuator/metrics/" + metric).statusCode()).as(metric).isEqualTo(200);
        }
        for (String path : new String[]{"/actuator/env", "/actuator/heapdump", "/actuator/beans", "/actuator/loggers",
                "/actuator/configprops", "/nope"}) {
            assertThat(get(managementPort, path).statusCode()).as(path).isEqualTo(401);
        }
    }

    @Test
    @DisplayName("main port: no actuator, 401 like every other unknown path")
    void mainPort() throws Exception {
        for (String path : new String[]{"/actuator", "/actuator/health", "/actuator/metrics", "/actuator/env"}) {
            assertThat(get(serverPort, path).statusCode()).as(path).isEqualTo(401);
        }
    }
}
