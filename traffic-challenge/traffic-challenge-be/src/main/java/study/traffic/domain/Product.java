package study.traffic.domain;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "판매 상품")
public record Product(
        @Schema(description = "상품 번호", example = "1") long id,
        @Schema(description = "상품명", example = "기계식 키보드") String name,
        @Schema(description = "상품 설명", example = "텐키리스 배열의 기계식 키보드입니다.") String description,
        @Schema(description = "판매가(원)", example = "89000") long price) {}
