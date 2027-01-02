package com.ecom.controller;

import com.ecom.dto.CheckoutResponse;
import com.ecom.dto.Order;
import com.ecom.dto.UserPrincipal;
import com.ecom.service.OrderService;
import com.ecom.service.PaymentService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/order")
public class OrderController {

    private final OrderService orderService;
    private final PaymentService paymentService;

    public OrderController(OrderService orderService, PaymentService paymentService) {
        this.orderService = orderService;
        this.paymentService = paymentService;
    }

    /** Turns the signed-in user's cart into an unpaid order and returns the Stripe page to pay on. */
    @PostMapping("/")
    public ResponseEntity<CheckoutResponse> createOrder(@AuthenticationPrincipal UserPrincipal principal) {
        return new ResponseEntity<>(paymentService.checkout(principal.getId()), HttpStatus.CREATED);
    }

    /** One of your own orders. The shop uses this to see whether the payment arrived. */
    @GetMapping("/{id}")
    public ResponseEntity<Order> getOrder(@PathVariable Long id, @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(orderService.getOrder(principal.getId(), id));
    }

    /** Cancels one of your own unpaid orders and puts its items back in your cart. */
    @PostMapping("/{id}/cancel")
    public ResponseEntity<Order> cancelOrder(@PathVariable Long id, @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(paymentService.cancel(principal.getId(), id));
    }
}