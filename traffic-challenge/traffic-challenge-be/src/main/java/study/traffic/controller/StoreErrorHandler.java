package study.traffic.controller;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import study.traffic.service.StoreException;

@ControllerAdvice
class StoreErrorHandler {
    @ExceptionHandler(StoreException.class)
    void handle(StoreException failure, HttpServletResponse response) throws IOException {
        HttpStatus status = switch (failure.reason()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
        };
        response.sendError(status.value(), failure.getMessage());
    }
}
