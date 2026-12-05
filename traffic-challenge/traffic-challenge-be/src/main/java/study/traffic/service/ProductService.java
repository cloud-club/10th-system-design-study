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

    public List<Product> findAll() {
        return products.findListings().stream()
                .map(row -> new Product(row.getId(), row.getName(), row.getDescription(), row.getPrice(),
                        row.getOriginalPrice(), row.getApprovedOrderCount(), row.getApprovedSalesAmount()))
                .toList();
    }

    public Product findById(long id) {
        return products.findById(id).map(this::withSales).orElseThrow(() -> new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND));
    }

    private Product withSales(ProductEntity entity) {
        Product product = entity.toProduct();
        return product.withSales(sales.productSales(product.id()));
    }
}
