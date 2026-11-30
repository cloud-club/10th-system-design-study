package study.traffic.controller;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import study.traffic.controller.api.ProductApi;
import study.traffic.domain.Product;
import study.traffic.service.ProductService;

@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController implements ProductApi {
    private final ProductService products;

    @GetMapping
    @Override
    public List<Product> products() {
        return products.findAll();
    }

    @GetMapping("/{id}")
    @Override
    public Product product(@PathVariable long id) {
        return products.findById(id);
    }
}
