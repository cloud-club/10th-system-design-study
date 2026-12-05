package study.traffic.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import study.traffic.domain.Product;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;

@Service
@RequiredArgsConstructor
public class ProductService {
    private final StoreReadSnapshotService snapshots;

    public List<Product> findAll() {
        return snapshots.products();
    }

    public Product findById(long id) {
        return snapshots.findProduct(id)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND));
    }
}
