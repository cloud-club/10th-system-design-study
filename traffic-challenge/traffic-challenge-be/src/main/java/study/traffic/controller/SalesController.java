package study.traffic.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import study.traffic.controller.api.SalesApi;
import study.traffic.domain.Sales;
import study.traffic.service.SalesService;

@RestController
@RequestMapping("/api/statistics")
@RequiredArgsConstructor
public class SalesController implements SalesApi {
    private final SalesService sales;

    @GetMapping("/sales")
    @Override
    public Sales sales() {
        return sales.totalSales();
    }
}
