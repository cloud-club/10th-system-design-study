package study.traffic.exception.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum BusinessErrorCode {
    PRODUCT_NOT_FOUND("상품을 찾을 수 없습니다."),
    ORDER_NOT_FOUND("주문을 찾을 수 없습니다."),
    ORDER_ID_CONFLICT("이미 다른 상품에 사용한 주문 번호입니다."),
    MISSING_ORDER_FIELDS("주문 번호와 상품 번호가 필요합니다."),
    MISSING_PRESENCE_IDS("사용자와 탭 식별자가 필요합니다."),
    INVALID_PRESENCE_PRODUCT("올바른 상품 번호가 필요합니다.");

    private final String message;
}
