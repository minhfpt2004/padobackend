package com.oneforall.padobackend.controller;

import com.oneforall.padobackend.dto.FavoritePageResponse;
import com.oneforall.padobackend.dto.FavoriteStateResponse;
import com.oneforall.padobackend.service.FavoriteService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/favorites")
public class FavoriteController {
    private final FavoriteService favoriteService;

    public FavoriteController(FavoriteService favoriteService) {
        this.favoriteService = favoriteService;
    }

    @PutMapping("/{productId}")
    FavoriteStateResponse add(@PathVariable @Positive Long productId, Authentication authentication) {
        return favoriteService.add(productId, authentication.getName());
    }

    @DeleteMapping("/{productId}")
    FavoriteStateResponse remove(@PathVariable @Positive Long productId, Authentication authentication) {
        return favoriteService.remove(productId, authentication.getName());
    }

    @GetMapping
    FavoritePageResponse list(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Authentication authentication) {
        return favoriteService.list(authentication.getName(), page, size);
    }
}
