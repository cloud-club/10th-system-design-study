package study.traffic.service;

import lombok.RequiredArgsConstructor;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;

import org.springframework.stereotype.Service;

import study.traffic.domain.Product;
import study.traffic.domain.entity.ProductEntity;
import study.traffic.repository.ProductRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ProductService {
    private final ProductRepository products;

    public List<Product> findAll() {
        return products.findAllByOrderByIdAsc().stream().map(ProductEntity::toProduct).toList();
    }

    public Product findById(long id) {
        return products.findById(id).map(ProductEntity::toProduct).orElseThrow(() -> new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND));
    }
}
