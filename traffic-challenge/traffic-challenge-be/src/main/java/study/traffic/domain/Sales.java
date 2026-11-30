package study.traffic.domain;

import io.swagger.v3.oas.annotations.media.Schema;

public record Sales(
        @Schema(description = "승인 완료된 주문의 누적 거래액(원)", example = "178000") long totalAmount) {}
