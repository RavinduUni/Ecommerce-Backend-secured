package com.ecom.service;

import com.ecom.dto.Order;
import com.ecom.entity.CartItemEntity;
import com.ecom.entity.OrderEntity;
import com.ecom.entity.OrderItemEntity;
import com.ecom.entity.ProductEntity;
import com.ecom.entity.UserEntity;
import com.ecom.enums.OrderStatus;
import com.ecom.exception.ApiException;
import com.ecom.mapper.OrderMapper;
import com.ecom.repository.CartItemRepository;
import com.ecom.repository.OrderRepository;
import com.ecom.repository.ProductRepository;
import com.ecom.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final CartService cartService;
    private final CartItemRepository cartItemRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final OrderMapper orderMapper;

    public OrderService(CartService cartService, CartItemRepository cartItemRepository, ProductRepository productRepository,
                        UserRepository userRepository, OrderRepository orderRepository, OrderMapper orderMapper) {
        this.cartService = cartService;
        this.cartItemRepository = cartItemRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;
        this.orderRepository = orderRepository;
        this.orderMapper = orderMapper;
    }

    /**
     * Creates an unpaid order from the cart in one transaction: every line's stock is
     * reserved with an atomic UPDATE, so two buyers can't take the last unit.
     * If any line fails, everything rolls back and the cart is left as it was.
     */
    @Transactional
    public Order createOrder(Long userId) {
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.notFound("Your account could not be found."));

        // Cart lines with their products in one query.
        List<CartItemEntity> cart = cartItemRepository.findByUserIdWithProduct(userId);
        if (cart.isEmpty()) {
            throw ApiException.badRequest("Your cart is empty.");
        }

        OrderEntity order = new OrderEntity();
        order.setUser(user);
        order.setStatus(OrderStatus.PENDING); // becomes CONFIRMED when Stripe says it's paid

        List<OrderItemEntity> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;

        for (CartItemEntity line : cart) {
            ProductEntity product = line.getProduct();
            if (!Boolean.TRUE.equals(product.getActive())) {
                throw ApiException.conflict(product.getName() + " is no longer available. Remove it from your cart to continue.");
            }

            // A negative quantity would add stock and lower the total. addToCart can't create one,
            // but the cart may hold lines saved before that check was fixed.
            if (line.getQuantity() == null || line.getQuantity() < 1) {
                throw ApiException.conflict("The quantity for " + product.getName() + " isn't valid. Remove it from your cart and add it again.");
            }

            int reserved = productRepository.decrementStock(product.getId(), line.getQuantity());
            if (reserved == 0) {
                throw ApiException.conflict("Not enough stock for " + product.getName() + ". Update your cart and try again.");
            }

            // Charge the current price, not the price saved when the item was added.
            BigDecimal linePrice = product.getPrice().multiply(BigDecimal.valueOf(line.getQuantity()));
            total = total.add(linePrice);
            items.add(new OrderItemEntity(null, product, line.getQuantity(), linePrice, order));
        }

        order.setItems(items);
        order.setTotalAmount(total);

        OrderEntity saved = orderRepository.save(order);
        cartService.clearCart(userId);

        return orderMapper.toOrderDto(saved);
    }

    // ---------------- NEW: everything below was added for payments ----------------

    @Transactional(readOnly = true)
    public Order getOrder(Long userId, Long orderId) {
        return orderRepository.findByIdAndUserId(orderId, userId)
                .map(orderMapper::toOrderDto)
                .orElseThrow(() -> ApiException.notFound("Order not found."));
    }

    @Transactional
    public void attachSession(Long orderId, String sessionId) {
        OrderEntity order = lock(orderId);
        if (order.getStatus() != OrderStatus.PENDING) {
            throw ApiException.conflict("This order was cancelled. Try again.");
        }
        order.setStripeSessionId(sessionId);
    }

    @Transactional(readOnly = true)
    public String getSessionId(Long orderId) {
        return orderRepository.findById(orderId).map(OrderEntity::getStripeSessionId).orElse(null);
    }

    /**
     * The order a Stripe session belongs to, or null if it isn't ours (for example
     * another app or database using the same Stripe account).
     */
    @Transactional(readOnly = true)
    public Long findOrderId(String sessionId, String reference) {
        if (reference == null || !reference.matches("\\d{1,18}")) {
            return null;
        }
        return orderRepository.findById(Long.valueOf(reference))
                .filter(order -> sessionId.equals(order.getStripeSessionId()))
                .map(OrderEntity::getId)
                .orElse(null);
    }

    /** PENDING becomes CONFIRMED. Stripe can send the same message twice; the second one changes nothing. */
    @Transactional
    public void markPaid(Long orderId) {
        OrderEntity order = lock(orderId);
        if (order.getStatus() == OrderStatus.PENDING) {
            order.setStatus(OrderStatus.CONFIRMED);
        } else if (order.getStatus() == OrderStatus.CANCELLED) {
            log.error("Order {} was paid after it was cancelled. Refund it in the Stripe dashboard.", orderId);
        }
    }

    /** PENDING becomes CANCELLED: the stock goes back on the shelf and the items go back in the cart. */
    @Transactional
    public void release(Long orderId) {
        OrderEntity order = lock(orderId);
        if (order.getStatus() != OrderStatus.PENDING) {
            return;
        }
        order.setStatus(OrderStatus.CANCELLED);
        for (OrderItemEntity item : order.getItems()) {
            productRepository.incrementStock(item.getProduct().getId(), item.getQuantity());
            cartService.putBack(order.getUser(), item.getProduct(), item.getQuantity());
        }
    }

    private OrderEntity lock(Long orderId) {
        return orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found."));
    }
}