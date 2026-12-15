# How to use the Linear plugin

Create Linear issues and comment on them from Kestra flows.

## Authentication

Set `token` to your Linear personal API key, including any required prefix (e.g. the value you'd pass as the full `Authorization` header). Store it in a [secret](https://kestra.io/docs/concepts/secret).

Behind a corporate proxy, set the optional `proxy` property (`type: HTTP` — SOCKS is not supported, `address`, `port`, and optionally `username` and `password`, ideally from a secret). Without it, calls use the JVM default proxy settings.

## Tasks

`issues.Create` creates a new Linear issue — set `team` (the team name, matched case-insensitively), `title`, and optionally `description` and `labels` (a list of label names to attach).
`issues.Comment` posts a Markdown comment on an existing Linear issue — set `issueId` (an issue identifier such as `ENG-123`, or the issue UUID) and `body`. It returns the comment `id` and `url`, and fails if Linear rejects the request.
