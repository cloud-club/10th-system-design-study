package study.traffic.service;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import study.traffic.domain.Sales;
import study.traffic.repository.SalesRepository;

@Service
@RequiredArgsConstructor
public class SalesService {
    private final SalesRepository sales;

    public Sales totalSales() {
        return new Sales(sales.totalApprovedAmount());
    }
}
