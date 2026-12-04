package study.traffic.domain;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "판매 상품")
public record Product(
        @Schema(description = "상품 번호", example = "1") long id,
        @Schema(description = "상품명", example = "기계식 키보드") String name,
        @Schema(description = "상품 설명", example = "텐키리스 배열의 기계식 키보드입니다.") String description,
        @Schema(description = "판매가(원)", example = "89000") long price,
        @Schema(description = "할인 전 정가(원)", example = "178000") long originalPrice,
        @Schema(description = "승인 주문 수") long approvedOrderCount,
        @Schema(description = "누적 승인 판매액(원)") long approvedSalesAmount) {
    public Product withSales(ProductSales sales) {
        return new Product(id, name, description, price, originalPrice,
                sales.approvedOrderCount(), sales.approvedSalesAmount());
    }


    @JsonProperty("discountRate")
    @Schema(description = "정가 대비 할인율(%, 소수점 첫째 자리에서 반올림)", example = "50")
    public int discountRate() {
        if (originalPrice <= 0) {
            return 0;
        }
        return (int) Math.round(100.0 * (originalPrice - price) / originalPrice);
    }
}
