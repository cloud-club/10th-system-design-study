package study.traffic;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/orders")
class OrdersController {
    record NewOrder(UUID orderId, Long productId) {}

    private final OrderService orders;

    OrdersController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping
    OrderService.Order place(@RequestBody NewOrder request) {
        if (request.orderId() == null || request.productId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "orderId and productId are required");
        }
        return orders.place(request.orderId(), request.productId());
    }

    @GetMapping("/{orderId}")
    OrderService.Order order(@PathVariable UUID orderId) {
        return orders.order(orderId);
    }
}
