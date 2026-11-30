package study.traffic.domain;

import io.swagger.v3.oas.annotations.media.Schema;

import study.traffic.domain.enums.OrderStatus;

import java.util.UUID;

@Schema(description = "상품 한 개의 주문과 결제 상태")
public record Order(
        @Schema(
                        description = "주문과 결제에 공통으로 사용하는 고유 번호",
                        example = "011ee36a-8ee9-4c33-97a6-04f2516d8f4e")
                UUID orderId,
        @Schema(description = "PENDING은 결제 확인 중, APPROVED는 승인, FAILED는 실패", example = "APPROVED")
                OrderStatus status,
        @Schema(description = "주문 시점에 서버가 확정한 상품 가격(원)", example = "89000") long amount,
        @Schema(description = "주문한 상품 번호", example = "1") long productId) {}
