package io.kestra.plugin.linear.issues;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.fasterxml.jackson.core.JsonProcessingException;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.annotations.TicketingField;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.TicketingTaskInterface;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.linear.LinearConnection;
import io.kestra.plugin.linear.model.*;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Create an issue in Linear",
    description = "Creates a Linear issue via GraphQL. Resolves the team by name (case-insensitive) and optionally attaches labels by their names. Returns Linear's mutation success flag along with the created issue's id, human-readable identifier (e.g. `ENG-123`) and URL."
)
@Plugin(
    examples = {
        @Example(
            full = true,
            code = """
                id: linear_issues_create
                namespace: company.team

                tasks:
                  - id: create_issue
                    type: io.kestra.plugin.linear.issues.Create
                    token: "{{ secret('LINEAR_API_TOKEN') }}"
                    team: MyTeamName
                    title: "Increased 5xx in Demo Service"
                    description: "The number of 5xx has increased beyond the threshold for Demo service."
                    labels:
                      - Bug
                      - Workflow
                """
        ),
        @Example(
            full = true,
            title = "Create an issue when a Kestra workflow in any namespace with `company` as prefix fails.",
            code = """
                id: create_ticket_on_failure
                namespace: system

                tasks:
                  - id: create_issue
                    type: io.kestra.plugin.linear.issues.Create
                    token: "{{ secret('LINEAR_API_TOKEN') }}"
                    team: MyTeamName
                    title: Workflow failed
                    description: "{{ execution.id }} has failed on {{ taskrun.startDate }}. See the link below for more details."
                    labels:
                      - Bug
                      - Workflow

                triggers:
                  - id: on_failure
                    type: io.kestra.plugin.core.trigger.Flow
                    conditions:
                      - type: io.kestra.plugin.core.condition.ExecutionStatus
                        in:
                          - FAILED
                          - WARNING
                      - type: io.kestra.plugin.core.condition.ExecutionNamespace
                        namespace: company
                        comparison: PREFIX
                """
        ),
        @Example(
            full = true,
            title = "Create an issue and log its identifier and URL.",
            code = """
                id: linear_issues_create_and_log
                namespace: company.team

                tasks:
                  - id: create_issue
                    type: io.kestra.plugin.linear.issues.Create
                    token: "{{ secret('LINEAR_API_TOKEN') }}"
                    team: MyTeamName
                    title: "Increased 5xx in Demo Service"
                    description: "The number of 5xx has increased beyond the threshold for Demo service."
                    labels:
                      - Bug
                      - Workflow

                  - id: log_issue
                    type: io.kestra.plugin.core.log.Log
                    message: "Created issue {{ outputs.create_issue.issueIdentifier }} at {{ outputs.create_issue.issueUrl }}"
                """
        ),
        @Example(
            full = true,
            title = "Create an issue through an authenticated HTTP proxy.",
            code = """
                id: linear_issues_create_proxy
                namespace: company.team

                tasks:
                  - id: create_issue
                    type: io.kestra.plugin.linear.issues.Create
                    token: "{{ secret('LINEAR_API_TOKEN') }}"
                    team: MyTeamName
                    title: "Increased 5xx in Demo Service"
                    proxy:
                      type: HTTP
                      address: proxy.example.com
                      port: 3128
                      username: kestra
                      password: "{{ secret('PROXY_PASSWORD') }}"
                """
        )
    }
)
public class Create extends LinearConnection implements RunnableTask<Create.Output>, TicketingTaskInterface {

    @Schema(
        title = "Team name",
        description = "Linear team name used to look up the team id; comparison is case-insensitive."
    )
    @PluginProperty(group = "destination")
    @NotNull
    private Property<String> team;

    @Schema(
        title = "Issue title",
        description = "Title text for the issue; templating supported through property rendering."
    )
    @PluginProperty(group = "main")
    @TicketingField(role = TicketingField.Role.CASE_TITLE)
    private Property<String> title;

    @Schema(
        title = "Issue description",
        description = "Optional issue body; rendered with flow variables before sending to Linear."
    )
    @PluginProperty(dynamic = true, group = "main")
    @TicketingField(role = TicketingField.Role.CASE_DESCRIPTION)
    private String description;

