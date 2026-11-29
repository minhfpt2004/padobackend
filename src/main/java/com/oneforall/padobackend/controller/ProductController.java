package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.ProductRequest;
import com.oneforall.padobackend.dto.ProductResponse;
import com.oneforall.padobackend.service.ProductService;
import com.oneforall.padobackend.service.ProductListingLifecycleService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/products")
public class ProductController {
    private final ProductService productService;
    private final ProductListingLifecycleService lifecycleService;

    public ProductController(ProductService productService,
                             ProductListingLifecycleService lifecycleService) {
        this.productService = productService;
        this.lifecycleService = lifecycleService;
    }

    @GetMapping
    List<ProductResponse> findAll(Authentication authentication) {
        return productService.findAll(viewerEmail(authentication));
    }

    @GetMapping("/nearby")
    List<ProductResponse> findNearby(
            @RequestParam double latitude,
            @RequestParam double longitude,
            @RequestParam(defaultValue = "20") double radiusKm,
            @RequestParam(defaultValue = "20") int limit,
            Authentication authentication
    ) {
        return productService.findNearby(
                latitude, longitude, radiusKm, limit, viewerEmail(authentication));
    }

    @GetMapping("/{id}")
    ProductResponse findById(@PathVariable Long id, Authentication authentication) {
        return productService.findById(id, viewerEmail(authentication));
    }

    @GetMapping("/mine")
    @PreAuthorize("isAuthenticated()")
    List<ProductResponse> findMine(Authentication authentication) {
        return productService.findMine(authentication.getName());
    }

    @PostMapping
    ResponseEntity<ProductResponse> create(@Valid @RequestBody ProductRequest request, Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED).body(productService.create(request, authentication.getName()));
    }

    @PostMapping("/drafts")
    ResponseEntity<ProductResponse> createDraft(@Valid @RequestBody ProductRequest request,
                                                Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(productService.createDraft(request, authentication.getName()));
    }

    @PatchMapping("/{id}/publish")
    ProductResponse publish(@PathVariable Long id, Authentication authentication) {
        return lifecycleService.publish(id, authentication.getName());
    }

    @PatchMapping("/{id}/pause")
    ProductResponse pause(@PathVariable Long id, Authentication authentication) {
        return lifecycleService.pause(id, authentication.getName());
    }

    @PatchMapping("/{id}/republish")
    ProductResponse republish(@PathVariable Long id, Authentication authentication) {
        return lifecycleService.republish(id, authentication.getName());
    }

    @PatchMapping("/{id}/archive")
    ProductResponse archive(@PathVariable Long id, Authentication authentication) {
        return lifecycleService.archive(id, authentication.getName());
    }

    @PutMapping("/{id}")
    ProductResponse update(@PathVariable Long id, @Valid @RequestBody ProductRequest request,
                           Authentication authentication) {
        return productService.update(id, request, authentication.getName());
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable Long id, Authentication authentication) {
        productService.delete(id, authentication.getName());
        return ResponseEntity.noContent().build();
    }

    private String viewerEmail(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return authentication.getName();
    }
}
