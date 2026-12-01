package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.OrderStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record UpdateOrderStatusRequest(@NotNull OrderStatus status, @Size(max = 2000) String reason) {
}
