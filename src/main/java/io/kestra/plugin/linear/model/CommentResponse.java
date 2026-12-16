package io.kestra.plugin.linear.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class CommentResponse implements GraphQLResponse {

    private CommentData data;

    private List<Object> errors;

    public boolean isSuccess() {
        return data != null && data.commentCreate != null && data.commentCreate.success;
    }

    public String getCommentId() {
        return hasComment() ? data.commentCreate.comment.getId() : null;
    }

    public String getCommentUrl() {
        return hasComment() ? data.commentCreate.comment.getUrl() : null;
    }

    private boolean hasComment() {
        return data != null && data.commentCreate != null && data.commentCreate.comment != null;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class CommentData {

        private CommentCreate commentCreate;

    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class CommentCreate {

        private boolean success;

        private CreatedComment comment;

    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class CreatedComment {

        private String id;

        private String url;

    }
}