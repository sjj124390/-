package com.shop.online.controller;

import com.shop.online.common.AuthUser;
import com.shop.online.common.Result;
import com.shop.online.dto.Requests;
import com.shop.online.dto.Views;
import com.shop.online.repository.AfterSaleRepository;
import com.shop.online.service.AfterSaleService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.validation.Valid;
import java.util.List;

/**
 * 商家售后管理：查看申请与图片、登记协商状态与结案结果。
 */
@RestController
@RequestMapping("/api/admin/after-sales")
public class AdminAfterSaleController {

    private final AfterSaleService afterSaleService;

    public AdminAfterSaleController(AfterSaleService afterSaleService) {
        this.afterSaleService = afterSaleService;
    }

    @GetMapping
    public Result<List<Views.AfterSaleView>> list(
            @RequestParam(value = "status", required = false) String status) {
        return Result.ok(afterSaleService.listAll(status));
    }

    @GetMapping("/{id}")
    public Result<Views.AfterSaleView> detail(@PathVariable long id) {
        return Result.ok(afterSaleService.get(id, AuthUser.ROLE_SELLER, null));
    }

    @PutMapping("/{id}/status")
    public Result<Views.AfterSaleView> updateStatus(@PathVariable long id,
                                                    @Valid @RequestBody Requests.AfterSaleStatusUpdate request) {
        return Result.ok(afterSaleService.updateStatus(id, request));
    }

    @GetMapping("/{id}/images/{imageId}")
    public ResponseEntity<byte[]> image(@PathVariable long id, @PathVariable long imageId) {
        AfterSaleRepository.ImageContent content =
                afterSaleService.image(id, imageId, AuthUser.ROLE_SELLER, null);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.contentType()))
                .body(content.data());
    }
}
