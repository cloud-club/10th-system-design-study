package study.traffic.controller;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import study.traffic.controller.api.OrderApi;
import study.traffic.domain.Order;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;
import study.traffic.service.OrderService;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrdersController implements OrderApi {
    private final OrderService orders;

    @PostMapping
    @Override
    public Order place(@RequestBody NewOrder request) {
        if (request.orderId() == null || request.productId() == null) {
            throw new BusinessException(BusinessErrorCode.MISSING_ORDER_FIELDS);
        }
        return orders.place(request.orderId(), request.productId());
    }

    @GetMapping("/{orderId}")
    @Override
    public Order order(@PathVariable UUID orderId) {
        return orders.order(orderId);
    }
}
