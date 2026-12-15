package io.kestra.plugin.linear.issues;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;

import jakarta.inject.Inject;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class CommentTest {
    private static final String SUCCESS = """
        {"data":{"commentCreate":{"success":true,"comment":{"id":"c1","url":"https://linear.app/x/issue/ENG-123#comment-c1"}}}}""";

    private String fakeUrl;

    @Inject
    private RunContextFactory runContextFactory;

    private HttpServer server;
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String responseBody = SUCCESS;

    @SuperBuilder
    @NoArgsConstructor
    public static class LocalComment extends Comment {

        private String url;

        @Override
        protected String apiUrl() {
            return url;
        }
    }

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange ->
        {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            reply(exchange, status, responseBody);
        });
        server.start();
        fakeUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/graphql";
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private LocalComment task() {
        return LocalComment.builder()
            .token(Property.ofValue("lin_api_token"))
            .issueId(Property.ofValue("ENG-123"))
            .body(Property.ofValue("Hello"))
            .url(fakeUrl)
            .build();
    }

    @Test
    void shouldCreateComment() throws Exception {
        var task = LocalComment.builder()
            .token(Property.ofValue("lin_api_token"))
            .issueId(Property.ofValue("ENG-123"))
            .body(Property.ofValue("Deployment **succeeded**"))
            .url(fakeUrl)
            .build();

        var output = task.run(runContextFactory.of());

        assertThat(output.isSuccess(), is(true));
        assertThat(output.getId(), is("c1"));
        assertThat(output.getUrl(), is("https://linear.app/x/issue/ENG-123#comment-c1"));
        assertThat(authorization.get(), is("lin_api_token"));
        assertThat(requestBody.get(), containsString("\"issueId\":\"ENG-123\""));
        assertThat(requestBody.get(), containsString("\"body\":\"Deployment **succeeded**\""));
        assertThat(requestBody.get(), containsString("commentCreate"));
    }

    @Test
    void shouldFailOnHttpError() {
        status = 500;
        responseBody = "internal error";

        var e = assertThrows(IOException.class, () -> task().run(runContextFactory.of()));

        assertThat(e.getMessage(), is("Linear API returned HTTP 500: internal error"));
    }

    @Test
    void shouldFailOnGraphQlErrors() {
        responseBody = """
            {"errors":[{"message":"Entity not found"}],"data":null}""";

        var e = assertThrows(IOException.class, () -> task().run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("Entity not found"));
    }

    @Test
    void shouldFailWhenSuccessIsFalse() {
        responseBody = """
            {"data":{"commentCreate":{"success":false,"comment":null}}}""";

        var e = assertThrows(IOException.class, () -> task().run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("success: false"));
    }

    @Test
    void shouldFailWhenCommentIsMissing() {
        responseBody = """
            {"data":{"commentCreate":{"success":true,"comment":null}}}""";

        var e = assertThrows(IOException.class, () -> task().run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("has no comment id"));
    }

    @Test
    void shouldRejectBlankIssueId() {
        var task = LocalComment.builder()
            .token(Property.ofValue("lin_api_token"))
            .issueId(Property.ofValue(" "))
            .body(Property.ofValue("Hello"))
            .build();

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("The 'issueId' property is required"));
    }

    @Test
    void shouldRejectBlankBody() {
        var task = LocalComment.builder()
            .token(Property.ofValue("lin_api_token"))
            .issueId(Property.ofValue("ENG-123"))
            .body(Property.ofValue(""))
            .build();

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("The 'body' property is required"));
    }

    @Test
    void shouldRejectMissingIssueId() {
        var task = LocalComment.builder()
            .token(Property.ofValue("lin_api_token"))
            .body(Property.ofValue("Hello"))
            .build();

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("The 'issueId' property is required"));
    }

    @Test
    void shouldRequireToken() {
        var task = LocalComment.builder()
            .issueId(Property.ofValue("ENG-123"))
            .body(Property.ofValue("Hello"))
            .build();

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("The 'token' property is required"));
    }

    @Test
    void shouldEscapeSpecialCharactersInBody() throws Exception {
        var task = LocalComment.builder()
            .token(Property.ofValue("lin_api_token"))
            .issueId(Property.ofValue("ENG-123"))
            .body(Property.ofValue("Line 1\nLine \"2\""))
            .url(fakeUrl)
            .build();

        var output = task.run(runContextFactory.of());

        assertThat(output.isSuccess(), is(true));
        assertThat(requestBody.get(), containsString("Line 1\\nLine \\\"2\\\""));
    }

    @Test
    void shouldFailOnEmptyResponseBody() {
        responseBody = "";

        var e = assertThrows(IOException.class, () -> task().run(runContextFactory.of()));

        assertThat(e.getMessage(), containsString("empty body"));
    }

    @Test
    void shouldFailOnProxyAuthenticationRequired() {
        status = 407;
        responseBody = "proxy auth required";

        var e = assertThrows(IOException.class, () -> task().run(runContextFactory.of()));

        assertThat(e.getMessage(), is("Proxy authentication failed (HTTP 407): check proxy.username and proxy.password"));
    }

    @Test
    void shouldRenderTemplatedProperties() throws Exception {
        var task = LocalComment.builder()
            .token(Property.ofValue("lin_api_token"))
            .issueId(Property.ofExpression("{{ id }}"))
            .body(Property.ofExpression("Run {{ execId }} finished"))
            .url(fakeUrl)
            .build();

        var output = task.run(runContextFactory.of(Map.of("id", "ENG-9", "execId", "exec-42")));

        assertThat(output.isSuccess(), is(true));
        assertThat(requestBody.get(), containsString("\"issueId\":\"ENG-9\""));
        assertThat(requestBody.get(), containsString("\"body\":\"Run exec-42 finished\""));
    }
}