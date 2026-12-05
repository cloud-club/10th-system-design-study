package study.traffic.service;

import lombok.RequiredArgsConstructor;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;

import org.springframework.stereotype.Service;

import study.traffic.domain.Product;
import study.traffic.domain.entity.ProductEntity;
import study.traffic.repository.ProductRepository;
import study.traffic.repository.SalesRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ProductService {
    private final ProductRepository products;
    private final SalesRepository sales;
    private final org.springframework.beans.factory.ObjectProvider<CatalogCache> cache;

    public List<Product> findAll() {
        if (cache.getIfAvailable() != null) return cache.getObject().products();
        return products.findAllByOrderByIdAsc().stream().map(this::withSales).toList();
    }

    public Product findById(long id) {
        if (cache.getIfAvailable() != null) {
            return cache.getObject().products().stream().filter(product -> product.id() == id).findFirst()
                    .orElseThrow(() -> new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND));
        }
        return products.findById(id).map(this::withSales).orElseThrow(() -> new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND));
    }

    private Product withSales(ProductEntity entity) {
        Product product = entity.toProduct();
        // Challenge baseline: aggregate each product on every request.
        return product.withSales(sales.productSales(product.id()));
    }
}
