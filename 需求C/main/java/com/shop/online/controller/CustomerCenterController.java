package com.shop.online.controller;

import com.shop.online.common.AuthUser;
import com.shop.online.common.Result;
import com.shop.online.dto.Requests;
import com.shop.online.dto.Views;
import com.shop.online.repository.AfterSaleRepository;
import com.shop.online.security.AuthInterceptor;
import com.shop.online.service.AddressService;
import com.shop.online.service.AfterSaleService;
import com.shop.online.service.CartService;
import com.shop.online.service.CustomerService;
import com.shop.online.service.OrderService;
import com.shop.online.service.PaymentService;
import com.shop.online.service.ShipmentService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import javax.validation.Valid;
import java.util.List;

/**
 * 买家个人中心：资料、收藏、购物车、订单、地址、支付、物流、售后。
 */
@RestController
@RequestMapping("/api/customers/me")
public class CustomerCenterController {

    private final CustomerService customerService;
    private final CartService cartService;
    private final OrderService orderService;
    private final AddressService addressService;
    private final PaymentService paymentService;
    private final ShipmentService shipmentService;
    private final AfterSaleService afterSaleService;

    public CustomerCenterController(CustomerService customerService,
                                    CartService cartService,
                                    OrderService orderService,
                                    AddressService addressService,
                                    PaymentService paymentService,
                                    ShipmentService shipmentService,
                                    AfterSaleService afterSaleService) {
        this.customerService = customerService;
        this.cartService = cartService;
        this.orderService = orderService;
        this.addressService = addressService;
        this.paymentService = paymentService;
        this.shipmentService = shipmentService;
        this.afterSaleService = afterSaleService;
    }

    @GetMapping
    public Result<Views.CustomerView> profile(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user) {
        return Result.ok(customerService.profile(user.id()));
    }

    @GetMapping("/favorites")
    public Result<List<Views.ProductView>> favorites(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user) {
        return Result.ok(customerService.favorites(user.id()));
    }

    @PutMapping("/favorites/{productId}")
    public Result<Void> addFavorite(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                    @PathVariable long productId) {
        customerService.addFavorite(user.id(), productId);
        return Result.ok();
    }

    @DeleteMapping("/favorites/{productId}")
    public Result<Void> removeFavorite(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                       @PathVariable long productId) {
        customerService.removeFavorite(user.id(), productId);
        return Result.ok();
    }

    @GetMapping("/cart/items")
    public Result<List<Views.CartItemView>> cartItems(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user) {
        return Result.ok(cartService.list(user.id()));
    }

    @PostMapping("/cart/items")
    public Result<Void> addCartItem(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                    @Valid @RequestBody Requests.CartAdd request) {
        cartService.add(user.id(), request);
        return Result.ok();
    }

    @PutMapping("/cart/items/{productId}")
    public Result<Void> updateCartItem(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                       @PathVariable long productId,
                                       @Valid @RequestBody Requests.CartUpdate request) {
        cartService.updateQuantity(user.id(), productId, request.quantity());
        return Result.ok();
    }

    @DeleteMapping("/cart/items/{productId}")
    public Result<Void> removeCartItem(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                       @PathVariable long productId) {
        cartService.remove(user.id(), productId);
        return Result.ok();
    }

    @PostMapping("/cart/to-favorites")
    public Result<Void> cartToFavorites(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                        @Valid @RequestBody Requests.CartToFavorite request) {
        cartService.moveToFavorites(user.id(), request.productIds());
        return Result.ok();
    }

    @PostMapping("/orders")
    public Result<Views.OrderView> createOrder(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                               @Valid @RequestBody Requests.Checkout request) {
        return Result.ok(orderService.create(user.id(), request));
    }

    @GetMapping("/orders")
    public Result<List<Views.OrderView>> orders(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user) {
        return Result.ok(orderService.listByCustomer(user.id()));
    }

    @GetMapping("/orders/{id}")
    public Result<Views.OrderView> orderDetail(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                               @PathVariable long id) {
        return Result.ok(orderService.get(id, AuthUser.ROLE_CUSTOMER, user.id()));
    }

    @PostMapping("/orders/{id}/cancel")
    public Result<Views.OrderView> cancelOrder(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                               @PathVariable long id) {
        return Result.ok(orderService.cancel(id, AuthUser.ROLE_CUSTOMER, user.id()));
    }

    // ---------------- 收货地址 ----------------

    @GetMapping("/addresses")
    public Result<List<Views.AddressView>> addresses(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user) {
        return Result.ok(addressService.list(user.id()));
    }

    @PostMapping("/addresses")
    public Result<Views.AddressView> createAddress(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                                   @Valid @RequestBody Requests.AddressSave request) {
        return Result.ok(addressService.create(user.id(), request));
    }

    @PutMapping("/addresses/{addressId}")
    public Result<Views.AddressView> updateAddress(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                                   @PathVariable long addressId,
                                                   @Valid @RequestBody Requests.AddressSave request) {
        return Result.ok(addressService.update(user.id(), addressId, request));
    }

    @DeleteMapping("/addresses/{addressId}")
    public Result<Void> deleteAddress(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                      @PathVariable long addressId) {
        addressService.delete(user.id(), addressId);
        return Result.ok();
    }

    @PutMapping("/addresses/{addressId}/default")
    public Result<Views.AddressView> setDefaultAddress(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                                       @PathVariable long addressId) {
        return Result.ok(addressService.setDefault(user.id(), addressId));
    }

    // ---------------- 支付与物流 ----------------

    @PostMapping("/orders/{id}/payments")
    public Result<Views.PaymentResultView> pay(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                               @PathVariable long id,
                                               @Valid @RequestBody Requests.Payment request) {
        return Result.ok(paymentService.pay(user.id(), id, request));
    }

    @GetMapping("/orders/{id}/tracking")
    public Result<Views.TrackingView> tracking(@RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
                                               @PathVariable long id) {
        return Result.ok(shipmentService.tracking(user.id(), id));
    }

    // ---------------- 商品级售后 ----------------

    @PostMapping(value = "/orders/{orderId}/items/{productId}/after-sales",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<Views.AfterSaleView> applyAfterSale(
            @RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
            @PathVariable long orderId,
            @PathVariable long productId,
            @RequestParam("title") String title,
            @RequestParam("description") String description,
            @RequestParam(value = "images", required = false) List<MultipartFile> images) {
        return Result.ok(afterSaleService.create(user.id(), orderId, productId, title, description, images));
    }

    @GetMapping("/after-sales")
    public Result<List<Views.AfterSaleView>> afterSales(
            @RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
            @RequestParam(value = "status", required = false) String status) {
        return Result.ok(afterSaleService.list(user.id(), status));
    }

    @GetMapping("/after-sales/{id}")
    public Result<Views.AfterSaleView> afterSaleDetail(
            @RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
            @PathVariable long id) {
        return Result.ok(afterSaleService.get(id, AuthUser.ROLE_CUSTOMER, user.id()));
    }

    @GetMapping("/after-sales/{id}/images/{imageId}")
    public ResponseEntity<byte[]> afterSaleImage(
            @RequestAttribute(AuthInterceptor.ATTR) AuthUser user,
            @PathVariable long id,
            @PathVariable long imageId) {
        AfterSaleRepository.ImageContent content =
                afterSaleService.image(id, imageId, AuthUser.ROLE_CUSTOMER, user.id());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.contentType()))
                .body(content.data());
    }
}
