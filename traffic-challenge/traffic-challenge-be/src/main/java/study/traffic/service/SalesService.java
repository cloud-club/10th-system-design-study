package study.traffic.service;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import study.traffic.domain.Sales;
import study.traffic.repository.SalesRepository;

@Service
@RequiredArgsConstructor
public class SalesService {
    private final SalesRepository sales;
    private final org.springframework.beans.factory.ObjectProvider<CatalogCache> cache;

    public Sales totalSales() {
        return new Sales(cache.getIfAvailable() == null ? sales.totalApprovedAmount() : cache.getObject().totalSales());
    }
}
