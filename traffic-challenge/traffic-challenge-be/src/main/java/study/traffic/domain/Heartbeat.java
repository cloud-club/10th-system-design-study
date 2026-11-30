package study.traffic.domain;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "브라우저 탭이 10초마다 보내는 접속 신호")
public record Heartbeat(
        @Schema(
                        description = "같은 사용자의 탭이 공유하는 UUID",
                        requiredMode = Schema.RequiredMode.REQUIRED,
                        example = "55bf0918-34fa-436e-bf40-d2e135703ad0")
                UUID userId,
        @Schema(
                        description = "브라우저 탭별 UUID",
                        requiredMode = Schema.RequiredMode.REQUIRED,
                        example = "e9f2151a-351c-484b-97f8-c5d1abe8760a")
                UUID tabId,
        @Schema(
                        description = "조회 중인 상품 번호. 상품 목록에서는 생략하거나 null을 보낸다.",
                        nullable = true,
                        example = "1")
                Long productId) {}
