package study.traffic.model;

import io.swagger.v3.oas.annotations.media.Schema;

public record PresenceCount(
    @Schema(description = "활성 사용자 수(명)", example = "12") long count
) {}
