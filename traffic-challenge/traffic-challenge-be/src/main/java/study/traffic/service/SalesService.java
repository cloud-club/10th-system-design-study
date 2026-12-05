package study.traffic.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import study.traffic.domain.Sales;

@Service
@RequiredArgsConstructor
public class SalesService {
    private final StoreReadSnapshotService snapshots;

    public Sales totalSales() {
        return snapshots.totalSales();
    }
}