    @Schema(
        title = "Label names",
        description = "Labels to attach, matched by name. If empty, the issue is created without labels."
    )
    @PluginProperty(group = "advanced")
    private Property<List<String>> labels;

    @Schema(
        title = "Priority",
        description = "Linear priority: `0` (none), `1` (urgent), `2` (high), `3` (medium) or `4` (low). Leave empty to use the Linear default."
    )
    @PluginProperty(group = "advanced")
    @TicketingField(
        role = TicketingField.Role.CASE_SEVERITY, valueMap = {
            @TicketingField.Mapping(from = "CRITICAL", to = "1"),
            @TicketingField.Mapping(from = "HIGH", to = "2"),
            @TicketingField.Mapping(from = "MEDIUM", to = "3"),
            @TicketingField.Mapping(from = "LOW", to = "4")
        }
    )
    private Property<Integer> priority;

    @Override
    public Create.Output run(RunContext runContext) throws Exception {
        String teamId = getTeamId(runContext);
        List<String> labelsIds = getLabelsIds(runContext, teamId);

        String query = buildInputQuery(
            teamId,
            runContext.render(this.title).as(String.class).orElse(null),
            runContext.render(this.description),
            labelsIds,
            runContext.render(this.priority).as(Integer.class).orElse(null)
        );

        ApiResponse response = makeCall(runContext, query);

        if (response.statusCode() != 200) {
            return Output.builder()
                .isSuccess(false)
                .build();
        }

        IssueResponse issue = mapper.readValue(response.body(), IssueResponse.class);

        if (issue.getErrors() != null || !issue.isSuccess()) {
            return Output.builder()
                .isSuccess(issue.isSuccess())
                .build();
        }

        runContext.logger().info("Issue {} created: {}", issue.getIssueIdentifier(), issue.getIssueUrl());

        return Output.builder()
            .issueId(issue.getIssueId())
            .issueIdentifier(issue.getIssueIdentifier())
            .issueUrl(issue.getIssueUrl())
            .isSuccess(issue.isSuccess())
            .build();
    }

    List<String> getLabelsIds(RunContext runContext, String teamId) throws Exception {
        if (this.labels == null) {
            return Collections.emptyList();
        }

        List<String> names = runContext.render(this.labels).asList(String.class);
        if (names == null || names.isEmpty()) {
            return Collections.emptyList();
        }
        names = names.stream().filter(Objects::nonNull).toList();
        if (names.isEmpty()) {
            return Collections.emptyList();
        }

        var requestedNames = new HashSet<>(names);
        var foundLabels = new HashMap<String, String>();

        String after = null;
        while (true) {
            var labelsResponse = fetchPage(runContext, Queries.LABELS, Map.of("teamId", teamId), after, LabelsResponse.class);

            for (var labelNode : labelsResponse.getLabels()) {
                if (labelNode != null && labelNode.getName() != null && requestedNames.contains(labelNode.getName())) {
                    foundLabels.putIfAbsent(labelNode.getName(), labelNode.getId());
                }
            }

            if (foundLabels.keySet().containsAll(requestedNames)) {
                break;
            }

            var pageInfo = labelsResponse.getPageInfo();
            if (!hasNextPage(pageInfo)) {
                break;
            }
            after = pageInfo.getEndCursor();
        }

        var missingLabels = names.stream()
            .filter(name -> !foundLabels.containsKey(name))
            .distinct()
            .toList();

        if (!missingLabels.isEmpty()) {
            runContext.logger().warn("The following labels were not found in the issue's team or at workspace level and are skipped: {}", missingLabels);
        }

        return names.stream()
            .filter(foundLabels::containsKey)
            .map(foundLabels::get)
            .distinct()
            .toList();
    }

