package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.AdminUpdateProductRequest;
import com.oneforall.padobackend.dto.ProductResponse;
import com.oneforall.padobackend.service.AdminProductService;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/products")
public class AdminProductController {
    private final AdminProductService adminProductService;

    public AdminProductController(AdminProductService adminProductService) {
        this.adminProductService = adminProductService;
    }

    @GetMapping
    List<ProductResponse> list(Authentication authentication) {
        return adminProductService.list(authentication.getName());
    }

    @PatchMapping("/{id}")
    ProductResponse update(@PathVariable Long id,
                           @Valid @RequestBody AdminUpdateProductRequest request,
                           Authentication authentication) {
        return adminProductService.update(id, request, authentication.getName());
    }
}
