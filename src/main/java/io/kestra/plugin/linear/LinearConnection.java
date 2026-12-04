package io.kestra.plugin.linear;

import java.io.IOException;
import java.net.Proxy;
import java.net.URI;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.HttpRequest.StringRequestBody;
import io.kestra.core.http.client.HttpClientException;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class LinearConnection extends Task {

    private static final String LINEAR_API_URL = "https://api.linear.app/graphql";

    protected final static ObjectMapper mapper = JacksonMapper.ofJson();

    @Schema(
        title = "Linear API token",
        description = "Full Authorization header value for Linear (usually the personal API key). Treat as secret and supply any needed prefix such as `Bearer ` yourself."
    )
    @PluginProperty(group = "connection", secret = true)
    @ToString.Exclude
    private Property<String> token;

    @Schema(
        title = "HTTP proxy",
        description = """
            Optional proxy used for all calls to the Linear API. Supports `type`, `address`, `port`, `username` and `password`. \
            Only HTTP proxies are supported: set `type: HTTP` explicitly (SOCKS is not supported). \
            When unset, calls go through the JVM default proxy settings."""
    )
    @PluginProperty(group = "connection")
    private ProxyConfiguration proxy;

    public record ApiResponse(int statusCode, String body) {
    }

    // Overridable so tests can target a local server.
    protected String apiUrl() {
        return LINEAR_API_URL;
    }

    protected ApiResponse makeCall(RunContext runContext, String query) throws IOException, InterruptedException, IllegalVariableEvaluationException, HttpClientException {
        var rToken = runContext.render(this.token).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("The 'token' property is required"));

        if (this.proxy == null) {
            try (var client = java.net.http.HttpClient.newHttpClient()) {
                var request = java.net.http.HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl()))
                    .header("Authorization", rToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(query))
                    .build();

                var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
                return new ApiResponse(response.statusCode(), response.body());
            }
        }

        var rProxyType = runContext.render(this.proxy.getType()).as(Proxy.Type.class).orElse(Proxy.Type.DIRECT);
        var rProxyAddress = runContext.render(this.proxy.getAddress()).as(String.class).orElse(null);
        // Core hands a ProxySelector to Apache HttpClient 5, which only routes through HTTP proxies: SOCKS would silently go direct.
        if (rProxyAddress != null && !rProxyAddress.isBlank() && rProxyType != Proxy.Type.HTTP) {
            throw new IllegalArgumentException("proxy.type must be HTTP when proxy.address is set (SOCKS is not supported)");
        }

        // allowFailed so non-2xx statuses reach the caller, matching the JDK client path.
        var configuration = HttpConfiguration.builder()
            .proxy(this.proxy)
            .allowFailed(Property.ofValue(true))
            .build();

        try (var client = io.kestra.core.http.client.HttpClient.builder().runContext(runContext).configuration(configuration).build()) {
            var request = io.kestra.core.http.HttpRequest.builder()
                .method("POST")
                .uri(URI.create(apiUrl()))
                .addHeader("Authorization", rToken)
                .body(StringRequestBody.builder().content(query).contentType("application/json").build())
                .build();

            var response = client.request(request, String.class);
            return new ApiResponse(response.getStatus().getCode(), response.getBody());
        }
    }
}
