package study.traffic.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;
import study.traffic.model.Sales;
import study.traffic.service.SalesService;

@Tag(name = "매출 통계", description = "주문 승인 실적 집계")
@RestController
@RequestMapping("/api/statistics")
public class SalesController {
    private final SalesService sales;

    public SalesController(SalesService sales) {
        this.sales = sales;
    }

    @GetMapping("/sales")
    @Operation(summary = "누적 거래액 조회", description = "승인이 완료된 주문 금액의 합계를 원 단위로 반환한다.")
    public Sales sales() {
        return sales.totalSales();
    }
}
