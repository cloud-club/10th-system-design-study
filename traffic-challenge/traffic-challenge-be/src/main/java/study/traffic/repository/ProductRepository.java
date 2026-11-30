package study.traffic.repository;

import org.springframework.data.repository.Repository;
import study.traffic.domain.entity.ProductEntity;

import java.util.List;
import java.util.Optional;

public interface ProductRepository extends Repository<ProductEntity, Long> {
    List<ProductEntity> findAllByOrderByIdAsc();

    Optional<ProductEntity> findById(long id);
}
