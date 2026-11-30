package study.traffic.controller.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import study.traffic.domain.Sales;

@Tag(name = "매출 통계", description = "주문 승인 실적 집계")
public interface SalesApi {
    @Operation(summary = "누적 거래액 조회", description = "승인이 완료된 주문 금액의 합계를 원 단위로 반환한다.")
    Sales sales();
}
