package com.dotran.oms.inventory.infrastructure.security;

import com.dotran.oms.core.security.OmsSecurityProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * The committed security settings (application.yaml), checked in {@code ./gradlew test} because the integration job is
 * not a required check: a typo here could open a store's stock. /v1 ENFORCE with one
 * anonymous read; /internal ENFORCE.
 */
@DisplayName("oms.security in application.yaml")
class SecurityConfigPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer());

    private OmsSecurityProperties bind(String... extra) {
        OmsSecurityProperties[] props = new OmsSecurityProperties[1];
        runner.withPropertyValues(extra).run(context -> props[0] =
                Binder.get(context.getEnvironment()).bind("oms.security", OmsSecurityProperties.class).get());
        return props[0];
    }

    @Test
    @DisplayName("v1 and internal ENFORCE; exactly the storefront's read is anonymous (as in oms-gateway); no public docs; valid")
    void committedSettings() {
        OmsSecurityProperties p = bind("OMS_SECURITY_ISSUER_URI=http://idp/realms/oms",
                "OMS_SECURITY_JWK_SET_URI=http://idp/realms/oms/certs");

        assertThat(p.getV1Mode()).isEqualTo(OmsSecurityProperties.V1Mode.ENFORCE);
        assertThat(p.getInternalMode()).isEqualTo(OmsSecurityProperties.InternalMode.ENFORCE);
        assertThat(p.getAnonymousPaths()).containsExactly("GET /v1/inventory/inventories/products/*");
        assertThat(p.getAuthenticatedPaths()).isEmpty();
        assertThat(p.getRolePaths()).isEmpty();
        assertThat(p.getOtherPermitPaths()).isEmpty();
        assertThat(p.isPublicDocs()).isFalse();
        assertThat(p.getIssuerUri()).isEqualTo("http://idp/realms/oms");
        p.validate();
    }

    @Test
    @DisplayName("localdev: the local Keycloak and public API docs")
    void localdev() {
        OmsSecurityProperties p = bind("spring.profiles.active=localdev");

        assertThat(p.getIssuerUri()).isEqualTo("http://localhost:8180/realms/oms");
        assertThat(p.getJwkSetUri()).isEqualTo("http://localhost:8180/realms/oms/protocol/openid-connect/certs");
        assertThat(p.isPublicDocs()).isTrue();
        assertThat(p.getV1Mode()).isEqualTo(OmsSecurityProperties.V1Mode.ENFORCE);
        p.validate();
    }

    @Test
    @DisplayName("who may call /internal: ops")
    void internalClients() {
        runner.run(context -> assertThat(Binder.get(context.getEnvironment()).bind("app.security",
                SecurityConfig.InternalAccess.class).get().getInternalClients()).containsExactly("ops"));
    }

    @Test
    @DisplayName("the emergency switch: the environment variable OMS_SECURITY_INTERNALMODE turns the check off")
    void emergencySwitch() {
        runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                new SystemEnvironmentPropertySource("test-" + StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        Map.of("OMS_SECURITY_INTERNALMODE", "OPEN")))).run(context -> assertThat(
                Binder.get(context.getEnvironment()).bind("oms.security.internal-mode",
                        OmsSecurityProperties.InternalMode.class).get()).isEqualTo(OmsSecurityProperties.InternalMode.OPEN));
    }

    @Test
    @DisplayName("no client, or a blank one, stops the startup")
    void clientListRequired() {
        for (List<String> clients : List.of(List.<String>of(), List.of("ops", " "))) {
            assertThatIllegalStateException().isThrownBy(() -> new InternalClientRule(clients))
                    .withMessageContaining("app.security.internal-clients");
        }
    }
}
