package com.cba.fep;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.ModelAttributeMethodProcessor;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Holds up, for fep-service, the claims in {@code docs/owasp-suppressions.xml} (Session 125
 * cont. 103, decision F.1 — fep-service got its OWASP gate). Spring Framework 6.2.19 is the newest
 * open-source release and these CVEs have no fix in the 6.2 line, so they are suppressed because the
 * vulnerable feature is not used. Each test checks one claim against the running application; if a
 * change starts using the feature, the test fails and names the CVE.
 *
 * <p>The same checks run in the backend ({@code SpringCveSuppressionGuardIT}) and card-service
 * ({@code SpringCveSuppressionGuardIntegrationTest}). fep-service has no controllers of its own
 * today (its HTTP side is actuator only; the work is the ISO 8583 TCP server), so the endpoint
 * checks guard the moment one is added.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "fep.tcp.port=0")
@DisplayName("Spring CVE suppressions — the suppressed features stay unused in fep-service")
class SpringCveSuppressionGuardTest {

    @Autowired ApplicationContext context;
    @Autowired RequestMappingHandlerAdapter handlerAdapter;

    private List<Map.Entry<RequestMappingInfo, HandlerMethod>> endpoints() {
        List<Map.Entry<RequestMappingInfo, HandlerMethod>> all = new ArrayList<>();
        context.getBeansOfType(RequestMappingHandlerMapping.class).values()
                .forEach(m -> all.addAll(m.getHandlerMethods().entrySet()));
        // At least Spring Boot's own /error handler: proves the real mapping is being read.
        assertThat(all).as("handler methods found").isNotEmpty();
        return all;
    }

    private List<String> beansOf(String className) {
        if (!ClassUtils.isPresent(className, null)) {
            return List.of();
        }
        return List.of(context.getBeanNamesForType(ClassUtils.resolveClassName(className, null)));
    }

    @Test
    @DisplayName("CVE-2026-59282 — no endpoint binds request parameters onto an object (no @ModelAttribute binding)")
    void noRequestDataBinding() {
        List<HandlerMethodArgumentResolver> resolvers = handlerAdapter.getArgumentResolvers();
        List<String> bound = new ArrayList<>();
        for (var e : endpoints()) {
            for (MethodParameter p : e.getValue().getMethodParameters()) {
                HandlerMethodArgumentResolver first = resolvers.stream()
                        .filter(r -> r.supportsParameter(p)).findFirst().orElse(null);
                if (first instanceof ModelAttributeMethodProcessor) {
                    bound.add(e.getValue().getShortLogMessage() + " parameter " + p.getParameterIndex()
                            + " (" + p.getParameterType().getSimpleName() + ")");
                }
            }
        }
        assertThat(bound).as("parameters Spring would bind from request property paths — use @RequestParam,"
                + " @RequestBody or @PathVariable, or revisit the CVE-2026-59282 suppression").isEmpty();
    }

    @Test
    @DisplayName("CVE-2026-47890 / CVE-2026-59313 — no Server-Sent Events, streaming responses or functional endpoints")
    void noStreamingOrFunctionalEndpoints() {
        List<String> streaming = new ArrayList<>();
        for (var e : endpoints()) {
            Class<?> returned = e.getValue().getReturnType().getParameterType();
            boolean eventStream = e.getKey().getProducesCondition().getProducibleMediaTypes().stream()
                    .anyMatch(MediaType.TEXT_EVENT_STREAM::isCompatibleWith);
            boolean publisher = ClassUtils.isPresent("org.reactivestreams.Publisher", null)
                    && ClassUtils.resolveClassName("org.reactivestreams.Publisher", null).isAssignableFrom(returned);
            if (eventStream || publisher || ResponseBodyEmitter.class.isAssignableFrom(returned)) {
                streaming.add(e.getValue().getShortLogMessage());
            }
        }
        assertThat(streaming).as("SSE / streaming endpoints (CVE-2026-47890)").isEmpty();
        assertThat(beansOf("org.springframework.web.servlet.function.RouterFunction"))
                .as("MVC functional endpoints (CVE-2026-59313)").isEmpty();
    }

    @Test
    @DisplayName("CVE-2026-47885/47889/47891/47892/47893 — servlet stack only: no reactive server, Jetty or Aalto")
    void servletStackOnly() {
        assertThat(context).isInstanceOf(ServletWebServerApplicationContext.class);
        assertThat(beansOf("org.springframework.web.reactive.DispatcherHandler")).isEmpty();
        assertThat(beansOf("org.springframework.http.server.reactive.HttpHandler")).isEmpty();
        assertThat(beansOf("org.springframework.web.reactive.function.server.RouterFunction")).isEmpty();
        assertThat(ClassUtils.isPresent("org.eclipse.jetty.server.Server", null)).as("Jetty (47889)").isFalse();
        assertThat(ClassUtils.isPresent("com.fasterxml.aalto.AsyncXMLInputFactory", null)).as("Aalto (47891)").isFalse();
    }

    @Test
    @DisplayName("CVE-2026-47884 — no XsltView")
    void noXsltView() {
        assertThat(beansOf("org.springframework.web.servlet.view.xslt.XsltViewResolver")).isEmpty();
        assertThat(beansOf("org.springframework.web.servlet.view.xslt.XsltView")).isEmpty();
    }

    @Test
    @DisplayName("CVE-2026-47888 — RSocket is not on the classpath")
    void noRSocket() {
        assertThat(ClassUtils.isPresent("io.rsocket.RSocket", null)).isFalse();
    }

    @Test
    @DisplayName("CVE-2026-41707 / 47841 / 59270 — Spring Security is not on the classpath")
    void noSpringSecurity() {
        // The Spring Security suppressions hold in backend and card-service because of a DPoP
        // rejection filter and the WebAuthn/LDAP guards there. fep-service has neither, so adding
        // Spring Security here must bring those controls with it.
        assertThat(ClassUtils.isPresent("org.springframework.security.core.Authentication", null))
                .as("Spring Security added to fep-service: add DPoPRejectionFilter (CVE-2026-41707) and the"
                        + " WebAuthn/LDAP guard first, as in backend and card-service").isFalse();
    }

    @Test
    @DisplayName("CVE-2026-47886 / CVE-2026-59283 — main code never parses a SpEL expression itself")
    void noSpelParsing() throws IOException {
        List<String> hits = new ArrayList<>();
        int files;
        try (Stream<Path> paths = Files.walk(Path.of("src/main/java"))) {
            List<Path> java = paths.filter(p -> p.toString().endsWith(".java")).toList();
            files = java.size();
            for (Path p : java) {
                String src = Files.readString(p);
                for (String marker : List.of("SpelExpressionParser", "parseExpression(",
                        "StandardEvaluationContext", "SimpleEvaluationContext")) {
                    if (src.contains(marker)) {
                        hits.add(p + ": " + marker);
                    }
                }
            }
        }
        assertThat(files).as("source files scanned").isGreaterThan(30);
        assertThat(hits).as("SpEL evaluated by our own code").isEmpty();
    }
}
