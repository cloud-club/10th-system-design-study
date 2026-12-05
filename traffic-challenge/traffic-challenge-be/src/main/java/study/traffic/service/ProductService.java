package study.traffic.service;

import lombok.RequiredArgsConstructor;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;

import org.springframework.stereotype.Service;

import study.traffic.domain.Product;
import study.traffic.repository.ProductRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ProductService {
    private final ProductRepository products;

    public List<Product> findAll() {
        return products.findListings().stream()
                .map(this::toProduct)
                .toList();
    }

    public Product findById(long id) {
        return products.findListingById(id).map(this::toProduct)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND));
    }

    private Product toProduct(ProductRepository.Listing row) {
        return new Product(row.getId(), row.getName(), row.getDescription(), row.getPrice(),
                row.getOriginalPrice(), row.getApprovedOrderCount(), row.getApprovedSalesAmount());
    }
}
