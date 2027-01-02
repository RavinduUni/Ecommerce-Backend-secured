package com.ecom.dto;


/** The unpaid order and the Stripe page where the customer pays for it. */
public record CheckoutResponse(Order order, String paymentUrl) {
}
