package io.kestra.plugin.linear;

import java.io.IOException;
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
        description = "Optional proxy used for all calls to the Linear API. Supports `type` (`HTTP` or `SOCKS`, must be set explicitly), `address`, `port`, `username` and `password`. "
            + "When unset, calls go through the JVM default proxy settings."
    )
    @PluginProperty(group = "connection")
    private ProxyConfiguration proxy;

    /**
     * Status code and body of a Linear API call, independent of the underlying HTTP client.
     */
    public record ApiResponse(int statusCode, String body) {
    }

    // Overridable so tests can target a local server.
    protected String apiUrl() {
        return LINEAR_API_URL;
    }

    protected ApiResponse makeCall(RunContext runContext, String query) throws IOException, InterruptedException, IllegalVariableEvaluationException, HttpClientException {
        String authorization = runContext.render(this.token).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("The 'token' property is required"));

        if (this.proxy == null) {
            try (java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient()) {
                java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl()))
                    .header("Authorization", authorization)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(query))
                    .build();

                java.net.http.HttpResponse<String> response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
                return new ApiResponse(response.statusCode(), response.body());
            } catch (IOException | InterruptedException e) {
                throw new RuntimeException(e);
            }
        }

        var proxyType = runContext.render(this.proxy.getType()).as(java.net.Proxy.Type.class).orElse(java.net.Proxy.Type.DIRECT);
        var proxyAddress = runContext.render(this.proxy.getAddress()).as(String.class).orElse(null);
        if (proxyAddress != null && !proxyAddress.isBlank() && proxyType == java.net.Proxy.Type.DIRECT) {
            throw new IllegalArgumentException("proxy.type must be HTTP or SOCKS when proxy.address is set");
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
                .addHeader("Authorization", authorization)
                .body(StringRequestBody.builder().content(query).contentType("application/json").build())
                .build();

            var response = client.request(request, String.class);
            return new ApiResponse(response.getStatus().getCode(), response.getBody());
        }
    }
}
