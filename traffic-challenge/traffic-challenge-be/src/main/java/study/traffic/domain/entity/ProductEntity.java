package study.traffic.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrimaryKeyJoinColumn;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import study.traffic.domain.Product;

@Entity
@Table(name = "products")
@SecondaryTable(name = "product_list_prices", pkJoinColumns = @PrimaryKeyJoinColumn(name = "product_id"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ProductEntity {
    @Id
    private Long id;
    private String name;
    private String description;
    @Getter
    private long price;

    @Column(table = "product_list_prices", name = "original_price")
    private Long originalPrice;

    public Product toProduct() {
        long listPrice = originalPrice == null ? price : Math.max(price, originalPrice);
        return new Product(id, name, description, price, listPrice, 0, 0);
    }
}
