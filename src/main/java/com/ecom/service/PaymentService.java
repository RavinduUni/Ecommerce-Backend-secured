package com.ecom.service;

import com.ecom.dto.CheckoutResponse;
import com.ecom.dto.Order;
import com.ecom.dto.OrderItem;
import com.ecom.enums.OrderStatus;
import com.ecom.exception.ApiException;
import com.stripe.StripeClient;
import com.stripe.exception.EventDataObjectDeserializationException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.Event;
import com.stripe.model.checkout.Session;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

/**
 * Talks to Stripe. Not @Transactional on purpose: calls to Stripe are slow and
 * shouldn't hold a database connection open. OrderService does the database work.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    /** How long the customer has to pay. Stripe's minimum is 30 minutes; 1 extra covers clock differences. */
    private static final Duration TIME_TO_PAY = Duration.ofMinutes(31);

    private final StripeClient stripe;
    private final OrderService orderService;
    private final String webhookSecret;
    private final String currency;
    private final String frontendUrl;

    public PaymentService(StripeClient stripe, OrderService orderService,
                          @Value("${stripe.webhook-secret}") String webhookSecret,
                          @Value("${stripe.currency}") String currency,
                          @Value("${app.frontend-url}") String frontendUrl) {
        if (webhookSecret.isBlank()) {
            throw new IllegalStateException("STRIPE_WEBHOOK_SECRET is not set.");
        }
        this.stripe = stripe;
        this.orderService = orderService;
        this.webhookSecret = webhookSecret;
        this.currency = currency;
        this.frontendUrl = frontendUrl;
    }

    /** Creates an unpaid order from the cart and a Stripe page to pay for it. */
    public CheckoutResponse checkout(Long userId) {
        Order order = orderService.createOrder(userId);
        try {
            Session session = stripe.v1().checkout().sessions().create(sessionFor(order));
            orderService.attachSession(order.getId(), session.getId());
            return new CheckoutResponse(order, session.getUrl());
        } catch (StripeException e) {
            orderService.release(order.getId());
            throw checkoutFailed(e);
        } catch (RuntimeException e) {
            orderService.release(order.getId());
            throw e;
        }
    }

    /** Cancels an unpaid order. If the customer has already paid, the order is confirmed instead. */
    public Order cancel(Long userId, Long orderId) {
        Order order = orderService.getOrder(userId, orderId); // 404 if it isn't theirs
        if (order.getStatus() != OrderStatus.PENDING) {
            return order;
        }
        String sessionId = orderService.getSessionId(orderId);
        if (sessionId != null && !closePaymentPage(sessionId)) {
            orderService.markPaid(orderId);
        } else {
            orderService.release(orderId);
        }
        return orderService.getOrder(userId, orderId);
    }

    /** Called by Stripe when a payment page is paid or runs out of time. */
    public void handleWebhook(String payload, String signature) {
        Session session;
        Event event;
        try {
            // Check the signature before reading the message.
            Webhook.Signature.verifyHeader(payload, signature, webhookSecret, Webhook.DEFAULT_TOLERANCE);
            event = Webhook.constructEvent(payload, signature, webhookSecret);
            if (!event.getType().startsWith("checkout.session.")) {
                return;
            }
            // "Unsafe" only means the Stripe account may use another API version than this library.
            // The few fields used here are the same in both.
            session = (Session) event.getDataObjectDeserializer().deserializeUnsafe();
        } catch (SignatureVerificationException e) {
            throw ApiException.badRequest("Invalid Stripe signature.");
        } catch (EventDataObjectDeserializationException e) {
            throw new IllegalStateException("Couldn't read the Stripe event", e);
        }

        Long orderId = orderService.findOrderId(session.getId(), session.getClientReferenceId());
        if (orderId == null) {
            log.info("Ignoring Stripe session {}: it doesn't belong to an order here", session.getId());
            return;
        }

        switch (event.getType()) {
            case "checkout.session.completed" -> {
                if ("paid".equals(session.getPaymentStatus())) {
                    orderService.markPaid(orderId);
                }
            }
            case "checkout.session.expired" -> orderService.release(orderId);
            default -> { }
        }
    }

    private SessionCreateParams sessionFor(Order order) {
        String orderUrl = frontendUrl + "/orders/" + order.getId();
        SessionCreateParams.Builder params = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .addAllowedPaymentMethodType(SessionCreateParams.AllowedPaymentMethodType.CARD)
                .setClientReferenceId(order.getId().toString())
                .setExpiresAt(Instant.now().plus(TIME_TO_PAY).getEpochSecond())
                .setSuccessUrl(orderUrl + "?payment=success")
                .setCancelUrl(orderUrl + "?payment=cancelled");

        for (OrderItem item : order.getItems()) {
            BigDecimal unitPrice = item.getPrice().divide(BigDecimal.valueOf(item.getQuantity()));
            params.addLineItem(SessionCreateParams.LineItem.builder()
                    .setQuantity(item.getQuantity().longValue())
                    .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                            .setCurrency(currency)
                            // Stripe counts in cents: 1500.50 becomes 150050.
                            .setUnitAmount(unitPrice.movePointRight(2).longValueExact())
                            .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                    .setName(item.getProduct().getName())
                                    .build())
                            .build())
                    .build());
        }
        return params.build();
    }

    /** Closes the Stripe page so it can't be paid any more. Returns false if it was already paid. */
    private boolean closePaymentPage(String sessionId) {
        try {
            try {
                stripe.v1().checkout().sessions().expire(sessionId);
                return true;
            } catch (InvalidRequestException e) {
                // Only an open page can be closed: this one was either paid or has run out of time.
                return !"paid".equals(stripe.v1().checkout().sessions().retrieve(sessionId).getPaymentStatus());
            }
        } catch (StripeException e) {
            log.error("Couldn't close Stripe session {}", sessionId, e);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Couldn't reach the payment service. Try again.");
        }
    }

    private static ApiException checkoutFailed(StripeException e) {
        if ("amount_too_small".equals(e.getCode())) {
            return ApiException.badRequest("The order total is too small to pay by card.");
        }
        if ("amount_too_large".equals(e.getCode())) {
            return ApiException.badRequest("The order total is too large to pay by card.");
        }
        log.error("Couldn't create a Stripe Checkout session", e);
        return new ApiException(HttpStatus.BAD_GATEWAY, "Couldn't start the payment. Your cart is unchanged. Try again.");
    }
}