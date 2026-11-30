package study.traffic.exception;

import lombok.Getter;
import study.traffic.exception.enums.BusinessErrorCode;

@Getter
public final class BusinessException extends RuntimeException {
    private final BusinessErrorCode code;

    public BusinessException(BusinessErrorCode code) {
        super(code.getMessage());
        this.code = code;
    }
}
