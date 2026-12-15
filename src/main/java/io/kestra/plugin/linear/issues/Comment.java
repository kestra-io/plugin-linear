package io.kestra.plugin.linear.issues;

import java.io.IOException;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.linear.LinearConnection;
import io.kestra.plugin.linear.model.CommentResponse;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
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
@Schema(
    title = "Comment on a Linear issue",
    description = """
        Posts a Markdown comment on an existing Linear issue via GraphQL. `issueId` accepts an issue identifier (e.g. `ENG-123`) or an issue UUID.

        The task fails if Linear returns a non-2xx status, GraphQL errors, or `success: false`."""
)
@Plugin(
    examples = {
        @Example(
            full = true,
            title = "Add a comment to a Linear issue.",
            code = """
                id: comment_on_linear_issue
                namespace: company.team

                tasks:
                  - id: add_comment
                    type: io.kestra.plugin.linear.issues.Comment
                    token: "{{ secret('LINEAR_API_TOKEN') }}"
                    issueId: "ENG-123"
                    body: "Deployment succeeded for execution `{{ execution.id }}`."
                """
        ),
        @Example(
            full = true,
            title = "Create an issue, then post a follow-up comment on it.",
            code = """
                id: linear_create_and_comment
                namespace: company.team

                tasks:
                  - id: create_issue
                    type: io.kestra.plugin.linear.issues.Create
                    token: "{{ secret('LINEAR_API_TOKEN') }}"
                    team: MyTeamName
                    title: "Increased 5xx in Demo Service"

                  - id: add_comment
                    type: io.kestra.plugin.linear.issues.Comment
                    token: "{{ secret('LINEAR_API_TOKEN') }}"
                    issueId: "{{ outputs.create_issue.issueId }}"
                    body: "Retry started for execution `{{ execution.id }}`."
                """
        )
    }
)
public class Comment extends LinearConnection implements RunnableTask<Comment.Output> {

    @Schema(
        title = "Issue id",
        description = "Issue identifier (e.g. `ENG-123`) or issue UUID. Linear accepts both directly."
    )
    @PluginProperty(group = "destination")
    @NotNull
    private Property<String> issueId;

    @Schema(
        title = "Comment body",
        description = "Comment text in Markdown."
    )
    @PluginProperty(group = "main")
    @NotNull
    private Property<String> body;

    @Override
    public Comment.Output run(RunContext runContext) throws Exception {
        var rIssueId = runContext.render(this.issueId).as(String.class)
            .filter(value -> !value.isBlank())
            .orElseThrow(() -> new IllegalArgumentException("The 'issueId' property is required: set it to an issue identifier (e.g. ENG-123) or UUID"));
        var rBody = runContext.render(this.body).as(String.class)
            .filter(value -> !value.isBlank())
            .orElseThrow(() -> new IllegalArgumentException("The 'body' property is required: set it to the Markdown comment text"));

        var response = makeCall(runContext, buildQuery(rIssueId, rBody));
        var responseBody = response.body();

        if (response.statusCode() == 407) {
            throw new IOException("Proxy authentication failed (HTTP 407): check proxy.username and proxy.password");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Linear API returned HTTP " + response.statusCode() + ": " + responseBody);
        }
        if (responseBody == null || responseBody.isBlank()) {
            throw new IOException("Linear API returned HTTP " + response.statusCode() + " with an empty body");
        }

        var commentResponse = mapper.readValue(responseBody, CommentResponse.class);

        var errors = commentResponse.errorMessages();
        if (!errors.isEmpty()) {
            throw new IOException("Linear API returned errors: " + errors + ". Check the token permissions and the issueId");
        }
        if (!commentResponse.isSuccess()) {
            throw new IOException("Linear did not create the comment on issue '" + rIssueId + "' (success: false)");
        }

        if (commentResponse.getCommentId() == null) {
            throw new IOException("Linear reported success but the response has no comment id for issue '" + rIssueId + "'. Check the issueId and token permissions, then try again");
        }

        runContext.logger().info("Comment {} created on issue {}: {}", commentResponse.getCommentId(), rIssueId, commentResponse.getCommentUrl());

        return Output.builder()
            .success(true)
            .id(commentResponse.getCommentId())
            .url(commentResponse.getCommentUrl())
            .build();
    }

    String buildQuery(String issueId, String body) throws JsonProcessingException {
        var payload = Map.of(
            "query", "mutation ($input: CommentCreateInput!) { commentCreate(input: $input) { success comment { id url } } }",
            "variables", Map.of("input", Map.of("issueId", issueId, "body", body))
        );

        return mapper.writeValueAsString(payload);
    }

    @Getter
    @Builder
    public static class Output implements io.kestra.core.models.tasks.Output {

        @Schema(
            title = "Shows whether the comment was created",
            description = "True when Linear reports success for the `commentCreate` mutation. The task fails otherwise."
        )
        private boolean success;

        @Schema(
            title = "Comment id",
            description = "UUID of the created comment."
        )
        private String id;

        @Schema(
            title = "Comment URL",
            description = "Direct link to the created comment in Linear."
        )
        private String url;
    }
}