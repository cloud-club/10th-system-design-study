package study.traffic.exception.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum BusinessErrorCode {
    CATALOG_UNAVAILABLE("상품 정보를 갱신하고 있습니다. 잠시 후 다시 시도해 주세요."),
    ORDER_CAPACITY_EXCEEDED("주문 처리 대기열이 가득 찼습니다. 잠시 후 다시 시도해 주세요."),
    PRODUCT_NOT_FOUND("상품을 찾을 수 없습니다."),
    ORDER_NOT_FOUND("주문을 찾을 수 없습니다."),
    ORDER_ID_CONFLICT("이미 다른 상품에 사용한 주문 번호입니다."),
    MISSING_ORDER_FIELDS("주문 번호와 상품 번호가 필요합니다."),
    MISSING_PRESENCE_IDS("사용자와 탭 식별자가 필요합니다."),
    INVALID_PRESENCE_PRODUCT("올바른 상품 번호가 필요합니다.");

    private final String message;
}
