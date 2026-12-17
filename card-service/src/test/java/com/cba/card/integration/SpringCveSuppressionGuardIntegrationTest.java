package com.cba.card.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.security.web.SecurityFilterChain;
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
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Holds up the claims in {@code docs/owasp-suppressions.xml}. Spring Framework 6.2.19 and Spring
 * Security 6.5.11 are the newest open-source releases, and these CVEs have no fix in either line,
 * so they are suppressed because the vulnerable feature is not used. Each test checks one of those
 * claims against the running application; if a change starts using the feature, the test fails
 * and names the CVE, and the suppression has to be reconsidered instead of silently becoming false.
 *
 * <p>The same checks run in the backend ({@code SpringCveSuppressionGuardIT}).
 */
@DisplayName("Spring CVE suppressions — the suppressed features stay unused")
class SpringCveSuppressionGuardIntegrationTest extends AbstractCardIntegrationTest {

    @Autowired ApplicationContext context;
    @Autowired RequestMappingHandlerAdapter handlerAdapter;

    private List<Map.Entry<RequestMappingInfo, HandlerMethod>> endpoints() {
        List<Map.Entry<RequestMappingInfo, HandlerMethod>> all = new ArrayList<>();
        context.getBeansOfType(RequestMappingHandlerMapping.class).values()
                .forEach(m -> all.addAll(m.getHandlerMethods().entrySet()));
        assertThat(all).as("handler methods found").hasSizeGreaterThan(30);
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
    @DisplayName("CVE-2026-47841 / CVE-2026-59270 — no WebAuthn, no embedded UnboundID LDAP server")
    void noWebAuthnOrEmbeddedLdap() {
        assertThat(ClassUtils.isPresent("com.webauthn4j.WebAuthnManager", null)).as("webauthn4j").isFalse();
        assertThat(ClassUtils.isPresent("com.unboundid.ldap.listener.InMemoryDirectoryServer", null))
                .as("UnboundID").isFalse();
        List<String> webAuthnFilters = context.getBeansOfType(SecurityFilterChain.class).values().stream()
                .flatMap(chain -> chain.getFilters().stream())
                .map(f -> f.getClass().getName())
                .filter(n -> n.toLowerCase(Locale.ROOT).contains("webauthn"))
                .toList();
        assertThat(webAuthnFilters).isEmpty();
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
        assertThat(files).as("source files scanned").isGreaterThan(50);
        assertThat(hits).as("SpEL evaluated by our own code").isEmpty();
    }
}