    String getTeamId(RunContext runContext) throws Exception {
        var teamName = this.team == null ? null : runContext.render(this.team).as(String.class).orElse(null);

        if (teamName == null || teamName.isBlank()) {
            throw new IllegalArgumentException("The 'team' property is required: set it to the Linear team name");
        }

        String after = null;
        while (true) {
            var teamsResponse = fetchPage(runContext, Queries.TEAMS, Map.of(), after, TeamsResponse.class);

            for (var teamNode : teamsResponse.getTeams()) {
                if (teamNode != null && teamNode.getName() != null && teamName.equalsIgnoreCase(teamNode.getName())) {
                    return teamNode.getId();
                }
            }

            var pageInfo = teamsResponse.getPageInfo();
            if (!hasNextPage(pageInfo)) {
                break;
            }
            after = pageInfo.getEndCursor();
        }

        throw new IllegalArgumentException("Team '" + teamName + "' could not be found in the Linear workspace.");
    }

    private <T extends GraphQLResponse> T fetchPage(RunContext runContext, Queries query, Map<String, Object> variables, String after, Class<T> type) throws Exception {
        var pageVariables = new HashMap<String, Object>(variables);
        if (after != null) {
            pageVariables.put("after", after);
        }
        var response = makeCall(runContext, buildFetchQuery(query, pageVariables));
        var body = response.body();

        if (response.statusCode() == 407) {
            throw new IOException("Proxy authentication failed (HTTP 407): check proxy.username and proxy.password");
        }
        if (response.statusCode() != 200) {
            throw new IOException("Linear API returned HTTP " + response.statusCode() + ": " + body);
        }
        if (body == null || body.isBlank()) {
            throw new IOException("Linear API returned HTTP " + response.statusCode() + " with an empty body");
        }

        var page = mapper.readValue(body, type);
        var errors = page.errorMessages();
        if (!errors.isEmpty()) {
            throw new IOException("Linear API returned " + response.statusCode() + ": " + errors + ". Check the token permissions");
        }
        return page;
    }

    private static boolean hasNextPage(LinearData.PageInfo pageInfo) {
        return pageInfo != null
            && Boolean.TRUE.equals(pageInfo.getHasNextPage())
            && pageInfo.getEndCursor() != null
            && !pageInfo.getEndCursor().isBlank();
    }

    String buildFetchQuery(Queries query, Map<String, Object> variables) throws JsonProcessingException {
        var payload = new HashMap<String, Object>();
        payload.put("query", query.getValue());
        if (variables != null && !variables.isEmpty()) {
            payload.put("variables", variables);
        }
        return mapper.writeValueAsString(payload);
    }

    String buildInputQuery(
        String teamId,
        String title,
        String description,
        List<String> labels,
        Integer priority) throws JsonProcessingException {
        Map<String, Object> input = new HashMap<>();
        input.put("teamId", teamId);
        input.put("title", title);
        input.put("description", description);

        if (labels != null && !labels.isEmpty()) {
            input.put("labelIds", labels);
        }

        if (priority != null) {
            input.put("priority", priority);
        }

        Map<String, Object> mutation = new HashMap<>();
        mutation.put("input", input);

        Map<String, Object> payload = new HashMap<>();
        payload.put("query", "mutation ($input: IssueCreateInput!) { issueCreate(input: $input) { success issue { id identifier url } } }");
        payload.put("variables", mutation);

        return mapper.writeValueAsString(payload);
    }

    @Getter
    @Builder
    public static class Output implements io.kestra.core.models.tasks.Output {

        @Schema(
            title = "Shows whether request was successful",
            description = "True when the API call returns HTTP 200 and Linear reports success for the mutation."
        )
        private Boolean isSuccess;

        @Schema(
            title = "Issue id",
            description = "UUID of the created issue when the mutation succeeds."
        )
        private String issueId;

        @Schema(
            title = "Issue identifier",
            description = "Human-readable identifier of the created issue when the mutation succeeds, e.g. `ENG-123`."
        )
        @TicketingField(role = TicketingField.Role.TICKET_KEY)
        private String issueIdentifier;

        @Schema(
            title = "Issue URL",
            description = "Web URL of the created issue when the mutation succeeds."
        )
        @TicketingField(role = TicketingField.Role.TICKET_URL)
        private String issueUrl;
    }

}
