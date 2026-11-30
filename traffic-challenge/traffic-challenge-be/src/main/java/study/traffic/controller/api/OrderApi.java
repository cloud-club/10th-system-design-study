package study.traffic.controller.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import study.traffic.domain.Order;

@Tag(name = "주문", description = "상품 주문을 접수하고 결제 결과를 확인합니다.")
public interface OrderApi {
    record NewOrder(
            @Schema(
                            description = "클라이언트가 발급한 주문 UUID. 재시도할 때 같은 값을 사용합니다.",
                            example = "011ee36a-8ee9-4c33-97a6-04f2516d8f4e",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    UUID orderId,
            @Schema(
                            description = "주문할 상품 번호",
                            example = "1",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    Long productId) {}

    @Operation(
            summary = "상품 주문 접수",
            description =
                    "서버의 상품 가격으로 결제를 요청합니다. "
                            + "같은 주문 번호와 상품으로 다시 요청하면 기존 주문을 반환합니다. "
                            + "응답 상태가 PENDING이면 주문 조회 API에서 최종 결과를 확인하세요.",
            responses = {
                @ApiResponse(
                        responseCode = "200",
                        description = "주문의 현재 결제 상태와 주문 금액",
                        useReturnTypeSchema = true),
                @ApiResponse(
                        responseCode = "400",
                        description = "요청 필드 누락 또는 잘못된 데이터 형식",
                        content = @Content),
                @ApiResponse(
                        responseCode = "404",
                        description = "등록되지 않은 상품 번호",
                        content = @Content),
                @ApiResponse(
                        responseCode = "409",
                        description = "다른 상품 주문에 이미 사용한 주문 번호",
                        content = @Content)
            })
    Order place(NewOrder request);

    @Operation(
            summary = "주문 결제 상태 조회",
            description = "주문 번호로 결제 확인 중(PENDING), 승인(APPROVED), " + "실패(FAILED) 중 하나를 조회합니다.",
            responses = {
                @ApiResponse(
                        responseCode = "200",
                        description = "저장된 주문 및 현재 결제 상태",
                        useReturnTypeSchema = true),
                @ApiResponse(
                        responseCode = "400",
                        description = "주문 번호가 UUID 형식과 일치하지 않음",
                        content = @Content),
                @ApiResponse(
                        responseCode = "404",
                        description = "해당 번호로 접수된 주문이 없음",
                        content = @Content)
            })
    Order order(
            @Parameter(description = "조회할 주문 번호", example = "011ee36a-8ee9-4c33-97a6-04f2516d8f4e")
                    UUID orderId);
}
