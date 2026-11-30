package study.traffic.service;

import java.util.List;

import org.springframework.stereotype.Service;
import study.traffic.model.Product;
import study.traffic.repository.ProductRepository;

@Service
public class ProductService {
    private final ProductRepository products;

    public ProductService(ProductRepository products) {
        this.products = products;
    }

    public List<Product> findAll() {
        return products.findAll();
    }

    public Product findById(long id) {
        return products.findById(id).orElseThrow(() -> StoreException.notFound("Unknown product"));
    }
}
