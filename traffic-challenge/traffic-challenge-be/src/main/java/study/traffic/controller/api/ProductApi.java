package study.traffic.controller.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import study.traffic.domain.Product;

@Tag(name = "상품", description = "판매 상품 목록과 상세 정보")
public interface ProductApi {
    @Operation(summary = "상품 목록 조회", description = "상품 번호 오름차순으로 전체 상품을 반환한다.")
    List<Product> products();

    @Operation(summary = "상품 상세 조회")
    @ApiResponse(responseCode = "200", description = "상품 상세 정보", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "상품 번호 형식 오류", content = @Content)
    @ApiResponse(responseCode = "404", description = "등록되지 않은 상품 번호", content = @Content)
    Product product(@Parameter(description = "상품 번호", example = "1") long id);
}
