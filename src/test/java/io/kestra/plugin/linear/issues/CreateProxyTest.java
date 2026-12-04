package io.kestra.plugin.linear.issues;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;

import jakarta.inject.Inject;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class CreateProxyTest {
    private static final String USER = "kestra";
    private static final String PASSWORD = "s3cr3t-proxy-pw";
    private static final String TARGET = "http://linear.invalid/graphql";

    @Inject
    private RunContextFactory runContextFactory;

    private HttpServer proxyServer;
    private final AtomicInteger challenges = new AtomicInteger();
    private final List<String> targets = new CopyOnWriteArrayList<>();
    private final List<String> linearAuthorizations = new CopyOnWriteArrayList<>();

    @SuperBuilder
    @NoArgsConstructor
    public static class ProxiedCreate extends Create {
        @Override
        protected String apiUrl() {
            return TARGET;
        }
    }

    @BeforeEach
    void startProxy() throws Exception {
        var expected = "Basic " + Base64.getEncoder().encodeToString((USER + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        proxyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxyServer.createContext("/", exchange ->
        {
            if (!expected.equals(exchange.getRequestHeaders().getFirst("Proxy-Authorization"))) {
                challenges.incrementAndGet();
                exchange.getResponseHeaders().add("Proxy-Authenticate", "Basic realm=\"proxy\"");
                reply(exchange, 407, "proxy auth required");
                return;
            }
            targets.add(exchange.getRequestURI().toString());
            linearAuthorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (body.contains("issueCreate")) {
                reply(exchange, 200, """
                    {"data":{"issueCreate":{"success":true,"issue":{"id":"i1","identifier":"ENG-1","url":"https://linear.app/x/issue/ENG-1"}}}}""");
            } else {
                reply(exchange, 200, """
                    {"data":{"teams":{"pageInfo":{"hasNextPage":false,"endCursor":null},"nodes":[{"id":"t1","name":"Eng"}]}}}""");
            }
        });
        proxyServer.start();
    }

    @AfterEach
    void stopProxy() {
        proxyServer.stop(0);
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private ProxiedCreate task(String password, Proxy.Type type) {
        return ProxiedCreate.builder()
            .id(IdUtils.create())
            .type(ProxiedCreate.class.getName())
            .token(Property.ofValue("lin_api_token"))
            .team(Property.ofValue("Eng"))
            .title(Property.ofValue("Title"))
            .proxy(
                ProxyConfiguration.builder()
                    .type(Property.ofValue(type))
                    .address(Property.ofValue("127.0.0.1"))
                    .port(Property.ofValue(proxyServer.getAddress().getPort()))
                    .username(Property.ofValue(USER))
                    .password(Property.ofValue(password))
                    .build()
            )
            .build();
    }

    @Test
    void shouldAuthenticateAgainstProxy() throws Exception {
        var output = task(PASSWORD, Proxy.Type.HTTP).run(runContextFactory.of());

        assertThat(output.getIsSuccess(), is(true));
        assertThat(output.getIssueIdentifier(), is("ENG-1"));
        assertThat(challenges.get(), greaterThanOrEqualTo(1));
        assertThat(targets, not(empty()));
        assertThat(targets, everyItem(is(TARGET)));
        assertThat(linearAuthorizations, everyItem(is("lin_api_token")));
    }

    @Test
    void shouldFailWithoutLeakingWrongProxyPassword() {
        var task = task("wrong-password-value", Proxy.Type.HTTP);

        var e = assertThrows(Exception.class, () -> task.run(runContextFactory.of()));

        assertThat(e.getMessage(), is("Proxy authentication failed (HTTP 407): check proxy.username and proxy.password"));
        assertThat(e.getMessage(), not(containsString("wrong-password-value")));
        assertThat(e.getMessage(), not(containsString(PASSWORD)));
        assertThat(targets, empty());
    }

    @Test
    void shouldRejectDirectProxyTypeWithAddress() {
        var task = task(PASSWORD, Proxy.Type.DIRECT);

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("proxy.type must be HTTP when proxy.address is set"));
    }

    @Test
    void shouldRejectSocksProxyType() {
        var task = task(PASSWORD, Proxy.Type.SOCKS);

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));

        assertThat(e.getMessage(), is("proxy.type must be HTTP when proxy.address is set (SOCKS is not supported)"));
    }

    @Test
    void shouldRequireToken() {
        var task = ProxiedCreate.builder().id(IdUtils.create()).type(ProxiedCreate.class.getName()).team(Property.ofValue("Eng")).build();

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("The 'token' property is required"));
    }
}
