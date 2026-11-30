package study.traffic.service;

import org.springframework.stereotype.Service;
import study.traffic.model.Sales;
import study.traffic.repository.SalesRepository;

@Service
public class SalesService {
    private final SalesRepository sales;

    public SalesService(SalesRepository sales) {
        this.sales = sales;
    }

    public Sales totalSales() {
        return new Sales(sales.totalApprovedAmount());
    }
}
