package study.traffic.exception;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.io.IOException;

@ControllerAdvice
class BusinessExceptionHandler {
    @ExceptionHandler(BusinessException.class)
    void handle(BusinessException failure, HttpServletResponse response) throws IOException {
        HttpStatus status =
                switch (failure.getCode()) {
                    case MISSING_ORDER_FIELDS, MISSING_PRESENCE_IDS, INVALID_PRESENCE_PRODUCT -> HttpStatus.BAD_REQUEST;
                    case PRODUCT_NOT_FOUND, ORDER_NOT_FOUND -> HttpStatus.NOT_FOUND;
                    case ORDER_CAPACITY_EXCEEDED -> HttpStatus.TOO_MANY_REQUESTS;
                    case CATALOG_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
                    case ORDER_ID_CONFLICT -> HttpStatus.CONFLICT;
                };
        if (status == HttpStatus.TOO_MANY_REQUESTS) response.setHeader("Retry-After", "2");
        if (status == HttpStatus.SERVICE_UNAVAILABLE) response.setHeader("Retry-After", "1");
        response.sendError(status.value(), failure.getMessage());
    }
}
